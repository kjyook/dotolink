package com.pinpop.myhome.application.service;

import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase;
import com.pinpop.myhome.application.port.out.MyHomeStore;
import com.pinpop.myhome.application.port.out.MyHomeUnitOfWork;
import com.pinpop.myhome.application.port.out.PetAcornStore;
import com.pinpop.myhome.domain.AcornPolicy;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * {@code pet-acorn-v1} settlement on the shared {@code myhome_wallet} (R4). Tx A commits the journal prefix, expiry
 * refunds and pruning even when the new question is then rejected; the rejection is thrown after commit. A renderer
 * or storage failure rolls the whole transaction back and surfaces as {@link Unavailable}.
 */
public final class PetAcornService implements PetAcornUseCase {
    /** An unsettled reservation older than this is refunded as EXPIRED by the owner's next Tx A. */
    public static final Duration STALE_AFTER = Duration.ofSeconds(30);
    /** Terminal rows of KST days more than this many days before today are pruned. */
    public static final int RETENTION_DAYS = 7;
    public static final int PRUNE_LIMIT = 50;
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);

    private final MyHomeStore home;
    private final PetAcornStore store;
    private final MyHomeUnitOfWork transactions;
    private final BooleanSupplier readiness;

    public PetAcornService(MyHomeStore home, PetAcornStore store, MyHomeUnitOfWork transactions, BooleanSupplier readiness) {
        this.home = Objects.requireNonNull(home, "home");
        this.store = Objects.requireNonNull(store, "store");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.readiness = Objects.requireNonNull(readiness, "readiness");
    }

    @Override public boolean ready() {
        try {
            return readiness.getAsBoolean();
        } catch (RuntimeException notReady) {
            return false;
        }
    }

    @Override public Quota quota(UUID owner) {
        Objects.requireNonNull(owner, "owner");
        return guarded(true, () -> transactions.transaction(() -> {
            home.lockActiveOwner(owner);
            home.requireRelease();
            var clock = store.clock();
            Instant staleAt = clock.now().minus(STALE_AFTER);
            long balance = store.walletBalance(owner).orElse(AcornPolicy.STARTER_BALANCE);
            return new Quota(clock.kstDate(), Math.min(DAILY_LIMIT, store.used(owner, clock.kstDate(), staleAt, null)), store.reservedAfter(owner, staleAt),
                balance, resetsAt(clock.kstDate()));
        }));
    }

    @Override public Reservation reserve(Reserve command) {
        Objects.requireNonNull(command, "command");
        Object decided = guarded(true, () -> transactions.transaction(() -> admit(command)));
        if (decided instanceof Rejected rejected) throw rejected;
        return (Reservation) decided;
    }

    @Override public boolean markDispatched(UUID owner, UUID requestId) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(requestId, "requestId");
        return guarded(false, () -> transactions.transaction(() ->
            store.markDispatched(owner, requestId, store.clock().now().minus(STALE_AFTER))));
    }

    @Override public byte[] settle(Settle command) {
        Objects.requireNonNull(command, "command");
        return guarded(false, () -> transactions.transaction(() -> {
            home.lockActiveOwner(command.owner());
            var clock = store.clock();
            var question = store.question(command.owner(), command.requestId())
                .orElseThrow(() -> new IllegalStateException("settlement without a reservation"));
            if (question.status() != PetAcornStore.Status.RESERVED) return question.terminalBody();
            return settleRow(command.owner(), question, command.outcome(), command.refundReason(), command.renderer(), clock,
                home.balance(command.owner())).body();
        }));
    }

    /** Tx A under the owner lock. Returns a {@link Reservation} or the {@link Rejected} to throw after commit. */
    private Object admit(Reserve command) {
        UUID owner = command.owner();
        home.lockActiveOwner(owner);
        home.requireRelease();
        home.bootstrap(owner);
        MyHomeActivitySync.consume(home, owner);
        var clock = store.clock();
        Instant staleAt = clock.now().minus(STALE_AFTER);
        long balance = home.balance(owner);
        for (var stale : store.stale(owner, staleAt))
            balance = settleRow(owner, stale, Outcome.REFUNDED, RefundReason.EXPIRED, command.renderer(), clock, balance).balance();
        store.prune(owner, clock.kstDate().minusDays(RETENTION_DAYS), PRUNE_LIMIT);

        var existing = store.question(owner, command.requestId());
        if (existing.isPresent()) {
            var question = existing.get();
            if (!MessageDigest.isEqual(question.bodyDigest(), command.bodyDigest())) return new Rejected(Code.IDEMPOTENCY_KEY_REUSED);
            if (question.status() != PetAcornStore.Status.RESERVED) return new Reservation.Replayed(question.terminalBody());
            return new Rejected(Code.QUESTION_IN_PROGRESS);
        }
        if (store.chargeRecorded(owner, command.requestId())) return new Rejected(Code.IDEMPOTENCY_KEY_REUSED);

        var pending = home.pending(owner, balance);
        if (pending == AcornPolicy.Pending.BACKLOG) return new Rejected(Code.ACTIVITY_SYNC_PENDING);
        if (pending == AcornPolicy.Pending.BALANCE_LIMIT) return new Rejected(Code.BALANCE_LIMIT);
        if (store.reservedAfter(owner, staleAt)) return new Rejected(Code.QUESTION_IN_PROGRESS);
        if (store.used(owner, clock.kstDate(), staleAt, null) >= DAILY_LIMIT)
            return new Rejected(Code.PET_DAILY_LIMIT, -1, resetsAt(clock.kstDate()));
        if (balance < PRICE) return new Rejected(Code.INSUFFICIENT_ACORNS, balance, null);
        if (balance > BALANCE_MAX - PRICE) return new Rejected(Code.BALANCE_LIMIT);
        store.charge(owner, command.requestId(), clock.kstDate(), command.bodyDigest(), clock.now(), balance - PRICE);
        return new Reservation.Reserved(clock.kstDate());
    }

    private record Settlement(byte[] body, long balance) { }

    /** Caller holds the owner lock and the row lock of the RESERVED {@code question}. */
    private Settlement settleRow(UUID owner, PetAcornStore.Question question, Outcome outcome, RefundReason reason,
            TerminalRenderer renderer, PetAcornStore.Clock clock, long balance) {
        boolean blocked = false;
        long next = balance;
        if (outcome == Outcome.REFUNDED) {
            if (balance > BALANCE_MAX - PRICE) blocked = true;
            else {
                next = balance + PRICE;
                store.refund(owner, question.requestId(), next);
            }
        }
        // Clamped so an impossible over-count can never wedge the owner's Tx A behind an unrenderable expiry.
        int used = Math.min(DAILY_LIMIT, store.used(owner, question.kstDate(), clock.now().minus(STALE_AFTER), question.requestId())
            + (question.dispatched() ? 1 : 0));
        byte[] body = render(renderer, new Settled(question.requestId(), question.kstDate(), outcome, reason, blocked, next, used));
        String wire = outcome == Outcome.ANSWERED ? "UNDERSTOOD" : reason == RefundReason.NOT_UNDERSTOOD ? "NOT_UNDERSTOOD" : "FAILED";
        var status = outcome == Outcome.ANSWERED ? PetAcornStore.Status.ANSWERED : PetAcornStore.Status.REFUNDED;
        if (!store.settle(owner, question.requestId(), new PetAcornStore.Settlement(status, wire, reason == null ? null : reason.name(),
                body, clock.now())))
            throw new IllegalStateException("settlement lost its CAS under the owner lock");
        return new Settlement(body, next);
    }

    private static byte[] render(TerminalRenderer renderer, Settled settled) {
        byte[] body = renderer.render(settled);
        if (body == null || body.length == 0 || body.length > 2048) throw new IllegalStateException("terminal body must be 1..2048 bytes");
        return body.clone();
    }

    /** The KST midnight that ends {@code kstDate}. */
    static Instant resetsAt(LocalDate kstDate) {
        return kstDate.plusDays(1).atStartOfDay().toInstant(KST);
    }

    /**
     * {@code ACCOUNT_INACTIVE} only for a suspended or withdrawn/withdrawing account found by the owner lock of Tx A or
     * quota; everything else, including that lock in Tx B or the dispatch CAS, is unavailable.
     */
    private static <T> T guarded(boolean inactiveRejects, Supplier<T> action) {
        try {
            return action.get();
        } catch (Rejected rejected) {
            throw rejected;
        } catch (MyHomeStore.InactiveOwner inactive) {
            if (inactiveRejects) throw new Rejected(Code.ACCOUNT_INACTIVE);
            throw new Unavailable();
        } catch (RuntimeException unavailable) {
            throw new Unavailable();
        }
    }
}
