package com.pinpop.placeresolution.application.port.in;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Access;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.AcquisitionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Caption;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CleanupStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CaptionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CollectionContext;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Coverage;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Input;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceContextResolution;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolvedContentType;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionWarningCode;

/** Closed public v3 response. Inherited objects retain common invariants with an evidence-only v3 policy. */
public record PlaceCandidateResolutionResponseV3(
		String schemaVersion,
		String requestId,
		String processingPolicy,
		Input input,
		Access access,
		SourceDocument document,
		Acquisition acquisition,
		Cleanup cleanup,
		ContextExtraction contextExtraction,
		CollectionContext collectionContext,
		SourcePresentation sourcePresentation,
		List<PlaceContextResolution> places,
		String saveProof,
		ResolutionStatus status,
		ResolutionReasonCode reasonCode,
		List<ResolutionWarningCode> warningCodes,
		boolean retryable) {

	public PlaceCandidateResolutionResponseV3 {
		if (!PlaceResolutionV3Contract.SCHEMA_VERSION.equals(schemaVersion)
				|| !PlaceResolutionV3Contract.PROCESSING_POLICY.equals(processingPolicy)) {
			throw new IllegalArgumentException("unexpected place-resolution v3 contract");
		}
		if (requestId == null
				|| !PlaceResolutionContract.REQUEST_ID_PATTERN.matcher(requestId).matches()) {
			throw new IllegalArgumentException(
					"requestId must be 1..64 printable ASCII characters");
		}
		Objects.requireNonNull(input, "input");
		Objects.requireNonNull(access, "access");
		Objects.requireNonNull(acquisition, "acquisition");
		Objects.requireNonNull(cleanup, "cleanup");
		Objects.requireNonNull(contextExtraction, "contextExtraction");
		places = List.copyOf(Objects.requireNonNull(places, "places"));
		warningCodes = List.copyOf(Objects.requireNonNull(warningCodes, "warningCodes"));
		Objects.requireNonNull(status, "status");
		boolean carriesContext = contextExtraction.carriesContext();
		if (carriesContext != (collectionContext != null)
				|| carriesContext != (sourcePresentation != null)) {
			throw new IllegalArgumentException(
					"context-carrying v3 stages require collection and source presentation");
		}
		if (!carriesContext && !places.isEmpty()) {
			throw new IllegalArgumentException("terminal v3 context cannot publish places");
		}
		if (saveProof != null && saveProof.isBlank()) {
			throw new IllegalArgumentException("saveProof must be null or nonblank");
		}
		validateTerminal(contextExtraction, sourcePresentation, places, saveProof,
				status, reasonCode, warningCodes, retryable);
		boolean postAcquisitionModelPreflight = isPostAcquisitionModelPreflight(
				document, acquisition, cleanup, contextExtraction, collectionContext,
				sourcePresentation, places, saveProof, status, reasonCode, warningCodes,
				retryable);
		if (contextExtraction.reasonCode() != null
				&& contextExtraction.reasonCode().startsWith("SOURCE_CONTEXT_CACHE_")) {
			validateCacheStage(document, acquisition, cleanup, contextExtraction,
					status, reasonCode, retryable);
			validateInheritedCacheEnvelope(input, access, document);
		}
		if (postAcquisitionModelPreflight) {
			validateInheritedAcquiredDocument(input, access, document, acquisition, cleanup,
					requestId);
		}
		else if (contextExtraction.reasonCode() == null
				|| !contextExtraction.reasonCode().startsWith("SOURCE_CONTEXT_CACHE_")) {
			validateInheritedV2(input, access, document, acquisition, cleanup,
					contextExtraction, collectionContext, places, saveProof,
					status, reasonCode, warningCodes, retryable, requestId);
		}
	}

	@Override
	public String toString() {
		return "PlaceCandidateResolutionResponseV3[schemaVersion=" + this.schemaVersion
				+ ", requestId=" + this.requestId + ", processingPolicy="
				+ this.processingPolicy + ", input=<redacted>, document="
				+ (this.document == null ? "null" : "<redacted>")
				+ ", acquisition=" + this.acquisition.status()
				+ ", cleanup=" + this.cleanup.status()
				+ ", contextExtraction=" + this.contextExtraction.status()
				+ ", sourcePresentation="
				+ (this.sourcePresentation == null ? "null" : "<redacted>")
				+ ", places=<redacted count=" + this.places.size() + ">, saveProof="
				+ (this.saveProof == null ? "null" : "<redacted>")
				+ ", status=" + this.status + ", reasonCode=" + this.reasonCode
				+ ", warningCodes=" + this.warningCodes + ", retryable=" + this.retryable + "]";
	}

	private static boolean isPostAcquisitionModelPreflight(
			SourceDocument document,
			Acquisition acquisition,
			Cleanup cleanup,
			ContextExtraction context,
			CollectionContext collection,
			SourcePresentation presentation,
			List<PlaceContextResolution> places,
			String proof,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			List<ResolutionWarningCode> warnings,
			boolean retryable) {
		if (document == null || context.status() != ContextExtractionStatus.DISABLED
				|| !(Objects.equals(context.reasonCode(), "GEMINI_DISABLED")
						|| Objects.equals(context.reasonCode(), "GEMINI_CONFIGURATION_INVALID"))) {
			return false;
		}
		ResolutionReasonCode expected = Objects.equals(context.reasonCode(), "GEMINI_DISABLED")
				? ResolutionReasonCode.PROVIDER_DISABLED
				: ResolutionReasonCode.PROVIDER_CONFIGURATION_INVALID;
		if (!successfulAcquisition(acquisition, cleanup)
				|| context.origin() != ContextOrigin.NONE || context.retryable()
				|| collection != null || presentation != null || !places.isEmpty()
				|| proof != null || status != ResolutionStatus.DISABLED || reason != expected
				|| !warnings.isEmpty() || retryable) {
			throw new IllegalArgumentException(
					"post-acquisition Gemini preflight requires its exact v3 tuple");
		}
		return true;
	}

	private static void validateInheritedAcquiredDocument(
			Input input,
			Access access,
			SourceDocument document,
			Acquisition acquisition,
			Cleanup cleanup,
			String requestId) {
		new PlaceCandidateResolutionResponse(
				PlaceResolutionContract.SCHEMA_VERSION, requestId,
				PlaceResolutionContract.PROCESSING_POLICY, input, access,
				v2Document(document), acquisition.asV2(), cleanup.asV2(),
				new PlaceCandidateResolutionResponse.StageOutcome<>(
						PlaceCandidateResolutionResponse.ContextExtractionStatus.INVALID_OUTPUT,
						"GEMINI_UNEXPECTED_RESPONSE", false, List.of()),
				null, List.of(), null,
				PlaceCandidateResolutionResponse.ResolutionStatus.INVALID_OUTPUT,
				PlaceCandidateResolutionResponse.ResolutionReasonCode.GEMINI_UNEXPECTED_RESPONSE,
				List.of(), false);
	}

	private static void validateCacheStage(
			SourceDocument document,
			Acquisition acquisition,
			Cleanup cleanup,
			ContextExtraction context,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
		String code = context.reasonCode();
		if (context.origin() != ContextOrigin.NONE) {
			throw new IllegalArgumentException("cache terminal requires NONE origin");
		}
		switch (code) {
			case "SOURCE_CONTEXT_CACHE_DISABLED" -> requireCacheTuple(
					document == null && acquisition.status() == AcquisitionStatus.NOT_STARTED
							&& cleanup.status() == CleanupStatus.NOT_APPLICABLE
							&& context.status() == ContextExtractionStatus.DISABLED
							&& !context.retryable()
							&& status == ResolutionStatus.DISABLED
							&& reason == ResolutionReasonCode.FEATURE_DISABLED && !retryable,
					code);
			case "SOURCE_CONTEXT_CACHE_NOT_READY" -> requireCacheTuple(
					document == null && acquisition.status() == AcquisitionStatus.NOT_STARTED
							&& cleanup.status() == CleanupStatus.NOT_APPLICABLE
							&& context.status() == ContextExtractionStatus.DISABLED
							&& !context.retryable()
							&& status == ResolutionStatus.DISABLED
							&& reason == ResolutionReasonCode.PROVIDER_CONFIGURATION_INVALID
							&& !retryable,
					code);
			case "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED" -> requireCacheTuple(
					context.status() == ContextExtractionStatus.CACHE_POLICY_BLOCKED
							&& !context.retryable()
							&& status == ResolutionStatus.POLICY_BLOCKED
							&& reason == ResolutionReasonCode.SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED
							&& !retryable && currentAcquisitionOrPublicRejection(
									document, acquisition, cleanup, code),
					code);
			case "SOURCE_CONTEXT_CACHE_REQUIRES_COMPLETE_CAPTION" -> requireCacheTuple(
					document != null && document.caption().status() == CaptionStatus.TRUNCATED
							&& successfulAcquisition(acquisition, cleanup)
							&& context.status() == ContextExtractionStatus.CACHE_POLICY_BLOCKED
							&& !context.retryable()
							&& status == ResolutionStatus.SOURCE_INCOMPLETE
							&& reason == ResolutionReasonCode
									.SOURCE_CONTEXT_CACHE_REQUIRES_COMPLETE_CAPTION
							&& !retryable,
					code);
			case "SOURCE_CONTEXT_CACHE_UNAVAILABLE" -> requirePostAcquisitionCacheFailure(
					document, acquisition, cleanup, context,
					ContextExtractionStatus.CACHE_UNAVAILABLE, status, ResolutionStatus.FAILED, reason,
					ResolutionReasonCode.SOURCE_CONTEXT_CACHE_UNAVAILABLE, retryable, true);
			case "SOURCE_CONTEXT_CACHE_INTEGRITY_FAILURE" -> requirePostAcquisitionCacheFailure(
					document, acquisition, cleanup, context,
					ContextExtractionStatus.CACHE_INTEGRITY_FAILED, status, ResolutionStatus.FAILED, reason,
					ResolutionReasonCode.SOURCE_CONTEXT_CACHE_INTEGRITY_FAILURE,
					retryable, false);
			case "SOURCE_CONTEXT_CACHE_TIMED_OUT" -> requirePostAcquisitionCacheFailure(
					document, acquisition, cleanup, context,
					ContextExtractionStatus.TIMED_OUT, status, ResolutionStatus.TIMED_OUT, reason,
					ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED, retryable, true);
			default -> throw new IllegalArgumentException("unknown source-context cache reason");
		}
	}

	private static boolean currentAcquisitionOrPublicRejection(
			SourceDocument document,
			Acquisition acquisition,
			Cleanup cleanup,
			String code) {
		return document != null && document.caption().status() == CaptionStatus.COLLECTED
				&& successfulAcquisition(acquisition, cleanup)
				|| document == null && acquisition.status() == AcquisitionStatus.FAILED
						&& Objects.equals(acquisition.reasonCode(), code);
	}

	private static void requirePostAcquisitionCacheFailure(
			SourceDocument document,
			Acquisition acquisition,
			Cleanup cleanup,
			ContextExtraction context,
			ContextExtractionStatus expectedContext,
			ResolutionStatus status,
			ResolutionStatus expectedStatus,
			ResolutionReasonCode reason,
			ResolutionReasonCode expectedReason,
			boolean retryable,
			boolean expectedRetryable) {
		requireCacheTuple(document != null && document.caption().status() == CaptionStatus.COLLECTED
				&& successfulAcquisition(acquisition, cleanup)
				&& context.status() == expectedContext
				&& context.retryable() == expectedRetryable && status == expectedStatus
				&& reason == expectedReason && retryable == expectedRetryable,
				context.reasonCode());
	}

	private static boolean successfulAcquisition(
			Acquisition acquisition,
			Cleanup cleanup) {
		return acquisition.status() == AcquisitionStatus.SUCCEEDED
				&& cleanup.status() == CleanupStatus.SUCCEEDED;
	}

	private static void requireCacheTuple(boolean valid, String code) {
		if (!valid) {
			throw new IllegalArgumentException("invalid v3 cache tuple for " + code);
		}
	}

	private static void validateInheritedCacheEnvelope(
			Input input,
			Access access,
			SourceDocument document) {
		boolean documentPresent = document != null;
		boolean publicAccess = access.decision()
				== PlaceCandidateResolutionResponse.AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW;
		boolean notEvaluated = access.decision()
				== PlaceCandidateResolutionResponse.AccessDecision.NOT_EVALUATED;
		if (documentPresent != publicAccess || documentPresent == notEvaluated) {
			throw new IllegalArgumentException(
					"cache terminal document and access decision must agree");
		}
		if (documentPresent && !input.normalizedUrl().equals(document.sourceUrl())) {
			throw new IllegalArgumentException(
					"cache terminal document must remain bound to the input");
		}
	}

	private static PlaceCandidateResolutionResponse.SourceDocument v2Document(
			SourceDocument source) {
		if (source == null) {
			return null;
		}
		Provenance provenance = source.provenance();
		return new PlaceCandidateResolutionResponse.SourceDocument(
				source.sourceUrl(), source.shortcode(), source.resolvedContentType(),
				source.caption(), source.coverage(),
				new PlaceCandidateResolutionResponse.Provenance(
						provenance.method(), provenance.actorId(), provenance.configuredBuild(),
						provenance.returnedBuild(),
						PlaceResolutionContract.SOURCE_PREVIEW_PROFILE_VERSION,
						provenance.collectedAt()),
				source.previewImageUrl());
	}

	private static void validateInheritedV2(
			Input input,
			Access access,
			SourceDocument document,
			Acquisition acquisition,
			Cleanup cleanup,
			ContextExtraction context,
			CollectionContext collection,
			List<PlaceContextResolution> places,
			String proof,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			List<ResolutionWarningCode> warnings,
			boolean retryable,
			String requestId) {
		PlaceCandidateResolutionResponse.validateForV3(
				PlaceResolutionContract.SCHEMA_VERSION, requestId,
				PlaceResolutionContract.PROCESSING_POLICY, input, access, v2Document(document),
				acquisition.asV2(), cleanup.asV2(),
				new PlaceCandidateResolutionResponse.StageOutcome<>(
						PlaceCandidateResolutionResponse.ContextExtractionStatus.valueOf(
								context.status().name()),
						context.reasonCode(), context.retryable(), context.warningCodes()),
				collection, places, proof,
				PlaceCandidateResolutionResponse.ResolutionStatus.valueOf(status.name()),
				reason == null ? null
						: PlaceCandidateResolutionResponse.ResolutionReasonCode.valueOf(reason.name()),
				warnings, retryable);
	}

	private static void validateTerminal(
			ContextExtraction context,
			SourcePresentation presentation,
			List<PlaceContextResolution> places,
			String proof,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			List<ResolutionWarningCode> warnings,
			boolean retryable) {
		if (context.status().cacheTerminal()
				|| (context.reasonCode() != null
						&& context.reasonCode().startsWith("SOURCE_CONTEXT_CACHE_"))) {
			if (presentation != null || !places.isEmpty() || proof != null || !warnings.isEmpty()) {
				throw new IllegalArgumentException("cache terminal must not expose derived values");
			}
			if (context.origin() != ContextOrigin.NONE || reason == null) {
				throw new IllegalArgumentException("cache terminal requires NONE origin and a reason");
			}
		}
		if (status == ResolutionStatus.POLICY_BLOCKED
				&& context.status() != ContextExtractionStatus.CACHE_POLICY_BLOCKED) {
			throw new IllegalArgumentException("POLICY_BLOCKED requires cache policy stage");
		}
		if (context.status() == ContextExtractionStatus.CACHE_POLICY_BLOCKED && retryable) {
			throw new IllegalArgumentException("cache policy rejection is not retryable");
		}
		if (context.status() == ContextExtractionStatus.CACHE_INTEGRITY_FAILED && retryable) {
			throw new IllegalArgumentException("cache integrity failure is not retryable");
		}
		if (context.status() == ContextExtractionStatus.CACHE_UNAVAILABLE && !retryable) {
			throw new IllegalArgumentException("cache unavailable is retryable");
		}
	}

	public record SourceDocument(
			String sourceUrl,
			String shortcode,
			ResolvedContentType resolvedContentType,
			Caption caption,
			Coverage coverage,
			Provenance provenance,
			String previewImageUrl) {

		public SourceDocument {
			Objects.requireNonNull(provenance, "provenance");
			new PlaceCandidateResolutionResponse.SourceDocument(
					sourceUrl, shortcode, resolvedContentType, caption, coverage,
					new PlaceCandidateResolutionResponse.Provenance(
							provenance.method(), provenance.actorId(),
							provenance.configuredBuild(), provenance.returnedBuild(),
							PlaceResolutionContract.SOURCE_PREVIEW_PROFILE_VERSION,
							provenance.collectedAt()),
					previewImageUrl);
		}

		@Override
		public String toString() {
			return "SourceDocument[fields=<redacted>, caption=" + this.caption
					+ ", coverage=" + this.coverage + ", provenance=" + this.provenance
					+ ", previewImageUrl="
					+ (this.previewImageUrl == null ? "null" : "<redacted>") + "]";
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
			if (!"APIFY_ACTOR".equals(method)
					|| !"apify/instagram-scraper".equals(actorId)
					|| !PlaceResolutionContract.NUMERIC_BUILD_PATTERN.matcher(
							configuredBuild).matches()
					|| !PlaceResolutionContract.NUMERIC_BUILD_PATTERN.matcher(
							returnedBuild).matches()
					|| !PlaceResolutionV3Contract.SOURCE_PROFILE_VERSION.equals(profileVersion)
					|| !PlaceResolutionContract.COLLECTED_AT_PATTERN.matcher(collectedAt).matches()) {
				throw new IllegalArgumentException(
						"provenance must preserve the v3 acquisition contract");
			}
		}
	}

	public record Acquisition(
			AcquisitionStatus status,
			String reasonCode,
			boolean retryable,
			List<String> warningCodes) {

		public Acquisition {
			Objects.requireNonNull(status, "status");
			warningCodes = List.copyOf(Objects.requireNonNull(warningCodes, "warningCodes"));
			boolean publicRejection = status == AcquisitionStatus.FAILED
					&& "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED".equals(reasonCode)
					&& !retryable && warningCodes.isEmpty();
			if (!publicRejection) {
				new PlaceCandidateResolutionResponse.StageOutcome<>(
						status, reasonCode, retryable, warningCodes);
			}
		}

		PlaceCandidateResolutionResponse.StageOutcome<AcquisitionStatus> asV2() {
			return new PlaceCandidateResolutionResponse.StageOutcome<>(
					this.status, this.reasonCode, this.retryable, this.warningCodes);
		}
	}

	public record Cleanup(
			CleanupStatus status,
			String reasonCode,
			boolean retryable,
			List<String> warningCodes) {

		public Cleanup {
			new PlaceCandidateResolutionResponse.StageOutcome<>(
					status, reasonCode, retryable, warningCodes);
			warningCodes = List.copyOf(warningCodes);
		}

		PlaceCandidateResolutionResponse.StageOutcome<CleanupStatus> asV2() {
			return new PlaceCandidateResolutionResponse.StageOutcome<>(
					this.status, this.reasonCode, this.retryable, this.warningCodes);
		}
	}

	public record ContextExtraction(
			ContextExtractionStatus status,
			String reasonCode,
			boolean retryable,
			List<String> warningCodes,
			ContextOrigin origin) {

		public ContextExtraction {
			Objects.requireNonNull(status, "status");
			warningCodes = List.copyOf(Objects.requireNonNull(warningCodes, "warningCodes"));
			Objects.requireNonNull(origin, "origin");
			boolean reasonAbsent = status == ContextExtractionStatus.NOT_STARTED
					|| status == ContextExtractionStatus.SUCCEEDED;
			if (reasonAbsent != (reasonCode == null)) {
				throw new IllegalArgumentException("context reasonCode does not match status");
			}
			if (reasonCode != null) {
				PlaceResolutionContract.requireDiagnosticCode(reasonCode, "context reasonCode");
			}
			if (!warningCodes.isEmpty()) {
				throw new IllegalArgumentException("v3 context warningCodes must be empty");
			}
			if (carriesContextStatus(status) && origin == ContextOrigin.NONE) {
				throw new IllegalArgumentException("context-carrying status requires provenance");
			}
			if (!carriesContextStatus(status) && (status == ContextExtractionStatus.NOT_STARTED
					|| status == ContextExtractionStatus.DISABLED
					|| status == ContextExtractionStatus.SKIPPED || status.cacheTerminal())
					&& origin != ContextOrigin.NONE) {
				throw new IllegalArgumentException("pre-provider terminal requires NONE origin");
			}
			if (!carriesContextStatus(status) && origin == ContextOrigin.SHARED_VALIDATED_CACHE) {
				throw new IllegalArgumentException("cache hit cannot publish a provider terminal");
			}
			boolean providerTerminal = status == ContextExtractionStatus.SAFETY_BLOCKED
					|| status == ContextExtractionStatus.INVALID_OUTPUT
					|| status == ContextExtractionStatus.TIMED_OUT
					|| status == ContextExtractionStatus.RATE_LIMITED
					|| status == ContextExtractionStatus.FAILED;
			boolean cacheDeadline = status == ContextExtractionStatus.TIMED_OUT
					&& "SOURCE_CONTEXT_CACHE_TIMED_OUT".equals(reasonCode);
			if (providerTerminal && !cacheDeadline
					&& origin != ContextOrigin.GEMINI_CURRENT_REQUEST) {
				throw new IllegalArgumentException(
						"Gemini terminal requires current-request provenance");
			}
		}

		boolean carriesContext() {
			return carriesContextStatus(this.status);
		}
	}

	public record SourcePresentation(
			SourcePresentationStatus status,
			String title,
			List<SourceTag> tags) {

		public SourcePresentation {
			Objects.requireNonNull(status, "status");
			tags = List.copyOf(Objects.requireNonNull(tags, "tags"));
			if (tags.size() > 4) {
				throw new IllegalArgumentException("source tags must contain at most four values");
			}
			if (title != null) {
				requirePublicText(title, 240, "source title");
			}
			Set<String> normalized = new HashSet<>();
			for (SourceTag tag : tags) {
				String key = tag.type().name() + "\u0000"
						+ tag.text().strip().toLowerCase(java.util.Locale.ROOT);
				if (!normalized.add(key)) {
					throw new IllegalArgumentException("source tags must be normalized-unique");
				}
			}
			boolean available = title != null || !tags.isEmpty();
			if (available != (status == SourcePresentationStatus.AVAILABLE)) {
				throw new IllegalArgumentException("source presentation status is derived");
			}
		}

		@Override
		public String toString() {
			return "SourcePresentation[status=" + this.status + ", values=<redacted>, tagCount="
					+ this.tags.size() + "]";
		}
	}

	public record SourceTag(SourceTagType type, String text) {

		public SourceTag {
			Objects.requireNonNull(type, "type");
			requirePublicText(text, 64, "source tag text");
		}

		@Override
		public String toString() {
			return "SourceTag[type=" + this.type + ", text=<redacted>]";
		}
	}

	public enum SourcePresentationStatus { AVAILABLE, NOT_STATED }
	public enum SourceTagType { CATEGORY, REGION, THEME, USE_CASE }
	public enum ContextOrigin { GEMINI_CURRENT_REQUEST, SHARED_VALIDATED_CACHE, NONE }

	public enum ContextExtractionStatus {
		NOT_STARTED, SUCCEEDED, PARTIAL, NO_CANDIDATE, SAFETY_BLOCKED, INVALID_OUTPUT,
		DISABLED, TIMED_OUT, RATE_LIMITED, FAILED, SKIPPED,
		CACHE_POLICY_BLOCKED, CACHE_UNAVAILABLE, CACHE_INTEGRITY_FAILED;

		boolean cacheTerminal() {
			return this == CACHE_POLICY_BLOCKED || this == CACHE_UNAVAILABLE
					|| this == CACHE_INTEGRITY_FAILED;
		}
	}

	public enum ResolutionStatus {
		READY, PARTIAL, SOURCE_INCOMPLETE, NO_CANDIDATE, DISABLED, BUSY, SAFETY_BLOCKED,
		INVALID_OUTPUT, TIMED_OUT, RATE_LIMITED, FAILED, POLICY_BLOCKED
	}

	public enum ResolutionReasonCode {
		DECLARED_COUNT_SHORTFALL, DECLARED_COUNT_CONFLICT, MIXED_PLACE_RESULTS,
		CAPTION_NOT_FOUND, PLACE_NAMES_MISSING, QUERY_TOO_LONG, NO_PLACE_EVIDENCE,
		NO_MATCHING_CANDIDATE, FEATURE_DISABLED, PROVIDER_DISABLED,
		PROVIDER_CONFIGURATION_INVALID, CONCURRENCY_LIMITED, GEMINI_SAFETY_BLOCKED,
		EVIDENCE_MISMATCH, GEMINI_OUTPUT_LIMIT, GEMINI_INVALID_JSON,
		GEMINI_SCHEMA_MISMATCH, GEMINI_UNEXPECTED_RESPONSE, PROVIDER_RESPONSE_TOO_LARGE,
		REQUEST_DEADLINE_EXCEEDED, APIFY_RUN_TIMED_OUT, GEMINI_TIMED_OUT, KAKAO_TIMED_OUT,
		APIFY_RATE_LIMITED, GEMINI_RATE_LIMITED, KAKAO_RATE_LIMITED, ACQUISITION_FAILED,
		UPSTREAM_UNAVAILABLE, KAKAO_FAILED, PROVIDER_CLEANUP_FAILED,
		PROVIDER_CLEANUP_UNCONFIRMED, SOURCE_CONTEXT_CACHE_DISABLED,
		SOURCE_CONTEXT_CACHE_NOT_READY, SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED,
		SOURCE_CONTEXT_CACHE_REQUIRES_COMPLETE_CAPTION, SOURCE_CONTEXT_CACHE_UNAVAILABLE,
		SOURCE_CONTEXT_CACHE_INTEGRITY_FAILURE, SOURCE_CONTEXT_CACHE_TIMED_OUT
	}

	private static boolean carriesContextStatus(ContextExtractionStatus status) {
		return status == ContextExtractionStatus.SUCCEEDED
				|| status == ContextExtractionStatus.PARTIAL
				|| status == ContextExtractionStatus.NO_CANDIDATE;
	}

	private static void requirePublicText(String value, int maximumBytes, String field) {
		PlaceResolutionContract.requireNonblank(value, field);
		if (!value.equals(value.strip())
				|| value.getBytes(StandardCharsets.UTF_8).length > maximumBytes) {
			throw new IllegalArgumentException(field + " exceeds its public bounds");
		}
		for (int index = 0; index < value.length();) {
			int codePoint = value.codePointAt(index);
			int type = Character.getType(codePoint);
			if (codePoint == '#' || type == Character.CONTROL || type == Character.FORMAT
					|| type == Character.OTHER_SYMBOL) {
				throw new IllegalArgumentException(field + " contains forbidden text");
			}
			index += Character.charCount(codePoint);
		}
	}
}
