package com.pinpop.auth.application.port.out.account;

import java.time.Duration;

/** Applies transaction-local PostgreSQL deadlines for the webhook API fast path. */
@FunctionalInterface
public interface UnlinkTransactionBudgetPort {

	void apply(Duration remaining);
}
