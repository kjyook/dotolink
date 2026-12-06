package com.pinpop.auth.application.port.in.login;

import java.time.Instant;

import com.pinpop.auth.application.port.in.session.SessionCookieProjectionUseCase.Projection;

public interface SignupContinuationUseCase {

	CurrentState current(String webCredential);

	CompletionResult complete(CompletionCommand command);

	void cancel(CancelCommand command);

	record CompletionCommand(Channel channel, String credential, String verifier,
			PolicyAcceptance policyAcceptance, boolean replay) {
		public CompletionCommand {
			if (channel == null || credential == null
					|| channel == Channel.WEB && verifier != null
					|| channel == Channel.NATIVE && verifier == null
					|| replay && (channel != Channel.WEB || policyAcceptance != null)
					|| !replay && policyAcceptance == null) {
				throw new IllegalArgumentException("continuation completion shape is invalid");
			}
		}
	}

	record CancelCommand(Channel channel, String credential, String verifier) {
		public CancelCommand {
			if (channel == null || credential == null
					|| channel == Channel.WEB && verifier != null
					|| channel == Channel.NATIVE && verifier == null) {
				throw new IllegalArgumentException("continuation cancel shape is invalid");
			}
		}
	}

	record PolicyAcceptance(String termsVersion, String privacyVersion, boolean accepted) {
	}

	record CompletionResult(Channel channel, Projection webProjection,
			NativeTokens nativeTokens, boolean replayed) {
		public CompletionResult {
			if (channel == null || (channel == Channel.WEB) != (webProjection != null)
					|| (channel == Channel.NATIVE) != (nativeTokens != null)) {
				throw new IllegalArgumentException("completion result has invalid channel shape");
			}
		}
	}

	sealed interface CurrentState permits PendingPolicy, CompletionReplayable {
	}

	record PendingPolicy(String termsVersion, String privacyVersion, Instant expiresAt)
			implements CurrentState {
	}

	record CompletionReplayable(Instant replayExpiresAt) implements CurrentState {
	}

	record NativeTokens(String accessToken, Instant accessExpiresAt,
			String refreshToken, Instant refreshIdleExpiresAt,
			Instant sessionAbsoluteExpiresAt) {
	}

	enum Channel { WEB, NATIVE }
}
