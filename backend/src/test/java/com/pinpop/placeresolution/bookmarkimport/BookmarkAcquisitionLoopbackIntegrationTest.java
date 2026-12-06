package com.pinpop.placeresolution.infrastructure.bookmarkimport;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.service.bookmarkimport.NaverBookmarkImportService;
import com.pinpop.placeresolution.application.service.proof.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.EnumSource;
import static com.pinpop.placeresolution.application.port.in.NaverBookmarkImportUseCase.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real adapter + transport + JSON decoder + preview orchestration. Only the socket destination is local. */
class BookmarkAcquisitionLoopbackIntegrationTest {
    static final String SHARE = "a".repeat(32);
    static final String FOLDER = "https://map.naver.com/p/favorite/myPlace/folder/" + SHARE;
    static final String V5_FOLDER = "https://map.naver.com/v5/favorite/myPlace/folder/" + SHARE;
    enum Mode { NORMAL, RETRY_500, RETRY_429, FAILED_PAGE, DENIED_PAGE, REDIRECT_PAGE,
        CHANGED_COUNT, CHANGED_PROBE, DUPLICATE, TIMEOUT, OVERSIZE, TRUNCATED, MALFORMED, DUPLICATE_FIELD, HTML, REDIRECT_LOOP }
    HttpServer server;
    ExecutorService sockets, handlers;
    final AtomicLong nanos = new AtomicLong(System.nanoTime());
    final List<URI> targets = new CopyOnWriteArrayList<>();
    final List<Long> waits = new CopyOnWriteArrayList<>();
    final Map<Integer, AtomicInteger> pageCalls = new ConcurrentHashMap<>();
    final AtomicBoolean credentialObserved = new AtomicBoolean();
    final AtomicBoolean directEnabled = new AtomicBoolean();
    final UUID owner = UUID.randomUUID(), epoch = UUID.randomUUID();
    final NeutralPlaceAccessUseCase access = mock(NeutralPlaceAccessUseCase.class);
    final NaverMapPlaceSearchUseCase searches = mock(NaverMapPlaceSearchUseCase.class);
    final NaverSelectionProofUseCase proofs = mock(NaverSelectionProofUseCase.class);
    volatile Mode mode = Mode.NORMAL;
    volatile int count = 21;
    volatile String shortLocation = FOLDER;
    volatile int shortStatus = 302;
    NaverBookmarkImportService service;
    NaverBookmarkImportTokenService tokens;
    final io.micrometer.core.instrument.simple.SimpleMeterRegistry metrics = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();

