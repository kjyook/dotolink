package com.pinpop.auth.application.port.out.account;

import java.time.Duration;

import com.pinpop.auth.domain.account.UnlinkEvent;

/** Durable handoff confirmed by the selected transport. */
@FunctionalInterface
public interface PublishUnlinkEventPort {

	boolean publishConfirmed(UnlinkEvent event, Route route, Duration timeout);

	enum Route {
		PRIMARY,
		RETRY_1M,
		RETRY_5M,
		RETRY_30M
	}
}
