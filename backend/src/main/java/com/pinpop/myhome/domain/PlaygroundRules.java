package com.pinpop.myhome.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;

/** {@code playground-v2}: server-authoritative limits and KST attribution; no daily earning cap. */
public final class PlaygroundRules {
    public static final String VERSION = "playground-v2";
    public static final String SCHEMA_VERSION = "acorn-playground.v2";
    public static final int TEN_DAILY_PLAYS = 3;
    public static final int TEN_POINTS_PER_ACORN = 15;
    public static final Duration TEN_ROUND = Duration.ofSeconds(120);
    public static final Duration TEN_FINISH_GRACE = Duration.ofMinutes(10);
    public static final Duration MOVE_LOG_RETENTION = Duration.ofDays(30);
    public static final int TICKETS_PER_DAY = 3;

    private PlaygroundRules() {}

    public static LocalDate day(Instant at) { return ActivityPolicy.day(at); }
    public static LocalDate week(Instant at) { return ActivityPolicy.week(at); }
    public static LocalDate week(LocalDate day) { return day.minusDays(day.getDayOfWeek().getValue() - 1L); }

    /** Informational {@code earnedToday = tenReward + max(0, oddEvenNet)}; never used for admission. */
    public static int earnedToday(int tenReward, int oddEvenNet) {
        if (tenReward < 0 || oddEvenNet < -OddEvenPolicy.LOSS_LIMIT) throw new IllegalArgumentException("day outside playground-v2 bounds");
        return Math.addExact(tenReward, Math.max(0, oddEvenNet));
    }

    /** Uncapped {@code floor(score/15)}. */
    public static int tenReward(int score) {
        if (score < 0) throw new IllegalArgumentException("negative score");
        return score / TEN_POINTS_PER_ACORN;
    }
}
