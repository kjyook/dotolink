package com.pinpop.savedplacecard.bootstrap.api.query;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.time.Clock;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import com.pinpop.savedplacecard.api.query.QueryDiagnosticContext;
import com.pinpop.savedplacecard.api.query.QueryDiagnosticObserver;
import com.pinpop.savedplacecard.api.query.SavedPlaceCardDetailV2Controller;
import com.pinpop.savedplacecard.api.query.SavedPlaceCardDetailV3Controller;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2UseCase;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV3UseCase;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticContext;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.json.JsonMapper;

class MapFirstSavedQueryDiagnosticTest {
    private static final UUID JOB = UUID.fromString("01234567-89ab-4def-8123-456789abcdef");
    private static final UUID OWNER = UUID.fromString("11234567-89ab-4def-8123-456789abcdef");
    private static final UUID CARD = UUID.fromString("21234567-89ab-4def-8123-456789abcdef");

    @ParameterizedTest @ValueSource(longs = {-1, 0, 86_399_999, 86_400_000, 86_400_001, 864_000_000})
    void queryDiagnosticDurationSaturatesAndStillClosesWithAnExplicitLateCallbackGap(long elapsedMillis) {
        List<SavedPlaceCardTraceEvent> events = new ArrayList<>();
        var nanos = new AtomicLong();
        SavedPlaceCardQueryApiBootstrapConfiguration.QueryTraceContext.Captured captured;
        try (var scope = SavedPlaceCardQueryApiBootstrapConfiguration.QueryTraceContext.open(event -> {
            events.add(event); return SavedPlaceCardTraceEvent.Delivery.EMITTED_LOCAL;
        }, Clock.systemUTC(), nanos::get)) {
            captured = SavedPlaceCardQueryApiBootstrapConfiguration.QueryTraceContext.capture();
            nanos.set(TimeUnit.MILLISECONDS.toNanos(elapsedMillis));
            SavedPlaceCardQueryApiBootstrapConfiguration.QueryTraceContext.report(SavedPlaceCardTraceEvent.Stage.QUERY,
                    SavedPlaceCardTraceEvent.Branch.QUERY_RESPONSE, SavedPlaceCardTraceEvent.Outcome.RETURNED,
                    SavedPlaceCardTraceEvent.Reason.QUERY_RESPONSE_RETURNED);
        }
        long duration = Math.min(86_400_000L, Math.max(0, elapsedMillis));
        assertThat(events).hasSize(3);
        assertThat(events.get(1).durationMillis()).isEqualTo(duration);
        assertThat(events.getLast().kind()).isEqualTo(SavedPlaceCardTraceEvent.Kind.INVOCATION_END);
        assertThat(events.getLast().durationMillis()).isEqualTo(duration);
        assertThat(events.getLast().expected()).isEqualTo(2);
        assertThat(events.getLast().dropped()).isZero();
        assertThat(events.getLast().outcome()).isEqualTo(SavedPlaceCardTraceEvent.Outcome.RETURNED);
        try (var child = captured.attach()) {
            SavedPlaceCardQueryApiBootstrapConfiguration.QueryTraceContext.report(SavedPlaceCardTraceEvent.Stage.QUERY,
                    SavedPlaceCardTraceEvent.Branch.QUERY_RESPONSE, SavedPlaceCardTraceEvent.Outcome.RETURNED,
                    SavedPlaceCardTraceEvent.Reason.QUERY_RESPONSE_RETURNED);
        }
        assertThat(events.getLast().kind()).isEqualTo(SavedPlaceCardTraceEvent.Kind.GAP);
        assertThat(events.getLast().reason()).isEqualTo(SavedPlaceCardTraceEvent.Reason.AFTER_INVOCATION_END);
        assertThat(events.getLast().durationMillis()).isEqualTo(duration);
        assertThat(events.getLast().sequence()).isEqualTo(4);
    }

