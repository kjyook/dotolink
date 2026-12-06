package com.pinpop.placeenrichment.domain.mapfirst;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;

/** Optional, derived prose. This is never an additional fact or a source document. */
public record MapFirstDescription(String policyVersion, Status status, Reason reason, String text,
        List<UUID> itemRefs, List<UUID> citationIds) {
    public static final String POLICY = "map-first-description.v1";
    public enum Status { GENERATED, SKIPPED, FAILED }
    public enum Reason {
        GENERATED, NO_MATERIAL, INSUFFICIENT_BUDGET, EMPTY_OUTPUT, SLOT_CONSUMED, PRIOR_STAGE_STOPPED,
        TIMED_OUT, RATE_LIMITED, UNAVAILABLE, SAFETY_REJECTED, INVALID_JSON, INVALID_SCHEMA, INVALID_REFERENCES
    }
    public MapFirstDescription {
        if (!POLICY.equals(policyVersion) || status == null || reason == null) throw invalid();
        itemRefs = List.copyOf(itemRefs); citationIds = List.copyOf(citationIds);
        Status expected = switch (reason) {
            case GENERATED -> Status.GENERATED;
            case NO_MATERIAL, INSUFFICIENT_BUDGET, EMPTY_OUTPUT, SLOT_CONSUMED, PRIOR_STAGE_STOPPED -> Status.SKIPPED;
            default -> Status.FAILED;
        };
        if (status != expected) throw invalid();
        if (status == Status.GENERATED) {
            requireText(text);
            if (itemRefs.isEmpty() || itemRefs.size() > 48 || citationIds.isEmpty() || citationIds.size() > 5
                    || new HashSet<>(itemRefs).size() != itemRefs.size()
                    || new HashSet<>(citationIds).size() != citationIds.size()) throw invalid();
        } else if (text != null || !itemRefs.isEmpty() || !citationIds.isEmpty()) throw invalid();
    }
    public static MapFirstDescription absent(Reason reason) {
        Status status = switch (reason) {
            case GENERATED -> throw invalid();
            case NO_MATERIAL, INSUFFICIENT_BUDGET, EMPTY_OUTPUT, SLOT_CONSUMED, PRIOR_STAGE_STOPPED -> Status.SKIPPED;
            default -> Status.FAILED;
        };
        return new MapFirstDescription(POLICY, status, reason, null, List.of(), List.of());
    }
    public static void requireText(String value) {
        if (value == null || value.isBlank() || value.indexOf('\0') >= 0
                || value.codePointCount(0, value.length()) > 200
                || value.getBytes(StandardCharsets.UTF_8).length > 600
                || !Normalizer.isNormalized(value, Normalizer.Form.NFC)) throw invalid();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) throw invalid();
            } else if (Character.isLowSurrogate(c)) throw invalid();
        }
    }
    public record Material(String field, String value, List<UUID> citationIds) {
        public Material { citationIds = List.copyOf(citationIds); }
        @Override public String toString() { return "DescriptionMaterial[<redacted>]"; }
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid optional place description"); }
    @Override public String toString() { return "MapFirstDescription[" + status + "," + reason + ",<redacted>]"; }
}
