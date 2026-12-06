package com.pinpop.extractionjob.benchmark.comparison;

import java.util.Set;

import com.pinpop.placeresolution.infrastructure.context.SourceContextProtocolV3;
import tools.jackson.databind.JsonNode;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Reviewed Standard USD token tariff, not an invoice or a guessed worst-case settlement. */
final class ComparisonGeminiBilling {
    // Exact profile binds the account review to these rates and the existing text-only model.
    // https://ai.google.dev/gemini-api/docs/pricing (2026-09-28)
    static final String PROFILE = "gemini-3.5-flash-lite-standard-usd-0.30-0.03-2.50-v1";
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Set<String> USAGE_FIELDS = Set.of("promptTokenCount", "cachedContentTokenCount",
            "candidatesTokenCount", "thoughtsTokenCount", "totalTokenCount", "toolUsePromptTokenCount",
            "promptTokensDetails", "cacheTokensDetails", "candidatesTokensDetails", "toolUsePromptTokensDetails", "serviceTier");

    static Long charge(int status, byte[] body) {
        // The official billing FAQ explicitly excludes these two error statuses.
        if (status == 400 || status == 500) return 0L;
        if (status != 200) return null;
        try {
            JsonNode response = JSON.readTree(body), usage = response.path("usageMetadata");
            require(SourceContextProtocolV3.MODEL.equals("gemini-3.5-flash-lite")
                    && response.path("modelVersion").asText().equals(SourceContextProtocolV3.MODEL)
                    && !response.has("error") && !response.path("promptFeedback").has("blockReason") && usage.isObject());
            require(usage.properties().stream().allMatch(field -> USAGE_FIELDS.contains(field.getKey())));
            // Absent proto scalar means its documented default; explicit null/malformed is unknown.
            require(!usage.has("serviceTier") || Set.of("standard", "unspecified").contains(usage.path("serviceTier").asText()));
            long input = count(usage, "promptTokenCount", false), output = count(usage, "candidatesTokenCount", false);
            long thoughts = count(usage, "thoughtsTokenCount", true), cached = count(usage, "cachedContentTokenCount", true);
            require(input <= 1_048_576 && output + thoughts <= 8_192 && cached <= input
                    && count(usage, "toolUsePromptTokenCount", true) == 0
                    && count(usage, "totalTokenCount", false) == input + output + thoughts);
            textDetails(usage, "promptTokensDetails", input);
            textDetails(usage, "cacheTokensDetails", cached);
            textDetails(usage, "candidatesTokensDetails", output);
            textDetails(usage, "toolUsePromptTokensDetails", 0);
            // Hundredths of a micro-USD: no binary floating point or lost thinking/cache charge.
            // Round each known tariff amount upwards by <1 micro-USD for the integer core ledger.
            long hundredths = Math.addExact(Math.addExact(Math.multiplyExact(input - cached, 30),
                    Math.multiplyExact(cached, 3)), Math.multiplyExact(output + thoughts, 250));
            return Math.addExact(hundredths, 99) / 100;
        } catch (RuntimeException malformed) { return null; }
    }

    private static long count(JsonNode object, String name, boolean defaultZero) {
        if (!object.has(name) && defaultZero) return 0;
        JsonNode value = object.path(name);
        require(value.isIntegralNumber() && value.canConvertToLong() && value.asLong() >= 0 && value.asLong() <= 2_097_152);
        return value.asLong();
    }

    private static void textDetails(JsonNode usage, String field, long total) {
        if (!usage.has(field)) return;
        JsonNode details = usage.path(field); require(details.isArray());
        long sum = 0;
        for (JsonNode entry : details) {
            require(entry.isObject() && entry.path("modality").asText().equals("TEXT"));
            sum = Math.addExact(sum, count(entry, "tokenCount", false));
        }
        require(sum == total);
    }

    private static void require(boolean valid) { if (!valid) throw new IllegalArgumentException("pilot token billing unconfirmed"); }
    private ComparisonGeminiBilling() { }
}
