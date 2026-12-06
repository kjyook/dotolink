package com.pinpop.opsobservability.application.service;

import java.util.Map;
import java.util.Set;

/** Closed schema shared only inside opsobservability; unrelated business meters keep their schema. */
public final class ProviderMetricSchema {
    public static final String PREFIX = "pinpop.provider.";
    public static final String DISPATCH = PREFIX + "dispatches";
    public static final String RESULT = PREFIX + "attempt.results";
    public static final String USAGE = PREFIX + "usage.units";
    public static final String ESTIMATED = PREFIX + "estimated.cost.usd";
    public static final String REPORTED = PREFIX + "reported.cost.usd";
    public static final String COST = PREFIX + "cost.observations";
    public static final String PRICE = PREFIX + "price.config.valid";
    public static final Set<String> OUTCOMES = Set.of("success", "http_error", "timeout", "cancelled", "transport_error", "invalid_response");
    public static final Set<String> STATES = Set.of("estimated", "reported_provisional", "missing_usage", "missing_price", "unsupported", "resumed_unaccounted");
    private static final Map<String, Set<String>> DISPATCHES = Map.of(
            "gemini", Set.of("generate_content", "batch_embed_contents"), "apify", Set.of("run_create", "run_control", "dataset_read", "cleanup"),
            "tavily", Set.of("research_create", "research_poll", "search", "extract", "serp_extract"),
            "naver_local",Set.of("local_search"),"naver_geocode",Set.of("geocode"),
            "kakao", Set.of("keyword_search", "address_search", "walking_route"));
    private static final Map<String, Set<String>> BILLABLE = Map.of(
            "gemini", Set.of("generate_content", "batch_embed_contents"), "apify", Set.of("actor_run"),
            "tavily", Set.of("research_run", "search", "extract", "serp_extract"),
            "naver_local",Set.of("local_search"),"naver_geocode",Set.of("geocode"),
            "kakao", Set.of("keyword_search", "address_search", "walking_route"));
    private ProviderMetricSchema() { }
    public static boolean dispatch(String provider, String operation) { return DISPATCHES.getOrDefault(provider, Set.of()).contains(operation); }
    public static boolean billable(String provider, String operation) { return BILLABLE.getOrDefault(provider, Set.of()).contains(operation); }
    public static String model(String provider, String model) {
        return provider.equals("gemini") ? Set.of("gemini-3.5-flash-lite","gemini-embedding-2").contains(model) ? model : "other" : "none";
    }
    public static Set<String> units(String provider,String operation) {
        return "gemini".equals(provider)&&"batch_embed_contents".equals(operation)?Set.of("input_uncached_token"):units(provider);
    }
    public static Set<String> units(String provider) {
        return switch (provider) {
            case "gemini" -> Set.of("input_uncached_token", "input_cached_token", "output_token", "thinking_token");
            case "tavily" -> Set.of("credit"); case "apify" -> Set.of("run"); case "kakao","naver_local","naver_geocode" -> Set.of("request"); default -> Set.of();
        };
    }
    public static boolean accepts(String name, Map<String, String> tags, Set<String> versions) {
        if (name.equals(PRICE)) return tags.isEmpty();
        boolean dispatch = name.equals(DISPATCH) || name.equals(RESULT);
        if (!dispatch && !Set.of(USAGE, ESTIMATED, REPORTED, COST).contains(name)) return false;
        Set<String> keys = name.equals(REPORTED) ? Set.of("provider", "operation")
                : name.equals(RESULT) ? Set.of("provider", "operation", "model", "outcome")
                : name.equals(USAGE) ? Set.of("provider", "operation", "model", "unit")
                : name.equals(ESTIMATED) ? Set.of("provider", "operation", "model", "price_version")
                : name.equals(COST) ? Set.of("provider", "operation", "model", "state") : Set.of("provider", "operation", "model");
        if (!tags.keySet().equals(keys)) return false;
        String provider = tags.get("provider"), operation = tags.get("operation");
        if (!(dispatch ? dispatch(provider, operation) : billable(provider, operation))) return false;
        if (name.equals(REPORTED)) return provider.equals("apify") && operation.equals("actor_run");
        String model = tags.get("model");
        if (!model(provider, model).equals(model)) return false;
        if (provider.equals("gemini") && !model.equals("other")
                && !(operation.equals("batch_embed_contents") ? model.equals("gemini-embedding-2") : model.equals("gemini-3.5-flash-lite"))) return false;
        return (!name.equals(RESULT) || OUTCOMES.contains(tags.get("outcome")))
                && (!name.equals(USAGE) || units(provider,operation).contains(tags.get("unit")))
                && (!name.equals(COST) || STATES.contains(tags.get("state")))
                && (!name.equals(ESTIMATED) || versions.contains(tags.get("price_version")));
    }
}
