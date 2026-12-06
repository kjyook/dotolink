package com.pinpop.extraction.infrastructure.youtube;

import com.pinpop.extraction.application.port.in.YoutubeAskAcquisitionUseCase.Command;
import com.pinpop.extraction.application.port.in.YoutubeAskAcquisitionUseCase.Stage;
import com.pinpop.extraction.application.port.in.YoutubeAskAcquisitionUseCase.Status;
import com.pinpop.extraction.application.port.in.YoutubeAskAcquisitionUseCase.VisitType;
import com.pinpop.extraction.application.port.out.YoutubeAskExchange.NormalizeText;
import com.pinpop.extraction.application.service.YoutubeAskAcquisitionService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class YoutubeAskAcquisitionTest {
    private static final String VIDEO = "TESTONLY001";
    private static final String META = "/youtube/v3/videos";
    private static final String NEXT = "/youtubei/v1/next";
    private static final String ASK = "/youtubei/v1/get_panel";
    private static final String PUBLIC = fixture("public-video.json");
    private static final String LOGGED_IN = """
            "responseContext":{"mainAppWebResponseContext":{"loggedOut":false}},
            "currentVideoEndpoint":{"watchEndpoint":{"videoId":"TESTONLY001"}}
            """;
    private static final String READY = "{" + LOGGED_IN + """
            ,"engagementPanels":[{"engagementPanelSectionListRenderer":{"targetId":"PAyouchat",
              "sendUserQueryCommand":{"innertubeCommand":{"continuationCommand":
                {"request":"CONTINUATION_REQUEST_TYPE_GET_PANEL","token":"SYNTHETIC"}}}}}]}
            """;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final List<Stage> reservations = new ArrayList<>();
    private final AtomicLong nanos = new AtomicLong();
    private final CountDownLatch questionSent = new CountDownLatch(1);
    private final CountDownLatch finishQuestion = new CountDownLatch(1);
    private HttpServer server;
    private HttpClient client;
    private volatile String metadata = PUBLIC;
    private volatile String bootstrap = READY;
    private volatile int bootstrapStatus = 200;
    private volatile boolean loseAnswer;
    private volatile boolean stallAnswer;
    private volatile String answer = answer("{\"places\":[]}");

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(META, exchange -> respond(exchange, 200, metadata));
        server.createContext(NEXT, exchange -> respond(exchange, bootstrapStatus, bootstrap));
        server.createContext(ASK, exchange -> {
            if (stallAnswer) {
                try (exchange) {
                    record(exchange);
                    exchange.sendResponseHeaders(200, 0);
                    exchange.getResponseBody().write('{');
                    exchange.getResponseBody().flush();
                    questionSent.countDown();
                    try {
                        finishQuestion.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
            } else if (loseAnswer) {
                record(exchange);
                exchange.close();
            } else {
                respond(exchange, 200, answer);
            }
        });
        server.start();
        client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @AfterEach
    void stop() {
        finishQuestion.countDown();
        server.stop(0);
        client.close();
    }

    @Test
    void bindsTheSameVideoToOneQuestionAndSeparatesMetadataCredentials() {
        answer = answer("""
                {"places":[{"name":"카페봄 성수점","region":"성수동","visit_type":"PAST_MENTION"},
                           {"name":"빵집달"}]}
                """);
        var result = acquire(null);
        assertThat(result.status()).isEqualTo(Status.PLACES);
        assertThat(result.places()).hasSize(2);
        assertThat(result.places().getFirst().branchHint()).isEqualTo("성수점");
        assertThat(result.places().getFirst().region()).isEqualTo("성수동");
        assertThat(result.places().getFirst().visitType()).isEqualTo(VisitType.PAST_MENTION);
        assertThat(result.places().get(1).region()).isNull();
        assertThat(reservations).containsExactly(Stage.METADATA, Stage.BOOTSTRAP, Stage.QUESTION);
        assertPaths(META, NEXT, ASK);
        assertThat(requests.getFirst().cookie()).isNull();
        assertThat(requests.getFirst().authorization()).isNull();
        assertThat(requests.getFirst().metadataKey()).isEqualTo("synthetic-metadata-key");
        assertThat(requests.get(1).metadataKey()).isNull();
        assertThat(requests.get(1).authorization()).startsWith("SAPISIDHASH ");
        assertThat(requests.get(1).body().path("videoId").asText()).isEqualTo(VIDEO);
        assertThat(requests.get(2).body().path("continuation").asText()).isEqualTo("SYNTHETIC");
        assertThat(requests.get(2).body().path("context").path("client").path("originalUrl").asText())
                .endsWith(VIDEO);
    }

    @Test
    void unknownOrRestrictedMetadataDoesNotContactAsk() {
        metadata = PUBLIC.replace(VIDEO, "TESTONLY002");
        assertThat(acquire(null).status()).isEqualTo(Status.UNAVAILABLE);
        metadata = PUBLIC.replace("public", "unlisted");
        assertThat(acquire(null).status()).isEqualTo(Status.UNSUPPORTED);
        metadata = PUBLIC.replace("\"none\"", "\"live\"");
        assertThat(acquire(null).status()).isEqualTo(Status.UNSUPPORTED);
        metadata = PUBLIC.replace("\"contentDetails\": {}", "\"contentDetails\":{\"contentRating\":{\"ytRating\":\"ytAgeRestricted\"}}");
        assertThat(acquire(null).status()).isEqualTo(Status.UNSUPPORTED);
        metadata = "{}";
        assertThat(acquire(null).status()).isEqualTo(Status.UNAVAILABLE);
        assertPaths(META, META, META, META, META);
    }

    @Test
    void missingRecognizedPanelDiffersFromMalformedResponseAndWrongTarget() {
        bootstrap = "{" + LOGGED_IN + ",\"engagementPanels\":[]}";
        assertThat(acquire(null).status()).isEqualTo(Status.UNSUPPORTED);
        bootstrap = "{" + LOGGED_IN + "}";
        assertThat(acquire(null).status()).isEqualTo(Status.UNAVAILABLE);
        bootstrap = READY.replace(VIDEO, "TESTONLY002");
        assertThat(acquire(null).status()).isEqualTo(Status.UNAVAILABLE);
        assertPaths(META, NEXT, META, NEXT, META, NEXT);
    }

    @Test
    void stopsOnExplicitLogoutButDoesNotTreat403Or429AsExpiry() {
        bootstrap = READY.replace("false", "true");
        assertThat(acquire(null).status()).isEqualTo(Status.SESSION_EXPIRED);
        bootstrapStatus = 403;
        assertThat(acquire(null).status()).isEqualTo(Status.UNAVAILABLE);
        bootstrapStatus = 429;
        assertThat(acquire(null).status()).isEqualTo(Status.RATE_LIMITED);
        assertPaths(META, NEXT, META, NEXT, META, NEXT);
    }

    @Test
    void expiredBudgetRevokedAuthorizationOrRefusedReservationPreventQuestion() {
        assertThat(service(null).acquire(new Command(VIDEO, Duration.ofSeconds(3), () -> false, () -> true, () -> false,
                stage -> true)).status()).isEqualTo(Status.NOT_AUTHORIZED);
        assertThat(requests).isEmpty();

        var refused = service(null).acquire(command(stage -> stage != Stage.QUESTION));
        assertThat(refused.status()).isEqualTo(Status.UNAVAILABLE);
        var expired = service(null).acquire(command(stage -> {
            if (stage == Stage.QUESTION) nanos.set(Duration.ofSeconds(10).toNanos());
            return true;
        }));
        assertThat(expired.status()).isEqualTo(Status.DEADLINE);
        assertPaths(META, NEXT, META, NEXT);
    }

    @Test
    void publicListingAloneCannotAuthorizeOperatingAccountAccess() {
        var command = new Command(VIDEO, Duration.ofSeconds(3), () -> true, () -> false, () -> false,
                stage -> true);
        assertThat(service(null).acquire(command).status()).isEqualTo(Status.UNSUPPORTED);
        assertPaths(META);
    }

    @Test
    void requiresPermissionEvenAfterReservingTheQuestion() {
        var active = new AtomicBoolean(true);
        var command = new Command(VIDEO, Duration.ofSeconds(3), active::get, () -> true, () -> false,
                stage -> {
                    if (stage == Stage.QUESTION) active.set(false);
                    return true;
                });
        assertThat(service(null).acquire(command).status()).isEqualTo(Status.NOT_AUTHORIZED);
        assertPaths(META, NEXT);
    }

    @Test
    void rechecksTheDeadlineAfterTheLastAccessDecision() {
        var reserved = new AtomicBoolean(false);
        var command = new Command(VIDEO, Duration.ofSeconds(3), () -> true, () -> {
            if (reserved.get()) nanos.set(Duration.ofSeconds(4).toNanos());
            return true;
        }, () -> false, stage -> {
            if (stage == Stage.QUESTION) reserved.set(true);
            return true;
        });
        assertThat(service(null).acquire(command).status()).isEqualTo(Status.DEADLINE);
        assertPaths(META, NEXT);
    }

    @Test
    void malformedContinuationNeverPostsAQuestion() {
        bootstrap = READY.replace("\"token\":\"SYNTHETIC\"", "\"token\":1");
        assertThat(acquire(null).status()).isEqualTo(Status.UNAVAILABLE);
        assertPaths(META, NEXT);
    }

    @Test
    void aBodyThatStallsAfterHeadersTimesOutWithoutResubmission() {
        stallAnswer = true;
        var command = new Command(VIDEO, Duration.ofSeconds(1), () -> true, () -> true, () -> false,
                stage -> true);
        var result = service(null).acquire(command);
        assertThat(questionSent.getCount()).isZero();
        assertThat(result.status()).isEqualTo(Status.OUTCOME_UNKNOWN);
        assertPaths(META, NEXT, ASK);
    }

    @Test
    void commonRegionFromOutsideAJsonRowDoesNotProvidePlaceEvidence() {
        answer = answer("""
                {"places":[{"name":"카페봄","collection_region":"성수동"},
                           {"name":"빵집달","collection_region":"성수동"}]}
                """);
        var result = acquire(null);
        assertThat(result.status()).isEqualTo(Status.PLACES);
        assertThat(result.places()).extracting(place -> place.region()).containsExactly(null, null);
    }

    @Test
    void lostQuestionResponseIsNeverResubmitted() {
        loseAnswer = true;
        assertThat(acquire(null).status()).isEqualTo(Status.OUTCOME_UNKNOWN);
        assertPaths(META, NEXT, ASK);
    }

    @ParameterizedTest
    @ValueSource(strings = {"영상에 나온 장소를 정리해 드릴게요", "{\"places\":[", "세 곳입니다. ① 카페봄 ② 빵집달",
            "열두 곳입니다. ① 카페봄 ② 빵집달",
            "스물 두 곳입니다. ① 카페봄 ② 빵집달 이상입니다.",
            "백 두 곳입니다. ① 카페봄 ② 빵집달",
            "방문한 곳: ① 카페봄 이상입니다.\n아직 나머지를 확인하고 있습니다.",
            "{\"places\":[]} {\"places\":[]}"})
    void incompleteResponseDoesNotTriggerNormalization(String text) {
        answer = answer(text);
        assertThat(acquire((ignored, budget) -> {
            throw new AssertionError("Incomplete text must not be normalized");
        }).status()).isEqualTo(Status.INSUFFICIENT_CONTENT);
        assertPaths(META, NEXT, ASK);
    }

    @Test
    void preservesNamesBeforeDescriptionsWithoutAcceptingPartialNames() {
        answer = answer("두 곳입니다. ① **카페봄** - 성수동에 있는 카페입니다. ② 빵집달 - 강남에 있는 빵집입니다.");
        String places = """
                {"places":[{"name":"카페봄"},{"name":"빵집달"}]}
                """;
        var result = acquire((input, budget) -> places);
        assertThat(result.status()).isEqualTo(Status.PLACES);
        assertThat(result.places()).extracting(place -> place.name()).containsExactly("카페봄", "빵집달");
        assertThat(acquire((input, budget) -> places.replace("카페봄", "카페")).status())
                .isEqualTo(Status.INSUFFICIENT_CONTENT);
        answer = answer("두 곳입니다. ① 카페봄 - 성수점 ② 빵집달");
        assertThat(acquire((input, budget) -> places).status()).isEqualTo(Status.INSUFFICIENT_CONTENT);
        answer = answer("두 곳입니다. ① 카페봄 - 성수점 - 성수동에 있는 카페입니다. ② 빵집달");
        assertThat(acquire((input, budget) -> places).status()).isEqualTo(Status.INSUFFICIENT_CONTENT);
        assertThat(acquire((input, budget) -> places.replace("카페봄", "카페봄 - 성수점")).status())
                .isEqualTo(Status.PLACES);
    }

    @Test
    void recognizesACompleteCompoundCount() {
        String text = IntStream.rangeClosed(1, 12).mapToObj(i -> i + ". 카페" + i)
                .collect(Collectors.joining("\n", "열두 곳입니다.\n", ""));
        assertThat(new YoutubeAskPlaceReader().read(text).kind())
                .isEqualTo(com.pinpop.extraction.application.port.out.YoutubeAskExchange.Kind.NEEDS_NORMALIZATION);
        assertThat(new YoutubeAskPlaceReader().read("방문한 곳: ① 카페봄 ② 빵집달 이상입니다.").kind())
                .isEqualTo(com.pinpop.extraction.application.port.out.YoutubeAskExchange.Kind.NEEDS_NORMALIZATION);
    }

    @Test
    void multipleOrUnfinishedMessagesCannotTurnIntoCompleteOrEmptyAnswer() {
        answer = answer("{\"places\":[]}").replace("\"text\":", "\"isStreaming\":true,\"text\":");
        assertThat(acquire(null).status()).isEqualTo(Status.INSUFFICIENT_CONTENT);
        var mixed = YoutubeAskHttpExchange.JSON.createObjectNode();
        var messages = mixed.putObject("onResponseReceivedCommand").putObject("listMutationCommand")
                .putArray("entries");
        messages.addObject().putObject("youChatItemViewModel").putObject("text").put("content", "{\"places\":[");
        messages.addObject().putObject("youChatItemViewModel").putObject("text").put("content", "]}");
        answer = mixed.toString();
        assertThat(acquire(null).status()).isEqualTo(Status.INSUFFICIENT_CONTENT);
    }

    @Test
    void conditionsOneNormalizationOnACompleteListAndChecksEvidencePerPlace() {
        String text = "서울 성수동에서 두 곳입니다. ① 카페봄 성수점; 지역: 성수동; 키워드: 조용한, 주차 ② 빵집달";
        answer = answer(text);
        var calls = new AtomicInteger();
        var result = acquire((input, budget) -> {
            assertThat(input).isEqualTo(text);
            calls.incrementAndGet();
            return """
                    {"places":[{"name":"카페봄 성수점","region":"성수동","keywords":["조용한","주차","신규"]},
                               {"name":"빵집달","region":"성수동","address_hint":"새로 만든 주소"}]}
                    """;
        });
        assertThat(calls).hasValue(1);
        assertThat(result.status()).isEqualTo(Status.PLACES);
        assertThat(result.places().getFirst().branchHint()).isEqualTo("성수점");
        assertThat(result.places().getFirst().region()).isEqualTo("성수동");
        assertThat(result.places().get(1).region()).isNull();
        assertThat(result.places().get(1).addressHint()).isNull();
        assertThat(result.places().getFirst().keywords()).containsExactly("조용한", "주차");
        assertThat(acquire((input, budget) -> """
                {"places":[{"name":"카페봄 성수점"},{"name":"새 업소"}]}
                """).status()).isEqualTo(Status.INSUFFICIENT_CONTENT);
    }

    @Test
    void distinguishesAnExplicitEmptyListFromAFilteredOrTruncatedList() {
        assertThat(acquire(null).status()).isEqualTo(Status.NO_PLACES);
        answer = answer("영상에 언급된 장소가 없습니다.");
        assertThat(acquire(null).status()).isEqualTo(Status.NO_PLACES);
        for (int size : List.of(10, 11, 20, 21)) {
            answer = answer(IntStream.range(0, size).mapToObj(i -> "{\"name\":\"카페" + i + "\"}")
                    .collect(Collectors.joining(",", "{\"places\":[", "]}")));
            var result = acquire(null);
            assertThat(result.status()).isEqualTo(size > 10 ? Status.PARTIAL : Status.PLACES);
            assertThat(result.places()).hasSize(10);
        }
    }

    @Test
    void rowsPastInspectionLimitCannotInvalidateEarlierRows() {
        answer = answer(IntStream.range(0, 20).mapToObj(i -> "{\"name\":\"카페" + i + "\"}")
                .collect(Collectors.joining(",", "{\"places\":[", ",{}]}")));
        var result = acquire(null);
        assertThat(result.status()).isEqualTo(Status.PARTIAL);
        assertThat(result.places()).hasSize(10);
    }

    @Test
    void conflictingBranchEvidenceIsInsufficient() {
        answer = answer("""
                {"places":[{"name":"카페봄 성수점","branch_hint":"강남점"}]}
                """);
        assertThat(acquire(null).status()).isEqualTo(Status.INSUFFICIENT_CONTENT);
    }

    @Test
    void deduplicatesExactPlacesWithoutMergingDifferentBranches() {
        answer = answer("""
                {"places":[{"name":"카페봄","branch_hint":"성수점"},
                           {"name":"카페봄","branch_hint":"성수점"},
                           {"name":"카페봄","branch_hint":"강남점"}]}
                """);
        var result = acquire(null);
        assertThat(result.status()).isEqualTo(Status.PLACES);
        assertThat(result.places()).extracting(place -> place.branchHint()).containsExactly("성수점", "강남점");
    }

    private Command command(Predicate<Stage> reserve) {
        return new Command(VIDEO, Duration.ofSeconds(8), () -> true, () -> true, () -> false, reserve);
    }

    private YoutubeAskAcquisitionService service(NormalizeText normalize) {
        URI origin = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        var context = YoutubeAskHttpExchange.JSON.createObjectNode();
        context.putObject("client").put("clientName", "WEB");
        var session = new YoutubeAskHttpExchange.Session("SAPISID=synthetic-test-value", context, Map.of());
        var provider = new YoutubeAskHttpExchange(client, origin, origin, "synthetic-metadata-key", session, Clock.systemUTC());
        return new YoutubeAskAcquisitionService(provider, new YoutubeAskPlaceReader(), normalize, nanos::get);
    }

    private com.pinpop.extraction.application.port.in.YoutubeAskAcquisitionUseCase.Result acquire(NormalizeText normalize) {
        return service(normalize).acquire(command(stage -> {
            reservations.add(stage);
            return true;
        }));
    }

    private static String fixture(String name) {
        try (var input = YoutubeAskAcquisitionTest.class.getResourceAsStream("/youtube/" + name)) {
            return new String(java.util.Objects.requireNonNull(input).readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    private static String answer(String content) {
        var root = YoutubeAskHttpExchange.JSON.createObjectNode();
        root.putObject("onResponseReceivedCommand").putObject("listMutationCommand")
                .putObject("youChatItemViewModel").putObject("text").put("content", content);
        return root.toString();
    }

    private void assertPaths(String... paths) {
        assertThat(requests).extracting(Request::path).containsExactly(paths);
    }

    private void record(HttpExchange exchange) throws IOException {
        byte[] body = exchange.getRequestBody().readAllBytes();
        requests.add(new Request(exchange.getRequestURI().getPath(), exchange.getRequestHeaders().getFirst("Cookie"),
                exchange.getRequestHeaders().getFirst("Authorization"), exchange.getRequestHeaders().getFirst("X-Goog-Api-Key"),
                body.length == 0 ? null : YoutubeAskHttpExchange.JSON.readTree(body)));
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            record(exchange);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private record Request(String path, String cookie, String authorization, String metadataKey, JsonNode body) { }
}
