package com.pinpop.extractionjob.benchmark;

import com.sun.net.httpserver.HttpExchange;
import com.pinpop.extractionjob.benchmark.comparison.ComparisonFaultScripts;
import com.pinpop.extractionjob.benchmark.comparison.ComparisonFaultScripts.Case;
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
public final class CapacityComparisonProviders implements AutoCloseable {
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
    private final Case fault;

    public CapacityComparisonProviders(tools.jackson.databind.JsonNode plan) throws IOException {
        this(plan, () -> { });
    }
    public CapacityComparisonProviders(tools.jackson.databind.JsonNode plan, Runnable beforeCreateResponse) throws IOException {
        this(plan,beforeCreateResponse,Case.NORMAL);
    }
    public CapacityComparisonProviders(tools.jackson.databind.JsonNode plan, Runnable beforeCreateResponse,Case fault) throws IOException {
        this.fault=Objects.requireNonNull(fault);
        this.beforeCreateResponse = Objects.requireNonNull(beforeCreateResponse);
        for (String provider : List.of("apify", "gemini", "naver-local", "tavily")) {
            int cap = plan.path("providerConcurrentCap").path(provider).asInt();
            int delay = plan.path("providerDelayMillis").path(provider).asInt();
            if (cap < 1 || cap > 4 || delay < 0 || delay > 1000) throw new IllegalArgumentException("invalid synthetic provider limit");
            limits.put(provider, new Semaphore(cap)); delays.put(provider, delay);
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
    }

    public URI origin() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort()); }
    public Map<String, Integer> counts() { return snapshot(counts); }
    public Map<String, Integer> maxima() { return snapshot(maxima); }
    private static Map<String, Integer> snapshot(Map<String, AtomicInteger> values) {
        var result = new TreeMap<String, Integer>();
        values.forEach((key, value) -> result.put(key, value.get()));
        return result;
    }
    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String provider = path.equals("/search/v1/local") ? "naver-local" : path.equals("/extract")?"tavily":path.startsWith("/v2/")?"apify":"gemini";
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
                    : provider.equals("gemini") ? "generate" : provider.equals("tavily") ? "extract" : "keyword";
            counts.computeIfAbsent(provider + "." + operation, ignored -> new AtomicInteger()).incrementAndGet();
            Thread.sleep(delays.get(provider));
            switch (provider) {
                case "apify" -> apify(exchange, path);
                case "gemini" -> gemini(exchange);
                case "naver-local" -> local(exchange);
                default -> extract(exchange);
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
            if (!url.matches("https://www\\.instagram\\.com/p/Bench(?:Success|Address|Precision|Partial|SoftPartial|Empty|Rate|Timeout|Slow|LocalError)[0-9]*/"))
                throw new IllegalArgumentException("unknown synthetic input");
            int injected=ComparisonFaultScripts.createStatus(fault);
            if(injected!=0){respond(exchange,injected,Map.of());return;}
            if (url.contains("Rate")) { respond(exchange, 429, Map.of()); return; }
            String id = "synth" + sequence.incrementAndGet();
            inputs.put(id, url);
            if(fault==Case.CREATE_EOF){exchange.close();return;}
            beforeCreateResponse.run();
            respond(exchange, 201, run(id, url.contains("Timeout") ? "TIMED-OUT" : "RUNNING"));
        } else if (path.contains("/datasets/")) {
            String id = path.split("/")[3];
            String url = Objects.requireNonNull(inputs.get(id));
            String caption = url.contains("LocalError")?"서울 성수동 합성HTTP오류카페":url.contains("Slow")?"서울 성수동 합성느린카페":url.contains("Address")?"카페 주소: 서울특별시 성동구 왕십리로 10":url.contains("SoftPartial") ? PARTIAL.replace("합성오류카페", "합성일시오류카페")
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
        return Map.of("data", Map.of("id", id, "status", status, "buildNumber", "0.0.798",
                "options", Map.of("maxTotalChargeUsd", 0.05), "pricingInfo", Map.of("pricingModel", "PAY_PER_EVENT"),
                "stats", Map.of("restartCount", 0, "rebootCount", 0, "resurrectCount", 0),
                "defaultDatasetId", id, "defaultKeyValueStoreId", id, "defaultRequestQueueId", id));
    }

    private void gemini(HttpExchange exchange) throws IOException {
        String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        var body = json.readTree(request);
        String input = body.path("contents").get(0).path("parts").get(0).path("text").asText();
        if(fault==Case.GEMINI_EOF){exchange.close();return;}
        boolean quality = request.contains("nonCandidateMentions");
        List<Map<String, Object>> places = new ArrayList<>();
        places.add(place(input.contains("합성HTTP오류카페")?"합성HTTP오류카페":input.contains("합성느린카페")?"합성느린카페":input.contains("합성빈카페") ? "합성빈카페" : input.contains("합성정밀카페") ? "합성정밀카페" : "합성카페", quality));
        if (input.contains("합성오류카페")) places.add(place("합성오류카페", quality));
        if (input.contains("합성일시오류카페")) places.add(place("합성일시오류카페", quality));
        if(input.contains("왕십리로")){
            places.clear();var address=new LinkedHashMap<>(place("",true));address.put("placeName",field(null));
            address.put("addressHint",field("서울특별시 성동구 왕십리로 10"));address.put("regionHint",field("서울특별시 성동구"));address.put("contextHint",field("카페"));
            address.put("entryEvidenceQuote","카페 주소: 서울특별시 성동구 왕십리로 10");places.add(address);
        }
        var output = new LinkedHashMap<String, Object>();
        output.put("collectionContext", Map.of("collectionRegionText", field(input.contains("왕십리로")?"서울특별시 성동구":"서울 성수동"), "declaredPlaceCount", field(null)));
        var title = new LinkedHashMap<String, Object>(); title.put("value", null); title.put("evidenceQuotes", List.of());
        output.put("sourcePresentation", Map.of("status", "NOT_STATED", "title", title, "tags", List.of()));
        output.put("sharedPlaceClaims", List.of()); output.put("places", places);
        if (quality) output.put("nonCandidateMentions", List.of());
        respond(exchange, 200, Map.of("modelVersion","gemini-3.5-flash-lite","candidates", List.of(Map.of("content", Map.of("parts",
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

    private void local(HttpExchange exchange)throws IOException{
        String query=URLDecoder.decode(exchange.getRequestURI().getRawQuery(),StandardCharsets.UTF_8);
        if(query.contains("합성HTTP오류카페")){respond(exchange,500,Map.of());return;}
        if(query.contains("합성느린카페")){counts.computeIfAbsent("naver-local.slowHeader",ignored->new AtomicInteger()).incrementAndGet();try{Thread.sleep(350);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("fixture slow interrupted");}}
        if(query.contains("합성빈카페")){respond(exchange,200,Map.of("items",List.of()));return;}
        if(query.contains("합성느린카페")){respondSlow(exchange);return;}
        String name=query.contains("주소카페")?"주소카페":"합성카페";
        respond(exchange,200,Map.of("items",List.of(Map.of("title",name,"category","카페,디저트", "roadAddress","서울특별시 성동구 왕십리로 10",
            "address","서울특별시 성동구 성수동1가 1","mapx","1270470000","mapy","375470000","link","https://example.invalid/fixture"))));
    }
    private void extract(HttpExchange exchange)throws IOException{
        var request=json.readTree(exchange.getRequestBody().readNBytes(262145));String url=request.path("urls").get(0).asText();
        String address="서울특별시 성동구 왕십리로 10";
        String module=address+"\n\n[길찾기](https://map.naver.com/p/directions/-/1,2,"+encoded(address)+",1,PLACE_POI/-/car)\n\n지번서울특별시 성동구 성수동1가 1\n\n*이 주소의 장소*\n\n"
            +"* [주소카페카페,디저트](https://map.naver.com/p/entry/place/1001?lng=127.047&lat=37.547)\n\n  [길찾기](https://map.naver.com/p/directions/-/1,2,"+encoded("주소카페")+",1001,PLACE_POI/-/car)\n\n";
        respond(exchange,200,Map.of("results",List.of(Map.of("url",url,"raw_content",module)),"failed_results",List.of(),"usage",Map.of("credits",new java.math.BigDecimal("0.25"))));
    }
    private static String encoded(String value){return java.net.URLEncoder.encode(value,StandardCharsets.UTF_8).replace("+","%20");}
    private void respondSlow(HttpExchange exchange)throws IOException{
        byte[] bytes=json.writeValueAsBytes(Map.of("items",List.of(Map.of("title","합성느린카페","category","카페,디저트","roadAddress","서울특별시 성동구 왕십리로 10","address","서울특별시 성동구 성수동1가 1","mapx","1270470000","mapy","375470000","link","https://example.invalid/fixture"))));
        exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,bytes.length);
        int half=bytes.length/2;exchange.getResponseBody().write(bytes,0,half);exchange.getResponseBody().flush();
        counts.computeIfAbsent("naver-local.slowBody",ignored->new AtomicInteger()).incrementAndGet();
        try{Thread.sleep(300);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("fixture slow body interrupted");}
        exchange.getResponseBody().write(bytes,half,bytes.length-half);
    }
    private void respond(HttpExchange exchange, int status, Object value) throws IOException {
        String path=exchange.getRequestURI().getPath();String provider=path.equals("/search/v1/local")?"naver-local":path.equals("/extract")?"tavily":path.startsWith("/v2/")?"apify":"gemini";
        counts.computeIfAbsent(provider+".http"+status,ignored->new AtomicInteger()).incrementAndGet();
        byte[] bytes = value == null ? new byte[0] : json.writeValueAsBytes(value);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, status == 204 ? -1 : bytes.length);
        if (status != 204) exchange.getResponseBody().write(bytes);
    }
    @Override public void close() { server.stop(0); executor.close(); }
}
