package com.pinpop.extraction.infrastructure.publicdocument;

import static com.pinpop.extraction.application.port.in.InstagramOcrMediaUseCase.*;
import static org.assertj.core.api.Assertions.*;

import com.pinpop.extraction.application.port.in.InstagramOcrMediaUseCase;
import com.pinpop.extraction.application.port.in.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.out.InstagramOcrMediaAcquisition;
import com.pinpop.extraction.application.service.InstagramOcrMediaService;
import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.PublicDocumentAcquisition;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.Test;

class InstagramOcrMediaSourceTest {
    private static final String CODE = "TestCode123";
    private static final String PATH = "/p/" + CODE + "/";
    private static final String URL = "https://www.instagram.com" + PATH;
    private static final String CDN = "https://media.cdninstagram.com";
    private static final DnsResolver LOOPBACK = new DnsResolver() {
        @Override public InetAddress[] resolve(String host) throws UnknownHostException {
            return new InetAddress[]{InetAddress.getByName("127.0.0.1")};
        }
        @Override public String resolveCanonicalHostname(String host) { return host; }
    };

    @Test void choosesExactStructuredPostAndLargestPhotoWithoutChangingSlideNumbersOrSignedQuery() throws Exception {
        String post = carousel("null", 5,
                photo(11, candidate("/one?key=a%2Fb%2b%3D", 100, 200), candidate("/tie", 200, 100),
                        candidate("/small", 90, 90), candidate("/unknown", 0, 0)),
                "{\"media_type\":2,\"pk\":\"12\"}",
                "{\"media_type\":1}",
                photo(14, candidate("/four", 0, 0), candidate("/later-unknown", 0, 0)));
        String recommendations = carousel("null", 1, photo(31, candidate("/wrong", 300, 300)));
        String html = document("{\"recommendations\":[" + recommendations + "],\"result\":" + post + "}");
        var requests = new CopyOnWriteArrayList<String>();
        byte[] jpeg = jpeg();
        try (var fixture = new Fixture(exchange -> {
            if (exchange.getRequestURI().getPath().equals(PATH)) html(exchange, html);
            else {
                requests.add(exchange.getRequestURI().toString());
                assertThat(exchange.getRequestHeaders().keySet())
                        .noneMatch(key -> List.of("cookie", "authorization", "referer")
                                .contains(key.toLowerCase(java.util.Locale.ROOT)));
                reply(exchange, 200, "image/jpeg", jpeg);
            }
        }); var transport = fixture.documents(); var source = fixture.source(transport);
             var opened = source.open(command(Duration.ofSeconds(5), new AtomicBoolean()))) {
            assertThat(opened.captionState()).isEqualTo(CaptionState.VERIFIED_EMPTY);
            assertThat(opened.coverage()).isEqualTo(Coverage.PARTIAL);
            assertThat(opened.ordinals()).containsExactly(1, 4);
            assertThat(requests).isEmpty();
            var first = opened.photos().next().orElseThrow();
            assertThat(first.ordinal()).isEqualTo(1);
            assertThat(first.format()).isEqualTo(Format.JPEG);
            assertThat(first.bytes()).containsExactly(jpeg);
            assertThat(first.attempts()).isOne();
            assertThat(opened.photos().next().orElseThrow().ordinal()).isEqualTo(4);
            assertThat(opened.photos().next()).isEmpty();
            assertThat(requests).containsExactly("/one?key=a%2Fb%2b%3D", "/four");
            assertThat(opened.toString()).doesNotContain(CODE, CDN, "key=");
        }
    }

