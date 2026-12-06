package com.pinpop.opsobservability.application.service;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Closed export schema; no provider payloads or feature state enter the platform filter. */
public final class NeutralMetricSchema {
    private static final String ENRICHMENT = "pinpop.neutral.enrichment.";
    private static final String IMAGES = "pinpop.neutral.images.";
    private static final Map<String, Set<String>> POLICY = Map.of(
        "profile", Set.of("naver-direct-enrichment.v1"), "parser", Set.of("naver-public-html.v1", "naver-public-html.v2", "naver-public-html.v3", "naver-public-html.v4", "naver-public-html.v5"),
        "images", Set.of("naver-direct-images.v1", "naver-direct-images.v2"));
    private static final Map<String, Set<String>> IMAGE_POLICY = Map.of("policy", Set.of("naver-direct-images.v1", "naver-direct-images.v2", "unclaimed"));
    private static final Map<String, Set<String>> CALL = Map.of(
        "operation", Set.of("NAVER_DIRECT_HTTP", "TAVILY_SEARCH", "TAVILY_EXTRACT_BASIC", "TAVILY_EXTRACT_ADVANCED",
            "MODEL_MAP", "MODEL_SELECTION", "MODEL_WEB", "MODEL_DESCRIPTION"),
        "outcome", Set.of("UNKNOWN", "SUCCEEDED", "DISABLED", "MISCONFIGURED", "TIMED_OUT", "RATE_LIMITED",
            "TRANSPORT_FAILED", "INVALID_OUTPUT", "RESPONSE_TOO_LARGE", "SAFETY_BLOCKED", "CANCELLED",
            "POLICY_REJECTED", "CLIENT_ERROR", "SERVER_ERROR"));
    private static final Map<String, Set<String>> ACQUISITION = Map.of(
        "layout", Set.of("NONE", "LIST_ONLY", "DETAIL_ONLY", "LIST_AND_DETAIL"),
        "status", Set.of("VALID", "PARTIAL", "UNKNOWN", "BLOCKED"),
        "reason", Set.of("NONE", "NOT_FOUND", "IDENTITY_UNVERIFIED", "ACCESS_BLOCKED", "UNAVAILABLE", "INVALID_RESPONSE"));
    private static final Map<String, Set<String>> TERMINAL = Map.of(
        "status", Set.of("PENDING", "PROCESSING", "RETRY_WAIT", "READY", "PARTIAL", "FAILED", "SKIPPED"),
        "reason", Set.of("NONE", "SOURCE_INCOMPLETE", "IDENTITY_UNVERIFIED", "ACCESS_BLOCKED", "PROVIDER_UNAVAILABLE",
            "BUDGET_EXHAUSTED", "ATTEMPT_EXHAUSTED", "DEADLINE", "STALE_TARGET", "CAPABILITY_EXPIRED", "OWNER_INACTIVE", "INTERNAL_FAILURE"));
    private static final Map<String, Set<String>> TRANSFER = Map.of(
        "operation", Set.of("DOWNLOAD_ENCODE", "UPLOAD"), "outcome", Set.of("SUCCEEDED", "FAILED"));
    private static final Map<String, Set<String>> COLLECTION = Map.of(
        "outcome", Set.of("READY", "EMPTY", "FAILED", "SKIPPED"),
        "reason", Set.of("NONE", "CAPACITY", "DISABLED", "REUSED_OR_BUSY", "LOW_RESOLUTION", "FAILED", "CANCELLED",
            "CAPABILITY_EXPIRED", "STALE_TARGET", "PERSISTENCE", "NO_IMAGE", "COLLECTED"));

