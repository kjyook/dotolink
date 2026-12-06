package com.pinpop.auth.application.port.in.session;

import java.time.Instant;
import java.util.UUID;

/** PP-127 calls this boundary after its member/policy transaction has selected a channel. */
public interface IssueSessionUseCase {

	SessionGrant issue(IssueSessionCommand command);

	/** Issues from an already captured transaction-authoritative PostgreSQL clock. */
	SessionGrant issueAt(IssueSessionCommand command, Instant databaseNow);

	record IssueSessionCommand(UUID userId, Channel channel, boolean policyAcceptanceRequired) {
		public IssueSessionCommand {
			if (userId == null || channel == null) {
				throw new IllegalArgumentException("session issue command is incomplete");
			}
		}
	}

	record SessionGrant(Channel channel, Instant databaseNow,
			String accessToken, Instant accessExpiresAt,
			String refreshToken, Instant refreshIdleExpiresAt, Instant sessionAbsoluteExpiresAt,
			String csrfToken, boolean policyAcceptanceRequired) {
		public SessionGrant {
			if (channel == null || databaseNow == null
					|| accessToken == null || accessExpiresAt == null
					|| refreshToken == null || refreshIdleExpiresAt == null
					|| sessionAbsoluteExpiresAt == null
					|| accessExpiresAt.isBefore(databaseNow)
					|| sessionAbsoluteExpiresAt.isBefore(databaseNow)
					|| (channel == Channel.WEB) != (csrfToken != null)) {
				throw new IllegalArgumentException("session grant has an invalid channel shape");
			}
		}

		@Override
		public String toString() {
			return "SessionGrant[channel=" + this.channel
					+ ", credentials=redacted]";
		}
	}

	enum Channel { WEB, NATIVE }
}
