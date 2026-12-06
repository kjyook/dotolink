package com.pinpop.extractionjob.benchmark.comparison;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URLDecoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.*;

import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol;
import static com.pinpop.extractionjob.benchmark.comparison.ComparisonHttpAdmission.Operation.*;

/** Exact production endpoint/credential binding; never an arbitrary HTTP proxy. */
final class ComparisonEndpointPolicy {
    record RunTargets(String run, String dataset, String store, String queue) {
        RunTargets {
            for (String id : new String[] { run, dataset, store, queue })
                if (id != null && !id.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("invalid pilot remote identity");
        }
        @Override public String toString() { return "RunTargets[redacted]"; }
    }
    private final Map<String, String> keys;
    private final String build, modelPath;
    private final BigDecimal actorMaxUsd;
    ComparisonEndpointPolicy(Map<String, String> capturedKeys, String build, BigDecimal actorMaxUsd, String model) {
        if (!capturedKeys.keySet().equals(Set.of("apify", "gemini", "naver-local", "tavily"))
                || capturedKeys.values().stream().anyMatch(value -> value == null || value.isBlank())
                || build == null || build.isBlank() || actorMaxUsd == null || actorMaxUsd.signum() < 0)
            throw new IllegalArgumentException("invalid captured pilot provider binding");
        this.keys = Map.copyOf(capturedKeys); this.build = build; this.actorMaxUsd = actorMaxUsd;
        this.modelPath = GeminiProtocol.endpointPath(model);
    }

