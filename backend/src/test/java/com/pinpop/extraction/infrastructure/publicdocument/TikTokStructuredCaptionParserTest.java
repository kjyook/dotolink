package com.pinpop.extraction.infrastructure.publicdocument;

import static com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Status.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.ContentType;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Command;
import com.pinpop.extraction.application.port.in.TikTokPostUrl;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Route;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Target;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TikTokStructuredCaptionParserTest {
    private static final Target VIDEO = post("video");
    private static final Target PHOTO = post("photo");
    private static final String COVER = "https://p16-common-sign.tiktokcdn.com/cover?s=fixture+signature";
    private static final String FIRST_SLIDE = "https://p19-common-sign.tiktokcdn.com/slide-1?x=1&sig=a%2Fb+c";
    private static final String SECOND_SLIDE = "https://photo.tiktokcdn-us.com/slide-2?sig=d%2Fe";
    private static final String SCRIPT = "<script id='__UNIVERSAL_DATA_FOR_REHYDRATION__' type='application/json'>";

    @Test void preservesCaptionBytesAndFirstValidPhotoPreviewOnEitherLongRoute() {
        String photo = """
                "desc":"  메뉴 ☕️\\n🍰  ",
                "imagePost":{"cover":{"imageURL":{"urlList":["https://outside.example/x","https://P16-common-sign.tiktokcdn.com/x","%s"]}}},
                "video":{"cover":"https://p19-common-sign.tiktokcdn.com/video"}
                """.formatted(COVER);
        assertThat(parse(page("\"imagePost\":{}"), VIDEO).verifiedContentType()).isEqualTo(ContentType.PHOTO);
        for (var target : new Target[]{VIDEO, PHOTO}) {
            var parsed = parse(page(photo), target);
            assertThat(parsed.status()).isEqualTo(ACQUIRED);
            assertThat(parsed.observation().caption()).isEqualTo("  메뉴 ☕️\n🍰  ");
            assertThat(parsed.observation().contentType()).isEqualTo(ContentType.PHOTO);
            assertThat(parsed.observation().previewUrl()).isEqualTo(COVER);
        }
    }

    @Test void videoEmptyIsSuccessButMissingOversizeAndTruncationAreIncomplete() {
        var blank = parse(page("\"video\":{},\"desc\":\"\""), VIDEO);
        assertThat(blank.observation().caption()).isEmpty();
        assertThat(blank.observation().previewUrl()).isNull();
        assertThat(parse(page("\"video\":{}"), VIDEO).status()).isEqualTo(INCOMPLETE);
        assertThat(parse(page("\"video\":{},\"desc\":null"), VIDEO).status()).isEqualTo(INCOMPLETE);
        assertThat(parse(page("\"video\":{},\"desc\":\"x\",\"descTruncated\":true"), VIDEO).status()).isEqualTo(INCOMPLETE);
        assertThat(parse(page("\"video\":{},\"desc\":\"" + "가".repeat(5_462) + "\""), VIDEO).status()).isEqualTo(INCOMPLETE);
        assertThat(parse(page("\"video\":{},\"desc\":\"\""), PHOTO).status()).isEqualTo(WRONG_TARGET);
    }

    @Test void keepsSamePostPrimarySlidesInOriginalOrderWithUntouchedSignedQueries() {
        String first = slide(FIRST_SLIDE, "\"id\":\"slide-1\",\"postId\":\"1234\",");
        String second = slide(SECOND_SLIDE, "");
        String html = carousel(first + "," + second);
        for (var target : List.of(PHOTO, VIDEO)) {
            var observation = parse(html, target).observation();
            assertThat(observation.post()).isEqualTo(target);
            assertThat(observation.contentType()).isEqualTo(ContentType.PHOTO);
            assertThat(observation.carouselSlides()).extracting(URI::toString).containsExactly(FIRST_SLIDE, SECOND_SLIDE);
            assertThat(observation.toString()).doesNotContain(FIRST_SLIDE, SECOND_SLIDE);
        }
        assertThat(parse(html.replace("\"id\":\"1234\"", "\"id\":\"9876\""), PHOTO).status()).isEqualTo(WRONG_TARGET);
    }

    @Test void invalidOrAmbiguousPhotoListsKeepTheVerifiedCaptionAndPreview() {
        String first = slide(FIRST_SLIDE, "\"id\":\"slide-1\",");
        for (String images : List.of(
                first,
                first + "," + slide(SECOND_SLIDE, "\"imageId\":\"slide-1\","),
                first + "," + slide(SECOND_SLIDE, "\"id\":\"one\",\"imageId\":\"two\","),
                first + "," + slide(SECOND_SLIDE, "\"id\":null,"),
                first + "," + slide(SECOND_SLIDE, "\"postId\":\"9876\","),
                first + "," + slide(FIRST_SLIDE.replace("sig=a%2Fb+c", "sig=rotated"), ""),
                first + "," + slide("https://photo.tiktokcdn-us.com.example/slide-2", ""),
                first + "," + slide("https://p16-common-sign.tiktokcdn.com:444/slide-2", ""),
                first + ",{\"cover\":{\"imageURL\":{\"urlList\":[\"" + SECOND_SLIDE + "\"]}}}")) {
            var result = parse(carousel(images), PHOTO);
            assertThat(result.status()).isEqualTo(ACQUIRED);
            assertThat(result.observation().carouselSlides()).isEmpty();
            assertThat(result.observation().caption()).isEqualTo("caption");
            assertThat(result.observation().previewUrl()).isEqualTo(COVER);
        }

        var video = parse(page("\"desc\":\"caption\",\"video\":{},\"images\":[" + first + ","
                + slide(SECOND_SLIDE, "") + "]"), VIDEO);
        assertThat(video.observation().carouselSlides()).isEmpty();
        var coverOnly = parse(page("\"desc\":\"caption\",\"imagePost\":{\"cover\":{\"imageURL\":{\"urlList\":[\""
                + COVER + "\"]}}}"), PHOTO);
        assertThat(coverOnly.observation().carouselSlides()).isEmpty();
    }

    private static String slide(String url, String fields) {
        return "{" + fields + "\"imageURL\":{\"urlList\":[\"" + url + "\"]}}";
    }

    private static String carousel(String slides) {
        return page("\"desc\":\"caption\",\"imagePost\":{\"cover\":{\"imageURL\":{\"urlList\":[\""
                + COVER + "\"]}},\"images\":[" + slides + "]}");
    }

    @Test void rejectsShellAndAmbiguousOrWrongIdentityBeforeFallbackCanUseIt() {
        String document = page("\"desc\":\"ok\",\"video\":{}");
        assertThat(parse("<html><head><meta property=og:description content=decorative></head><body></body></html>",
                PHOTO).status()).isEqualTo(ACCESS_UNCONFIRMED);
        assertThat(parse(document.replace("\"id\":\"1234\"", "\"id\":\"9876\""), VIDEO).status()).isEqualTo(WRONG_TARGET);
        assertThat(parse(document.replace("\"statusCode\":0", "\"statusCode\":10216"), VIDEO).status()).isEqualTo(RESTRICTED);
        assertThat(parse(document.replace("</body>", SCRIPT + "{}</script></body>"), VIDEO).status()).isEqualTo(ACCESS_UNCONFIRMED);
        assertThat(parse(document.replace("</html>", ""), VIDEO).status()).isEqualTo(ACCESS_UNCONFIRMED);
        assertThat(parse(document.replace("\"desc\":\"ok\"", "\"desc\":\"ok\",\"desc\":\"other\""), VIDEO).status())
                .isEqualTo(ACCESS_UNCONFIRMED);
    }

    @Test void shortRedirectStripsTrackingAndPreservesBoundIdentityAndRoute() {
        var shortUrl = URI.create("https://vt.tiktok.com/code");
        assertThat(TikTokPublicDocumentAcquisition.redirect(shortUrl,
                "https://m.tiktok.com/@fixture/video/1234/?track=1#part", null, TikTokStructuredCaptionParserTest::normalize)).isEqualTo(VIDEO);
        assertThat(TikTokPublicDocumentAcquisition.redirect(shortUrl, "https://tiktok.com.evil.example/@fixture/video/1234", null, TikTokStructuredCaptionParserTest::normalize)).isNull();
        assertThat(TikTokPublicDocumentAcquisition.redirect(shortUrl, "https://www.tiktok.com/p/../@fixture/video/1234", null, TikTokStructuredCaptionParserTest::normalize)).isNull();
        assertThat(TikTokPublicDocumentAcquisition.redirect(shortUrl, "https://www.tiktok.com/@fixture/photo/1234", VIDEO, TikTokStructuredCaptionParserTest::normalize)).isNull();
        assertThat(TikTokPublicDocumentAcquisition.redirect(shortUrl, "https://www.tiktok.com/@fixture/video/1235", VIDEO, TikTokStructuredCaptionParserTest::normalize)).isNull();
    }

    @Test void rejectsAllResolvedAddressesWhenOneIsPrivate() {
        try (var acquisition = new TikTokPublicDocumentAcquisition(Clock.systemUTC(), host -> {
            assertThat(host).isEqualTo("www.tiktok.com");
            return new InetAddress[]{InetAddress.getByName("8.8.8.8"), InetAddress.getLoopbackAddress()};
        })) {
            var result = acquisition.acquire(new Command(VIDEO, Duration.ofSeconds(5), () -> false),
                    TikTokStructuredCaptionParserTest::normalize);
            assertThat(result.status()).isEqualTo(WRONG_TARGET);
            assertThat(result.taskTerminated()).isTrue();
        }
    }

    @Test void stopsWaitingForDnsWithoutAuthorizingFallbackWhileItIsStillRunning() throws Exception {
        var lookupStarted = new CountDownLatch(1);
        var releaseLookup = new CountDownLatch(1);
        try (var acquisition = new TikTokPublicDocumentAcquisition(Clock.systemUTC(), host -> {
            lookupStarted.countDown();
            while (releaseLookup.getCount() > 0) {
                try { releaseLookup.await(); }
                catch (InterruptedException ignored) { /* A system resolver may ignore interrupts. */ }
            }
            return new InetAddress[]{InetAddress.getLoopbackAddress()};
        }); var caller = Executors.newSingleThreadExecutor()) {
            var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
            try {
                var pending = caller.submit(() -> acquisition.acquire(new Command(VIDEO, Duration.ofSeconds(5), cancelled::get),
                        TikTokStructuredCaptionParserTest::normalize));
                assertThat(lookupStarted.await(2, TimeUnit.SECONDS)).isTrue();
                cancelled.set(true);
                var result = pending.get(2, TimeUnit.SECONDS);
                assertThat(result.status()).isEqualTo(TERMINATION_UNKNOWN);
                assertThat(result.taskTerminated()).isFalse();
            } finally {
                releaseLookup.countDown();
            }
        }
    }

    @Test void followsPinnedAnonymousHttpsRedirectAndRejectsExplicitChallenge(@TempDir Path directory) throws Exception {
        var selectedStatus = new AtomicInteger(200);
        var calls = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var allowedHeaders = new java.util.concurrent.atomic.AtomicBoolean(true);
        var server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        try {
            var clientTls = configureTls(server, directory);
            server.createContext("/", exchange -> {
                try (exchange) {
                    var headers = exchange.getRequestHeaders();
                    if (headers.containsKey("Authorization") || headers.containsKey("Cookie") || headers.containsKey("Referer"))
                        allowedHeaders.set(false);
                    calls.add(exchange.getRequestURI().toString());
                    if (exchange.getRequestURI().getPath().equals("/code")) {
                        exchange.getResponseHeaders().add("Set-Cookie", "session=fixture; Domain=tiktok.com; Path=/");
                        exchange.getResponseHeaders().add("Location", VIDEO.normalizedUrl() + "?track=discard");
                        exchange.sendResponseHeaders(301, -1);
                        return;
                    }
                    switch (selectedStatus.get()) {
                        case 200 -> reply(exchange, 200, page("\"desc\":\"fixture\",\"video\":{}"));
                        case 307 -> {
                            exchange.getResponseHeaders().set("Location", VIDEO.normalizedUrl());
                            exchange.sendResponseHeaders(307, -1);
                        }
                        case 413 -> reply(exchange, 200, "x".repeat(2 * 1024 * 1024 + 1));
                        case 429 -> exchange.sendResponseHeaders(429, -1);
                        case 502 -> exchange.sendResponseHeaders(502, -1);
                        case 503 -> {
                            exchange.getResponseHeaders().set("cf-mitigated", "challenge");
                            reply(exchange, 503, "<html>fixture challenge</html>");
                        }
                        default -> reply(exchange, 500, "<html>unconfirmed error</html>");
                    }
                }
            });
            server.start();
            var addresses = new java.util.concurrent.CopyOnWriteArrayList<String>();
            DnsResolver loopback = new DnsResolver() {
                @Override public InetAddress[] resolve(String host) {
                    addresses.add(host);
                    return new InetAddress[]{InetAddress.getLoopbackAddress()};
                }
                @Override public String resolveCanonicalHostname(String host) { return host; }
            };
            try (var transport = new TikTokPublicDocumentAcquisition(Clock.systemUTC(), loopback,
                    new DefaultClientTlsStrategy(clientTls), host -> server.getAddress().getPort())) {
                var shortUrl = normalize("https://vt.tiktok.com/code?shared=discard");
                var response = transport.acquire(new Command(shortUrl, Duration.ofSeconds(5), () -> false),
                        TikTokStructuredCaptionParserTest::normalize);
                assertThat(response.status()).isEqualTo(ACQUIRED);
                assertThat(response.resolved()).isEqualTo(VIDEO);
                assertThat(response.observation().caption()).isEqualTo("fixture");
                assertThat(calls).containsExactly("/code", "/@fixture/video/1234");
                assertThat(addresses).containsExactly("vt.tiktok.com", "www.tiktok.com");
                assertThat(allowedHeaders).isTrue();
                var command = new Command(VIDEO, Duration.ofSeconds(5), () -> false);
                for (var status : java.util.Map.of(429, RATE_LIMITED, 502, TEMPORARY_FAILURE,
                        503, RESTRICTED, 500, ACCESS_UNCONFIRMED, 413, ACCESS_UNCONFIRMED).entrySet()) {
                    selectedStatus.set(status.getKey());
                    assertThat(transport.acquire(command, TikTokStructuredCaptionParserTest::normalize).status())
                            .as("HTTP fixture %s", status.getKey()).isEqualTo(status.getValue());
                }
                selectedStatus.set(307);
                calls.clear();
                assertThat(transport.acquire(command, TikTokStructuredCaptionParserTest::normalize).status())
                        .isEqualTo(WRONG_TARGET);
                assertThat(calls).hasSize(3);
                var wrongCertificateHost = new Command(normalize("https://m.tiktok.com/t/code"),
                        Duration.ofSeconds(5), () -> false);
                assertThat(transport.acquire(wrongCertificateHost, TikTokStructuredCaptionParserTest::normalize).status())
                        .isEqualTo(WRONG_TARGET);
                assertThat(calls).hasSize(3);
            }
        } finally {
            server.stop(0);
        }
    }

    private static void reply(HttpExchange exchange, int status, String html) throws IOException {
        byte[] body = html.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    private static SSLContext configureTls(HttpsServer server, Path directory) throws Exception {
        Path store = directory.resolve("fixture.p12");
        String password = "fixture-only";
        var command = List.of(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "fixture", "-dname", "CN=www.tiktok.com",
                "-ext", "SAN=dns:www.tiktok.com,dns:vt.tiktok.com", "-keyalg", "RSA",
                "-validity", "1", "-storetype", "PKCS12", "-keystore", store.toString(),
                "-storepass", password, "-noprompt");
        var keytool = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!keytool.waitFor(15, TimeUnit.SECONDS) || keytool.exitValue() != 0)
                throw new IOException("fixture TLS certificate unavailable");
        } finally {
            if (keytool.isAlive()) keytool.destroyForcibly();
        }
        var keys = KeyStore.getInstance("PKCS12");
        try (var file = Files.newInputStream(store)) { keys.load(file, password.toCharArray()); }
        var keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keys, password.toCharArray());
        var serverTls = SSLContext.getInstance("TLS");
        serverTls.init(keyManagers.getKeyManagers(), null, null);
        server.setHttpsConfigurator(new HttpsConfigurator(serverTls));

        var trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        trust.setCertificateEntry("fixture", keys.getCertificate("fixture"));
        var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trust);
        var clientTls = SSLContext.getInstance("TLS");
        clientTls.init(null, managers.getTrustManagers(), null);
        return clientTls;
    }

    private static Target post(String route) {
        return normalize("https://www.tiktok.com/@fixture/" + route + "/1234");
    }

    private static TikTokStructuredCaptionParser.Parsed parse(String html, Target post) {
        return new TikTokStructuredCaptionParser().parse(html, post, Instant.EPOCH,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(3));
    }

    private static String page(String fields) {
        return "<html><head></head><body>" + SCRIPT
                + "{\"__DEFAULT_SCOPE__\":{\"webapp.video-detail\":{\"statusCode\":0,\"itemInfo\":{\"itemStruct\":{\"id\":\"1234\","
                + fields + "}}}}}</script></body></html>";
    }
    private static Target normalize(String raw) {
        var parsed = TikTokPostUrl.parse(raw).orElse(null);
        if (parsed instanceof TikTokPostUrl.Post post)
            return new Target(post.normalizedUrl(), Route.valueOf(post.route().name()), post.postId());
        return parsed == null ? null : new Target(parsed.normalizedUrl(), null, null);
    }

}
