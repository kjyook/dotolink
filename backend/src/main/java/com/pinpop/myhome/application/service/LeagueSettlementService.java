package com.pinpop.myhome.application.service;

import com.pinpop.myhome.application.port.in.PlaygroundMaintenanceUseCase;
import com.pinpop.myhome.application.port.out.MyHomeStore;
import com.pinpop.myhome.application.port.out.MyHomeUnitOfWork;
import com.pinpop.myhome.application.port.out.PlaygroundStore;
import com.pinpop.myhome.domain.AcornPolicy;
import com.pinpop.myhome.domain.ActivityPolicy;
import com.pinpop.myhome.domain.LeaguePolicy;
import com.pinpop.myhome.domain.PlaygroundRules;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;

/**
 * Replica-safe weekly settlement. A group transaction (SKIP LOCKED) records every member result and the
 * new tiers before {@code settled_at}; each reward then pays in its own owner-locked transaction keyed by
 * {@code league:<weekKey>} with a terminal credit status, so restarts and concurrent Workers never pay twice.
 */
public final class LeagueSettlementService implements PlaygroundMaintenanceUseCase {
    static final int GROUPS_PER_PASS = 20;
    static final int CREDITS_PER_PASS = 200;
    static final int SWEEP_LIMIT = 500;
    private final MyHomeStore home;
    private final PlaygroundStore store;
    private final MyHomeUnitOfWork transactions;

    public LeagueSettlementService(MyHomeStore home, PlaygroundStore store, MyHomeUnitOfWork transactions) {
        this.home = home; this.store = store; this.transactions = transactions;
    }

    @Override public Pass runOnce() {
        Instant now = transactions.transaction(store::now);
        LocalDate lastSettleable = lastSettleableWeek(now);
        int settled = 0;
        while (settled < GROUPS_PER_PASS && Boolean.TRUE.equals(transactions.transaction(() -> settleOne(lastSettleable, now)))) settled++;
        int credited = 0, failures = 0;
        for (var credit : transactions.transaction(() -> store.uncredited(CREDITS_PER_PASS))) {
            try {
                // R29: the owner's journal prefix commits first (like My Home), so the payout sees the synced wallet.
                transactions.transaction(() -> synchronize(credit.owner()));
                if (transactions.transaction(() -> pay(credit))) credited++;
            } catch (RuntimeException failure) { failures++; }
        }
        int expired = transactions.transaction(() -> store.expireOverduePlays(now, SWEEP_LIMIT));
        int purged = transactions.transaction(() -> store.purgeMoveLogs(now.minus(PlaygroundRules.MOVE_LOG_RETENTION), now, SWEEP_LIMIT));
        long lag = transactions.transaction(store::oldestUnsettledWeek)
            .filter(week -> !week.isAfter(lastSettleable))
            .map(week -> Math.max(0, now.getEpochSecond() - settleableAt(week).getEpochSecond())).orElse(0L);
        return new Pass(settled, credited, failures, expired, purged, lag);
    }

    /** The latest week whose end plus the settlement delay has passed. */
    static LocalDate lastSettleableWeek(Instant now) {
        return PlaygroundRules.week(now.minus(LeaguePolicy.SETTLEMENT_DELAY)).minusWeeks(1);
    }

    static Instant settleableAt(LocalDate week) {
        return week.plusWeeks(1).atStartOfDay(ActivityPolicy.ZONE).toInstant().plus(LeaguePolicy.SETTLEMENT_DELAY);
    }

    private boolean settleOne(LocalDate lastSettleable, Instant now) {
        var group = store.lockSettleableGroup(lastSettleable).orElse(null);
        if (group == null) return false;
        var standings = new ArrayList<>(store.standings(group.id(), group.week()));
        store.recordSettlement(group, LeaguePolicy.settle(group.tier(), standings), now);
        return true;
    }

    /** Commits the activity journal prefix under the owner lock; an inactive owner is left to {@link #pay}. */
    private Void synchronize(java.util.UUID owner) {
        try { home.lockActiveOwner(owner); }
        catch (MyHomeStore.InactiveOwner inactive) { return null; }
        home.requireRelease();
        if (!home.activities(owner).isEmpty()) {
            home.bootstrap(owner);
            MyHomeActivitySync.consume(home, owner);
        }
        return null;
    }

    /**
     * The member row lock decides the single terminal status: a replica that read the same candidate list
     * re-checks it after the owner lock and stops once another Worker already recorded an outcome.
     */
    private boolean pay(PlaygroundStore.Credit credit) {
        Instant now = store.now();
        try { home.lockActiveOwner(credit.owner()); }
        catch (MyHomeStore.InactiveOwner inactive) {
            if (store.lockUncreditedReward(credit.owner(), credit.week()).isPresent())
                store.markCredit(credit.owner(), credit.week(), "INACTIVE", now);
            return false;
        }
        var reward = store.lockUncreditedReward(credit.owner(), credit.week()).orElse(null);
        if (reward == null) return false;
        long balance = home.balance(credit.owner());
        var pending = home.pending(credit.owner(), balance);
        // A backlog beyond one sync batch defers the payout to a later pass instead of overtaking older rewards.
        if (pending == AcornPolicy.Pending.BACKLOG) return false;
        if (pending == AcornPolicy.Pending.BALANCE_LIMIT || reward > AcornPolicy.MAX_BALANCE - balance) {
            store.markCredit(credit.owner(), credit.week(), "BALANCE_LIMIT", now);
            return false;
        }
        store.credit(credit.owner(), "league:" + credit.week(), "LEAGUE_REWARD", reward, balance + reward)
            .ifPresent(insertedAt -> store.recordEarning(credit.owner(), reward, insertedAt));
        store.markCredit(credit.owner(), credit.week(), "PAID", now);
        return true;
    }
}
