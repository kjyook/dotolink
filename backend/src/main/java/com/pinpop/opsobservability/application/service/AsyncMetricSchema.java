package com.pinpop.opsobservability.application.service;

import java.util.Map;
import java.util.Set;

/** Profile is allowed only on the existing feature-owned families that define it. */
public final class AsyncMetricSchema {
    private static final Set<String> PROFILES = Set.of("LEGACY_V1", "QUALITY_V2", "NAVER_V1");
    private static final Set<String> STAGES = Set.of("accept_response", "admission_commit", "queue_wait", "claim",
        "dispatch_checkpoint", "provider_pipeline", "apify", "gemini", "kakao", "cache_hit", "cache_miss", "cache_write", "result_commit", "accept_to_terminal");
    private static final Set<String> OUTCOMES = Set.of("attempted", "accepted", "replay", "rejected", "request_invalid",
        "unauthorized", "conflict", "rate_limited", "unavailable", "ready", "partial_ready", "no_candidate", "failed", "unknown");
    private AsyncMetricSchema() { }

    public static boolean accepts(String name, Map<String, String> tags) {
        if (!PROFILES.contains(tags.getOrDefault("profile", "")) || !Set.of("api", "worker").contains(tags.getOrDefault("role", ""))) return false;
        return switch (name) {
            case "pinpop.extraction.jobs.stage" -> tags.keySet().equals(Set.of("role", "stage", "profile", "outcome"))
                && STAGES.contains(tags.get("stage")) && OUTCOMES.contains(tags.get("outcome"));
            case "pinpop.extraction.jobs.worker.failure" -> tags.keySet().equals(Set.of("role", "profile", "reason"))
                && Set.of("preparation_exception", "completion_exception", "completion_rejected").contains(tags.get("reason"));
            default -> false;
        };
    }
}
