package com.pinpop.myhome.application.port.in;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Only cross-feature activity boundary. W4 composes its transaction-aware implementation.
 * Disabled: both calls are no-ops with zero DB access. Enabled: prepareOwner takes the active
 * auth-owner lifecycle lock BEFORE source card locks. record appends only a journal entry in
 * the existing source transaction; failure rolls back the source effect. Never lock the wallet
 * or derive novelty from CREATED (which can mean restore). No address, coordinate or source text.
 */
public interface RecordMyHomeActivityUseCase {
    void prepareOwner(UUID authenticatedOwnerId);
    void record(Activity activity);
    default void recordNeutral(NeutralActivity activity) {
        throw new IllegalStateException("neutral activity journal unavailable");
    }
    static RecordMyHomeActivityUseCase disabled() {
        return new RecordMyHomeActivityUseCase() {
            @Override public void prepareOwner(UUID owner) {}
            @Override public void record(Activity activity) {}
            @Override public void recordNeutral(NeutralActivity activity) {}
        };
    }
    /** Resolve late bootstrap activation at the source request, without touching the DB when off. */
    static RecordMyHomeActivityUseCase deferred(java.util.function.Supplier<RecordMyHomeActivityUseCase> current) {
        Objects.requireNonNull(current);
        return new RecordMyHomeActivityUseCase() {
            @Override public void prepareOwner(UUID owner) { current.get().prepareOwner(owner); }
            @Override public void record(Activity activity) { current.get().record(activity); }
            @Override public void recordNeutral(NeutralActivity activity) { current.get().recordNeutral(activity); }
        };
    }
    enum Kind { SAVE, VISIT }
    record NeutralActivity(UUID ownerId,Kind kind,UUID rewardGroupId,UUID sourceCardId,
            Instant dbOccurredAt,boolean firstEverSourceEffect,boolean rewardEligible) {
        public NeutralActivity {
            Objects.requireNonNull(ownerId);Objects.requireNonNull(kind);Objects.requireNonNull(rewardGroupId);
            Objects.requireNonNull(sourceCardId);Objects.requireNonNull(dbOccurredAt);
        }
    }
    record Activity(UUID ownerId, Kind kind, UUID providerPlaceFk, UUID sourceCardId,
                    Instant dbOccurredAt, boolean firstEverSourceEffect) {
        public Activity {
            Objects.requireNonNull(ownerId); Objects.requireNonNull(kind); Objects.requireNonNull(providerPlaceFk);
            Objects.requireNonNull(sourceCardId); Objects.requireNonNull(dbOccurredAt);
        }
    }
}
