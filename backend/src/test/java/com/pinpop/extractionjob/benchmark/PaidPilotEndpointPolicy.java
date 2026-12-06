package com.pinpop.extractionjob.benchmark;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URLDecoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.*;

import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol;
import static com.pinpop.extractionjob.benchmark.PaidPilotHttpAdmission.Operation.*;

/** Exact production endpoint/credential binding; never an arbitrary HTTP proxy. */
final class PaidPilotEndpointPolicy {
    record RunTargets(String run, String dataset, String store, String queue) {
        RunTargets {
            for (String id : new String[] { run, dataset, store, queue })
                if (id != null && !id.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("invalid pilot remote identity");
        }
        @Override public String toString() { return "RunTargets[redacted]"; }
    }
    private final Map<String, String> keys;
    private final String build, modelPath;
    private final String actorTimeout;
    private final BigDecimal actorMaxUsd;
    PaidPilotEndpointPolicy(Map<String, String> capturedKeys, String build, BigDecimal actorMaxUsd, String model) {
        this(capturedKeys, build, actorMaxUsd, model, 45);
    }
    PaidPilotEndpointPolicy(Map<String, String> capturedKeys, String build, BigDecimal actorMaxUsd, String model,
            int actorTimeoutSeconds) {
        if (actorTimeoutSeconds != 45 && actorTimeoutSeconds != 60)
            throw new IllegalArgumentException("unsupported pilot actor timeout");
        if (!capturedKeys.keySet().equals(Set.of("apify", "gemini", "kakao"))
                || capturedKeys.values().stream().anyMatch(value -> value == null || value.isBlank())
                || build == null || build.isBlank() || actorMaxUsd == null || actorMaxUsd.signum() < 0)
            throw new IllegalArgumentException("invalid captured pilot provider binding");
        this.keys = Map.copyOf(capturedKeys); this.build = build; this.actorMaxUsd = actorMaxUsd;
        this.actorTimeout = Integer.toString(actorTimeoutSeconds);
        this.modelPath = GeminiProtocol.endpointPath(model);
    }

    PaidPilotHttpAdmission.Operation classify(String provider, HttpRequest request, RunTargets run) throws IOException {
        var uri = request.uri();
        String host = switch (provider) { case "apify" -> "api.apify.com"; case "gemini" -> "generativelanguage.googleapis.com";
            case "kakao" -> "dapi.kakao.com"; default -> throw denied(); };
        if (!"https".equals(uri.getScheme()) || !host.equals(uri.getHost()) || (uri.getPort() != -1 && uri.getPort() != 443)
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null || !uri.getRawPath().equals(uri.getPath())) throw denied();
        String header = provider.equals("gemini") ? "x-goog-api-key" : "Authorization";
        String value = (provider.equals("apify") ? "Bearer " : provider.equals("kakao") ? "KakaoAK " : "") + keys.get(provider);
        if (!request.headers().allValues(header).equals(List.of(value))) throw denied();
        Map<String, String> query = query(uri.getRawQuery());
        String path = uri.getPath(), method = request.method();
        if (provider.equals("gemini")) {
            if (method.equals("POST") && path.equals(modelPath) && query.isEmpty()) return GENERATE;
            throw denied();
        }
        if (provider.equals("kakao")) {
            if (method.equals("GET") && path.equals("/v2/local/search/keyword.json")
                    && query.keySet().equals(Set.of("query", "page", "size", "sort")) && !query.get("query").isBlank()
                    && query.get("page").equals("1") && query.get("size").equals("5") && query.get("sort").equals("accuracy")) return KEYWORD;
            throw denied();
        }
        if (path.equals("/v2/acts/apify~instagram-scraper/runs") && method.equals("POST")) {
            if (!query.keySet().equals(Set.of("build", "timeout", "waitForFinish", "maxTotalChargeUsd", "restartOnError"))
                    || !query.get("build").equals(build) || !query.get("timeout").equals(actorTimeout)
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
    @Override public String toString() { return "PaidPilotEndpointPolicy[redacted]"; }
}
