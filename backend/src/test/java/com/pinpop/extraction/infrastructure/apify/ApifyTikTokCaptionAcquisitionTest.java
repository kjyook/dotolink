package com.pinpop.extraction.infrastructure.apify;

import static com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Status.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.ContentType;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Fallback;
import com.pinpop.extraction.application.port.in.TikTokPostUrl;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Route;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Target;
import com.pinpop.extraction.application.port.out.RemoteRunCapacity;
import com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ApifyTikTokCaptionAcquisitionTest {
    private static final Instant NOW = Instant.parse("2026-11-14T00:00:30Z");
    private static final Target POST = normalize("https://www.tiktok.com/@fixture/video/1234");
    private static final String RUN = """
            {"data":{"id":"run123","status":"SUCCEEDED","buildNumber":"0.0.650",
              "finishedAt":"2026-11-14T00:00:00.000Z","usageTotalUsd":0.005,
              "options":{"maxTotalChargeUsd":0.05},"pricingInfo":{"pricingModel":"PAY_PER_EVENT"},
              "stats":{"restartCount":0,"rebootCount":0,"resurrectCount":0},
              "defaultDatasetId":"data123","defaultKeyValueStoreId":"kv123","defaultRequestQueueId":"queue123"}}
            """;

    @Test void usesOneCreateAndReadsOnlyCanonicalCaptionAfterBillingAndCleanup() throws Exception {
        try (var stub = new ApifyStubServer()) {
            stub.enqueue(201, RUN);
            stub.enqueue(200, RUN);
            stub.enqueue(200, """
                    [{"id":"1234","isSlideshow":true,"text":"  캡션 📍\\n","videoMeta":{"coverUrl":"https://p16-common-sign.tiktokcdn.com/cover?sig=a"}}]
                    """);
            for (int i = 0; i < 4; i++) stub.enqueueNoContent();
            var confirmed = new AtomicReference<Boolean>();
            var result = client(stub, confirmed).acquire(POST, null, authority(), ApifyTikTokCaptionAcquisitionTest::normalize);
            assertThat(result.status()).isEqualTo(ACQUIRED);
            assertThat(result.observation().caption()).isEqualTo("  캡션 📍\n");
            assertThat(result.observation().previewUrl()).endsWith("?sig=a");
            assertThat(confirmed.get()).isTrue();
            var requests = stub.requests();
            assertThat(requests.stream().filter(request -> request.method().equals("POST"))).hasSize(1);
            var create = requests.getFirst();
            assertThat(create.uri().getPath()).endsWith("/acts/clockworks~tiktok-scraper/runs");
            assertThat(create.uri().getQuery()).contains("build=0.0.650", "maxTotalChargeUsd=0.05", "restartOnError=false");
            var input = JsonMapper.builder().build().readTree(create.body());
            assertThat(input.path("postURLs").get(0).stringValue()).isEqualTo(POST.normalizedUrl());
            assertThat(input.path("shouldDownloadVideos").booleanValue()).isFalse();
            assertThat(input.path("downloadSubtitlesOptions").stringValue()).isEqualTo("NEVER_DOWNLOAD_SUBTITLES");
            assertThat(requests.stream().filter(request -> request.method().equals("DELETE"))).hasSize(4);
        }
    }

    @Test void unconfirmedBillingPreventsDatasetAndRetainsCapacityAfterCleanup() throws Exception {
        try (var stub = new ApifyStubServer()) {
            stub.enqueue(201, RUN);
            stub.enqueue(200, RUN.replace("0.005", "null"));
            for (int i = 0; i < 4; i++) stub.enqueueNoContent();
            var confirmed = new AtomicReference<Boolean>();
            var result = client(stub, confirmed).acquire(POST, null, authority(), ApifyTikTokCaptionAcquisitionTest::normalize);
            assertThat(result.status()).isEqualTo(TERMINATION_UNKNOWN);
            assertThat(result.observation()).isNull();
            assertThat(confirmed.get()).isFalse();
            assertThat(stub.requests()).noneMatch(request -> request.uri().getPath().endsWith("/items"));
        }
    }

    @Test void cleanupFailureSuppressesAValidCaption() throws Exception {
        try (var stub = new ApifyStubServer()) {
            stub.enqueue(201, RUN);
            stub.enqueue(200, RUN);
            stub.enqueue(200, "[{\"id\":\"1234\",\"isSlideshow\":false,\"text\":\"\"}]");
            stub.enqueue(500, "{}");
            stub.enqueue(500, "{}");
            for (int i = 0; i < 3; i++) stub.enqueueNoContent();
            var confirmed = new AtomicReference<Boolean>();
            assertThat(client(stub, confirmed).acquire(POST, null, authority(), ApifyTikTokCaptionAcquisitionTest::normalize).status()).isEqualTo(TERMINATION_UNKNOWN);
            assertThat(confirmed.get()).isFalse();
        }
    }

    @Test void aChangedStorageIdInTheCostReadKeepsTheOriginalCleanupTargets() throws Exception {
        try (var stub = new ApifyStubServer()) {
            stub.enqueue(201, RUN);
            stub.enqueue(200, RUN.replace("data123", "otherDataset"));
            for (int i = 0; i < 4; i++) stub.enqueueNoContent();
            var confirmed = new AtomicReference<Boolean>();
            var result = client(stub, confirmed).acquire(POST, null, authority(), ApifyTikTokCaptionAcquisitionTest::normalize);

            assertThat(result.status()).isEqualTo(TERMINATION_UNKNOWN);
            assertThat(result.observation()).isNull();
            assertThat(confirmed.get()).isFalse();
            assertThat(stub.requests()).noneMatch(request -> request.uri().getPath().endsWith("/items"));
            assertThat(stub.requests().stream().filter(request -> request.method().equals("DELETE"))
                    .map(request -> request.uri().getPath())).containsExactly(
                            "/v2/datasets/data123", "/v2/key-value-stores/kv123", "/v2/request-queues/queue123", "/v2/actor-runs/run123");
        }
    }

    @Test void cleanupWaitsForAConsistentTerminalSnapshotBeforeDeletingStorage() throws Exception {
        try (var stub = new ApifyStubServer()) {
            var conflicting = RUN.replace("data123", "otherDataset");
            stub.enqueue(201, RUN.replace("SUCCEEDED", "RUNNING"));
            stub.enqueue(200, conflicting);
            stub.enqueue(200, conflicting);
            for (int i = 0; i < 3; i++) stub.enqueue(200, conflicting);
            var confirmed = new AtomicReference<Boolean>();
            var result = client(stub, confirmed).acquire(POST, null, authority(), ApifyTikTokCaptionAcquisitionTest::normalize);

            assertThat(result.status()).isEqualTo(TERMINATION_UNKNOWN);
            assertThat(result.observation()).isNull();
            assertThat(confirmed.get()).isFalse();
            assertThat(stub.requests().stream().map(request -> request.uri().getPath())).containsExactly(
                    "/v2/acts/clockworks~tiktok-scraper/runs", "/v2/actor-runs/run123", "/v2/actor-runs/run123/abort",
                    "/v2/actor-runs/run123", "/v2/actor-runs/run123", "/v2/actor-runs/run123");
            assertThat(stub.requests()).noneMatch(request -> request.method().equals("DELETE"));
        }
    }

    @Test void conflictingPricingOnCreateCannotBeReplacedByALaterPriceModel() throws Exception {
        try (var stub = new ApifyStubServer()) {
            stub.enqueue(201, RUN.replace("PAY_PER_EVENT", "FREE"));
            for (int i = 0; i < 4; i++) stub.enqueueNoContent();
            var confirmed = new AtomicReference<Boolean>();
            var result = client(stub, confirmed).acquire(POST, null, authority(), ApifyTikTokCaptionAcquisitionTest::normalize);

            assertThat(result.status()).isEqualTo(TERMINATION_UNKNOWN);
            assertThat(result.observation()).isNull();
            assertThat(confirmed.get()).isFalse();
            assertThat(stub.requests().stream().map(ApifyStubServer.RecordedRequest::method))
                    .containsExactly("POST", "DELETE", "DELETE", "DELETE", "DELETE");
        }
    }

    @Test void actorCannotReplaceAConfirmedPhotoWithVideoOnAVideoRoute() throws Exception {
        try (var stub = new ApifyStubServer()) {
            stub.enqueue(201, RUN);
            stub.enqueue(200, RUN);
            stub.enqueue(200, "[" + """
                    {"id":"1234","isSlideshow":false,"text":"fixture"}
                    """ + "]");
            for (int i = 0; i < 4; i++) stub.enqueueNoContent();
            var cleaned = new AtomicReference<Boolean>();
            var result = client(stub, cleaned).acquire(POST, ContentType.PHOTO, authority(),
                    ApifyTikTokCaptionAcquisitionTest::normalize);
            assertThat(result.status()).isEqualTo(WRONG_TARGET);
            assertThat(result.observation()).isNull();
            assertThat(cleaned.get()).isTrue();
        }
    }

    private static Fallback authority() {
        return new Fallback(UUID.randomUUID().toString(), "local-fixture", new BigDecimal("0.05"),
                NOW.plusSeconds(1), NOW.plusSeconds(96), () -> true);
    }

    private static ApifyTikTokCaptionAcquisition client(ApifyStubServer stub, AtomicReference<Boolean> confirmed) {
        RemoteRunCapacity capacity = (ticket, remaining) -> new RemoteRunCapacity.Permit() {
            @Override public boolean start() { return true; }
            @Override public void notCreated() { }
            @Override public void finish(boolean success) { confirmed.set(success); }
            @Override public void close() { }
        };
        return new ApifyTikTokCaptionAcquisition(stub.baseUri(),
                new JdkApifyHttpTransport(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()),
                Clock.fixed(NOW, ZoneOffset.UTC), System::nanoTime, capacity, ProviderUsageObserver.noop());
    }
    private static Target normalize(String raw) {
        var parsed = TikTokPostUrl.parse(raw).orElse(null);
        return parsed instanceof TikTokPostUrl.Post post
                ? new Target(post.normalizedUrl(), Route.valueOf(post.route().name()), post.postId()) : null;
    }

}
