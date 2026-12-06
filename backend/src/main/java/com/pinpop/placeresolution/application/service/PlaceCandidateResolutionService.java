package com.pinpop.placeresolution.application.service;

import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.TikTokCaption;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics;


import com.pinpop.extraction.application.port.in.CurrentPublicSource;
import com.pinpop.extraction.application.port.in.AcquireCurrentPublicDocumentUseCase;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionProgressObserver;
import com.pinpop.placeresolution.application.port.in.SourcePipelineObserver;
import com.pinpop.providerconcurrency.application.port.in.VerifiedDirectSourceAdmission;

import java.time.Duration;
import java.time.Instant;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

import com.pinpop.extraction.application.port.in.CaptionAcquisitionProfile;
import com.pinpop.extraction.application.port.in.AuthorizeDerivedPersistenceUseCase;
import com.pinpop.extraction.application.port.in.DerivedPersistenceAuthorization;
import com.pinpop.extraction.application.port.in.NormalizeInstagramUrlUseCase;
import com.pinpop.extraction.application.port.in.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionPreflightResult;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionResult;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionUseCase;
import com.pinpop.extraction.application.port.in.PreviewInputFailure;
import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.ContextOrigin;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionV3Contract;
import com.pinpop.placeresolution.application.port.in.PrepareAsyncPlaceCandidatesUseCase;
import com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution;
import com.pinpop.placeresolution.application.port.in.CheckSourceContextCacheReadinessUseCase;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Access;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.AccessDecision;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.AcquisitionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CandidateRegionMatch;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CleanupStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CollectionContext;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.LookupWarningCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceContextResolution;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceLookupReasonCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceLookupResult;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceLookupStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.RejectionReasonCounts;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionReasonCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionWarningCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.StageOutcome;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesUseCase;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesV2UseCase;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesV2Result;
import com.pinpop.placeresolution.application.port.in.SourceContextCacheIdentityUseCase;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtraction;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtractionCommand;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtractionResult;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionCounts;
import com.pinpop.placeresolution.application.port.out.context.PlaceContext;
import com.pinpop.placeresolution.application.port.out.context.SourceContextExtraction;
import com.pinpop.placeresolution.application.port.out.context.SourceContextExtractionResult;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.application.port.out.context.SourceContextDigests;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCache;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheKey;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheRecord;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheWrite;
import com.pinpop.placeresolution.application.port.out.lookup.ObservationRetentionPolicy;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupCommand;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupFailure;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupSelection;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceObservation;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofClaims;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofIssueResult;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofIssuer;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofClaimsV2;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV2Issuer;
import com.pinpop.placeresolution.domain.region.EffectiveRegionResolverV1;
import com.pinpop.placeresolution.domain.region.RegionMatchPolicyV1;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.StageLease;
import com.pinpop.providerconcurrency.application.port.in.StageBypassCommand;
import com.pinpop.providerconcurrency.application.port.in.StageBypassReason;

/**
 * Orchestrates one transient place resolution without owning HTTP, provider transport or config
 * binding. Every external stage is admitted in the approved order and all live work remains
 * bounded by one monotonic request deadline.
 */
