package com.pinpop.extractionjob.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class ExtractionCryptographicContractTest {

	private static final byte[] KEY = "0123456789abcdef0123456789abcdef"
			.getBytes(StandardCharsets.US_ASCII);
	private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000001");
	private static final UUID JOB = UUID.fromString("00000000-0000-4000-8000-000000000002");
	private static final UUID REQUEST = UUID.fromString("00000000-0000-4000-8000-000000000003");
	private static final UUID DEVICE = UUID.fromString("00000000-0000-4000-8000-000000000004");
	private static final UUID SNAPSHOT = UUID.fromString("00000000-0000-4000-8000-000000000005");

	@Test
	void callerAndEffectiveDigestsSeparateSubmittedAndFrozenInputs() {
		var callerOne = new ExtractionJobRequestDigests.CallerInput(OWNER, REQUEST,
				ExtractionJobOperation.HOST_CREATE, null,
				" https://www.instagram.com/p/ABCde/?utm_source=x ", DEVICE, null, null);
		var callerTwo = new ExtractionJobRequestDigests.CallerInput(OWNER, REQUEST,
				ExtractionJobOperation.HOST_CREATE, null,
				"https://www.instagram.com/p/ABCde/", DEVICE, null, null);
		var effectiveOne = new ExtractionJobRequestDigests.EffectiveInput(OWNER, REQUEST,
				ExtractionJobOperation.HOST_CREATE, null,
				"https://www.instagram.com/p/ABCde/", DEVICE, 1L, null, null);
		var effectiveTwo = new ExtractionJobRequestDigests.EffectiveInput(OWNER, REQUEST,
				ExtractionJobOperation.HOST_CREATE, null,
				"https://www.instagram.com/p/ABCde/", DEVICE, 2L, null, null);

		assertThat(ExtractionJobRequestDigests.caller(KEY, callerOne))
				.isNotEqualTo(ExtractionJobRequestDigests.caller(KEY, callerTwo));
		assertThat(ExtractionJobRequestDigests.effective(KEY, effectiveOne))
				.isNotEqualTo(ExtractionJobRequestDigests.effective(KEY, effectiveTwo));
		assertThat(ExtractionJobRequestDigests.caller(KEY, callerOne)).hasSize(32);
	}

	@Test
	void everyEncryptedPurposeIsBoundToItsIdentityAndRevisionTuple() {
		byte[] digest = ExtractionPurposeDigests.hmac(KEY, "result", "value");

		assertThat(ExtractionEnvelopeAad.jobUrl(OWNER, JOB,
				ExtractionJobOperation.HOST_CREATE, REQUEST))
				.isNotEqualTo(ExtractionEnvelopeAad.jobUrl(OWNER, JOB,
						ExtractionJobOperation.EXTENSION_CREATE, REQUEST));
		assertThat(ExtractionEnvelopeAad.result(OWNER, JOB, 1, digest, SNAPSHOT))
				.isNotEqualTo(ExtractionEnvelopeAad.result(OWNER, JOB, 2, digest, SNAPSHOT));
		assertThat(ExtractionEnvelopeAad.pushResume(OWNER, REQUEST, JOB, 1, DEVICE, 1))
				.isNotEqualTo(ExtractionEnvelopeAad.pushResume(OWNER, REQUEST, JOB, 1, DEVICE, 2));
		assertThatThrownBy(() -> ExtractionEnvelopeAad.result(
				OWNER, JOB, 1, new byte[31], SNAPSHOT))
				.isInstanceOf(IllegalArgumentException.class);
	}

    @Test
    void tiktokResultAuthDataBindsItsSourceWithoutChangingInstagramBytes() {
        byte[] digest = ExtractionPurposeDigests.hmac(KEY, "result", "fixture");
        byte[] instagram = ExtractionEnvelopeAad.naverResult(OWNER, JOB, 1, digest, null, REQUEST);
        assertThat(ExtractionEnvelopeAad.naverResult(OWNER, JOB, 1, digest, null, REQUEST, "INSTAGRAM"))
                .isEqualTo(instagram);
        byte[] tiktok = ExtractionEnvelopeAad.naverResult(OWNER, JOB, 1, digest, null, REQUEST, "TIKTOK");
        assertThat(tiktok).isNotEqualTo(instagram);
        assertThat(tiktok).isNotEqualTo(ExtractionEnvelopeAad.naverResult(OWNER, JOB, 2, digest, null, REQUEST, "TIKTOK"));
        assertThatThrownBy(() -> ExtractionEnvelopeAad.naverResult(OWNER, JOB, 1, digest, SNAPSHOT, REQUEST, "TIKTOK"))
                .isInstanceOf(IllegalArgumentException.class);
    }

	@Test
	void purposeHmacKeepsNullSlotsDistinctFromEmptySlots() {
		assertThat(ExtractionPurposeDigests.hmac(KEY, "purpose", "a", null, "b"))
				.isNotEqualTo(ExtractionPurposeDigests.hmac(KEY, "purpose", "a", "", "b"));
	}
}
