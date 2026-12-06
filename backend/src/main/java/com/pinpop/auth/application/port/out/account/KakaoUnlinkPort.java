package com.pinpop.auth.application.port.out.account;

import java.time.Duration;

import com.pinpop.auth.domain.model.CanonicalKakaoSubject;

/** Exact bounded Admin-key Kakao unlink call. */
@FunctionalInterface
public interface KakaoUnlinkPort {

	Duration MAX_TIMEOUT = Duration.ofSeconds(3);

	Result unlink(CanonicalKakaoSubject subject, Duration timeout);

	default Result unlink(CanonicalKakaoSubject subject) {
		return unlink(subject, MAX_TIMEOUT);
	}

	enum Result {
		COMPLETED,
		PROVIDER_UNAVAILABLE,
		PROVIDER_UNEXPECTED
	}
}