    @Test void queryProductionWorkerKeepsAbaAcrossIdlePollsAndReconcilesItsOwnEnd() throws Exception {
        List<String> lines = new CopyOnWriteArrayList<>();
        CountDownLatch started = new CountDownLatch(1), prematureHold = new CountDownLatch(1), ended = new CountDownLatch(1);
        try (var sink = new SavedPlaceCardQueryApiBootstrapConfiguration.QueuedSavedQueryDiagnostics(line -> {
            lines.add(line);
            if (line.contains("\"reason\":\"NO_JOB\"")) started.countDown();
            if (line.contains("\"outcome\":\"HOLD\"")) prematureHold.countDown();
            if (line.contains("\"kind\":\"INVOCATION_END\"")) ended.countDown();
        }, reason -> {}, 16, true)) {
            try (var scope = SavedPlaceCardQueryApiBootstrapConfiguration.QueryTraceContext.open(sink::record)) {
                assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
                for (int sequence = 2; sequence <= 4; sequence++) {
                    SavedPlaceCardQueryApiBootstrapConfiguration.QueryTraceContext.report(SavedPlaceCardTraceEvent.Stage.QUERY,
                            SavedPlaceCardTraceEvent.Branch.QUERY_READ, SavedPlaceCardTraceEvent.Outcome.HOLD,
                            sequence == 3 ? SavedPlaceCardTraceEvent.Reason.NOT_DUE : SavedPlaceCardTraceEvent.Reason.ACTIVE_CLAIM);
                    assertThat(prematureHold.await(250, TimeUnit.MILLISECONDS)).isFalse();
                }
            }
            assertThat(ended.await(2, TimeUnit.SECONDS)).isTrue();
        }
        var holds = lines.stream().filter(line -> line.contains("\"outcome\":\"HOLD\"")).toList();
        assertThat(holds).hasSize(2);
        assertThat(holds.get(0)).contains("\"count\":2", "\"first_seq\":2", "\"last_seq\":4", "\"reason\":\"ACTIVE_CLAIM\"");
        assertThat(holds.get(1)).contains("\"count\":1", "\"first_seq\":3", "\"last_seq\":3", "\"reason\":\"NOT_DUE\"");
        assertThat(lines.getLast()).contains("\"expected\":4", "\"emitted\":4", "\"dropped\":0");
    }

