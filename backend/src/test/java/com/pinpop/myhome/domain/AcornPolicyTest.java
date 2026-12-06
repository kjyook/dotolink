package com.pinpop.myhome.domain;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static com.pinpop.myhome.domain.HomeRuleViolation.Reason.*;

class AcornPolicyTest {
    private static final Instant CUTOVER = Instant.parse("2026-09-20T15:00:00Z");
    @Test void balanceLimitPurchaseMakesSpaceWithoutConsumingOrDroppingThePendingReward() {
        long current = AcornPolicy.MAX_BALANCE - 5;
        assertEquals(AcornPolicy.Pending.BALANCE_LIMIT, AcornPolicy.pending(current, 20L));
        assertEquals(BALANCE_LIMIT, assertThrows(HomeRuleViolation.class, () -> AcornPolicy.credit(current, 20)).reason());
        var purchase = AcornPolicy.purchase(HomeCatalog.Contract.V3, AcornPolicy.Pending.BALANCE_LIMIT, current, HomeCatalog.STARTER_IDS,
                "theme.sunny-forest", "my-home-v3", "acorn-v1:theme.sunny-forest", 100);
        assertEquals(AcornPolicy.MAX_BALANCE - 105, purchase.balance());
        assertEquals(100, purchase.chargedAmount());
        assertTrue(purchase.ownedItemIds().contains("theme.sunny-forest"));
        assertFalse(HomeCatalog.STARTER_IDS.contains("theme.sunny-forest"));
        assertEquals(AcornPolicy.Pending.BACKLOG, AcornPolicy.pending(purchase.balance(), 20L));
        long afterLaterGet = AcornPolicy.credit(purchase.balance(), 20);
        assertEquals(AcornPolicy.MAX_BALANCE - 85, afterLaterGet);
        assertEquals(AcornPolicy.Pending.NONE, AcornPolicy.pending(afterLaterGet, null));
        assertEquals(AcornPolicy.Pending.BALANCE_LIMIT, AcornPolicy.pending(purchase.balance(), 200L));
        assertThrows(UnsupportedOperationException.class, () -> purchase.ownedItemIds().clear());
    }
    @Test void checkedMoneyNeverWrapsClampsOrPartiallyCredits() {
        assertEquals(AcornPolicy.MAX_BALANCE, AcornPolicy.credit(AcornPolicy.MAX_BALANCE - 20, 20));
        assertEquals(AcornPolicy.MAX_BALANCE, AcornPolicy.credit(AcornPolicy.MAX_BALANCE, 0));
        for (long invalid : List.of(-1L, AcornPolicy.MAX_BALANCE + 1, Long.MAX_VALUE, Long.MIN_VALUE)) {
            assertEquals(INVALID_REQUEST, assertThrows(HomeRuleViolation.class, () -> AcornPolicy.credit(invalid, 1)).reason());
            assertEquals(INVALID_REQUEST, assertThrows(HomeRuleViolation.class, () -> AcornPolicy.credit(1, invalid)).reason());
        }
        assertEquals(AcornPolicy.Pending.BACKLOG, AcornPolicy.pending(AcornPolicy.MAX_BALANCE, 0L));
    }
    @Test void purchaseIsSeparateFromCustomizationAndRetainsTerminalBusinessFailures() {
        var first = AcornPolicy.purchase(HomeCatalog.Contract.V3, AcornPolicy.Pending.NONE, 100, HomeCatalog.STARTER_IDS,
            "theme.sunny-forest", "my-home-v3", "acorn-v1:theme.sunny-forest", 100);
        var second = AcornPolicy.purchase(HomeCatalog.Contract.V3, AcornPolicy.Pending.NONE, 0, first.ownedItemIds(),
            "theme.sunny-forest", "my-home-v3", "acorn-v1:theme.sunny-forest", 100);
        assertEquals(AcornPolicy.PurchaseOutcome.ALREADY_OWNED, second.outcome());
        assertEquals(0, second.chargedAmount()); assertEquals(0, second.balance());
        assertFalse(java.util.Arrays.stream(AcornPolicy.Purchase.class.getRecordComponents()).anyMatch(c -> c.getName().contains("customization") || c.getName().contains("revision")));
        assertEquals(INSUFFICIENT_BALANCE, assertThrows(HomeRuleViolation.class, () -> AcornPolicy.purchase(HomeCatalog.Contract.V3, AcornPolicy.Pending.NONE, 99,
            HomeCatalog.STARTER_IDS, "theme.sunny-forest", "my-home-v3", "acorn-v1:theme.sunny-forest", 100)).reason());
        assertEquals(OFFER_CHANGED, assertThrows(HomeRuleViolation.class, () -> AcornPolicy.purchase(HomeCatalog.Contract.V3, AcornPolicy.Pending.NONE, 100,
            HomeCatalog.STARTER_IDS, "theme.sunny-forest", "my-home-v3", "old", 100)).reason());
        assertEquals(CATALOG_VERSION_UNSUPPORTED, assertThrows(HomeRuleViolation.class, () -> AcornPolicy.purchase(HomeCatalog.Contract.V3, AcornPolicy.Pending.NONE, 100,
            HomeCatalog.STARTER_IDS, "theme.sunny-forest", "future", "acorn-v1:theme.sunny-forest", 100)).reason());
        assertEquals(ITEM_NOT_FOUND, assertThrows(HomeRuleViolation.class, () -> AcornPolicy.purchase(HomeCatalog.Contract.V3, AcornPolicy.Pending.NONE, 100,
            HomeCatalog.STARTER_IDS, "accessory.old", "my-home-v3", "old", 100)).reason());
        assertEquals(ACTIVITY_SYNC_PENDING, assertThrows(HomeRuleViolation.class, () -> AcornPolicy.purchase(HomeCatalog.Contract.V3, AcornPolicy.Pending.BACKLOG, 100,
            HomeCatalog.STARTER_IDS, "theme.sunny-forest", "my-home-v3", "acorn-v1:theme.sunny-forest", 100)).reason());
    }
    @Test void eachContractSellsOnlyItsOwnOutfitsAtOneHundredTwentyAcorns() {
        for (String id : HomeCatalog.V4_OUTFIT_IDS) {
            var bought = AcornPolicy.purchase(HomeCatalog.Contract.V4, AcornPolicy.Pending.NONE, 125, HomeCatalog.STARTER_IDS,
                id, "my-home-v4", "acorn-v1:" + id, 120);
            assertEquals(AcornPolicy.PurchaseOutcome.PURCHASED, bought.outcome());
            assertEquals(120, bought.chargedAmount()); assertEquals(5, bought.balance());
            assertEquals(java.util.Set.of("body.acorn", "theme.cozy", id), bought.ownedItemIds());
            assertEquals(ITEM_NOT_FOUND, assertThrows(HomeRuleViolation.class, () -> AcornPolicy.purchase(HomeCatalog.Contract.V3,
                AcornPolicy.Pending.NONE, 125, HomeCatalog.STARTER_IDS, id, "my-home-v3", "acorn-v1:" + id, 120)).reason());
            assertEquals(CATALOG_VERSION_UNSUPPORTED, assertThrows(HomeRuleViolation.class, () -> AcornPolicy.purchase(HomeCatalog.Contract.V4,
                AcornPolicy.Pending.NONE, 125, HomeCatalog.STARTER_IDS, id, "my-home-v3", "acorn-v1:" + id, 120)).reason());
            assertEquals(INSUFFICIENT_BALANCE, assertThrows(HomeRuleViolation.class, () -> AcornPolicy.purchase(HomeCatalog.Contract.V4,
                AcornPolicy.Pending.NONE, 119, HomeCatalog.STARTER_IDS, id, "my-home-v4", "acorn-v1:" + id, 120)).reason());
        }
        var existing = AcornPolicy.purchase(HomeCatalog.Contract.V4, AcornPolicy.Pending.NONE, 120, HomeCatalog.STARTER_IDS,
            "outfit.clover-frog", "my-home-v4", "acorn-v1:outfit.clover-frog", 120);
        assertEquals(0, existing.balance());
    }
    @Test void rewardIdentityUsesOwnerKindCanonicalProviderAndKstDayOnly() {
        UUID owner = UUID.randomUUID(), provider = UUID.randomUUID();
        var original = ActivityPolicy.kakaoIdentity(owner, ActivityPolicy.Kind.SAVE, provider);
        assertEquals(original, ActivityPolicy.kakaoIdentity(owner, ActivityPolicy.Kind.SAVE, provider));
        assertNotEquals(original, ActivityPolicy.kakaoIdentity(owner, ActivityPolicy.Kind.VISIT, provider));
        assertNotEquals(original, ActivityPolicy.kakaoIdentity(UUID.randomUUID(), ActivityPolicy.Kind.SAVE, provider));
        assertEquals("2026-09-27", ActivityPolicy.checkInIdentity(owner, Instant.parse("2026-09-27T14:59:59Z")).rewardIdentity());
        assertEquals("2026-09-28", ActivityPolicy.checkInIdentity(owner, Instant.parse("2026-09-27T15:00:00Z")).rewardIdentity());
        assertFalse(ActivityPolicy.eligible(false, CUTOVER, CUTOVER, true, true));
        assertFalse(ActivityPolicy.eligible(true, null, CUTOVER, true, true));
        assertFalse(ActivityPolicy.eligible(true, CUTOVER, CUTOVER.minusNanos(1), true, true));
        assertFalse(ActivityPolicy.eligible(true, CUTOVER, CUTOVER, false, true)); // restore/revisit
        assertFalse(ActivityPolicy.eligible(true, CUTOVER, CUTOVER, true, false)); // USER_CONFIRMED
        assertTrue(ActivityPolicy.eligible(true, CUTOVER, CUTOVER, true, true));
    }
    @Test void dailyCapOnlyLimitsDirectMoneyAndDoesNotChangeEventPeriodOrQuestProgress() {
        assertEquals(5, ActivityPolicy.directReward(ActivityPolicy.Kind.CHECK_IN, 0));
        assertEquals(0, ActivityPolicy.directReward(ActivityPolicy.Kind.CHECK_IN, 1));
        for (var kind : List.of(ActivityPolicy.Kind.SAVE, ActivityPolicy.Kind.VISIT)) {
            for (int count = 0; count < 3; count++) assertEquals(kind == ActivityPolicy.Kind.SAVE ? 5 : 20, ActivityPolicy.directReward(kind, count));
            assertEquals(0, ActivityPolicy.directReward(kind, 3));
        }
        assertEquals(3, ActivityPolicy.advanceProgress(2, 3));
        assertEquals(3, ActivityPolicy.advanceProgress(3, 3));
        var weekly = QuestPolicy.require("weekly.save");
        assertEquals("2026-09-21", QuestPolicy.period(weekly, Instant.parse("2026-09-27T14:59:59.999999999Z")));
        assertEquals("2026-09-28", QuestPolicy.period(weekly, Instant.parse("2026-09-27T15:00:00Z")));
        assertEquals("once", QuestPolicy.period(QuestPolicy.require("onboarding.save"), CUTOVER));
    }
    @Test void weeklyGraceAndOnboardingRewardsUseManualClaimAndExactKstBoundary() {
        var weekly = QuestPolicy.require("weekly.save");
        Instant deadline = Instant.parse("2026-10-04T15:00:00Z");
        assertEquals(deadline, QuestPolicy.claimUntil(weekly, "2026-09-21"));
        assertEquals(QuestPolicy.Status.CLAIMABLE, QuestPolicy.status(weekly, "2026-09-21", 3, false, deadline.minusNanos(1)));
        assertEquals(QuestPolicy.Status.EXPIRED, QuestPolicy.status(weekly, "2026-09-21", 3, false, deadline));
        assertEquals(QuestPolicy.Status.CLAIMED, QuestPolicy.status(weekly, "2026-09-21", 3, true, deadline.plusSeconds(1)));
        var claim = QuestPolicy.claim("weekly.save", "2026-09-21", "acorn-v1", 3, false, deadline.minusNanos(1), 100, AcornPolicy.Pending.NONE);
        assertEquals(30, claim.amount()); assertEquals(130, claim.balance());
        assertEquals(0, QuestPolicy.claim("weekly.save", "2026-09-21", "acorn-v1", 3, true, deadline, 130, AcornPolicy.Pending.NONE).amount());
        assertEquals(QUEST_EXPIRED, assertThrows(HomeRuleViolation.class, () -> QuestPolicy.claim("weekly.save", "2026-09-21", "acorn-v1", 3, false, deadline, 100, AcornPolicy.Pending.NONE)).reason());
        assertEquals(QUEST_NOT_COMPLETE, assertThrows(HomeRuleViolation.class, () -> QuestPolicy.claim("weekly.save", "2026-09-21", "acorn-v1", 2, false, deadline.minusSeconds(1), 100, AcornPolicy.Pending.NONE)).reason());
        assertEquals(BALANCE_LIMIT, assertThrows(HomeRuleViolation.class, () -> QuestPolicy.claim("onboarding.save", "once", "acorn-v1", 1, false, deadline, AcornPolicy.MAX_BALANCE, AcornPolicy.Pending.NONE)).reason());
        assertNull(QuestPolicy.claimUntil(QuestPolicy.require("onboarding.save"), "once"));
        for (String invalid : List.of("2026-09-22", "2026-02-30", "2026-9-21", "once")) assertThrows(HomeRuleViolation.class, () -> QuestPolicy.claimUntil(weekly, invalid));
    }
    @Test void alreadyPaidQuestsResolveAtTheBalanceLimitWithoutIncreasingTheWallet() {
        for (var definition : QuestPolicy.DEFINITIONS) {
            String period = definition.weekly() ? "2026-09-21" : "once";
            for (var now : List.of(Instant.parse("2026-09-30T00:00:00Z"), Instant.parse("2026-10-20T00:00:00Z"))) {
                for (long balance : List.of(AcornPolicy.MAX_BALANCE, AcornPolicy.MAX_BALANCE - 5)) {
                    var result = QuestPolicy.claim(definition.id(), period, "acorn-v1", definition.goal(),
                        true, now, balance, AcornPolicy.Pending.BALANCE_LIMIT);
                    assertTrue(result.alreadyClaimed());
                    assertEquals(0, result.amount());
                    assertEquals(balance, result.balance());
                }
            }
        }
    }
    @Test void unpaidClaimsStillRespectTheBalanceLimitAndBacklogStillBlocksNewRequests() {
        for (var definition : QuestPolicy.DEFINITIONS) {
            String period = definition.weekly() ? "2026-09-21" : "once";
            Instant now = Instant.parse("2026-09-30T00:00:00Z");
            assertEquals(BALANCE_LIMIT, assertThrows(HomeRuleViolation.class, () -> QuestPolicy.claim(
                definition.id(), period, "acorn-v1", definition.goal(), false, now,
                AcornPolicy.MAX_BALANCE, AcornPolicy.Pending.BALANCE_LIMIT)).reason());
            for (boolean alreadyClaimed : List.of(false, true)) {
                assertEquals(ACTIVITY_SYNC_PENDING, assertThrows(HomeRuleViolation.class, () -> QuestPolicy.claim(
                    definition.id(), period, "acorn-v1", definition.goal(), alreadyClaimed, now,
                    AcornPolicy.MAX_BALANCE, AcornPolicy.Pending.BACKLOG)).reason());
            }
        }
    }
    @Test void alreadyPaidDoesNotBypassQuestVersionPeriodOrStateValidation() {
        Instant now = Instant.parse("2026-09-30T00:00:00Z");
        assertEquals(CATALOG_VERSION_UNSUPPORTED, assertThrows(HomeRuleViolation.class, () -> QuestPolicy.claim(
            "onboarding.save", "once", "future", 1, true, now, AcornPolicy.MAX_BALANCE, AcornPolicy.Pending.BALANCE_LIMIT)).reason());
        assertEquals(QUEST_NOT_FOUND, assertThrows(HomeRuleViolation.class, () -> QuestPolicy.claim(
            "unknown", "once", "acorn-v1", 1, true, now, AcornPolicy.MAX_BALANCE, AcornPolicy.Pending.BALANCE_LIMIT)).reason());
        assertEquals(INVALID_REQUEST, assertThrows(HomeRuleViolation.class, () -> QuestPolicy.claim(
            "weekly.save", "2026-09-22", "acorn-v1", 3, true, now, AcornPolicy.MAX_BALANCE, AcornPolicy.Pending.BALANCE_LIMIT)).reason());
        assertEquals(INVALID_REQUEST, assertThrows(HomeRuleViolation.class, () -> QuestPolicy.claim(
            "onboarding.save", "once", "acorn-v1", 0, true, now, AcornPolicy.MAX_BALANCE, AcornPolicy.Pending.BALANCE_LIMIT)).reason());
        assertThrows(NullPointerException.class, () -> QuestPolicy.claim(
            "onboarding.save", "once", "acorn-v1", 1, true, now, AcornPolicy.MAX_BALANCE, null));
    }
}
