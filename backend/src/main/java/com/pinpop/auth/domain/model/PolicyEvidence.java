package com.pinpop.auth.domain.model;

import java.time.Instant;

/** Exact local policy evidence, with an all-or-none Kakao Sync proof shape. */
public record PolicyEvidence(
		String termsVersion,
		String privacyVersion,
		PolicyAcceptanceSource source,
		String termsTag,
		String privacyTag,
		Instant termsAgreedAt,
		Instant privacyAgreedAt
) {

	public PolicyEvidence {
		if (!PolicyValueGrammar.isVersion(termsVersion)
				|| !PolicyValueGrammar.isVersion(privacyVersion) || source == null) {
			throw new IllegalArgumentException("policy versions and source are required");
		}
		int proofFields = (termsTag == null ? 0 : 1) + (privacyTag == null ? 0 : 1)
				+ (termsAgreedAt == null ? 0 : 1) + (privacyAgreedAt == null ? 0 : 1);
		if (source == PolicyAcceptanceSource.PINPOP_DIRECT && proofFields != 0) {
			throw new IllegalArgumentException("direct policy evidence cannot contain Kakao proof");
		}
		if (source == PolicyAcceptanceSource.KAKAO_SYNC
				&& (proofFields != 4 || !PolicyValueGrammar.isKakaoTag(termsTag)
						|| !PolicyValueGrammar.isKakaoTag(privacyTag)
						|| termsTag.equals(privacyTag))) {
			throw new IllegalArgumentException("Kakao Sync policy proof must be complete and distinct");
		}
	}

	public static PolicyEvidence direct(String termsVersion, String privacyVersion) {
		return new PolicyEvidence(termsVersion, privacyVersion, PolicyAcceptanceSource.PINPOP_DIRECT,
				null, null, null, null);
	}
}
