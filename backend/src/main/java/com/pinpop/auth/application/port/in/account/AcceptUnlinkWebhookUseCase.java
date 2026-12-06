package com.pinpop.auth.application.port.in.account;

import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;

/** Latency-bounded API fast path with a confirmed Rabbit fallback. */
@FunctionalInterface
public interface AcceptUnlinkWebhookUseCase {

	Receipt accept(CanonicalKakaoSubject subject, UnlinkReferrer referrer,
			long requestStartedNanos);

	record Receipt(boolean durable) {
	}
}
