package com.pinpop.extractionjob.benchmark;

import static org.assertj.core.api.Assertions.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.extraction.application.port.out.*;
import com.pinpop.extraction.application.port.in.AuthorizeDerivedPersistenceUseCase;
import com.pinpop.extraction.application.port.in.DerivedPersistenceAuthorization;
import com.pinpop.extraction.infrastructure.apify.*;
import com.pinpop.extraction.infrastructure.observability.ProviderObservationSink;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class PaidPilotAcquisitionPolicyTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String URL = "https://www.instagram.com/p/ABCde/";
    private static final Instant NOW = Instant.parse("2026-09-27T10:00:00Z");
    private static final BigDecimal CAP = new BigDecimal("0.05");
    private static final String RUN = """
        {"data":{"id":"fixtureRun","status":"SUCCEEDED","buildNumber":"1.2.3",
        "options":{"maxTotalChargeUsd":0.05},"stats":{"restartCount":0,"rebootCount":0,"resurrectCount":0},
        "defaultDatasetId":"fixtureDataset","defaultKeyValueStoreId":"fixtureStore","defaultRequestQueueId":"fixtureQueue"}}
        """;
    private static final String DATA = """
        [{"shortCode":"ABCde","caption":"fixture caption","url":"https://www.instagram.com/p/ABCde/","productType":"feed"}]
        """;
    private static final class Fixture {
        final List<Map<String, Object>> events = new ArrayList<>();
        final List<HttpRequest> sends = new ArrayList<>();
        final PaidPilotAcquisitionPolicy policy;
        final CaptionAcquisition acquisition;
        Fixture(boolean verifiedBilling, String data) {
            PaidPilotJobSignals.Sink sink = (type, fields) -> {
                var event = new LinkedHashMap<String, Object>(fields); event.put("type", type); events.add(event);
            };
            PaidPilotHttpAdmission.Grant grants = (type, fields, key, timeout, cleanup) -> {
                sink.send(type, fields);
                return type.equals("HTTP_REQUEST") ? JSON.valueToTree(Map.of("opId", "fixture-" + fields.get("opSeq"),
                        "holdId", "fixtureHold", "remainingMs", 1000))
                        : JSON.valueToTree(Map.of("allowed", Boolean.TRUE.equals(fields.get("cacheRights"))));
            };
            var endpoints = new PaidPilotEndpointPolicy(Map.of("apify", "fixture", "gemini", "fixture", "kakao", "fixture"),
                    "1.2.3", CAP, "gemini-2.5-flash", 60);
            policy = new PaidPilotAcquisitionPolicy(endpoints,
                    new PaidPilotAcquisitionPolicy.Billing(Set.of("apify", "gemini", "kakao"), true, verifiedBilling),
                    CAP, sink, grants, () -> 0,
                    List.of(new PaidPilotAcquisitionPolicy.Input(URL, true, NOW.plusSeconds(3600))), Clock.fixed(NOW, ZoneOffset.UTC));
            var order = new AtomicInteger();
            var admission = new PaidPilotHttpAdmission(grants, sink, () -> 0, order::incrementAndGet, () -> false);
            ApifyHttpTransport fake = (request, cap) -> {
                sends.add(request);
                String body = request.method().equals("POST") ? RUN : request.method().equals("DELETE") ? "" : data;
                return new BoundedResponse(request.method().equals("DELETE") ? 204 : 200, body.getBytes(StandardCharsets.UTF_8));
            };
            var client = new ApifyClient(ApifyClient.PRODUCTION_BASE_URI,
                    new PaidPilotProviderTransports(admission, policy).apify(fake), JSON,
                    Clock.fixed(NOW, ZoneOffset.UTC), System::nanoTime, ProviderObservationSink.noOp());
            acquisition = policy.wrap(new ApifyCaptionAcquisitionAdapter(client));
        }
        CaptionAcquisitionResult acquire() {
            return acquisition.acquire("fixture", ((InstagramUrlValidation.Valid) InstagramUrlValidation.validate(URL)).url(),
                    new ApifyExecutionContext(new ApifyConfiguration("fixture", "1.2.3", CAP)),
                    CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1);
        }
        Map<String, Object> actor() { return events.stream().filter(e -> e.get("type").equals("ACTOR_SETTLE")).findFirst().orElseThrow(); }
    }

    @Test
    void realApifyLifecycleSettlesHoldAfterFourDeletesAndWaitsForActualDerivedDecision() throws Exception {
        var f = new Fixture(true, DATA); var result = f.acquire();
        assertThat(result.readyForExtraction()).isTrue();
        assertThat(f.sends).hasSize(6);
        assertThat(f.actor()).containsEntry("terminal", true).containsEntry("cleaned", true)
                .containsEntry("upperBoundVerified", true).containsEntry("costMicrousd", null).containsEntry("chargedMicrousd", null);
        assertThat(f.events.stream().map(e -> e.get("type"))).doesNotContain("ACQUISITION_SETTLE");
        assertThatThrownBy(() -> f.policy.authorize("gemini", gemini())).isInstanceOf(IOException.class);
        var expected = new DerivedPersistenceAuthorization(DerivedPersistenceAuthorization.Decision.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,
                DerivedPersistenceAuthorization.POLICY_VERSION);
        AuthorizeDerivedPersistenceUseCase original = new AuthorizeDerivedPersistenceUseCase() {
            public boolean ready() { return true; }
            public DerivedPersistenceAuthorization authorize(Command command) { return expected; }
        };
        assertThat(f.policy.wrap(original).authorize(command(result))).isSameAs(expected);
        assertThat(f.policy.authorize("gemini", gemini())).isEqualTo(PaidPilotHttpAdmission.Operation.GENERATE);
        assertThat(f.events.getLast()).containsEntry("type", "ACQUISITION_SETTLE").containsEntry("public", true)
                .containsEntry("rights", true).containsEntry("cleaned", true).containsEntry("cacheRights", true);
        assertThat(JSON.writeValueAsString(f.events)).doesNotContain("fixture caption", "fixtureRun", URL);
    }

    @Test
    void absentNoOverageEvidenceNeverSettlesActorAsVerifiedOrPermitsDownstream() {
        var f = new Fixture(false, DATA);
        assertThatThrownBy(f::acquire).isInstanceOf(UncheckedIOException.class);
        assertThat(f.sends).hasSize(6); // Production cleanup still ran before refusing downstream.
        assertThat(f.actor()).containsEntry("upperBoundVerified", false).containsEntry("costMicrousd", null);
        assertThatThrownBy(() -> f.policy.authorize("gemini", gemini())).isInstanceOf(IOException.class);
    }

    @Test
    void deniedDatasetKeepsUnknownPublicAndRealCleanupWithoutGrantOrDownstream() {
        var f = new Fixture(true, "[{\"error\":\"private\"}]"); var result = f.acquire();
        assertThat(result.document()).isNull(); assertThat(f.sends).hasSize(6);
        assertThat(f.events.getLast()).containsEntry("type", "ACQUISITION_SETTLE").containsEntry("public", null)
                .containsEntry("cleaned", true).containsEntry("cacheRights", false);
        assertThatThrownBy(() -> f.policy.authorize("gemini", gemini())).isInstanceOf(IOException.class);
    }

    @Test
    void emptyCaptionWaitsForNegativeGrantSoParentReplyIsNotUnsolicited() {
        var f = new Fixture(true, DATA.replace("fixture caption", "")); var result = f.acquire();
        assertThat(result.readyForExtraction()).isFalse();
        assertThat(f.events.getLast()).containsEntry("type", "ACQUISITION_SETTLE").containsEntry("public", true)
                .containsEntry("cacheRights", false);
    }

    private static HttpRequest gemini() {
        return HttpRequest.newBuilder(URI.create("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"))
                .header("x-goog-api-key", "fixture").timeout(Duration.ofSeconds(1)).POST(HttpRequest.BodyPublishers.noBody()).build();
    }
    private static AuthorizeDerivedPersistenceUseCase.Command command(CaptionAcquisitionResult result) {
        var handoff = new LinkedHashMap<String, Object>();
        handoff.put("input", Map.of("platform", "INSTAGRAM", "normalizedUrl", URL, "inputRouteKind", "POST"));
        handoff.put("access", result.access()); handoff.put("document", result.document());
        handoff.put("acquisition", result.acquisition()); handoff.put("cleanup", result.cleanup());
        handoff.put("sourcePreview", result.sourcePreview());
        return new AuthorizeDerivedPersistenceUseCase.Command(
                ((com.pinpop.extraction.application.port.in.InstagramUrlValidation.Valid)
                    com.pinpop.extraction.application.port.in.InstagramUrlValidation.validate(URL)).url(),
                JSON.convertValue(handoff, com.pinpop.extraction.application.port.in.CaptionAcquisitionHandoff.class));
    }
}
