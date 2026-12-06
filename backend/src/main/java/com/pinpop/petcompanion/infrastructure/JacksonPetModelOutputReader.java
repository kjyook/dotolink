package com.pinpop.petcompanion.infrastructure;

import com.pinpop.petcompanion.application.port.out.PetModelOutputReader;
import com.pinpop.petcompanion.domain.PetCategory;
import com.pinpop.petcompanion.domain.PetModelIntent;
import com.pinpop.petcompanion.domain.PetPeriod;
import com.pinpop.petcompanion.domain.PetTime;
import com.pinpop.petcompanion.domain.PetVisit;
import java.nio.charset.StandardCharsets;
import java.util.List;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Re-checks the closed {@code pet-intent-v1} output shape after provider schema validation. {@code NONE} is null. */
public final class JacksonPetModelOutputReader implements PetModelOutputReader {
    /** UTF-8 cap on the model JSON text itself, separate from the 8 KiB Gemini response body cap of the profile (D14). */
    public static final int MAX_MODEL_JSON_BYTES = 512;
    static final List<String> FIELDS = List.of("intent", "time", "category", "nearby", "regionText", "period", "visit");
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    @Override
    public Answer read(String modelJson) {
        try {
            if (modelJson == null || modelJson.getBytes(StandardCharsets.UTF_8).length > MAX_MODEL_JSON_BYTES) throw new Malformed();
            JsonNode root = JSON.readTree(modelJson);
            if (root == null || !root.isObject() || root.size() != FIELDS.size() || !FIELDS.stream().allMatch(root::has)) throw new Malformed();
            JsonNode nearby = root.get("nearby");
            if (!nearby.isBoolean()) throw new Malformed();
            return new Answer(constant(root.get("intent"), PetModelIntent.class, false), constant(root.get("time"), PetTime.class, true),
                constant(root.get("category"), PetCategory.class, true), nearby.booleanValue(), regionText(root.get("regionText")),
                constant(root.get("period"), PetPeriod.class, true), constant(root.get("visit"), PetVisit.class, true));
        } catch (Malformed malformed) {
            throw malformed;
        } catch (RuntimeException malformed) {
            throw new Malformed();
        }
    }

    private static <E extends Enum<E>> E constant(JsonNode node, Class<E> type, boolean none) {
        if (!node.isString()) throw new Malformed();
        String value = node.stringValue();
        if (none && value.equals("NONE")) return null;
        for (E candidate : type.getEnumConstants()) if (candidate.name().equals(value)) return candidate;
        throw new Malformed();
    }

    private static String regionText(JsonNode node) {
        if (node.isNull()) return null;
        if (!node.isString()) throw new Malformed();
        String value = node.stringValue();
        if (value.codePointCount(0, value.length()) > 20) throw new Malformed();
        return value.isEmpty() ? null : value;
    }
}
