package com.pinpop.savedplacecard.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofResult;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchCommand;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult.Reason;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService.Verification;
import com.pinpop.savedplacecard.domain.SavedPlaceCardBatch;

import org.junit.jupiter.api.Test;

class SavedPlaceCardVerificationServiceTest {

	private static final UUID OWNER = UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	private static final String IDEMPOTENCY_KEY =
			"12890f2e-b844-4e9f-a4d2-2f9a1a79c03b";

	@Test
	void projectsOnlyTrustedPersistenceValuesAndDoesNotInventANullPreviewState() {
		SavedPlaceCardVerificationService service = service(handoff(
				null, List.of(candidate("kc-1-1", "987654321", "핀팝 카페"))));

		Verification result = service.verify(command(List.of("kc-1-1")));

		assertThat(result).isInstanceOf(Verification.Verified.class);
		SavedPlaceCardBatch batch = ((Verification.Verified) result).batch();
		assertThat(batch.ownerId()).isEqualTo(OWNER);
		assertThat(batch.source().preview()).isNull();
		assertThat(batch.selections()).hasSize(1);
		assertThat(batch.selections().getFirst().providerPlaceId()).isEqualTo("987654321");
		assertThat(batch.selections().getFirst().providerObservedAtEpochSecond())
				.isEqualTo(1_700_000_000L);
		assertThat(batch.selections().getFirst().handoffSnapshotRevision()).isEqualTo(1);
		assertThat(batch.toString()).doesNotContain(
				"proof", "request-1", "place-context-1", "kc-1-1", "987654321");
		assertThat(SavedPlaceCardBatch.class.getRecordComponents())
				.extracting(component -> component.getName())
				.doesNotContain("proof", "requestId", "candidateId", "placeContextId");
	}

	@Test
	void v2HandoffProjectsOnlySnapshotAndPlaceReferencesAndUsesFingerprintV2() {
		VerifiedPlaceSaveHandoff.SelectedCandidate candidate =
				new VerifiedPlaceSaveHandoff.SelectedCandidate(
						"pc-1", "오브젝트 성수", "pc-1:kakao:987654321", "KAKAO",
						"987654321", "오브젝트 성수", "Cafe", "CE7", "Cafe", null,
						"Seoul 1", "Road 1", new BigDecimal("127.000000000000000"),
						new BigDecimal("37.500000000000000"),
						"https://place.map.kakao.com/987654321", 1, "VERIFIED");
		VerifiedPlaceSaveHandoff.SourceContextReference reference =
				new VerifiedPlaceSaveHandoff.SourceContextReference(
						UUID.fromString("00000000-0000-4000-8000-000000000172"),
						new byte[32], filled(1), filled(2));
		VerifiedPlaceSaveHandoff handoff = new VerifiedPlaceSaveHandoff(
				"request-1", 1_700_000_000L, 1_700_000_900L, 1_700_000_000L, 1,
				new VerifiedPlaceSaveHandoff.Source(
						"https://www.instagram.com/p/ABC123/", "INSTAGRAM", "POST", null),
				List.of(candidate), reference);

		Verification result = service(handoff).verify(
				command(List.of("pc-1:kakao:987654321")));

		assertThat(result).isInstanceOf(Verification.Verified.class);
		SavedPlaceCardBatch batch = ((Verification.Verified) result).batch();
		assertThat(batch.sourceContextReference().snapshotId()).isEqualTo(reference.snapshotId());
		assertThat(batch.selections().getFirst().placeContextId()).isEqualTo("pc-1");
		assertThat(batch.requestFingerprint()).containsExactly(
				com.pinpop.savedplacecard.domain.CanonicalSavedPlaceDigests.batchFingerprintV2(
						batch.source(), batch.selections(), batch.sourceContextReference()));
	}

	@Test
	void rejectsDuplicateProviderIdentityBeforePersistence() {
		SavedPlaceCardVerificationService service = service(handoff(null, List.of(
				candidate("kc-1-1", "12345", "First"),
				candidate("kc-2-1", "12345", "Second"))));

		Verification result = service.verify(command(List.of("kc-1-1", "kc-2-1")));

		assertThat(result).isEqualTo(
				new Verification.Rejected(Reason.DUPLICATE_PROVIDER_SELECTION));
	}

