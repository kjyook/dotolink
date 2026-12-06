package com.pinpop.community.bootstrap;

import com.pinpop.community.application.port.in.CommunityMaintenanceUseCase;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.context.SmartLifecycle;

/**
 * R16: every 60 s, while V57 is ready, run one bounded retention sweep regardless of the serving flag or My Home, so a
 * flag-off rollback still honours the retention periods. An unknown readiness skips the tick. Metric
 * {@code pinpop.community.maintenance{outcome}}.
 */
final class CommunityMaintenanceScheduler implements SmartLifecycle {
    static final long PERIOD_SECONDS = 60;
    static final String METRIC = "pinpop.community.maintenance";
    private final Supplier<CommunityGate.State> ready;
    private final CommunityMaintenanceUseCase maintenance;
    private final MeterRegistry registry;
    private volatile ScheduledExecutorService executor;

    CommunityMaintenanceScheduler(Supplier<CommunityGate.State> ready, CommunityMaintenanceUseCase maintenance, MeterRegistry registry) {
        this.ready = ready; this.maintenance = maintenance; this.registry = registry;
    }

    void runOnce() {
        String outcome;
        try {
            if (ready.get() != CommunityGate.State.OPEN) outcome = "not_ready";
            else outcome = maintenance.sweep() > 0 ? "purged" : "idle";
        } catch (RuntimeException failed) { outcome = "failed"; }
        Counter.builder(METRIC).tag("outcome", outcome).register(registry).increment();
    }

    @Override public synchronized void start() {
        if (executor != null) return;
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            var thread = new Thread(runnable, "community-maintenance");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::runOnce, PERIOD_SECONDS, PERIOD_SECONDS, TimeUnit.SECONDS);
    }

    @Override public synchronized void stop() {
        if (executor == null) return;
        executor.shutdownNow();
        executor = null;
    }

    @Override public boolean isRunning() { return executor != null; }
}