    ComparisonHttpAdmission.Operation classify(String provider, HttpRequest request, RunTargets run) throws IOException {
        var uri = request.uri();
        if(provider.equals("discovery")) provider=switch(String.valueOf(uri.getHost())) {
            case "naverapihub.apigw.ntruss.com"->"naver-local";case "api.tavily.com"->"tavily";default->throw denied();};
        String host = switch (provider) { case "apify" -> "api.apify.com"; case "gemini" -> "generativelanguage.googleapis.com";
            case "naver-local" -> "naverapihub.apigw.ntruss.com"; case "tavily" -> "api.tavily.com"; default -> throw denied(); };
        if (!"https".equals(uri.getScheme()) || !host.equals(uri.getHost()) || (uri.getPort() != -1 && uri.getPort() != 443)
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null || !uri.getRawPath().equals(uri.getPath())) throw denied();
        if(provider.equals("naver-local")){
            var local=tools.jackson.databind.json.JsonMapper.builder().build().readTree(keys.get(provider));
            if(!request.headers().allValues("X-NCP-APIGW-API-KEY-ID").equals(List.of(local.path("clientId").asText()))
                    ||!request.headers().allValues("X-NCP-APIGW-API-KEY").equals(List.of(local.path("clientSecret").asText())))throw denied();
        }else{
            String header=provider.equals("gemini")?"x-goog-api-key":"Authorization";
            String value=(provider.equals("gemini")?"":"Bearer ")+keys.get(provider);
            if(!request.headers().allValues(header).equals(List.of(value)))throw denied();
        }
        Map<String, String> query = query(uri.getRawQuery());
        String path = uri.getPath(), method = request.method();
        if (provider.equals("gemini")) {
            if (method.equals("POST") && path.equals(modelPath) && query.isEmpty()) return GENERATE;
            throw denied();
        }
        if (provider.equals("naver-local")) {
            if(method.equals("GET")&&path.equals("/search/v1/local")&&query.keySet().equals(Set.of("query","display","start","sort","format"))
                    &&!query.get("query").isBlank()&&query.get("display").equals("5")&&query.get("start").equals("1")
                    &&query.get("sort").equals("random")&&query.get("format").equals("json"))return NAVER_LOCAL;
            throw denied();
        }
        if(provider.equals("tavily")){
            if(!method.equals("POST")||!path.equals("/extract")||!query.isEmpty())throw denied();
            var data=tools.jackson.databind.json.JsonMapper.builder().build().readTree(body(request));
            var names=new HashSet<String>();data.properties().forEach(e->names.add(e.getKey()));
            if(!names.equals(Set.of("urls","extract_depth","format","timeout","include_usage","include_images","include_favicon"))
                    ||!data.path("extract_depth").asText().equals("basic")||!data.path("format").asText().equals("markdown")
                    ||!data.path("timeout").isIntegralNumber()||data.path("timeout").asLong()!=Math.max(1,Math.min(20,request.timeout().orElseThrow(ComparisonEndpointPolicy::denied).toSeconds()-2))
                    ||!data.path("include_usage").isBoolean()||!data.path("include_usage").asBoolean()
                    ||!data.path("include_images").isBoolean()||data.path("include_images").asBoolean()
                    ||!data.path("include_favicon").isBoolean()||data.path("include_favicon").asBoolean()
                    ||!data.path("urls").isArray()||data.path("urls").size()!=1)throw denied();
            var url=java.net.URI.create(data.path("urls").get(0).asText());
            if(!"https".equals(url.getScheme())||!"search.naver.com".equals(url.getHost())||url.getPort()!=-1
                    ||url.getUserInfo()!=null||url.getFragment()!=null||!"/search.naver".equals(url.getPath())
                    ||!query(url.getRawQuery()).keySet().equals(Set.of("query")))throw denied();
            return TAVILY_EXTRACT;
        }
        if (path.equals("/v2/acts/apify~instagram-scraper/runs") && method.equals("POST")) {
            if (!query.keySet().equals(Set.of("build", "timeout", "waitForFinish", "maxTotalChargeUsd", "restartOnError"))
                    || !query.get("build").equals(build) || !query.get("timeout").equals("45")
                    || !query.get("waitForFinish").equals("5") || !query.get("restartOnError").equals("false")) throw denied();
            try { if (new BigDecimal(query.get("maxTotalChargeUsd")).compareTo(actorMaxUsd) != 0) throw denied(); }
            catch (NumberFormatException invalid) { throw denied(); }
            return CREATE;
        }
        if (run == null || run.run() == null) throw denied();
        if (path.equals("/v2/actor-runs/" + run.run())) {
            if (method.equals("DELETE") && query.isEmpty()) return DELETE_RUN;
            if (method.equals("GET") && query.equals(Map.of("waitForFinish", "5"))) return OBSERVE;
            if (method.equals("GET") && query.equals(Map.of("waitForFinish", "2"))) return CLEANUP_OBSERVE;
        }
        if (path.equals("/v2/actor-runs/" + run.run() + "/abort") && method.equals("POST")
                && query.equals(Map.of("gracefully", "false"))) return ABORT;
        if (run.dataset() != null && path.equals("/v2/datasets/" + run.dataset() + "/items") && method.equals("GET")
                && query.equals(Map.of("limit", "2", "fields", "type,shortCode,caption,url,inputUrl,productType,displayUrl,error,errorDescription,requestErrorMessages"))) return RESULT;
        if (method.equals("DELETE") && query.isEmpty()) {
            if (run.dataset() != null && path.equals("/v2/datasets/" + run.dataset())) return DELETE_DATASET;
            if (run.store() != null && path.equals("/v2/key-value-stores/" + run.store())) return DELETE_STORE;
            if (run.queue() != null && path.equals("/v2/request-queues/" + run.queue())) return DELETE_QUEUE;
        }
        throw denied();
    }
    private static byte[] body(HttpRequest request)throws IOException {
        var result=new java.util.concurrent.CompletableFuture<byte[]>();var buffer=new java.io.ByteArrayOutputStream();
        request.bodyPublisher().orElseThrow(ComparisonEndpointPolicy::denied).subscribe(new java.util.concurrent.Flow.Subscriber<java.nio.ByteBuffer>(){
            private java.util.concurrent.Flow.Subscription subscription;
            public void onSubscribe(java.util.concurrent.Flow.Subscription value){subscription=value;value.request(1);}
            public void onNext(java.nio.ByteBuffer item){if(item.remaining()>262144-buffer.size()){subscription.cancel();result.completeExceptionally(denied());return;}
                byte[] bytes=new byte[item.remaining()];item.get(bytes);buffer.writeBytes(bytes);subscription.request(1);}
            public void onError(Throwable failure){result.completeExceptionally(denied());}
            public void onComplete(){result.complete(buffer.toByteArray());}
        });
        try{return result.get(1,java.util.concurrent.TimeUnit.SECONDS);}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw denied();}
        catch(java.util.concurrent.ExecutionException|java.util.concurrent.TimeoutException e){throw denied();}
    }
    private static Map<String, String> query(String raw) throws IOException {
        var values = new HashMap<String, String>();
        if (raw == null) return values;
        try {
            for (String pair : raw.split("&", -1)) {
                String[] parts = pair.split("=", -1);
                if (parts.length != 2) throw denied();
                String key = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
                String value = URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
                if (values.putIfAbsent(key, value) != null) throw denied();
            }
        } catch (IllegalArgumentException malformed) { throw denied(); }
        return values;
    }
    private static IOException denied() { return new IOException("pilot provider endpoint binding differs"); }
    @Override public String toString() { return "ComparisonEndpointPolicy[redacted]"; }
}
