package com.pinpop.myhome.bootstrap;

import com.pinpop.myhome.application.port.in.PlaygroundMaintenanceUseCase;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** Scheduled league/sweep passes with identifier-free settlement metrics. */
final class PlaygroundMaintenanceWorker {
    static final String PREFIX = "pinpop.myhome.playground.settlement.";
    private final PlaygroundMaintenanceUseCase maintenance;
    private final BooleanSupplier gate;
    private final ScheduledExecutorService scheduler;
    private final long period;
    private final TimeUnit unit;
    private final Counter groups, members, failures, expired, purged;
    private final AtomicLong lag = new AtomicLong();

    PlaygroundMaintenanceWorker(PlaygroundMaintenanceUseCase maintenance, BooleanSupplier gate, ScheduledExecutorService scheduler,
            MeterRegistry registry, long period, TimeUnit unit) {
        this.maintenance = maintenance; this.gate = gate; this.scheduler = scheduler; this.period = period; this.unit = unit;
        groups = Counter.builder(PREFIX + "groups").register(registry);
        members = Counter.builder(PREFIX + "members").register(registry);
        failures = Counter.builder(PREFIX + "failures").register(registry);
        expired = Counter.builder(PREFIX + "expired_plays").register(registry);
        purged = Counter.builder(PREFIX + "purged_move_logs").register(registry);
        Gauge.builder(PREFIX + "lag_seconds", lag, AtomicLong::get).register(registry);
    }

    void start() { scheduler.scheduleWithFixedDelay(this::runSafely, period, period, unit); }

    void runSafely() {
        if (maintenance == null || !gate.getAsBoolean()) return;
        try {
            var pass = maintenance.runOnce();
            groups.increment(pass.settledGroups());
            members.increment(pass.creditedMembers());
            failures.increment(pass.creditFailures());
            expired.increment(pass.expiredPlays());
            purged.increment(pass.purgedMoveLogs());
            lag.set(pass.oldestUnsettledLagSeconds());
        } catch (RuntimeException failure) {
            failures.increment();
        }
    }
}
