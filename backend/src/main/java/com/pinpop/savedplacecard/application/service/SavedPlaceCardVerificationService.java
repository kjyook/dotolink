package com.pinpop.savedplacecard.application.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofCommand;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofResult;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofUseCase;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchCommand;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult.Reason;
import com.pinpop.savedplacecard.domain.CanonicalSavedPlaceDigests;
import com.pinpop.savedplacecard.domain.SavedPlaceCardBatch;

/** Opens the PP-147 proof and projects only values that belong in PP-148 persistence. */
public final class SavedPlaceCardVerificationService {

	private static final Pattern CANONICAL_UUID_V4 = Pattern.compile(
			"^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");

	private static final Pattern KAKAO_PLACE_ID = Pattern.compile("^[0-9]{1,32}$");

	private static final String RETENTION_CLASS =
			"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1";

	private final VerifyPlaceSaveProofUseCase proofVerifier;

	public SavedPlaceCardVerificationService(VerifyPlaceSaveProofUseCase proofVerifier) {
		this.proofVerifier = Objects.requireNonNull(proofVerifier, "proofVerifier");
	}

	public Verification verify(SavePlaceCardBatchCommand command) { return verify(command, false); }
    public Verification verify(SavePlaceCardBatchCommand command, boolean requireComposed) {
		if (!validRequest(command)) {
			return new Verification.Rejected(Reason.REQUEST_INVALID);
		}
		VerifyPlaceSaveProofResult proofResult;
		try {
			proofResult = this.proofVerifier.verify(new VerifyPlaceSaveProofCommand(
					command.saveProof(), command.selectedCandidateIds(), command.ownerId(), requireComposed));
		}
		catch (RuntimeException exception) {
			return new Verification.Rejected(Reason.UNAVAILABLE);
		}
		if (proofResult instanceof VerifyPlaceSaveProofResult.Rejected rejected) {
			return new Verification.Rejected(
					rejected.reason() == VerifyPlaceSaveProofResult.Reason.CAPABILITY_UNAVAILABLE
							? Reason.UNAVAILABLE : Reason.PROOF_INVALID);
		}
		if (!(proofResult instanceof VerifiedPlaceSaveHandoff handoff)) {
			return new Verification.Rejected(Reason.PROOF_INVALID);
		}
		if (requireComposed && handoff.proofVersion() != 4) return new Verification.Rejected(Reason.PROOF_INVALID);
		try {
			return new Verification.Verified(project(command, handoff), handoff.proofVersion() == 3 || handoff.asyncBinding() != null, handoff.proofVersion(), handoff.asyncBinding(), handoff.expiresAt());
		}
		catch (DuplicateProviderSelectionException exception) {
			return new Verification.Rejected(Reason.DUPLICATE_PROVIDER_SELECTION);
		}
		catch (IllegalArgumentException | ArithmeticException | DateTimeException exception) {
			return new Verification.Rejected(Reason.PROOF_INVALID);
		}
	}

	/** Validates the authenticated HTTP/application shape without opening the proof. */
	public boolean validRequest(SavePlaceCardBatchCommand command) {
		return validCommand(command);
	}

