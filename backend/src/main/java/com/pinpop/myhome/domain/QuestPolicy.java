package com.pinpop.myhome.domain;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import static com.pinpop.myhome.domain.HomeRuleViolation.Reason.*;

public final class QuestPolicy {
    public enum Status { IN_PROGRESS, CLAIMABLE, CLAIMED, EXPIRED }
    public record Definition(String id, ActivityPolicy.Kind kind, int goal, int reward, boolean weekly) {}
    public record Claim(boolean alreadyClaimed, int amount, long balance) {}
    public static final List<Definition> DEFINITIONS = List.of(
        new Definition("onboarding.check-in", ActivityPolicy.Kind.CHECK_IN, 1, 10, false),
        new Definition("onboarding.save", ActivityPolicy.Kind.SAVE, 1, 20, false),
        new Definition("onboarding.visit", ActivityPolicy.Kind.VISIT, 1, 30, false),
        new Definition("weekly.check-in", ActivityPolicy.Kind.CHECK_IN, 3, 20, true),
        new Definition("weekly.save", ActivityPolicy.Kind.SAVE, 3, 30, true),
        new Definition("weekly.visit", ActivityPolicy.Kind.VISIT, 2, 40, true));
    public static final List<Definition> DAILY_WEEKLY = List.of(
        new Definition("daily.check-in", ActivityPolicy.Kind.CHECK_IN, 1, 10, false),
        new Definition("daily.save", ActivityPolicy.Kind.SAVE, 1, 30, false),
        new Definition("daily.visit", ActivityPolicy.Kind.VISIT, 1, 50, false),
        new Definition("weekly-v2.check-in", ActivityPolicy.Kind.CHECK_IN, 5, 50, true),
        new Definition("weekly-v2.save", ActivityPolicy.Kind.SAVE, 10, 80, true),
        new Definition("weekly-v2.visit", ActivityPolicy.Kind.VISIT, 3, 150, true));
    private QuestPolicy() {}
    public static boolean daily(Definition quest) { return quest.id().startsWith("daily."); }
    public static Definition require(String id) {
        return java.util.stream.Stream.concat(DEFINITIONS.stream(), DAILY_WEEKLY.stream()).filter(q -> q.id().equals(id)).findFirst().orElseThrow(() -> new HomeRuleViolation(QUEST_NOT_FOUND));
    }
    public static String period(Definition quest, Instant occurredAt) {
        return quest.weekly() ? ActivityPolicy.week(occurredAt).toString() : daily(quest) ? ActivityPolicy.day(occurredAt).toString() : "once";
    }
    public static Instant claimUntil(Definition quest, String period) {
        if (!quest.weekly() && !daily(quest)) {
            if (!"once".equals(period)) throw new HomeRuleViolation(INVALID_REQUEST);
            return null;
        }
        try {
            LocalDate start = LocalDate.parse(period);
            if (!start.toString().equals(period) || (quest.weekly() && start.getDayOfWeek() != DayOfWeek.MONDAY)) throw new HomeRuleViolation(INVALID_REQUEST);
            return start.plusDays(daily(quest) ? 2 : 14).atStartOfDay(ActivityPolicy.ZONE).toInstant();
        } catch (DateTimeParseException | NullPointerException e) {
            throw new HomeRuleViolation(INVALID_REQUEST);
        }
    }
    public static boolean currentPeriodOnly(Definition quest) {
        return daily(quest) || quest.id().startsWith("weekly-v2.");
    }
    /** Persisted deadlines remain V42-compatible; eligibility ends with the activity period. */
    public static Instant effectiveClaimUntil(Definition quest, String period) {
        Instant stored = claimUntil(quest, period);
        if (!currentPeriodOnly(quest)) return stored;
        return LocalDate.parse(period).plusDays(daily(quest) ? 1 : 7)
            .atStartOfDay(ActivityPolicy.ZONE).toInstant();
    }
    /** Delayed consumption retains the event's period; claimed results never expire or get clawed back. */
    public static Status status(Definition quest, String period, int progress, boolean claimed, Instant dbNow) {
        if (progress < 0 || progress > quest.goal() || (claimed && progress != quest.goal())) throw new HomeRuleViolation(INVALID_REQUEST);
        Instant deadline = effectiveClaimUntil(quest, period);
        if (claimed) return Status.CLAIMED;
        if (currentPeriodOnly(quest) && dbNow.isBefore(LocalDate.parse(period).atStartOfDay(ActivityPolicy.ZONE).toInstant()))
            throw new HomeRuleViolation(INVALID_REQUEST);
        if (deadline != null && !dbNow.isBefore(deadline)) return Status.EXPIRED;
        return progress == quest.goal() ? Status.CLAIMABLE : Status.IN_PROGRESS;
    }
    public static Claim claim(String questId, String period, String economyVersion, int progress,
            boolean claimed, Instant dbNow, long balance, AcornPolicy.Pending pending) {
        AcornPolicy.balance(balance);
        Objects.requireNonNull(pending);
        // BACKLOG still blocks new monetary requests. BALANCE_LIMIT only blocks
        // a new payout, not confirmation of a quest that was already paid.
        if (pending == AcornPolicy.Pending.BACKLOG) AcornPolicy.admit(pending, AcornPolicy.Operation.QUEST_CLAIM);
        if (!AcornPolicy.VERSION.equals(economyVersion)) throw new HomeRuleViolation(CATALOG_VERSION_UNSUPPORTED);
        Definition quest = require(questId);
        Status state = status(quest, period, progress, claimed, dbNow);
        if (state != Status.CLAIMED) AcornPolicy.admit(pending, AcornPolicy.Operation.QUEST_CLAIM);
        return switch (state) {
            case CLAIMED -> new Claim(true, 0, balance);
            case EXPIRED -> throw new HomeRuleViolation(QUEST_EXPIRED);
            case IN_PROGRESS -> throw new HomeRuleViolation(QUEST_NOT_COMPLETE);
            case CLAIMABLE -> new Claim(false, quest.reward(), AcornPolicy.credit(balance, quest.reward()));
        };
    }
}
