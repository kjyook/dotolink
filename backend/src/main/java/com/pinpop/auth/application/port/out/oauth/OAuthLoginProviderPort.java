package com.pinpop.auth.application.port.out.oauth;

import java.time.Duration;
import java.time.Instant;

import com.pinpop.auth.domain.model.AuthChannel;

/** Provider-neutral interactive authorization-code capability. */
public interface OAuthLoginProviderPort {

	String authorizationUrl(AuthorizationRequest request);

	default String authorizationUrl(AuthChannel channel, AuthorizationRequest request) {
		return authorizationUrl(request);
	}

	ProviderInteraction exchangeAndReadProfile(String authorizationCode,
			String pkceVerifier, Duration budget);

	default ProviderInteraction exchangeAndReadProfile(AuthChannel channel,
			String authorizationCode, String pkceVerifier, Duration budget) {
		return exchangeAndReadProfile(authorizationCode, pkceVerifier, budget);
	}

    /** Native proof is transient and independently checked against the configured Kakao app. */
    default ProviderInteraction verifyNativeAccessToken(String accessToken, Duration budget) {
        throw new NativeCredentialInvalid();
    }

    final class NativeCredentialInvalid extends RuntimeException {
        public NativeCredentialInvalid() { super("Kakao native credential invalid"); }
    }

	record AuthorizationRequest(String state, String pkceChallenge,
			PolicyDescriptor policyDescriptor) {
		public AuthorizationRequest {
			if (state == null || pkceChallenge == null || policyDescriptor == null) {
				throw new IllegalArgumentException("authorization request is incomplete");
			}
		}

		@Override
		public String toString() {
			return "AuthorizationRequest[redacted]";
		}
	}

	record PolicyDescriptor(String termsVersion, String privacyVersion,
			String termsTag, String privacyTag) {
		public boolean present() {
			return termsVersion != null;
		}

		@Override
		public String toString() {
			return "PolicyDescriptor[redacted]";
		}
	}

	record ProviderSubject(String value) {
		public ProviderSubject {
			if (value == null || value.isEmpty()) {
				throw new IllegalArgumentException("provider subject is incomplete");
			}
		}

		@Override
		public String toString() {
			return "ProviderSubject[redacted]";
		}
	}

	record ProviderProfile(ProviderSubject subject, String email, String nickname) {
		public ProviderProfile {
			if (subject == null || email == null || nickname == null) {
				throw new IllegalArgumentException("provider profile is incomplete");
			}
		}

		@Override
		public String toString() {
			return "ProviderProfile[redacted]";
		}
	}

	record PolicyRequest(ProviderSubject subject, String termsTag,
			String privacyTag, Duration budget) {
		public PolicyRequest {
			if (subject == null || termsTag == null || privacyTag == null || budget == null
					|| budget.isZero() || budget.isNegative()) {
				throw new IllegalArgumentException("provider policy request is incomplete");
			}
		}

		@Override
		public String toString() {
			return "PolicyRequest[redacted]";
		}
	}

	record PolicyResult(PolicyOutcome outcome, Instant termsAgreedAt,
			Instant privacyAgreedAt) {
		public PolicyResult {
			if (outcome == null || (outcome == PolicyOutcome.EXACT_PROOF)
					!= (termsAgreedAt != null && privacyAgreedAt != null)) {
				throw new IllegalArgumentException("provider policy result has invalid shape");
			}
		}

		public static PolicyResult noProof(PolicyOutcome outcome) {
			if (outcome == PolicyOutcome.EXACT_PROOF) {
				throw new IllegalArgumentException("exact proof requires timestamps");
			}
			return new PolicyResult(outcome, null, null);
		}

		@Override
		public String toString() {
			return "PolicyResult[outcome=" + this.outcome + ", proof=<redacted>]";
		}
	}

	enum PolicyOutcome {
		EXACT_PROOF,
		NO_PROOF,
		UNAVAILABLE,
		UNSAFE_PROTOCOL
	}

	interface ProviderInteraction extends AutoCloseable {
		ProviderProfile profile();

		Duration advisoryBudget();

		PolicyResult readCurrentPolicy(PolicyRequest request);

		@Override
		void close();
	}

	final class ProviderFailure extends RuntimeException {
		private final FailureStage stage;

		private final FailureKind kind;

		public ProviderFailure(FailureStage stage, FailureKind kind) {
			super(stage.name() + ":" + kind.name());
			this.stage = stage;
			this.kind = kind;
		}

		public FailureStage stage() {
			return this.stage;
		}

		public FailureKind kind() {
			return this.kind;
		}
	}

	enum FailureStage {
		TOKEN,
		PROFILE,
		POLICY
	}

	enum FailureKind {
		UNAVAILABLE,
		UNSAFE_PROTOCOL
	}
}