	private static SavedPlaceCardBatch project(
			SavePlaceCardBatchCommand command,
			VerifiedPlaceSaveHandoff handoff) {
		if (handoff.snapshotRevision() != 1
				|| handoff.providerSnapshotObservedAt() < 0
				|| handoff.selectedCandidates().size() != command.selectedCandidateIds().size()) {
			throw new IllegalArgumentException("invalid verified handoff shape");
		}
		Instant providerObservedAt = Instant.ofEpochSecond(
				handoff.providerSnapshotObservedAt());
		VerifiedPlaceSaveHandoff.Source trustedSource = handoff.source();
		validateRequired(trustedSource.normalizedUrl(), 1, 256);
		if (!"INSTAGRAM".equals(trustedSource.platform())
				|| !("POST".equals(trustedSource.resolvedContentType())
						|| "REEL".equals(trustedSource.resolvedContentType())
						|| "UNKNOWN".equals(trustedSource.resolvedContentType()))) {
			throw new IllegalArgumentException("invalid trusted source");
		}
		SavedPlaceCardBatch.Preview preview = projectPreview(
				trustedSource.previewObservation(), handoff.providerSnapshotObservedAt());
		SavedPlaceCardBatch.Source source = new SavedPlaceCardBatch.Source(
				trustedSource.normalizedUrl(), trustedSource.platform(),
				trustedSource.resolvedContentType(), preview);

		List<SavedPlaceCardBatch.Selection> selections = new ArrayList<>();
		SavedPlaceCardBatch.SourceContextReference sourceContextReference =
				projectSourceContextReference(handoff.sourceContextReference());
		Set<String> providerIdentities = new HashSet<>();
		for (int ordinal = 0; ordinal < handoff.selectedCandidates().size(); ordinal++) {
			VerifiedPlaceSaveHandoff.SelectedCandidate candidate =
					handoff.selectedCandidates().get(ordinal);
			if (!command.selectedCandidateIds().get(ordinal).equals(candidate.candidateId())) {
				throw new IllegalArgumentException("verified selection order changed");
			}
			if (!"KAKAO".equals(candidate.provider())
					|| !KAKAO_PLACE_ID.matcher(candidate.providerPlaceId()).matches()) {
				throw new IllegalArgumentException("invalid provider identity");
			}
			if (!providerIdentities.add(candidate.provider() + '\u0000'
					+ candidate.providerPlaceId())) {
				throw new DuplicateProviderSelectionException();
			}
			SavedPlaceCardBatch.Selection withoutDigest = projectSelection(
					ordinal, handoff, providerObservedAt, candidate, new byte[32]);
			byte[] digest = CanonicalSavedPlaceDigests.observation(withoutDigest);
			selections.add(projectSelection(
					ordinal, handoff, providerObservedAt, candidate, digest));
		}
		byte[] idempotencyDigest = CanonicalSavedPlaceDigests.idempotency(
				command.idempotencyKey());
		byte[] fingerprint = handoff.proofVersion() == 4
                ? CanonicalSavedPlaceDigests.batchFingerprintV4(source, selections)
                : sourceContextReference == null
				? CanonicalSavedPlaceDigests.batchFingerprint(source, selections)
				: CanonicalSavedPlaceDigests.batchFingerprintV2(
						source, selections, sourceContextReference);
		return new SavedPlaceCardBatch(
				command.ownerId(), source, selections, idempotencyDigest, fingerprint,
				sourceContextReference);
	}

	private static SavedPlaceCardBatch.SourceContextReference projectSourceContextReference(
			VerifiedPlaceSaveHandoff.SourceContextReference reference) {
		return reference == null ? null : new SavedPlaceCardBatch.SourceContextReference(
				reference.snapshotId(), reference.sourceContentSha256(),
				reference.extractionContractSha256(), reference.extractionOutputSha256());
	}

	private static SavedPlaceCardBatch.Preview projectPreview(
			VerifiedPlaceSaveHandoff.PreviewObservation preview,
			long providerObservedAt) {
		if (preview == null) {
			return null;
		}
		validateRequired(preview.url(), 1, 4096);
		if (preview.observedAt() < 0 || preview.observedAt() > providerObservedAt
				|| !RETENTION_CLASS.equals(preview.retentionClass())) {
			throw new IllegalArgumentException("invalid trusted preview");
		}
		return new SavedPlaceCardBatch.Preview(
				preview.url(), Instant.ofEpochSecond(preview.observedAt()),
				preview.observedAt(), preview.retentionClass());
	}