	@Test
	void annotationAccepts512Utf8BytesAndRejects513OrNullCodePoint() {
		String exactly512Bytes = "가".repeat(170) + "ab";
		String exactly513Bytes = "가".repeat(171);

		assertThat(service(handoff(null, List.of(
				candidate("kc-1-1", "12345", exactly512Bytes))))
				.verify(command(List.of("kc-1-1"))))
				.isInstanceOf(Verification.Verified.class);
		assertThat(service(handoff(null, List.of(
				candidate("kc-1-1", "12345", exactly513Bytes))))
				.verify(command(List.of("kc-1-1"))))
				.isEqualTo(new Verification.Rejected(Reason.PROOF_INVALID));
		assertThat(service(handoff(null, List.of(
				candidate("kc-1-1", "12345", "caption\u0000value"))))
				.verify(command(List.of("kc-1-1"))))
				.isEqualTo(new Verification.Rejected(Reason.PROOF_INVALID));
	}

	@Test
	void presentPreviewMustRemainAllOrNoneAndNoLaterThanTheProviderObservation() {
		VerifiedPlaceSaveHandoff.PreviewObservation valid =
				new VerifiedPlaceSaveHandoff.PreviewObservation(
						"https://fixture.cdninstagram.com/preview.jpg", 1_700_000_000L,
						"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");
		VerifiedPlaceSaveHandoff.PreviewObservation later =
				new VerifiedPlaceSaveHandoff.PreviewObservation(
						"https://fixture.cdninstagram.com/preview.jpg", 1_700_000_001L,
						"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");

		Verification accepted = service(handoff(
				valid, List.of(candidate("kc-1-1", "12345", "Caption"))))
				.verify(command(List.of("kc-1-1")));
		Verification rejected = service(handoff(
				later, List.of(candidate("kc-1-1", "12345", "Caption"))))
				.verify(command(List.of("kc-1-1")));

		assertThat(accepted).isInstanceOf(Verification.Verified.class);
		assertThat(((Verification.Verified) accepted).batch().source().preview()
				.observedAtEpochSecond()).isEqualTo(1_700_000_000L);
		assertThat(rejected).isEqualTo(new Verification.Rejected(Reason.PROOF_INVALID));
	}

	@Test
	void rechecksStableUrlInvariantsWithoutNormalizingTheTrustedValues() {
		VerifiedPlaceSaveHandoff.PreviewObservation validPreview =
				new VerifiedPlaceSaveHandoff.PreviewObservation(
						"https://fixture.cdninstagram.com/preview.jpg?token=opaque",
						1_700_000_000L, "PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");
		Verification valid = service(handoff(
				validPreview, List.of(candidate("kc-1-1", "12345", "Caption"))))
				.verify(command(List.of("kc-1-1")));

		assertThat(valid).isInstanceOf(Verification.Verified.class);
		assertThat(((Verification.Verified) valid).batch().source().preview().url())
				.isEqualTo(validPreview.url());
		assertThat(service(handoffWithSource(
				"https://www.instagram.com/p/ABC123/?query=forbidden", null,
				List.of(candidate("kc-1-1", "12345", "Caption"))))
				.verify(command(List.of("kc-1-1"))))
				.isEqualTo(new Verification.Rejected(Reason.PROOF_INVALID));
		assertThat(service(handoff(
				new VerifiedPlaceSaveHandoff.PreviewObservation(
						"https://example.test/preview.jpg", 1_700_000_000L,
						"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1"),
				List.of(candidate("kc-1-1", "12345", "Caption"))))
				.verify(command(List.of("kc-1-1"))))
				.isEqualTo(new Verification.Rejected(Reason.PROOF_INVALID));
		assertThat(service(handoff(null, List.of(candidate(
				"kc-1-1", "KAKAO", "12345", "PinPop Cafe", "Caption",
				new BigDecimal("127.000000000000000"),
				new BigDecimal("37.500000000000000"),
				"https://place.map.kakao.com/54321"))))
				.verify(command(List.of("kc-1-1"))))
				.isEqualTo(new Verification.Rejected(Reason.PROOF_INVALID));
	}

