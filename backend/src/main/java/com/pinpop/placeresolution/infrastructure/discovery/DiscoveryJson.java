package com.pinpop.placeresolution.infrastructure.discovery;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

final class DiscoveryJson {
    static final ObjectMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private DiscoveryJson() { }
    static String text(JsonNode root, String field, int maximumBytes) {
        JsonNode node = root.get(field);
        return node != null && node.isString() ? text(node.stringValue(), maximumBytes) : null;
    }
    static String text(String raw, int maximumBytes) {
        if (raw == null || raw.getBytes(StandardCharsets.UTF_8).length > maximumBytes) return null;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= raw.length() || !Character.isLowSurrogate(raw.charAt(i))) return null;
            } else if (Character.isLowSurrogate(c) || Character.isISOControl(c)) return null;
        }
        String value = Normalizer.normalize(raw, Normalizer.Form.NFC).strip();
        return value.isBlank() || value.getBytes(StandardCharsets.UTF_8).length > maximumBytes ? null : value;
    }
}
