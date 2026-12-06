package com.pinpop.placeenrichment.live;

import com.pinpop.placeenrichment.application.port.out.DirectPlaceObservationPort;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectIdentity;
import com.pinpop.placeenrichment.infrastructure.naver.*;
import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.infrastructure.codec.ProcessImageCodec;
import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.hc.client5.http.DnsResolver;
import org.mockito.Mockito;
import tools.jackson.databind.json.JsonMapper;

/** Explicit offline fixture transport. Never constructed by --live; all response bytes stay unchanged. */
final class LiveOfflineProvider implements AutoCloseable {
    private static final String IMAGE_HOST = "offline-images.pinpop.test";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private record Fixture(byte[] html, String digest, boolean unavailable) { }
    private final Map<String, Fixture> fixtures = new HashMap<>();
    private final Map<String, byte[]> images = new HashMap<>();
    private final ExecutorService serverThreads = Executors.newVirtualThreadPerTaskExecutor();
    private final ExecutorService naverThreads = Executors.newFixedThreadPool(2);
    private final HttpServer server;
    private final URI origin;
    private final HttpClient client;
    final DirectPlaceObservationPort direct;
    final AtomicInteger logicalGets = new AtomicInteger(), physicalGets = new AtomicInteger(), imageGets = new AtomicInteger();
    LiveOfflineProvider() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        origin = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        server.setExecutor(serverThreads);
        server.createContext("/naver", exchange -> {
            if (!exchange.getRequestMethod().equals("GET")) { exchange.sendResponseHeaders(405, -1); exchange.close(); return; }
            Fixture fixture = fixtures.get(query(exchange.getRequestURI(), "query"));
            physicalGets.incrementAndGet();
            if (fixture == null || fixture.unavailable()) { exchange.sendResponseHeaders(503, -1); exchange.close(); return; }
            exchange.getResponseHeaders().set("Content-Type", "text/html;charset=UTF-8");
            exchange.sendResponseHeaders(200, fixture.html().length);
            exchange.getResponseBody().write(fixture.html()); exchange.close();
        });
        server.createContext("/images/", exchange -> {
            byte[] bytes = images.get(exchange.getRequestURI().getRawPath());
            if (!exchange.getRequestMethod().equals("GET") || exchange.getRequestURI().getRawQuery() != null || bytes == null) {
                exchange.sendResponseHeaders(404, -1); exchange.close(); return;
            }
            imageGets.incrementAndGet(); exchange.getResponseHeaders().set("Content-Type", "image/png");
            exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
        });
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build();
        try {
        server.start();
        // The existing test-only bounded-transport constructor is reflected, never exposed in production settings.
        Class<?> validatorType = Class.forName(NaverPublicHttpTransport.class.getName() + "$TargetValidator");
        Object validator = java.lang.reflect.Proxy.newProxyInstance(validatorType.getClassLoader(), new Class<?>[]{validatorType}, (proxy, method, args) -> {
            if (method.getName().equals("check")) {
                URI target = (URI) args[0];
                if (!target.getScheme().equals("http") || !Objects.equals(target.getHost(), "127.0.0.1")
                        || target.getPort() != origin.getPort() || !target.getRawPath().equals("/naver")
                        || target.getRawUserInfo() != null || target.getRawFragment() != null) throw new IOException("offline fixture origin required");
                return null;
            }
            return null;
        });
        var constructor = NaverPublicHttpTransport.class.getDeclaredConstructor(ExecutorService.class, validatorType, DnsResolver.class);
        constructor.setAccessible(true);
        DnsResolver dns = new DnsResolver() {
            public InetAddress[] resolve(String host) throws UnknownHostException {
                if (!host.equals("127.0.0.1")) throw new UnknownHostException("offline only");
                return new InetAddress[]{InetAddress.getByAddress(new byte[]{127, 0, 0, 1})};
            }
            public String resolveCanonicalHostname(String host) { return host; }
        };
        NaverPublicHttpTransport bounded = constructor.newInstance(naverThreads, validator, dns);
        Method fetch = NaverPublicHttpTransport.class.getDeclaredMethod("fetch", URI.class, Duration.class, Runnable.class);
        fetch.setAccessible(true);
        NaverPublicHttpTransport offlineTransport = Mockito.mock(NaverPublicHttpTransport.class, invocation -> {
            if (!invocation.getMethod().getName().equals("fetch")) return Mockito.RETURNS_DEFAULTS.answer(invocation);
            URI original = invocation.getArgument(0);
            if (!original.getScheme().equals("https") || !Objects.equals(original.getHost(), "search.naver.com")
                    || !original.getRawPath().equals("/search.naver") || original.getRawUserInfo() != null || original.getRawFragment() != null)
                throw new IllegalArgumentException("unexpected offline search request");
            if (!fixtures.containsKey(query(original, "query"))) throw new IllegalArgumentException("unregistered offline input");
            logicalGets.incrementAndGet();
            try { return fetch.invoke(bounded, URI.create(origin + "/naver?" + original.getRawQuery()), invocation.getArgument(1), invocation.getArgument(2)); }
            catch (InvocationTargetException failure) { throw failure.getCause(); }
        });
        direct = new NaverDirectObservationAdapter(offlineTransport, new NaverPublicPlaceParser(), Clock.systemUTC());
        } catch (Exception | Error unavailable) { close(); throw unavailable; }
    }
    String register(LiveStoredInputs.Input input, int photoCount, boolean unavailable) throws Exception {
        if (photoCount < 0 || photoCount > 3) throw new IllegalArgumentException("offline photo count");
        List<Map<String, Object>> photos = new ArrayList<>();
        photos.add(Map.of("url", "https://clip-service-phinf.pstatic.net/offline.jpg", "mediaType", "video", "description", "음식"));
        for (int i = 0; i < photoCount; i++) {
            String path = "/images/" + fixtures.size() + "-" + i + ".png";
            BufferedImage image = new BufferedImage(640 + i * 32, 480 + i * 24, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++)
                image.setRGB(x, y, ((x * 3 + i * 61) & 255) << 16 | ((y * 2 + i * 47) & 255) << 8 | ((x + y) & 255));
            var bytes = new ByteArrayOutputStream(); javax.imageio.ImageIO.write(image, "png", bytes); images.put(path, bytes.toByteArray());
            photos.add(i == photoCount - 1 ? Map.of("url", "https://" + IMAGE_HOST + path)
                : Map.of("url", "https://" + IMAGE_HOST + path, "description", "합성 실내 장면"));
        }
        var place = new LinkedHashMap<String, Object>();
        place.put("id", "101"); place.put("name", input.name()); place.put("roadAddress", input.address()); place.put("category", "카페");
        place.put("menus", List.of(Map.of("name", "합성 라떼", "badges", List.of("repr"), "price", Map.of("priceType", "fixed", "displayText", "6,000원"))));
        place.put("newBusinessHours", List.of(Map.of("name", "매장", "businessHours", List.of(Map.of("day", "매일", "businessHours", Map.of("start", "09:00", "end", "21:00"))))));
        place.put("parkingInfo", Map.of("description", "주차 불가")); place.put("keywords", List.of("조용한 분위기")); place.put("photos", photos);
        String html = "<!doctype html><html><script>naver.search.ext.loc.salt.__APOLLO_STATE__="
            + JSON.writeValueAsString(Map.of("ROOT_QUERY", Map.of("placeList", Map.of("businesses", List.of(place))))) + ";</script></html>";
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        String query = NaverDirectIdentity.query(new com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Target(input.name(), input.address(), null, "OTHER", Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)));
        if (fixtures.putIfAbsent(query, new Fixture(bytes, digest, unavailable)) != null) throw new IllegalArgumentException("duplicate offline input");
        return digest;
    }
    ImageAssetProcessor images(ProcessImageCodec codec) {
        return (url, budget) -> {
            if (!url.getScheme().equals("https") || !Objects.equals(url.getHost(), IMAGE_HOST) || url.getRawUserInfo() != null
                    || url.getPort() != -1 || url.getRawQuery() != null || url.getRawFragment() != null || !images.containsKey(url.getRawPath()))
                throw new ImageFailure(ImageFailure.Reason.TRANSPORT);
            long started = System.nanoTime();
            try {
                var response = client.send(HttpRequest.newBuilder(origin.resolve(url.getRawPath())).timeout(budget).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() != 200) throw new ImageFailure(ImageFailure.Reason.TRANSPORT);
                Duration remaining = budget.minusNanos(System.nanoTime() - started);
                if (remaining.isNegative() || remaining.isZero()) throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
                return codec.encodeNaverDirect(response.body(), remaining);
            } catch (IOException failure) { throw new ImageFailure(ImageFailure.Reason.TRANSPORT); }
            catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new ImageFailure(ImageFailure.Reason.TIMEOUT); }
        };
    }
    private static String query(URI uri, String wanted) {
        if (uri.getRawQuery() == null) return "";
        String result = null;
        for (String pair : uri.getRawQuery().split("&", -1)) {
            int split = pair.indexOf('='); if (split < 1) throw new IllegalArgumentException("offline query");
            String key = URLDecoder.decode(pair.substring(0, split), StandardCharsets.UTF_8);
            if (key.equals(wanted)) { if (result != null) throw new IllegalArgumentException("duplicate offline query"); result = URLDecoder.decode(pair.substring(split + 1), StandardCharsets.UTF_8); }
        }
        return Objects.requireNonNullElse(result, "");
    }
    @Override public void close() {
        server.stop(0); serverThreads.close(); naverThreads.close(); client.close(); fixtures.clear(); images.clear();
    }
}
