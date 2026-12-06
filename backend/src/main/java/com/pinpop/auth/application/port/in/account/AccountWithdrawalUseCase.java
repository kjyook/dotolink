package com.pinpop.auth.application.port.in.account;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;

/** Fence-first local account withdrawal followed by an out-of-transaction provider attempt. */
@FunctionalInterface
public interface AccountWithdrawalUseCase {

	Result withdraw(RequestPrincipal principal, boolean confirmed);

	enum Result {
		DELETED,
		DELETION_PENDING,
        DELETED_PROVIDER_ACTION_REQUIRED
	}
}
