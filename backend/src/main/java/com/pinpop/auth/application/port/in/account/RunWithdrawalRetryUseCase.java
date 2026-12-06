package com.pinpop.auth.application.port.in.account;

import java.time.Duration;

/** Claims and executes at most one DB-due provider unlink retry. */
@FunctionalInterface
public interface RunWithdrawalRetryUseCase {

	/** Runs at most one attempt and must return before the supplied monotonic budget expires. */
	boolean runOne(Duration remainingBudget);
}