    @Test void bindsSinglePhotoAndDistinguishesCaptionBlankMissingAndConflictingEvidence() throws Exception {
        var response = new java.util.concurrent.atomic.AtomicReference<String>();
        try (var fixture = new Fixture(exchange -> html(exchange, response.get()));
             var transport = fixture.documents(); var source = fixture.source(transport)) {
            String[] captions = {"{\"text\":\" \\t \"}", null, "{\"text\":\"visible caption\"}",
                    "{\"text\":\"truncated...\"}", "null", "null"};
            CaptionState[] states = {CaptionState.VERIFIED_EMPTY, CaptionState.UNAVAILABLE, CaptionState.PRESENT,
                    CaptionState.UNAVAILABLE, CaptionState.UNAVAILABLE, CaptionState.VERIFIED_EMPTY};
            for (int i = 0; i < captions.length; i++) {
                String page = document(single(captions[i]));
                if (i == 4) page = page.replace("</head>", "<meta property=\"og:description\" "
                        + "content='author on October 1, 2026: &quot;other caption&quot;'></head>");
                if (i == 5) page = page.replace("</head>", "<meta property=\"og:description\" "
                        + "content='author on October 1, 2026: &quot;&quot;'></head>");
                response.set(page);
                try (var opened = source.open(command(Duration.ofSeconds(5), new AtomicBoolean()))) {
                    assertThat(opened.status()).isEqualTo(SourceStatus.VERIFIED);
                    assertThat(opened.captionState()).isEqualTo(states[i]);
                    assertThat(opened.caption()).isEqualTo(states[i] == CaptionState.PRESENT ? "visible caption" : null);
                    assertThat(opened.coverage()).isEqualTo(Coverage.COMPLETE);
                    assertThat(opened.ordinals()).containsExactly(1);
                }
            }
            response.set(document(single("null")).replace("</head>", "<meta property=\"og:description\" "
                    + "content='someoneelse on October 1, 2026: &quot;&quot;'></head>"));
            assertThat(source.open(command(Duration.ofSeconds(5), new AtomicBoolean())).status())
                    .isEqualTo(SourceStatus.UNAVAILABLE);
        }
    }

    @Test void deniesWrongPrivateLoginIncompleteAndConflictingPostsAndPreviewOnly() throws Exception {
        var body = new java.util.concurrent.atomic.AtomicReference<String>();
        var status = new AtomicInteger(200);
        try (var fixture = new Fixture(exchange -> reply(exchange, status.get(), "text/html",
                    body.get().getBytes(StandardCharsets.UTF_8)));
             var transport = fixture.documents(); var source = fixture.source(transport)) {
            String good = document(single("null"));
            String[] cases = {
                good.replace(CODE, "OtherCode123"),
                good.replace("\"username\":\"author\"", "\"username\":\"author\",\"is_private\":true"),
                good.replace("<head>", "<head><title>Login • Instagram</title>"),
                good.replace("</html>", ""),
                document(carousel("null", 2, photo(11, candidate("/a", 1, 1)), photo(11, candidate("/b", 1, 1)))),
                document("[" + single("null") + "," + single("null").replace("\"100\"", "\"200\"") + "]"),
                document("{}").replace("</head>", "<meta property=\"og:image\" content=\"" + CDN + "/a\"></head>"),
                good,
            };
            for (int i = 0; i < cases.length; i++) {
                body.set(cases[i]);
                status.set(i == 7 ? 403 : 200);
                try (var opened = source.open(command(Duration.ofSeconds(5), new AtomicBoolean()))) {
                    assertThat(opened.captionState()).isEqualTo(CaptionState.UNAVAILABLE);
                    assertThat(opened.coverage()).isEqualTo(Coverage.UNAVAILABLE);
                    assertThat(opened.photos()).isNull();
                }
            }
        }
    }

    @Test void stillRequiresIdentityMetadataWhenPrimaryJsonHasAnExactCaption() throws Exception {
        String page = InstagramOcrMediaLoopbackFixture.fullHtml(InstagramOcrMediaLoopbackFixture.envelope())
                .replaceAll("<link[^>]*>|<meta[^>]*>", "");
        try (var fixture = new InstagramOcrMediaLoopbackFixture(page);
             var opened = fixture.source().open(new InstagramOcrMediaUseCase.Command(
                     new NormalizedInstagramUrl(InstagramOcrMediaLoopbackFixture.URL, "www.instagram.com",
                             com.pinpop.extraction.application.port.in.InputRouteKind.POST, InstagramOcrMediaLoopbackFixture.CODE),
                     Duration.ofSeconds(5), () -> false))) {
            assertThat(opened.status()).isEqualTo(SourceStatus.UNAVAILABLE);
            assertThat(opened.captionState()).isEqualTo(CaptionState.UNAVAILABLE);
            assertThat(opened.photos()).isNull();
            assertThat(fixture.htmlRequests()).isOne();
            assertThat(fixture.photoRequests()).isEmpty();
        }
    }

