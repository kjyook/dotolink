package com.pinpop.community.application.service;

import com.pinpop.community.application.port.in.CommunityMaintenanceUseCase;
import com.pinpop.community.application.port.out.CommunityMaintenanceStore;
import com.pinpop.community.application.port.out.CommunityTransactions;
import com.pinpop.community.domain.RetentionPolicy;
import java.time.Instant;
import java.util.function.Supplier;

/** Deletes expired community rows in one short transaction per run, bounded to {@link RetentionPolicy#BATCH} rows in total. */
public final class CommunityMaintenanceService implements CommunityMaintenanceUseCase {
    private final CommunityMaintenanceStore store;
    private final CommunityTransactions transactions;
    private final Supplier<Instant> clock;

    /** {@code clock} is null for the database clock; tests inject a fixed instant. */
    public CommunityMaintenanceService(CommunityMaintenanceStore store, CommunityTransactions transactions, Supplier<Instant> clock) {
        this.store = store; this.transactions = transactions; this.clock = clock;
    }

    @Override public int sweep() {
        return transactions.write(() -> {
            if (!store.tryLock()) return 0;
            Instant now = clock == null ? store.now() : clock.get();
            int budget = RetentionPolicy.BATCH;
            budget -= store.purgeComments(now.minus(RetentionPolicy.CONTENT), budget);
            if (budget > 0) budget -= store.purgePosts(now.minus(RetentionPolicy.CONTENT), budget);
            if (budget > 0) budget -= store.purgeAudit(now.minus(RetentionPolicy.AUDIT), budget);
            if (budget > 0) budget -= store.purgeRequests(now.minus(RetentionPolicy.REQUESTS), budget);
            return RetentionPolicy.BATCH - budget;
        });
    }
}
