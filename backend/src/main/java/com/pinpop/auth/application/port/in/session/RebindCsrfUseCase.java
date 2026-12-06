package com.pinpop.auth.application.port.in.session;

import java.time.Instant;

/** Rotates only a live Web session's CSRF binding without consuming its refresh credential. */
@FunctionalInterface
public interface RebindCsrfUseCase {

	CsrfGrant rebind(String refreshToken);

	record CsrfGrant(String csrfToken, Instant databaseNow,
			Instant sessionAbsoluteExpiresAt) {
		public CsrfGrant {
			if (csrfToken == null || databaseNow == null || sessionAbsoluteExpiresAt == null
					|| sessionAbsoluteExpiresAt.isBefore(databaseNow)) {
				throw new IllegalArgumentException("CSRF grant is incomplete");
			}
		}
	}
}
