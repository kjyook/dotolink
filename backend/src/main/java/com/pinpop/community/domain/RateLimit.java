package com.pinpop.community.domain;

import java.time.Duration;
import java.time.Instant;

/** R17 database-backed limits: a short burst window and a 24-hour cap; deleted rows still count. */
public record RateLimit(Duration burstWindow, int burstMax, int dailyMax) {
    public static final RateLimit POST = new RateLimit(Duration.ofSeconds(60), 1, 20);
    public static final RateLimit COMMENT = new RateLimit(Duration.ofSeconds(10), 1, 200);
    public static final Duration DAY = Duration.ofHours(24);

    /** Seconds until another write is admitted, or 0 when admitted now. */
    public long retryAfterSeconds(Instant now, int burstCount, Instant oldestInBurst, int dailyCount, Instant oldestInDay) {
        long wait = 0;
        if (burstCount >= burstMax && oldestInBurst != null) wait = Math.max(wait, seconds(oldestInBurst.plus(burstWindow), now));
        if (dailyCount >= dailyMax && oldestInDay != null) wait = Math.max(wait, seconds(oldestInDay.plus(DAY), now));
        return wait;
    }

    private static long seconds(Instant until, Instant now) {
        long millis = Duration.between(now, until).toMillis();
        return millis <= 0 ? 1 : (millis + 999) / 1000;
    }
}
