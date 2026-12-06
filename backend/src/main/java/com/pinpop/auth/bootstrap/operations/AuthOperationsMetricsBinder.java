package com.pinpop.auth.bootstrap.operations;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

/** Registers identifier-free aggregate gauges only. */
public final class AuthOperationsMetricsBinder implements MeterBinder {

	private final AuthOperationsState state;

	private final AuthOperationsRuntimeReadiness runtime;

	public AuthOperationsMetricsBinder(AuthOperationsState state,
			AuthOperationsRuntimeReadiness runtime) {
		this.state = java.util.Objects.requireNonNull(state, "operations state is required");
		this.runtime = java.util.Objects.requireNonNull(runtime, "runtime readiness is required");
	}

	@Override
	public void bindTo(MeterRegistry registry) {
		gauge(registry, "pinpop.auth.operations.snapshot.valid", s -> s.snapshotValid() ? 1 : 0);
		gauge(registry, "pinpop.auth.operations.snapshot.last.success.timestamp",
				AuthOperationsState::snapshotLastSuccessTimestamp);
		gauge(registry, "pinpop.auth.operations.backlog.expired-active-sessions",
				s -> s.snapshot().expiredActiveSessions());
		gauge(registry, "pinpop.auth.operations.backlog.unconfirmed-native-sessions",
				s -> s.snapshot().unconfirmedNativeSessions());
		gauge(registry, "pinpop.auth.operations.backlog.reversible-overdue",
				s -> s.snapshot().reversibleOverdue());
		gauge(registry, "pinpop.auth.operations.backlog.metadata-overdue",
				s -> s.snapshot().metadataOverdue());
		gauge(registry, "pinpop.auth.operations.backlog.receipt-overdue",
				s -> s.snapshot().receiptOverdue());
		gauge(registry, "pinpop.auth.operations.backlog.withdrawal-due",
				s -> s.snapshot().withdrawalDue());
		gauge(registry, "pinpop.auth.operations.backlog.stale-pii-references",
				s -> s.snapshot().stalePiiReferences());
        gauge(registry, "pinpop.auth.operations.backlog.stale-apple-token-references",
                s -> s.snapshot().staleAppleTokenReferences());
		gauge(registry, "pinpop.auth.operations.oldest-eligible-age-seconds",
				s -> s.snapshot().oldestEligibleAge().toSeconds());
		gauge(registry, "pinpop.auth.operations.last-cleanup-success-age-seconds",
				AuthOperationsState::cleanupSuccessAgeSeconds);
		gauge(registry, "pinpop.auth.operations.last-rekey-success-age-seconds",
				AuthOperationsState::rekeySuccessAgeSeconds);
		gauge(registry, "pinpop.auth.operations.last-withdrawal-success-age-seconds",
				AuthOperationsState::withdrawalSuccessAgeSeconds);
		gauge(registry, "pinpop.auth.operations.processed", AuthOperationsState::processedCount);
		gauge(registry, "pinpop.auth.operations.failures", AuthOperationsState::failureCount);
		gauge(registry, "pinpop.auth.operations.coalesced", AuthOperationsState::coalescedCount);
		Gauge.builder("pinpop.auth.operations.triggers.ready", this.runtime,
				r -> ready(r.triggerStatus())).register(registry);
		Gauge.builder("pinpop.auth.operations.executor.ready", this.runtime,
				r -> ready(r.executorStatus())).register(registry);
		Gauge.builder("pinpop.auth.operations.initial-sweep.ready", this.runtime,
				r -> ready(r.initialSweepStatus())).register(registry);
		gauge(registry, "pinpop.auth.operations.stalled", s -> s.stalled() ? 1 : 0);
		gauge(registry, "pinpop.auth.operations.heartbeat-stale",
				s -> s.heartbeatStale() ? 1 : 0);
		Gauge.builder("pinpop.auth.operations.ready", this.runtime,
				r -> ready(r.status())).register(registry);
	}

	private void gauge(MeterRegistry registry, String name,
			java.util.function.ToDoubleFunction<AuthOperationsState> value) {
		Gauge.builder(name, this.state, value).register(registry);
	}

	private static double ready(AuthOperationsRuntimeReadiness.Status status) {
		return status == AuthOperationsRuntimeReadiness.Status.READY ? 1 : 0;
	}
}
