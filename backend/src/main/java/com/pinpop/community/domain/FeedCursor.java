package com.pinpop.community.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** Opaque newest-first cursor {@code <epochMicros>.<uuid>} over (created_at desc, id desc). */
public record FeedCursor(Instant createdAt, UUID id) {
    private static final String FORMAT = "(0|[1-9][0-9]{0,17})\\.([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})";

    public String encode() { return ChronoUnit.MICROS.between(Instant.EPOCH, createdAt) + "." + id; }

    /** Null for an absent cursor; throws {@link IllegalArgumentException} for a malformed one. */
    public static FeedCursor decode(String value) {
        if (value == null) return null;
        if (!value.matches(FORMAT)) throw new IllegalArgumentException("invalid cursor");
        int dot = value.indexOf('.');
        return new FeedCursor(Instant.EPOCH.plus(Long.parseLong(value.substring(0, dot)), ChronoUnit.MICROS), UUID.fromString(value.substring(dot + 1)));
    }
}
