package com.pinpop.support.application.service;

import com.pinpop.support.application.port.in.SupportDeliveryUseCase;
import com.pinpop.support.application.port.out.SupportDeliveryStore;
import com.pinpop.support.application.port.out.SupportDeliveryStore.*;
import com.pinpop.support.application.port.out.SupportNotificationPort;
import com.pinpop.support.application.port.out.SupportNotificationPort.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

public final class SupportDeliveryService implements SupportDeliveryUseCase {
    // An unrepresentable provider wait is a permanent fail-closed suspension, never a shortened retry.
    public static final Instant SUSPENDED = Instant.parse("9999-12-31T23:59:59.999Z");
    private static final long[] BACKOFF = {15, 60, 300, 1800, 7200};
    private final SupportDeliveryStore store;
    private final SupportNotificationPort notifications;
    private final UUID globalToken = UUID.randomUUID();
    private final AtomicBoolean ticking = new AtomicBoolean();
    private record Pending(Candidate candidate, UUID token, Result observed) {}
    private Pending pending;
    public SupportDeliveryService(SupportDeliveryStore store, SupportNotificationPort notifications) {
        this.store = store; this.notifications = notifications;
    }
    @Override public Cycle tick(BooleanSupplier active) {
        if (!active.getAsBoolean() || !ticking.compareAndSet(false, true)) return new Cycle(0, 0, false);
        try {
            // A failed completion must be drained before any later claim or outbound request.
            if (pending != null) { completeObserved(pending.candidate(), pending.token(), pending.observed()); pending = null; }
            List<Candidate> due = store.transaction(s -> {
                var control = s.control(); if (control.isEmpty()) return null;
                Instant now = s.now(); var c = control.get();
                if (c.token() != null && !globalToken.equals(c.token()) && c.until().isAfter(now)) return null;
                if (!s.takeControl(globalToken, now.plusSeconds(30))) return null;
                return cooling(c, now) ? List.of() : s.due(10);
            });
            if (due == null) return new Cycle(0, 0, false);
            int attempted = 0;
            for (var candidate : due) {
                if (!active.getAsBoolean()) break;
                UUID token = store.transaction(s -> claim(s, candidate));
                if (token == null || !active.getAsBoolean()) continue;
                Row dispatch = store.transaction(s -> preflight(s, candidate, token));
                if (dispatch == null || !active.getAsBoolean()) continue;
                attempted++;
                Result result;
                try { result = notifications.send(dispatch.metadata()); }
                catch (RuntimeException sanitized) { result = Result.failed(Failure.NETWORK); }
                pending = new Pending(candidate, token, result);
                completeObserved(candidate, token, result);
                pending = null;
            }
            return new Cycle(due.size(), attempted, true);
        } catch (SupportDeliveryStore.Unavailable unavailable) { throw new SupportDeliveryUseCase.Unavailable(); }
        finally { ticking.set(false); }
    }
    private UUID claim(Session s, Candidate candidate) {
        var control = s.control(); Instant now = s.now();
        if (control.isEmpty() || !owns(control.get(), now) || cooling(control.get(), now)) return null;
        var found = s.lock(candidate); if (found.isEmpty()) return null;
        Row row = found.get(); now = s.now();
        if (!row.expiresAt().isAfter(now)) return null;
        boolean expired = row.state().equals("IN_FLIGHT") && !row.until().isAfter(now);
        if (!row.state().equals("PENDING") && !expired || row.state().equals("PENDING") && row.nextAttempt().isAfter(now)) return null;
        boolean manual = row.requestedRetries() > 0;
        if (expired && manual) {
            s.transition(row, globalToken, false, "FAILED", Failure.LEASE_EXPIRED, null, null); return null;
        }
        int auto = row.attempts() - row.manualAttempts();
        if (row.attempts() >= 9 || manual && (row.manualAttempts() >= 3 || row.requestedRetries() <= row.manualAttempts())
                || !manual && (auto >= 6 || !row.metadata().receivedAt().plusSeconds(86400).isAfter(now))) {
            s.transition(row, globalToken, false, "FAILED", Failure.RETRY_EXHAUSTED, null, null); return null;
        }
        if (manual && row.lastAttempt() != null && row.lastAttempt().plusSeconds(60).isAfter(now)) {
            s.transition(row, globalToken, false, "PENDING", null, row.lastAttempt().plusSeconds(60), null); return null;
        }
        if (!s.renewControl(globalToken, now.plusSeconds(30))) return null;
        UUID token = UUID.randomUUID();
        return s.claim(row, globalToken, token, now.plusSeconds(30), manual) ? token : null;
    }
    private Row preflight(Session s, Candidate candidate, UUID token) {
        var control = s.control(); Instant now = s.now();
        if (control.isEmpty() || !owns(control.get(), now) || cooling(control.get(), now)) return null;
        var found = s.lock(candidate); if (found.isEmpty()) return null;
        Row row = found.get(); now = s.now();
        if (!row.expiresAt().isAfter(now) || !row.state().equals("IN_FLIGHT") || !token.equals(row.token()) || !row.until().isAfter(now)) return null;
        if (row.requestedRetries() == 0 && !row.metadata().receivedAt().plusSeconds(86400).isAfter(now)) {
            s.transition(row, globalToken, true, "FAILED", Failure.RETRY_EXHAUSTED, null, null); return null;
        }
        if (!s.renewControl(globalToken, now.plusSeconds(30))) return null;
        return row;
    }
    private void completeObserved(Candidate candidate, UUID token, Result observed) {
        // Preserve the observed outcome across short database transactions; never repeat HTTP here.
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (true) {
            try { store.transaction(s -> { complete(s, candidate, token, observed); return null; }); return; }
            catch (SupportDeliveryStore.Unavailable unavailable) {
                if (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted()) throw unavailable;
                try { Thread.sleep(25); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw unavailable; }
            }
        }
    }
    private void complete(Session s, Candidate candidate, UUID token, Result result) {
        var control = s.completionControl(); if (control.isEmpty()) throw new SupportDeliveryStore.Unavailable();
        Instant now = s.now();
        Instant cooldown = result.failure() == Failure.RATE_LIMITED ? waitUntil(now, result.retryAfterSeconds()) : null;
        // A valid provider backpressure signal remains conservative even if its sender lost its lease.
        if (cooldown != null) s.extendCooldown(cooldown);
        Instant existingCooldown = control.get().cooldown();
        if (existingCooldown != null && (cooldown == null || existingCooldown.isAfter(cooldown))) cooldown = existingCooldown;
        if (!owns(control.get(), now)) return;
        var found = s.completionRow(candidate); if (found.isEmpty()) return;
        Row row = found.get(); now = s.now();
        if (!row.expiresAt().isAfter(now) || !row.state().equals("IN_FLIGHT") || !token.equals(row.token()) || !row.until().isAfter(now)) return;
        if (result.messageId() != null) { s.transition(row, globalToken, true, "SENT", null, null, result.messageId()); return; }
        Failure failure = result.failure();
        int auto = row.attempts() - row.manualAttempts();
        boolean terminal = failure == Failure.PROVIDER_REJECTED || row.requestedRetries() > 0;
        Instant next = failure == Failure.RATE_LIMITED ? cooldown : now.plusSeconds(BACKOFF[Math.min(4, Math.max(0, auto - 1))]);
        if (cooldown != null && cooldown.isAfter(next)) next = cooldown;
        boolean exhausted = auto >= 6 || !next.isBefore(row.metadata().receivedAt().plusSeconds(86400));
        s.transition(row, globalToken, true, terminal || exhausted ? "FAILED" : "PENDING",
                exhausted && !terminal && failure != Failure.RATE_LIMITED ? Failure.RETRY_EXHAUSTED : failure,
                terminal || exhausted ? null : next, null);
    }
    private boolean owns(Control c, Instant now) { return globalToken.equals(c.token()) && c.until() != null && c.until().isAfter(now); }
    private static boolean cooling(Control c, Instant now) { return c.cooldown() != null && (c.cooldown().equals(SUSPENDED) || c.cooldown().isAfter(now)); }
    private static Instant waitUntil(Instant now, BigDecimal seconds) {
        try {
            Instant until = now.plusSeconds(seconds.setScale(0, RoundingMode.CEILING).longValueExact());
            return until.isBefore(SUSPENDED) ? until : SUSPENDED;
        } catch (ArithmeticException | java.time.DateTimeException unrepresentable) { return SUSPENDED; }
    }
}