    @BeforeEach void start() throws Exception {
        sockets = Executors.newFixedThreadPool(2);
        handlers = Executors.newFixedThreadPool(4);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(handlers);
        server.createContext("/", this::respond);
        server.start();
        var transport = new BookmarkHttpTransport(sockets, new DnsResolver() {
            public InetAddress[] resolve(String host) throws UnknownHostException {
                if (!"localhost".equals(host)) throw new UnknownHostException("fixture destination only");
                return new InetAddress[] { InetAddress.getByName("127.0.0.1") };
            }
            public String resolveCanonicalHostname(String host) { return host; }
        });
        var acquisition = new NaverBookmarkAcquisition((target, limit, deadline, check) -> {
            assertThat(target.getScheme()).isEqualTo("https");
            assertThat(target.getHost()).isIn("naver.me", "pages.map.naver.com");
            assertThat(target.getRawUserInfo()).isNull();
            if ("pages.map.naver.com".equals(target.getHost())) {
                assertThat(target.getPath()).isEqualTo("/save-pages/api/maps-bookmark/v3/shares/" + SHARE + "/bookmarks");
                assertThat(target.getRawQuery()).matches("start=(0|[1-9][0-9]*)&limit=20&sort=lastUseTime&createIdNo=false");
            }
            targets.add(target);
            URI local = URI.create("http://localhost:" + server.getAddress().getPort()
                    + target.getRawPath() + (target.getRawQuery() == null ? "" : "?" + target.getRawQuery()));
            long effective = mode == Mode.TIMEOUT && target.getRawQuery() != null && !target.getRawQuery().startsWith("start=0&")
                    ? Math.min(deadline, System.nanoTime() + 100_000_000L) : deadline;
            return transport.get(local, limit, effective, check);
        });
        when(access.state(owner)).thenReturn(new NeutralPlaceAccessUseCase.State(epoch, 1, true, false));
        Clock clock = Clock.fixed(Instant.parse("2026-11-09T00:00:00Z"), ZoneOffset.UTC);
        tokens = new NaverBookmarkImportTokenService(
                PlaceSaveProofKeyring.parse("test=" + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]), "test"),
                clock, new SecureRandom(), "fixture.v1");
        service = new NaverBookmarkImportService(() -> true, "fixture.v1", acquisition, tokens, access,
                searches, proofs, clock, nanos::get, millis -> { waits.add(millis); nanos.addAndGet(millis * 1_000_000L); },
                new BookmarkImportMetrics(metrics), (revision, deadline) -> revision.equals("fixture.v1") && directEnabled.get());
    }
    @AfterEach void stop() throws Exception {
        server.stop(0); sockets.shutdownNow(); handlers.shutdownNow();
        assertThat(sockets.awaitTermination(2, TimeUnit.SECONDS)).isTrue();
        assertThat(handlers.awaitTermination(2, TimeUnit.SECONDS)).isTrue();
        assertThat(credentialObserved).isFalse();
        verifyNoInteractions(searches, proofs);
        assertThat(metrics.getMeters()).allSatisfy(meter -> assertThat(meter.getId().toString()).doesNotContain("fixture-private-sentinel", SHARE));
        metrics.close();
    }
    Preview preview(String url) { return service.preview(owner, url, nanos.get() + 120_000_000_000L, () -> false); }

    @ParameterizedTest @ValueSource(ints = {0, 1, 20, 21, 100, 1000})
    void completePaginationUsesFixedEndpointAndFinalProbe(int size) {
        count = size;
        var result = preview("https://naver.me/abcd1234");
        assertThat(result.collectedCount()).isEqualTo(size);
        assertThat(result.selectionScope()).isEqualTo(SelectionScope.COMPLETE_LIST);
        assertThat(result.items()).hasSize(size).allSatisfy(item -> assertThat(item.itemToken()).isNotBlank());
        assertThat(result.items().stream().map(Item::position).toList())
                .containsExactlyElementsOf(java.util.stream.IntStream.range(0, size).boxed().toList());
        assertThat(pageCalls.get(0).get()).isEqualTo(2);
        assertThat(targets).hasSize(Math.max(1, (size + 19) / 20) + 2);
        assertThat(result.items().stream().map(Item::itemId).distinct().count()).isEqualTo(size);
        assertThat(metrics.get("pinpop.naver.import.duration").tag("stage","ACQUISITION").timer().count()).isEqualTo(1);
        assertThat(metrics.get("pinpop.naver.import.rows").summary().totalAmount()).isEqualTo(size);
    }
    @Test void listLimitRejectsWithoutFetchingBeyondFirstPage() {
        count = 1001;
        assertThatThrownBy(() -> preview(FOLDER)).isInstanceOfSatisfying(Rejected.class,
                error -> assertThat(error.code()).isEqualTo(Code.LIST_LIMIT_EXCEEDED));
        assertThat(targets).hasSize(1);
    }
    @Test void actual500And429MapToBoundedRetryAndRetainAllRows() {
        for (Mode failure : List.of(Mode.RETRY_500, Mode.RETRY_429)) {
            mode = failure; pageCalls.clear(); targets.clear(); waits.clear();
            assertThat(preview(FOLDER).completeness()).isEqualTo(Completeness.COMPLETE);
            assertThat(pageCalls.get(20).get()).isEqualTo(2);
            assertThat(targets).hasSize(4);
            assertThat(waits).contains(failure == Mode.RETRY_429 ? 3000L : 2000L);
            assertThat(metrics.get("pinpop.naver.import.retries").tag("reason",failure == Mode.RETRY_429 ? "RATE_LIMITED" : "RETRYABLE")
                    .counter().count()).isEqualTo(1);
        }
    }
    @Test void exhausted500ReturnsOnlyCompletelyDecodedObservedRows() {
        mode = Mode.FAILED_PAGE;
        var result = preview(FOLDER);
        assertThat(result.collectedCount()).isEqualTo(20);
        assertThat(result.reason()).isEqualTo(CoverageReason.FETCH_INCOMPLETE);
        assertThat(result.selectionScope()).isEqualTo(SelectionScope.OBSERVED_ROWS);
        assertThat(pageCalls.get(20).get()).isEqualTo(3);
    }
    @Test void authorizationFailureAndPageRedirectNeverYieldUsableOldRows() {
        for (Mode failure : List.of(Mode.DENIED_PAGE, Mode.REDIRECT_PAGE)) {
            mode = failure; pageCalls.clear(); targets.clear();
            assertThatThrownBy(() -> preview(FOLDER)).isInstanceOfSatisfying(Rejected.class,
                    error -> assertThat(error.code()).isEqualTo(Code.IMPORT_ACCESS_DENIED));
            assertThat(targets).hasSize(2);
        }
    }
    @Test void changingCountProbeIdsAndDuplicateRowsLockTheSnapshot() {
        for (Mode changed : List.of(Mode.CHANGED_COUNT, Mode.CHANGED_PROBE, Mode.DUPLICATE, Mode.DUPLICATE_FIELD, Mode.HTML)) {
            mode = changed; pageCalls.clear(); targets.clear();
            var result = preview(FOLDER);
            assertThat(result.reason()).isEqualTo(CoverageReason.SOURCE_CHANGED);
            assertThat(result.selectionScope()).isEqualTo(SelectionScope.NONE);
            assertThat(result.items()).allSatisfy(item -> assertThat(item.itemToken()).isNull());
        }
    }
    @ParameterizedTest @EnumSource(value=Mode.class,names={"TRUNCATED","MALFORMED"})
    void brokenJsonReturnsOnlyThePreviouslyVerifiedPage(Mode failure) {
        mode=failure;
        var result=preview(FOLDER);
        assertThat(result.reason()).isEqualTo(CoverageReason.FETCH_INCOMPLETE);
        assertThat(result.selectionScope()).isEqualTo(SelectionScope.OBSERVED_ROWS);
        assertThat(result.collectedCount()).isEqualTo(20);
        assertThat(result.items()).allSatisfy(item->assertThat(item.itemToken()).isNotBlank());
        assertThat(pageCalls.get(20).get()).isEqualTo(1);
        assertThat(metrics.get("pinpop.naver.import.outcomes").tag("reason","FETCH_INCOMPLETE").counter().count()).isEqualTo(1);
    }
    @ParameterizedTest @EnumSource(value=Mode.class,names={"TIMEOUT","OVERSIZE"})
    void realSocketTimeoutAndOversizeNeverAppendAnUnfinishedPage(Mode failed) {
        mode = failed;
        var result = preview(FOLDER);
        assertThat(result.collectedCount()).isEqualTo(20);
        assertThat(result.selectionScope()).isEqualTo(SelectionScope.OBSERVED_ROWS);
        assertThat(result.reason()).isEqualTo(CoverageReason.FETCH_INCOMPLETE);
    }
    @Test void shortLinkRedirectLoopIsBoundedAndNeverRequestsAnUnapprovedHost() {
        mode = Mode.REDIRECT_LOOP;
        assertThatThrownBy(() -> preview("https://naver.me/abcd1234")).isInstanceOfSatisfying(Rejected.class,
                error -> assertThat(error.code()).isEqualTo(Code.UNSUPPORTED_SOURCE));
        assertThat(targets).hasSize(4).allSatisfy(target -> assertThat(target.getHost()).isEqualTo("naver.me"));
    }

    @Test void observedV5RedirectYieldsFourPlacesWithoutRequestingTheFolderHtml() {
        count = 4;
        shortLocation = V5_FOLDER;
        shortStatus = 307;
        directEnabled.set(true);
        var result = preview("https://naver.me/abcd1234");
        assertThat(result.selectionScope()).isEqualTo(SelectionScope.COMPLETE_LIST);
        assertThat(targets.stream().map(URI::getHost)).containsExactly("naver.me", "pages.map.naver.com", "pages.map.naver.com");
        assertThat(result.items()).hasSize(4).allSatisfy(item -> {
            long deadline = nanos.get() + 8_000_000_000L;
            var resolved = service.resolve(owner, item.itemToken(), deadline, () -> false);
            assertThat(resolved.state()).isEqualTo(ResolutionState.READY);
            var request = resolved.saveRequest();
            var claims = tokens.verifyDirect(owner, epoch, item.itemId(), resolved.saveAuthorizationToken(),
                    request.selectedCandidateIds().getFirst(), request.saveProof(), deadline).orElseThrow();
            assertThat(claims.snapshotId()).isEqualTo(result.snapshotId());
            assertThat(claims.sid()).isEqualTo(Integer.toString(item.position() + 1));
            assertThat(claims.identity().fullAddress()).isEqualTo(item.address());
        });
        directEnabled.set(false);
        assertThatThrownBy(() -> service.resolve(owner, result.items().getFirst().itemToken(),
                nanos.get() + 8_000_000_000L, () -> false)).isInstanceOfSatisfying(Rejected.class,
                        error -> assertThat(error.code()).isEqualTo(Code.IMPORT_ACCESS_DENIED));
    }

    @Test void v5FolderIsStillUnsupportedAsUserInput() {
        assertThatThrownBy(() -> preview(V5_FOLDER)).isInstanceOfSatisfying(Rejected.class,
                error -> assertThat(error.code()).isEqualTo(Code.UNSUPPORTED_SOURCE));
        assertThat(targets).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://map.naver.com", "https://map.naver.com.evil.test", "https://127.0.0.1",
            "//map.naver.com", "https://user@map.naver.com", "https://map.naver.com:444", "https://map.naver.com:"})
    void v5RedirectRequiresTheExactApprovedAuthority(String authority) {
        shortLocation = authority + "/v5/favorite/myPlace/folder/" + SHARE;
        shortStatus = 307;
        assertThatThrownBy(() -> preview("https://naver.me/abcd1234")).isInstanceOfSatisfying(Rejected.class,
                error -> assertThat(error.code()).isEqualTo(Code.UNSUPPORTED_SOURCE));
        assertThat(targets).hasSize(1);
    }

    @ParameterizedTest @ValueSource(strings = {"?query=1", "#fragment", "/", "%61", "/../aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
    void v5RedirectRejectsAdditionalPathQueryOrFragment(String suffix) {
        shortLocation = V5_FOLDER + suffix;
        shortStatus = 307;
        assertThatThrownBy(() -> preview("https://naver.me/abcd1234")).isInstanceOfSatisfying(Rejected.class,
                error -> assertThat(error.code()).isEqualTo(Code.UNSUPPORTED_SOURCE));
        assertThat(targets).hasSize(1);
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange) throws java.io.IOException {
        try {
            credentialObserved.compareAndSet(false, exchange.getRequestHeaders().containsKey("Authorization")
                    || exchange.getRequestHeaders().containsKey("Cookie"));
            exchange.getResponseHeaders().set("Set-Cookie", "fixture-private-sentinel=ignored");
            String query = exchange.getRequestURI().getRawQuery();
            if (query == null) {
                exchange.getResponseHeaders().set("Location", mode == Mode.REDIRECT_LOOP ? "https://naver.me/abcd1234" : shortLocation);
                exchange.sendResponseHeaders(shortStatus, -1); return;
            }
            int start = Integer.parseInt(query.substring("start=".length(), query.indexOf('&')));
            int call = pageCalls.computeIfAbsent(start, ignored -> new AtomicInteger()).incrementAndGet();
            int status = start == 20 ? switch (mode) {
                case FAILED_PAGE -> 500;
                case RETRY_500 -> call == 1 ? 500 : 200;
                case RETRY_429 -> call == 1 ? 429 : 200;
                case DENIED_PAGE -> 403;
                case REDIRECT_PAGE -> 302;
                default -> 200;
            } : 200;
            if (status != 200) {
                exchange.getResponseHeaders().set("Retry-After", "3");
                exchange.getResponseHeaders().set("Location", "https://unapproved.example/never");
                exchange.sendResponseHeaders(status, -1); return;
            }
            if (start == 20 && mode == Mode.TIMEOUT) {
                try { Thread.sleep(400); } catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); return; }
            }
            String body = start == 20 && mode == Mode.OVERSIZE ? "X".repeat(1_048_577)
                    : start == 20 && mode == Mode.TRUNCATED ? "{\"folder\":"
                    : start == 20 && mode == Mode.MALFORMED ? "{\"folder\": }"
                    : start == 20 && mode == Mode.HTML ? "<html>challenge</html>"
                    : start == 20 && mode == Mode.DUPLICATE_FIELD ? page(start,call).replace("\"removed\":false", "\"removed\":false,\"removed\":true")
                    : page(start, call);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        } finally { exchange.close(); }
    }
    private String page(int start, int call) {
        int reported = mode == Mode.CHANGED_COUNT && start == 20 ? count + 1 : count;
        var rows = new ArrayList<String>();
        for (int n = start; n < Math.min(start + 20, count); n++) {
            int id = mode == Mode.DUPLICATE && start == 20 ? 1
                    : mode == Mode.CHANGED_PROBE && start == 0 && call > 1 ? n + 2001 : n + 1;
            rows.add("{\"bookmarkId\":" + id + ",\"sid\":\"" + (n + 1) + "\",\"name\":\"합성 장소 " + n
                    + "\",\"address\":\"서울특별시 합성로 " + n + "\",\"type\":\"place\",\"available\":true,"
                    + "\"bookmarkMismatchInfo\":{\"isMatched\":true,\"details\":[\"AVAILABLE\"]}}");
        }
        return "{\"removed\":false,\"folder\":{\"name\":\"합성 목록\",\"bookmarkCount\":" + reported
                + ",\"lastUseTime\":123},\"bookmarkList\":[" + String.join(",", rows) + "],\"memo\":\"fixture-private-sentinel\"}";
    }
}