    @Test void keepsVerifiedCaptionWithoutPromotingThePreviewToAManifest() throws Exception {
        var htmlGets = new AtomicInteger();
        String page = document("{}").replace("</head>", "<meta property=\"og:description\" "
                + "content='author on October 1, 2026: &quot;caption remains&quot;'>"
                + "<meta property=\"og:image\" content=\"" + CDN + "/preview\"></head>");
        try (var fixture = new Fixture(exchange -> {
            htmlGets.incrementAndGet();
            html(exchange, page);
        }); var transport = fixture.documents(); var source = fixture.source(transport);
             var opened = source.open(command(Duration.ofSeconds(5), new AtomicBoolean()))) {
            assertThat(opened.status()).isEqualTo(SourceStatus.VERIFIED);
            assertThat(opened.captionState()).isEqualTo(CaptionState.PRESENT);
            assertThat(opened.caption()).isEqualTo("caption remains");
            assertThat(opened.coverage()).isEqualTo(Coverage.UNAVAILABLE);
            assertThat(opened.photos()).isNull();
            assertThat(htmlGets).hasValue(1);
        }
    }

    @Test void rawMetadataDoesNotOverrideConflictingStructuredPostIdentity() throws Exception {
        String raw = "<meta property=\"og:description\" content='원문형 캡션'>";
        String accepted = document("{}").replace("</head>", raw + "</head>");
        String first = single("null");
        String conflicting = document("[" + first + "," + first.replace("\"100\"", "\"200\"") + "]")
                .replace("</head>", raw + "</head>");
        var page = new java.util.concurrent.atomic.AtomicReference<>(accepted);
        try (var fixture = new Fixture(exchange -> html(exchange, page.get()));
             var transport = fixture.documents(); var source = fixture.source(transport)) {
            try (var opened = source.open(command(Duration.ofSeconds(5), new AtomicBoolean()))) {
                assertThat(opened.caption()).isEqualTo("원문형 캡션");
                assertThat(opened.photos()).isNull();
            }
            page.set(conflicting);
            try (var opened = source.open(command(Duration.ofSeconds(5), new AtomicBoolean()))) {
                assertThat(opened.status()).isEqualTo(SourceStatus.UNAVAILABLE);
                assertThat(opened.photos()).isNull();
            }
        }
    }

    @Test void duplicateWithoutCountDoesNotHideKnownMissingSlides() throws Exception {
        String counted = carousel("null", 3, photo(11, candidate("/one", 8, 8)));
        String uncounted = counted.replace("\"carousel_media_count\":3,", "");
        try (var fixture = new Fixture(exchange -> html(exchange, document("[" + counted + "," + uncounted + "]")));
             var transport = fixture.documents(); var source = fixture.source(transport);
             var opened = source.open(command(Duration.ofSeconds(5), new AtomicBoolean()))) {
            assertThat(opened.coverage()).isEqualTo(Coverage.PARTIAL);
            assertThat(opened.ordinals()).containsExactly(1);
        }
    }

    @Test void rejectsChangedPostIdDuringRefreshEvenIfTheChildIdMatches() throws Exception {
        String original = carousel("null", 2, photo(11, candidate("/expired", 9, 9)), photo(12, candidate("/next", 9, 9)));
        String replaced = carousel("null", 1, photo(11, candidate("/new", 9, 9)))
                .replace("\"100\"", "\"200\"");
        var htmlGets = new AtomicInteger();
        var photoGets = new AtomicInteger();
        try (var fixture = new Fixture(exchange -> {
            if (exchange.getRequestURI().getPath().equals(PATH)) {
                html(exchange, document(htmlGets.incrementAndGet() == 1 ? original : replaced));
            } else {
                photoGets.incrementAndGet();
                reply(exchange, 404, null, null);
            }
        }); var transport = fixture.documents(); var source = fixture.source(transport);
             var opened = source.open(command(Duration.ofSeconds(5), new AtomicBoolean()))) {
            assertThat(opened.photos().next().orElseThrow().omission()).isEqualTo(Omission.TARGET_REJECTED);
            assertThat(opened.photos().next().orElseThrow().attempts()).isZero();
            assertThat(htmlGets).hasValue(2);
            assertThat(photoGets).hasValue(1);
        }
    }

