package com.pinpop.myhome.domain;

import java.util.HashSet;
import java.util.Set;
import static com.pinpop.myhome.domain.HomeRuleViolation.Reason.*;

/** Pure decisions only: owner locking, persistence and atomic receipts are W3/W4 responsibilities. */
public final class AcornPolicy {
    public static final String VERSION = "acorn-v1";
    public static final long MAX_BALANCE = 2_147_483_647L;
    public static final long MAX_REVISION = 9_007_199_254_740_991L;
    public static final int STARTER_BALANCE = 100;
    public static final int JOURNAL_BATCH_MAX = 100;
    public enum Pending { NONE, BACKLOG, BALANCE_LIMIT }
    public enum Operation { CUSTOMIZATION, ATTENDANCE, PURCHASE, QUEST_CLAIM }
    public enum PurchaseOutcome { PURCHASED, ALREADY_OWNED }
    /** Deliberately cannot carry or change customization/revision. */
    public record Purchase(PurchaseOutcome outcome, int chargedAmount, long balance, Set<String> ownedItemIds) {
        public Purchase { ownedItemIds = Set.copyOf(ownedItemIds); }
    }
    private AcornPolicy() {}
    public static long balance(long value) {
        if (value < 0 || value > MAX_BALANCE) throw new HomeRuleViolation(INVALID_REQUEST);
        return value;
    }
    public static long credit(long current, long amount) {
        balance(current); balance(amount);
        if (amount > MAX_BALANCE - current) throw new HomeRuleViolation(BALANCE_LIMIT);
        return current + amount;
    }
    public static Pending pending(long current, Long nextReward) {
        balance(current);
        if (nextReward == null) return Pending.NONE;
        balance(nextReward);
        return nextReward > MAX_BALANCE - current ? Pending.BALANCE_LIMIT : Pending.BACKLOG;
    }
    public static void admit(Pending pending, Operation operation) {
        java.util.Objects.requireNonNull(pending);
        java.util.Objects.requireNonNull(operation);
        if (operation == Operation.CUSTOMIZATION || pending == Pending.NONE) return;
        if (pending == Pending.BACKLOG) throw new HomeRuleViolation(ACTIVITY_SYNC_PENDING);
        if (operation != Operation.PURCHASE) throw new HomeRuleViolation(BALANCE_LIMIT);
    }
    /** Invoke only after locked receipt replay and independently committed journal-prefix handling. */
    public static Purchase purchase(HomeCatalog.Contract contract, Pending pending, long current, Set<String> owned,
            String itemId, String catalogVersion, String offerVersion, long expectedPrice) {
        balance(current); balance(expectedPrice);
        admit(pending, Operation.PURCHASE);
        contract.requireVersion(catalogVersion);
        HomeCatalog.Item item = contract.require(itemId);
        if (!item.offerVersion().equals(offerVersion) || item.price() != expectedPrice) throw new HomeRuleViolation(OFFER_CHANGED);
        if (owned.contains(itemId)) return new Purchase(PurchaseOutcome.ALREADY_OWNED, 0, current, owned);
        if (!item.purchasable()) throw new HomeRuleViolation(INVALID_REQUEST);
        if (current < item.price()) throw new HomeRuleViolation(INSUFFICIENT_BALANCE);
        var nextOwned = new HashSet<>(owned);
        nextOwned.add(itemId);
        return new Purchase(PurchaseOutcome.PURCHASED, item.price(), current - item.price(), nextOwned);
    }
}
