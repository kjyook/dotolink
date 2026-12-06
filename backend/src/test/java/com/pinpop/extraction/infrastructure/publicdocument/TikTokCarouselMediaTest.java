package com.pinpop.extraction.infrastructure.publicdocument;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.extraction.application.port.out.InstagramOcrMediaAcquisition.Omission;
import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.Test;

class TikTokCarouselMediaTest {
    private static URI cdn(String path) {
        return URI.create("https://p16-common-sign.tiktokcdn.com" + path);
    }

    @Test void retriesOnlyTemporaryFailuresPreservesOrdinalAndSignatureAndStopsOnCancellation() throws Exception {
        String first = "/retry?sig=a%2Fb+c";
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new CopyOnWriteArrayList<String>();
        var retry = new AtomicInteger();
        var anonymous = new AtomicBoolean(true);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpeg", bytes);
        byte[] jpeg = bytes.toByteArray();
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestURI().toString());
                for (String header : List.of("Cookie", "Authorization", "Referer"))
                    if (exchange.getRequestHeaders().containsKey(header)) anonymous.set(false);
                switch (exchange.getRequestURI().getPath()) {
                    case "/expired" -> exchange.sendResponseHeaders(403, -1);
                    case "/redirect" -> {
                        exchange.getResponseHeaders().set("Location", "/unexpected");
                        exchange.sendResponseHeaders(302, -1);
                    }
                    case "/rate-limited" -> exchange.sendResponseHeaders(429, -1);
                    case "/large" -> {
                        exchange.getResponseHeaders().set("Content-Type", "image/jpeg");
                        exchange.sendResponseHeaders(200, 8L * 1024 * 1024 + 1);
                    }
                    default -> {
                        if (retry.getAndIncrement() == 0) exchange.sendResponseHeaders(502, -1);
                        else {
                            exchange.getResponseHeaders().set("Content-Type", "image/jpeg");
                            exchange.sendResponseHeaders(200, jpeg.length);
                            exchange.getResponseBody().write(jpeg);
                        }
                    }
                }
            }
        });
        server.start();
        var dns = new DnsResolver() {
            @Override public InetAddress[] resolve(String host) { return new InetAddress[]{InetAddress.getLoopbackAddress()}; }
            @Override public String resolveCanonicalHostname(String host) { return host; }
        };
        var cancelled = new AtomicBoolean();
        try (var transport = new TikTokCarouselMedia(new InstagramPhotoDownload(TikTokCarouselMedia::allowed, dns, uri ->
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + uri.getRawPath()
                        + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()))))) {
            var slides = List.of(cdn(first), cdn("/expired"), cdn("/redirect"), cdn("/rate-limited"), cdn("/large"), cdn("/unused"));
            try (var photos = transport.open(slides, Duration.ofSeconds(10), cancelled::get)) {
                var photo = photos.next().orElseThrow();
                assertThat(photo.ordinal()).isEqualTo(1);
                assertThat(photo.bytes()).isEqualTo(jpeg);
                assertThat(photo.attempts()).isEqualTo(2);
                int ordinal = 2;
                for (var expected : List.of(Omission.URL_EXPIRED, Omission.REDIRECT, Omission.RATE_LIMITED, Omission.SIZE_LIMIT)) {
                    var omitted = photos.next().orElseThrow();
                    assertThat(omitted.ordinal()).isEqualTo(ordinal++);
                    assertThat(omitted.omission()).isEqualTo(expected);
                    assertThat(omitted.attempts()).isEqualTo(1);
                }
                cancelled.set(true);
                assertThat(photos.next()).isEmpty();
            }
            assertThat(transport.open(List.of(cdn(first), URI.create("https://outside.example/invalid")),
                    Duration.ofSeconds(10), () -> false)).isNull();
            assertThat(requests).containsExactly(first, first, "/expired", "/redirect", "/rate-limited", "/large");
            assertThat(anonymous).isTrue();
        } finally {
            server.stop(0);
        }
    }
}
