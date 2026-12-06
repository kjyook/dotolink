package com.pinpop.myhome.application.port.out;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * V59 pet question rows and the append-only {@code pet_ledger}. Every method runs inside a bootstrap-owned
 * transaction; methods that change money run only under the owner's My Home lock. No method sees question text.
 */
public interface PetAcornStore {
    /** Database clock read once per transaction; {@code kstDate} is that instant at {@code Asia/Seoul}. */
    record Clock(Instant now, LocalDate kstDate) {
        public Clock {
            Objects.requireNonNull(now, "now");
            Objects.requireNonNull(kstDate, "kstDate");
        }
    }

    enum Status { RESERVED, ANSWERED, REFUNDED }

    record Question(UUID requestId, LocalDate kstDate, byte[] bodyDigest, Status status, boolean dispatched, Instant createdAt,
            byte[] terminalBody) {
        public Question {
            Objects.requireNonNull(requestId, "requestId");
            Objects.requireNonNull(kstDate, "kstDate");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(createdAt, "createdAt");
            bodyDigest = bodyDigest.clone();
            terminalBody = terminalBody == null ? null : terminalBody.clone();
        }
        @Override public byte[] bodyDigest() { return bodyDigest.clone(); }
        @Override public byte[] terminalBody() { return terminalBody == null ? null : terminalBody.clone(); }
        @Override public String toString() { return "Question[status=" + status + ", dispatched=" + dispatched + "]"; }
    }

    /** Settlement columns written by one RESERVED → terminal CAS. */
    record Settlement(Status status, String outcome, String refundReason, byte[] terminalBody, Instant settledAt) {
        public Settlement {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(settledAt, "settledAt");
            if (status == Status.RESERVED) throw new IllegalArgumentException("settlement must be terminal");
            terminalBody = terminalBody.clone();
        }
        @Override public byte[] terminalBody() { return terminalBody.clone(); }
    }

    Clock clock();

    /** Wallet balance, or empty before the owner's My Home account is bootstrapped. */
    OptionalLong walletBalance(UUID owner);

    /** The owner's row for {@code requestId}, locked for update. */
    Optional<Question> question(UUID owner, UUID requestId);

    /** RESERVED rows created at or before {@code staleAt}, locked for update. */
    List<Question> stale(UUID owner, Instant staleAt);

    /** Deletes at most {@code limit} ANSWERED/REFUNDED rows whose KST day is before {@code before}; RESERVED rows stay. */
    int prune(UUID owner, LocalDate before, int limit);

    /** Whether a charge ledger row already exists for this request id (its question row may have been pruned). */
    boolean chargeRecorded(UUID owner, UUID requestId);

    /** Whether a RESERVED row created after {@code staleAt} exists. */
    boolean reservedAfter(UUID owner, Instant staleAt);

    /**
     * Daily usage of {@code kstDate}: dispatched rows plus RESERVED rows created after {@code staleAt}, ignoring
     * {@code excluding} when it is non-null.
     */
    int used(UUID owner, LocalDate kstDate, Instant staleAt, UUID excluding);

    /** Wallet −10, {@code pet:<id>:charge} ledger row and the RESERVED row, all in the caller's transaction. */
    void charge(UUID owner, UUID requestId, LocalDate kstDate, byte[] bodyDigest, Instant now, long nextBalance);

    /** Wallet +10 and the {@code pet:<id>:refund} ledger row whose primary key rejects a second refund. */
    void refund(UUID owner, UUID requestId, long nextBalance);

    /** CAS {@code WHERE status='RESERVED'}; false when the row already reached a terminal state. */
    boolean settle(UUID owner, UUID requestId, Settlement settlement);

    /** CAS {@code dispatched=true} while RESERVED, not yet dispatched and created after {@code staleAt}. */
    boolean markDispatched(UUID owner, UUID requestId, Instant staleAt);
}
