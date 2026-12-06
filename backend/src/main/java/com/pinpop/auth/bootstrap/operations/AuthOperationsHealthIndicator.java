package com.pinpop.auth.bootstrap.operations;

import com.pinpop.auth.bootstrap.account.AuthUnlinkTopologyReadiness;
import com.pinpop.auth.infrastructure.observability.AuthOperationsSnapshot;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/** Aggregates scheduler, cleanup/rekey scan and unlink-listener readiness. */
public final class AuthOperationsHealthIndicator implements HealthIndicator {

	private final AuthOperationsState operations;

	private final AuthOperationsRuntimeReadiness runtime;

	private final AuthUnlinkTopologyReadiness unlink;

	public AuthOperationsHealthIndicator(AuthOperationsState operations,
			AuthOperationsRuntimeReadiness runtime,
			AuthUnlinkTopologyReadiness unlink) {
		this.operations = operations;
		this.runtime = runtime;
		this.unlink = unlink;
	}

	@Override
	public Health health() {
		this.operations.refreshForReadiness();
		AuthOperationsSnapshot snapshot = this.operations.snapshot();
		AuthOperationsRuntimeReadiness.Status runtimeStatus = this.runtime.status();
		AuthUnlinkTopologyReadiness.Status unlinkStatus = this.unlink == null
				? AuthUnlinkTopologyReadiness.Status.NOT_READY : this.unlink.status();
		Health.Builder health = runtimeStatus == AuthOperationsRuntimeReadiness.Status.READY
				&& unlinkStatus == AuthUnlinkTopologyReadiness.Status.READY
				? Health.up() : Health.down();
		return health.withDetail("runtime", runtimeStatus.name().toLowerCase())
				.withDetail("triggers", this.runtime.triggerStatus().name().toLowerCase())
				.withDetail("executor", this.runtime.executorStatus().name().toLowerCase())
				.withDetail("initialSweep", this.runtime.initialSweepStatus().name().toLowerCase())
				.withDetail("operations", this.runtime.operationsStatus().name().toLowerCase())
				.withDetail("unlinkListener", unlinkStatus.name().toLowerCase().replace('_', '-'))
				.withDetail("expiredActiveSessions", snapshot.expiredActiveSessions())
				.withDetail("unconfirmedNativeSessions", snapshot.unconfirmedNativeSessions())
				.withDetail("reversibleOverdue", snapshot.reversibleOverdue())
				.withDetail("metadataOverdue", snapshot.metadataOverdue())
				.withDetail("receiptOverdue", snapshot.receiptOverdue())
				.withDetail("withdrawalDue", snapshot.withdrawalDue())
				.withDetail("stalePiiReferences", snapshot.stalePiiReferences())
                .withDetail("staleAppleTokenReferences", snapshot.staleAppleTokenReferences())
				.build();
	}
}
