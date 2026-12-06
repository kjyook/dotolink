package com.pinpop.auth.application.port.in.account;

import com.pinpop.auth.domain.account.UnlinkEvent;

/** One attempt of the Worker subject-fence-delete-receipt transaction. */
@FunctionalInterface
public interface ProcessUnlinkEventUseCase {

	Outcome process(UnlinkEvent event);

	enum Outcome {
		COMMITTED,
		DUPLICATE,
		FUTURE_RETRY,
		STALE_ACK,
		TERMINAL_INVARIANT
	}
}