public final class PlaceCandidateResolutionService
		implements ResolvePlaceCandidatesUseCase, ResolvePlaceCandidatesV2UseCase,
		PrepareAsyncPlaceCandidatesUseCase {

	private com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics diagnostics =
			com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.NONE;
	private com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot.Extraction diagnosticExtraction;

	public PlaceCandidateResolutionService withDiagnostics(
			com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics diagnostics,
			com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot.Extraction extraction) {
		this.diagnostics = Objects.requireNonNull(diagnostics);
		this.diagnosticExtraction = Objects.requireNonNull(extraction);
		return this;
	}

	private static final RejectionReasonCounts NO_REJECTIONS =
			new RejectionReasonCounts(0, 0, 0, 0, 0, 0);

	private static final Duration CANCELLATION_OBSERVATION_INTERVAL = Duration.ofMillis(10);

	private static final PlaceSaveProofIssuer UNAVAILABLE_PROOF_ISSUER = input ->
			new PlaceSaveProofIssueResult.Unavailable(
					PlaceSaveProofIssueResult.Reason.CAPABILITY_UNAVAILABLE);

	private final PlaceResolutionRuntimePolicy runtimePolicy;
	private final NormalizeInstagramUrlUseCase normalizeInstagramUrl;
	private final CheckModelInferenceReadinessUseCase modelReadiness;
	private final OpenCaptionAcquisitionUseCase captionAcquisition;
	private final CollectionContextExtraction contextExtraction;
	private final KakaoLookupDispatcher lookupDispatcher;
	private final ProviderConcurrencyCoordinator concurrency;
	private final PlaceSaveProofIssuer proofIssuer;
	private final LongSupplier nanoTime;
	private AuthorizeDerivedPersistenceUseCase derivedAuthorization;
	private CheckSourceContextCacheReadinessUseCase cacheReadiness;
	private SourceContextExtraction sourceContextExtraction;
	private SourceContextCacheIdentityUseCase cacheIdentity;
	private SourceContextCache sourceContextCache;
    private com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights cacheFlights;
    private boolean cacheFlightsEnabled;
    private long cacheFlightWaitMillis = 20_000;

    public PlaceCandidateResolutionService withCacheFlights(
            com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights flights,
            boolean enabled, long waitMillis) {
        if(waitMillis < 1 || waitMillis > 120_000) throw new IllegalArgumentException("flight wait must be 1..120000 ms");
        this.cacheFlights=flights; this.cacheFlightsEnabled=enabled; this.cacheFlightWaitMillis=waitMillis;
        return this;
    }
	private PlaceSaveProofV2Issuer proofV2Issuer;
	private final Clock clock;
	private final ThreadLocal<AsyncPreparation> asyncPreparation = new ThreadLocal<>();

	public PlaceCandidateResolutionService(
			PlaceResolutionRuntimePolicy runtimePolicy,
			NormalizeInstagramUrlUseCase normalizeInstagramUrl,
			CheckModelInferenceReadinessUseCase modelReadiness,
			OpenCaptionAcquisitionUseCase captionAcquisition,
			CollectionContextExtraction contextExtraction,
			KakaoLookupDispatcher lookupDispatcher,
			ProviderConcurrencyCoordinator concurrency) {
		this(runtimePolicy, normalizeInstagramUrl, modelReadiness, captionAcquisition,
				contextExtraction, lookupDispatcher, concurrency,
				UNAVAILABLE_PROOF_ISSUER, System::nanoTime);
	}

	public PlaceCandidateResolutionService(
			PlaceResolutionRuntimePolicy runtimePolicy,
			NormalizeInstagramUrlUseCase normalizeInstagramUrl,
			CheckModelInferenceReadinessUseCase modelReadiness,
			OpenCaptionAcquisitionUseCase captionAcquisition,
			CollectionContextExtraction contextExtraction,
			KakaoLookupDispatcher lookupDispatcher,
			ProviderConcurrencyCoordinator concurrency,
			PlaceSaveProofIssuer proofIssuer) {
		this(runtimePolicy, normalizeInstagramUrl, modelReadiness, captionAcquisition,
				contextExtraction, lookupDispatcher, concurrency, proofIssuer, System::nanoTime);
	}

	PlaceCandidateResolutionService(
			PlaceResolutionRuntimePolicy runtimePolicy,
			NormalizeInstagramUrlUseCase normalizeInstagramUrl,
			CheckModelInferenceReadinessUseCase modelReadiness,
			OpenCaptionAcquisitionUseCase captionAcquisition,
			CollectionContextExtraction contextExtraction,
			KakaoLookupDispatcher lookupDispatcher,
			ProviderConcurrencyCoordinator concurrency,
			LongSupplier nanoTime) {
		this(runtimePolicy, normalizeInstagramUrl, modelReadiness, captionAcquisition,
				contextExtraction, lookupDispatcher, concurrency,
				UNAVAILABLE_PROOF_ISSUER, nanoTime);
	}

	PlaceCandidateResolutionService(
			PlaceResolutionRuntimePolicy runtimePolicy,
			NormalizeInstagramUrlUseCase normalizeInstagramUrl,
			CheckModelInferenceReadinessUseCase modelReadiness,
			OpenCaptionAcquisitionUseCase captionAcquisition,
			CollectionContextExtraction contextExtraction,
			KakaoLookupDispatcher lookupDispatcher,
			ProviderConcurrencyCoordinator concurrency,
			PlaceSaveProofIssuer proofIssuer,
			LongSupplier nanoTime) {
		this.runtimePolicy = Objects.requireNonNull(runtimePolicy, "runtimePolicy");
		this.normalizeInstagramUrl = Objects.requireNonNull(
				normalizeInstagramUrl, "normalizeInstagramUrl");
		this.modelReadiness = Objects.requireNonNull(modelReadiness, "modelReadiness");
		this.captionAcquisition = Objects.requireNonNull(captionAcquisition, "captionAcquisition");
		this.contextExtraction = Objects.requireNonNull(contextExtraction, "contextExtraction");
		this.lookupDispatcher = Objects.requireNonNull(lookupDispatcher, "lookupDispatcher");
		this.concurrency = Objects.requireNonNull(concurrency, "concurrency");
		this.proofIssuer = Objects.requireNonNull(proofIssuer, "proofIssuer");
		this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
		this.derivedAuthorization = null;
		this.cacheReadiness = () -> false;
		this.sourceContextExtraction = null;
		this.cacheIdentity = null;
		this.sourceContextCache = null;
		this.proofV2Issuer = null;
		this.clock = Clock.systemUTC();
	}

	public PlaceCandidateResolutionService(
			PlaceResolutionRuntimePolicy runtimePolicy,
			NormalizeInstagramUrlUseCase normalizeInstagramUrl,
			CheckModelInferenceReadinessUseCase modelReadiness,
			OpenCaptionAcquisitionUseCase captionAcquisition,
			CollectionContextExtraction contextExtraction,
			KakaoLookupDispatcher lookupDispatcher,
			ProviderConcurrencyCoordinator concurrency,
			PlaceSaveProofIssuer proofIssuer,
			AuthorizeDerivedPersistenceUseCase derivedAuthorization,
			CheckSourceContextCacheReadinessUseCase cacheReadiness,
			SourceContextExtraction sourceContextExtraction,
			SourceContextCacheIdentityUseCase cacheIdentity,
			SourceContextCache sourceContextCache,
			PlaceSaveProofV2Issuer proofV2Issuer) {
		this(runtimePolicy, normalizeInstagramUrl, modelReadiness, captionAcquisition,
				contextExtraction, lookupDispatcher, concurrency, proofIssuer, System::nanoTime);
		configureV2(derivedAuthorization, cacheReadiness, sourceContextExtraction,
				cacheIdentity, sourceContextCache, proofV2Issuer);
	}

	PlaceCandidateResolutionService(
			PlaceResolutionRuntimePolicy runtimePolicy,
			NormalizeInstagramUrlUseCase normalizeInstagramUrl,
			CheckModelInferenceReadinessUseCase modelReadiness,
			OpenCaptionAcquisitionUseCase captionAcquisition,
			CollectionContextExtraction contextExtraction,
			KakaoLookupDispatcher lookupDispatcher,
			ProviderConcurrencyCoordinator concurrency,
			PlaceSaveProofIssuer proofIssuer,
			AuthorizeDerivedPersistenceUseCase derivedAuthorization,
			CheckSourceContextCacheReadinessUseCase cacheReadiness,
			SourceContextExtraction sourceContextExtraction,
			SourceContextCacheIdentityUseCase cacheIdentity,
			SourceContextCache sourceContextCache,
			PlaceSaveProofV2Issuer proofV2Issuer,
			LongSupplier nanoTime) {
		this(runtimePolicy, normalizeInstagramUrl, modelReadiness, captionAcquisition,
				contextExtraction, lookupDispatcher, concurrency, proofIssuer, nanoTime);
		configureV2(derivedAuthorization, cacheReadiness, sourceContextExtraction,
				cacheIdentity, sourceContextCache, proofV2Issuer);
	}

	private void configureV2(
			AuthorizeDerivedPersistenceUseCase derivedAuthorization,
			CheckSourceContextCacheReadinessUseCase cacheReadiness,
			SourceContextExtraction sourceContextExtraction,
			SourceContextCacheIdentityUseCase cacheIdentity,
			SourceContextCache sourceContextCache,
			PlaceSaveProofV2Issuer proofV2Issuer) {
		this.derivedAuthorization = Objects.requireNonNull(
				derivedAuthorization, "derivedAuthorization");
		this.cacheReadiness = Objects.requireNonNull(cacheReadiness, "cacheReadiness");
		this.sourceContextExtraction = Objects.requireNonNull(
				sourceContextExtraction, "sourceContextExtraction");
		this.cacheIdentity = Objects.requireNonNull(cacheIdentity, "cacheIdentity");
		this.sourceContextCache = sourceContextCache;
		this.proofV2Issuer = proofV2Issuer;
	}

	@Override
	public PreparedAsyncPlaceCandidateResolution prepare(ResolvePlaceCandidatesCommand command) {
		Objects.requireNonNull(command, "command");
		if (this.asyncPreparation.get() != null) {
			throw new IllegalStateException("nested async preparation is not supported");
		}
		AsyncPreparation preparation = new AsyncPreparation();
		this.asyncPreparation.set(preparation);
		try {
			ResolvePlaceCandidatesV2Result result = resolveV2(command);
			PreparedAsyncPlaceCandidateResolution.SnapshotReference reference = null;
			if (preparation.winner != null
					&& result instanceof ResolvePlaceCandidatesV2Result.Resolved resolved
					&& resolved.response().document() != null) {
				SourceContextDigests digests = preparation.winner.digests();
				reference = new PreparedAsyncPlaceCandidateResolution.SnapshotReference(
						preparation.winner.snapshotId(),
						digests.sourceContentSha256(),
						digests.extractionContractSha256(),
						digests.extractionOutputSha256(),
						digests.canonicalOutputJson(),
						Instant.parse(resolved.response().document().provenance().collectedAt()));
			}
			if (!(result instanceof ResolvePlaceCandidatesV2Result.Resolved resolved)) {
				return new PreparedAsyncPlaceCandidateResolution(
						PreparedAsyncPlaceCandidateResolution.Outcome.RESULT_INVALID,
						false, null, null);
			}
			PlaceCandidateResolutionResponseV3 response = resolved.response();
			if (reference != null && proofEligibleV3(response.status(), response.places())) {
				return new PreparedAsyncPlaceCandidateResolution(
						PreparedAsyncPlaceCandidateResolution.Outcome.READY,
						response.retryable(), asyncSelection(response), reference);
			}
			return new PreparedAsyncPlaceCandidateResolution(
						asyncOutcome(response), response.retryable(), null, null);
		}
		finally {
			this.asyncPreparation.remove();
		}
	}

	private static PreparedAsyncPlaceCandidateResolution.Selection asyncSelection(
			PlaceCandidateResolutionResponseV3 response) {
		var document = Objects.requireNonNull(response.document(), "async document");
		String title = response.sourcePresentation() == null
				? null : response.sourcePresentation().title();
		if (title == null || title.codePointCount(0, title.length()) > 200) {
			title = "공유한 장소";
		}
		List<String> tags = response.sourcePresentation() == null ? List.of()
				: response.sourcePresentation().tags().stream()
						.map(PlaceCandidateResolutionResponseV3.SourceTag::text)
						.filter(value -> value.codePointCount(0, value.length()) <= 30)
						.distinct().limit(3).toList();
		var source = new PreparedAsyncPlaceCandidateResolution.Source(
				"INSTAGRAM", response.input().normalizedUrl(),
				document.resolvedContentType().name(), document.previewImageUrl(), title, tags);
		List<PreparedAsyncPlaceCandidateResolution.Place> places = response.places().stream()
				.map(place -> {
					List<PreparedAsyncPlaceCandidateResolution.Candidate> candidates =
							place.lookup().candidates().stream().map(candidate ->
									new PreparedAsyncPlaceCandidateResolution.Candidate(
											place.placeContextId() + ":kakao:"
													+ candidate.providerPlaceId(),
											candidate.provider(), candidate.providerPlaceId(),
											candidate.placeName(), candidate.categoryName(),
											candidate.categoryGroupCode(), candidate.categoryGroupName(),
											candidate.phone(), candidate.addressName(),
											candidate.roadAddressName(), candidate.longitude(),
											candidate.latitude(), candidate.placeUrl(),
											candidate.providerRank(),
											candidate.regionMatch() == CandidateRegionMatch.VERIFIED
													? "VERIFIED" : "UNKNOWN"))
									.toList();
					String status = !candidates.isEmpty() ? "CANDIDATES"
							: switch (place.lookup().status()) {
								case TIMED_OUT, RATE_LIMITED, FAILED -> "UNAVAILABLE";
								default -> "NO_CANDIDATE";
							};
					return new PreparedAsyncPlaceCandidateResolution.Place(
							place.placeContextId(), place.placeName().value(), status, candidates);
				}).toList();
		return new PreparedAsyncPlaceCandidateResolution.Selection(source, places);
	}

	private static PreparedAsyncPlaceCandidateResolution.Outcome asyncOutcome(
			PlaceCandidateResolutionResponseV3 response) {
		if (response.status() == PlaceCandidateResolutionResponseV3.ResolutionStatus.NO_CANDIDATE
				|| response.status()
						== PlaceCandidateResolutionResponseV3.ResolutionStatus.SOURCE_INCOMPLETE) {
			return PreparedAsyncPlaceCandidateResolution.Outcome.NO_CANDIDATE;
		}
		if (response.document() == null
				|| response.acquisition().status() != AcquisitionStatus.SUCCEEDED) {
			return PreparedAsyncPlaceCandidateResolution.Outcome.SOURCE_UNAVAILABLE;
		}
		if (response.contextExtraction().status()
				!= PlaceCandidateResolutionResponseV3.ContextExtractionStatus.SUCCEEDED
				&& response.contextExtraction().status()
						!= PlaceCandidateResolutionResponseV3.ContextExtractionStatus.PARTIAL
				&& response.contextExtraction().status()
						!= PlaceCandidateResolutionResponseV3.ContextExtractionStatus.NO_CANDIDATE) {
			return PreparedAsyncPlaceCandidateResolution.Outcome.EXTRACTION_UNAVAILABLE;
		}
		if (response.places().stream().anyMatch(place ->
				place.lookup().status() == PlaceLookupStatus.TIMED_OUT
						|| place.lookup().status() == PlaceLookupStatus.RATE_LIMITED
						|| place.lookup().status() == PlaceLookupStatus.FAILED)) {
			return PreparedAsyncPlaceCandidateResolution.Outcome.PLACE_PROVIDER_UNAVAILABLE;
		}
		// Evidence warnings can keep the synchronous root PARTIAL even when every
		// eligible lookup completed with no match. This is an empty result, not a
		// malformed result; do not hide provider failures or incomplete lookups.
		if (response.status() == PlaceCandidateResolutionResponseV3.ResolutionStatus.PARTIAL
				&& !response.places().isEmpty()
				&& response.places().stream().allMatch(place ->
						place.lookup().candidates().isEmpty()
								&& (place.lookup().status() == PlaceLookupStatus.NO_CANDIDATE
										|| place.lookup().status() == PlaceLookupStatus.SOURCE_INCOMPLETE))) {
			return PreparedAsyncPlaceCandidateResolution.Outcome.NO_CANDIDATE;
		}
		return PreparedAsyncPlaceCandidateResolution.Outcome.RESULT_INVALID;
	}

	@Override
	public ResolvePlaceCandidatesResult resolve(ResolvePlaceCandidatesCommand command) {
		Objects.requireNonNull(command, "command");
		long overallDeadline = saturatedAdd(
				this.nanoTime.getAsLong(), command.requestBudget().toNanos());
		NormalizeInstagramUrlUseCase.Result normalized =
				this.normalizeInstagramUrl.normalize(command.rawUrl());
		if (normalized instanceof NormalizeInstagramUrlUseCase.Rejected rejected) {
			return new ResolvePlaceCandidatesResult.Rejected(inputFailure(rejected.problemCode()));
		}
		NormalizedInstagramUrl target =
				((NormalizeInstagramUrlUseCase.Accepted) normalized).target();
		var input = PlaceResolutionProjectionMapper.input(target);

		if (!this.runtimePolicy.resolutionEnabled()) {
			return resolved(preflightResponse(
					command.requestId(), input, contextNotStarted(),
					ResolutionStatus.DISABLED, ResolutionReasonCode.FEATURE_DISABLED, false));
		}
		if (deadlineReached(command, overallDeadline)) {
			return resolved(deadlineResponse(command.requestId(), initial(input), contextNotStarted()));
		}

		ModelInferenceReadiness readiness = this.modelReadiness.check();
		if (readiness instanceof ModelInferenceReadiness.NotReady notReady) {
			boolean disabled = notReady.reason()
					== ModelInferenceReadiness.NotReady.Reason.DISABLED;
			return resolved(preflightResponse(
					command.requestId(),
					input,
					contextDisabled(disabled ? "GEMINI_DISABLED"
							: "GEMINI_CONFIGURATION_INVALID"),
					ResolutionStatus.DISABLED,
					disabled ? ResolutionReasonCode.PROVIDER_DISABLED
							: ResolutionReasonCode.PROVIDER_CONFIGURATION_INVALID,
					false));
		}
		if (deadlineReached(command, overallDeadline)) {
			return resolved(deadlineResponse(command.requestId(), initial(input), contextNotStarted()));
		}
		if (!this.runtimePolicy.kakaoEnabled() || !this.runtimePolicy.kakaoConfigured()) {
			return resolved(preflightResponse(
					command.requestId(), input, contextNotStarted(), ResolutionStatus.DISABLED,
					this.runtimePolicy.kakaoEnabled()
							? ResolutionReasonCode.PROVIDER_CONFIGURATION_INVALID
							: ResolutionReasonCode.PROVIDER_DISABLED,
					false));
		}
		OpenCaptionAcquisitionPreflightResult providerReadiness =
				this.captionAcquisition.preflight(target);
		if (providerReadiness instanceof OpenCaptionAcquisitionPreflightResult.Rejected rejected) {
			if (rejected.acquisition().status()
					== com.pinpop.extraction.application.port.in.AcquisitionStatus.NOT_STARTED) {
				throw new IllegalStateException(
						"place-resolution readiness diverged after model preflight");
			}
			var rejectedAcquisition = new PlaceResolutionProjectionMapper.Acquired(
					input,
					new Access(AccessDecision.NOT_EVALUATED,
							PlaceResolutionContract.ACCESS_POLICY_VERSION),
					null,
					PlaceResolutionProjectionMapper.acquisition(rejected.acquisition()),
					PlaceResolutionProjectionMapper.cleanup(rejected.cleanup()));
			return resolved(projectRejectedAcquisition(command.requestId(), rejectedAcquisition));
		}

		AdmissionResult admitted = this.concurrency.acquireRequest(new RequestAdmissionCommand(
				ProviderRoute.PLACE_RESOLUTION,
				overallDeadline,
				command.cancellation()::isCancelled));
		if (admitted instanceof AdmissionResult.Rejected rejected) {
			if (rejected.outcome() == AdmissionOutcome.QUEUE_FULL) {
				return resolved(preflightResponse(
						command.requestId(), input, contextNotStarted(), ResolutionStatus.BUSY,
						ResolutionReasonCode.CONCURRENCY_LIMITED, true));
			}
			return resolved(deadlineResponse(
					command.requestId(), initial(input), contextNotStarted()));
		}

		AdmissionLease admission = ((AdmissionResult.Granted) admitted).lease();
		var requestCancellation = command.cancellation();
		try (admission) {
		try {
		command = new ResolvePlaceCandidatesCommand(
				command.requestId(), command.rawUrl(),
				() -> requestCancellation.isCancelled()
						|| admission.isCancellationRequested(),
				command.requestBudget(), command.stageObserver(), command.progressObserver(), command.pipelineObserver());

		command.progressObserver().observed(com.pinpop.placeresolution.application.port.in.PlaceResolutionProgressObserver.Stage.COLLECTING_SOURCE);
		Duration acquisitionBudget = providerBudget(overallDeadline);
		if (acquisitionBudget.isZero()) {
			return resolved(deadlineResponse(command.requestId(), initial(input), contextNotStarted()));
		}
		OpenCaptionAcquisitionResult opened;
        long apifyStarted = this.nanoTime.getAsLong();
		try {
			opened = this.captionAcquisition.open(new OpenCaptionAcquisitionCommand(
					command.requestId(), target, acquisitionBudget,
					() -> requestCancellation.isCancelled()
							|| admission.isCancellationRequested()
							|| deadlineExpired(overallDeadline),
					admission,
					CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2));
		}
		catch (CancellationException exception) {
			return resolved(deadlineResponse(command.requestId(), initial(input), contextNotStarted()));
		}
        finally { stage(command, ResolvePlaceCandidatesCommand.StageObserver.Stage.APIFY, apifyStarted); }
		if (opened instanceof OpenCaptionAcquisitionResult.Rejected rejected) {
			return resolved(projectRejectedAcquisition(
					command.requestId(), PlaceResolutionProjectionMapper.acquired(rejected)));
		}

		try (var session = ((OpenCaptionAcquisitionResult.Open) opened).session()) {
			var acquired = PlaceResolutionProjectionMapper.acquired(session.result());
			if (deadlineReached(command, overallDeadline)) {
				return resolved(deadlineResponse(command.requestId(), acquired, contextNotStarted()));
			}
			if (acquired.acquisition().status() != AcquisitionStatus.SUCCEEDED) {
				return resolved(projectAcquiredFailure(command.requestId(), acquired));
			}
			if (acquired.cleanup().status() == CleanupStatus.FAILED) {
				String reason = acquired.cleanup().reasonCode();
				return resolved(response(
						command.requestId(), acquired, skippedContext(reason), null, List.of(),
						ContextExtractionCounts.empty(), ResolutionStatus.FAILED,
						ResolutionReasonCode.valueOf(reason), false));
			}
			if (!readyForContext(acquired)) {
				return resolved(response(
						command.requestId(), acquired, skippedContext("CAPTION_NOT_FOUND"),
						null, List.of(), ContextExtractionCounts.empty(),
						ResolutionStatus.SOURCE_INCOMPLETE,
						ResolutionReasonCode.CAPTION_NOT_FOUND, false));
			}

			command.progressObserver().observed(com.pinpop.placeresolution.application.port.in.PlaceResolutionProgressObserver.Stage.ORGANIZING_PLACES);
			Duration contextBudget = cappedProviderBudget(
					overallDeadline, PlaceResolutionContract.CONTEXT_DEADLINE);
			if (contextBudget.isZero()) {
				return resolved(deadlineResponse(command.requestId(), acquired, contextNotStarted()));
			}
            long geminiStarted = this.nanoTime.getAsLong();
			CollectionContextExtractionResult extracted;
            try { extracted = this.contextExtraction.extract(
					new CollectionContextExtractionCommand(
							command.requestId(), acquired.document().caption().text(),
							new ModelInferenceContext(
									((ModelInferenceReadiness.Ready) readiness).session()),
							contextBudget,
							() -> requestCancellation.isCancelled()
									|| admission.isCancellationRequested()
									|| deadlineExpired(overallDeadline),
							admission));
            } finally { stage(command, ResolvePlaceCandidatesCommand.StageObserver.Stage.GEMINI, geminiStarted); }
			var contextStage = PlaceResolutionProjectionMapper.contextStage(extracted);
			if (terminalContext(contextStage.status())) {
				return resolved(response(
						command.requestId(), acquired, contextStage, null, List.of(),
						extracted.counts(), ResolutionStatus.valueOf(contextStage.status().name()),
						ResolutionReasonCode.valueOf(contextStage.reasonCode()),
						contextStage.retryable()));
			}

			CollectionContext collection =
					PlaceResolutionProjectionMapper.collectionContext(extracted.collectionContext());
			if (deadlineReached(command, overallDeadline)) {
				List<WorkingPlace> timedOutPlaces = extracted.places().isEmpty()
						? List.of()
						: preparePlaces(extracted.places(), extracted.collectionContext());
				return resolved(response(
						command.requestId(), acquired, contextStage, collection,
						projectPlaces(timedOutPlaces), extracted.counts(),
						ResolutionStatus.TIMED_OUT,
						ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED, true));
			}
			if (extracted.places().isEmpty()) {
				boolean declaredCollection = collection.declaredPlaceCount().value() != null
						&& collection.declaredPlaceCount().value() >= 2;
				return resolved(response(
						command.requestId(), acquired, contextStage, collection, List.of(),
						extracted.counts(),
						declaredCollection ? ResolutionStatus.SOURCE_INCOMPLETE
								: ResolutionStatus.NO_CANDIDATE,
						declaredCollection ? ResolutionReasonCode.PLACE_NAMES_MISSING
								: ResolutionReasonCode.NO_PLACE_EVIDENCE,
						false));
			}

			command.progressObserver().observed(com.pinpop.placeresolution.application.port.in.PlaceResolutionProgressObserver.Stage.CHECKING_LOCATIONS);
			List<WorkingPlace> working = preparePlaces(
					extracted.places(), extracted.collectionContext());
			List<WorkingPlace> eligible = working.stream()
					.filter(WorkingPlace::lookupEligible).toList();
			if (eligible.isEmpty()) {
				return resolved(response(
						command.requestId(), acquired, contextStage, collection,
						projectPlaces(working), extracted.counts(),
						ResolutionStatus.SOURCE_INCOMPLETE,
						ResolutionReasonCode.QUERY_TOO_LONG, false));
			}

			LookupBatch batch = executeLookups(command, overallDeadline, working, admission);
			if (batch.overallDeadlineExceeded()) {
				return resolved(response(
						command.requestId(), acquired, contextStage, collection,
						projectPlaces(batch.places()), extracted.counts(),
						ResolutionStatus.TIMED_OUT,
						ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED, true));
			}
			RootOutcome root = projectRoot(extracted, batch.places());
			return resolved(response(
					command.requestId(), acquired, contextStage, collection,
					projectPlaces(batch.places()), extracted.counts(),
					root.status(), root.reason(), root.retryable()));
		}
		}
		finally {
			if (requestCancellation.isCancelled()
					|| admission.isCancellationRequested()
					|| deadlineExpired(overallDeadline)
					|| Thread.currentThread().isInterrupted()) {
				this.concurrency.recordCancellationResidual(admission);
			}
		}
		}
	}

	@Override
	public ResolvePlaceCandidatesV2Result resolveV2(ResolvePlaceCandidatesCommand command) {
        return resolveSource(command, new SourceResolutionMode<ResolvePlaceCandidatesV2Result>() {
            public SourceContextCacheIdentityUseCase identity() { return cacheIdentity; }
            public SourceContextExtraction extraction() { return sourceContextExtraction; }
            public SourceContextSnapshot.Extraction extractionMetadata() { return diagnosticExtraction; }
            public ResolvePlaceCandidatesV2Result rejected(ResolvePlaceCandidatesResult.InputFailure failure) {
                return new ResolvePlaceCandidatesV2Result.Rejected(failure);
            }
            public ResolvePlaceCandidatesV2Result terminal(PlaceCandidateResolutionResponseV3 response) { return resolvedV2(response); }
            public ResolvePlaceCandidatesV2Result winner(ResolvePlaceCandidatesCommand active, long deadline,
                    PlaceResolutionProjectionMapper.Acquired acquired, String caption, SourceContextCacheRecord record,
                    ContextOrigin origin, AdmissionLease admission) {
                return resolvedV2(resolveWinner(active, deadline, acquired, caption, record, origin, admission));
            }
        });
    }

	interface SourceResolutionMode<R> {
        default RequestAdmissionCommand.CallBudgetPolicy callBudgetPolicy() { return RequestAdmissionCommand.CallBudgetPolicy.LEGACY; }
        default boolean enabled() { return true; }
        default boolean ready() { return true; }
        SourceContextCacheIdentityUseCase identity();
        SourceContextExtraction extraction();
        SourceContextSnapshot.Extraction extractionMetadata();
        R rejected(ResolvePlaceCandidatesResult.InputFailure failure);
        R terminal(PlaceCandidateResolutionResponseV3 response);
        default R winner(ResolvePlaceCandidatesCommand command, long deadline, PlaceResolutionProjectionMapper.Acquired acquired,
                String caption, SourceContextCacheRecord record, ContextOrigin origin, AdmissionLease admission) { throw new IllegalStateException("legacy source projection unavailable"); }
        default R currentWinner(ResolvePlaceCandidatesCommand command, long deadline, CurrentPublicSource source,
                PlaceResolutionProjectionMapper.Acquired legacy, String caption, SourceContextCacheRecord record, ContextOrigin origin, AdmissionLease admission) {
            if(legacy==null)throw new IllegalStateException("direct source cannot enter a synchronous adapter");
            return winner(command,deadline,legacy,caption,record,origin,admission);
        }
        default R currentWinner(ResolvePlaceCandidatesCommand command, long deadline, CurrentPublicSource source,
                PlaceResolutionProjectionMapper.Acquired legacy, String caption, SourceContextCacheRecord record, ContextOrigin origin,
                AdmissionLease admission, PlaceExtractionDiagnostics.Capture diagnostic) {
            return currentWinner(command,deadline,source,legacy,caption,record,origin,admission);
        }
        default R structuredCaptionWinner(ResolvePlaceCandidatesCommand command, long deadline, NormalizedInstagramUrl target,
                String caption, SourceContextCacheRecord record, ContextOrigin origin, AdmissionLease admission,
                PlaceExtractionDiagnostics.Capture diagnostic) {
            throw new IllegalStateException("structured caption projection unavailable");
        }
        default R verifiedEmptyCaption(ResolvePlaceCandidatesCommand command, long deadline,
                NormalizedInstagramUrl target, AdmissionLease admission) {
            throw new IllegalStateException("verified-empty OCR unavailable");
        }
        default R tiktokWinner(ResolvePlaceCandidatesCommand active, long deadline,
                TikTokCaption observation, SourceContextSnapshot snapshot,
                AdmissionLease admission) {
            throw new IllegalStateException("TikTok source projection unavailable");
        }
        default R directTerminal(String outcome,boolean retryable) { throw new IllegalStateException("direct source terminal unavailable"); }
    }

    boolean sourceFeatureEnabled() {
        return this.runtimePolicy.resolutionEnabled() && this.runtimePolicy.sourceContextCacheEnabled();
    }

    boolean sourceRuntimeReady() {
        return this.runtimePolicy.sourceContextCacheReady()
                && this.sourceContextCache != null && this.derivedAuthorization != null
                && this.derivedAuthorization.ready() && this.cacheReadiness.ready();
    }

    record DirectSourceStrategy(AcquireCurrentPublicDocumentUseCase acquisition,
            PrepareNaverPlaceCandidatesUseCase.FallbackAdmission fallback,
            java.util.function.Function<AcquireCurrentPublicDocumentUseCase.Command, Optional<String>> structuredCaption) {
        DirectSourceStrategy(AcquireCurrentPublicDocumentUseCase acquisition,
                PrepareNaverPlaceCandidatesUseCase.FallbackAdmission fallback) {
            this(acquisition, fallback, command -> Optional.empty());
        }
        DirectSourceStrategy { Objects.requireNonNull(acquisition); Objects.requireNonNull(fallback); Objects.requireNonNull(structuredCaption); }
    }
    private static final long MIN_APIFY_FALLBACK_NANOS = Duration.ofSeconds(95).toNanos();

    private record StructuredCaption(NormalizedInstagramUrl target, String text) {
        @Override public String toString() { return "StructuredCaption[redacted]"; }
    }

    private record AuthorizedSource(CurrentPublicSource current, PlaceResolutionProjectionMapper.Acquired legacy,
            StructuredCaption structured) {
        AuthorizedSource(CurrentPublicSource current, PlaceResolutionProjectionMapper.Acquired legacy) {
            this(current, legacy, null);
        }
        String caption() { return structured == null ? current.caption().text() : structured.text(); }
    }
    <R> R resolveSource(ResolvePlaceCandidatesCommand command, SourceResolutionMode<R> mode) { return resolveSource(command,mode,null); }
    <R> R resolveSource(ResolvePlaceCandidatesCommand command, SourceResolutionMode<R> mode, DirectSourceStrategy direct) {
		Objects.requireNonNull(command, "command");
		long overallDeadline = saturatedAdd(
				this.nanoTime.getAsLong(), command.requestBudget().toNanos());
		NormalizeInstagramUrlUseCase.Result normalized =
				this.normalizeInstagramUrl.normalize(command.rawUrl());
		if (normalized instanceof NormalizeInstagramUrlUseCase.Rejected rejected) {
            noDispatch(command,SourcePipelineObserver.Disposition.PRE_DISPATCH_REJECTED);
			return mode.rejected(inputFailure(rejected.problemCode()));
		}
		NormalizedInstagramUrl target =
				((NormalizeInstagramUrlUseCase.Accepted) normalized).target();
		var input = PlaceResolutionProjectionMapper.input(target);

		if (!mode.enabled() || !sourceFeatureEnabled()) {
            noDispatch(command,SourcePipelineObserver.Disposition.PRE_DISPATCH_REJECTED);
			return mode.terminal(cacheTerminal(
					command.requestId(), initial(input),
					PlaceCandidateResolutionResponseV3.ContextExtractionStatus.DISABLED,
					"SOURCE_CONTEXT_CACHE_DISABLED",
					PlaceCandidateResolutionResponseV3.ResolutionStatus.DISABLED,
					PlaceCandidateResolutionResponseV3.ResolutionReasonCode.FEATURE_DISABLED,
					false));
		}
		if (!mode.ready() || !sourceRuntimeReady()) {
            noDispatch(command,SourcePipelineObserver.Disposition.PRE_DISPATCH_REJECTED);
			return mode.terminal(cacheTerminal(
					command.requestId(), initial(input),
					PlaceCandidateResolutionResponseV3.ContextExtractionStatus.DISABLED,
					"SOURCE_CONTEXT_CACHE_NOT_READY",
					PlaceCandidateResolutionResponseV3.ResolutionStatus.DISABLED,
					PlaceCandidateResolutionResponseV3.ResolutionReasonCode
							.PROVIDER_CONFIGURATION_INVALID,
					false));
		}
		if (deadlineReached(command, overallDeadline)) {
            noDispatch(command,SourcePipelineObserver.Disposition.CANCELLED);
			return mode.terminal(fromV1(deadlineResponse(
					command.requestId(), initial(input), contextNotStarted())));
		}

        if(direct==null) {
		OpenCaptionAcquisitionPreflightResult providerReadiness =
				this.captionAcquisition.preflight(target);
		if (providerReadiness instanceof OpenCaptionAcquisitionPreflightResult.Rejected rejected) {
            noDispatch(command,SourcePipelineObserver.Disposition.SOURCE_FAILED);
			var acquired = new PlaceResolutionProjectionMapper.Acquired(
					input,
					new Access(AccessDecision.NOT_EVALUATED,
							PlaceResolutionContract.ACCESS_POLICY_VERSION),
					null,
					PlaceResolutionProjectionMapper.acquisition(rejected.acquisition()),
					PlaceResolutionProjectionMapper.cleanup(rejected.cleanup()));
			return mode.terminal(fromV1(projectRejectedAcquisition(command.requestId(), acquired)));
		}

        }

		AdmissionResult admitted = this.concurrency.acquireRequest(new RequestAdmissionCommand(
				ProviderRoute.PLACE_RESOLUTION, overallDeadline,
				command.cancellation()::isCancelled,mode.callBudgetPolicy(),
                direct==null?RequestAdmissionCommand.SourceAcquisitionPolicy.APIFY_ONLY:RequestAdmissionCommand.SourceAcquisitionPolicy.NAVER_SOURCE_DIRECT_FIRST));
		if (admitted instanceof AdmissionResult.Rejected rejected) {
            noDispatch(command,SourcePipelineObserver.Disposition.PRE_DISPATCH_REJECTED);
			PlaceCandidateResolutionResponse legacy = rejected.outcome() == AdmissionOutcome.QUEUE_FULL
					? preflightResponse(command.requestId(), input, contextNotStarted(),
							ResolutionStatus.BUSY, ResolutionReasonCode.CONCURRENCY_LIMITED, true)
					: deadlineResponse(command.requestId(), initial(input), contextNotStarted());
			return mode.terminal(fromV1(legacy));
		}

		AdmissionLease admission = ((AdmissionResult.Granted) admitted).lease();
		var requestCancellation = command.cancellation();
		try (admission) {
			ResolvePlaceCandidatesCommand active = new ResolvePlaceCandidatesCommand(
					command.requestId(), command.rawUrl(),
					() -> requestCancellation.isCancelled()
							|| admission.isCancellationRequested(),
					command.requestBudget(), command.stageObserver(), command.progressObserver(), command.pipelineObserver());
			active.progressObserver().observed(com.pinpop.placeresolution.application.port.in.PlaceResolutionProgressObserver.Stage.COLLECTING_SOURCE);
            String acquisitionRequestId=command.requestId();
            if(direct!=null) {
                pipeline(active,SourcePipelineObserver.Stage.DIRECT_START);
                AcquireCurrentPublicDocumentUseCase.Result attempt;
                try { attempt=direct.acquisition().acquire(new AcquireCurrentPublicDocumentUseCase.Command(target,
                        Duration.ofNanos(Math.max(0,overallDeadline-this.nanoTime.getAsLong())),
                        ()->active.cancellation().isCancelled()||deadlineExpired(overallDeadline))); }
                finally { pipeline(active,SourcePipelineObserver.Stage.DIRECT_END); }
                if(attempt.source()!=null) {
                    if(deadlineReached(active,overallDeadline))return mode.directTerminal("PROCESSING_DEADLINE_EXCEEDED",true);
                    this.concurrency.recordVerifiedDirectSource(new VerifiedDirectSourceAdmission(admission));
                    return resolveAuthorizedSource(command,active,overallDeadline,mode,admission,new AuthorizedSource(attempt.source(),null));
                }
                if (!attempt.permitsFallback()) {
                    if (attempt.taskTerminated() && attempt.reason() == AcquireCurrentPublicDocumentUseCase.Reason.INSTAGRAM_AGE_RESTRICTED)
                        throw new PrepareNaverPlaceCandidatesUseCase.InstagramAgeRestricted();
                    noDispatch(active, attempt.outcome() == AcquireCurrentPublicDocumentUseCase.Outcome.CANCELLED
                            ? SourcePipelineObserver.Disposition.CANCELLED : SourcePipelineObserver.Disposition.SOURCE_FAILED);
                    if (!attempt.taskTerminated()) return mode.directTerminal("PROCESSING_OUTCOME_UNKNOWN", true);
                    return mode.directTerminal(
                            attempt.outcome() == AcquireCurrentPublicDocumentUseCase.Outcome.BLOCKED ? "SOURCE_UNAVAILABLE"
                                : attempt.outcome() == AcquireCurrentPublicDocumentUseCase.Outcome.CANCELLED
                                    ? "PROCESSING_OUTCOME_UNKNOWN" : "EXTRACTION_UNAVAILABLE",
                            attempt.outcome() != AcquireCurrentPublicDocumentUseCase.Outcome.BLOCKED);
                }
                if (deadlineReached(active, overallDeadline)) return mode.directTerminal("PROCESSING_DEADLINE_EXCEEDED", true);
                long directRemaining = Math.max(0, overallDeadline - this.nanoTime.getAsLong());
                long probeDeadline = directRemaining < MIN_APIFY_FALLBACK_NANOS ? overallDeadline
                        : overallDeadline - MIN_APIFY_FALLBACK_NANOS - Duration.ofSeconds(1).toNanos();
                // Only the HTML probe uses the shorter window. A successful manifest keeps its job budget.
                var structured = direct.structuredCaption().apply(new AcquireCurrentPublicDocumentUseCase.Command(target,
                        Duration.ofNanos(directRemaining), () -> deadlineReached(active, probeDeadline)));
                if (structured.isPresent()) {
                    if (deadlineReached(active, overallDeadline)) return mode.directTerminal("PROCESSING_DEADLINE_EXCEEDED", true);
                    this.concurrency.recordVerifiedDirectSource(new VerifiedDirectSourceAdmission(admission));
                    String text = structured.orElseThrow();
                    if (text.isEmpty()) {
                        active.progressObserver().observed(PlaceResolutionProgressObserver.Stage.ORGANIZING_PLACES);
                        return mode.verifiedEmptyCaption(active, overallDeadline, target, admission);
                    }
                    return resolveAuthorizedSource(command, active, overallDeadline, mode, admission,
                            new AuthorizedSource(null, null, new StructuredCaption(target, text)));
                }
                noDispatch(active, SourcePipelineObserver.Disposition.SOURCE_FAILED);
                if(overallDeadline-this.nanoTime.getAsLong()<MIN_APIFY_FALLBACK_NANOS)return mode.directTerminal("INFRASTRUCTURE_UNAVAILABLE",true);
                // No capacity demand, credentials or Actor preflight on the direct-success path.
                var fallbackReadiness=this.captionAcquisition.preflight(target);
                if(fallbackReadiness instanceof OpenCaptionAcquisitionPreflightResult.Rejected rejected) {
                    var acquired=new PlaceResolutionProjectionMapper.Acquired(input,new Access(AccessDecision.NOT_EVALUATED,PlaceResolutionContract.ACCESS_POLICY_VERSION),null,
                            PlaceResolutionProjectionMapper.acquisition(rejected.acquisition()),PlaceResolutionProjectionMapper.cleanup(rejected.cleanup()));
                    return mode.terminal(fromV1(projectRejectedAcquisition(command.requestId(),acquired)));
                }
                pipeline(active,SourcePipelineObserver.Stage.FALLBACK_WAIT_START);
                try { acquisitionRequestId=direct.fallback().acquire(Duration.ofNanos(Math.max(0,overallDeadline-this.nanoTime.getAsLong()))); }
                catch(PrepareNaverPlaceCandidatesUseCase.FallbackUnavailable unavailable) {return mode.directTerminal(unavailable.unknown()?"PROCESSING_OUTCOME_UNKNOWN":"INFRASTRUCTURE_UNAVAILABLE",true);}
                finally { pipeline(active,SourcePipelineObserver.Stage.FALLBACK_WAIT_END); }
                if(acquisitionRequestId==null||deadlineReached(active,overallDeadline)||overallDeadline-this.nanoTime.getAsLong()<MIN_APIFY_FALLBACK_NANOS)
                    return mode.directTerminal("INFRASTRUCTURE_UNAVAILABLE",true);
            }
			Duration acquisitionBudget = providerBudget(overallDeadline);
			if (acquisitionBudget.isZero()) {
                noDispatch(active,SourcePipelineObserver.Disposition.CANCELLED);
				return mode.terminal(fromV1(deadlineResponse(
						command.requestId(), initial(input), contextNotStarted())));
			}
			OpenCaptionAcquisitionResult opened;
        long apifyStarted = this.nanoTime.getAsLong();
            pipeline(active,SourcePipelineObserver.Stage.APIFY_START);
			try {
				opened = this.captionAcquisition.open(new OpenCaptionAcquisitionCommand(
						acquisitionRequestId, target, acquisitionBudget,
						() -> requestCancellation.isCancelled()
								|| admission.isCancellationRequested()
								|| deadlineExpired(overallDeadline),
						admission,
						CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1));
			}
			catch (CancellationException exception) {
                noDispatch(active,SourcePipelineObserver.Disposition.CANCELLED);
				return mode.terminal(fromV1(deadlineResponse(
						command.requestId(), initial(input), contextNotStarted())));
			}
            finally { pipeline(active,SourcePipelineObserver.Stage.APIFY_END); stage(command, ResolvePlaceCandidatesCommand.StageObserver.Stage.APIFY, apifyStarted); }
			if (opened instanceof OpenCaptionAcquisitionResult.Rejected rejected) {
                noDispatch(active,SourcePipelineObserver.Disposition.SOURCE_FAILED);
				if ("SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED".equals(
						rejected.acquisition().reasonCode())) {
					return mode.terminal(cacheAuthorizationRejected(
							command.requestId(), PlaceResolutionProjectionMapper.acquiredV3(rejected)));
				}
				var acquired = PlaceResolutionProjectionMapper.acquired(rejected);
				return mode.terminal(fromV1(projectRejectedAcquisition(
						command.requestId(), acquired)));
			}

			try (var session = ((OpenCaptionAcquisitionResult.Open) opened).session()) {
				var handoff = session.result();
				if ("SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED".equals(
						handoff.acquisition().reasonCode())) {
                    noDispatch(active,SourcePipelineObserver.Disposition.PRE_DISPATCH_REJECTED);
					return mode.terminal(cacheAuthorizationRejected(
							command.requestId(), PlaceResolutionProjectionMapper.acquiredV3(handoff)));
				}
				var acquired = PlaceResolutionProjectionMapper.acquired(handoff);
				if (acquired.acquisition().status() != AcquisitionStatus.SUCCEEDED) {
                    noDispatch(active,SourcePipelineObserver.Disposition.SOURCE_FAILED);
					return mode.terminal(fromV1(projectAcquiredFailure(
							command.requestId(), acquired)));
				}
				if (acquired.cleanup().status() == CleanupStatus.FAILED) {
                    noDispatch(active,SourcePipelineObserver.Disposition.SOURCE_FAILED);
					return mode.terminal(fromV1(response(
							command.requestId(), acquired,
							skippedContext(acquired.cleanup().reasonCode()), null, List.of(),
							ContextExtractionCounts.empty(), ResolutionStatus.FAILED,
							ResolutionReasonCode.valueOf(acquired.cleanup().reasonCode()), false)));
				}
				if (handoff.document() == null || handoff.document().caption().text() == null) {
                    noDispatch(active,SourcePipelineObserver.Disposition.SOURCE_FAILED);
					return mode.terminal(fromV1(response(
							command.requestId(), acquired, skippedContext("CAPTION_NOT_FOUND"),
							null, List.of(), ContextExtractionCounts.empty(),
							ResolutionStatus.SOURCE_INCOMPLETE,
							ResolutionReasonCode.CAPTION_NOT_FOUND, false)));
				}
				if (handoff.document().caption().status()
						== com.pinpop.extraction.application.port.in.CaptionStatus.TRUNCATED) {
                    noDispatch(active,SourcePipelineObserver.Disposition.SOURCE_FAILED);
					return mode.terminal(cacheTerminal(
							command.requestId(), acquired,
							PlaceCandidateResolutionResponseV3.ContextExtractionStatus
									.CACHE_POLICY_BLOCKED,
							"SOURCE_CONTEXT_CACHE_REQUIRES_COMPLETE_CAPTION",
							PlaceCandidateResolutionResponseV3.ResolutionStatus.SOURCE_INCOMPLETE,
							PlaceCandidateResolutionResponseV3.ResolutionReasonCode
									.SOURCE_CONTEXT_CACHE_REQUIRES_COMPLETE_CAPTION,
							false));
				}
				DerivedPersistenceAuthorization authorization = this.derivedAuthorization.authorize(
						new AuthorizeDerivedPersistenceUseCase.Command(target, handoff));
				if (authorization.decision() != DerivedPersistenceAuthorization.Decision
						.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED) {
                    noDispatch(active,SourcePipelineObserver.Disposition.PRE_DISPATCH_REJECTED);
					return mode.terminal(cacheTerminal(
							command.requestId(), acquired,
							PlaceCandidateResolutionResponseV3.ContextExtractionStatus
									.CACHE_POLICY_BLOCKED,
							"SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED",
							PlaceCandidateResolutionResponseV3.ResolutionStatus.POLICY_BLOCKED,
							PlaceCandidateResolutionResponseV3.ResolutionReasonCode
									.SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED,
							false));
				}

                noDispatch(active,SourcePipelineObserver.Disposition.NOT_OBSERVED);
                return resolveAuthorizedSource(command,active,overallDeadline,mode,admission,
                        new AuthorizedSource(CurrentPublicSource.fromAuthorizedApify(target,handoff,authorization),acquired));
			}
		}
		finally {
			if (requestCancellation.isCancelled() || admission.isCancellationRequested()
					|| deadlineExpired(overallDeadline) || Thread.currentThread().isInterrupted()) {
                noDispatch(command,SourcePipelineObserver.Disposition.CANCELLED);
				this.concurrency.recordCancellationResidual(admission);
			}
		}
	}

    private <R> R resolveAuthorizedSource(ResolvePlaceCandidatesCommand command,ResolvePlaceCandidatesCommand active,
            long overallDeadline,SourceResolutionMode<R> mode,AdmissionLease admission,AuthorizedSource source) {
				active.progressObserver().observed(com.pinpop.placeresolution.application.port.in.PlaceResolutionProgressObserver.Stage.ORGANIZING_PLACES);
				String caption = source.caption();
				SourceContextCacheIdentityUseCase.Identity identity =
						mode.identity().identify(caption);
				SourceContextCacheKey key = new SourceContextCacheKey(
						identity.sourceContentSha256(), identity.extractionContractSha256());
				if (deadlineReached(active, overallDeadline)) {
					return sourceDeadline(mode,source,command.requestId());
				}
                var diagnostic = source.structured() == null
                        ? this.diagnostics.open(mode.extractionMetadata(), identity.extractionContractSha256())
                        : PlaceExtractionDiagnostics.Capture.NONE;
				diagnostic.sourceCaption(caption);
				long cacheStarted = this.nanoTime.getAsLong();
				SourceContextCacheResult cached = this.sourceContextCache.find(
						key, caption, remainingBudgetMillis(overallDeadline));
				if (cached instanceof SourceContextCacheResult.Found found
						&& found.origin() == SourceContextCacheResult.Origin.HIT) {
                    SourcePipelineObserver.cache(active.pipelineObserver(),SourcePipelineObserver.CacheDecision.HIT);
					stage(active, ResolvePlaceCandidatesCommand.StageObserver.Stage.CACHE_HIT, cacheStarted);
				}
				else if (cached instanceof SourceContextCacheResult.NotFound) {
                    SourcePipelineObserver.cache(active.pipelineObserver(),SourcePipelineObserver.CacheDecision.MISS);
					stage(active, ResolvePlaceCandidatesCommand.StageObserver.Stage.CACHE_MISS, cacheStarted);
				}
				diagnostic.cache(cached);
				SourceContextCacheRecord winner;
				ContextOrigin origin;
				if (cached instanceof SourceContextCacheResult.Found found) {
					if (found.origin() != SourceContextCacheResult.Origin.HIT) {
						return sourceCacheFailure(mode,source,command.requestId(),SourceContextCacheResult.Reason.INTEGRITY_FAILURE,false);
					}
					if (deadlineReached(active, overallDeadline)) {
						return sourceDeadline(mode,source,command.requestId());
					}
					try {
						this.concurrency.recordStageBypass(new StageBypassCommand(
								admission,
								ProviderStage.GEMINI,
								StageBypassReason.VALIDATED_SOURCE_CONTEXT_CACHE));
					}
					catch (CancellationException exception) {
						return sourceDeadline(mode,source,command.requestId());
					}
					winner = found.record();
					origin = ContextOrigin.SHARED_VALIDATED_CACHE;
				}
				else if (cached instanceof SourceContextCacheResult.Failed failed) {
                    noDispatch(active,SourcePipelineObserver.Disposition.PRE_DISPATCH_REJECTED);
					return sourceCacheFailure(mode,source,command.requestId(),failed.reason(),deadlineReached(active, overallDeadline));
				}
				else {
					ModelInferenceReadiness readiness = this.modelReadiness.check();
					if (readiness instanceof ModelInferenceReadiness.NotReady notReady) {
                        noDispatch(active,SourcePipelineObserver.Disposition.PRE_DISPATCH_REJECTED);
						boolean disabled = notReady.reason()
								== ModelInferenceReadiness.NotReady.Reason.DISABLED;
						return sourceModelPreflight(mode,source,command.requestId(),disabled);
					}
					if (deadlineReached(active, overallDeadline)) {
						return sourceDeadline(mode,source,command.requestId());
					}
					Duration contextBudget = cappedProviderBudget(
							overallDeadline, mode.extractionMetadata() != null
                                && "gemini-place-collection-context-v3".equals(mode.extractionMetadata().profileVersion())
                                ? PlaceResolutionContract.SOURCE_CONTEXT_DEADLINE : PlaceResolutionContract.CONTEXT_DEADLINE);
                    if (contextBudget.isZero()) {
                        noDispatch(active,SourcePipelineObserver.Disposition.CANCELLED);
                        return sourceDeadline(mode,source,command.requestId());
                    }
                    var extractionCommand = new CollectionContextExtractionCommand(
                            command.requestId(), caption,
                            new ModelInferenceContext(((ModelInferenceReadiness.Ready) readiness).session()),
                            contextBudget, () -> active.cancellation().isCancelled() || deadlineExpired(overallDeadline),
                            admission, diagnostic, com.pinpop.placeresolution.application.port.out.context.SourceContextInvocationObserver.NONE,
                            observation -> {
                                if(observation.isPresent())SourcePipelineObserver.dispatched(active.pipelineObserver(),observation.getAsInt());
                                else noDispatch(active,SourcePipelineObserver.Disposition.PRE_DISPATCH_REJECTED);
                            });
                    SourceContextCacheResult filled;
                    if (this.cacheFlights != null || this.cacheFlightsEnabled) {
                        var result = new SourceContextCacheFlightService(this.sourceContextCache, this.cacheFlights,
                                this.cacheFlightsEnabled, this.cacheFlightWaitMillis, this.clock,this.nanoTime)
                                .resolve(key, extractionCommand, mode.extraction(),
                                        () -> remainingBudgetMillis(overallDeadline),
                                        () -> deadlineReached(active, overallDeadline),
                                        (publication,started) -> stage(active,publication ? ResolvePlaceCandidatesCommand.StageObserver.Stage.CACHE_WRITE
                                                : ResolvePlaceCandidatesCommand.StageObserver.Stage.GEMINI,started));
                        if(result.coalescedReuse())SourcePipelineObserver.cache(active.pipelineObserver(),SourcePipelineObserver.CacheDecision.COALESCED_REUSE);
                        if (result.extraction() != null) return sourceExtractionFailure(mode,source,command.requestId(),result.extraction());
                        filled=result.cache();
                    } else {
                        long geminiStarted = this.nanoTime.getAsLong();
                        SourceContextExtractionResult extracted;
                        try { extracted = mode.extraction().extractSourceContext(extractionCommand); }
                        finally { stage(active, ResolvePlaceCandidatesCommand.StageObserver.Stage.GEMINI, geminiStarted); }
                        if (!extracted.outcome().carriesContext()) return sourceExtractionFailure(mode,source,command.requestId(),extracted);
                        if (!key.equals(new SourceContextCacheKey(extracted.digests().sourceContentSha256(), extracted.digests().extractionContractSha256())))
                            return sourceCacheFailure(mode,source,command.requestId(),SourceContextCacheResult.Reason.INTEGRITY_FAILURE,false);
                        if (deadlineReached(active, overallDeadline)) return sourceDeadline(mode,source,command.requestId());
                        long cacheWriteStarted = this.nanoTime.getAsLong();
                        filled = this.sourceContextCache.insertOrRead(new SourceContextCacheWrite(UUID.randomUUID(), caption,
                                extracted.snapshot(), extracted.digests(), this.clock.instant()), remainingBudgetMillis(overallDeadline));
                        stage(active, ResolvePlaceCandidatesCommand.StageObserver.Stage.CACHE_WRITE, cacheWriteStarted);
                    }
                    diagnostic.cache(filled);
                    if (filled instanceof SourceContextCacheResult.Failed failed)
                        return sourceCacheFailure(mode,source,command.requestId(),failed.reason(),deadlineReached(active, overallDeadline));
                    if (!(filled instanceof SourceContextCacheResult.Found found))
                        return sourceCacheFailure(mode,source,command.requestId(),SourceContextCacheResult.Reason.INTEGRITY_FAILURE,false);
                    if (found.origin() == SourceContextCacheResult.Origin.HIT) {
                        SourcePipelineObserver.cache(active.pipelineObserver(),SourcePipelineObserver.CacheDecision.HIT);
                        try { this.concurrency.recordStageBypass(new StageBypassCommand(admission, ProviderStage.GEMINI,
                                StageBypassReason.VALIDATED_SOURCE_CONTEXT_CACHE)); }
                        catch (CancellationException cancelled) { return sourceDeadline(mode,source,command.requestId()); }
                    }
					winner = found.record();
					origin = found.origin() == SourceContextCacheResult.Origin.MISS_WON
							? ContextOrigin.GEMINI_CURRENT_REQUEST
							: ContextOrigin.SHARED_VALIDATED_CACHE;
				}
				if (!deadlineReached(active, overallDeadline) && !winner.snapshot().placeContexts().isEmpty()) {
					active.progressObserver().observed(com.pinpop.placeresolution.application.port.in.PlaceResolutionProgressObserver.Stage.CHECKING_LOCATIONS);
				}
                return source.structured() == null
                        ? mode.currentWinner(active, overallDeadline, source.current(), source.legacy(), caption, winner, origin, admission, diagnostic)
                        : mode.structuredCaptionWinner(active, overallDeadline, source.structured().target(), caption,
                                winner, origin, admission, diagnostic);
    }
    <R> R resolveTikTok(ResolvePlaceCandidatesCommand command, SourceResolutionMode<R> mode,
            PrepareNaverPlaceCandidatesUseCase.TikTokAcquisition acquire) {
        long deadline = nanoTime.getAsLong() + command.requestBudget().toNanos();
        if (!mode.enabled() || !mode.ready() || !runtimePolicy.resolutionEnabled())
            return mode.directTerminal("INFRASTRUCTURE_UNAVAILABLE", true);
        var context = ocrModelContext();
        if (context.isEmpty()) return mode.directTerminal("INFRASTRUCTURE_UNAVAILABLE", true);

        var request = concurrency.acquireRequest(new RequestAdmissionCommand(ProviderRoute.PLACE_RESOLUTION,
                deadline, command.cancellation()::isCancelled, mode.callBudgetPolicy(),
                RequestAdmissionCommand.SourceAcquisitionPolicy.NAVER_SOURCE_DIRECT_FIRST));
        if (!(request instanceof AdmissionResult.Granted granted))
            return mode.directTerminal("INFRASTRUCTURE_UNAVAILABLE", true);

        try (var admission = granted.lease()) {
            var active = new ResolvePlaceCandidatesCommand(command.requestId(), command.rawUrl(),
                    () -> command.cancellation().isCancelled() || admission.isCancellationRequested()
                            || deadlineExpired(deadline),
                    command.requestBudget(), command.stageObserver(), command.progressObserver(), command.pipelineObserver());
            active.progressObserver().observed(PlaceResolutionProgressObserver.Stage.COLLECTING_SOURCE);
            TikTokCaption collected;
            try (var actor = new TikTokActorStage(active, admission)) {
                collected = acquire.acquire(active, actor::enter);
                actor.finish(collected);
            }
            if (collected.status() == TikTokCaption.Status.TERMINATION_UNKNOWN
                    || collected.status() == TikTokCaption.Status.CANCELLED)
                return mode.directTerminal("PROCESSING_OUTCOME_UNKNOWN", true);
            if (deadlineExpired(deadline) || collected.status() == TikTokCaption.Status.DEADLINE)
                return mode.directTerminal("PROCESSING_DEADLINE_EXCEEDED", true);
            if (active.cancellation().isCancelled())
                return mode.directTerminal("PROCESSING_OUTCOME_UNKNOWN", true);
            if (collected.source() == null) {
                return switch (collected.status()) {
                    case ACCESS_UNCONFIRMED, RESTRICTED, WRONG_TARGET -> mode.directTerminal("SOURCE_UNAVAILABLE", false);
                    case INCOMPLETE -> mode.directTerminal("EXTRACTION_UNAVAILABLE", false);
                    default -> mode.directTerminal("EXTRACTION_UNAVAILABLE", true);
                };
            }

            if (!collected.actor())
                concurrency.recordVerifiedDirectSource(new VerifiedDirectSourceAdmission(admission));
            active.progressObserver().observed(PlaceResolutionProgressObserver.Stage.ORGANIZING_PLACES);
            if (collected.caption().isBlank()) return mode.tiktokWinner(active, deadline, collected, null, admission);

            Duration budget = cappedProviderBudget(deadline, PlaceResolutionContract.SOURCE_CONTEXT_DEADLINE);
            if (budget.isZero()) return mode.directTerminal("PROCESSING_DEADLINE_EXCEEDED", true);
            var extraction = new CollectionContextExtractionCommand(command.requestId(), collected.caption(), context.orElseThrow(),
                    budget, active.cancellation()::isCancelled, admission, PlaceExtractionDiagnostics.Capture.NONE,
                    com.pinpop.placeresolution.application.port.out.context.SourceContextInvocationObserver.NONE,
                    observation -> {
                        if (observation.isPresent()) SourcePipelineObserver.dispatched(active.pipelineObserver(), observation.getAsInt());
                    });
            long started = nanoTime.getAsLong();
            SourceContextExtractionResult result;
            try { result = mode.extraction().extractSourceContext(extraction); }
            finally { stage(active, ResolvePlaceCandidatesCommand.StageObserver.Stage.GEMINI, started); }
            if (deadlineExpired(deadline)) return mode.directTerminal("PROCESSING_DEADLINE_EXCEEDED", true);
            if (active.cancellation().isCancelled()) return mode.directTerminal("PROCESSING_OUTCOME_UNKNOWN", true);
            if (!result.outcome().carriesContext())
                return mode.directTerminal("EXTRACTION_UNAVAILABLE", result.outcome().retryable());
            if (!result.snapshot().placeContexts().isEmpty())
                active.progressObserver().observed(PlaceResolutionProgressObserver.Stage.CHECKING_LOCATIONS);
            return mode.tiktokWinner(active, deadline, collected, result.snapshot(), admission);
        }
    }

    private final class TikTokActorStage implements AutoCloseable {
        private final ResolvePlaceCandidatesCommand command;
        private final AdmissionLease request;
        private StageLease stageLease;
        private long started;

        private TikTokActorStage(ResolvePlaceCandidatesCommand command, AdmissionLease request) {
            this.command = command;
            this.request = request;
        }

        private boolean enter(Duration remaining) {
            if (stageLease != null || remaining.isNegative() || remaining.isZero()) return false;
            var result = concurrency.acquireStage(new StageAdmissionCommand(request, ProviderStage.APIFY,
                    Math.min(request.deadlineNanos(), nanoTime.getAsLong() + remaining.toNanos()),
                    command.cancellation()::isCancelled));
            if (!(result instanceof StageAdmissionResult.Granted granted)) return false;
            stageLease = granted.lease();
            stageLease.bindExecutionOwner();
            started = nanoTime.getAsLong();
            return true;
        }

        private void finish(TikTokCaption result) {
            if (result.actor()) {
                if (stageLease == null) throw new IllegalStateException("TikTok Actor ran outside its provider stage");
                // The W2 adapter returns a winner only after termination and cleanup are confirmed.
                // Unconfirmed dispatch remains charged and held by the shared permit ledger.
                stageLease.recordDispatch(1);
                concurrency.recordCleanupTerminal(request, "SUCCEEDED", "PROVIDER_TERMINAL");
                stageLease.complete("SUCCEEDED", "PROVIDER_TERMINAL");
            } else if (stageLease != null) {
                stageLease.complete("FAILED", result.taskTerminated() ? "PROVIDER_TERMINAL" : "CLEANUP_UNCONFIRMED");
            }
        }

        @Override public void close() {
            if (stageLease == null) return;
            stageLease.close();
            stage(command, ResolvePlaceCandidatesCommand.StageObserver.Stage.APIFY, started);
        }
    }

    Optional<ModelInferenceContext> ocrModelContext() {
        return this.modelReadiness.check() instanceof ModelInferenceReadiness.Ready ready
                ? Optional.of(new ModelInferenceContext(ready.session())) : Optional.empty();
    }

    private static void pipeline(ResolvePlaceCandidatesCommand command,SourcePipelineObserver.Stage stage) {
        SourcePipelineObserver.stage(command.pipelineObserver(),stage);
    }
    private static void noDispatch(ResolvePlaceCandidatesCommand command,SourcePipelineObserver.Disposition disposition) {
        SourcePipelineObserver.noDispatch(command.pipelineObserver(),disposition);
    }
    private <R> R sourceDeadline(SourceResolutionMode<R> mode,AuthorizedSource source,String requestId) {
        return source.legacy()==null?mode.directTerminal("PROCESSING_DEADLINE_EXCEEDED",true):mode.terminal(cacheDeadline(requestId,source.legacy()));
    }
    private <R> R sourceModelPreflight(SourceResolutionMode<R> mode,AuthorizedSource source,String requestId,boolean disabled) {
        return source.legacy()==null?mode.directTerminal("EXTRACTION_UNAVAILABLE",false):mode.terminal(modelPreflightTerminal(requestId,source.legacy(),disabled));
    }
    private <R> R sourceExtractionFailure(SourceResolutionMode<R> mode,AuthorizedSource source,String requestId,SourceContextExtractionResult extracted) {
        return source.legacy()==null?mode.directTerminal("EXTRACTION_UNAVAILABLE",extracted.outcome().retryable()):mode.terminal(sourceExtractionTerminal(requestId,source.legacy(),extracted));
    }
    private <R> R sourceCacheFailure(SourceResolutionMode<R> mode,AuthorizedSource source,String requestId,SourceContextCacheResult.Reason reason,boolean expired) {
        return source.legacy()==null?mode.directTerminal(expired?"PROCESSING_DEADLINE_EXCEEDED":"EXTRACTION_UNAVAILABLE",reason!=SourceContextCacheResult.Reason.INTEGRITY_FAILURE):mode.terminal(cacheFailure(requestId,source.legacy(),reason,expired));
    }

	private PlaceCandidateResolutionResponseV3 resolveWinner(
			ResolvePlaceCandidatesCommand command,
			long overallDeadline,
			PlaceResolutionProjectionMapper.Acquired acquired,
			String caption,
			SourceContextCacheRecord winner,
			ContextOrigin origin,
			AdmissionLease admission) {
		SourceContextSnapshot snapshot = winner.snapshot();
		AsyncPreparation preparation = this.asyncPreparation.get();
		if (preparation != null) {
			preparation.winner = winner;
		}
		var transientCollection = PlaceResolutionProjectionMapper.collectionContext(
				snapshot.collectionContext(), caption);
		CollectionContext collection = PlaceResolutionProjectionMapper.collectionContext(
				transientCollection);
		List<PlaceContext> sourcePlaces = PlaceResolutionProjectionMapper.placeContexts(
				snapshot, caption);
		var context = PlaceResolutionProjectionMapper.contextStage(snapshot, origin);
		var presentation = PlaceResolutionProjectionMapper.sourcePresentation(snapshot);
		ContextExtractionCounts counts = snapshot.contextExtraction().counts();

		if (sourcePlaces.isEmpty()) {
			boolean declaredCollection = collection.declaredPlaceCount().value() != null
					&& collection.declaredPlaceCount().value() >= 2;
			return responseV3(command.requestId(), acquired, context, collection, presentation,
					List.of(), counts, winner.digests(),
					declaredCollection
							? PlaceCandidateResolutionResponseV3.ResolutionStatus.SOURCE_INCOMPLETE
							: PlaceCandidateResolutionResponseV3.ResolutionStatus.NO_CANDIDATE,
					declaredCollection
							? PlaceCandidateResolutionResponseV3.ResolutionReasonCode.PLACE_NAMES_MISSING
							: PlaceCandidateResolutionResponseV3.ResolutionReasonCode.NO_PLACE_EVIDENCE,
					false);
		}
		List<WorkingPlace> working = preparePlaces(sourcePlaces, transientCollection);
		if (!this.runtimePolicy.kakaoEnabled() || !this.runtimePolicy.kakaoConfigured()) {
			return responseV3(command.requestId(), acquired, context, collection, presentation,
					projectPlaces(working), counts, winner.digests(),
					PlaceCandidateResolutionResponseV3.ResolutionStatus.DISABLED,
					this.runtimePolicy.kakaoEnabled()
							? PlaceCandidateResolutionResponseV3.ResolutionReasonCode
									.PROVIDER_CONFIGURATION_INVALID
							: PlaceCandidateResolutionResponseV3.ResolutionReasonCode.PROVIDER_DISABLED,
					false);
		}
		List<WorkingPlace> eligible = working.stream().filter(WorkingPlace::lookupEligible).toList();
		if (eligible.isEmpty()) {
			return responseV3(command.requestId(), acquired, context, collection, presentation,
					projectPlaces(working), counts, winner.digests(),
					PlaceCandidateResolutionResponseV3.ResolutionStatus.SOURCE_INCOMPLETE,
					PlaceCandidateResolutionResponseV3.ResolutionReasonCode.QUERY_TOO_LONG, false);
		}
		LookupBatch batch = executeLookups(command, overallDeadline, working, admission);
		if (batch.overallDeadlineExceeded()) {
			return responseV3(command.requestId(), acquired, context, collection, presentation,
					projectPlaces(batch.places()), counts, winner.digests(),
					PlaceCandidateResolutionResponseV3.ResolutionStatus.TIMED_OUT,
					PlaceCandidateResolutionResponseV3.ResolutionReasonCode
							.REQUEST_DEADLINE_EXCEEDED,
					true);
		}
		RootOutcome root = projectRoot(snapshot, batch.places());
		return responseV3(command.requestId(), acquired, context, collection, presentation,
				projectPlaces(batch.places()), counts, winner.digests(),
				PlaceCandidateResolutionResponseV3.ResolutionStatus.valueOf(root.status().name()),
				root.reason() == null ? null
						: PlaceCandidateResolutionResponseV3.ResolutionReasonCode.valueOf(
								root.reason().name()),
				root.retryable());
	}

	private static RootOutcome projectRoot(
			SourceContextSnapshot snapshot,
			List<WorkingPlace> places) {
		Integer declared = snapshot.collectionContext().declaredPlaceCount().value();
		int actual = places.size();
		if (declared != null && declared < actual) {
			return new RootOutcome(ResolutionStatus.PARTIAL,
					ResolutionReasonCode.DECLARED_COUNT_CONFLICT, anyRetryable(places));
		}
		if (declared != null && declared > actual) {
			return new RootOutcome(ResolutionStatus.PARTIAL,
					ResolutionReasonCode.DECLARED_COUNT_SHORTFALL, anyRetryable(places));
		}
		boolean queryTooLong = places.stream().anyMatch(place ->
				place.lookup().status() == PlaceLookupStatus.SOURCE_INCOMPLETE);
		if (snapshot.contextExtraction().status()
				== com.pinpop.placeresolution.application.port.out.context
						.ContextExtractionStatus.PARTIAL || queryTooLong) {
			return new RootOutcome(ResolutionStatus.PARTIAL,
					ResolutionReasonCode.MIXED_PLACE_RESULTS, anyRetryable(places));
		}
		int retained = places.stream().mapToInt(place -> place.lookup().retainedCount()).sum();
		if (retained > 0) {
			return places.stream().allMatch(place -> place.lookup().retainedCount() > 0)
					? new RootOutcome(ResolutionStatus.READY, null, false)
					: new RootOutcome(ResolutionStatus.PARTIAL,
							ResolutionReasonCode.MIXED_PLACE_RESULTS, anyRetryable(places));
		}
		List<PlaceLookupResult> eligible = places.stream().map(WorkingPlace::lookup)
				.filter(lookup -> lookup.status() != PlaceLookupStatus.SOURCE_INCOMPLETE).toList();
		if (allStatus(eligible, PlaceLookupStatus.TIMED_OUT)) {
			return new RootOutcome(ResolutionStatus.TIMED_OUT,
					ResolutionReasonCode.KAKAO_TIMED_OUT, true);
		}
		if (allStatus(eligible, PlaceLookupStatus.RATE_LIMITED)) {
			return new RootOutcome(ResolutionStatus.RATE_LIMITED,
					ResolutionReasonCode.KAKAO_RATE_LIMITED, true);
		}
		if (allStatus(eligible, PlaceLookupStatus.FAILED)) {
			return new RootOutcome(ResolutionStatus.FAILED, ResolutionReasonCode.KAKAO_FAILED,
					eligible.stream().allMatch(PlaceLookupResult::retryable));
		}
		if (allStatus(eligible, PlaceLookupStatus.NO_CANDIDATE)) {
			return new RootOutcome(ResolutionStatus.NO_CANDIDATE,
					ResolutionReasonCode.NO_MATCHING_CANDIDATE, false);
		}
		return new RootOutcome(ResolutionStatus.PARTIAL,
				ResolutionReasonCode.MIXED_PLACE_RESULTS, anyRetryable(places));
	}

	private PlaceCandidateResolutionResponseV3 responseV3(
			String requestId,
			PlaceResolutionProjectionMapper.Acquired acquired,
			PlaceCandidateResolutionResponseV3.ContextExtraction context,
			CollectionContext collection,
			PlaceCandidateResolutionResponseV3.SourcePresentation presentation,
			List<PlaceContextResolution> places,
			ContextExtractionCounts counts,
			SourceContextDigests digests,
			PlaceCandidateResolutionResponseV3.ResolutionStatus status,
			PlaceCandidateResolutionResponseV3.ResolutionReasonCode reason,
			boolean retryable) {
		List<ResolutionWarningCode> warnings = new ArrayList<>(warnings(
				acquired.document(), places, counts));
		String saveProof = null;
		if (this.asyncPreparation.get() != null) {
			// Async results issue a fresh owner-bound v3 proof after durable commit.
			// Keep the intermediate response valid without issuing a synchronous proof.
			if (proofEligibleV3(status, places)) {
				warnings.add(ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
			}
		}
		else if (proofEligibleV3(status, places) && this.proofV2Issuer != null) {
			try {
				PlaceSaveProofIssueResult issued = this.proofV2Issuer.issueV2(
						proofInputV2(requestId, acquired.document(), digests, places));
				if (issued instanceof PlaceSaveProofIssueResult.Issued success) {
					saveProof = success.saveProof();
				}
				else {
					warnings.add(ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
				}
			}
			catch (RuntimeException unavailable) {
				warnings.add(ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
			}
		}
		else if (proofEligibleV3(status, places)) {
			warnings.add(ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
		}
		return new PlaceCandidateResolutionResponseV3(
				PlaceResolutionV3Contract.SCHEMA_VERSION, requestId,
				PlaceResolutionV3Contract.PROCESSING_POLICY,
				acquired.input(), acquired.access(), v3Document(acquired.document()),
				v3Acquisition(acquired.acquisition()), v3Cleanup(acquired.cleanup()),
				context, collection, presentation, places, saveProof,
				status, reason, List.copyOf(warnings), retryable);
	}

	private static final class AsyncPreparation {
		private SourceContextCacheRecord winner;
	}

	private static boolean proofEligibleV3(
			PlaceCandidateResolutionResponseV3.ResolutionStatus status,
			List<PlaceContextResolution> places) {
		return (status == PlaceCandidateResolutionResponseV3.ResolutionStatus.READY
				|| status == PlaceCandidateResolutionResponseV3.ResolutionStatus.PARTIAL)
				&& places.stream().anyMatch(place -> !place.lookup().candidates().isEmpty());
	}

	private static PlaceSaveProofClaimsV2.Input proofInputV2(
			String requestId,
			PlaceCandidateResolutionResponse.SourceDocument document,
			SourceContextDigests digests,
			List<PlaceContextResolution> places) {
		if (document == null) {
			throw new IllegalArgumentException("proof v2 requires an acquired document");
		}
		PlaceSaveProofClaims.PreviewObservation preview = document.previewImageUrl() == null
				? null : new PlaceSaveProofClaims.PreviewObservation(
						document.previewImageUrl(),
						Instant.parse(document.provenance().collectedAt()).getEpochSecond(),
						"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");
		var source = new PlaceSaveProofClaims.Source(
				document.sourceUrl(), "INSTAGRAM", document.resolvedContentType().name(), preview);
		List<PlaceSaveProofClaimsV2.Candidate> candidates = places.stream()
				.flatMap(place -> place.lookup().candidates().stream().map(candidate ->
						new PlaceSaveProofClaimsV2.Candidate(
								place.placeContextId(),
								place.placeContextId() + ":kakao:" + candidate.providerPlaceId(),
								candidate.provider(),
								candidate.providerPlaceId(), candidate.placeName(),
								candidate.categoryName(), candidate.categoryGroupCode(),
								candidate.categoryGroupName(), candidate.phone(),
								candidate.addressName(), candidate.roadAddressName(),
								candidate.longitude(), candidate.latitude(), candidate.placeUrl(),
								candidate.providerRank(), candidate.regionMatch().name())))
				.toList();
		return new PlaceSaveProofClaimsV2.Input(requestId, source, digests, candidates);
	}

	private PlaceCandidateResolutionResponseV3 sourceExtractionTerminal(
			String requestId,
			PlaceResolutionProjectionMapper.Acquired acquired,
			SourceContextExtractionResult extracted) {
		var status = PlaceCandidateResolutionResponseV3.ContextExtractionStatus.valueOf(
				extracted.outcome().status().name());
		var rootStatus = PlaceCandidateResolutionResponseV3.ResolutionStatus.valueOf(
				extracted.outcome().status().name());
		var reason = PlaceCandidateResolutionResponseV3.ResolutionReasonCode.valueOf(
				extracted.outcome().reasonCode());
		return new PlaceCandidateResolutionResponseV3(
				PlaceResolutionV3Contract.SCHEMA_VERSION, requestId,
				PlaceResolutionV3Contract.PROCESSING_POLICY,
				acquired.input(), acquired.access(), v3Document(acquired.document()),
				v3Acquisition(acquired.acquisition()), v3Cleanup(acquired.cleanup()),
				new PlaceCandidateResolutionResponseV3.ContextExtraction(
						status, extracted.outcome().reasonCode(), extracted.outcome().retryable(),
						extracted.outcome().warningCodes(), ContextOrigin.GEMINI_CURRENT_REQUEST),
				null, null, List.of(), null, rootStatus, reason, List.of(),
				extracted.outcome().retryable());
	}

	private static PlaceCandidateResolutionResponseV3 cacheFailure(
			String requestId,
			PlaceResolutionProjectionMapper.Acquired acquired,
			SourceContextCacheResult.Reason failure,
			boolean requestDeadlineExpired) {
		return switch (failure) {
			case TIMED_OUT -> requestDeadlineExpired
					? cacheDeadline(requestId, acquired)
					: cacheTerminal(requestId, acquired,
							PlaceCandidateResolutionResponseV3.ContextExtractionStatus
									.CACHE_UNAVAILABLE,
							"SOURCE_CONTEXT_CACHE_UNAVAILABLE",
							PlaceCandidateResolutionResponseV3.ResolutionStatus.FAILED,
							PlaceCandidateResolutionResponseV3.ResolutionReasonCode
									.SOURCE_CONTEXT_CACHE_UNAVAILABLE,
							true);
			case UNAVAILABLE -> cacheTerminal(requestId, acquired,
					PlaceCandidateResolutionResponseV3.ContextExtractionStatus.CACHE_UNAVAILABLE,
					"SOURCE_CONTEXT_CACHE_UNAVAILABLE",
					PlaceCandidateResolutionResponseV3.ResolutionStatus.FAILED,
					PlaceCandidateResolutionResponseV3.ResolutionReasonCode
							.SOURCE_CONTEXT_CACHE_UNAVAILABLE,
					true);
			case INTEGRITY_FAILURE -> cacheTerminal(requestId, acquired,
					PlaceCandidateResolutionResponseV3.ContextExtractionStatus
							.CACHE_INTEGRITY_FAILED,
					"SOURCE_CONTEXT_CACHE_INTEGRITY_FAILURE",
					PlaceCandidateResolutionResponseV3.ResolutionStatus.FAILED,
					PlaceCandidateResolutionResponseV3.ResolutionReasonCode
							.SOURCE_CONTEXT_CACHE_INTEGRITY_FAILURE,
					false);
		};
	}

	private static PlaceCandidateResolutionResponseV3 cacheDeadline(
			String requestId, PlaceResolutionProjectionMapper.Acquired acquired) {
		return cacheTerminal(requestId, acquired,
				PlaceCandidateResolutionResponseV3.ContextExtractionStatus.TIMED_OUT,
				"SOURCE_CONTEXT_CACHE_TIMED_OUT",
				PlaceCandidateResolutionResponseV3.ResolutionStatus.TIMED_OUT,
				PlaceCandidateResolutionResponseV3.ResolutionReasonCode
						.REQUEST_DEADLINE_EXCEEDED,
				true);
	}

	private static PlaceCandidateResolutionResponseV3 modelPreflightTerminal(
			String requestId,
			PlaceResolutionProjectionMapper.Acquired acquired,
			boolean disabled) {
		return new PlaceCandidateResolutionResponseV3(
				PlaceResolutionV3Contract.SCHEMA_VERSION, requestId,
				PlaceResolutionV3Contract.PROCESSING_POLICY,
				acquired.input(), acquired.access(), v3Document(acquired.document()),
				v3Acquisition(acquired.acquisition()), v3Cleanup(acquired.cleanup()),
				new PlaceCandidateResolutionResponseV3.ContextExtraction(
						PlaceCandidateResolutionResponseV3.ContextExtractionStatus.DISABLED,
						disabled ? "GEMINI_DISABLED" : "GEMINI_CONFIGURATION_INVALID",
						false, List.of(), ContextOrigin.NONE),
				null, null, List.of(), null,
				PlaceCandidateResolutionResponseV3.ResolutionStatus.DISABLED,
				disabled
						? PlaceCandidateResolutionResponseV3.ResolutionReasonCode.PROVIDER_DISABLED
						: PlaceCandidateResolutionResponseV3.ResolutionReasonCode
								.PROVIDER_CONFIGURATION_INVALID,
				List.of(), false);
	}

	private static PlaceCandidateResolutionResponseV3 cacheTerminal(
			String requestId,
			PlaceResolutionProjectionMapper.Acquired acquired,
			PlaceCandidateResolutionResponseV3.ContextExtractionStatus contextStatus,
			String contextReason,
			PlaceCandidateResolutionResponseV3.ResolutionStatus status,
			PlaceCandidateResolutionResponseV3.ResolutionReasonCode reason,
			boolean retryable) {
		return new PlaceCandidateResolutionResponseV3(
				PlaceResolutionV3Contract.SCHEMA_VERSION, requestId,
				PlaceResolutionV3Contract.PROCESSING_POLICY,
				acquired.input(), acquired.access(), v3Document(acquired.document()),
				v3Acquisition(acquired.acquisition()), v3Cleanup(acquired.cleanup()),
				new PlaceCandidateResolutionResponseV3.ContextExtraction(
						contextStatus, contextReason, retryable, List.of(), ContextOrigin.NONE),
				null, null, List.of(), null, status, reason, List.of(), retryable);
	}

	private static PlaceCandidateResolutionResponseV3 fromV1(
			PlaceCandidateResolutionResponse source) {
		return new PlaceCandidateResolutionResponseV3(
				PlaceResolutionV3Contract.SCHEMA_VERSION, source.requestId(),
				PlaceResolutionV3Contract.PROCESSING_POLICY, source.input(), source.access(),
				v3Document(source.document()), v3Acquisition(source.acquisition()),
				v3Cleanup(source.cleanup()),
				new PlaceCandidateResolutionResponseV3.ContextExtraction(
						PlaceCandidateResolutionResponseV3.ContextExtractionStatus.valueOf(
								source.contextExtraction().status().name()),
						source.contextExtraction().reasonCode(),
						source.contextExtraction().retryable(),
						source.contextExtraction().warningCodes(), ContextOrigin.NONE),
				source.collectionContext(), null, source.places(), source.saveProof(),
				PlaceCandidateResolutionResponseV3.ResolutionStatus.valueOf(source.status().name()),
				source.reasonCode() == null ? null
						: PlaceCandidateResolutionResponseV3.ResolutionReasonCode.valueOf(
								source.reasonCode().name()),
				source.warningCodes(), source.retryable());
	}

	private static PlaceCandidateResolutionResponseV3 cacheAuthorizationRejected(
			String requestId,
			PlaceResolutionProjectionMapper.AcquiredV3 acquired) {
		return new PlaceCandidateResolutionResponseV3(
				PlaceResolutionV3Contract.SCHEMA_VERSION, requestId,
				PlaceResolutionV3Contract.PROCESSING_POLICY,
				acquired.input(), acquired.access(), acquired.document(), acquired.acquisition(),
				acquired.cleanup(),
				new PlaceCandidateResolutionResponseV3.ContextExtraction(
						PlaceCandidateResolutionResponseV3.ContextExtractionStatus
								.CACHE_POLICY_BLOCKED,
						"SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED", false, List.of(),
						ContextOrigin.NONE),
				null, null, List.of(), null,
				PlaceCandidateResolutionResponseV3.ResolutionStatus.POLICY_BLOCKED,
				PlaceCandidateResolutionResponseV3.ResolutionReasonCode
						.SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED,
				List.of(), false);
	}

	static PlaceCandidateResolutionResponseV3.SourceDocument v3Document(
			PlaceCandidateResolutionResponse.SourceDocument source) {
		if (source == null) {
			return null;
		}
		var provenance = source.provenance();
		return new PlaceCandidateResolutionResponseV3.SourceDocument(
				source.sourceUrl(), source.shortcode(), source.resolvedContentType(),
				source.caption(), source.coverage(),
				new PlaceCandidateResolutionResponseV3.Provenance(
						provenance.method(), provenance.actorId(), provenance.configuredBuild(),
						provenance.returnedBuild(), PlaceResolutionV3Contract.SOURCE_PROFILE_VERSION,
						provenance.collectedAt()),
				source.previewImageUrl());
	}

	static PlaceCandidateResolutionResponseV3.Acquisition v3Acquisition(
			StageOutcome<AcquisitionStatus> source) {
		return new PlaceCandidateResolutionResponseV3.Acquisition(
				source.status(), source.reasonCode(), source.retryable(), source.warningCodes());
	}

	static PlaceCandidateResolutionResponseV3.Cleanup v3Cleanup(
			StageOutcome<CleanupStatus> source) {
		return new PlaceCandidateResolutionResponseV3.Cleanup(
				source.status(), source.reasonCode(), source.retryable(), source.warningCodes());
	}

    private void stage(ResolvePlaceCandidatesCommand command,
            ResolvePlaceCandidatesCommand.StageObserver.Stage stage, long started) {
        try { command.stageObserver().record(stage, Math.max(0, this.nanoTime.getAsLong() - started)); }
        catch (RuntimeException ignored) { /* Metrics never change provider outcomes. */ }
    }

	private long remainingBudgetMillis(long overallDeadline) {
		long remainingNanos = overallDeadline - this.nanoTime.getAsLong();
		if (remainingNanos <= 0) {
			return 1;
		}
		return Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
	}

	private static ResolvePlaceCandidatesV2Result resolvedV2(
			PlaceCandidateResolutionResponseV3 response) {
		return new ResolvePlaceCandidatesV2Result.Resolved(response);
	}

    QualityLookupBatch lookupSourceEntries(ResolvePlaceCandidatesCommand command, long deadline,
            SourceContextSnapshot snapshot, String caption, AdmissionLease admission) {
        var identities = PlaceResolutionProjectionMapper.placeContexts(snapshot, caption);
        var plans = snapshot.placeContexts().stream().map(place -> KakaoQueryPolicyV2.compose(
                place, snapshot.collectionContext().regionText().value())).toList();
        var working = new ArrayList<WorkingPlace>();
        for (int i = 0; i < identities.size(); i++) {
            var plan = plans.get(i);
            var query = plan.eligible() ? new KakaoQueryPolicyV1.Query(plan.query(),
                    plan.query().getBytes(java.nio.charset.StandardCharsets.UTF_8).length) : null;
            working.add(new WorkingPlace(i + 1, PlaceResolutionProjectionMapper.placeFields(identities.get(i)),
                    plan.region().matcherRegion(), query, plan.eligible() ? notStartedLookup() : queryTooLongLookup(), plan));
        }
        if (!runtimePolicy.kakaoEnabled() || !runtimePolicy.kakaoConfigured()) {
            return new QualityLookupBatch(working.stream().map(WorkingPlace::lookup).toList(), plans,
                    ResolutionStatus.DISABLED, runtimePolicy.kakaoEnabled() ? "PROVIDER_CONFIGURATION_INVALID" : "PROVIDER_DISABLED", false);
        }
        if (working.isEmpty()) {
            boolean incomplete = snapshot.collectionContext().declaredPlaceCount().value() != null
                    && snapshot.collectionContext().declaredPlaceCount().value() > 0;
            return new QualityLookupBatch(List.of(), plans, incomplete ? ResolutionStatus.SOURCE_INCOMPLETE : ResolutionStatus.NO_CANDIDATE,
                    incomplete ? "PLACE_NAMES_MISSING" : "NO_PLACE_EVIDENCE", false);
        }
        if (working.stream().noneMatch(WorkingPlace::lookupEligible)) {
            return new QualityLookupBatch(working.stream().map(WorkingPlace::lookup).toList(), plans,
                    ResolutionStatus.SOURCE_INCOMPLETE, plans.stream().anyMatch(p -> p.region().localConflict())
                            ? "SOURCE_REGION_CONFLICT" : "QUERY_TOO_LONG", false);
        }
        var batch = executeLookups(command, deadline, working, admission);
        var root = projectRoot(snapshot, batch.places());
        return new QualityLookupBatch(batch.places().stream().map(WorkingPlace::lookup).toList(), plans,
                batch.overallDeadlineExceeded() ? ResolutionStatus.TIMED_OUT : root.status(),
                batch.overallDeadlineExceeded() ? "REQUEST_DEADLINE_EXCEEDED" : root.reason() == null ? null : root.reason().name(),
                batch.overallDeadlineExceeded() || root.retryable());
    }
    record QualityLookupBatch(List<PlaceLookupResult> lookups, List<KakaoQueryPolicyV2.Plan> plans,
            ResolutionStatus status, String reason, boolean retryable) { }

	private List<WorkingPlace> preparePlaces(
			List<PlaceContext> places,
			com.pinpop.placeresolution.application.port.out.context.CollectionContext collection) {
		String collectionRegion = collection.regionText().value();
		List<WorkingPlace> prepared = new ArrayList<>(places.size());
		for (int index = 0; index < places.size(); index++) {
			PlaceContext place = places.get(index);
			var region = EffectiveRegionResolverV1.resolve(
					collectionRegion, place.regionHint().value());
			var query = KakaoQueryPolicyV1.compose(region, place.placeName(), place.branchHint());
			PlaceLookupResult initialLookup = query.eligible()
					? notStartedLookup()
					: queryTooLongLookup();
			prepared.add(new WorkingPlace(
					index + 1,
					PlaceResolutionProjectionMapper.placeFields(place),
					region,
					query,
					initialLookup));
		}
		return List.copyOf(prepared);
	}

	private LookupBatch executeLookups(
			ResolvePlaceCandidatesCommand command,
			long overallDeadline,
			List<WorkingPlace> places,
			AdmissionLease admission) {
		long phaseStarted = this.nanoTime.getAsLong();
		long decisionDeadline = Math.min(
				saturatedAdd(
						phaseStarted,
						PlaceResolutionContract.LOOKUP_PHASE_DEADLINE.toNanos()),
				providerDeadline(overallDeadline));
		long dispatchCutoff = saturatedSubtract(
				decisionDeadline,
				PlaceResolutionContract.LOOKUP_DISPATCH_RESERVE.toNanos());
		List<WorkingPlace> completed = new ArrayList<>(places);
		List<WorkingPlace> eligible = places.stream().filter(WorkingPlace::lookupEligible).toList();
		List<LookupTask> active = new ArrayList<>(PlaceResolutionContract.LOOKUP_CONCURRENCY);
		int next = 0;
		boolean overallExpired = false;
		boolean interrupted = false;
		boolean stopIssued = false;
		boolean drained = false;
		long acceptanceFence = decisionDeadline;
		long drainDeadline = decisionDeadline;
		LookupBatch batch = null;
		Throwable primaryFailure = null;

		try {
			next = submitAvailableLookups(
					command,
					overallDeadline,
					decisionDeadline,
					dispatchCutoff,
					admission,
					eligible,
					0,
					active);
			while (!active.isEmpty()) {
				long now = this.nanoTime.getAsLong();
				if (command.cancellation().isCancelled() || now >= overallDeadline
						|| Thread.currentThread().isInterrupted()) {
					if (Thread.currentThread().isInterrupted()) {
						Thread.interrupted();
						interrupted = true;
					}
					overallExpired = true;
					acceptanceFence = Math.min(acceptanceFence, now);
					drainDeadline = Math.min(
							decisionDeadline,
							saturatedAdd(now, PlaceResolutionContract.LOOKUP_DISPATCH_RESERVE.toNanos()));
					break;
				}
				if (now >= decisionDeadline) {
					break;
				}
				long waitNanos = Math.min(
						decisionDeadline - now,
						CANCELLATION_OBSERVATION_INTERVAL.toNanos());
				try {
					awaitAnyLookupCompletion(active, waitNanos);
				}
				catch (TimeoutException exception) {
					// Recheck the cancellation and absolute decision fences on the shared clock.
				}
				catch (InterruptedException exception) {
					interrupted = true;
					overallExpired = true;
					long observed = this.nanoTime.getAsLong();
					acceptanceFence = Math.min(acceptanceFence, observed);
					drainDeadline = Math.min(
							decisionDeadline,
							saturatedAdd(observed,
									PlaceResolutionContract.LOOKUP_DISPATCH_RESERVE.toNanos()));
					break;
				}
				catch (ExecutionException exception) {
					throw new IllegalStateException("lookup completion signal failed", exception);
				}
				if (command.cancellation().isCancelled()
						|| this.nanoTime.getAsLong() >= overallDeadline) {
					continue;
				}
				collectCompletedLookups(
						active, completed, acceptanceFence, false);
				next = submitAvailableLookups(
						command,
						overallDeadline,
						decisionDeadline,
						dispatchCutoff,
						admission,
						eligible,
						next,
						active);
			}

			if (command.cancellation().isCancelled()
					|| this.nanoTime.getAsLong() >= overallDeadline) {
				overallExpired = true;
				long observed = this.nanoTime.getAsLong();
				acceptanceFence = Math.min(acceptanceFence, observed);
				drainDeadline = Math.min(
						decisionDeadline,
						saturatedAdd(observed,
								PlaceResolutionContract.LOOKUP_DISPATCH_RESERVE.toNanos()));
			}
			if (!active.isEmpty()) {
				cancelActiveLookups(active);
				stopIssued = true;
				interrupted |= drainActiveLookups(
						active, completed, acceptanceFence, overallExpired, drainDeadline);
			}
			drained = true;
			if (!overallExpired) {
				for (int index = next; index < eligible.size(); index++) {
					WorkingPlace place = eligible.get(index);
					WorkingPlace current = completed.get(place.ordinal() - 1);
					if (current.lookup().status() == PlaceLookupStatus.NOT_STARTED) {
						completed.set(
								place.ordinal() - 1, current.withLookup(timedOutLookup()));
					}
				}
			}
			batch = new LookupBatch(List.copyOf(completed), overallExpired);
		}
		catch (Throwable failure) {
			primaryFailure = failure;
		}

		if (!drained) {
			long observed = this.nanoTime.getAsLong();
			acceptanceFence = Math.min(acceptanceFence, observed);
			drainDeadline = Math.min(
					decisionDeadline,
					saturatedAdd(observed,
							PlaceResolutionContract.LOOKUP_DISPATCH_RESERVE.toNanos()));
			if (!stopIssued) {
				cancelActiveLookups(active);
			}
			try {
				interrupted |= drainActiveLookups(
						active, completed, acceptanceFence, true, drainDeadline);
			}
			catch (Throwable cleanupFailure) {
				primaryFailure = combineFailures(primaryFailure, cleanupFailure);
			}
		}
		try {
			this.lookupDispatcher.completeRequest(admission);
		}
		catch (Throwable cleanupFailure) {
			primaryFailure = combineFailures(primaryFailure, cleanupFailure);
		}
		if (interrupted) {
			Thread.currentThread().interrupt();
		}
		stage(command, ResolvePlaceCandidatesCommand.StageObserver.Stage.KAKAO, phaseStarted);
		if (primaryFailure != null) {
			throw propagate(primaryFailure);
		}
		return Objects.requireNonNull(batch, "lookup batch");
	}

	private static void awaitAnyLookupCompletion(
			List<LookupTask> active,
			long waitNanos) throws InterruptedException, ExecutionException, TimeoutException {
		CompletableFuture<?>[] completions = active.stream()
				.map(task -> task.handle().completionStage())
				.toArray(CompletableFuture[]::new);
		CompletableFuture<Void> signal = new CompletableFuture<>();
		for (CompletableFuture<?> completion : completions) {
			completion.whenComplete((ignored, failure) -> signal.complete(null));
		}
		signal.get(waitNanos, TimeUnit.NANOSECONDS);
	}

	private int submitAvailableLookups(
			ResolvePlaceCandidatesCommand command,
			long overallDeadline,
			long decisionDeadline,
			long dispatchCutoff,
			AdmissionLease admission,
			List<WorkingPlace> eligible,
			int next,
			List<LookupTask> active) {
		while (active.size() < PlaceResolutionContract.LOOKUP_CONCURRENCY
				&& next < eligible.size()
				&& !deadlineReached(command, overallDeadline)
				&& this.nanoTime.getAsLong() < dispatchCutoff) {
			WorkingPlace place = eligible.get(next++);
			long remainingNanos = decisionDeadline - this.nanoTime.getAsLong();
			if (remainingNanos <= 0 || command.cancellation().isCancelled()) {
				break;
			}
			KakaoLookupDispatcher.LookupHandle handle;
			try {
				handle = this.lookupDispatcher.submit(
						admission,
						place.ordinal(),
						new PlaceLookupCommand(
								place.query().value(),
								Duration.ofNanos(remainingNanos),
								() -> command.cancellation().isCancelled()
										|| deadlineExpired(overallDeadline),
								decisionDeadline,
								this.nanoTime),
						decisionDeadline,
						() -> command.cancellation().isCancelled()
								|| deadlineExpired(overallDeadline));
			}
			catch (CancellationException exception) {
				return next - 1;
			}
			Future<com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult> raw =
					handle.future();
			Future<PlaceLookupResult> projected = new ProjectedLookupFuture(raw, place);
			active.add(new LookupTask(place.ordinal(), handle, projected));
		}
		return next;
	}

	private static void cancelActiveLookups(List<LookupTask> active) {
		for (LookupTask task : active) {
			task.handle().cancel();
		}
	}

	private boolean drainActiveLookups(
			List<LookupTask> active,
			List<WorkingPlace> completed,
			long acceptanceFence,
			boolean overallExpired,
			long drainDeadline) {
		boolean interrupted = false;
		while (!active.isEmpty()) {
			try {
				collectCompletedLookups(
						active, completed, acceptanceFence, overallExpired);
			}
			catch (InterruptedException exception) {
				interrupted = true;
			}
			if (active.isEmpty()) {
				return interrupted;
			}
			long remaining = drainDeadline - this.nanoTime.getAsLong();
			if (remaining <= 0) {
				if (interrupted) {
					Thread.currentThread().interrupt();
				}
				throw new IllegalStateException(
						"Kakao lookup tasks did not naturally drain by the shared deadline");
			}
			try {
				awaitAnyLookupCompletion(active, remaining);
			}
			catch (TimeoutException exception) {
				throw new IllegalStateException(
						"Kakao lookup tasks did not naturally drain by the shared deadline",
						exception);
			}
			catch (InterruptedException exception) {
				interrupted = true;
			}
			catch (ExecutionException exception) {
				throw new IllegalStateException("lookup completion signal failed", exception);
			}
		}
		return interrupted;
	}

	private static void collectCompletedLookups(
			List<LookupTask> active,
			List<WorkingPlace> completed,
			long acceptanceFence,
			boolean overallExpired) throws InterruptedException {
		for (int index = 0; index < active.size();) {
			LookupTask task = active.get(index);
			if (!task.future().isDone()) {
				index++;
				continue;
			}
			WorkingPlace current = completed.get(task.ordinal() - 1);
			try {
				PlaceLookupResult result = task.future().get();
				PlaceLookupResult accepted = task.handle().terminalBeforeCancellation()
						&& task.handle().terminalAtNanos() < acceptanceFence
						? result
						: timedOutLookup();
				completed.set(task.ordinal() - 1, current.withLookup(accepted));
			}
			catch (CancellationException exception) {
				completed.set(
						task.ordinal() - 1,
						current.withLookup(overallExpired ? notStartedLookup() : timedOutLookup()));
			}
			catch (ExecutionException exception) {
				if (exception.getCause() instanceof CancellationException) {
					completed.set(
							task.ordinal() - 1,
							current.withLookup(
									overallExpired ? notStartedLookup() : timedOutLookup()));
				}
				else {
					active.remove(index);
					throw propagate(exception.getCause());
				}
			}
			active.remove(index);
		}
	}

	private static PlaceLookupResult projectLookup(
			WorkingPlace place,
			com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult source) {
		if (source instanceof com.pinpop.placeresolution.application.port.out.lookup
				.PlaceLookupResult.QueryRejected) {
			return queryTooLongLookup();
		}
		if (source instanceof com.pinpop.placeresolution.application.port.out.lookup
				.PlaceLookupResult.Failed failed) {
			return failedLookup(failed.failure());
		}
		var delivery = ((com.pinpop.placeresolution.application.port.out.lookup
				.PlaceLookupResult.Delivered) source).delivery();
		PlaceLookupSelection selected = delivery.select(observation ->
				place.qualityPlan() == null
                        ? retentionDecision(place.region(), place.fields().addressHint().value(), observation)
                        : ObservationRetentionPolicy.Decision.valueOf(com.pinpop.placeresolution.domain.region.RegionMatchPolicyV2.decide(
                                place.qualityPlan().region(), place.qualityPlan().kind() == KakaoQueryPolicyV2.Kind.FULL_ADDRESS,
                                place.fields().addressHint().value(), observation.addressName(), observation.roadAddressName()).name()));
		RegionMatchPolicyV1.CandidateRegionMatch grade = regionGrade(place.region());
		List<PlaceCandidateResolutionResponse.PlaceCandidate> candidates = selected.retained().stream()
				.map(observation -> PlaceResolutionProjectionMapper.candidate(
						place.ordinal(), observation, grade))
				.toList();
		var sourceCounts = selected.rejectionReasonCounts();
		RejectionReasonCounts counts = new RejectionReasonCounts(
				sourceCounts.regionAddressConflict(),
				sourceCounts.regionMismatch(),
				sourceCounts.regionUnverifiable(),
				sourceCounts.malformedDocument(),
				sourceCounts.duplicateProviderId(),
				sourceCounts.invalidPlaceUrl());
		List<LookupWarningCode> warnings = delivery.candidateLimitReached()
				? List.of(LookupWarningCode.CANDIDATE_LIMIT_REACHED) : List.of();
		PlaceLookupStatus status;
		PlaceLookupReasonCode reason = null;
		if (candidates.size() == 1) {
			status = PlaceLookupStatus.SINGLE_CANDIDATE;
		}
		else if (candidates.size() >= 2) {
			status = PlaceLookupStatus.AMBIGUOUS;
		}
		else {
			status = PlaceLookupStatus.NO_CANDIDATE;
			if (selected.observedCount() == 0) {
				reason = PlaceLookupReasonCode.KAKAO_ZERO_RESULTS;
			}
			else if (counts.regionAddressConflict() + counts.regionMismatch()
					+ counts.regionUnverifiable() > 0) {
				reason = PlaceLookupReasonCode.NO_REGION_MATCH;
			}
			else {
				reason = PlaceLookupReasonCode.ALL_DOCUMENTS_INVALID;
			}
		}
		return new PlaceLookupResult(
				status, reason, warnings, false,
				selected.observedCount(), candidates.size(), counts.total(),
				PlaceResolutionContract.REGION_POLICY_VERSION, counts,
				SelectionPolicyV1.requiresSelection(candidates), candidates);
	}

	private static ObservationRetentionPolicy.Decision retentionDecision(
			EffectiveRegionResolverV1.Resolution region,
			String sourceAddressHint,
			PlaceObservation observation) {
		return switch (RegionMatchPolicyV1.decide(
				region, observation.addressName(), observation.roadAddressName(), sourceAddressHint)) {
			case RETAIN_VERIFIED, RETAIN_UNVERIFIED, RETAIN_NOT_CONSTRAINED ->
				ObservationRetentionPolicy.Decision.RETAIN;
			case REGION_ADDRESS_CONFLICT ->
				ObservationRetentionPolicy.Decision.REGION_ADDRESS_CONFLICT;
			case REGION_MISMATCH -> ObservationRetentionPolicy.Decision.REGION_MISMATCH;
			case REGION_UNVERIFIABLE ->
				ObservationRetentionPolicy.Decision.REGION_UNVERIFIABLE;
		};
	}

	private static RegionMatchPolicyV1.CandidateRegionMatch regionGrade(
			EffectiveRegionResolverV1.Resolution region) {
		return switch (region.status()) {
			case CANONICAL -> RegionMatchPolicyV1.CandidateRegionMatch.VERIFIED;
			case RAW -> RegionMatchPolicyV1.CandidateRegionMatch.UNVERIFIED;
			case MISSING -> RegionMatchPolicyV1.CandidateRegionMatch.NOT_CONSTRAINED;
		};
	}

	private static RootOutcome projectRoot(
			CollectionContextExtractionResult extracted,
			List<WorkingPlace> places) {
		Integer declared = extracted.collectionContext().declaredPlaceCount().value();
		int actual = places.size();
		if (declared != null && declared < actual) {
			return new RootOutcome(
					ResolutionStatus.PARTIAL,
					ResolutionReasonCode.DECLARED_COUNT_CONFLICT,
					anyRetryable(places));
		}
		if (declared != null && declared > actual) {
			return new RootOutcome(
					ResolutionStatus.PARTIAL,
					ResolutionReasonCode.DECLARED_COUNT_SHORTFALL,
					anyRetryable(places));
		}
		boolean queryTooLong = places.stream().anyMatch(place ->
				place.lookup().status() == PlaceLookupStatus.SOURCE_INCOMPLETE);
		if (extracted.outcome().status()
				== com.pinpop.placeresolution.application.port.out.context
						.ContextExtractionStatus.PARTIAL || queryTooLong) {
			return new RootOutcome(
					ResolutionStatus.PARTIAL,
					ResolutionReasonCode.MIXED_PLACE_RESULTS,
					anyRetryable(places));
		}
		int retained = places.stream().mapToInt(place -> place.lookup().retainedCount()).sum();
		if (retained > 0) {
			boolean allHaveCandidate = places.stream().allMatch(place ->
					place.lookup().retainedCount() > 0);
			return allHaveCandidate
					? new RootOutcome(ResolutionStatus.READY, null, false)
					: new RootOutcome(
							ResolutionStatus.PARTIAL,
							ResolutionReasonCode.MIXED_PLACE_RESULTS,
							anyRetryable(places));
		}

		List<PlaceLookupResult> eligible = places.stream()
				.map(WorkingPlace::lookup)
				.filter(lookup -> lookup.status() != PlaceLookupStatus.SOURCE_INCOMPLETE)
				.toList();
		if (allStatus(eligible, PlaceLookupStatus.TIMED_OUT)) {
			return new RootOutcome(
					ResolutionStatus.TIMED_OUT, ResolutionReasonCode.KAKAO_TIMED_OUT, true);
		}
		if (allStatus(eligible, PlaceLookupStatus.RATE_LIMITED)) {
			return new RootOutcome(
					ResolutionStatus.RATE_LIMITED, ResolutionReasonCode.KAKAO_RATE_LIMITED, true);
		}
		if (allStatus(eligible, PlaceLookupStatus.FAILED)) {
			boolean retryable = eligible.stream().allMatch(PlaceLookupResult::retryable);
			return new RootOutcome(
					ResolutionStatus.FAILED, ResolutionReasonCode.KAKAO_FAILED, retryable);
		}
		if (allStatus(eligible, PlaceLookupStatus.NO_CANDIDATE)) {
			return new RootOutcome(
					ResolutionStatus.NO_CANDIDATE,
					ResolutionReasonCode.NO_MATCHING_CANDIDATE,
					false);
		}
		return new RootOutcome(
				ResolutionStatus.PARTIAL,
				ResolutionReasonCode.MIXED_PLACE_RESULTS,
				anyRetryable(places));
	}

	private static boolean allStatus(List<PlaceLookupResult> lookups, PlaceLookupStatus status) {
		return !lookups.isEmpty() && lookups.stream().allMatch(lookup -> lookup.status() == status);
	}

	private static boolean anyRetryable(List<WorkingPlace> places) {
		return places.stream().anyMatch(place -> place.lookup().retryable());
	}

	private static List<PlaceContextResolution> projectPlaces(List<WorkingPlace> places) {
		return places.stream().map(place -> {
			var fields = place.fields();
			return new PlaceContextResolution(
					fields.placeContextId(), fields.placeName(), fields.branchHint(),
					fields.regionHint(), fields.addressHint(), fields.contextHint(),
					PlaceResolutionProjectionMapper.effectiveRegion(place.region()),
					PlaceResolutionProjectionMapper.regionStatus(place.region()),
					place.lookup());
		}).toList();
	}

	private PlaceCandidateResolutionResponse preflightResponse(
			String requestId,
			PlaceCandidateResolutionResponse.Input input,
			StageOutcome<ContextExtractionStatus> context,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
		return response(
				requestId, initial(input), context, null, List.of(),
				ContextExtractionCounts.empty(), status, reason, retryable);
	}

	private PlaceCandidateResolutionResponse deadlineResponse(
			String requestId,
			PlaceResolutionProjectionMapper.Acquired acquired,
			StageOutcome<ContextExtractionStatus> context) {
		return response(
				requestId, acquired, context, null, List.of(),
				ContextExtractionCounts.empty(), ResolutionStatus.TIMED_OUT,
				ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED, true);
	}

	private PlaceCandidateResolutionResponse projectRejectedAcquisition(
			String requestId,
			PlaceResolutionProjectionMapper.Acquired rejected) {
		return switch (rejected.acquisition().status()) {
			case DISABLED -> response(
					requestId, rejected, contextNotStarted(), null, List.of(),
					ContextExtractionCounts.empty(), ResolutionStatus.DISABLED,
					configurationFailure(rejected.acquisition().reasonCode())
							? ResolutionReasonCode.PROVIDER_CONFIGURATION_INVALID
							: ResolutionReasonCode.PROVIDER_DISABLED,
					false);
			case BUSY -> response(
					requestId, rejected, contextNotStarted(), null, List.of(),
					ContextExtractionCounts.empty(), ResolutionStatus.BUSY,
					ResolutionReasonCode.CONCURRENCY_LIMITED, true);
			case TIMED_OUT -> response(
					requestId, rejected, contextNotStarted(), null, List.of(),
					ContextExtractionCounts.empty(), ResolutionStatus.TIMED_OUT,
					ResolutionReasonCode.APIFY_RUN_TIMED_OUT, true);
			case RATE_LIMITED -> response(
					requestId, rejected, contextNotStarted(), null, List.of(),
					ContextExtractionCounts.empty(), ResolutionStatus.RATE_LIMITED,
					ResolutionReasonCode.APIFY_RATE_LIMITED, true);
			case FAILED -> response(
					requestId, rejected, contextNotStarted(), null, List.of(),
					ContextExtractionCounts.empty(), ResolutionStatus.FAILED,
					ResolutionReasonCode.ACQUISITION_FAILED,
					rejected.acquisition().retryable());
			case NOT_STARTED, SUCCEEDED, UNSUPPORTED -> throw new IllegalStateException(
					"caption acquisition Rejected carried an impossible status");
		};
	}

	private PlaceCandidateResolutionResponse projectAcquiredFailure(
			String requestId,
			PlaceResolutionProjectionMapper.Acquired acquired) {
		return switch (acquired.acquisition().status()) {
			case TIMED_OUT -> response(
					requestId, acquired, contextNotStarted(), null, List.of(),
					ContextExtractionCounts.empty(), ResolutionStatus.TIMED_OUT,
					ResolutionReasonCode.APIFY_RUN_TIMED_OUT, true);
			case RATE_LIMITED -> response(
					requestId, acquired, contextNotStarted(), null, List.of(),
					ContextExtractionCounts.empty(), ResolutionStatus.RATE_LIMITED,
					ResolutionReasonCode.APIFY_RATE_LIMITED, true);
			case FAILED -> response(
					requestId, acquired, contextNotStarted(), null, List.of(),
					ContextExtractionCounts.empty(), ResolutionStatus.FAILED,
					ResolutionReasonCode.ACQUISITION_FAILED,
					acquired.acquisition().retryable());
			case NOT_STARTED, UNSUPPORTED, DISABLED, BUSY -> throw new IllegalStateException(
					"an open acquisition session carried an impossible local-admission status");
			case SUCCEEDED -> throw new IllegalStateException(
					"successful acquisition is not a failure projection");
		};
	}

	private static boolean configurationFailure(String reasonCode) {
		return "MISSING_CONFIGURATION".equals(reasonCode)
				|| "PROVIDER_CONFIGURATION_INVALID".equals(reasonCode)
				|| "APIFY_BUILD_UNAVAILABLE".equals(reasonCode)
				|| "APIFY_COST_LIMIT_UNAVAILABLE".equals(reasonCode);
	}

	private PlaceCandidateResolutionResponse response(
			String requestId,
			PlaceResolutionProjectionMapper.Acquired acquired,
			StageOutcome<ContextExtractionStatus> context,
			CollectionContext collection,
			List<PlaceContextResolution> places,
			ContextExtractionCounts counts,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
		List<ResolutionWarningCode> warnings = new ArrayList<>(warnings(
				acquired.document(), places, counts));
		String saveProof = null;
		if (proofEligible(status, places)) {
			PlaceSaveProofIssueResult issued = Objects.requireNonNull(
					this.proofIssuer.issue(proofInput(requestId, acquired.document(), places)),
					"proof issuer result");
			if (issued instanceof PlaceSaveProofIssueResult.Issued success) {
				saveProof = success.saveProof();
			}
			else {
				warnings.add(ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
			}
		}
		return new PlaceCandidateResolutionResponse(
				PlaceResolutionContract.SCHEMA_VERSION,
				requestId,
				PlaceResolutionContract.PROCESSING_POLICY,
				acquired.input(),
				acquired.access(),
				acquired.document(),
				acquired.acquisition(),
				acquired.cleanup(),
				context,
				collection,
				places,
				saveProof,
				status,
				reason,
				List.copyOf(warnings),
				retryable);
	}

	private static boolean proofEligible(
			ResolutionStatus status,
			List<PlaceContextResolution> places) {
		return (status == ResolutionStatus.READY || status == ResolutionStatus.PARTIAL)
				&& places.stream().anyMatch(place ->
						(place.lookup().status() == PlaceLookupStatus.SINGLE_CANDIDATE
								|| place.lookup().status() == PlaceLookupStatus.AMBIGUOUS)
								&& !place.lookup().candidates().isEmpty());
	}

	private static PlaceSaveProofClaims.Input proofInput(
			String requestId,
			PlaceCandidateResolutionResponse.SourceDocument document,
			List<PlaceContextResolution> places) {
		if (document == null) {
			throw new IllegalArgumentException("eligible proof requires an acquired source document");
		}
		PlaceSaveProofClaims.PreviewObservation preview = document.previewImageUrl() == null
				? null
				: new PlaceSaveProofClaims.PreviewObservation(
						document.previewImageUrl(),
						Instant.parse(document.provenance().collectedAt()).getEpochSecond(),
						"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");
		PlaceSaveProofClaims.Source source = new PlaceSaveProofClaims.Source(
				document.sourceUrl(),
				"INSTAGRAM",
				document.resolvedContentType().name(),
				preview);
		List<PlaceSaveProofClaims.Candidate> candidates = places.stream()
				.flatMap(place -> place.lookup().candidates().stream().map(candidate ->
						new PlaceSaveProofClaims.Candidate(
								place.placeContextId(),
								place.placeName().value(),
								candidate.candidateId(),
								candidate.provider(),
								candidate.providerPlaceId(),
								candidate.placeName(),
								candidate.categoryName(),
								candidate.categoryGroupCode(),
								candidate.categoryGroupName(),
								candidate.phone(),
								candidate.addressName(),
								candidate.roadAddressName(),
								candidate.longitude(),
								candidate.latitude(),
								candidate.placeUrl(),
								candidate.providerRank(),
								candidate.regionMatch().name())))
				.toList();
		return new PlaceSaveProofClaims.Input(requestId, source, candidates);
	}

	private static List<ResolutionWarningCode> warnings(
			PlaceCandidateResolutionResponse.SourceDocument document,
			List<PlaceContextResolution> places,
			ContextExtractionCounts counts) {
		List<ResolutionWarningCode> warnings = new ArrayList<>();
		if (document != null
				&& document.caption().status()
						== PlaceCandidateResolutionResponse.CaptionStatus.TRUNCATED) {
			warnings.add(ResolutionWarningCode.CAPTION_TRUNCATED);
		}
		if (counts.namedPlaceLimitReached()) {
			warnings.add(ResolutionWarningCode.PLACE_CONTEXT_LIMIT_REACHED);
		}
		if (counts.droppedPlaceItemCount() > 0 && !places.isEmpty()) {
			warnings.add(ResolutionWarningCode.SOME_PLACE_NAMES_MISSING);
		}
		if (places.stream().flatMap(place -> place.lookup().candidates().stream())
				.anyMatch(candidate -> candidate.regionMatch() != CandidateRegionMatch.VERIFIED)) {
			warnings.add(ResolutionWarningCode.SOME_CANDIDATES_UNVERIFIED);
		}
		if (places.stream().anyMatch(place ->
				place.lookup().status() == PlaceLookupStatus.TIMED_OUT
						|| place.lookup().status() == PlaceLookupStatus.RATE_LIMITED
						|| place.lookup().status() == PlaceLookupStatus.FAILED)) {
			warnings.add(ResolutionWarningCode.SOME_LOOKUPS_FAILED);
		}
		if (places.stream().anyMatch(place -> place.lookup().warningCodes()
				.contains(LookupWarningCode.CANDIDATE_LIMIT_REACHED))) {
			warnings.add(ResolutionWarningCode.CANDIDATE_LIMIT_REACHED);
		}
		return List.copyOf(warnings);
	}

	private static PlaceResolutionProjectionMapper.Acquired initial(
			PlaceCandidateResolutionResponse.Input input) {
		return new PlaceResolutionProjectionMapper.Acquired(
				input,
				new Access(AccessDecision.NOT_EVALUATED,
						PlaceResolutionContract.ACCESS_POLICY_VERSION),
				null,
				new StageOutcome<>(AcquisitionStatus.NOT_STARTED, null, false, List.of()),
				new StageOutcome<>(CleanupStatus.NOT_APPLICABLE, null, false, List.of()));
	}

	private static StageOutcome<ContextExtractionStatus> contextNotStarted() {
		return new StageOutcome<>(ContextExtractionStatus.NOT_STARTED, null, false, List.of());
	}

	private static StageOutcome<ContextExtractionStatus> contextDisabled(String reason) {
		return new StageOutcome<>(ContextExtractionStatus.DISABLED, reason, false, List.of());
	}

	private static StageOutcome<ContextExtractionStatus> skippedContext(String reason) {
		return new StageOutcome<>(ContextExtractionStatus.SKIPPED, reason, false, List.of());
	}

	private static PlaceLookupResult notStartedLookup() {
		return new PlaceLookupResult(
				PlaceLookupStatus.NOT_STARTED, null, List.of(), false,
				0, 0, 0, PlaceResolutionContract.REGION_POLICY_VERSION,
				NO_REJECTIONS, false, List.of());
	}

	private static PlaceLookupResult queryTooLongLookup() {
		return new PlaceLookupResult(
				PlaceLookupStatus.SOURCE_INCOMPLETE,
				PlaceLookupReasonCode.QUERY_TOO_LONG,
				List.of(), false, 0, 0, 0,
				PlaceResolutionContract.REGION_POLICY_VERSION,
				NO_REJECTIONS, false, List.of());
	}

	private static PlaceLookupResult timedOutLookup() {
		return new PlaceLookupResult(
				PlaceLookupStatus.TIMED_OUT,
				PlaceLookupReasonCode.KAKAO_TIMED_OUT,
				List.of(), true, 0, 0, 0,
				PlaceResolutionContract.REGION_POLICY_VERSION,
				NO_REJECTIONS, false, List.of());
	}

	private static PlaceLookupResult failedLookup(PlaceLookupFailure source) {
		PlaceLookupStatus status = switch (source.reason()) {
			case CANCELLED, TIMED_OUT -> PlaceLookupStatus.TIMED_OUT;
			case RATE_LIMITED -> PlaceLookupStatus.RATE_LIMITED;
			case TRANSPORT_FAILED, PROTOCOL_ERROR -> PlaceLookupStatus.FAILED;
		};
		return new PlaceLookupResult(
				status,
				PlaceLookupReasonCode.valueOf(source.reasonCode()),
				List.of(), source.retryable(), 0, 0, 0,
				PlaceResolutionContract.REGION_POLICY_VERSION,
				NO_REJECTIONS, false, List.of());
	}

	private static boolean readyForContext(PlaceResolutionProjectionMapper.Acquired acquired) {
		return acquired.acquisition().status() == AcquisitionStatus.SUCCEEDED
				&& acquired.cleanup().status() == CleanupStatus.SUCCEEDED
				&& acquired.document() != null
				&& acquired.document().caption().status()
						!= PlaceCandidateResolutionResponse.CaptionStatus.OMITTED;
	}

	private static boolean terminalContext(ContextExtractionStatus status) {
		return status == ContextExtractionStatus.SAFETY_BLOCKED
				|| status == ContextExtractionStatus.INVALID_OUTPUT
				|| status == ContextExtractionStatus.TIMED_OUT
				|| status == ContextExtractionStatus.RATE_LIMITED
				|| status == ContextExtractionStatus.FAILED;
	}

	private Duration providerBudget(long overallDeadline) {
		long remaining = providerDeadline(overallDeadline) - this.nanoTime.getAsLong();
		return remaining <= 0 ? Duration.ZERO : Duration.ofNanos(remaining);
	}

	private Duration cappedProviderBudget(long overallDeadline, Duration cap) {
		Duration remaining = providerBudget(overallDeadline);
		return remaining.compareTo(cap) > 0 ? cap : remaining;
	}

	private long providerDeadline(long overallDeadline) {
		return overallDeadline - PlaceResolutionContract.LOCAL_ORCHESTRATION_RESERVE.toNanos();
	}

	private boolean deadlineReached(
			ResolvePlaceCandidatesCommand command,
			long overallDeadline) {
		return command.cancellation().isCancelled() || deadlineExpired(overallDeadline);
	}

	private boolean deadlineExpired(long overallDeadline) {
		return this.nanoTime.getAsLong() >= overallDeadline;
	}

	private static long saturatedAdd(long left, long right) {
		try {
			return Math.addExact(left, right);
		}
		catch (ArithmeticException exception) {
			return Long.MAX_VALUE;
		}
	}

	private static ResolvePlaceCandidatesResult resolved(
			PlaceCandidateResolutionResponse response) {
		return new ResolvePlaceCandidatesResult.Resolved(response);
	}

	private static ResolvePlaceCandidatesResult.InputFailure inputFailure(
			PreviewInputFailure source) {
		return ResolvePlaceCandidatesResult.InputFailure.valueOf(source.name());
	}

	private static RuntimeException propagate(Throwable cause) {
		if (cause instanceof RuntimeException runtimeException) {
			return runtimeException;
		}
		if (cause instanceof Error error) {
			throw error;
		}
		return new IllegalStateException("lookup task failed without a runtime cause", cause);
	}

	private static Throwable combineFailures(Throwable primary, Throwable secondary) {
		if (primary == null) {
			return secondary;
		}
		if (primary != secondary) {
			primary.addSuppressed(secondary);
		}
		return primary;
	}

	private static long saturatedSubtract(long left, long right) {
		try {
			return Math.subtractExact(left, right);
		}
		catch (ArithmeticException exception) {
			return Long.MIN_VALUE;
		}
	}

	private record WorkingPlace(
			int ordinal,
			PlaceResolutionProjectionMapper.PlaceFields fields,
			EffectiveRegionResolverV1.Resolution region,
			KakaoQueryPolicyV1.Query query,
			PlaceLookupResult lookup, KakaoQueryPolicyV2.Plan qualityPlan) {
        private WorkingPlace(int ordinal, PlaceResolutionProjectionMapper.PlaceFields fields,
                EffectiveRegionResolverV1.Resolution region, KakaoQueryPolicyV1.Query query, PlaceLookupResult lookup) {
            this(ordinal, fields, region, query, lookup, null);
        }

		private WorkingPlace {
			Objects.requireNonNull(fields, "fields");
			Objects.requireNonNull(region, "region");

			Objects.requireNonNull(lookup, "lookup");
		}

		private boolean lookupEligible() {
			return this.query != null && this.query.eligible();
		}

		private WorkingPlace withLookup(PlaceLookupResult next) {
			return new WorkingPlace(this.ordinal, this.fields, this.region, this.query, next, this.qualityPlan);
		}
	}

	private record LookupTask(
			int ordinal,
			KakaoLookupDispatcher.LookupHandle handle,
			Future<PlaceLookupResult> future) {
	}

	private static final class ProjectedLookupFuture implements Future<PlaceLookupResult> {

		private final Future<com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult>
				source;
		private final WorkingPlace place;

		private ProjectedLookupFuture(
				Future<com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult> source,
				WorkingPlace place) {
			this.source = source;
			this.place = place;
		}

		@Override
		public boolean cancel(boolean mayInterruptIfRunning) {
			return this.source.cancel(mayInterruptIfRunning);
		}

		@Override
		public boolean isCancelled() {
			return this.source.isCancelled();
		}

		@Override
		public boolean isDone() {
			return this.source.isDone();
		}

		@Override
		public PlaceLookupResult get() throws InterruptedException, ExecutionException {
			return projectLookup(this.place, this.source.get());
		}

		@Override
		public PlaceLookupResult get(long timeout, TimeUnit unit)
				throws InterruptedException, ExecutionException, TimeoutException {
			return projectLookup(this.place, this.source.get(timeout, unit));
		}
	}

	private record LookupBatch(List<WorkingPlace> places, boolean overallDeadlineExceeded) {
	}

	private record RootOutcome(
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
	}
}