    @Test void actualBootstrapUsesSameJobPseudonymAndCanonicalClosedGrammarWithoutForeignImplementation() {
        List<String> lines = new ArrayList<>();
        try (var sink = sink(lines)) {
            var observer = new SavedPlaceCardQueryApiBootstrapConfiguration().savedQueryDiagnosticObserver(sink);
            try (var scope = observer.open()) {
                SavedPlaceCardDiagnosticContext.job(JOB); // Same already-read UUID seam, no extra query.
                SavedPlaceCardDiagnosticContext.report(SavedPlaceCardDiagnosticPort.Boundary.METADATA_VALIDATE,
                        SavedPlaceCardDiagnosticPort.Outcome.PASSED, SavedPlaceCardDiagnosticPort.Reason.MAP_FIRST);
                observer.event(QueryDiagnosticObserver.Boundary.QUERY_RETURN, QueryDiagnosticObserver.Result.RETURNED, 128);
            }
        }
        String expected = com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext.jobTrace(JOB);
        assertThat(lines).anyMatch(line -> line.contains("\"job_trace\":\"" + expected + "\""));
        assertThat(lines.getLast()).contains("\"kind\":\"INVOCATION_END\"", "\"expected\":4",
                "\"emitted\":4", "\"dropped\":0", "\"outcome\":\"RETURNED\"");
        var mapper = JsonMapper.builder().build();
        assertThat(lines).allSatisfy(line -> {
            assertThat(line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(1_024);
            assertThat(mapper.readTree(line).size()).isEqualTo(30);
            assertThat(line).contains("\"schema\":\"map-first-diagnostic.v1\"", "\"policy\":\"map-first-completion.v1\"")
                    .doesNotContain(JOB.toString(), OWNER.toString(), CARD.toString(), "COMPLETE", "PERSISTED", "http", "token");
        });
    }

    @Test void sameSingletonNestedScopesWrongOrderWrongThreadAndDoubleClosePreserveAllThreeStacks() throws Exception {
        List<String> lines = new ArrayList<>();
        try (var sink = sink(lines)) {
            var observer = QueryDiagnosticObserver.safe(new SavedPlaceCardQueryApiBootstrapConfiguration().savedQueryDiagnosticObserver(sink));
            var outer = observer.open();
            var inner = observer.open();
            outer.close();
            Thread wrong = Thread.startVirtualThread(inner::close);
            wrong.join();
            SavedPlaceCardDiagnosticContext.job(JOB);
            observer.event(QueryDiagnosticObserver.Boundary.PROJECTION, QueryDiagnosticObserver.Result.MAP_FIRST, 0);
            inner.close(); inner.close();
            SavedPlaceCardDiagnosticContext.job(UUID.randomUUID());
            observer.event(QueryDiagnosticObserver.Boundary.PROJECTION, QueryDiagnosticObserver.Result.LEGACY, 0);
            outer.close(); outer.close();
            sink.drain();
            int closedCount = lines.size();
            observer.event(QueryDiagnosticObserver.Boundary.PROJECTION, QueryDiagnosticObserver.Result.MAP_FIRST, 0);
            SavedPlaceCardDiagnosticContext.job(JOB);
            sink.drain();
            assertThat(lines).hasSize(closedCount);
            assertThat(lines.stream().filter(line -> line.contains("\"kind\":\"INVOCATION_END\""))).hasSize(2);
            assertThat(lines.stream().filter(line -> line.contains("\"branch\":\"QUERY_PROJECTION\""))).hasSize(2)
                    .anyMatch(line -> line.contains("\"reason\":\"MAP_FIRST_PROJECTION\""))
                    .anyMatch(line -> line.contains("\"reason\":\"LEGACY_PROJECTION\""));
            // A following request starts with fresh sequence and no restored old job.
            try (var next = observer.open()) { observer.event(QueryDiagnosticObserver.Boundary.OWNER, QueryDiagnosticObserver.Result.NO_JOB, 0); }
            sink.drain();
            assertThat(lines.getLast()).contains("\"job_trace\":\"NOT_BOUND\"", "\"expected\":2", "\"emitted\":2");
        }
    }

    @Test void ownerResolverExceptionIsDistinctFromOrdinaryAbsenceWithoutChangingHttpBytes() {
        for (boolean throwsInternal : List.of(false, true)) {
            List<String> lines = new ArrayList<>();
            try (var sink = sink(lines)) {
                var observer = new SavedPlaceCardQueryApiBootstrapConfiguration().savedQueryDiagnosticObserver(sink);
                var controller = new SavedPlaceCardDetailV2Controller(provider(null),
                        authentication -> { if (throwsInternal) throw new IllegalStateException("PRIVATE_AUTH_CANARY"); return null; },
                        provider(observer));
                var request = new MockHttpServletRequest("GET", "/api/v2/saved-place-cards/" + CARD);
                var response = controller.detail(request, null);
                var baseline = new SavedPlaceCardDetailV2Controller(provider(null), authentication -> null).detail(request, null);
                assertThat(response.getStatusCode()).isEqualTo(baseline.getStatusCode());
                assertThat(response.getBody()).containsExactly(baseline.getBody());
            }
            assertThat(lines).anyMatch(line -> line.contains("\"reason\":\"NO_JOB\""));
            assertThat(lines.stream().filter(line -> line.contains("\"branch\":\"QUERY_OWNER\"")
                    && line.contains("\"reason\":\"UNEXPECTED_INTERNAL\"")))
                    .hasSize(throwsInternal ? 1 : 0).allMatch(line -> line.contains("\"reason\":\"UNEXPECTED_INTERNAL\""));
            assertThat(lines).noneMatch(line -> line.contains("PRIVATE_AUTH_CANARY") || line.contains(OWNER.toString()));
        }
    }

    @Test void beanLookupExceptionIsDistinctFromUnavailableAndKeepsSameHttpResult() {
        List<String> lines = new ArrayList<>();
        try (var sink = sink(lines)) {
            ObjectProvider<GetSavedPlaceCardDetailV2UseCase> details = provider(null);
            when(details.getIfAvailable()).thenThrow(new IllegalStateException("PRIVATE_URL_CANARY"));
            var observer = new SavedPlaceCardQueryApiBootstrapConfiguration().savedQueryDiagnosticObserver(sink);
            var request = new MockHttpServletRequest("GET", "/api/v2/saved-place-cards/" + CARD);
            var response = new SavedPlaceCardDetailV2Controller(details, auth -> OWNER, provider(observer)).detail(request, null);
            var baseline = new SavedPlaceCardDetailV2Controller(provider(null), auth -> OWNER).detail(request, null);
            assertThat(response.getStatusCode()).isEqualTo(baseline.getStatusCode());
            assertThat(response.getBody()).containsExactly(baseline.getBody());
        }
        assertThat(lines).anyMatch(line -> line.contains("\"branch\":\"QUERY_USE_CASE\"") &&
                line.contains("\"reason\":\"UNEXPECTED_INTERNAL\""));
        assertThat(lines).anyMatch(line -> line.contains("\"reason\":\"QUERY_UNAVAILABLE\""))
                .noneMatch(line -> line.contains("PRIVATE_URL_CANARY"));
    }

    @Test void metricSinkFailureDoesNotBecomeWriterLossOrExposeJobOrBranchTags() {
        List<String> lines = new ArrayList<>();
        var registry = new SimpleMeterRegistry();
        try {
            var metrics = new SavedPlaceCardQueryApiBootstrapConfiguration.QueryDiagnosticMetrics(registry);
            try (var sink = new SavedPlaceCardQueryApiBootstrapConfiguration.QueuedSavedQueryDiagnostics(
                    lines::add, metrics::dropped, event -> { metrics.emitted(event); throw new IllegalStateException("RAW_CANARY"); }, 16, false)) {
                var observer = new SavedPlaceCardQueryApiBootstrapConfiguration().savedQueryDiagnosticObserver(sink);
                try (var scope = observer.open()) { SavedPlaceCardDiagnosticContext.job(JOB); }
            }
            assertThat(lines.getLast()).contains("\"expected\":2", "\"emitted\":2", "\"dropped\":0");
            assertThat(registry.getMeters()).isNotEmpty().allSatisfy(meter -> {
                assertThat(meter.getId().getTags()).allMatch(tag ->
                        List.of("kind", "stage", "outcome", "reason").contains(tag.getKey()));
                assertThat(meter.getId().toString()).doesNotContain(JOB.toString(), "job_trace", "invocation_trace", "branch", "RAW_CANARY");
            });
        } finally { registry.close(); }
    }

    @Test void v3OwnerOrBeanExceptionKeepsTheOriginalResponseAndNamesTheActualBoundary() {
        for (boolean ownerFailure : List.of(false, true)) {
            List<String> lines = new ArrayList<>();
            try (var sink = sink(lines)) {
                var observer = new SavedPlaceCardQueryApiBootstrapConfiguration().savedQueryDiagnosticObserver(sink);
                ObjectProvider<GetSavedPlaceCardDetailV3UseCase> details = provider(null);
                if (!ownerFailure) when(details.getIfAvailable()).thenThrow(new IllegalStateException("PRIVATE_BEAN_CANARY"));
                var controller = new SavedPlaceCardDetailV3Controller(details, auth -> {
                    if (ownerFailure) throw new IllegalStateException("PRIVATE_AUTH_CANARY");
                    return OWNER;
                }, provider(observer));
                var request = new MockHttpServletRequest("GET", "/api/v2/saved-place-card-details/" + CARD);
                var response = controller.detail(request, null);
                var baseline = new SavedPlaceCardDetailV3Controller(provider(null), auth -> ownerFailure ? null : OWNER).detail(request, null);
                assertThat(response.getStatusCode()).isEqualTo(baseline.getStatusCode());
                assertThat(response.getBody()).containsExactly(baseline.getBody());
            }
            assertThat(lines).anyMatch(line -> line.contains("\"branch\":\"" + (ownerFailure ? "QUERY_OWNER" : "QUERY_USE_CASE") + "\"")
                    && line.contains("\"reason\":\"UNEXPECTED_INTERNAL\""));
            assertThat(lines).noneMatch(line -> line.contains("PRIVATE_AUTH_CANARY") || line.contains("PRIVATE_BEAN_CANARY")
                    || line.contains(OWNER.toString()) || line.contains(CARD.toString()));
        }
    }

    private static SavedPlaceCardQueryApiBootstrapConfiguration.QueuedSavedQueryDiagnostics sink(List<String> lines) {
        return new SavedPlaceCardQueryApiBootstrapConfiguration.QueuedSavedQueryDiagnostics(lines::add, reason -> {}, 256, false);
    }
    @SuppressWarnings("unchecked") private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class); when(provider.getIfAvailable()).thenReturn(value); return provider;
    }
}