	@Test
	void invalidClientEnvelopeDoesNotInvokeTheProofVerifier() {
		AtomicInteger calls = new AtomicInteger();
		SavedPlaceCardVerificationService service = new SavedPlaceCardVerificationService(command -> {
			calls.incrementAndGet();
			return new VerifyPlaceSaveProofResult.Rejected(
					VerifyPlaceSaveProofResult.Reason.INVALID_FORMAT);
		});

		Verification result = service.verify(new SavePlaceCardBatchCommand(
				OWNER, "proof", List.of("kc-1-1"), IDEMPOTENCY_KEY.toUpperCase()));

		assertThat(result).isEqualTo(new Verification.Rejected(Reason.REQUEST_INVALID));
		assertThat(calls).hasValue(0);
	}

	@Test
	void proofRejectionAndVerifierFailureStaySanitizedAtTheApplicationBoundary() {
		SavedPlaceCardVerificationService expired = new SavedPlaceCardVerificationService(
				command -> new VerifyPlaceSaveProofResult.Rejected(
						VerifyPlaceSaveProofResult.Reason.EXPIRED));
		SavedPlaceCardVerificationService unavailable = new SavedPlaceCardVerificationService(
				command -> new VerifyPlaceSaveProofResult.Rejected(
						VerifyPlaceSaveProofResult.Reason.CAPABILITY_UNAVAILABLE));
		SavedPlaceCardVerificationService failed = new SavedPlaceCardVerificationService(
				command -> {
					throw new IllegalStateException("private verifier detail");
				});

		assertThat(expired.verify(command(List.of("kc-1-1"))))
				.isEqualTo(new Verification.Rejected(Reason.PROOF_INVALID));
		assertThat(unavailable.verify(command(List.of("kc-1-1"))))
				.isEqualTo(new Verification.Rejected(Reason.UNAVAILABLE));
		assertThat(failed.verify(command(List.of("kc-1-1"))))
				.isEqualTo(new Verification.Rejected(Reason.UNAVAILABLE));
	}

	@Test
	void rejectsTrustedValuesThatCannotFitTheDurableContractBeforeSql() {
		VerifiedPlaceSaveHandoff.SelectedCandidate valid =
				candidate("kc-1-1", "987654321", "Caption");
		VerifiedPlaceSaveHandoff.SelectedCandidate wrongProvider = candidate(
				"kc-1-1", "OTHER", "987654321", "PinPop Cafe", "Caption",
				new BigDecimal("127.000000000000000"),
				new BigDecimal("37.500000000000000"));
		VerifiedPlaceSaveHandoff.SelectedCandidate oversizedName = candidate(
				"kc-1-1", "KAKAO", "987654321", "x".repeat(1025), "Caption",
				new BigDecimal("127.000000000000000"),
				new BigDecimal("37.500000000000000"));
		VerifiedPlaceSaveHandoff.SelectedCandidate inexactCoordinate = candidate(
				"kc-1-1", "KAKAO", "987654321", "PinPop Cafe", "Caption",
				new BigDecimal("127.0000000000000001"),
				new BigDecimal("37.500000000000000"));
		VerifiedPlaceSaveHandoff.SelectedCandidate malformedUnicode = candidate(
				"kc-1-1", "KAKAO", "987654321", "PinPop Cafe", "\uD800",
				new BigDecimal("127.000000000000000"),
				new BigDecimal("37.500000000000000"));

		assertThat(service(handoff(-1, 1, null, List.of(valid)))
				.verify(command(List.of("kc-1-1"))))
				.isEqualTo(new Verification.Rejected(Reason.PROOF_INVALID));
		assertThat(service(handoff(1_700_000_000L, 2, null, List.of(valid)))
				.verify(command(List.of("kc-1-1"))))
				.isEqualTo(new Verification.Rejected(Reason.PROOF_INVALID));
		for (VerifiedPlaceSaveHandoff.SelectedCandidate candidate : List.of(
				wrongProvider, oversizedName, inexactCoordinate, malformedUnicode)) {
			assertThat(service(handoff(null, List.of(candidate)))
					.verify(command(List.of("kc-1-1"))))
					.isEqualTo(new Verification.Rejected(Reason.PROOF_INVALID));
		}
		assertThat(service(handoff(null, List.of(valid)))
				.verify(command(List.of("different-id"))))
				.isEqualTo(new Verification.Rejected(Reason.PROOF_INVALID));
	}

