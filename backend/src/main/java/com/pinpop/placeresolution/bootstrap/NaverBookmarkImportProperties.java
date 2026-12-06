package com.pinpop.placeresolution.bootstrap;

/** Separate default-off producer gate and explicitly bound acquisition rights revision. */
public record NaverBookmarkImportProperties(boolean enabled, String policyRevision) {
    public NaverBookmarkImportProperties {
        if (policyRevision == null || !policyRevision.isEmpty() && !policyRevision.matches("[A-Za-z0-9._-]{1,128}"))
            throw new IllegalArgumentException("invalid bookmark policy revision");
        if (enabled && policyRevision.isEmpty()) throw new IllegalArgumentException("bookmark policy revision required");
    }
}