    @Test void captionOnlyFallbackCannotEraseIdentityConflictOnRefresh() throws Exception {
        String original = carousel("null", 2, photo(11, candidate("/expired", 9, 9)), photo(12, candidate("/next", 9, 9)));
        String conflicting = original.replace("\"100\"", "\"200\"");
        String refreshed = document("[" + original + "," + conflicting + "]").replace("</head>",
                "<meta property=\"og:description\" content='author on October 1, 2026: &quot;legacy caption&quot;'></head>");
        var htmlGets = new AtomicInteger();
        var photoGets = new AtomicInteger();
        try (var fixture = new Fixture(exchange -> {
            if (exchange.getRequestURI().getPath().equals(PATH)) {
                html(exchange, htmlGets.incrementAndGet() == 1 ? document(original) : refreshed);
            } else {
                photoGets.incrementAndGet();
                reply(exchange, 403, null, null);
            }
        }); var transport = fixture.documents(); var source = fixture.source(transport);
             var opened = source.open(command(Duration.ofSeconds(5), new AtomicBoolean()))) {
            assertThat(opened.photos().next().orElseThrow().omission()).isEqualTo(Omission.TARGET_REJECTED);
            assertThat(opened.photos().next().orElseThrow().attempts()).isZero();
            assertThat(htmlGets).hasValue(2);
            assertThat(photoGets).hasValue(1);
        }
    }

    @Test void accessDeniedJsonOnRefreshPreventsFurtherCdnRequests() throws Exception {
        String original = carousel("null", 2, photo(11, candidate("/expired", 9, 9)), photo(12, candidate("/next", 9, 9)));
        for (int denied : List.of(401, 403)) {
            var htmlGets = new AtomicInteger();
            var photoGets = new AtomicInteger();
            try (var fixture = new Fixture(exchange -> {
                if (exchange.getRequestURI().getPath().equals(PATH)) {
                    if (htmlGets.incrementAndGet() == 1) {
                        html(exchange, document(original));
                    } else {
                        exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
                        reply(exchange, denied, "application/json", "{\"status\":\"login_required\"}"
                                .getBytes(StandardCharsets.UTF_8));
                    }
                } else {
                    photoGets.incrementAndGet();
                    reply(exchange, 403, null, null);
                }
            }); var transport = fixture.documents(); var source = fixture.source(transport);
                 var opened = source.open(command(Duration.ofSeconds(5), new AtomicBoolean()))) {
                assertThat(opened.photos().next().orElseThrow().omission()).isEqualTo(Omission.ACCESS_BLOCKED);
                var later = opened.photos().next().orElseThrow();
                assertThat(later.omission()).isEqualTo(Omission.ACCESS_BLOCKED);
                assertThat(later.attempts()).isZero();
                assertThat(htmlGets).hasValue(2);
                assertThat(photoGets).hasValue(1);
            }
        }
    }

