package com.pinpop.auth.application.port.in.session;

import java.time.Instant;

/** One-use refresh rotation with a channel-specific raw credential transport. */
public interface RefreshSessionUseCase {

	RefreshGrant refresh(RefreshCommand command);

	record RefreshCommand(Channel channel, String refreshToken, String requestId,
			String csrfValue) {
		public RefreshCommand {
			if (channel == null || refreshToken == null || requestId == null) {
				throw new IllegalArgumentException("refresh command is incomplete");
			}
			if ((channel == Channel.WEB) != (csrfValue != null)) {
				throw new IllegalArgumentException("refresh CSRF has an invalid channel shape");
			}
		}
	}

	record RefreshGrant(Channel channel, Instant databaseNow,
			String accessToken, Instant accessExpiresAt,
			String refreshToken, Instant refreshIdleExpiresAt, Instant sessionAbsoluteExpiresAt,
			boolean policyAcceptanceRequired, boolean replayed) {
		public RefreshGrant {
			if (channel == null || databaseNow == null
					|| accessToken == null || accessExpiresAt == null
					|| refreshToken == null || refreshIdleExpiresAt == null
					|| sessionAbsoluteExpiresAt == null
					|| accessExpiresAt.isBefore(databaseNow)
					|| sessionAbsoluteExpiresAt.isBefore(databaseNow)) {
				throw new IllegalArgumentException("refresh grant is incomplete");
			}
		}
	}

	enum Channel { WEB, NATIVE }
}
