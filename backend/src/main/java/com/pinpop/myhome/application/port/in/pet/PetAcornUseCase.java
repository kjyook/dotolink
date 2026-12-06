package com.pinpop.myhome.application.port.in.pet;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * Pet question acorn settlement over the shared {@code myhome_wallet} ({@code pet-acorn-v1}: 10 acorns a question,
 * 10 dispatched questions a KST day). The implementation belongs to the pet ledger work; until a bean exists the
 * pet gate stays closed. Every method runs under the owner's My Home lock and never sees the question text.
 *
 * <p>Order owned by the caller: {@link #reserve} (Tx A) → provider budget → {@link #markDispatched} right before the
 * single model dispatch → {@link #settle} (Tx B). A reservation that is never settled expires after 30 seconds and is
 * refunded by a later Tx A of the same owner.</p>
 */
public interface PetAcornUseCase {
    String POLICY_VERSION = "pet-acorn-v1";
    int PRICE = 10;
    int DAILY_LIMIT = 10;
    long BALANCE_MAX = Integer.MAX_VALUE;

    /** Exact pet ledger schema readiness. Must not throw; any failure is {@code false} and keeps the gate closed. */
    boolean ready();

    /** Read-only quota for the current KST day ({@code kstDate} and {@code resetsAt} from the database clock). */
    Quota quota(UUID owner);

    /**
     * Tx A: journal prefix sync and admission, expire stale reservations (refund as {@code EXPIRED}, rendered with
     * {@link Reserve#renderer()}), prune old terminal rows, then idempotency and limits, then charge and RESERVED.
     *
     * @throws Rejected for the closed admission failures; nothing is charged
     * @throws Unavailable when the outcome is unknown or storage failed; nothing is charged by a committed Tx A
     */
    Reservation reserve(Reserve command);

    /** Short CAS {@code dispatched=true} while the row is still RESERVED and younger than 30 seconds. */
    boolean markDispatched(UUID owner, UUID requestId);

    /**
     * Tx B: CAS on RESERVED. ANSWERED keeps the charge; REFUNDED writes the refund ledger and wallet +10 (or
     * {@code refundBlocked} at the balance limit). Stores and returns the rendered terminal body; when the CAS
     * finds no RESERVED row it returns the stored terminal body unchanged.
     *
     * @throws Unavailable when storage failed; the reservation then expires and is refunded later
     */
    byte[] settle(Settle command);

    record Quota(LocalDate kstDate, int used, boolean inFlight, long balance, Instant resetsAt) {
        public Quota {
            Objects.requireNonNull(kstDate, "kstDate");
            Objects.requireNonNull(resetsAt, "resetsAt");
            if (used < 0 || used > DAILY_LIMIT || balance < 0 || balance > BALANCE_MAX)
                throw new IllegalArgumentException("pet quota out of range");
        }
    }

    record Reserve(UUID owner, UUID requestId, byte[] bodyDigest, TerminalRenderer renderer) {
        public Reserve {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(requestId, "requestId");
            Objects.requireNonNull(renderer, "renderer");
            if (bodyDigest == null || bodyDigest.length != 32) throw new IllegalArgumentException("body digest must be SHA-256");
            bodyDigest = bodyDigest.clone();
        }
        @Override public byte[] bodyDigest() { return bodyDigest.clone(); }
        @Override public boolean equals(Object other) {
            return other instanceof Reserve that && owner.equals(that.owner) && requestId.equals(that.requestId)
                && Arrays.equals(bodyDigest, that.bodyDigest) && renderer.equals(that.renderer);
        }
        @Override public int hashCode() { return Objects.hash(owner, requestId, Arrays.hashCode(bodyDigest), renderer); }
        @Override public String toString() { return "Reserve[owner=<redacted>, requestId=<redacted>]"; }
    }

    sealed interface Reservation {
        /** Charged and RESERVED for {@code kstDate}. */
        record Reserved(LocalDate kstDate) implements Reservation {
            public Reserved { Objects.requireNonNull(kstDate, "kstDate"); }
        }

        /** Same request id and digest that already reached a terminal state: replay the stored body. */
        record Replayed(byte[] terminalBody) implements Reservation {
            public Replayed {
                if (terminalBody == null || terminalBody.length == 0 || terminalBody.length > 2048)
                    throw new IllegalArgumentException("terminal body must be 1..2048 bytes");
                terminalBody = terminalBody.clone();
            }
            @Override public byte[] terminalBody() { return terminalBody.clone(); }
            @Override public boolean equals(Object other) { return other instanceof Replayed that && Arrays.equals(terminalBody, that.terminalBody); }
            @Override public int hashCode() { return Arrays.hashCode(terminalBody); }
            @Override public String toString() { return "Replayed[" + terminalBody.length + " bytes]"; }
        }
    }

    enum Outcome { ANSWERED, REFUNDED }

    /** The only refund reasons (D1). A result that later finds no place is never refunded. */
    enum RefundReason { NOT_UNDERSTOOD, MODEL_FAILED, MODEL_TIMEOUT, UNAVAILABLE, EXPIRED }

    record Settle(UUID owner, UUID requestId, Outcome outcome, RefundReason refundReason, TerminalRenderer renderer) {
        public Settle {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(requestId, "requestId");
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(renderer, "renderer");
            if ((outcome == Outcome.ANSWERED) != (refundReason == null) || refundReason == RefundReason.EXPIRED)
                throw new IllegalArgumentException("ANSWERED has no refund reason and REFUNDED needs a non-expiry reason");
        }
        @Override public String toString() { return "Settle[outcome=" + outcome + ", refundReason=" + refundReason + "]"; }
    }

    /** Settled facts the terminal body is rendered from; the settlement never sees the question text. */
    record Settled(UUID requestId, LocalDate kstDate, Outcome outcome, RefundReason refundReason, boolean refundBlocked,
            long balance, int used) {
        public Settled {
            Objects.requireNonNull(requestId, "requestId");
            Objects.requireNonNull(kstDate, "kstDate");
            Objects.requireNonNull(outcome, "outcome");
            if ((outcome == Outcome.ANSWERED) != (refundReason == null) || refundBlocked && outcome != Outcome.REFUNDED
                    || used < 0 || used > DAILY_LIMIT || balance < 0 || balance > BALANCE_MAX)
                throw new IllegalArgumentException("inconsistent pet settlement");
        }
        @Override public String toString() { return "Settled[outcome=" + outcome + ", refundReason=" + refundReason + "]"; }
    }

    /** Caller-owned wire body (at most 2 KiB) stored as {@code terminal_body} and replayed byte for byte. */
    @FunctionalInterface
    interface TerminalRenderer {
        byte[] render(Settled settled);
    }

    enum Code {
        QUESTION_IN_PROGRESS, IDEMPOTENCY_KEY_REUSED, ACTIVITY_SYNC_PENDING, PET_DAILY_LIMIT, INSUFFICIENT_ACORNS, BALANCE_LIMIT,
        /** The owner has no active My Home account (disabled or deleting). */
        ACCOUNT_INACTIVE
    }

    final class Rejected extends RuntimeException {
        private final Code code;
        private final long balance;
        private final Instant resetsAt;

        public Rejected(Code code) { this(code, -1, null); }

        public Rejected(Code code, long balance, Instant resetsAt) {
            super(Objects.requireNonNull(code, "code").name(), null, false, false);
            if (code == Code.INSUFFICIENT_ACORNS && (balance < 0 || balance >= PRICE)) throw new IllegalArgumentException("insufficient balance");
            if (code == Code.PET_DAILY_LIMIT && resetsAt == null) throw new IllegalArgumentException("daily limit needs resetsAt");
            this.code = code;
            this.balance = balance;
            this.resetsAt = resetsAt;
        }

        public Code code() { return code; }
        /** Current balance for {@link Code#INSUFFICIENT_ACORNS}. */
        public long balance() { return balance; }
        /** Next KST midnight for {@link Code#PET_DAILY_LIMIT}. */
        public Instant resetsAt() { return resetsAt; }
    }

    final class Unavailable extends RuntimeException {
        public Unavailable() { super("pet acorns unavailable", null, false, false); }
    }
}
