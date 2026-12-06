package com.pinpop.auth.application.port.in.login;

import java.time.Instant;

import com.pinpop.auth.application.port.in.session.IssueSessionUseCase.SessionGrant;
import com.pinpop.auth.application.port.in.HttpOutcome;

public interface CompleteLoginCallbackUseCase {

	Channel channelForState(String state);

	CallbackResult complete(CallbackCommand command);

	record CallbackCommand(String state, String code, String providerError,
			String webLoginBinding) {
		public CallbackCommand {
			if (state == null || (code == null) == (providerError == null)) {
				throw new IllegalArgumentException("callback must carry code xor error");
			}
		}

		@Override
		public String toString() {
			return "CallbackCommand[redacted]";
		}
	}

	record CallbackResult(Channel channel, LoginReturnTarget returnTarget, Outcome outcome,
			SessionGrant sessionGrant, String ticket, Instant ticketExpiresAt, HttpOutcome.Result httpOutcome) implements HttpOutcome {
        public CallbackResult(Channel channel, LoginReturnTarget returnTarget, Outcome outcome,
                SessionGrant sessionGrant, String ticket, Instant ticketExpiresAt) {
            this(channel, returnTarget, outcome, sessionGrant, ticket, ticketExpiresAt, outcome == null ? HttpOutcome.Result.BAD : switch (outcome) {
                case SESSION, MEMBERSHIP_TICKET, SIGNUP_POLICY_REQUIRED -> HttpOutcome.Result.GOOD;
                case CANCELLED, DELETION_PENDING -> HttpOutcome.Result.EXCLUDED;
                case RETRYABLE_ERROR, TERMINAL_ERROR -> HttpOutcome.Result.BAD;
            });
        }
        public CallbackResult withHttpOutcome(HttpOutcome.Result result) {
            return new CallbackResult(channel, returnTarget, outcome, sessionGrant, ticket, ticketExpiresAt, result);
        }
		public CallbackResult {
			if (channel == null || returnTarget == null || outcome == null || httpOutcome == null) {
				throw new IllegalArgumentException("callback result is incomplete");
			}
			boolean session = outcome == Outcome.SESSION;
			boolean handoff = outcome == Outcome.MEMBERSHIP_TICKET
					|| outcome == Outcome.SIGNUP_POLICY_REQUIRED;
			if (session != (sessionGrant != null)
					|| handoff != (ticket != null && ticketExpiresAt != null)
					|| !handoff && (ticket != null || ticketExpiresAt != null)) {
				throw new IllegalArgumentException("callback result has invalid outcome shape");
			}
		}

		@Override
		public String toString() {
			return "CallbackResult[channel=" + this.channel + ", returnTarget="
					+ this.returnTarget + ", outcome=" + this.outcome + ", sensitive=<redacted>]";
		}
	}

	enum Channel { WEB, NATIVE }

	enum Outcome {
		SESSION,
		MEMBERSHIP_TICKET,
		SIGNUP_POLICY_REQUIRED,
		DELETION_PENDING,
		CANCELLED,
		RETRYABLE_ERROR,
		TERMINAL_ERROR
	}
}
