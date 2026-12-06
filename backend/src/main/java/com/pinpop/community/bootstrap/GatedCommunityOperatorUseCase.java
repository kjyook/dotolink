package com.pinpop.community.bootstrap;

import com.pinpop.community.application.port.in.CommunityOperatorUseCase;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** R18: a closed community answers 404 NOT_FOUND on operator routes; metric {@code pinpop.community.moderation{operation,outcome}}. */
final class GatedCommunityOperatorUseCase implements CommunityOperatorUseCase {
    static final String METRIC = "pinpop.community.moderation";
    private final CommunityOperatorUseCase operators;
    private final BooleanSupplier gate;
    private final MeterRegistry registry;

    GatedCommunityOperatorUseCase(CommunityOperatorUseCase operators, BooleanSupplier gate, MeterRegistry registry) {
        this.operators = operators; this.gate = gate; this.registry = registry;
    }

    @Override public void requireAvailable() {
        if (!gate.getAsBoolean()) throw new Failure(Failure.Code.NOT_FOUND);
    }

    @Override public Queue reports(UUID actor, String cursor) { return observe("reports", () -> operators.reports(actor, cursor)); }

    @Override public void moderate(UUID actor, UUID requestId, String targetKind, UUID targetId, Action action) {
        observe("moderate", () -> { operators.moderate(actor, requestId, targetKind, targetId, action); return null; });
    }

    private <T> T observe(String operation, Supplier<T> action) {
        long started = System.nanoTime();
        String outcome = "ok";
        try {
            if (!gate.getAsBoolean()) throw new Failure(Failure.Code.NOT_FOUND);
            return action.get();
        } catch (Failure failure) {
            outcome = failure.code().name().toLowerCase(java.util.Locale.ROOT);
            throw failure;
        } catch (RuntimeException unavailable) {
            outcome = "temporarily_unavailable";
            throw new Failure(Failure.Code.TEMPORARILY_UNAVAILABLE);
        } finally {
            Timer.builder(METRIC).tag("operation", operation).tag("outcome", outcome).register(registry)
                .record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }
}
