package com.pinpop.extraction.infrastructure.publicdocument;

import com.pinpop.extraction.application.port.in.InstagramOcrMediaUseCase;
import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.out.PublicDocumentAcquisition;
import com.pinpop.extraction.application.service.InstagramOcrMediaService;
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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.apache.hc.client5.http.DnsResolver;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Synthetic full HTML and real adapters; every socket is confined to an owned loopback server. */
public final class InstagramOcrMediaLoopbackFixture implements AutoCloseable {
    public static final String CODE = "SyntheticPost";
    public static final String URL = "https://www.instagram.com/p/" + CODE + "/";
    public static final String CAPTION = "합성 장소 8곳 소개";
    private static final String PATH = "/p/" + CODE + "/";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final DnsResolver LOOPBACK = new DnsResolver() {
        @Override public InetAddress[] resolve(String host) throws UnknownHostException {
            return new InetAddress[]{InetAddress.getByName("127.0.0.1")};
        }
        @Override public String resolveCanonicalHostname(String host) { return host; }
    };

    private final HttpServer server;
    private final java.util.concurrent.ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final InstagramPublicDocumentAcquisition documents;
    private final InstagramOcrMediaSource adapter;
    private final InstagramOcrMediaUseCase source;
    private final byte[] image;
    private final List<String> photoRequests = new CopyOnWriteArrayList<>();
    private final AtomicInteger htmlRequests = new AtomicInteger();
    private final AtomicInteger credentialHeaders = new AtomicInteger();

    public InstagramOcrMediaLoopbackFixture(String html) throws IOException {
        var bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpeg", bytes))
            throw new IOException("synthetic JPEG encoder unavailable");
        image = bytes.toByteArray();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            byte[] body;
            if (exchange.getRequestURI().getPath().equals(PATH)) {
                htmlRequests.incrementAndGet();
                body = html.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            } else {
                photoRequests.add(exchange.getRequestURI().toString());
                for (String name : List.of("Cookie", "Authorization", "Referer"))
                    if (exchange.getRequestHeaders().containsKey(name)) credentialHeaders.incrementAndGet();
                body = image;
                exchange.getResponseHeaders().set("Content-Type", "image/jpeg");
            }
            try (exchange) {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        documents = new InstagramPublicDocumentAcquisition(Clock.systemUTC(), (uri, target) -> {
            if (!uri.equals(loopback(PATH))) throw new InstagramPublicDocumentAcquisition.Failure(
                    PublicDocumentAcquisition.Reason.TARGET_MISMATCH);
        }, LOOPBACK);
        adapter = new InstagramOcrMediaSource(command -> documents.acquirePhotos(new PublicDocumentAcquisition.Command(
                new NormalizedInstagramUrl(loopback(PATH).toString(), command.target().host(),
                        InputRouteKind.POST, command.target().shortcode()), command.budget(), command.cancelled())),
                new InstagramPhotoDownload(InstagramStructuredPhotoParser::validCdn, LOOPBACK,
                        uri -> loopback(uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()))));
        source = new InstagramOcrMediaService(adapter);
    }

    public InstagramOcrMediaUseCase source() { return source; }
    public int htmlRequests() { return htmlRequests.get(); }
    public List<String> photoRequests() { return List.copyOf(photoRequests); }
    public int credentialHeaders() { return credentialHeaders.get(); }
    public byte[] image() { return image.clone(); }

    public static ObjectNode envelope() {
        var media = JSON.createObjectNode();
        media.put("__typename", "XIGPolarisCarouselMedia");
        media.put("pk", "100");
        media.put("id", "POLARIS_100");
        media.put("code", CODE);
        media.put("media_type", 8);
        media.putNull("seo_canonical_url");
        media.putObject("user").put("username", "synthetic_author").put("is_private", false);
        media.putObject("caption").put("text", CAPTION);
        var photos = media.putArray("carousel_media");
        for (int ordinal = 1; ordinal <= 9; ordinal++) {
            var photo = photos.addObject();
            photo.put("__typename", "XIGPolarisImageMedia");
            photo.put("pk", Integer.toString(100 + ordinal));
            photo.put("id", "POLARIS_" + (100 + ordinal));
            photo.put("media_type", 1);
            var candidates = photo.putObject("image_versions2").putArray("candidates");
            candidates.addObject().put("url", "https://media.cdninstagram.com/small/" + ordinal)
                    .put("width", 16).put("height", 16);
            candidates.addObject().put("url", "https://media.cdninstagram.com/photo/" + ordinal + "?sig=synthetic%2F%2B%3D")
                    .put("width", 128).put("height", 128);
        }
        var outer = JSON.createObjectNode();
        outer.put("__typename", "XIGPolarisCarouselMedia");
        outer.put("pk", "100");
        outer.put("id", "100_900");
        outer.put("code", CODE);
        outer.putNull("gating_ruling");
        outer.set("if_not_gated_logged_out", media);
        return outer;
    }

    public static String fullHtml(JsonNode envelope) {
        var data = JSON.createObjectNode();
        data.set("xig_polaris_media", envelope);
        return htmlWithData(data);
    }

    static String htmlWithData(JsonNode data) {
        var response = JSON.createObjectNode();
        response.putObject("__bbox").putObject("result").set("data", data);
        var relay = JSON.createArrayNode().add("RelayPayload").add("next").addNull();
        relay.add(JSON.createArrayNode().add(response));
        var scheduled = JSON.createObjectNode();
        scheduled.putObject("__bbox").putArray("require").add(relay);
        var root = JSON.createObjectNode();
        var entry = root.putArray("require").addArray().add("ScheduledServerJS").add("handle").addNull();
        entry.add(JSON.createArrayNode().add(scheduled));
        return htmlForScript(root.toString());
    }

    static String htmlForScript(String script) {
        return "<!doctype html><html><head><link rel=\"canonical\" href=\"" + URL + "\">"
                + "<meta property=\"og:url\" content=\"" + URL + "\">"
                + "<meta property=\"og:description\" content=\"" + CAPTION + "\"></head><body>"
                + "<script>unrelatedBootstrap();</script><script type=\"application/json\">{\"unrelated\":true}</script>"
                + "<script type=\"application/json\">" + script + "</script></body></html>";
    }

    private URI loopback(String path) { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path); }

    @Override public void close() {
        adapter.close();
        documents.close();
        server.stop(0);
        executor.shutdownNow();
    }
}
