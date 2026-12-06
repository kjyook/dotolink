package com.pinpop.community.domain;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;

/** R25 week: KST Monday 00:00 (inclusive) to the next Monday 00:00 (exclusive); {@code weekKey} is that Monday. */
public record BestWeek(LocalDate weekKey, Instant start, Instant end) {
    public static final ZoneId KST = ZoneId.of("Asia/Seoul");

    public static BestWeek of(Instant now) {
        LocalDate monday = now.atZone(KST).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        return new BestWeek(monday, monday.atStartOfDay(KST).toInstant(), monday.plusWeeks(1).atStartOfDay(KST).toInstant());
    }
}
