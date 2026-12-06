package com.pinpop.extractionjob.benchmark;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.ObjectMapper;

/** Finite synthetic HTTP scripts. This server has no outbound network or credentials. */
final class SyntheticProviders implements AutoCloseable {
    static final String SUCCESS = "서울 성수동 합성카페";
    static final String PARTIAL = "1. 서울 성수동 합성카페\n2. 서울 성수동 합성오류카페";
    static final String EMPTY = "서울 성수동 합성빈카페";
    private final ObjectMapper json = new ObjectMapper();
    private final HttpServer server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, String> inputs = new ConcurrentHashMap<>();
    private final AtomicInteger sequence = new AtomicInteger();
    private final Map<String, AtomicInteger> counts = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> active = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> maxima = new ConcurrentHashMap<>();
    private final Map<String, Semaphore> limits = new HashMap<>();
    private final Map<String, Integer> delays = new HashMap<>();
    private final Runnable beforeCreateResponse;

    SyntheticProviders(tools.jackson.databind.JsonNode plan) throws IOException {
        this(plan, () -> { });
    }
    SyntheticProviders(tools.jackson.databind.JsonNode plan, Runnable beforeCreateResponse) throws IOException {
        this.beforeCreateResponse = Objects.requireNonNull(beforeCreateResponse);
        for (String provider : List.of("apify", "gemini", "kakao")) {
            int cap = plan.path("providerConcurrentCap").path(provider).asInt();
            int delay = plan.path("providerDelayMillis").path(provider).asInt();
            if (cap < 1 || cap > 2 || delay < 0 || delay > 1000) throw new IllegalArgumentException("invalid synthetic provider limit");
            limits.put(provider, new Semaphore(cap)); delays.put(provider, delay);
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
    }

    URI origin() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort()); }
    Map<String, Integer> counts() { return snapshot(counts); }
    Map<String, Integer> maxima() { return snapshot(maxima); }
    private static Map<String, Integer> snapshot(Map<String, AtomicInteger> values) {
        var result = new TreeMap<String, Integer>();
        values.forEach((key, value) -> result.put(key, value.get()));
        return result;
    }
    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String provider = path.startsWith("/v2/local/") ? "kakao" : path.startsWith("/v2/") ? "apify" : "gemini";
        Semaphore limit = limits.get(provider);
        boolean acquired = false;
        try {
            if (!limit.tryAcquire(5, TimeUnit.SECONDS)) throw new IllegalStateException("synthetic provider cap timeout");
            acquired = true;
            int current = active.computeIfAbsent(provider, ignored -> new AtomicInteger()).incrementAndGet();
            maxima.computeIfAbsent(provider, ignored -> new AtomicInteger()).accumulateAndGet(current, Math::max);
            String operation = provider.equals("apify")
                    ? exchange.getRequestMethod().equals("DELETE") ? "cleanup_delete"
                    : path.contains("/acts/") ? "create" : path.contains("/datasets/") ? "result_read" : "observe"
                    : provider.equals("gemini") ? "generate" : "keyword";
            counts.computeIfAbsent(provider + "." + operation, ignored -> new AtomicInteger()).incrementAndGet();
            Thread.sleep(delays.get(provider));
            switch (provider) {
                case "apify" -> apify(exchange, path);
                case "gemini" -> gemini(exchange);
                default -> kakao(exchange);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            respond(exchange, 503, Map.of());
        } catch (RuntimeException invalid) {
            respond(exchange, 500, Map.of("error", "SYNTHETIC_SCRIPT_FAILED"));
        } finally {
            if (acquired) { active.get(provider).decrementAndGet(); limit.release(); }
            exchange.close();
        }
    }

    private void apify(HttpExchange exchange, String path) throws IOException {
        if (exchange.getRequestMethod().equals("DELETE")) { respond(exchange, 204, null); return; }
        if (path.contains("/acts/")) {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            String url = body.path("directUrls").get(0).asText();
            if (!url.matches("https://www\\.instagram\\.com/p/Bench(?:Success|Precision|Partial|SoftPartial|Empty|Rate|Timeout)[0-9]*/"))
                throw new IllegalArgumentException("unknown synthetic input");
            if (url.contains("Rate")) { respond(exchange, 429, Map.of()); return; }
            String id = "synth" + sequence.incrementAndGet();
            inputs.put(id, url);
            beforeCreateResponse.run();
            respond(exchange, 201, run(id, url.contains("Timeout") ? "TIMED-OUT" : "RUNNING"));
        } else if (path.contains("/datasets/")) {
            String id = path.split("/")[3];
            String url = Objects.requireNonNull(inputs.get(id));
            String caption = url.contains("SoftPartial") ? PARTIAL.replace("합성오류카페", "합성일시오류카페")
                    : url.contains("Partial") ? PARTIAL : url.contains("Empty") ? EMPTY
                    : url.contains("Precision") ? "서울 성수동 합성정밀카페" : SUCCESS;
            respond(exchange, 200, List.of(Map.of("type", "Image", "shortCode", url.split("/")[4],
                    "caption", caption, "url", url, "inputUrl", url, "productType", "feed")));
        } else {
            String id = path.split("/")[3];
            respond(exchange, 200, run(id, Objects.requireNonNull(inputs.get(id)).contains("Timeout") ? "TIMED-OUT" : "SUCCEEDED"));
        }
    }

    private static Map<String, Object> run(String id, String status) {
        return Map.of("data", Map.of("id", id, "status", status, "buildNumber", "1.2.3",
                "options", Map.of("maxTotalChargeUsd", 0.05), "pricingInfo", Map.of("pricingModel", "PAY_PER_EVENT"),
                "stats", Map.of("restartCount", 0, "rebootCount", 0, "resurrectCount", 0),
                "defaultDatasetId", id, "defaultKeyValueStoreId", id, "defaultRequestQueueId", id));
    }

    private void gemini(HttpExchange exchange) throws IOException {
        String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        var body = json.readTree(request);
        String input = body.path("contents").get(0).path("parts").get(0).path("text").asText();
        boolean quality = request.contains("nonCandidateMentions");
        List<Map<String, Object>> places = new ArrayList<>();
        places.add(place(input.contains("합성빈카페") ? "합성빈카페" : input.contains("합성정밀카페") ? "합성정밀카페" : "합성카페", quality));
        if (input.contains("합성오류카페")) places.add(place("합성오류카페", quality));
        if (input.contains("합성일시오류카페")) places.add(place("합성일시오류카페", quality));
        var output = new LinkedHashMap<String, Object>();
        output.put("collectionContext", Map.of("collectionRegionText", field("서울 성수동"), "declaredPlaceCount", field(null)));
        var title = new LinkedHashMap<String, Object>(); title.put("value", null); title.put("evidenceQuotes", List.of());
        output.put("sourcePresentation", Map.of("status", "NOT_STATED", "title", title, "tags", List.of()));
        output.put("sharedPlaceClaims", List.of()); output.put("places", places);
        if (quality) output.put("nonCandidateMentions", List.of());
        respond(exchange, 200, Map.of("candidates", List.of(Map.of("content", Map.of("parts",
                List.of(Map.of("text", json.writeValueAsString(output)))), "finishReason", "STOP")),
                "usageMetadata", Map.of("promptTokenCount", 100, "candidatesTokenCount", 100, "totalTokenCount", 200)));
    }

    private static Map<String, Object> place(String name, boolean quality) {
        var value = new LinkedHashMap<String, Object>();
        value.put("placeName", field(name)); value.put("branchHint", field(null));
        value.put("regionHint", field("서울 성수동")); value.put("addressHint", field(null)); value.put("contextHint", field(null));
        value.put("attribution", Map.of("status", "NOT_STATED_FOR_PLACE", "ambiguousEvidenceQuotes", List.of()));
        var summary = new LinkedHashMap<String, Object>(); summary.put("value", null); summary.put("evidenceQuotes", List.of());
        value.put("summary", summary); value.put("keywords", List.of()); value.put("mentionedItems", List.of()); value.put("businessHours", List.of());
        if (quality) value.put("entryEvidenceQuote", null);
        return value;
    }
    private static Map<String, Object> field(String text) {
        var result = new LinkedHashMap<String, Object>(); result.put("value", text); result.put("evidenceQuote", text); return result;
    }

    private void kakao(HttpExchange exchange) throws IOException {
        String query = URLDecoder.decode(exchange.getRequestURI().getRawQuery(), StandardCharsets.UTF_8);
        if (query.contains("합성일시오류카페")) { respond(exchange, 503, Map.of()); return; }
        if (query.contains("합성오류카페")) { respond(exchange, 429, Map.of()); return; }
        if (query.contains("합성빈카페")) { respond(exchange, 200, Map.of("meta", Map.of("is_end", true, "pageable_count", 0), "documents", List.of())); return; }
        var place = new LinkedHashMap<String, Object>();
        place.put("id", "1001"); place.put("place_name", "합성카페"); place.put("category_name", "음식점 > 카페");
        place.put("category_group_code", "CE7"); place.put("category_group_name", "카페"); place.put("phone", "");
        place.put("address_name", "서울 성동구 성수동1가 1"); place.put("road_address_name", "서울 성동구 합성로 1");
        place.put("x", query.contains("합성정밀카페") ? "127.0470" : "127.047");
        place.put("y", query.contains("합성정밀카페") ? "37.5470" : "37.547");
        place.put("place_url", "https://place.map.kakao.com/1001"); place.put("distance", "0");
        respond(exchange, 200, Map.of("meta", Map.of("is_end", true, "pageable_count", 1), "documents", List.of(place)));
    }
    private void respond(HttpExchange exchange, int status, Object value) throws IOException {
        byte[] bytes = value == null ? new byte[0] : json.writeValueAsBytes(value);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, status == 204 ? -1 : bytes.length);
        if (status != 204) exchange.getResponseBody().write(bytes);
    }
    @Override public void close() { server.stop(0); executor.close(); }
}