    private static final Set<String> ENRICHMENT_TIMERS=Set.of(
        "pinpop.shared.enrichment.stage.duration","pinpop.shared.enrichment.image.put.duration",
        "pinpop.shared.images.codec.queue","pinpop.shared.images.codec.processing",
        "pinpop.enrichment.intent.stage.duration","pinpop.image.resource.duration","pinpop.provider.concurrency.stage.wait");
    private static final Set<String> IMAGE_REASONS=Set.of(
        "QUEUE_TIMEOUT","TIMEOUT","CONNECTION","DNS","HTTP_STATUS","HTTP_4XX","HTTP_5XX","UNAVAILABLE",
        "ACCESS_DENIED","RATE_LIMITED","INVALID_TARGET","REDIRECT_LIMIT","CONTENT_TYPE","INPUT_LIMIT","PIXEL_LIMIT",
        "FORMAT","ANIMATION","CODEC","OUTPUT_LIMIT","CANCELLED","LOW_RESOLUTION","STORAGE","PERSISTENCE","STALE",
        "TRANSPORT","FALLBACK_USED","NO_CANDIDATES","POLICY_BLOCKED","HOST_DEFERRED","UNKNOWN");
    private static final Set<String> IMAGE_EVENTS=Set.of(
        "CANDIDATES","METADATA_EXCLUDED","ATTEMPT","PUBLISHED","REPAIR_ADMITTED","REPAIR_READY","REPAIR_EMPTY",
        "REPAIR_FAILED","REPAIR_SKIPPED","FIRST_ATTEMPT","RECOVERY_ATTEMPT","RECOVERY_SUCCESS","ALL_SAME_HTTP",
        "SITE_STOPPED","HOST_COOLDOWN","HOST_DEFERRED","HOST_SKIPPED");
    private static final Set<String> IMAGE_KINDS=Set.of("CODEC","OCR");
    private static final String SHARED="pinpop.shared.enrichment.";
    private static final String SHARED_CODEC="pinpop.shared.images.codec.";
    private static final String IMAGE_RESOURCE="pinpop.image.resource.";
    private static final String WORKER_MEMORY="pinpop.worker.memory.";
    private static final Set<String> INTENT_OBSERVATION=Set.of(
        "pinpop.enrichment.intent.waiting","pinpop.enrichment.intent.oldest.seconds","pinpop.enrichment.intent.observed.at",
        "pinpop.enrichment.intent.deferred");
    private static final String INTENT_TIMING="pinpop.enrichment.intent.stage.duration";

