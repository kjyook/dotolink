package com.pinpop.auth.domain.session;

import java.time.Instant;

/** Secret internal response material retained only inside the bounded retry envelope. */
public record SessionBundle(Channel channel, String accessToken, Instant accessExpiresAt,
		String refreshToken, Instant refreshIdleExpiresAt, Instant sessionAbsoluteExpiresAt,
		boolean policyAcceptanceRequired) {

	public SessionBundle {
		if (channel == null || accessToken == null || accessExpiresAt == null
				|| refreshToken == null || refreshIdleExpiresAt == null
				|| sessionAbsoluteExpiresAt == null) {
			throw new IllegalArgumentException("session bundle is incomplete");
		}
	}

	public enum Channel { WEB, NATIVE }
}
