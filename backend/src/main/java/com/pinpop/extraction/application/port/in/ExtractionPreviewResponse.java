package com.pinpop.extraction.application.port.in;

import java.util.EnumSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Typed HTTP 200 response of {@code POST /api/v1/extraction-previews}. The compact constructor
 * enforces the cross-stage legality of the approved contract, so an instance that exists is a
 * legal response: illegal stage tuples, evidence not bound to the caption, broken candidate ID
 * sequences and retryability drift are all unrepresentable.
 */
public record ExtractionPreviewResponse(
		String schemaVersion,
		String requestId,
		String processingPolicy,
		InputDescriptor input,
		AccessDescriptor access,
		SourceDocument document,
		AcquisitionOutcome acquisition,
		CleanupOutcome cleanup,
		ExtractionOutcome extraction,
		List<PlaceCandidate> places,
		List<String> warningCodes,
		boolean retryable) {

	private static final Set<AcquisitionStatus> CLEANUP_FREE_ACQUISITION_STATUSES =
			EnumSet.of(AcquisitionStatus.NOT_STARTED, AcquisitionStatus.DISABLED, AcquisitionStatus.BUSY);

	private static final Set<ExtractionStatus> GEMINI_CALLED_STATUSES = EnumSet.of(
			ExtractionStatus.SUCCEEDED, ExtractionStatus.PARTIAL, ExtractionStatus.NO_CANDIDATE,
			ExtractionStatus.SAFETY_BLOCKED, ExtractionStatus.INVALID_OUTPUT, ExtractionStatus.TIMED_OUT,
			ExtractionStatus.RATE_LIMITED, ExtractionStatus.FAILED);

	public ExtractionPreviewResponse {
		if (!PreviewContract.SCHEMA_VERSION.equals(schemaVersion)) {
			throw new IllegalArgumentException("schemaVersion must be " + PreviewContract.SCHEMA_VERSION);
		}
		if (requestId == null || !PreviewContract.REQUEST_ID_PATTERN.matcher(requestId).matches()) {
			throw new IllegalArgumentException("requestId must be opaque printable ASCII of 1..64 chars");
		}
		if (!PreviewContract.PROCESSING_POLICY.equals(processingPolicy)) {
			throw new IllegalArgumentException("processingPolicy must be " + PreviewContract.PROCESSING_POLICY);
		}
		if (input == null || access == null || acquisition == null || cleanup == null || extraction == null) {
			throw new IllegalArgumentException("input, access and all three stage outcomes must be present");
		}
		if (places == null) {
			throw new IllegalArgumentException("places must be present");
		}
		places = List.copyOf(places);
		warningCodes = PreviewContract.requireWarningCodes(warningCodes, "top-level warningCodes", Set.of());

		validateDocumentBinding(input, access, document, acquisition);
		validateStageTuple(document, acquisition, cleanup, extraction);
		validatePlaces(document, extraction, places);
		validateRetryable(acquisition, cleanup, extraction, retryable);
	}

	private static void validateDocumentBinding(
			InputDescriptor input, AccessDescriptor access, SourceDocument document, AcquisitionOutcome acquisition) {
		boolean bound = document != null;
		if (bound != (acquisition.status() == AcquisitionStatus.SUCCEEDED)) {
			throw new IllegalArgumentException("document must be present exactly when acquisition SUCCEEDED");
		}
		AccessDecision expectedAccess =
				bound ? AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW : AccessDecision.NOT_EVALUATED;
		if (access.decision() != expectedAccess) {
			throw new IllegalArgumentException(
					"access decision must be " + expectedAccess + " for this document binding");
		}
		if (acquisition.status() == AcquisitionStatus.UNSUPPORTED) {
			throw new IllegalArgumentException(
					"acquisition UNSUPPORTED is reserved and not emitted by apify-instagram-caption-v1");
		}
		if (bound) {
			if (!PreviewContract.ACQUISITION_PROFILE_VERSION.equals(
					document.provenance().profileVersion())) {
				throw new IllegalArgumentException(
						"extraction preview requires the caption-only v1 acquisition profile");
			}
			if (!document.sourceUrl().equals(input.normalizedUrl())) {
				throw new IllegalArgumentException("document sourceUrl must equal input normalizedUrl");
			}
			InstagramUrlValidation.Result result = InstagramUrlValidation.validate(input.normalizedUrl());
			if (!(result instanceof InstagramUrlValidation.Valid valid)
					|| !valid.url().shortcode().equals(document.shortcode())) {
				throw new IllegalArgumentException("document shortcode must equal the normalizedUrl shortcode");
			}
		}
		if (acquisition.warningCodes().contains(PreviewContract.WARNING_RESOLVED_TYPE_CONFLICT)
				&& (document == null || document.resolvedContentType() != ResolvedContentType.UNKNOWN)) {
			throw new IllegalArgumentException("RESOLVED_TYPE_CONFLICT requires a bound document with UNKNOWN type");
		}
	}

	private static void validateStageTuple(
			SourceDocument document, AcquisitionOutcome acquisition, CleanupOutcome cleanup, ExtractionOutcome extraction) {
		if (CLEANUP_FREE_ACQUISITION_STATUSES.contains(acquisition.status())
				&& cleanup.status() != CleanupStatus.NOT_APPLICABLE) {
			throw new IllegalArgumentException("cleanup must be NOT_APPLICABLE before any provider run exists");
		}
		if (cleanup.status() == CleanupStatus.FAILED && extraction.status() != ExtractionStatus.SKIPPED) {
			throw new IllegalArgumentException("cleanup FAILED requires extraction SKIPPED");
		}
		if (GEMINI_CALLED_STATUSES.contains(extraction.status())) {
			if (acquisition.status() != AcquisitionStatus.SUCCEEDED
					|| cleanup.status() != CleanupStatus.SUCCEEDED
					|| document == null
					|| document.caption().status() == CaptionStatus.OMITTED) {
				throw new IllegalArgumentException(
						"extraction " + extraction.status() + " requires successful acquisition, cleanup and a caption");
			}
		}
		switch (extraction.status()) {
			case DISABLED -> {
				if (acquisition.status() != AcquisitionStatus.NOT_STARTED
						|| cleanup.status() != CleanupStatus.NOT_APPLICABLE) {
					throw new IllegalArgumentException(
							"extraction DISABLED is a preflight tuple: acquisition NOT_STARTED, cleanup NOT_APPLICABLE");
				}
			}
			case NOT_STARTED -> {
				if (acquisition.status() == AcquisitionStatus.NOT_STARTED
						|| acquisition.status() == AcquisitionStatus.SUCCEEDED) {
					throw new IllegalArgumentException(
							"extraction NOT_STARTED requires a non-successful acquisition outcome");
				}
			}
			case SKIPPED -> {
				boolean cleanupFailed = cleanup.status() == CleanupStatus.FAILED;
				boolean captionMissing = acquisition.status() == AcquisitionStatus.SUCCEEDED
						&& cleanup.status() == CleanupStatus.SUCCEEDED
						&& document != null
						&& document.caption().status() == CaptionStatus.OMITTED;
				if (cleanupFailed && !cleanup.reasonCode().equals(extraction.reasonCode())) {
					throw new IllegalArgumentException("cleanup failure requires extraction to repeat its reasonCode");
				}
				if (captionMissing && !"CAPTION_NOT_FOUND".equals(extraction.reasonCode())) {
					throw new IllegalArgumentException("caption-missing extraction requires CAPTION_NOT_FOUND");
				}
				if (!cleanupFailed && !captionMissing) {
					throw new IllegalArgumentException(
							"extraction SKIPPED requires a failed cleanup or a caption-missing success");
				}
			}
			default -> {
			}
		}
	}

	private static void validatePlaces(
			SourceDocument document, ExtractionOutcome extraction, List<PlaceCandidate> places) {
		if (places.size() > PreviewContract.MAX_PLACE_CANDIDATES) {
			throw new IllegalArgumentException("places must contain at most " + PreviewContract.MAX_PLACE_CANDIDATES);
		}
		boolean extracted = extraction.status() == ExtractionStatus.SUCCEEDED
				|| extraction.status() == ExtractionStatus.PARTIAL;
		if (extracted == places.isEmpty()) {
			throw new IllegalArgumentException("places must be non-empty exactly for SUCCEEDED or PARTIAL extraction");
		}
		if (places.size() == PreviewContract.MAX_PLACE_CANDIDATES
				&& !extraction.warningCodes().contains(PreviewContract.WARNING_CANDIDATE_LIMIT_REACHED)) {
			throw new IllegalArgumentException("ten candidates require the CANDIDATE_LIMIT_REACHED warning");
		}
		if (extraction.warningCodes().contains(PreviewContract.WARNING_CANDIDATE_LIMIT_REACHED)
				&& !canCarryCandidateLimitWarning(extraction)) {
			throw new IllegalArgumentException(
					"CANDIDATE_LIMIT_REACHED requires a schema-valid ten-candidate model result");
		}
		for (int index = 0; index < places.size(); index++) {
			PlaceCandidate place = places.get(index);
			String expectedId = "p-" + (index + 1);
			if (!expectedId.equals(place.candidateId())) {
				throw new IllegalArgumentException("candidateId must follow post-validation array order: " + expectedId);
			}
			for (CandidateField field : place.fields()) {
				validateFieldEvidence(document, field);
				if (extraction.status() == ExtractionStatus.SUCCEEDED
						&& field.warningCodes().contains(PreviewContract.WARNING_EVIDENCE_MISMATCH)) {
					throw new IllegalArgumentException("SUCCEEDED extraction must not carry EVIDENCE_MISMATCH fields");
				}
			}
		}
	}

	private static boolean canCarryCandidateLimitWarning(ExtractionOutcome extraction) {
		return switch (extraction.status()) {
			case SUCCEEDED, PARTIAL, NO_CANDIDATE -> true;
			case INVALID_OUTPUT -> "EVIDENCE_MISMATCH".equals(extraction.reasonCode());
			default -> false;
		};
	}

	private static void validateFieldEvidence(SourceDocument document, CandidateField field) {
		Evidence evidence = field.evidence();
		if (evidence == null) {
			return;
		}
		String caption = document == null || document.caption().text() == null ? null : document.caption().text();
		if (caption == null) {
			throw new IllegalArgumentException("evidence requires a caption text to bind to");
		}
		OptionalInt lowestStart = EvidenceOffsets.lowestOccurrenceStart(caption, evidence.quote());
		if (lowestStart.isEmpty()) {
			throw new IllegalArgumentException("evidence quote must be an exact contiguous caption substring");
		}
		if (evidence.startCodePoint() != lowestStart.getAsInt()) {
			throw new IllegalArgumentException("evidence must bind the lowest code-point occurrence of its quote");
		}
		String slice = EvidenceOffsets.codePointSlice(caption, evidence.startCodePoint(), evidence.endCodePoint());
		if (!slice.equals(evidence.quote())) {
			throw new IllegalArgumentException("evidence offsets must slice the caption to the exact quote");
		}
	}

	private static void validateRetryable(
			AcquisitionOutcome acquisition, CleanupOutcome cleanup, ExtractionOutcome extraction, boolean retryable) {
		boolean expected = cleanup.status() == CleanupStatus.FAILED
				? false
				: acquisition.retryable() || cleanup.retryable() || extraction.retryable();
		if (retryable != expected) {
			throw new IllegalArgumentException("top-level retryable must be " + expected + " for these stage outcomes");
		}
	}
}
