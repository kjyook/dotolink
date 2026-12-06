package com.pinpop.placeresolution.application.service;

import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import com.pinpop.placeresolution.application.port.out.context.*;
import com.pinpop.placeresolution.application.port.out.contextcache.*;

/** Coordinates only an authorized fresh-caption V5 MISS, never a private request result. */
public final class SourceContextCacheFlightService {
    public record Result(SourceContextCacheResult cache, SourceContextExtractionResult extraction,boolean coalescedReuse) {
        public Result(SourceContextCacheResult cache,SourceContextExtractionResult extraction){this(cache,extraction,false);}
        public Result {
            if(coalescedReuse&&!(cache instanceof SourceContextCacheResult.Found found&&found.origin()==SourceContextCacheResult.Origin.HIT))
                throw new IllegalArgumentException("coalesced reuse requires a cache hit");
        }
        @Override public String toString() {return "FlightResult[redacted]";}
    }
    private final SourceContextCache cache;
    private final SourceContextCacheFlights flights;
    private final boolean enabled;
    private final long waitMillis;
    private final Clock clock;
    private final LongSupplier timingClock;
    private final LongSupplier followerClock;
    private final Sleeper sleeper;
    @FunctionalInterface interface Sleeper { void sleep(long millis) throws InterruptedException; }
    public SourceContextCacheFlightService(SourceContextCache cache, SourceContextCacheFlights flights,
            boolean enabled, long waitMillis, Clock clock) {
        this(cache,flights,enabled,waitMillis,clock,System::nanoTime);
    }
    public SourceContextCacheFlightService(SourceContextCache cache, SourceContextCacheFlights flights,
            boolean enabled, long waitMillis, Clock clock,LongSupplier timingClock) {
        this(cache,flights,enabled,waitMillis,clock,timingClock,System::nanoTime,Thread::sleep);
    }
    SourceContextCacheFlightService(SourceContextCache cache, SourceContextCacheFlights flights,
            boolean enabled, long waitMillis, Clock clock, LongSupplier timingClock,
            LongSupplier followerClock, Sleeper sleeper) {
        if (waitMillis < 1 || waitMillis > 120_000) throw new IllegalArgumentException("flight wait must be 1..120000 ms");
        this.cache = cache; this.flights = flights; this.enabled = enabled;
        this.waitMillis = waitMillis; this.clock = clock; this.timingClock=java.util.Objects.requireNonNull(timingClock);
        this.followerClock=java.util.Objects.requireNonNull(followerClock);
        this.sleeper=java.util.Objects.requireNonNull(sleeper);
    }
    public Result resolve(SourceContextCacheKey key, CollectionContextExtractionCommand command,
            SourceContextExtraction extraction, LongSupplier remaining, BooleanSupplier cancelled) {
        return resolve(key,command,extraction,remaining,cancelled,(publication,start)->{ });
    }
    public Result resolve(SourceContextCacheKey key, CollectionContextExtractionCommand command,
            SourceContextExtraction extraction, LongSupplier remaining, BooleanSupplier cancelled,
            java.util.function.BiConsumer<Boolean,Long> timing) {
        // This invocation owns no model work until it enters the supplied delegate.
        // Keep that local fact separate from the delegate's potentially unknown HTTP outcome.
        var entered = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            return resolveWithin(key,command,observed -> {
                entered.set(true);
                return extraction.extractSourceContext(observed);
            },remaining,cancelled,timing);
        } finally {
            if (!entered.get()) {
                try { command.modelDispatchObserver().accept(java.util.OptionalInt.empty()); }
                catch (RuntimeException ignored) { /* Observation cannot change settlement or the result. */ }
            }
        }
    }
    private Result resolveWithin(SourceContextCacheKey key, CollectionContextExtractionCommand command,
            SourceContextExtraction extraction, LongSupplier remaining, BooleanSupplier cancelled,
            java.util.function.BiConsumer<Boolean,Long> timing) {
        long stageEnd = this.followerClock.getAsLong() + command.remainingRequestBudget().toNanos();
        SourceContextCacheFlights.Claim claim;
        try { claim = flights == null ? (enabled ? new SourceContextCacheFlights.Rejected()
                : new SourceContextCacheFlights.Bypass()) : flights.claim(key, enabled, waitMillis, followerBudget(remaining,stageEnd)); }
        catch (RuntimeException unavailable) { return failed(SourceContextCacheResult.Reason.UNAVAILABLE); }
        if (claim == null || claim instanceof SourceContextCacheFlights.Rejected) return failed(SourceContextCacheResult.Reason.UNAVAILABLE);
        if (claim instanceof SourceContextCacheFlights.Follower follower) {
            try {
                // The context deadline starts before claim; waiting does not reset it.
                long end = Math.min(stageEnd,this.followerClock.getAsLong()
                        + Math.min(waitMillis, Math.max(0, remaining.getAsLong())) * 1_000_000L);
                long pollMillis = 100;
                while (!followerExpired(remaining,end,cancelled)) {
                    var winner = cache.find(key, command.boundedCaption(), followerBudget(remaining,end));
                    if (followerExpired(remaining,end,cancelled)) return failed(SourceContextCacheResult.Reason.TIMED_OUT);
                    if (!(winner instanceof SourceContextCacheResult.NotFound)) return reused(winner);
                    var state = flights.state(follower.handle(), followerBudget(remaining,end));
                    if (followerExpired(remaining,end,cancelled)) return failed(SourceContextCacheResult.Reason.TIMED_OUT);
                    if (state != SourceContextCacheFlights.State.ARMED) {
                        // Publication can commit between MISS and state read; reject a late winner.
                        var finalWinner=cache.find(key,command.boundedCaption(),followerBudget(remaining,end));
                        if (followerExpired(remaining,end,cancelled)) return failed(SourceContextCacheResult.Reason.TIMED_OUT);
                        return finalWinner instanceof SourceContextCacheResult.NotFound
                                ? failed(SourceContextCacheResult.Reason.UNAVAILABLE) : reused(finalWinner);
                    }
                    try { pauseFollower(pollMillis,remaining,end,cancelled); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); break; }
                    pollMillis = Math.min(1_000,pollMillis * 2);
                }
                return failed(SourceContextCacheResult.Reason.TIMED_OUT);
            } catch (RuntimeException unavailable) {return failed(SourceContextCacheResult.Reason.UNAVAILABLE);}
        }
        var handle = claim instanceof SourceContextCacheFlights.Leader leader ? leader.handle() : null;
        var evidence = new AtomicReference<>(SourceContextInvocationObserver.Evidence.CONFIRMED_NOT_STARTED);
        boolean publicationUnknown = false;
        RuntimeException bypassInferenceFailure = null;
        try {
            // Close the initial MISS/election race before spending another provider call.
            var reread = handle == null ? new SourceContextCacheResult.NotFound() : cache.find(key, command.boundedCaption(), remaining.getAsLong());
            if (!(reread instanceof SourceContextCacheResult.NotFound)) {
                evidence.set(SourceContextInvocationObserver.Evidence.CONFIRMED_NOT_STARTED);
                return new Result(reread, null);
            }
            if (cancelled.getAsBoolean() || remaining.getAsLong() < 1) {
                evidence.set(SourceContextInvocationObserver.Evidence.CONFIRMED_NOT_STARTED);
                return failed(SourceContextCacheResult.Reason.TIMED_OUT);
            }
            long invocationMillis=Math.min(command.remainingRequestBudget().toMillis(),remaining.getAsLong());
            if(invocationMillis<1) return failed(SourceContextCacheResult.Reason.TIMED_OUT);
            var observedCommand = new CollectionContextExtractionCommand(command.requestId(), command.boundedCaption(),
                    command.context(), java.time.Duration.ofMillis(invocationMillis),
                    command.cancellation(), command.admissionLease(), command.diagnostics(), evidence::set, command.modelDispatchObserver());
            SourceContextExtractionResult result;
            long geminiStarted=this.timingClock.getAsLong();
            try {
                // Only entering the inference delegate makes a call outcome uncertain.
                evidence.set(null);
                result = extraction.extractSourceContext(observedCommand);
            } catch (RuntimeException inferenceFailure) {
                if (handle == null) bypassInferenceFailure = inferenceFailure;
                throw inferenceFailure;
            }
            finally { timing.accept(false,geminiStarted); }
            if (!result.outcome().carriesContext()) return new Result(null, result);
            if(handle != null && evidence.get()!=SourceContextInvocationObserver.Evidence.CONFIRMED_ENDED)
                return failed(SourceContextCacheResult.Reason.UNAVAILABLE);
            if (!key.equals(new SourceContextCacheKey(result.digests().sourceContentSha256(), result.digests().extractionContractSha256())))
                return failed(SourceContextCacheResult.Reason.INTEGRITY_FAILURE);
            if (cancelled.getAsBoolean() || remaining.getAsLong() < 1) return failed(SourceContextCacheResult.Reason.TIMED_OUT);
            var write = new SourceContextCacheWrite(UUID.randomUUID(), command.boundedCaption(), result.snapshot(), result.digests(), clock.instant());
            SourceContextCacheResult filled;
            publicationUnknown=true;
            long publishStarted=this.timingClock.getAsLong();
            try { filled = handle == null ? cache.insertOrRead(write, remaining.getAsLong()) : flights.publish(handle, write, remaining.getAsLong()); }
            finally { timing.accept(true,publishStarted); }
            publicationUnknown = !(filled instanceof SourceContextCacheResult.Found);
            return new Result(filled, null);
        } catch (RuntimeException unavailable) {
            // A Bypass has no durable guard: retain the caller's unknown-outcome handling.
            if (unavailable == bypassInferenceFailure) throw unavailable;
            return failed(SourceContextCacheResult.Reason.UNAVAILABLE);
        } finally {
            if (handle != null) {
                // No evidence/uncertain commit stays sticky, including CANCELLED with callCount=0.
                var terminal = publicationUnknown || evidence.get() == null ? SourceContextCacheFlights.State.UNKNOWN
                        : evidence.get() == SourceContextInvocationObserver.Evidence.CONFIRMED_NOT_STARTED
                        ? SourceContextCacheFlights.State.NOT_STARTED : SourceContextCacheFlights.State.COMPLETED;
                // A DB-only terminal CAS has its own bounded cleanup budget. It never starts
                // a provider or converts an expired/cancelled request into a successful result.
                // Preserve cancellation on return, while allowing bounded JDBC cleanup to run.
                boolean interrupted = Thread.interrupted();
                try { flights.settle(handle, terminal, 750); }
                catch (RuntimeException unavailable) { /* Durable ARMED ownership remains closed. */ }
                finally { if (interrupted) Thread.currentThread().interrupt(); }
            }
        }
    }
    private boolean followerExpired(LongSupplier remaining,long end,BooleanSupplier cancelled) {
        return cancelled.getAsBoolean() || remaining.getAsLong() < 1 || this.followerClock.getAsLong() >= end;
    }
    private void pauseFollower(long pollMillis,LongSupplier remaining,long end,BooleanSupplier cancelled)
            throws InterruptedException {
        long pauseEnd = Math.min(end,this.followerClock.getAsLong() + pollMillis * 1_000_000L);
        while (!cancelled.getAsBoolean()) {
            long budget = followerBudget(remaining,pauseEnd);
            if (budget < 1) break;
            // Check cancellation responsively without touching the shared connection pool.
            this.sleeper.sleep(Math.min(25,budget));
        }
    }
    private long followerBudget(LongSupplier remaining,long end) {
        return Math.max(0,Math.min(remaining.getAsLong(),(end-this.followerClock.getAsLong())/1_000_000L));
    }
    private static Result reused(SourceContextCacheResult winner) {
        return new Result(winner,null,winner instanceof SourceContextCacheResult.Found found&&found.origin()==SourceContextCacheResult.Origin.HIT);
    }
    private static Result failed(SourceContextCacheResult.Reason reason) {
        return new Result(new SourceContextCacheResult.Failed(reason), null);
    }
}
