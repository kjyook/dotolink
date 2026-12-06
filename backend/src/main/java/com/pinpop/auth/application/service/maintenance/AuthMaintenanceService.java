package com.pinpop.auth.application.service.maintenance;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.IntSupplier;

import com.pinpop.auth.application.port.in.maintenance.RunAuthMaintenanceUseCase;
import com.pinpop.auth.application.port.out.persistence.AuthMaintenancePort;
import com.pinpop.auth.application.port.out.persistence.AuthMaintenancePort.ExpiredSession;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;

/** Bounded session and reversible-material cleanup using only PostgreSQL time. */
public final class AuthMaintenanceService implements RunAuthMaintenanceUseCase {

	private static final Duration RECEIPT_RETENTION_LEAD = Duration.ofSeconds(30);

	private final AuthTransactionPort transactions;

	private final AuthMaintenancePort maintenance;

	private final AuthPersistencePort persistence;

	public AuthMaintenanceService(AuthTransactionPort transactions,
			AuthMaintenancePort maintenance, AuthPersistencePort persistence) {
		this.transactions = transactions;
		this.maintenance = maintenance;
		this.persistence = persistence;
	}

	@Override
	public MaintenanceResult run(int limit) {
		if (limit < 1 || limit > 1_000) {
			throw new IllegalArgumentException("maintenance limit must be between 1 and 1000");
		}
		List<RuntimeException> failures = new ArrayList<>();
		int expired = isolated(failures, () -> revoke(limit, false));
		int unconfirmed = isolated(failures, () -> revoke(limit, true));
		int reversible = isolated(failures, () -> inTransaction(
				(now) -> this.maintenance.eraseExpiredReversibleMaterial(now, limit)));
		int fences = isolated(failures, () -> inTransaction(
				(now) -> this.maintenance.cleanExpiredUnlinkFences(now, limit)));
		int receipts = isolated(failures, () -> inTransaction(
				(now) -> this.maintenance.deleteReceiptMetadataDueBy(
						now.plus(RECEIPT_RETENTION_LEAD), limit)));
		int temporary = isolated(failures, () -> inTransaction(
				(now) -> this.maintenance.deleteTemporaryMetadata(now, limit)));
		int terminal = isolated(failures, () -> inTransaction(
				(now) -> this.maintenance.deleteTerminalSessions(now, limit)));
		if (!failures.isEmpty()) {
			RuntimeException first = failures.getFirst();
			failures.stream().skip(1).forEach(first::addSuppressed);
			throw first;
		}
		return new MaintenanceResult(expired, unconfirmed, reversible, fences, receipts,
				temporary, terminal);
	}

	private int inTransaction(Function<Instant, Integer> cleanup) {
		return this.transactions.required(
				() -> cleanup.apply(this.persistence.databaseNow()));
	}

	private static int isolated(List<RuntimeException> failures, IntSupplier cleanup) {
		try {
			return cleanup.getAsInt();
		}
		catch (RuntimeException failure) {
			failures.add(failure);
			return 0;
		}
	}

	private int revoke(int limit, boolean unconfirmed) {
		int count = 0;
		while (count < limit) {
			boolean changed = this.transactions.required(() -> {
				ExpiredSession due = (unconfirmed
						? this.maintenance.lockNextUnconfirmedNativeSession()
						: this.maintenance.lockNextExpiredActiveSession()).orElse(null);
				return due != null && this.maintenance.revokeExpiredSession(due);
			});
			if (!changed) {
				break;
			}
			count++;
		}
		return count;
	}

}