    @Test void retriesOnceThenRefreshesOnceWithStableChildIdentityAndContinuesAfterOmissions() throws Exception {
        String first = carousel("null", 6, photo(11, candidate("/expired", 9, 9)),
                photo(12, candidate("/disappeared", 9, 9)), photo(13, candidate("/rate", 9, 9)),
                photo(14, candidate("/redirect", 9, 9)), photo(15, candidate("/invalid", 9, 9)),
                photo(16, candidate("/good", 9, 9)));
        String second = carousel("null", 2, photo(22, candidate("/replacement-other", 9, 9)),
                photo(11, candidate("/fresh", 9, 9)));
        var htmlGets = new AtomicInteger();
        var expired = new AtomicInteger();
        var calls = new CopyOnWriteArrayList<String>();
        byte[] jpeg = jpeg();
        try (var fixture = new Fixture(exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (path.equals(PATH)) {
                html(exchange, document(htmlGets.incrementAndGet() == 1 ? first : second));
                return;
            }
            calls.add(path);
            switch (path) {
                case "/expired" -> reply(exchange, expired.incrementAndGet() == 1 ? 503 : 403, null, null);
                case "/disappeared" -> reply(exchange, 410, null, null);
                case "/rate" -> reply(exchange, 429, null, null);
                case "/redirect" -> {
                    exchange.getResponseHeaders().set("Location", "/replacement-other");
                    reply(exchange, 302, null, null);
                }
                case "/invalid" -> reply(exchange, 200, "image/jpeg", new byte[]{1, 2, 3});
                default -> reply(exchange, 200, "image/jpeg", jpeg);
            }
        }); var transport = fixture.documents(); var source = fixture.source(transport);
             var opened = source.open(command(Duration.ofSeconds(10), new AtomicBoolean()))) {
            var firstPhoto = opened.photos().next().orElseThrow();
            assertThat(firstPhoto.ordinal()).isOne();
            assertThat(firstPhoto.attempts()).isEqualTo(3);
            assertThat(firstPhoto.bytes()).isNotEmpty();
            assertThat(opened.photos().next().orElseThrow().omission()).isEqualTo(Omission.URL_EXPIRED);
            assertThat(opened.photos().next().orElseThrow().omission()).isEqualTo(Omission.RATE_LIMITED);
            assertThat(opened.photos().next().orElseThrow().omission()).isEqualTo(Omission.REDIRECT);
            assertThat(opened.photos().next().orElseThrow().omission()).isEqualTo(Omission.INVALID_IMAGE);
            assertThat(opened.photos().next().orElseThrow().bytes()).isNotEmpty();
            assertThat(opened.photos().next()).isEmpty();
            assertThat(htmlGets).hasValue(2);
            assertThat(calls).containsExactly("/expired", "/expired", "/fresh", "/disappeared", "/rate",
                    "/redirect", "/invalid", "/good");
        }
    }

    @Test void enforcesDownloadSizeAndAccessPolicyWithoutRefetchingOrReadingLaterAfterCancel() throws Exception {
        String first = carousel("null", 4, photo(11, candidate("/too-large", 9, 9)),
                photo(12, candidate("/blocked", 9, 9)), photo(13, candidate("/slow", 9, 9)),
                photo(14, candidate("/must-not-start", 9, 9)));
        var cancelled = new AtomicBoolean();
        var htmlGets = new AtomicInteger();
        var requests = new CopyOnWriteArrayList<String>();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var fixture = new Fixture(exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (path.equals(PATH)) {
                htmlGets.incrementAndGet();
                html(exchange, document(first));
                return;
            }
            requests.add(path);
            switch (path) {
                case "/too-large" -> {
                    exchange.getResponseHeaders().set("Content-Type", "image/jpeg");
                    exchange.sendResponseHeaders(200, 8L * 1024 * 1024 + 1);
                    exchange.close();
                }
                case "/blocked" -> {
                    exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
                    reply(exchange, 403, null, null);
                }
                case "/slow" -> {
                    exchange.getResponseHeaders().set("Content-Type", "image/jpeg");
                    exchange.sendResponseHeaders(200, 0);
                    exchange.getResponseBody().write(255);
                    exchange.getResponseBody().flush();
                    entered.countDown();
                    try { release.await(5, TimeUnit.SECONDS); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    exchange.close();
                }
                default -> reply(exchange, 500, null, null);
            }
        }); var transport = fixture.documents(); var source = fixture.source(transport);
             var opened = source.open(command(Duration.ofSeconds(10), cancelled));
             var caller = Executors.newSingleThreadExecutor()) {
            assertThat(opened.photos().next().orElseThrow().omission()).isEqualTo(Omission.SIZE_LIMIT);
            assertThat(opened.photos().next().orElseThrow().omission()).isEqualTo(Omission.ACCESS_BLOCKED);
            var result = caller.submit(() -> opened.photos().next().orElseThrow());
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            cancelled.set(true);
            assertThat(result.get(2, TimeUnit.SECONDS).omission()).isEqualTo(Omission.CANCELLED);
            assertThat(opened.photos().next().orElseThrow().attempts()).isZero();
            assertThat(htmlGets).hasValue(1);
            assertThat(requests).containsExactly("/too-large", "/blocked", "/slow");
        } finally {
            release.countDown();
        }
    }

    @Test void stopsAStalledRequestAndRetriesTheSameUrlOnceWithinTheJobDeadline() throws Exception {
        var photoGets = new AtomicInteger();
        var release = new CountDownLatch(1);
        byte[] jpeg = jpeg();
        try (var fixture = new Fixture(exchange -> {
            if (exchange.getRequestURI().getPath().equals(PATH)) {
                html(exchange, document(single("null")));
            } else if (photoGets.incrementAndGet() == 1) {
                exchange.getResponseHeaders().set("Content-Type", "image/jpeg");
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write(255);
                exchange.getResponseBody().flush();
                try { release.await(20, TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                exchange.close();
            } else {
                release.countDown();
                reply(exchange, 200, "image/jpeg", jpeg);
            }
        }); var transport = fixture.documents(); var source = fixture.source(transport);
             var opened = source.open(command(Duration.ofSeconds(17), new AtomicBoolean()))) {
            var result = opened.photos().next().orElseThrow();
            assertThat(result.bytes()).containsExactly(jpeg);
            assertThat(result.attempts()).isEqualTo(2);
            assertThat(photoGets).hasValue(2);
        } finally {
            release.countDown();
        }
    }

    @Test void validatesSingleFrameHeadersAndDimensionsWithoutDecodingPixels() throws Exception {
        byte[] jpeg = jpeg();
        var pngBytes = new ByteArrayOutputStream();
        assertThat(ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", pngBytes)).isTrue();
        byte[] png = pngBytes.toByteArray();
        byte[] webp = java.util.Base64.getDecoder().decode("UklGRiQAAABXRUJQVlA4IBgAAAAwAQCdASoIAAgAAUAmJaQAA3AA/v02aAA=");
        assertThat(InstagramPhotoHeaders.valid(jpeg, InstagramOcrMediaAcquisition.Format.JPEG)).isTrue();
        assertThat(InstagramPhotoHeaders.valid(png, InstagramOcrMediaAcquisition.Format.PNG)).isTrue();
        assertThat(InstagramPhotoHeaders.valid(webp, InstagramOcrMediaAcquisition.Format.WEBP)).isTrue();
        assertThat(InstagramPhotoHeaders.valid(webp, InstagramOcrMediaAcquisition.Format.PNG)).isFalse();
        assertThat(InstagramPhotoHeaders.valid(java.util.Arrays.copyOf(jpeg, jpeg.length - 2), InstagramOcrMediaAcquisition.Format.JPEG)).isFalse();

        byte[] overSide = png.clone();
        java.nio.ByteBuffer.wrap(overSide).putInt(16, 8193);
        assertThat(InstagramPhotoHeaders.valid(overSide, InstagramOcrMediaAcquisition.Format.PNG)).isFalse();
        byte[] overPixels = png.clone();
        java.nio.ByteBuffer.wrap(overPixels).putInt(16, 8192).putInt(20, 8192);
        assertThat(InstagramPhotoHeaders.valid(overPixels, InstagramOcrMediaAcquisition.Format.PNG)).isFalse();
        byte[] animated = png.clone();
        System.arraycopy("acTL".getBytes(StandardCharsets.US_ASCII), 0, animated, 37, 4);
        assertThat(InstagramPhotoHeaders.valid(animated, InstagramOcrMediaAcquisition.Format.PNG)).isFalse();
        byte[] animatedWebp = webp.clone();
        System.arraycopy("ANIM".getBytes(StandardCharsets.US_ASCII), 0, animatedWebp, 12, 4);
        assertThat(InstagramPhotoHeaders.valid(animatedWebp, InstagramOcrMediaAcquisition.Format.WEBP)).isFalse();
    }

    private static String single(String caption) {
        return "{\"code\":\"" + CODE + "\",\"seo_canonical_url\":\"" + URL + "\",\"user\":{\"username\":\"author\"},"
                + (caption == null ? "" : "\"caption\":" + caption + ",")
                + photo(100, candidate("/one", 900, 900)).substring(1);
    }

    private static String carousel(String caption, int count, String... items) {
        return "{\"media_type\":8,\"pk\":\"100\",\"code\":\"" + CODE + "\","
                + "\"seo_canonical_url\":\"" + URL + "\",\"user\":{\"username\":\"author\"},"
                + "\"caption\":" + caption + ",\"carousel_media_count\":" + count
                + ",\"carousel_media\":[" + String.join(",", items) + "]}";
    }

    private static String photo(int id, String... candidates) {
        return "{\"pk\":\"" + id + "\",\"id\":\"POLARIS_" + id + "\",\"media_type\":1,"
                + "\"image_versions2\":{\"candidates\":[" + String.join(",", candidates) + "]}}";
    }

    private static String candidate(String path, int width, int height) {
        return "{\"url\":\"" + CDN + path + "\",\"width\":" + width + ",\"height\":" + height + "}";
    }

    private static String document(String json) {
        return "<!doctype html><html><head><link rel=\"canonical\" href=\"" + URL + "\"></head>"
                + "<body><script type=\"application/json\">" + json + "</script></body></html>";
    }

    private static Command command(Duration budget, AtomicBoolean cancelled) {
        return new Command(new NormalizedInstagramUrl(URL, "www.instagram.com",
                com.pinpop.extraction.application.port.in.InputRouteKind.POST, CODE), budget, cancelled::get);
    }

    private static byte[] jpeg() throws IOException {
        var output = new ByteArrayOutputStream();
        assertThat(ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpeg", output)).isTrue();
        return output.toByteArray();
    }

    private static void html(HttpExchange exchange, String html) throws IOException {
        reply(exchange, 200, "text/html; charset=UTF-8", html.getBytes(StandardCharsets.UTF_8));
    }

    private static void reply(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        try (exchange) {
            if (type != null) exchange.getResponseHeaders().set("Content-Type", type);
            exchange.sendResponseHeaders(status, body == null ? -1 : body.length);
            if (body != null) exchange.getResponseBody().write(body);
        }
    }

    @FunctionalInterface private interface Handler { void handle(HttpExchange exchange) throws IOException; }

    private record TestSource(InstagramOcrMediaSource adapter, InstagramOcrMediaUseCase service)
            implements AutoCloseable, InstagramOcrMediaUseCase {
        @Override public Source open(Command command) { return service.open(command); }
        @Override public void close() { adapter.close(); }
    }

    private static final class Fixture implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

        Fixture(Handler handler) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.createContext("/", handler::handle);
            server.start();
        }

        InstagramPublicDocumentAcquisition documents() {
            return new InstagramPublicDocumentAcquisition(Clock.systemUTC(), (uri, target) -> {
                if (!uri.equals(loopback(PATH))) throw new InstagramPublicDocumentAcquisition.Failure(
                        PublicDocumentAcquisition.Reason.TARGET_MISMATCH);
            }, LOOPBACK);
        }

        TestSource source(InstagramPublicDocumentAcquisition transport) {
            var adapter = new InstagramOcrMediaSource(command -> transport.acquirePhotos(new PublicDocumentAcquisition.Command(
                    new com.pinpop.extraction.application.port.out.NormalizedInstagramUrl(loopback(PATH).toString(),
                            command.target().host(), InputRouteKind.POST, command.target().shortcode()),
                    command.budget(), command.cancelled())),
                    new InstagramPhotoDownload(InstagramStructuredPhotoParser::validCdn, LOOPBACK,
                            uri -> loopback(uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()))));
            return new TestSource(adapter, new InstagramOcrMediaService(adapter));
        }

        private URI loopback(String path) { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path); }

        @Override public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
