package com.pinpop.petcompanion;

import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory stand-in for the pet ledger port (the real one belongs to {@code add-pet-acorn-ledger}). It records every
 * call so tests can assert ordering, zero access while the gate is closed, and what crosses the port.
 */
public class FakePetAcorns implements PetAcornUseCase {
    public static final LocalDate DAY = LocalDate.of(2026, 11, 20);
    public static final Instant RESETS = Instant.parse("2026-11-20T15:00:00Z");

    public final List<String> calls = new ArrayList<>();
    public final AtomicInteger readyChecks = new AtomicInteger();
    public volatile boolean ready = true;
    public volatile long balance = 128;
    public volatile int used;
    public volatile boolean dispatchAllowed = true;
    public volatile RuntimeException reserveFailure;
    public volatile RuntimeException settleFailure;
    public final Map<UUID, byte[]> terminal = new HashMap<>();
    public final Map<UUID, byte[]> digests = new HashMap<>();
    public final List<Settle> settlements = new ArrayList<>();

    @Override public synchronized boolean ready() {
        readyChecks.incrementAndGet();
        return ready;
    }

    @Override public synchronized Quota quota(UUID owner) {
        calls.add("quota");
        return new Quota(DAY, used, false, balance, RESETS);
    }

    @Override public synchronized Reservation reserve(Reserve command) {
        calls.add("reserve");
        if (reserveFailure != null) throw reserveFailure;
        byte[] previous = digests.get(command.requestId());
        if (previous != null) {
            if (!Arrays.equals(previous, command.bodyDigest())) throw new Rejected(Code.IDEMPOTENCY_KEY_REUSED);
            byte[] body = terminal.get(command.requestId());
            if (body == null) throw new Rejected(Code.QUESTION_IN_PROGRESS);
            return new Reservation.Replayed(body);
        }
        if (used >= DAILY_LIMIT) throw new Rejected(Code.PET_DAILY_LIMIT, -1, RESETS);
        if (balance < PRICE) throw new Rejected(Code.INSUFFICIENT_ACORNS, balance, null);
        digests.put(command.requestId(), command.bodyDigest());
        balance -= PRICE;
        return new Reservation.Reserved(DAY);
    }

    @Override public synchronized boolean markDispatched(UUID owner, UUID requestId) {
        calls.add("dispatch");
        if (dispatchAllowed) used++;
        return dispatchAllowed;
    }

    @Override public synchronized byte[] settle(Settle command) {
        calls.add("settle:" + command.outcome() + (command.refundReason() == null ? "" : ":" + command.refundReason()));
        if (settleFailure != null) throw settleFailure;
        settlements.add(command);
        if (command.outcome() == Outcome.REFUNDED) balance += PRICE;
        byte[] body = command.renderer().render(new Settled(command.requestId(), DAY, command.outcome(), command.refundReason(), false, balance, used));
        terminal.put(command.requestId(), body);
        return body;
    }
}