	private static SavedPlaceCardVerificationService service(
			VerifiedPlaceSaveHandoff handoff) {
		return new SavedPlaceCardVerificationService(command -> handoff);
	}

	private static SavePlaceCardBatchCommand command(List<String> selectedIds) {
		return new SavePlaceCardBatchCommand(OWNER, "proof", selectedIds, IDEMPOTENCY_KEY);
	}

	private static VerifiedPlaceSaveHandoff handoff(
			VerifiedPlaceSaveHandoff.PreviewObservation preview,
			List<VerifiedPlaceSaveHandoff.SelectedCandidate> candidates) {
		return handoff(1_700_000_000L, 1, preview, candidates);
	}

	private static VerifiedPlaceSaveHandoff handoff(
			long providerObservedAt,
			int snapshotRevision,
			VerifiedPlaceSaveHandoff.PreviewObservation preview,
			List<VerifiedPlaceSaveHandoff.SelectedCandidate> candidates) {
		return handoffWithSource(
				"https://www.instagram.com/p/ABC123/", providerObservedAt,
				snapshotRevision, preview, candidates);
	}

	private static VerifiedPlaceSaveHandoff handoffWithSource(
			String sourceUrl,
			VerifiedPlaceSaveHandoff.PreviewObservation preview,
			List<VerifiedPlaceSaveHandoff.SelectedCandidate> candidates) {
		return handoffWithSource(sourceUrl, 1_700_000_000L, 1, preview, candidates);
	}

	private static VerifiedPlaceSaveHandoff handoffWithSource(
			String sourceUrl,
			long providerObservedAt,
			int snapshotRevision,
			VerifiedPlaceSaveHandoff.PreviewObservation preview,
			List<VerifiedPlaceSaveHandoff.SelectedCandidate> candidates) {
		return new VerifiedPlaceSaveHandoff(
				"request-1", 1_700_000_000L, 1_700_000_900L,
				providerObservedAt, snapshotRevision,
				new VerifiedPlaceSaveHandoff.Source(
						sourceUrl, "INSTAGRAM", "POST", preview),
				candidates);
	}

	private static VerifiedPlaceSaveHandoff.SelectedCandidate candidate(
			String candidateId, String providerPlaceId, String captionPlaceName) {
		return candidate(
				candidateId, "KAKAO", providerPlaceId, "PinPop Cafe", captionPlaceName,
				new BigDecimal("127.000000000000000"),
				new BigDecimal("37.500000000000000"));
	}

	private static VerifiedPlaceSaveHandoff.SelectedCandidate candidate(
			String candidateId,
			String provider,
			String providerPlaceId,
			String placeName,
			String captionPlaceName,
			BigDecimal longitude,
			BigDecimal latitude) {
		return candidate(
				candidateId, provider, providerPlaceId, placeName, captionPlaceName,
				longitude, latitude, "https://place.map.kakao.com/" + providerPlaceId);
	}

	private static VerifiedPlaceSaveHandoff.SelectedCandidate candidate(
			String candidateId,
			String provider,
			String providerPlaceId,
			String placeName,
			String captionPlaceName,
			BigDecimal longitude,
			BigDecimal latitude,
			String placeUrl) {
		return new VerifiedPlaceSaveHandoff.SelectedCandidate(
				"place-context-1-" + candidateId, captionPlaceName, candidateId,
				provider, providerPlaceId, placeName, "Cafe", "CE7", "Cafe",
				null, "Seoul 1", "Road 1", longitude, latitude,
				placeUrl, 1, "VERIFIED");
	}

	private static byte[] filled(int value) {
		byte[] bytes = new byte[32];
		java.util.Arrays.fill(bytes, (byte) value);
		return bytes;
	}
}
