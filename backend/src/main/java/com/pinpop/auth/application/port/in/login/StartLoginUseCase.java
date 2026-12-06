package com.pinpop.auth.application.port.in.login;

import java.time.Instant;

public interface StartLoginUseCase {

	LoginAttemptCreated start(StartLoginCommand command);

	record StartLoginCommand(Channel channel, LoginReturnTarget returnTarget,
			String csrfRateValue, String nativeTicketChallenge) {
		public StartLoginCommand {
			if (channel == null || returnTarget == null
					|| channel == Channel.WEB && (csrfRateValue == null
							|| nativeTicketChallenge != null)
					|| channel == Channel.NATIVE && (csrfRateValue != null
							|| nativeTicketChallenge == null)) {
				throw new IllegalArgumentException("login command has invalid channel shape");
			}
		}

		@Override
		public String toString() {
			return "StartLoginCommand[channel=" + this.channel
					+ ", returnTarget=" + this.returnTarget
					+ ", credentials=redacted]";
		}
	}

	record LoginAttemptCreated(String authorizationUrl, Instant expiresAt,
			String webLoginBinding) {
		public LoginAttemptCreated {
			if (authorizationUrl == null || expiresAt == null) {
				throw new IllegalArgumentException("login attempt result is incomplete");
			}
		}

		@Override
		public String toString() {
			return "LoginAttemptCreated[authorizationUrl=redacted, expiresAt="
					+ this.expiresAt + ", webLoginBinding=redacted]";
		}
	}

	enum Channel { WEB, NATIVE }
}
