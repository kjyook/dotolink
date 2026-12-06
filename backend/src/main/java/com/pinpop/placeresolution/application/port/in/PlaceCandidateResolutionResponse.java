package com.pinpop.placeresolution.application.port.in;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Exact application model of {@code instagram-place-candidate-resolution.v2}.
 *
 * <p>The later HTTP work only serializes this model. Cross-stage, candidate and URL invariants
 * are enforced here so an inbound adapter cannot accidentally publish an illegal tuple.
 */
public record PlaceCandidateResolutionResponse(
		String schemaVersion,
		String requestId,
		String processingPolicy,
		Input input,
		Access access,
		SourceDocument document,
		StageOutcome<AcquisitionStatus> acquisition,
		StageOutcome<CleanupStatus> cleanup,
		StageOutcome<ContextExtractionStatus> contextExtraction,
		CollectionContext collectionContext,
		List<PlaceContextResolution> places,
		String saveProof,
		ResolutionStatus status,
		ResolutionReasonCode reasonCode,
		List<ResolutionWarningCode> warningCodes,
		boolean retryable) {

	private static final Set<ContextExtractionStatus> CONTEXT_CARRYING = EnumSet.of(
			ContextExtractionStatus.SUCCEEDED,
			ContextExtractionStatus.PARTIAL,
			ContextExtractionStatus.NO_CANDIDATE);

	private static final Set<ContextExtractionStatus> CONTEXT_PROVIDER_CALLED = EnumSet.of(
			ContextExtractionStatus.SUCCEEDED,
			ContextExtractionStatus.PARTIAL,
			ContextExtractionStatus.NO_CANDIDATE,
			ContextExtractionStatus.SAFETY_BLOCKED,
			ContextExtractionStatus.INVALID_OUTPUT,
			ContextExtractionStatus.TIMED_OUT,
			ContextExtractionStatus.RATE_LIMITED,
			ContextExtractionStatus.FAILED);

	private static final Set<String> ACQUISITION_DISABLED_REASONS = Set.of(
			"FEATURE_DISABLED",
			"PROVIDER_DISABLED",
			"MISSING_CONFIGURATION",
			"PROVIDER_CONFIGURATION_INVALID",
			"APIFY_BUILD_UNAVAILABLE",
			"APIFY_COST_LIMIT_UNAVAILABLE");

	private static final Set<String> ACQUISITION_FAILED_REASONS = Set.of(
			"UPSTREAM_UNAVAILABLE",
			"APIFY_RUN_ID_UNKNOWN",
			"APIFY_RESULT_SHAPE_INVALID",
			"APIFY_RUN_FAILED",
			"APIFY_COST_LIMIT_UNAVAILABLE",
			"APIFY_BUILD_UNAVAILABLE",
			"PROVIDER_RESPONSE_TOO_LARGE",
			"INTERNAL_ERROR",
			"APIFY_BUILD_MISMATCH",
			"APIFY_RESULT_EMPTY",
			"APIFY_RESULT_FANOUT",
			"SOURCE_TARGET_MISMATCH");

	private static final Set<String> CONTEXT_PARTIAL_REASONS = Set.of(
			"EVIDENCE_MISMATCH",
			"DUPLICATE_PLACE_CONTEXT",
			"DECLARED_COUNT_CONFLICT",
			"DECLARED_COUNT_SHORTFALL");

	private static final Set<String> CONTEXT_INVALID_REASONS = Set.of(
			"EVIDENCE_MISMATCH",
			"GEMINI_OUTPUT_LIMIT",
			"GEMINI_INVALID_JSON",
			"GEMINI_SCHEMA_MISMATCH",
			"GEMINI_UNEXPECTED_RESPONSE",
			"PROVIDER_RESPONSE_TOO_LARGE");

	public PlaceCandidateResolutionResponse {
		places = List.copyOf(Objects.requireNonNull(places, "places"));
		warningCodes = PlaceResolutionContract.requireOrderedUnique(
				warningCodes, "root warningCodes");
		validateContract(schemaVersion, requestId, processingPolicy, input, access, document,
				acquisition, cleanup, contextExtraction, collectionContext, places, saveProof,
				status, reasonCode, warningCodes, retryable, false);
	}

	/** V3 changes only Caption evidence policy; every inherited invariant still runs. */
	static void validateForV3(
			String schemaVersion, String requestId, String processingPolicy,
			Input input, Access access, SourceDocument document,
			StageOutcome<AcquisitionStatus> acquisition,
			StageOutcome<CleanupStatus> cleanup,
			StageOutcome<ContextExtractionStatus> contextExtraction,
			CollectionContext collectionContext, List<PlaceContextResolution> places,
			String saveProof, ResolutionStatus status, ResolutionReasonCode reasonCode,
			List<ResolutionWarningCode> warningCodes, boolean retryable) {
		validateContract(schemaVersion, requestId, processingPolicy, input, access, document,
				acquisition, cleanup, contextExtraction, collectionContext, places, saveProof,
				status, reasonCode, warningCodes, retryable, true);
	}

	private static void validateContract(
			String schemaVersion, String requestId, String processingPolicy,
			Input input, Access access, SourceDocument document,
			StageOutcome<AcquisitionStatus> acquisition,
			StageOutcome<CleanupStatus> cleanup,
			StageOutcome<ContextExtractionStatus> contextExtraction,
			CollectionContext collectionContext, List<PlaceContextResolution> places,
			String saveProof, ResolutionStatus status, ResolutionReasonCode reasonCode,
			List<ResolutionWarningCode> warningCodes, boolean retryable, boolean assignedEvidence) {
		if (!PlaceResolutionContract.SCHEMA_VERSION.equals(schemaVersion)) {
			throw new IllegalArgumentException("unexpected place-resolution schemaVersion");
		}
		if (requestId == null
				|| !PlaceResolutionContract.REQUEST_ID_PATTERN.matcher(requestId).matches()) {
			throw new IllegalArgumentException(
					"requestId must be 1..64 printable ASCII characters");
		}
		if (!PlaceResolutionContract.PROCESSING_POLICY.equals(processingPolicy)) {
			throw new IllegalArgumentException("unexpected processingPolicy");
		}
		Objects.requireNonNull(input, "input");
		Objects.requireNonNull(access, "access");
		Objects.requireNonNull(acquisition, "acquisition");
		Objects.requireNonNull(cleanup, "cleanup");
		Objects.requireNonNull(contextExtraction, "contextExtraction");
		Objects.requireNonNull(status, "status");
		places = List.copyOf(Objects.requireNonNull(places, "places"));
		warningCodes = PlaceResolutionContract.requireOrderedUnique(
				warningCodes, "root warningCodes");
		validateWarningOrder(warningCodes);
		validateRootOutcome(status, reasonCode, retryable);
		validateDocumentTuple(input, access, document, acquisition, cleanup);
		validateStageTuple(document, acquisition, cleanup, contextExtraction);
		validateContextTuple(document, contextExtraction, collectionContext, places, assignedEvidence);
		validatePlaces(places);
		validateRootStageProjection(
				document, acquisition, cleanup, contextExtraction,
				status, reasonCode, retryable);
		validateAggregateRoot(
				contextExtraction, collectionContext, places,
				status, reasonCode, retryable);
		validateRootPlaceProjection(status, reasonCode, retryable, places);
		validateWarnings(document, contextExtraction, places, warningCodes);
		validateSaveProofTuple(status, places, saveProof, warningCodes);
	}

	@Override
	public String toString() {
		return "PlaceCandidateResolutionResponse[schemaVersion=" + this.schemaVersion
				+ ", requestId=" + this.requestId
				+ ", processingPolicy=" + this.processingPolicy
				+ ", input=<redacted>, document=" + (this.document == null ? "null" : "<redacted>")
				+ ", acquisition=" + this.acquisition.status()
				+ ", cleanup=" + this.cleanup.status()
				+ ", contextExtraction=" + this.contextExtraction.status()
				+ ", places=<redacted count=" + this.places.size() + ">"
				+ ", saveProof=" + (this.saveProof == null ? "null" : "<redacted>")
				+ ", status=" + this.status + ", reasonCode=" + this.reasonCode
				+ ", warningCodes=" + this.warningCodes + ", retryable=" + this.retryable + "]";
	}

	private static void validateRootOutcome(
			ResolutionStatus status,
			ResolutionReasonCode reasonCode,
			boolean retryable) {
		switch (status) {
			case READY -> requireRoot(status, reasonCode, retryable, null, false);
			case PARTIAL -> {
				if (reasonCode != ResolutionReasonCode.DECLARED_COUNT_CONFLICT
						&& reasonCode != ResolutionReasonCode.DECLARED_COUNT_SHORTFALL
						&& reasonCode != ResolutionReasonCode.MIXED_PLACE_RESULTS) {
					throw new IllegalArgumentException("PARTIAL requires a completeness/mixed reason");
				}
			}
			case SOURCE_INCOMPLETE -> requireOneOf(status, reasonCode, false, retryable,
					ResolutionReasonCode.CAPTION_NOT_FOUND,
					ResolutionReasonCode.PLACE_NAMES_MISSING,
					ResolutionReasonCode.QUERY_TOO_LONG);
			case NO_CANDIDATE -> requireOneOf(status, reasonCode, false, retryable,
					ResolutionReasonCode.NO_PLACE_EVIDENCE,
					ResolutionReasonCode.NO_MATCHING_CANDIDATE);
			case DISABLED -> requireOneOf(status, reasonCode, false, retryable,
					ResolutionReasonCode.FEATURE_DISABLED,
					ResolutionReasonCode.PROVIDER_DISABLED,
					ResolutionReasonCode.PROVIDER_CONFIGURATION_INVALID);
			case BUSY -> requireRoot(
					status, reasonCode, retryable,
					ResolutionReasonCode.CONCURRENCY_LIMITED, true);
			case SAFETY_BLOCKED -> requireRoot(
					status, reasonCode, retryable,
					ResolutionReasonCode.GEMINI_SAFETY_BLOCKED, false);
			case INVALID_OUTPUT -> requireOneOf(status, reasonCode, false, retryable,
					ResolutionReasonCode.EVIDENCE_MISMATCH,
					ResolutionReasonCode.GEMINI_OUTPUT_LIMIT,
					ResolutionReasonCode.GEMINI_INVALID_JSON,
					ResolutionReasonCode.GEMINI_SCHEMA_MISMATCH,
					ResolutionReasonCode.GEMINI_UNEXPECTED_RESPONSE,
					ResolutionReasonCode.PROVIDER_RESPONSE_TOO_LARGE);
			case TIMED_OUT -> requireOneOf(status, reasonCode, true, retryable,
					ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED,
					ResolutionReasonCode.APIFY_RUN_TIMED_OUT,
					ResolutionReasonCode.GEMINI_TIMED_OUT,
					ResolutionReasonCode.KAKAO_TIMED_OUT);
			case RATE_LIMITED -> requireOneOf(status, reasonCode, true, retryable,
					ResolutionReasonCode.APIFY_RATE_LIMITED,
					ResolutionReasonCode.GEMINI_RATE_LIMITED,
					ResolutionReasonCode.KAKAO_RATE_LIMITED);
			case FAILED -> {
				if (reasonCode != ResolutionReasonCode.ACQUISITION_FAILED
						&& reasonCode != ResolutionReasonCode.UPSTREAM_UNAVAILABLE
						&& reasonCode != ResolutionReasonCode.GEMINI_UNEXPECTED_RESPONSE
						&& reasonCode != ResolutionReasonCode.KAKAO_FAILED
						&& reasonCode != ResolutionReasonCode.PROVIDER_CLEANUP_FAILED
						&& reasonCode != ResolutionReasonCode.PROVIDER_CLEANUP_UNCONFIRMED) {
					throw new IllegalArgumentException("FAILED requires a supported terminal reason");
				}
				if ((reasonCode == ResolutionReasonCode.UPSTREAM_UNAVAILABLE && !retryable)
						|| (reasonCode == ResolutionReasonCode.GEMINI_UNEXPECTED_RESPONSE && retryable)
						|| ((reasonCode == ResolutionReasonCode.PROVIDER_CLEANUP_FAILED
								|| reasonCode == ResolutionReasonCode.PROVIDER_CLEANUP_UNCONFIRMED)
								&& retryable)) {
					throw new IllegalArgumentException("FAILED retryability disagrees with its reason");
				}
			}
		}
	}

	private static void validateDocumentTuple(
			Input input,
			Access access,
			SourceDocument document,
			StageOutcome<AcquisitionStatus> acquisition,
			StageOutcome<CleanupStatus> cleanup) {
		boolean acquired = acquisition.status() == AcquisitionStatus.SUCCEEDED;
		if (acquired != (document != null)) {
			throw new IllegalArgumentException(
					"document must exist exactly when acquisition succeeds");
		}
		if (acquired) {
			if (access.decision() != AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW
					|| !document.sourceUrl().equals(input.normalizedUrl())) {
				throw new IllegalArgumentException(
						"acquired document must preserve the normalized input and public access");
			}
		}
		else if (access.decision() != AccessDecision.NOT_EVALUATED) {
			throw new IllegalArgumentException("an absent document requires NOT_EVALUATED access");
		}
		if ((acquisition.status() == AcquisitionStatus.NOT_STARTED
				|| acquisition.status() == AcquisitionStatus.DISABLED
				|| acquisition.status() == AcquisitionStatus.BUSY)
				&& cleanup.status() != CleanupStatus.NOT_APPLICABLE) {
			throw new IllegalArgumentException(
					"cleanup must be NOT_APPLICABLE before a provider run exists");
		}
		if (acquisition.status() == AcquisitionStatus.SUCCEEDED
				&& cleanup.status() == CleanupStatus.NOT_APPLICABLE) {
			throw new IllegalArgumentException(
					"successful acquisition requires an attempted cleanup outcome");
		}
		if (acquisition.warningCodes().contains("RESOLVED_TYPE_CONFLICT")
				&& (document == null
						|| document.resolvedContentType() != ResolvedContentType.UNKNOWN)) {
			throw new IllegalArgumentException(
					"RESOLVED_TYPE_CONFLICT requires a bound UNKNOWN document");
		}
	}

	private static void validateStageTuple(
			SourceDocument document,
			StageOutcome<AcquisitionStatus> acquisition,
			StageOutcome<CleanupStatus> cleanup,
			StageOutcome<ContextExtractionStatus> context) {
		if (acquisition.status() == AcquisitionStatus.SUCCEEDED
				&& cleanup.status() == CleanupStatus.FAILED) {
			if (context.status() != ContextExtractionStatus.SKIPPED
					|| !Objects.equals(cleanup.reasonCode(), context.reasonCode())) {
				throw new IllegalArgumentException(
						"cleanup failure after acquisition success requires context SKIPPED with the same reason");
			}
		}
		if (CONTEXT_PROVIDER_CALLED.contains(context.status())) {
			if (acquisition.status() != AcquisitionStatus.SUCCEEDED
					|| cleanup.status() != CleanupStatus.SUCCEEDED
					|| document == null
					|| document.caption().status() == CaptionStatus.OMITTED) {
				throw new IllegalArgumentException(
						"provider-called context requires successful acquisition, cleanup and caption");
			}
		}
		if (context.status() == ContextExtractionStatus.DISABLED
				&& (acquisition.status() != AcquisitionStatus.NOT_STARTED
						|| cleanup.status() != CleanupStatus.NOT_APPLICABLE
						|| document != null)) {
			throw new IllegalArgumentException(
					"context DISABLED is a provider-readiness preflight tuple");
		}
		if (context.status() == ContextExtractionStatus.SKIPPED) {
			boolean cleanupFailed = acquisition.status() == AcquisitionStatus.SUCCEEDED
					&& cleanup.status() == CleanupStatus.FAILED
					&& Objects.equals(cleanup.reasonCode(), context.reasonCode());
			boolean captionMissing = acquisition.status() == AcquisitionStatus.SUCCEEDED
					&& cleanup.status() == CleanupStatus.SUCCEEDED
					&& document != null
					&& document.caption().status() == CaptionStatus.OMITTED
					&& "CAPTION_NOT_FOUND".equals(context.reasonCode());
			if (!cleanupFailed && !captionMissing) {
				throw new IllegalArgumentException(
						"context SKIPPED requires cleanup failure or an omitted caption");
			}
		}
	}

	private static void validateRootStageProjection(
			SourceDocument document,
			StageOutcome<AcquisitionStatus> acquisition,
			StageOutcome<CleanupStatus> cleanup,
			StageOutcome<ContextExtractionStatus> context,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
		if (acquisition.status() != AcquisitionStatus.SUCCEEDED) {
			switch (acquisition.status()) {
				case NOT_STARTED -> {
					if (context.status() == ContextExtractionStatus.DISABLED) {
						ResolutionReasonCode expected = "GEMINI_DISABLED".equals(context.reasonCode())
								? ResolutionReasonCode.PROVIDER_DISABLED
								: ResolutionReasonCode.PROVIDER_CONFIGURATION_INVALID;
						requireRoot(status, reason, retryable, expected, false);
					}
					else if (status != ResolutionStatus.DISABLED
							&& !(status == ResolutionStatus.BUSY
									&& reason == ResolutionReasonCode.CONCURRENCY_LIMITED
									&& retryable)
							&& !(status == ResolutionStatus.TIMED_OUT
									&& reason == ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED
									&& retryable)) {
						throw new IllegalArgumentException(
								"an unstarted acquisition requires local preflight disablement or request deadline");
					}
				}
				case DISABLED -> requireOneOf(
						status, reason, false, retryable,
						ResolutionReasonCode.PROVIDER_DISABLED,
						ResolutionReasonCode.PROVIDER_CONFIGURATION_INVALID);
				case BUSY -> requireRoot(
						status, reason, retryable,
						ResolutionReasonCode.CONCURRENCY_LIMITED, true);
				case TIMED_OUT -> requireRoot(
						status, reason, retryable,
						ResolutionReasonCode.APIFY_RUN_TIMED_OUT, true);
				case RATE_LIMITED -> requireRoot(
						status, reason, retryable,
						ResolutionReasonCode.APIFY_RATE_LIMITED, true);
				case FAILED -> requireRoot(
						status, reason, retryable,
						ResolutionReasonCode.ACQUISITION_FAILED,
						acquisition.retryable());
				case UNSUPPORTED -> throw new IllegalArgumentException(
						"UNSUPPORTED acquisition is reserved");
				case SUCCEEDED -> throw new IllegalStateException("unreachable");
			}
			return;
		}
		if (cleanup.status() == CleanupStatus.FAILED) {
			requireRoot(
					status, reason, retryable,
					ResolutionReasonCode.valueOf(cleanup.reasonCode()), false);
			return;
		}
		if (document != null && document.caption().status() == CaptionStatus.OMITTED) {
			requireRoot(
					status, reason, retryable,
					ResolutionReasonCode.CAPTION_NOT_FOUND, false);
			return;
		}
		if (context.status() == ContextExtractionStatus.NOT_STARTED) {
			requireRoot(
					status, reason, retryable,
					ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED, true);
			return;
		}
		if (!CONTEXT_CARRYING.contains(context.status())) {
			ResolutionStatus expectedStatus = ResolutionStatus.valueOf(context.status().name());
			ResolutionReasonCode expectedReason = ResolutionReasonCode.valueOf(context.reasonCode());
			requireRoot(status, reason, retryable, expectedReason, context.retryable());
			if (status != expectedStatus) {
				throw new IllegalArgumentException("root status must mirror terminal context status");
			}
		}
	}

	private static void validateContextTuple(
			SourceDocument document,
			StageOutcome<ContextExtractionStatus> contextExtraction,
			CollectionContext collectionContext,
			List<PlaceContextResolution> places, boolean assignedEvidence) {
		boolean carriesContext = CONTEXT_CARRYING.contains(contextExtraction.status());
		if (carriesContext != (collectionContext != null)) {
			throw new IllegalArgumentException(
					"collectionContext must exist exactly after schema-valid context extraction");
		}
		boolean carriesPlaces = contextExtraction.status() == ContextExtractionStatus.SUCCEEDED
				|| contextExtraction.status() == ContextExtractionStatus.PARTIAL;
		if (carriesPlaces == places.isEmpty()) {
			throw new IllegalArgumentException(
					"places must be non-empty exactly for SUCCEEDED or PARTIAL context extraction");
		}
		if (carriesContext) {
			if (document == null || document.caption().text() == null) {
				throw new IllegalArgumentException("context evidence requires an acquired caption");
			}
			if (assignedEvidence) {
				SourceOwnedEvidenceV3.validate(document.caption().text(), collectionContext, places);
			}
			else {
				validateContextEvidence(document.caption().text(), collectionContext, places);
			}
		}
	}

	private static void validateContextEvidence(
			String caption,
			CollectionContext collection,
			List<PlaceContextResolution> places) {
		validateGlobalField(caption, collection.regionText());
		validateGlobalEvidence(caption, collection.declaredPlaceCount().evidence());
		validateGlobalEvidence(caption, collection.multiPlaceIntent().evidence());
		for (int index = 0; index < places.size(); index++) {
			PlaceContextResolution place = places.get(index);
			validateGlobalField(caption, place.placeName());
			int ownStart = place.placeName().evidence().startCodePoint();
			int ownEnd = place.placeName().evidence().endCodePoint();
			int beforeStart = index == 0
					? 0 : places.get(index - 1).placeName().evidence().endCodePoint();
			int afterEnd = index + 1 == places.size()
					? caption.codePointCount(0, caption.length())
					: places.get(index + 1).placeName().evidence().startCodePoint();
			validateLocalField(caption, place.regionHint(), beforeStart, ownStart);
			validateLocalField(caption, place.branchHint(), ownEnd, afterEnd);
			validateLocalField(caption, place.addressHint(), ownEnd, afterEnd);
			validateLocalField(caption, place.contextHint(), ownEnd, afterEnd);
		}
	}

	private static void validateGlobalField(String caption, NullableStringField field) {
		validateGlobalEvidence(caption, field.evidence());
	}

	private static void validateGlobalEvidence(String caption, Evidence evidence) {
		if (evidence == null) {
			return;
		}
		int first = firstOccurrence(caption, evidence.quote(), 0,
				caption.codePointCount(0, caption.length()));
		if (first != evidence.startCodePoint()) {
			throw new IllegalArgumentException("evidence must bind its first caption occurrence");
		}
		validateEvidenceSlice(caption, evidence);
	}

	private static void validateLocalField(
			String caption,
			NullableStringField field,
			int allowedStart,
			int allowedEnd) {
		if (field.evidence() == null) {
			return;
		}
		Evidence evidence = field.evidence();
		if (evidence.startCodePoint() < allowedStart || evidence.endCodePoint() > allowedEnd
				|| firstOccurrence(caption, evidence.quote(), allowedStart, allowedEnd)
						!= evidence.startCodePoint()) {
			throw new IllegalArgumentException(
					"place-local evidence must bind the first occurrence in its directional span");
		}
		validateEvidenceSlice(caption, evidence);
	}

	private static int firstOccurrence(
			String caption,
			String quote,
			int startCodePoint,
			int endCodePoint) {
		int start = caption.offsetByCodePoints(0, startCodePoint);
		int end = caption.offsetByCodePoints(0, endCodePoint);
		int found = caption.indexOf(quote, start);
		if (found < 0 || found + quote.length() > end) {
			return -1;
		}
		return caption.codePointCount(0, found);
	}

	private static void validateEvidenceSlice(String caption, Evidence evidence) {
		int start = caption.offsetByCodePoints(0, evidence.startCodePoint());
		int end = caption.offsetByCodePoints(start,
				evidence.endCodePoint() - evidence.startCodePoint());
		if (!caption.substring(start, end).equals(evidence.quote())) {
			throw new IllegalArgumentException("evidence offsets must slice the exact quote");
		}
	}

	private static void validatePlaces(List<PlaceContextResolution> places) {
		if (places.size() > PlaceResolutionContract.MAX_PLACE_CONTEXTS) {
			throw new IllegalArgumentException("places must contain at most ten contexts");
		}
		for (int index = 0; index < places.size(); index++) {
			PlaceContextResolution place = places.get(index);
			String expectedId = "pc-" + (index + 1);
			if (!expectedId.equals(place.placeContextId())) {
				throw new IllegalArgumentException(
						"placeContextId must preserve validated source order: " + expectedId);
			}
			for (PlaceCandidate candidate : place.lookup().candidates()) {
				String expectedCandidateId = "kc-" + (index + 1) + "-" + candidate.providerRank();
				if (!expectedCandidateId.equals(candidate.candidateId())) {
					throw new IllegalArgumentException(
							"candidateId must preserve place ordinal and provider rank");
				}
			}
		}
	}

	private static void validateRootPlaceProjection(
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable,
			List<PlaceContextResolution> places) {
		int retained = places.stream().mapToInt(place -> place.lookup().retainedCount()).sum();
		if (status == ResolutionStatus.READY
				&& (places.isEmpty() || places.stream().anyMatch(
						place -> place.lookup().retainedCount() == 0))) {
			throw new IllegalArgumentException("READY requires candidates for every place");
		}
		if ((status == ResolutionStatus.NO_CANDIDATE
				|| status == ResolutionStatus.SOURCE_INCOMPLETE) && retained != 0) {
			throw new IllegalArgumentException(status + " must not retain candidates");
		}
		boolean anyRetryableLookup = places.stream()
				.anyMatch(place -> place.lookup().retryable());
		if (status == ResolutionStatus.PARTIAL && retryable != anyRetryableLookup) {
			throw new IllegalArgumentException(
					"PARTIAL retryable must equal any per-place retryable lookup");
		}
		if (status == ResolutionStatus.FAILED
				&& reason == ResolutionReasonCode.KAKAO_FAILED) {
			List<PlaceLookupResult> eligible = places.stream()
					.map(PlaceContextResolution::lookup)
					.filter(lookup -> lookup.status() != PlaceLookupStatus.SOURCE_INCOMPLETE)
					.toList();
			if (eligible.isEmpty()
					|| eligible.stream().anyMatch(lookup -> lookup.status() != PlaceLookupStatus.FAILED)
					|| retryable != eligible.stream().allMatch(PlaceLookupResult::retryable)) {
				throw new IllegalArgumentException(
						"KAKAO_FAILED requires only failed eligible lookups and exact retryability");
			}
		}
		boolean mixedWithCandidate = retained > 0 && places.stream()
				.anyMatch(place -> place.lookup().retainedCount() == 0);
		boolean requestDeadlineException = status == ResolutionStatus.TIMED_OUT
				&& reason == ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED;
		if (mixedWithCandidate && status != ResolutionStatus.PARTIAL && !requestDeadlineException) {
			throw new IllegalArgumentException(
					"candidate/provider-terminal mixtures require PARTIAL outside request deadline projection");
		}
	}

	private static void validateAggregateRoot(
			StageOutcome<ContextExtractionStatus> context,
			CollectionContext collection,
			List<PlaceContextResolution> places,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
		if (!CONTEXT_CARRYING.contains(context.status())) {
			return;
		}
		if (status == ResolutionStatus.TIMED_OUT
				&& reason == ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED
				&& retryable) {
			return;
		}
		RootProjection expected;
		Integer declared = collection.declaredPlaceCount().value();
		int actual = places.size();
		if (!places.isEmpty()) {
			ResolutionReasonCode declaredReason = declared == null || declared == actual
					? null
					: declared < actual
							? ResolutionReasonCode.DECLARED_COUNT_CONFLICT
							: ResolutionReasonCode.DECLARED_COUNT_SHORTFALL;
			if (declaredReason != null && context.status() != ContextExtractionStatus.PARTIAL) {
				throw new IllegalArgumentException(
						"declared count mismatch requires a PARTIAL context stage");
			}
			if ((context.reasonCode() != null
					&& ("DECLARED_COUNT_CONFLICT".equals(context.reasonCode())
							|| "DECLARED_COUNT_SHORTFALL".equals(context.reasonCode())))
					&& !context.reasonCode().equals(
							declaredReason == null ? null : declaredReason.name())) {
				throw new IllegalArgumentException(
						"context declared-count reason must match the published collection and places");
			}
		}
		if (places.isEmpty()) {
			expected = declared != null && declared >= 2
					? new RootProjection(
							ResolutionStatus.SOURCE_INCOMPLETE,
							ResolutionReasonCode.PLACE_NAMES_MISSING,
							false)
					: new RootProjection(
							ResolutionStatus.NO_CANDIDATE,
							ResolutionReasonCode.NO_PLACE_EVIDENCE,
							false);
		}
		else if (places.stream().allMatch(place ->
				place.lookup().status() == PlaceLookupStatus.SOURCE_INCOMPLETE)) {
			expected = new RootProjection(
					ResolutionStatus.SOURCE_INCOMPLETE,
					ResolutionReasonCode.QUERY_TOO_LONG,
					false);
		}
		else if (declared != null && declared < actual) {
			expected = new RootProjection(
					ResolutionStatus.PARTIAL,
					ResolutionReasonCode.DECLARED_COUNT_CONFLICT,
					anyRetryable(places));
		}
		else if (declared != null && declared > actual) {
			expected = new RootProjection(
					ResolutionStatus.PARTIAL,
					ResolutionReasonCode.DECLARED_COUNT_SHORTFALL,
					anyRetryable(places));
		}
		else if (context.status() == ContextExtractionStatus.PARTIAL
				|| places.stream().anyMatch(place ->
						place.lookup().status() == PlaceLookupStatus.SOURCE_INCOMPLETE)) {
			expected = new RootProjection(
					ResolutionStatus.PARTIAL,
					ResolutionReasonCode.MIXED_PLACE_RESULTS,
					anyRetryable(places));
		}
		else {
			int retained = places.stream()
					.mapToInt(place -> place.lookup().retainedCount())
					.sum();
			if (retained > 0) {
				boolean allHaveCandidate = places.stream()
						.allMatch(place -> place.lookup().retainedCount() > 0);
				expected = allHaveCandidate
						? new RootProjection(ResolutionStatus.READY, null, false)
						: new RootProjection(
								ResolutionStatus.PARTIAL,
								ResolutionReasonCode.MIXED_PLACE_RESULTS,
								anyRetryable(places));
			}
			else {
				List<PlaceLookupResult> eligible = places.stream()
						.map(PlaceContextResolution::lookup)
						.filter(lookup -> lookup.status() != PlaceLookupStatus.SOURCE_INCOMPLETE)
						.toList();
				if (allLookupStatus(eligible, PlaceLookupStatus.TIMED_OUT)) {
					expected = new RootProjection(
							ResolutionStatus.TIMED_OUT,
							ResolutionReasonCode.KAKAO_TIMED_OUT,
							true);
				}
				else if (allLookupStatus(eligible, PlaceLookupStatus.RATE_LIMITED)) {
					expected = new RootProjection(
							ResolutionStatus.RATE_LIMITED,
							ResolutionReasonCode.KAKAO_RATE_LIMITED,
							true);
				}
				else if (allLookupStatus(eligible, PlaceLookupStatus.FAILED)) {
					expected = new RootProjection(
							ResolutionStatus.FAILED,
							ResolutionReasonCode.KAKAO_FAILED,
							eligible.stream().allMatch(PlaceLookupResult::retryable));
				}
				else if (allLookupStatus(eligible, PlaceLookupStatus.NO_CANDIDATE)) {
					expected = new RootProjection(
							ResolutionStatus.NO_CANDIDATE,
							ResolutionReasonCode.NO_MATCHING_CANDIDATE,
							false);
				}
				else {
					expected = new RootProjection(
							ResolutionStatus.PARTIAL,
							ResolutionReasonCode.MIXED_PLACE_RESULTS,
							anyRetryable(places));
				}
			}
		}
		if (status != expected.status()
				|| reason != expected.reason()
				|| retryable != expected.retryable()) {
			throw new IllegalArgumentException(
					"root aggregate must follow the declared completeness and lookup precedence");
		}
	}

	private static boolean allLookupStatus(
			List<PlaceLookupResult> lookups,
			PlaceLookupStatus status) {
		return !lookups.isEmpty()
				&& lookups.stream().allMatch(lookup -> lookup.status() == status);
	}

	private static boolean anyRetryable(List<PlaceContextResolution> places) {
		return places.stream().anyMatch(place -> place.lookup().retryable());
	}

	private record RootProjection(
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
	}

	private static void validateWarnings(
			SourceDocument document,
			StageOutcome<ContextExtractionStatus> contextExtraction,
			List<PlaceContextResolution> places,
			List<ResolutionWarningCode> warnings) {
		boolean truncated = document != null && document.caption().status() == CaptionStatus.TRUNCATED;
		if (warnings.contains(ResolutionWarningCode.CAPTION_TRUNCATED) != truncated) {
			throw new IllegalArgumentException("CAPTION_TRUNCATED must mirror caption coverage");
		}
		boolean unverified = places.stream()
				.flatMap(place -> place.lookup().candidates().stream())
				.anyMatch(candidate -> candidate.regionMatch() != CandidateRegionMatch.VERIFIED);
		if (warnings.contains(ResolutionWarningCode.SOME_CANDIDATES_UNVERIFIED) != unverified) {
			throw new IllegalArgumentException(
					"SOME_CANDIDATES_UNVERIFIED must mirror retained candidate grades");
		}
		boolean failedLookup = places.stream().anyMatch(place ->
				place.lookup().status() == PlaceLookupStatus.TIMED_OUT
						|| place.lookup().status() == PlaceLookupStatus.RATE_LIMITED
						|| place.lookup().status() == PlaceLookupStatus.FAILED);
		if (warnings.contains(ResolutionWarningCode.SOME_LOOKUPS_FAILED) != failedLookup) {
			throw new IllegalArgumentException("SOME_LOOKUPS_FAILED must mirror lookup outcomes");
		}
		boolean limited = places.stream().anyMatch(place ->
				place.lookup().warningCodes().contains(LookupWarningCode.CANDIDATE_LIMIT_REACHED));
		if (warnings.contains(ResolutionWarningCode.CANDIDATE_LIMIT_REACHED) != limited) {
			throw new IllegalArgumentException(
					"root CANDIDATE_LIMIT_REACHED must mirror per-place warnings");
		}
		if (contextExtraction.status() != ContextExtractionStatus.PARTIAL
				&& warnings.contains(ResolutionWarningCode.SOME_PLACE_NAMES_MISSING)) {
			throw new IllegalArgumentException(
					"SOME_PLACE_NAMES_MISSING requires a partial context stage");
		}
	}

	private static void validateWarningOrder(List<ResolutionWarningCode> warnings) {
		int previous = -1;
		for (ResolutionWarningCode warning : warnings) {
			if (warning.ordinal() <= previous) {
				throw new IllegalArgumentException(
						"root warningCodes must follow the declared closed-set order");
			}
			previous = warning.ordinal();
		}
	}

	private static void validateSaveProofTuple(
			ResolutionStatus status,
			List<PlaceContextResolution> places,
			String saveProof,
			List<ResolutionWarningCode> warnings) {
		boolean eligibleStatus = status == ResolutionStatus.READY
				|| status == ResolutionStatus.PARTIAL;
		boolean hasSelectableCandidate = places.stream().anyMatch(place ->
				(place.lookup().status() == PlaceLookupStatus.SINGLE_CANDIDATE
						|| place.lookup().status() == PlaceLookupStatus.AMBIGUOUS)
						&& !place.lookup().candidates().isEmpty());
		boolean eligible = eligibleStatus && hasSelectableCandidate;
		boolean unavailable = warnings.contains(ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
		if (!eligible) {
			if (saveProof != null || unavailable) {
				throw new IllegalArgumentException(
						"ineligible responses require null saveProof without an unavailable warning");
			}
			return;
		}
		if (saveProof == null) {
			if (!unavailable
					|| warnings.get(warnings.size() - 1)
							!= ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE) {
				throw new IllegalArgumentException(
						"eligible unavailable proof requires the exact-last warning");
			}
			return;
		}
		if (unavailable) {
			throw new IllegalArgumentException(
					"an issued saveProof cannot carry SAVE_PROOF_UNAVAILABLE");
		}
		PlaceResolutionContract.requireSaveProof(saveProof);
	}

	private static void requireRoot(
			ResolutionStatus status,
			ResolutionReasonCode actualReason,
			boolean actualRetryable,
			ResolutionReasonCode expectedReason,
			boolean expectedRetryable) {
		if (actualReason != expectedReason || actualRetryable != expectedRetryable) {
			throw new IllegalArgumentException(
					status + " requires reason=" + expectedReason
							+ " and retryable=" + expectedRetryable);
		}
	}

	private static void requireOneOf(
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean expectedRetryable,
			boolean actualRetryable,
			ResolutionReasonCode... allowed) {
		if (actualRetryable != expectedRetryable || !List.of(allowed).contains(reason)) {
			throw new IllegalArgumentException(
					status + " carries an unsupported reason/retryable tuple");
		}
	}

	/** Existing input echo, reproduced without importing another feature into this public port. */
	public record Input(String platform, String normalizedUrl, InputRouteKind inputRouteKind) {

		public Input {
			if (!PlaceResolutionContract.INPUT_PLATFORM.equals(platform)) {
				throw new IllegalArgumentException("input platform must be INSTAGRAM");
			}
			var parsed = PlaceResolutionContract.requireNormalizedInstagramUrl(normalizedUrl);
			Objects.requireNonNull(inputRouteKind, "inputRouteKind");
			InputRouteKind expected = switch (parsed.routeSegment()) {
				case "p" -> InputRouteKind.POST;
				case "reel" -> InputRouteKind.REEL;
				case "reels" -> InputRouteKind.REELS;
				default -> throw new IllegalStateException("validated route segment is closed");
			};
				if (inputRouteKind != expected) {
					throw new IllegalArgumentException("inputRouteKind must match normalizedUrl");
				}
			}

			@Override
			public String toString() {
				return "Input[platform=" + this.platform
						+ ", normalizedUrl=<redacted>, inputRouteKind=" + this.inputRouteKind + "]";
			}
		}

	public record Access(AccessDecision decision, String policyVersion) {

		public Access {
			Objects.requireNonNull(decision, "decision");
			if (!PlaceResolutionContract.ACCESS_POLICY_VERSION.equals(policyVersion)) {
				throw new IllegalArgumentException("unexpected access policyVersion");
			}
		}
	}

	/** Caption-only acquisition document; Body and Visible Text remain explicit omissions. */
	public record SourceDocument(
			String sourceUrl,
			String shortcode,
			ResolvedContentType resolvedContentType,
			Caption caption,
			Coverage coverage,
			Provenance provenance,
			String previewImageUrl) {

		public SourceDocument {
			var parsed = PlaceResolutionContract.requireNormalizedInstagramUrl(sourceUrl);
			if (!parsed.shortcode().equals(shortcode)) {
				throw new IllegalArgumentException("document shortcode must match sourceUrl");
			}
			Objects.requireNonNull(resolvedContentType, "resolvedContentType");
			Objects.requireNonNull(caption, "caption");
			Objects.requireNonNull(coverage, "coverage");
			Objects.requireNonNull(provenance, "provenance");
			if (previewImageUrl != null) {
				PlaceResolutionContract.requireSourcePreviewUrl(previewImageUrl);
			}
			if (caption.status() != coverage.channels().caption().status()
					|| caption.omittedReason()
							!= coverage.channels().caption().omittedReason()) {
				throw new IllegalArgumentException("caption and coverage channel must agree");
			}
		}

		@Override
		public String toString() {
			return "SourceDocument[fields=<redacted>, caption=" + this.caption
					+ ", coverage=" + this.coverage + ", provenance=" + this.provenance
					+ ", previewImageUrl="
					+ (this.previewImageUrl == null ? "null" : "<redacted>") + "]";
		}
	}

	public record Caption(
			String text,
			CaptionStatus status,
			ChannelOmittedReason omittedReason,
			int byteLength) {

		public Caption {
			Objects.requireNonNull(status, "status");
			if (status == CaptionStatus.OMITTED) {
				if (text != null || omittedReason != ChannelOmittedReason.CAPTION_NOT_FOUND
						|| byteLength != 0) {
					throw new IllegalArgumentException("OMITTED caption has an illegal tuple");
				}
			}
			else {
				PlaceResolutionContract.requireWellFormedUnicode(text, "caption text");
				if (text.isBlank() || omittedReason != null || byteLength < 1
						|| byteLength != text.getBytes(StandardCharsets.UTF_8).length
						|| byteLength > 16_384) {
					throw new IllegalArgumentException("collected caption has an illegal tuple");
				}
			}
		}

		@Override
		public String toString() {
			return "Caption[text=" + (this.text == null ? "null" : "<redacted>")
					+ ", status=" + this.status + ", omittedReason=" + this.omittedReason
					+ ", byteLength=" + this.byteLength + "]";
		}
	}

	public record Coverage(CoverageOverall overall, CoverageChannels channels) {

		public Coverage {
			Objects.requireNonNull(overall, "overall");
			Objects.requireNonNull(channels, "channels");
			CoverageOverall expected = channels.caption().status() == CaptionStatus.OMITTED
					? CoverageOverall.UNKNOWN : CoverageOverall.PARTIAL;
			if (overall != expected) {
				throw new IllegalArgumentException("coverage overall must mirror caption coverage");
			}
		}
	}

	public record CoverageChannels(
			CoverageChannel caption,
			CoverageChannel body,
			CoverageChannel visibleText) {

		public CoverageChannels {
			Objects.requireNonNull(caption, "caption");
			CoverageChannel notRequested = new CoverageChannel(
					CaptionStatus.OMITTED, ChannelOmittedReason.NOT_REQUESTED_BY_SCOPE);
			if (!notRequested.equals(body) || !notRequested.equals(visibleText)) {
				throw new IllegalArgumentException(
						"Body and Visible Text must remain NOT_REQUESTED_BY_SCOPE");
			}
			if (caption.status() == CaptionStatus.OMITTED
					&& caption.omittedReason() != ChannelOmittedReason.CAPTION_NOT_FOUND) {
				throw new IllegalArgumentException(
						"caption omission must use CAPTION_NOT_FOUND");
			}
		}
	}

	public record CoverageChannel(CaptionStatus status, ChannelOmittedReason omittedReason) {

		public CoverageChannel {
			Objects.requireNonNull(status, "status");
			if ((status == CaptionStatus.OMITTED) != (omittedReason != null)) {
				throw new IllegalArgumentException("coverage omission reason must match status");
			}
		}
	}

	public record Provenance(
			String method,
			String actorId,
			String configuredBuild,
			String returnedBuild,
			String profileVersion,
			String collectedAt) {

		public Provenance {
			if (!"APIFY_ACTOR".equals(method) || !"apify/instagram-scraper".equals(actorId)
					|| !PlaceResolutionContract.NUMERIC_BUILD_PATTERN.matcher(configuredBuild).matches()
					|| !PlaceResolutionContract.NUMERIC_BUILD_PATTERN.matcher(returnedBuild).matches()
					|| !PlaceResolutionContract.SOURCE_PREVIEW_PROFILE_VERSION.equals(profileVersion)
					|| !PlaceResolutionContract.COLLECTED_AT_PATTERN.matcher(collectedAt).matches()) {
				throw new IllegalArgumentException("provenance must preserve the v2 acquisition contract");
			}
		}
	}

	/** Generic stage shape; each service factory supplies the status-specific legal tuple. */
	public record StageOutcome<S extends Enum<S>>(
			S status,
			String reasonCode,
			boolean retryable,
			List<String> warningCodes) {

		public StageOutcome {
			Objects.requireNonNull(status, "status");
			warningCodes = PlaceResolutionContract.requireOrderedUnique(
					warningCodes, "stage warningCodes");
			if (reasonCode != null) {
				PlaceResolutionContract.requireDiagnosticCode(reasonCode, "stage reasonCode");
			}
			validateStageOutcome(status, reasonCode, retryable, warningCodes);
		}

		private static void validateStageOutcome(
				Enum<?> status,
				String reasonCode,
				boolean retryable,
				List<String> warningCodes) {
			if (status instanceof AcquisitionStatus acquisitionStatus) {
				if (!warningCodes.isEmpty()
						&& (acquisitionStatus != AcquisitionStatus.SUCCEEDED
								|| !warningCodes.equals(List.of("RESOLVED_TYPE_CONFLICT")))) {
					throw new IllegalArgumentException(
							"acquisition warning set is closed to RESOLVED_TYPE_CONFLICT on success");
				}
				switch (acquisitionStatus) {
					case NOT_STARTED, SUCCEEDED -> requireStage(reasonCode, retryable, false, false);
					case DISABLED -> requireStageReason(
							reasonCode, retryable, false, ACQUISITION_DISABLED_REASONS);
					case BUSY -> requireStageReason(
							reasonCode, retryable, true, Set.of("CONCURRENCY_LIMITED"));
					case TIMED_OUT -> requireStageReason(
							reasonCode, retryable, true, Set.of("APIFY_RUN_TIMED_OUT"));
					case RATE_LIMITED -> requireStageReason(
							reasonCode, retryable, true, Set.of("APIFY_RATE_LIMITED"));
					case FAILED -> {
						if (!ACQUISITION_FAILED_REASONS.contains(reasonCode)
								|| retryable != "UPSTREAM_UNAVAILABLE".equals(reasonCode)) {
							throw new IllegalArgumentException("FAILED acquisition tuple is invalid");
						}
					}
					case UNSUPPORTED -> throw new IllegalArgumentException(
							"UNSUPPORTED acquisition is reserved");
				}
			}
			else if (status instanceof CleanupStatus cleanupStatus) {
				if (!warningCodes.isEmpty()) {
					throw new IllegalArgumentException("cleanup warning set is empty");
				}
				switch (cleanupStatus) {
					case NOT_APPLICABLE, SUCCEEDED ->
						requireStage(reasonCode, retryable, false, false);
					case FAILED -> requireStageReason(
							reasonCode, retryable, false,
							Set.of("PROVIDER_CLEANUP_FAILED", "PROVIDER_CLEANUP_UNCONFIRMED"));
				}
			}
			else if (status instanceof ContextExtractionStatus contextStatus) {
				if (!warningCodes.isEmpty()) {
					throw new IllegalArgumentException("context stage warning set is empty");
				}
				switch (contextStatus) {
					case NOT_STARTED, SUCCEEDED -> requireStage(reasonCode, retryable, false, false);
					case PARTIAL -> requireStageReason(
							reasonCode, retryable, false, CONTEXT_PARTIAL_REASONS);
					case NO_CANDIDATE -> requireStageReason(
							reasonCode, retryable, false, Set.of("NO_SUPPORTED_PLACE"));
					case SAFETY_BLOCKED -> requireStageReason(
							reasonCode, retryable, false, Set.of("GEMINI_SAFETY_BLOCKED"));
					case INVALID_OUTPUT -> requireStageReason(
							reasonCode, retryable, false, CONTEXT_INVALID_REASONS);
					case DISABLED -> requireStageReason(
							reasonCode, retryable, false,
							Set.of("GEMINI_DISABLED", "GEMINI_CONFIGURATION_INVALID"));
					case TIMED_OUT -> requireStageReason(
							reasonCode, retryable, true, Set.of("GEMINI_TIMED_OUT"));
					case RATE_LIMITED -> requireStageReason(
							reasonCode, retryable, true, Set.of("GEMINI_RATE_LIMITED"));
					case FAILED -> {
						boolean validReason = "UPSTREAM_UNAVAILABLE".equals(reasonCode)
								|| "GEMINI_UNEXPECTED_RESPONSE".equals(reasonCode);
						boolean expectedRetryable = "UPSTREAM_UNAVAILABLE".equals(reasonCode);
						if (!validReason || retryable != expectedRetryable) {
							throw new IllegalArgumentException("FAILED context tuple is invalid");
						}
					}
					case SKIPPED -> requireStageReason(
							reasonCode, retryable, false,
							Set.of(
									"CAPTION_NOT_FOUND",
									"PROVIDER_CLEANUP_FAILED",
									"PROVIDER_CLEANUP_UNCONFIRMED"));
				}
			}
		}

		private static void requireStage(
				String reasonCode,
				boolean retryable,
				boolean reasonRequired,
				boolean expectedRetryable) {
			if ((reasonCode != null) != reasonRequired || retryable != expectedRetryable) {
				throw new IllegalArgumentException("stage status/reason/retryable tuple is invalid");
			}
		}

		private static void requireStageReason(
				String reasonCode,
				boolean retryable,
				boolean expectedRetryable,
				Set<String> allowedReasons) {
			if (!allowedReasons.contains(reasonCode) || retryable != expectedRetryable) {
				throw new IllegalArgumentException("stage reason is outside its closed set");
			}
		}
	}

	public record Evidence(
			EvidenceChannel channel,
			String quote,
			int startCodePoint,
			int endCodePoint) {

		public Evidence {
			if (channel != EvidenceChannel.CAPTION) {
				throw new IllegalArgumentException("evidence channel must be CAPTION");
			}
			PlaceResolutionContract.requireNonblank(quote, "evidence quote");
			if (startCodePoint < 0 || endCodePoint <= startCodePoint
					|| endCodePoint - startCodePoint
							!= quote.codePointCount(0, quote.length())) {
				throw new IllegalArgumentException("evidence offsets must bind the quote length");
			}
		}

		@Override
		public String toString() {
			return "Evidence[channel=" + this.channel + ", quote=<redacted>, startCodePoint="
					+ this.startCodePoint + ", endCodePoint=" + this.endCodePoint + "]";
		}
	}

	public record NullableStringField(
			String value,
			Evidence evidence,
			List<FieldWarningCode> warningCodes) {

		public NullableStringField {
			warningCodes = PlaceResolutionContract.requireOrderedUnique(
					warningCodes, "field warningCodes");
			if ((value == null) != (evidence == null)) {
				throw new IllegalArgumentException("field value and evidence must be null together");
			}
			if (value != null) {
				PlaceResolutionContract.requireNonblank(value, "field value");
				if (!evidence.quote().contains(value) || !warningCodes.isEmpty()) {
					throw new IllegalArgumentException(
							"present field value must be evidence-backed and warning-free");
				}
			}
			else if (!warningCodes.isEmpty()
					&& !warningCodes.equals(List.of(FieldWarningCode.EVIDENCE_MISMATCH))) {
				throw new IllegalArgumentException("nullable field warning set is closed");
			}
		}

		public boolean present() {
			return this.value != null;
		}

		@Override
		public String toString() {
			return "NullableStringField[value=" + (this.value == null ? "null" : "<redacted>")
					+ ", evidence=" + this.evidence + ", warningCodes=" + this.warningCodes + "]";
		}
	}

	public record NullableCountField(
			Integer value,
			Evidence evidence,
			List<FieldWarningCode> warningCodes) {

		public NullableCountField {
			warningCodes = PlaceResolutionContract.requireOrderedUnique(
					warningCodes, "count warningCodes");
			if ((value == null) != (evidence == null)) {
				throw new IllegalArgumentException("count value and evidence must be null together");
			}
			if (value != null && (value < 1 || value > 999 || !warningCodes.isEmpty())) {
				throw new IllegalArgumentException("present declared count must be 1..999 and warning-free");
			}
			if (value == null && !warningCodes.isEmpty()
					&& !warningCodes.equals(List.of(FieldWarningCode.EVIDENCE_MISMATCH))) {
				throw new IllegalArgumentException("declared count warning set is closed");
			}
		}
	}

	public record NullableBooleanField(
			Boolean value,
			Evidence evidence,
			List<FieldWarningCode> warningCodes) {

		public NullableBooleanField {
			warningCodes = PlaceResolutionContract.requireOrderedUnique(
					warningCodes, "boolean warningCodes");
			if ((value == null) != (evidence == null) || !warningCodes.isEmpty()) {
				throw new IllegalArgumentException(
						"derived boolean must share count nullability and carry no warning");
			}
		}
	}

	public record CollectionContext(
			NullableStringField regionText,
			NullableCountField declaredPlaceCount,
			NullableBooleanField multiPlaceIntent) {

		public CollectionContext {
			Objects.requireNonNull(regionText, "regionText");
			Objects.requireNonNull(declaredPlaceCount, "declaredPlaceCount");
			Objects.requireNonNull(multiPlaceIntent, "multiPlaceIntent");
			Boolean expected = declaredPlaceCount.value() == null
					? null : declaredPlaceCount.value() >= 2;
			if (!Objects.equals(expected, multiPlaceIntent.value())
					|| !Objects.equals(declaredPlaceCount.evidence(), multiPlaceIntent.evidence())) {
				throw new IllegalArgumentException(
						"multiPlaceIntent must be derived from the declared count");
			}
		}
	}

	public record PlaceContextResolution(
			String placeContextId,
			NullableStringField placeName,
			NullableStringField branchHint,
			NullableStringField regionHint,
			NullableStringField addressHint,
			NullableStringField contextHint,
			EffectiveRegion effectiveRegion,
			RegionStatus regionStatus,
			PlaceLookupResult lookup) {

		public PlaceContextResolution {
			if (placeContextId == null
					|| !PlaceResolutionContract.PLACE_CONTEXT_ID_PATTERN
							.matcher(placeContextId).matches()) {
				throw new IllegalArgumentException("placeContextId must be pc-1..pc-10");
			}
			Objects.requireNonNull(placeName, "placeName");
			Objects.requireNonNull(branchHint, "branchHint");
			Objects.requireNonNull(regionHint, "regionHint");
			Objects.requireNonNull(addressHint, "addressHint");
			Objects.requireNonNull(contextHint, "contextHint");
			Objects.requireNonNull(regionStatus, "regionStatus");
			Objects.requireNonNull(lookup, "lookup");
			if (!placeName.present() || !placeName.warningCodes().isEmpty()) {
				throw new IllegalArgumentException("published place requires an evidence-backed name");
			}
			if ((regionStatus == RegionStatus.MISSING) != (effectiveRegion == null)) {
				throw new IllegalArgumentException("MISSING alone omits effectiveRegion");
			}
			if (effectiveRegion != null
					&& ((regionStatus == RegionStatus.CANONICAL) != effectiveRegion.canonical())) {
				throw new IllegalArgumentException("regionStatus must mirror canonical derivation");
			}
			CandidateRegionMatch expectedGrade = switch (regionStatus) {
				case CANONICAL -> CandidateRegionMatch.VERIFIED;
				case RAW -> CandidateRegionMatch.UNVERIFIED;
				case MISSING -> CandidateRegionMatch.NOT_CONSTRAINED;
			};
			if (lookup.candidates().stream()
					.anyMatch(candidate -> candidate.regionMatch() != expectedGrade)) {
				throw new IllegalArgumentException(
						"candidate regionMatch must follow its place regionStatus");
			}
			if (regionStatus != RegionStatus.CANONICAL
					&& (lookup.rejectionReasonCounts().regionAddressConflict() != 0
							|| lookup.rejectionReasonCounts().regionMismatch() != 0
							|| lookup.rejectionReasonCounts().regionUnverifiable() != 0
							|| lookup.reasonCode() == PlaceLookupReasonCode.NO_REGION_MATCH)) {
				throw new IllegalArgumentException(
						"RAW and MISSING places do not run region-address rejection");
			}
		}
	}

	public record EffectiveRegion(
			EffectiveRegionSource source,
			String displayText,
			String canonicalFirstLevel,
			List<String> lowerLevelTokens,
			CanonicalProvenance canonicalProvenance,
			String policyVersion) {

		public EffectiveRegion {
			Objects.requireNonNull(source, "source");
			PlaceResolutionContract.requireNonblank(displayText, "displayText");
			lowerLevelTokens = List.copyOf(Objects.requireNonNull(
					lowerLevelTokens, "lowerLevelTokens"));
			if (!PlaceResolutionContract.REGION_POLICY_VERSION.equals(policyVersion)) {
				throw new IllegalArgumentException("unexpected region policyVersion");
			}
			boolean canonical = canonicalFirstLevel != null;
			if (canonical != (canonicalProvenance == CanonicalProvenance.ALIAS_TABLE)
					|| (!canonical && !lowerLevelTokens.isEmpty())
					|| (canonical && source == EffectiveRegionSource.COLLECTION_AND_PLACE)) {
				throw new IllegalArgumentException("effective region derivation tuple is invalid");
			}
		}

		public boolean canonical() {
			return this.canonicalFirstLevel != null;
		}

		@Override
		public String toString() {
			return "EffectiveRegion[source=" + this.source
					+ ", fields=<redacted>, policyVersion=" + this.policyVersion + "]";
		}
	}

	public record PlaceLookupResult(
			PlaceLookupStatus status,
			PlaceLookupReasonCode reasonCode,
			List<LookupWarningCode> warningCodes,
			boolean retryable,
			int observedCount,
			int retainedCount,
			int rejectedCount,
			String regionPolicyVersion,
			RejectionReasonCounts rejectionReasonCounts,
			boolean requiresSelection,
			List<PlaceCandidate> candidates) {

		public PlaceLookupResult {
			Objects.requireNonNull(status, "status");
			warningCodes = PlaceResolutionContract.requireOrderedUnique(
					warningCodes, "lookup warningCodes");
			Objects.requireNonNull(rejectionReasonCounts, "rejectionReasonCounts");
			candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates"));
			if (!PlaceResolutionContract.REGION_POLICY_VERSION.equals(regionPolicyVersion)) {
				throw new IllegalArgumentException("unexpected lookup regionPolicyVersion");
			}
			if (observedCount < 0 || observedCount > 5
					|| retainedCount != candidates.size()
					|| rejectedCount != rejectionReasonCounts.total()
					|| observedCount != retainedCount + rejectedCount) {
				throw new IllegalArgumentException("lookup counts do not form a complete partition");
			}
			if (requiresSelection != !candidates.isEmpty()) {
				throw new IllegalArgumentException(
						"SelectionPolicyV1 requires every non-empty result to be selected");
			}
			validateLookupOutcome(status, reasonCode, retryable, candidates.size());
			validateLookupCounts(status, reasonCode, observedCount, rejectionReasonCounts);
			int previousRank = 0;
			CandidateRegionMatch grade = null;
			for (PlaceCandidate candidate : candidates) {
				if (candidate.providerRank() <= previousRank) {
					throw new IllegalArgumentException("candidates must preserve provider order");
				}
				previousRank = candidate.providerRank();
				if (grade == null) {
					grade = candidate.regionMatch();
				}
				else if (grade != candidate.regionMatch()) {
					throw new IllegalArgumentException(
							"one place lookup must use a uniform region grade");
				}
			}
		}

		private static void validateLookupCounts(
				PlaceLookupStatus status,
				PlaceLookupReasonCode reason,
				int observedCount,
				RejectionReasonCounts rejections) {
			switch (status) {
				case NOT_STARTED, SOURCE_INCOMPLETE, TIMED_OUT, RATE_LIMITED, FAILED -> {
					if (observedCount != 0) {
						throw new IllegalArgumentException(
								"pre-dispatch and provider-terminal lookups carry zero counts");
					}
				}
				case SINGLE_CANDIDATE, AMBIGUOUS -> {
					if (observedCount == 0) {
						throw new IllegalArgumentException("candidate lookup requires observations");
					}
				}
				case NO_CANDIDATE -> {
					int regionRejected = rejections.regionAddressConflict()
							+ rejections.regionMismatch()
							+ rejections.regionUnverifiable();
					int documentRejected = rejections.malformedDocument()
							+ rejections.duplicateProviderId()
							+ rejections.invalidPlaceUrl();
					switch (reason) {
						case KAKAO_ZERO_RESULTS -> {
							if (observedCount != 0) {
								throw new IllegalArgumentException(
										"KAKAO_ZERO_RESULTS requires zero observations");
							}
						}
						case NO_REGION_MATCH -> {
							if (observedCount == 0 || regionRejected == 0) {
								throw new IllegalArgumentException(
										"NO_REGION_MATCH requires a region rejection");
							}
						}
						case ALL_DOCUMENTS_INVALID -> {
							if (observedCount == 0 || regionRejected != 0 || documentRejected == 0) {
								throw new IllegalArgumentException(
										"ALL_DOCUMENTS_INVALID requires only document-level rejections");
							}
						}
						default -> throw new IllegalArgumentException(
								"NO_CANDIDATE reason is outside its closed set");
					}
				}
			}
		}

		private static void validateLookupOutcome(
				PlaceLookupStatus status,
				PlaceLookupReasonCode reason,
				boolean retryable,
				int candidateCount) {
			switch (status) {
				case NOT_STARTED -> requireLookup(reason, retryable, candidateCount, null, false, 0);
				case SOURCE_INCOMPLETE -> requireLookup(
						reason, retryable, candidateCount,
						PlaceLookupReasonCode.QUERY_TOO_LONG, false, 0);
				case SINGLE_CANDIDATE -> requireLookup(
						reason, retryable, candidateCount, null, false, 1);
				case AMBIGUOUS -> {
					if (reason != null || retryable || candidateCount < 2 || candidateCount > 5) {
						throw new IllegalArgumentException("AMBIGUOUS requires 2..5 candidates");
					}
				}
				case NO_CANDIDATE -> {
					if (retryable || candidateCount != 0
							|| (reason != PlaceLookupReasonCode.KAKAO_ZERO_RESULTS
									&& reason != PlaceLookupReasonCode.NO_REGION_MATCH
									&& reason != PlaceLookupReasonCode.ALL_DOCUMENTS_INVALID)) {
						throw new IllegalArgumentException("NO_CANDIDATE carries an invalid tuple");
					}
				}
				case TIMED_OUT -> requireLookup(
						reason, retryable, candidateCount,
						PlaceLookupReasonCode.KAKAO_TIMED_OUT, true, 0);
				case RATE_LIMITED -> requireLookup(
						reason, retryable, candidateCount,
						PlaceLookupReasonCode.KAKAO_RATE_LIMITED, true, 0);
				case FAILED -> {
					if (candidateCount != 0
							|| (reason != PlaceLookupReasonCode.KAKAO_UPSTREAM_UNAVAILABLE
									&& reason != PlaceLookupReasonCode.KAKAO_PROTOCOL_ERROR)
							|| retryable
									!= (reason == PlaceLookupReasonCode.KAKAO_UPSTREAM_UNAVAILABLE)) {
						throw new IllegalArgumentException("FAILED lookup carries an invalid tuple");
					}
				}
			}
		}

		private static void requireLookup(
				PlaceLookupReasonCode actualReason,
				boolean actualRetryable,
				int candidateCount,
				PlaceLookupReasonCode expectedReason,
				boolean expectedRetryable,
				int expectedCandidates) {
			if (actualReason != expectedReason || actualRetryable != expectedRetryable
					|| candidateCount != expectedCandidates) {
				throw new IllegalArgumentException("lookup status tuple is invalid");
			}
		}
	}

	public record RejectionReasonCounts(
			int regionAddressConflict,
			int regionMismatch,
			int regionUnverifiable,
			int malformedDocument,
			int duplicateProviderId,
			int invalidPlaceUrl) {

		public RejectionReasonCounts {
			for (int count : List.of(regionAddressConflict, regionMismatch, regionUnverifiable,
					malformedDocument, duplicateProviderId, invalidPlaceUrl)) {
				if (count < 0 || count > 5) {
					throw new IllegalArgumentException("rejection counts must be in [0, 5]");
				}
			}
			if (total() > 5) {
				throw new IllegalArgumentException("rejection counts must total at most five");
			}
		}

		public int total() {
			return this.regionAddressConflict + this.regionMismatch + this.regionUnverifiable
					+ this.malformedDocument + this.duplicateProviderId + this.invalidPlaceUrl;
		}
	}

	public record PlaceCandidate(
			String candidateId,
			String provider,
			String providerPlaceId,
			String placeName,
			String categoryName,
			String categoryGroupCode,
			String categoryGroupName,
			String phone,
			String addressName,
			String roadAddressName,
			BigDecimal longitude,
			BigDecimal latitude,
			String placeUrl,
			int providerRank,
			CandidateRegionMatch regionMatch) {

		public PlaceCandidate {
			if (candidateId == null
					|| !PlaceResolutionContract.CANDIDATE_ID_PATTERN.matcher(candidateId).matches()) {
				throw new IllegalArgumentException("candidateId must be kc-<place>-<rank>");
			}
			if (!"KAKAO".equals(provider)) {
				throw new IllegalArgumentException("provider must be KAKAO");
			}
			if (providerPlaceId == null
					|| !PlaceResolutionContract.PROVIDER_PLACE_ID_PATTERN
							.matcher(providerPlaceId).matches()) {
				throw new IllegalArgumentException("providerPlaceId must be 1..32 ASCII digits");
			}
			PlaceResolutionContract.requireNonblank(placeName, "candidate placeName");
			requireNullableNonblank(categoryName, "categoryName");
			requireNullableNonblank(categoryGroupCode, "categoryGroupCode");
			requireNullableNonblank(categoryGroupName, "categoryGroupName");
			requireNullableNonblank(phone, "phone");
			requireNullableNonblank(addressName, "addressName");
			requireNullableNonblank(roadAddressName, "roadAddressName");
			if (addressName == null && roadAddressName == null) {
				throw new IllegalArgumentException("candidate requires at least one address");
			}
			Objects.requireNonNull(longitude, "longitude");
			Objects.requireNonNull(latitude, "latitude");
			if (longitude.compareTo(BigDecimal.valueOf(-180)) < 0
					|| longitude.compareTo(BigDecimal.valueOf(180)) > 0
					|| latitude.compareTo(BigDecimal.valueOf(-90)) < 0
					|| latitude.compareTo(BigDecimal.valueOf(90)) > 0) {
				throw new IllegalArgumentException("candidate coordinates are out of range");
			}
			if (providerRank < 1 || providerRank > 5) {
				throw new IllegalArgumentException("providerRank must be in [1, 5]");
			}
			Objects.requireNonNull(regionMatch, "regionMatch");
			validateCanonicalPlaceUrl(placeUrl, providerPlaceId);
		}

		@Override
		public String toString() {
			return "PlaceCandidate[candidateId=" + this.candidateId
					+ ", provider=" + this.provider + ", fields=<redacted>, providerRank="
					+ this.providerRank + ", regionMatch=" + this.regionMatch + "]";
		}
	}

	private static void validateCanonicalPlaceUrl(String value, String providerPlaceId) {
		try {
			URI uri = new URI(value);
			if (!uri.isAbsolute() || !"https".equals(uri.getScheme())
					|| !"place.map.kakao.com".equals(uri.getHost())
					|| uri.getRawUserInfo() != null || uri.getPort() != -1
					|| uri.getRawQuery() != null || uri.getRawFragment() != null
					|| !("/" + providerPlaceId).equals(uri.getRawPath())) {
				throw new IllegalArgumentException("placeUrl must bind the provider ID canonically");
			}
		}
		catch (URISyntaxException | NullPointerException exception) {
			throw new IllegalArgumentException("placeUrl must be a canonical Kakao HTTPS URL", exception);
		}
	}

	private static void requireNullableNonblank(String value, String field) {
		if (value != null) {
			PlaceResolutionContract.requireNonblank(value, field);
		}
	}

	public enum InputRouteKind {
		POST,
		REEL,
		REELS
	}

	public enum AccessDecision {
		NOT_EVALUATED,
		PUBLIC_URL_TRANSIENT_PREVIEW,
		BLOCKED
	}

	public enum ResolvedContentType {
		POST,
		REEL,
		UNKNOWN
	}

	public enum CaptionStatus {
		COLLECTED,
		TRUNCATED,
		OMITTED
	}

	public enum ChannelOmittedReason {
		CAPTION_NOT_FOUND,
		NOT_REQUESTED_BY_SCOPE
	}

	public enum CoverageOverall {
		PARTIAL,
		UNKNOWN
	}

	public enum AcquisitionStatus {
		NOT_STARTED,
		SUCCEEDED,
		UNSUPPORTED,
		DISABLED,
		BUSY,
		TIMED_OUT,
		RATE_LIMITED,
		FAILED
	}

	public enum CleanupStatus {
		NOT_APPLICABLE,
		SUCCEEDED,
		FAILED
	}

	public enum ContextExtractionStatus {
		NOT_STARTED,
		SUCCEEDED,
		PARTIAL,
		NO_CANDIDATE,
		SAFETY_BLOCKED,
		INVALID_OUTPUT,
		DISABLED,
		TIMED_OUT,
		RATE_LIMITED,
		FAILED,
		SKIPPED
	}

	public enum EvidenceChannel {
		CAPTION
	}

	public enum FieldWarningCode {
		EVIDENCE_MISMATCH
	}

	public enum EffectiveRegionSource {
		COLLECTION,
		PLACE,
		COLLECTION_AND_PLACE
	}

	public enum CanonicalProvenance {
		ALIAS_TABLE,
		MODEL_INFERENCE
	}

	public enum RegionStatus {
		CANONICAL,
		RAW,
		MISSING
	}

	public enum CandidateRegionMatch {
		VERIFIED,
		UNVERIFIED,
		NOT_CONSTRAINED
	}

	public enum PlaceLookupStatus {
		NOT_STARTED,
		SOURCE_INCOMPLETE,
		SINGLE_CANDIDATE,
		AMBIGUOUS,
		NO_CANDIDATE,
		TIMED_OUT,
		RATE_LIMITED,
		FAILED
	}

	public enum PlaceLookupReasonCode {
		QUERY_TOO_LONG,
		KAKAO_ZERO_RESULTS,
		NO_REGION_MATCH,
		ALL_DOCUMENTS_INVALID,
		KAKAO_TIMED_OUT,
		KAKAO_RATE_LIMITED,
		KAKAO_UPSTREAM_UNAVAILABLE,
		KAKAO_PROTOCOL_ERROR
	}

	public enum LookupWarningCode {
		CANDIDATE_LIMIT_REACHED
	}

	public enum ResolutionStatus {
		READY,
		PARTIAL,
		SOURCE_INCOMPLETE,
		NO_CANDIDATE,
		DISABLED,
		BUSY,
		SAFETY_BLOCKED,
		INVALID_OUTPUT,
		TIMED_OUT,
		RATE_LIMITED,
		FAILED
	}

	public enum ResolutionReasonCode {
		DECLARED_COUNT_SHORTFALL,
		DECLARED_COUNT_CONFLICT,
		MIXED_PLACE_RESULTS,
		CAPTION_NOT_FOUND,
		PLACE_NAMES_MISSING,
		QUERY_TOO_LONG,
		NO_PLACE_EVIDENCE,
		NO_MATCHING_CANDIDATE,
		FEATURE_DISABLED,
		PROVIDER_DISABLED,
		PROVIDER_CONFIGURATION_INVALID,
		CONCURRENCY_LIMITED,
		GEMINI_SAFETY_BLOCKED,
		EVIDENCE_MISMATCH,
		GEMINI_OUTPUT_LIMIT,
		GEMINI_INVALID_JSON,
		GEMINI_SCHEMA_MISMATCH,
		GEMINI_UNEXPECTED_RESPONSE,
		PROVIDER_RESPONSE_TOO_LARGE,
		REQUEST_DEADLINE_EXCEEDED,
		APIFY_RUN_TIMED_OUT,
		GEMINI_TIMED_OUT,
		KAKAO_TIMED_OUT,
		APIFY_RATE_LIMITED,
		GEMINI_RATE_LIMITED,
		KAKAO_RATE_LIMITED,
		ACQUISITION_FAILED,
		UPSTREAM_UNAVAILABLE,
		KAKAO_FAILED,
		PROVIDER_CLEANUP_FAILED,
		PROVIDER_CLEANUP_UNCONFIRMED
	}

	/** Declaration order is the required serialized order. */
	public enum ResolutionWarningCode {
		CAPTION_TRUNCATED,
		PLACE_CONTEXT_LIMIT_REACHED,
		SOME_PLACE_NAMES_MISSING,
		SOME_CANDIDATES_UNVERIFIED,
		SOME_LOOKUPS_FAILED,
		CANDIDATE_LIMIT_REACHED,
		SAVE_PROOF_UNAVAILABLE
	}
}