    private NeutralMetricSchema() { }
    public static boolean enrichmentHistogram(String name){return ENRICHMENT_TIMERS.contains(name);}
    public static boolean owns(String name) {
        return name.startsWith(ENRICHMENT)||name.startsWith(IMAGES)||name.startsWith(SHARED)
            ||name.startsWith(SHARED_CODEC)||name.startsWith(IMAGE_RESOURCE)||name.startsWith(WORKER_MEMORY)
            ||name.equals(INTENT_TIMING)||INTENT_OBSERVATION.contains(name);
    }
    public static boolean accepts(String name, Map<String, String> tags) {
        Map<String, Set<String>> schema;
        if(name.startsWith(SHARED)){
            schema=switch(name.substring(SHARED.length())){
                case "cache"->Map.of("decision",Set.of("HIT","JOIN","MISS","STALE","COOLDOWN","SKIPPED"));
                case "terminals","duration"->Map.of("stage",Set.of("TEXT","IMAGE"),"status",Set.of("READY","PARTIAL","EMPTY","FAILED","SKIPPED"));
                case "reservations","calls","image.bytes","overdue","cleanup.backlog","cleanup.oldest.seconds",
                    "image.retry.after.seconds","slots.available","starts","jobs.dispatch.ready"->Map.of();
                case "image.events"->Map.of("event",IMAGE_EVENTS);
                case "image.outcomes"->Map.of("reason",IMAGE_REASONS);
                case "image.scoped.failures"->Map.of("policy",Set.of("v2","v3"),"source",Set.of("NAVER","TAVILY"),
                    "phase",Set.of("first","recovery"),"status",Set.of("none","401","403","429","502","503","504","1xx","2xx","3xx","4xx","5xx","other"),
                    "reason",IMAGE_REASONS);
                case "stage.duration"->Map.of("phase",Set.of("JOB_QUEUE","EXECUTION","JOB_IMAGE_READY","JOB_TERMINAL"));
                case "image.put.duration"->Map.of("outcome",Set.of("SUCCEEDED","FAILED"));
                case "queue"->Map.of("state",Set.of("WAITING","DEFERRED","ELIGIBLE"),"origin",Set.of("USER","OPERATOR"));
                case "queue.dispatch.ready"->Map.of("origin",Set.of("USER","OPERATOR"));
                case "queue.age.seconds"->Map.of("phase",Set.of("ACTIVE","ELIGIBLE"),"origin",Set.of("USER","OPERATOR"));
                case "jobs"->Map.of("state",Set.of("READY","RUNNING"),"origin",Set.of("USER","OPERATOR"));
                default->null;
            };
            return matches(schema,tags);
        }
        if(name.startsWith(SHARED_CODEC))return Set.of(SHARED_CODEC+"queue",SHARED_CODEC+"processing").contains(name)&&tags.isEmpty();
        if(name.startsWith(WORKER_MEMORY))return Set.of(WORKER_MEMORY+"current.bytes",WORKER_MEMORY+"limit.bytes",WORKER_MEMORY+"ratio").contains(name)&&tags.isEmpty();
        if(INTENT_OBSERVATION.contains(name))return tags.isEmpty();
        if(INTENT_TIMING.equals(name))return matches(Map.of("phase",Set.of("INTENT_QUEUE","INTENT_IMAGE_READY","ALREADY_AVAILABLE","INTENT_TERMINAL")),tags);
        if(name.startsWith(IMAGE_RESOURCE)){
            schema=switch(name.substring(IMAGE_RESOURCE.length())){
                case "units"->Map.of();
                case "children","waiters"->Map.of("kind",IMAGE_KINDS);
                case "duration"->Map.of("kind",IMAGE_KINDS,"phase",Set.of("wait","held","child"));
                case "rejected"->Map.of("kind",IMAGE_KINDS,"reason",Set.of("TIMED_OUT","CANCELLED","BUSY","SHUTTING_DOWN"));
                default->null;
            };
            return matches(schema,tags);
        }
        if (name.startsWith(ENRICHMENT)) {
            var details = switch (name.substring(ENRICHMENT.length())) {
                case "reservations", "actual.calls", "unknown.calls", "call.duration", "transfer.unknown",
                    "http.gets", "wire.bytes", "decoded.bytes", "reserved.usd", "cost.unknown",
                    "usage.tavily.credits", "usage.prompt.tokens", "usage.output.tokens", "usage.total.tokens",
                    "usage.thinking.tokens" -> CALL;
                case "acquisitions" -> ACQUISITION;
                case "field.coverage" -> combine(ACQUISITION, Map.of(
                    "field", Set.of("MENU", "PRICE", "PARKING", "BUSINESS_HOURS"), "missing", Set.of("true", "false")));
                case "selected.sources" -> Map.of("decision", Set.of("ACCEPTED", "REJECTED"));
                case "source.relations" -> Map.of("relation", Set.of("TARGET", "SAME_BRAND_OTHER_BRANCH", "UNRELATED", "UNKNOWN"));
                case "minimal.prepared.input.bytes" -> Map.of("stage",Set.of("NAVER_SEARCH","NAVER_MOBILE"),"variant",Set.of("PROJECTED","HTML_FALLBACK"));
                case "minimal.events" -> Map.of("stage",Set.of("NAVER_SEARCH","NAVER_MOBILE","MODEL_INPUT","MODEL","ROW","DESCRIPTION","PHOTO"),"field",Set.of("NONE","MENU","PRICE","PARKING","BUSINESS_HOURS","FEATURE_REVIEW"),"reason",Set.of("PROJECTED","PRIMARY_NOT_FOUND","UNSUPPORTED_SCRIPT","INVALID_JSON","UNSUPPORTED_STRUCTURE","PARSER_EXCEPTION","IDENTITY_UNCONFIRMED","ID_CONFLICT","CORE_CONFLICT","ACCESS_BLOCKED","TRANSPORT_FAILURE","HTML_NOT_AUTHORIZED","HTML_INPUT_LIMIT","ROW_NOT_OBJECT","INVALID_FIELD","UNREQUESTED_FIELD","INVALID_VALUE","INVALID_STATUS","MISSING_SOURCE","INVALID_METADATA","ITEM_LIMIT","UNKNOWN_SOURCE","SOURCE_UNRELATED","SOURCE_OTHER_BRANCH","SOURCE_UNKNOWN","MODEL_INVALID_JSON","MODEL_PROVIDER_FAILURE","MODEL_SCHEMA_FAILURE", "MODEL_NORMALIZATION_FAILURE","DESCRIPTION_ITEM_DROPPED","PHOTO_NOT_OBSERVED","REVIEW_SELECTED","REVIEW_DUPLICATE","REVIEW_BRANCH_DROPPED","REVIEW_INPUT_LIMIT","KEYWORD_COUNT","SUMMARY_PRESENT","SUMMARY_DROPPED","FACTS_MISSING","FACTS_NULL","FACTS_INVALID_SHAPE","KEYWORD_RAW_COUNT","KEYWORD_NORMALIZED_COUNT","KEYWORD_ADOPTED_COUNT","KEYWORD_SOURCE_REJECTED","KEYWORD_RIGHTS_DENIED","KEYWORD_DUPLICATE","KEYWORD_CITATION_LIMIT","KEYWORD_DISPLACED","KEYWORD_NO_PRACTICAL","SUMMARY_ABSENT","SUMMARY_INVALID_SHAPE","SUMMARY_NO_ADOPTED_FACT","SUMMARY_SOURCE_REJECTED","SUMMARY_FALLBACK_ADOPTED","DETAIL_INVALID_SHAPE","DETAIL_NORMALIZED_COUNT","DETAIL_ADOPTED_COUNT"));
                case "joint.rejections" -> Map.of("reason", Set.of("IDENTITY_UNVERIFIED", "QUOTE_NOT_IN_SOURCE", "SOURCE_NOT_TARGET", "VENUE_ADDRESS_CONFLICT", "PRICE_NOT_LINKED", "RIGHTS_NOT_GRANTED", "PARKING_UNKNOWN"));
                case "image.candidates" -> Map.of("source", Set.of("NAVER", "TAVILY"));
                case "image.metadata.excluded" -> Map.<String, Set<String>>of();
                case "image.excluded.by_reason" -> Map.of("reason", Set.of("MOVING_MEDIA", "CLIP_URL", "STICKER_URL", "DESCRIPTION", "FILENAME", "INVALID_FILENAME_ENCODING", "STRUCTURAL_OR_TARGET_SCOPE"));
                case "terminals" -> TERMINAL;
                default -> null;
            };
            if (details == null) return false;
            schema = combine(POLICY, details);
        } else if (name.startsWith(IMAGES)) {
            var details = switch (name.substring(IMAGES.length())) {
                case "transfers", "transfer.duration", "transfer.bytes.unknown", "transfer.bytes", "transfer.cost.unknown" -> TRANSFER;
                case "collections", "candidates", "attempts", "stored", "quality.excluded", "duplicates", "collection.duration" -> COLLECTION;
                default -> null;
            };
            if (details == null) return false;
            schema = combine(IMAGE_POLICY, details);
        } else return false;
        return matches(schema,tags);
    }
    private static boolean matches(Map<String,Set<String>> schema,Map<String,String> tags){
        return schema!=null&&tags.keySet().equals(schema.keySet())
            &&tags.entrySet().stream().allMatch(entry->schema.get(entry.getKey()).contains(entry.getValue()));
    }
    private static Map<String, Set<String>> combine(Map<String, Set<String>> base, Map<String, Set<String>> details) {
        var result = new HashMap<>(base); result.putAll(details); return result;
    }
}