	private static SavedPlaceCardBatch.Selection projectSelection(
			int ordinal,
			VerifiedPlaceSaveHandoff handoff,
			Instant providerObservedAt,
			VerifiedPlaceSaveHandoff.SelectedCandidate candidate,
			byte[] digest) {
		validateRequired(candidate.placeName(), 1, 1024);
		validateOptional(candidate.categoryName(), 1024);
		validateOptional(candidate.categoryGroupCode(), 64);
		validateOptional(candidate.categoryGroupName(), 256);
		validateOptional(candidate.phone(), 256);
		validateOptional(candidate.addressName(), 1024);
		validateOptional(candidate.roadAddressName(), 1024);
		validateRequired(candidate.placeUrl(), 1, 256);
		if (candidate.sourceOrigin() == null || "AUTO_CONTEXT".equals(candidate.sourceOrigin())
                || "MANUAL_USER_SELECTED".equals(candidate.sourceOrigin()) && candidate.sourceContextReference() != null)
            validateRequired(candidate.captionPlaceName(), 1, 512);
		BigDecimal longitude = exactCoordinate(candidate.longitude(), -180, 180);
		BigDecimal latitude = exactCoordinate(candidate.latitude(), -90, 90);
		return new SavedPlaceCardBatch.Selection(
				ordinal, candidate.provider(), candidate.providerPlaceId(),
                candidate.providerObservedAt() == null ? providerObservedAt : Instant.ofEpochSecond(candidate.providerObservedAt()),
                candidate.providerObservedAt() == null ? handoff.providerSnapshotObservedAt() : candidate.providerObservedAt(),
				handoff.snapshotRevision(), candidate.placeName(), candidate.categoryName(),
				candidate.categoryGroupCode(), candidate.categoryGroupName(), candidate.phone(),
				candidate.addressName(), candidate.roadAddressName(), longitude, latitude,
				candidate.placeUrl(), candidate.captionPlaceName(), digest,
				handoff.proofVersion() == 4 ? candidate.placeContextId()
                        : handoff.sourceContextReference() == null ? null : candidate.placeContextId(),
                candidate.sourceOrigin(), projectSourceContextReference(candidate.sourceContextReference()));
	}

	private static boolean validCommand(SavePlaceCardBatchCommand command) {
		if (command == null || command.saveProof().isEmpty()
				|| command.saveProof().length() > 135_168
				|| !StandardCharsets.US_ASCII.newEncoder().canEncode(command.saveProof())
				|| command.selectedCandidateIds().isEmpty()
				|| command.selectedCandidateIds().size() > 10
				|| !CANONICAL_UUID_V4.matcher(command.idempotencyKey()).matches()) {
			return false;
		}
		Set<String> selected = new HashSet<>();
		for (String candidateId : command.selectedCandidateIds()) {
			if (candidateId == null || candidateId.isBlank() || !selected.add(candidateId)) {
				return false;
			}
		}
		try {
			UUID parsed = UUID.fromString(command.idempotencyKey());
			return parsed.version() == 4 && parsed.variant() == 2;
		}
		catch (IllegalArgumentException exception) {
			return false;
		}
	}

	private static BigDecimal exactCoordinate(BigDecimal value, int minimum, int maximum) {
		Objects.requireNonNull(value, "coordinate");
		BigDecimal exact = value.setScale(15, RoundingMode.UNNECESSARY);
		if (exact.compareTo(BigDecimal.valueOf(minimum)) < 0
				|| exact.compareTo(BigDecimal.valueOf(maximum)) > 0) {
			throw new IllegalArgumentException("coordinate out of range");
		}
		return exact;
	}

	private static void validateOptional(String value, int maximumBytes) {
		if (value != null) {
			validateRequired(value, 1, maximumBytes);
		}
	}

	private static void validateRequired(String value, int minimumBytes, int maximumBytes) {
		if (value == null || value.isBlank() || value.indexOf('\u0000') >= 0) {
			throw new IllegalArgumentException("invalid text");
		}
		int bytes = utf8Length(value);
		if (bytes < minimumBytes || bytes > maximumBytes) {
			throw new IllegalArgumentException("text byte length out of range");
		}
	}

	private static int utf8Length(String value) {
		try {
			ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.encode(CharBuffer.wrap(value));
			return encoded.remaining();
		}
		catch (CharacterCodingException exception) {
			throw new IllegalArgumentException("text is not well-formed Unicode", exception);
		}
	}

	public sealed interface Verification
			permits Verification.Verified, Verification.Rejected {

		record Verified(SavedPlaceCardBatch batch, boolean ownerBoundV3, int proofVersion, VerifiedPlaceSaveHandoff.AsyncBinding asyncBinding, long proofExpiresAt) implements Verification {
            public Verified(SavedPlaceCardBatch batch, boolean ownerBoundV3) {
                this(batch, ownerBoundV3, ownerBoundV3 ? 3 : 1, null, Long.MAX_VALUE);
            }
			public Verified(SavedPlaceCardBatch batch) {
				this(batch, false);
			}
			public Verified {
				Objects.requireNonNull(batch, "batch");
			}
		}

		record Rejected(Reason reason) implements Verification {
			public Rejected {
				Objects.requireNonNull(reason, "reason");
			}
		}
	}

	private static final class DuplicateProviderSelectionException
			extends IllegalArgumentException {
	}
}
