package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.in.NaverExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import com.pinpop.extractionjob.application.port.out.ExtractionJobStore;
import com.pinpop.extractionjob.domain.ExtractionJobOperation;
import com.pinpop.extractionjob.domain.ExtractionJobRecord;
import com.pinpop.extractionjob.domain.ExtractionJobStatus;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.opsobservability.application.port.in.RuntimeTelemetry;
import com.pinpop.opsobservability.application.service.RuntimeTelemetryService;
import com.pinpop.opsobservability.infrastructure.telemetry.OtelRuntimeSignalSink;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class NaverExtractionAdmissionObservationTest {
    private static final Instant NOW = Instant.parse("2026-11-04T00:00:00Z");
    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID SESSION = UUID.randomUUID();
    private static final UUID REQUEST = UUID.randomUUID();
    private static final UUID GRANT = UUID.randomUUID();
    private static final UUID JOB = UUID.randomUUID();
    private static final UUID EPOCH = UUID.randomUUID();
    private static final String PRIVATE = "private-content-credential-sentinel";
    private static final String URL = "https://www.instagram.com/reel/DiagFixture/?token=" + PRIVATE;
    private static final ExtractionJobRecord RECORD = new ExtractionJobRecord(JOB, OWNER,
            ExtractionJobStatus.QUEUED, 1, 1, NOW, NOW.plusSeconds(900), NOW.plusSeconds(86400),
            NOW.plusSeconds(172800), null, null, null, null, null, false,
            ExtractionResultProfile.NAVER_V1, EPOCH, false, null);

    @ParameterizedTest
    @EnumSource(Request.class)
    void acceptedAdmissionEmitsOneMetricAndSdkSpanAndCorrelatedLog(Request request) {
        try (var fixture = new Fixture()) {
            fixture.admit(new ExtractionJobStore.Accepted(RECORD));
            fixture.runner(fixture.telemetry).run(context -> {
                assertThat(context).hasNotFailed();
                var parent = fixture.telemetry.begin(RuntimeTelemetry.Operation.HTTP_REQUEST,
                        new RuntimeTelemetry.Fields("http", "request", null, "fast_write"), null, true);
                try (var active = parent.activate()) {
                    assertThat(request.invoke(context.getBean(NaverExtractionJobUseCase.class), URL))
                            .isEqualTo(new ExtractionJobUseCase.Found(RECORD.project(NOW), true));
                }
                parent.finish("good");
                fixture.sink.flush();
                fixture.assertAdmission(request, "accepted");
                var admission = fixture.spans.stream().filter(s -> s.getName().equals("async.admission"))
                        .toList();
                assertThat(admission).hasSize(1);
                var span = admission.getFirst();
                assertThat(span.getTraceId()).isEqualTo(parent.traceparent().substring(3, 35));
                assertThat(span.getParentSpanId()).isEqualTo(parent.traceparent().substring(36, 52));
                assertThat(span.getAttributes().get(AttributeKey.stringKey("outcome"))).isEqualTo("accepted");
                var accepted = fixture.logs.stream()
                        .filter(l -> l.getBodyValue().asString().equals("job_accepted")).toList();
                assertThat(accepted).hasSize(1);
                assertThat(accepted.getFirst().getSpanContext().getTraceId()).isEqualTo(span.getTraceId());
                assertThat(accepted.getFirst().getSpanContext().getSpanId()).isEqualTo(span.getSpanId());
                fixture.assertPrivateDataAbsent();
            });
        }
    }

    @ParameterizedTest
    @EnumSource(Request.class)
    void replayAndStoreRejectionKeepTheirOutcomeWithoutAcceptedLog(Request request) {
        try (var fixture = new Fixture()) {
            when(fixture.store.admit(any())).thenReturn(new ExtractionJobStore.Replay(RECORD),
                    new ExtractionJobStore.Rejected(ExtractionJobUseCase.Reason.RATE_LIMITED, true));
            fixture.runner(fixture.telemetry).run(context -> {
                assertThat(context).hasNotFailed();
                var service = context.getBean(NaverExtractionJobUseCase.class);
                assertThat(request.invoke(service, URL))
                        .isEqualTo(new ExtractionJobUseCase.Found(RECORD.project(NOW), true));
                assertThat(request.invoke(service, URL))
                        .isEqualTo(new ExtractionJobUseCase.Rejected(ExtractionJobUseCase.Reason.RATE_LIMITED, true));
                fixture.sink.flush();
                verify(fixture.store, org.mockito.Mockito.times(2)).admit(any());
                verifyNoMoreInteractions(fixture.store);
                fixture.assertMetric("replay");
                fixture.assertMetric("rejected");
                assertThat(fixture.metrics.find("pinpop.extraction.jobs.stage").timers()).hasSize(2);
                assertThat(fixture.spans).hasSize(2);
                assertThat(fixture.spans).allSatisfy(span -> assertThat(span.getName()).isEqualTo("async.admission"));
                assertThat(fixture.spans).extracting(s -> s.getAttributes().get(AttributeKey.stringKey("outcome")))
                        .containsExactlyInAnyOrder("replay", "rejected");
                assertThat(fixture.logs).isEmpty();
                fixture.assertPrivateDataAbsent();
            });
        }
    }

    @ParameterizedTest
    @EnumSource(Request.class)
    void earlyRejectionDoesNotCallStoreOrEmitAdmission(Request request) {
        try (var fixture = new Fixture()) {
            fixture.runner(fixture.telemetry).run(context -> {
                assertThat(context).hasNotFailed();
                // Invalid URL for create/share; invalid parent ID for retry.
                assertThat(request.invoke(context.getBean(NaverExtractionJobUseCase.class), "invalid-" + PRIVATE))
                        .isEqualTo(new ExtractionJobUseCase.Rejected(ExtractionJobUseCase.Reason.REQUEST_INVALID));
                fixture.sink.flush();
                verifyNoMoreInteractions(fixture.store);
                assertThat(fixture.metrics.getMeters()).isEmpty();
                assertThat(fixture.spans).isEmpty();
                assertThat(fixture.logs).isEmpty();
            });
        }
    }

    @ParameterizedTest
    @EnumSource(Request.class)
    void observationExceptionCannotChangeCommittedResultOrRepeatAdmission(Request request) {
        try (var fixture = new Fixture()) {
            fixture.admit(new ExtractionJobStore.Accepted(RECORD));
            var throwing = mock(RuntimeTelemetry.class);
            doThrow(new IllegalStateException(PRIVATE)).when(throwing)
                    .completed(any(), any(), eq("accepted"), anyLong());
            fixture.runner(throwing).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(request.invoke(context.getBean(NaverExtractionJobUseCase.class), URL))
                        .isEqualTo(new ExtractionJobUseCase.Found(RECORD.project(NOW), true));
                fixture.assertAdmission(request, "accepted");
                verify(throwing).completed(eq(RuntimeTelemetry.Operation.ASYNC_ADMISSION),
                        eq(RuntimeTelemetry.Fields.job("admission")), eq("accepted"), anyLong());
                fixture.sink.flush();
                assertThat(fixture.spans).isEmpty();
                assertThat(fixture.logs).isEmpty();
                fixture.assertPrivateDataAbsent();
            });
        }
    }

    @ParameterizedTest
    @EnumSource(Request.class)
    void missingTelemetryAndExportOffPreserveBusinessAndMetrics(Request request) {
        for (boolean missing : new boolean[] {true, false}) {
            try (var fixture = new Fixture(); var off = new OtelRuntimeSignalSink(
                    "pinpop-api", "fixture", "prod", 1, "", "", null, false)) {
                fixture.admit(new ExtractionJobStore.Accepted(RECORD));
                fixture.runner(missing ? null : new RuntimeTelemetryService(off, false)).run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(request.invoke(context.getBean(NaverExtractionJobUseCase.class), URL))
                            .isEqualTo(new ExtractionJobUseCase.Found(RECORD.project(NOW), true));
                    fixture.assertAdmission(request, "accepted");
                    off.flush();
                    fixture.sink.flush();
                    assertThat(fixture.spans).isEmpty();
                    assertThat(fixture.logs).isEmpty();
                });
            }
        }
    }

    private enum Request {
        CREATE, SHARE, RETRY;

        ExtractionJobUseCase.Result invoke(NaverExtractionJobUseCase service, String url) {
            return switch (this) {
                case CREATE -> service.create(new ExtractionJobUseCase.CreateCommand(
                        OWNER, SESSION, url, REQUEST, null, ExtractionResultProfile.NAVER_V1));
                case SHARE -> service.createFromExtension(new ExtractionJobUseCase.ExtensionCreateCommand(
                        OWNER, SESSION, GRANT, 1, null, null, url, REQUEST, ExtractionResultProfile.NAVER_V1));
                case RETRY -> service.retry(new ExtractionJobUseCase.RetryCommand(OWNER, SESSION,
                        URL.equals(url) ? JOB : null, REQUEST, null, ExtractionResultProfile.NAVER_V1));
            };
        }

        ExtractionJobOperation operation() {
            return switch (this) {
                case CREATE -> ExtractionJobOperation.HOST_CREATE;
                case SHARE -> ExtractionJobOperation.EXTENSION_CREATE;
                case RETRY -> ExtractionJobOperation.RETRY;
            };
        }
    }

    private static final class Fixture implements AutoCloseable {
        final ExtractionJobStore store = mock(ExtractionJobStore.class);
        final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        final Collection<SpanData> spans = new CopyOnWriteArrayList<>();
        final Collection<LogRecordData> logs = new CopyOnWriteArrayList<>();
        final OtelRuntimeSignalSink sink = new OtelRuntimeSignalSink(Resource.empty(), 1, new SpanExporter() {
            public CompletableResultCode export(Collection<SpanData> batch) { spans.addAll(batch); return CompletableResultCode.ofSuccess(); }
            public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
            public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
        }, new LogRecordExporter() {
            public CompletableResultCode export(Collection<LogRecordData> batch) { logs.addAll(batch); return CompletableResultCode.ofSuccess(); }
            public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
            public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
        });
        final RuntimeTelemetry telemetry = new RuntimeTelemetryService(sink, true);

        ApplicationContextRunner runner(RuntimeTelemetry traces) {
            var runner = new ApplicationContextRunner()
                    .withUserConfiguration(ExtractionJobApiBootstrapConfiguration.class)
                    .withBean(ExtractionJobStore.class, () -> store)
                    .withBean(ExtractionDigestKeys.class, () -> new InMemoryExtractionDigestKeys(Map.of("v1", new byte[32]), "v1"))
                    .withBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC))
                    .withBean(MeterRegistry.class, () -> metrics)
                    .withPropertyValues("spring.profiles.active=api", "pinpop.extraction-jobs.enabled=true",
                            "pinpop.extraction-jobs.accepting-enabled=true", "pinpop.extraction-jobs.delivery-enabled=true",
                            "pinpop.extraction-jobs.retention-authorized=true",
                            "pinpop.extraction-jobs.retention-profile=private-extraction-result-24h-v1",
                            "pinpop.paid-extraction.enabled=true", "pinpop.placeresolution.naver.enabled=true");
            return traces == null ? runner : runner.withBean(RuntimeTelemetry.class, () -> traces);
        }

        void admit(ExtractionJobStore.Admission result) { when(store.admit(any())).thenReturn(result); }

        void assertAdmission(Request request, String outcome) {
            var command = org.mockito.ArgumentCaptor.forClass(ExtractionJobStore.AdmissionCommand.class);
            verify(store).admit(command.capture());
            verifyNoMoreInteractions(store);
            assertThat(command.getValue().operation()).isEqualTo(request.operation());
            assertThat(command.getValue().caller().resultProfile()).isEqualTo(ExtractionResultProfile.NAVER_V1);
            assertThat(command.getValue().acceptingNaverNew()).isTrue();
            assertMetric(outcome);
            assertThat(metrics.find("pinpop.extraction.jobs.stage").timers()).hasSize(1);
        }

        void assertMetric(String outcome) {
            var timer = metrics.find("pinpop.extraction.jobs.stage").tags("role", "api", "stage", "admission_commit",
                    "profile", "NAVER_V1", "outcome", outcome).timer();
            assertThat(timer).isNotNull();
            assertThat(timer.count()).isEqualTo(1);
            assertThat(timer.totalTime(java.util.concurrent.TimeUnit.NANOSECONDS)).isNotNegative();
        }

        void assertPrivateDataAbsent() {
            String observed = spans.toString() + logs + metrics.getMeters().stream().map(m -> m.getId().toString()).toList();
            assertThat(observed).doesNotContain(PRIVATE, URL, OWNER.toString(), SESSION.toString(), REQUEST.toString(),
                    GRANT.toString(), JOB.toString(), EPOCH.toString(), "DiagFixture");
        }

        public void close() { sink.close(); metrics.close(); }
    }
}
