package com.pinpop.myhome.domain;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.Objects;
import java.util.UUID;

/** Inputs come from actual source persistence effects and DB time, never client clocks. */
public final class ActivityPolicy {
    public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    public enum Kind { CHECK_IN, SAVE, VISIT }
    public record Identity(UUID ownerId, Kind kind, String rewardIdentity) {}
    private ActivityPolicy() {}
    public static LocalDate day(Instant occurredAt) { return occurredAt.atZone(ZONE).toLocalDate(); }
    public static LocalDate week(Instant occurredAt) { return day(occurredAt).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)); }
    public static Identity checkInIdentity(UUID ownerId, Instant dbOccurredAt) {
        return new Identity(Objects.requireNonNull(ownerId), Kind.CHECK_IN, day(dbOccurredAt).toString());
    }
    /** providerPlaceFk is the stable internal provider_places UUID, not a card/source/snapshot UUID. */
    public static Identity kakaoIdentity(UUID ownerId, Kind kind, UUID providerPlaceFk) {
        if (kind != Kind.SAVE && kind != Kind.VISIT) throw new HomeRuleViolation(HomeRuleViolation.Reason.INVALID_REQUEST);
        return new Identity(Objects.requireNonNull(ownerId), kind, "KAKAO:" + Objects.requireNonNull(providerPlaceFk));
    }
    public static boolean eligible(boolean enabled, Instant cutover, Instant dbOccurredAt,
            boolean firstEverSourceEffect, boolean kakaoPlace) {
        return enabled && cutover != null && !Objects.requireNonNull(dbOccurredAt).isBefore(cutover)
                && firstEverSourceEffect && kakaoPlace;
    }
    public static int directReward(Kind kind, int alreadyGrantedOnEventDay) {
        Objects.requireNonNull(kind);
        if (alreadyGrantedOnEventDay < 0) throw new HomeRuleViolation(HomeRuleViolation.Reason.INVALID_REQUEST);
        int cap = kind == Kind.CHECK_IN ? 1 : 3;
        return alreadyGrantedOnEventDay >= cap ? 0 : kind == Kind.VISIT ? 20 : 5;
    }
    /** Called only for a new, eligible journal identity. Direct-payment cap does not suppress progress. */
    public static int advanceProgress(int progress, int goal) {
        if (goal < 1 || progress < 0 || progress > goal) throw new HomeRuleViolation(HomeRuleViolation.Reason.INVALID_REQUEST);
        return progress == goal ? goal : progress + 1;
    }
}
