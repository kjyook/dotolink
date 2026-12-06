package com.pinpop.auth.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class PolicyEvidenceTest {

	private static final Instant AGREED_AT = Instant.parse("2026-08-18T00:00:00Z");

	@Test
	void directEvidenceContainsNoProviderProof() {
		PolicyEvidence evidence = PolicyEvidence.direct("terms-v1", "privacy-v1");

		assertThat(evidence.source()).isEqualTo(PolicyAcceptanceSource.PINPOP_DIRECT);
		assertThat(evidence.termsTag()).isNull();
		assertThat(evidence.privacyTag()).isNull();
	}

	@Test
	void kakaoSyncEvidenceRequiresFourCompleteDistinctProofFields() {
		PolicyEvidence evidence = new PolicyEvidence("terms-v1", "privacy-v1",
				PolicyAcceptanceSource.KAKAO_SYNC, "terms-tag", "privacy-tag",
				AGREED_AT, AGREED_AT.plusSeconds(1));

		assertThat(evidence.source()).isEqualTo(PolicyAcceptanceSource.KAKAO_SYNC);
		assertThatThrownBy(() -> new PolicyEvidence("terms-v1", "privacy-v1",
				PolicyAcceptanceSource.KAKAO_SYNC, "same", "same", AGREED_AT, AGREED_AT))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new PolicyEvidence("terms-v1", "privacy-v1",
				PolicyAcceptanceSource.KAKAO_SYNC, "terms-tag", null, AGREED_AT, AGREED_AT))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new PolicyEvidence("terms-v1", "privacy-v1",
				PolicyAcceptanceSource.PINPOP_DIRECT, "terms-tag", "privacy-tag",
				AGREED_AT, AGREED_AT))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new PolicyEvidence("terms v1", "privacy-v1",
				PolicyAcceptanceSource.PINPOP_DIRECT, null, null, null, null))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new PolicyEvidence("terms-v1", "privacy-v1",
				PolicyAcceptanceSource.KAKAO_SYNC, "terms.tag", "privacy-tag",
				AGREED_AT, AGREED_AT))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new PolicyEvidence("t".repeat(65), "privacy-v1",
				PolicyAcceptanceSource.PINPOP_DIRECT, null, null, null, null))
			.isInstanceOf(IllegalArgumentException.class);
	}
}
