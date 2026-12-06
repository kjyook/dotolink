package com.pinpop.placeresolution.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.extraction.application.port.in.AccessDecision;
import com.pinpop.extraction.application.port.in.AccessDescriptor;
import com.pinpop.extraction.application.port.in.AcquisitionOutcome;
import com.pinpop.extraction.application.port.in.AcquisitionStatus;
import com.pinpop.extraction.application.port.in.AuthorizeDerivedPersistenceUseCase;
import com.pinpop.extraction.application.port.in.Caption;
import com.pinpop.extraction.application.port.in.CaptionAcquisitionHandoff;
import com.pinpop.extraction.application.port.in.CaptionAcquisitionSession;
import com.pinpop.extraction.application.port.in.CleanupOutcome;
import com.pinpop.extraction.application.port.in.CleanupStatus;
import com.pinpop.extraction.application.port.in.Coverage;
import com.pinpop.extraction.application.port.in.DerivedPersistenceAuthorization;
import com.pinpop.extraction.application.port.in.InputDescriptor;
import com.pinpop.extraction.application.port.in.NormalizeInstagramUrlUseCase;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionResult;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionUseCase;
import com.pinpop.extraction.application.port.in.PreviewContract;
import com.pinpop.extraction.application.port.in.Provenance;
import com.pinpop.extraction.application.port.in.ResolvedContentType;
import com.pinpop.extraction.application.port.in.SourceDocument;
import com.pinpop.extraction.application.port.in.SourcePreviewObservation;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.placeresolution.application.port.in.CheckSourceContextCacheReadinessUseCase;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3;
import com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesV2Result;
import com.pinpop.placeresolution.application.port.in.SourceContextCacheIdentityUseCase;
import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtraction;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtractionCommand;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionCounts;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionOutcome;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.context.SourceContextDigests;
import com.pinpop.placeresolution.application.port.out.context.SourceContextExtraction;
import com.pinpop.placeresolution.application.port.out.context.SourceContextExtractionResult;
import com.pinpop.placeresolution.application.port.out.context.SourceContextField;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCache;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheRecord;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookup;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupCommand;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupDelivery;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceObservation;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofClaimsV2;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofIssueResult;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofIssuer;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV2Issuer;
import com.pinpop.placeresolution.infrastructure.context.SourceContextCanonicalizer;
import com.pinpop.placeresolution.infrastructure.context.SourceContextMapperV2;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV2;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.CancellationSignal;
import com.pinpop.providerconcurrency.application.port.in.DispatcherWorkerLease;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.StageBypassCommand;
import com.pinpop.providerconcurrency.application.port.in.StageLease;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

public class PlaceCandidateResolutionV2ServiceTest {

	@Test
	void flagOffReturnsTheExactDisabledTerminalWithoutAnyProviderOrCacheCall() {
		Fixture fixture = fixture(false, true, true);
		PlaceCandidateResolutionResponseV3 response = fixture.resolve();

		assertThat(response.contextExtraction().status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ContextExtractionStatus.DISABLED);
		assertThat(response.contextExtraction().reasonCode())
				.isEqualTo("SOURCE_CONTEXT_CACHE_DISABLED");
		assertThat(response.status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ResolutionStatus.DISABLED);
		assertThat(response.document()).isNull();
		verify(fixture.captionAcquisition, never()).preflight(
				org.mockito.ArgumentMatchers.any());
		verify(fixture.modelReadiness, never()).check();
		verify(fixture.cache, never()).find(
				org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
				org.mockito.ArgumentMatchers.anyLong());
	}

	@Test
	void registryOrDatabaseNotReadyStopsBeforePaidAcquisition() {
		Fixture fixture = fixture(true, false, false);
		PlaceCandidateResolutionResponseV3 response = fixture.resolve();

		assertThat(response.contextExtraction().reasonCode())
				.isEqualTo("SOURCE_CONTEXT_CACHE_NOT_READY");
		assertThat(response.reasonCode()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ResolutionReasonCode
						.PROVIDER_CONFIGURATION_INVALID);
		verify(fixture.captionAcquisition, never()).preflight(
				org.mockito.ArgumentMatchers.any());
		verify(fixture.cache, never()).find(
				org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
				org.mockito.ArgumentMatchers.anyLong());
	}

	@Test
	void currentPublicDiscriminatorRejectionUsesTheClosedPolicyTerminal() {
		OpenCaptionAcquisitionUseCase acquisition = command ->
				new OpenCaptionAcquisitionResult.Open(unauthorizedSession(command));
		SourceContextCache cache = mock(SourceContextCache.class);
		AuthorizeDerivedPersistenceUseCase authorization = mock(
				AuthorizeDerivedPersistenceUseCase.class);
		when(authorization.ready()).thenReturn(true);
		PlaceCandidateResolutionService service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true, true, true),
				new NormalizeInstagramUrlService(), mock(CheckModelInferenceReadinessUseCase.class),
				acquisition, mock(CollectionContextExtraction.class),
				mock(KakaoLookupDispatcher.class),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				mock(PlaceSaveProofIssuer.class), authorization, () -> true,
				mock(SourceContextExtraction.class),
				mock(SourceContextCacheIdentityUseCase.class), cache,
				mock(PlaceSaveProofV2Issuer.class));

		PlaceCandidateResolutionResponseV3 response = ((ResolvePlaceCandidatesV2Result.Resolved)
				service.resolveV2(new ResolvePlaceCandidatesCommand(
						"req-private", "https://www.instagram.com/p/DemoPlace0X/",
						() -> false, Duration.ofSeconds(120)))).response();

		assertThat(response.contextExtraction().status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ContextExtractionStatus.CACHE_POLICY_BLOCKED);
		assertThat(response.contextExtraction().reasonCode())
				.isEqualTo("SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED");
		assertThat(response.status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ResolutionStatus.POLICY_BLOCKED);
		assertThat(response.retryable()).isFalse();
		assertThat(response.document()).isNull();
		assertThat(response.cleanup().status().name()).isEqualTo("SUCCEEDED");
		verify(cache, never()).find(
				org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
				org.mockito.ArgumentMatchers.anyLong());
	}

	@Test
	void truncatedAndCacheFailuresUseClosedTerminalsWithoutDownstreamProviders() {
		CheckModelInferenceReadinessUseCase model = mock(CheckModelInferenceReadinessUseCase.class);
		SourceContextCache truncatedCache = mock(SourceContextCache.class);
		AuthorizeDerivedPersistenceUseCase truncatedAuthorization = mock(
				AuthorizeDerivedPersistenceUseCase.class);
		when(truncatedAuthorization.ready()).thenReturn(true);
		String commonTruncatedPrefix = "가".repeat(6_000);
		OpenCaptionAcquisitionUseCase truncatedAcquisition = command ->
				new OpenCaptionAcquisitionResult.Open(
						session(command, Caption.fromRawText(
								commonTruncatedPrefix + command.requestId())));
		PlaceCandidateResolutionService truncatedService = activeService(
				truncatedAcquisition, model, truncatedCache, truncatedAuthorization);
		PlaceCandidateResolutionResponseV3 truncatedA = resolve(
				truncatedService, "req-truncated-tail-a");
		PlaceCandidateResolutionResponseV3 truncatedB = resolve(
				truncatedService, "req-truncated-tail-b");
		assertThat(truncatedA.contextExtraction().reasonCode())
				.isEqualTo("SOURCE_CONTEXT_CACHE_REQUIRES_COMPLETE_CAPTION");
		assertThat(truncatedA.status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ResolutionStatus.SOURCE_INCOMPLETE);
		assertThat(truncatedB.contextExtraction()).isEqualTo(truncatedA.contextExtraction());
		assertThat(truncatedB.document().caption().text())
				.isEqualTo(truncatedA.document().caption().text());
		verify(truncatedCache, never()).find(
				org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
				org.mockito.ArgumentMatchers.anyLong());

		SourceContextCache failingCache = mock(SourceContextCache.class);
		AuthorizeDerivedPersistenceUseCase allowed = mock(AuthorizeDerivedPersistenceUseCase.class);
		when(allowed.ready()).thenReturn(true);
		when(allowed.authorize(org.mockito.ArgumentMatchers.any())).thenReturn(
				new DerivedPersistenceAuthorization(
						DerivedPersistenceAuthorization.Decision
								.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,
						DerivedPersistenceAuthorization.POLICY_VERSION));
		when(failingCache.find(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(
						new SourceContextCacheResult.Failed(
								SourceContextCacheResult.Reason.UNAVAILABLE),
						new SourceContextCacheResult.Failed(
								SourceContextCacheResult.Reason.INTEGRITY_FAILURE));
		PlaceCandidateResolutionService failingService = activeService(
				command -> new OpenCaptionAcquisitionResult.Open(session(command)),
				model, failingCache, allowed);
		PlaceCandidateResolutionResponseV3 unavailable = resolve(failingService, "req-unavailable");
		PlaceCandidateResolutionResponseV3 corrupt = resolve(failingService, "req-corrupt");
		assertThat(unavailable.contextExtraction().status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ContextExtractionStatus.CACHE_UNAVAILABLE);
		assertThat(unavailable.retryable()).isTrue();
		assertThat(corrupt.contextExtraction().status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ContextExtractionStatus.CACHE_INTEGRITY_FAILED);
		assertThat(corrupt.retryable()).isFalse();
		verify(model, never()).check();
	}

	@Test
	void cacheTimeoutDistinguishesRemainingRequestBudgetFromExpiredDeadline() {
		AtomicLong nanos = new AtomicLong();
		OpenCaptionAcquisitionUseCase acquisition = command ->
				new OpenCaptionAcquisitionResult.Open(session(command));
		CheckModelInferenceReadinessUseCase model = mock(CheckModelInferenceReadinessUseCase.class);
		SourceContextCache cache = mock(SourceContextCache.class);
		AuthorizeDerivedPersistenceUseCase authorization = mock(
				AuthorizeDerivedPersistenceUseCase.class);
		when(authorization.ready()).thenReturn(true);
		when(authorization.authorize(org.mockito.ArgumentMatchers.any())).thenReturn(
				new DerivedPersistenceAuthorization(
						DerivedPersistenceAuthorization.Decision
								.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,
						DerivedPersistenceAuthorization.POLICY_VERSION));
		when(cache.find(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(new SourceContextCacheResult.Failed(
						SourceContextCacheResult.Reason.TIMED_OUT))
				.thenAnswer(ignored -> {
					nanos.addAndGet(Duration.ofSeconds(121).toNanos());
					return new SourceContextCacheResult.Failed(
							SourceContextCacheResult.Reason.TIMED_OUT);
				});
		byte[] content = new byte[32];
		byte[] contract = new byte[32];
		contract[0] = 1;
		PlaceCandidateResolutionService service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true, true, true),
				new NormalizeInstagramUrlService(), model, acquisition,
				mock(CollectionContextExtraction.class), mock(KakaoLookupDispatcher.class),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				mock(PlaceSaveProofIssuer.class), authorization, () -> true,
				mock(SourceContextExtraction.class), ignored ->
						new SourceContextCacheIdentityUseCase.Identity(content, contract),
				cache, mock(PlaceSaveProofV2Issuer.class), nanos::get);

		PlaceCandidateResolutionResponseV3 availableBudget = resolve(service, "req-timeout-open");
		PlaceCandidateResolutionResponseV3 expiredBudget = resolve(service, "req-timeout-expired");

		assertThat(availableBudget.contextExtraction().status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ContextExtractionStatus.CACHE_UNAVAILABLE);
		assertThat(availableBudget.contextExtraction().reasonCode())
				.isEqualTo("SOURCE_CONTEXT_CACHE_UNAVAILABLE");
		assertThat(availableBudget.status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ResolutionStatus.FAILED);
		assertThat(availableBudget.retryable()).isTrue();
		assertThat(expiredBudget.contextExtraction().status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ContextExtractionStatus.TIMED_OUT);
		assertThat(expiredBudget.contextExtraction().reasonCode())
				.isEqualTo("SOURCE_CONTEXT_CACHE_TIMED_OUT");
		assertThat(expiredBudget.status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ResolutionStatus.TIMED_OUT);
		assertThat(expiredBudget.reasonCode()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ResolutionReasonCode
						.REQUEST_DEADLINE_EXCEEDED);
		assertThat(expiredBudget.retryable()).isTrue();
		verify(model, never()).check();
	}

	@Test
	void validatedCacheHitPublishesPresentationWithoutCheckingOrCallingGemini() {
		var progress = new java.util.ArrayList<String>();
		OpenCaptionAcquisitionUseCase acquisition = command ->
				new OpenCaptionAcquisitionResult.Open(session(command));
		CheckModelInferenceReadinessUseCase model = mock(CheckModelInferenceReadinessUseCase.class);
		SourceContextCache cache = mock(SourceContextCache.class);
		AuthorizeDerivedPersistenceUseCase authorization = mock(
				AuthorizeDerivedPersistenceUseCase.class);
		when(authorization.ready()).thenReturn(true);
		when(authorization.authorize(org.mockito.ArgumentMatchers.any())).thenReturn(
				new DerivedPersistenceAuthorization(
						DerivedPersistenceAuthorization.Decision
								.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,
						DerivedPersistenceAuthorization.POLICY_VERSION));
		byte[] content = new byte[32];
		byte[] contract = new byte[32];
		contract[0] = 1;
		SourceContextCacheIdentityUseCase identity = ignored ->
				new SourceContextCacheIdentityUseCase.Identity(content, contract);
		SourceContextSnapshot snapshot = noCandidateSnapshot();
		SourceContextDigests digests = new SourceContextDigests(content, contract,
				new byte[32], "{}");
		when(cache.find(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.eq("성수 카페 모음"),
				org.mockito.ArgumentMatchers.anyLong())).thenReturn(
				new SourceContextCacheResult.Found(
						new SourceContextCacheRecord(UUID.randomUUID(), snapshot, digests),
						SourceContextCacheResult.Origin.HIT));
		PlaceCandidateResolutionService service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true, true, true),
				new NormalizeInstagramUrlService(), model, acquisition,
				mock(CollectionContextExtraction.class),
				mock(KakaoLookupDispatcher.class),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				mock(PlaceSaveProofIssuer.class), authorization, () -> true,
				mock(SourceContextExtraction.class), identity, cache,
				mock(PlaceSaveProofV2Issuer.class));

		PlaceCandidateResolutionResponseV3 response = ((ResolvePlaceCandidatesV2Result.Resolved)
				service.resolveV2(new ResolvePlaceCandidatesCommand(
						"req-hit", "https://www.instagram.com/p/DemoPlace0X/",
						() -> false, Duration.ofSeconds(120), stage -> progress.add(stage.name())))).response();

		assertThat(progress).containsExactly("COLLECTING_SOURCE", "ORGANIZING_PLACES");
		assertThat(response.contextExtraction().origin()).describedAs("%s", response).isEqualTo(
				PlaceCandidateResolutionResponseV3.ContextOrigin.SHARED_VALIDATED_CACHE);
		assertThat(response.sourcePresentation().title()).isEqualTo("성수 카페 모음");
		assertThat(response.status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ResolutionStatus.NO_CANDIDATE);
		verify(model, never()).check();
	}

	@Test
	void cacheMissCallsGeminiOnceAndPublishesOnlyTheCommittedWinner() {
		var progress = new java.util.ArrayList<String>();
		OpenCaptionAcquisitionUseCase acquisition = command ->
				new OpenCaptionAcquisitionResult.Open(session(command));
		CheckModelInferenceReadinessUseCase model = mock(CheckModelInferenceReadinessUseCase.class);
		when(model.check()).thenReturn(new ModelInferenceReadiness.Ready(
				new ModelInferenceSession() { }));
		SourceContextCache cache = mock(SourceContextCache.class);
		AuthorizeDerivedPersistenceUseCase authorization = mock(
				AuthorizeDerivedPersistenceUseCase.class);
		when(authorization.ready()).thenReturn(true);
		when(authorization.authorize(org.mockito.ArgumentMatchers.any())).thenReturn(
				new DerivedPersistenceAuthorization(
						DerivedPersistenceAuthorization.Decision
								.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,
						DerivedPersistenceAuthorization.POLICY_VERSION));
		byte[] content = new byte[32];
		byte[] contract = new byte[32];
		contract[0] = 1;
		SourceContextCacheIdentityUseCase identity = ignored ->
				new SourceContextCacheIdentityUseCase.Identity(content, contract);
		SourceContextSnapshot snapshot = noCandidateSnapshot();
		SourceContextDigests digests = new SourceContextDigests(content, contract,
				new byte[32], "{}");
		SourceContextExtraction extraction = mock(SourceContextExtraction.class);
		when(extraction.extractSourceContext(org.mockito.ArgumentMatchers.any())).thenReturn(
				new SourceContextExtractionResult(
						new ContextExtractionOutcome(ContextExtractionStatus.NO_CANDIDATE,
								"NO_SUPPORTED_PLACE", false, List.of()),
						ContextExtractionCounts.empty(), snapshot, digests));
		when(cache.find(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(new SourceContextCacheResult.NotFound());
		SourceContextCacheRecord committed = new SourceContextCacheRecord(
				UUID.randomUUID(), snapshot, digests);
		when(cache.insertOrRead(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.anyLong())).thenReturn(
				new SourceContextCacheResult.Found(
						committed, SourceContextCacheResult.Origin.MISS_WON));
		PlaceCandidateResolutionService service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true, true, true),
				new NormalizeInstagramUrlService(), model, acquisition,
				mock(CollectionContextExtraction.class), mock(KakaoLookupDispatcher.class),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				mock(PlaceSaveProofIssuer.class), authorization, () -> true, extraction,
				identity, cache, mock(PlaceSaveProofV2Issuer.class));

		PlaceCandidateResolutionResponseV3 response = ((ResolvePlaceCandidatesV2Result.Resolved)
				service.resolveV2(new ResolvePlaceCandidatesCommand(
						"req-miss", "https://www.instagram.com/p/DemoPlace0X/",
						() -> false, Duration.ofSeconds(120), stage -> progress.add(stage.name())))).response();

		assertThat(progress).containsExactly("COLLECTING_SOURCE", "ORGANIZING_PLACES");
		assertThat(response.contextExtraction().origin()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ContextOrigin.GEMINI_CURRENT_REQUEST);
		assertThat(response.sourcePresentation().title()).isEqualTo("성수 카페 모음");
		verify(model).check();
		verify(extraction).extractSourceContext(org.mockito.ArgumentMatchers.any());
		verify(cache).insertOrRead(
				org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong());

		when(cache.insertOrRead(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.anyLong())).thenReturn(
				new SourceContextCacheResult.Found(
						committed, SourceContextCacheResult.Origin.MISS_LOST));
		PlaceCandidateResolutionResponseV3 losingResponse =
				((ResolvePlaceCandidatesV2Result.Resolved) service.resolveV2(
						new ResolvePlaceCandidatesCommand(
								"req-miss-lost",
								"https://www.instagram.com/p/DemoPlace0X/",
								() -> false, Duration.ofSeconds(120)))).response();
		assertThat(losingResponse.contextExtraction().origin()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ContextOrigin.SHARED_VALIDATED_CACHE);
		verify(model, org.mockito.Mockito.times(2)).check();
	}

	@Test
	void missLostKeepsTheExecutedGeminiStageWithTheRealCoordinator() {
		String caption = "카페";
		SourceContextSnapshot snapshot = onePlaceSnapshot();
		SourceContextDigests digests = new SourceContextCanonicalizer().digests(caption, snapshot);
		SourceContextCacheRecord winner = new SourceContextCacheRecord(
				UUID.randomUUID(), snapshot, digests);
		AtomicInteger insertions = new AtomicInteger();
		SourceContextCache cache = new SourceContextCache() {
			@Override
			public SourceContextCacheResult find(
					com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheKey key,
					String exactCaption,
					long remainingBudgetMillis) {
				return new SourceContextCacheResult.NotFound();
			}

			@Override
			public SourceContextCacheResult insertOrRead(
					com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheWrite write,
					long remainingBudgetMillis) {
				insertions.incrementAndGet();
				return new SourceContextCacheResult.Found(
						winner, SourceContextCacheResult.Origin.MISS_LOST);
			}
		};
		ProviderConcurrencyCoordinator coordinator =
				new BoundedProviderConcurrencyCoordinator(
						ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		AtomicInteger acquisitions = new AtomicInteger();
		AtomicInteger cleanups = new AtomicInteger();
		OpenCaptionAcquisitionUseCase acquisition = command -> {
			acquisitions.incrementAndGet();
			completeActualStage(
					coordinator, command.admissionLease(), ProviderStage.APIFY,
					command.cancellation()::isCancelled, true);
			return new OpenCaptionAcquisitionResult.Open(
					countingSession(command, caption, cleanups));
		};
		AtomicInteger modelCalls = new AtomicInteger();
		CheckModelInferenceReadinessUseCase model = () -> {
			modelCalls.incrementAndGet();
			return new ModelInferenceReadiness.Ready(new ModelInferenceSession() { });
		};
		AtomicInteger extractionCalls = new AtomicInteger();
		SourceContextExtraction extraction = command -> {
			extractionCalls.incrementAndGet();
			completeActualStage(
					coordinator, command.admissionLease(), ProviderStage.GEMINI,
					command.cancellation()::isCancelled, false);
			return new SourceContextExtractionResult(
					new ContextExtractionOutcome(
							ContextExtractionStatus.SUCCEEDED, null, false, List.of()),
					new ContextExtractionCounts(1, 1, 0, 0), snapshot, digests);
		};
		AtomicInteger kakaoCalls = new AtomicInteger();
		try (coordinator;
				KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(command -> {
					kakaoCalls.incrementAndGet();
					return new PlaceLookupResult.Delivered(
							new PlaceLookupDelivery(List.of(), false));
				}, coordinator)) {
			PlaceCandidateResolutionResponseV3 response = resolve(cacheReuseService(
					model, acquisition, dispatcher, coordinator, extraction, digests, cache),
					"req-cache-miss-lost");

			assertThat(response.contextExtraction().origin()).isEqualTo(
					PlaceCandidateResolutionResponseV3.ContextOrigin.SHARED_VALIDATED_CACHE);
			assertThat(response.status()).isEqualTo(
					PlaceCandidateResolutionResponseV3.ResolutionStatus.NO_CANDIDATE);
		}
		assertThat(acquisitions).hasValue(1);
		assertThat(cleanups).hasValue(1);
		assertThat(modelCalls).hasValue(1);
		assertThat(extractionCalls).hasValue(1);
		assertThat(insertions).hasValue(1);
		assertThat(kakaoCalls).hasValue(1);
	}

	@Test
	void oneMissWonFollowedByTwentyHitsKeepsEveryRequestLifecycleIndependent() {
		String caption = "카페";
		SourceContextSnapshot snapshot = onePlaceSnapshot();
		SourceContextDigests digests = new SourceContextCanonicalizer().digests(caption, snapshot);
		AtomicReference<SourceContextCacheRecord> shared = new AtomicReference<>();
		AtomicInteger insertions = new AtomicInteger();
		SourceContextCache cache = new SourceContextCache() {
			@Override
			public SourceContextCacheResult find(
					com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheKey key,
					String exactCaption,
					long remainingBudgetMillis) {
				SourceContextCacheRecord found = shared.get();
				return found == null
						? new SourceContextCacheResult.NotFound()
						: new SourceContextCacheResult.Found(
								found, SourceContextCacheResult.Origin.HIT);
			}

			@Override
			public SourceContextCacheResult insertOrRead(
					com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheWrite write,
					long remainingBudgetMillis) {
				insertions.incrementAndGet();
				SourceContextCacheRecord record = new SourceContextCacheRecord(
						write.proposedSnapshotId(), write.snapshot(), write.digests());
				shared.compareAndSet(null, record);
				return new SourceContextCacheResult.Found(
						shared.get(), SourceContextCacheResult.Origin.MISS_WON);
			}
		};
		ProviderConcurrencyCoordinator coordinator =
				new BoundedProviderConcurrencyCoordinator(
						ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		AtomicInteger acquisitions = new AtomicInteger();
		AtomicInteger cleanups = new AtomicInteger();
		OpenCaptionAcquisitionUseCase acquisition = command -> {
			acquisitions.incrementAndGet();
			completeActualStage(
					coordinator, command.admissionLease(), ProviderStage.APIFY,
					command.cancellation()::isCancelled, true);
			return new OpenCaptionAcquisitionResult.Open(
					countingSession(command, caption, cleanups));
		};
		AtomicInteger modelCalls = new AtomicInteger();
		CheckModelInferenceReadinessUseCase model = () -> {
			modelCalls.incrementAndGet();
			return new ModelInferenceReadiness.Ready(new ModelInferenceSession() { });
		};
		AtomicInteger extractionCalls = new AtomicInteger();
		SourceContextExtraction extraction = command -> {
			extractionCalls.incrementAndGet();
			completeActualStage(
					coordinator, command.admissionLease(), ProviderStage.GEMINI,
					command.cancellation()::isCancelled, false);
			return new SourceContextExtractionResult(
					new ContextExtractionOutcome(
							ContextExtractionStatus.SUCCEEDED, null, false, List.of()),
					new ContextExtractionCounts(1, 1, 0, 0), snapshot, digests);
		};
		AtomicInteger kakaoCalls = new AtomicInteger();
		try (coordinator;
				KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(command -> {
			kakaoCalls.incrementAndGet();
			return new PlaceLookupResult.Delivered(new PlaceLookupDelivery(List.of(), false));
		}, coordinator)) {
			PlaceCandidateResolutionService service = cacheReuseService(
					model, acquisition, dispatcher, coordinator, extraction, digests, cache);
			List<PlaceCandidateResolutionResponseV3> responses =
					java.util.stream.IntStream.rangeClosed(0, 20)
							.mapToObj(index -> resolve(service, "req-cache-sequential-" + index))
							.toList();

			assertThat(responses).hasSize(21)
					.allSatisfy(response -> assertThat(response.status()).isEqualTo(
							PlaceCandidateResolutionResponseV3.ResolutionStatus.NO_CANDIDATE));
			assertThat(responses.getFirst().contextExtraction().origin()).isEqualTo(
					PlaceCandidateResolutionResponseV3.ContextOrigin.GEMINI_CURRENT_REQUEST);
			assertThat(responses.subList(1, responses.size()))
					.allSatisfy(response -> assertThat(response.contextExtraction().origin())
							.isEqualTo(PlaceCandidateResolutionResponseV3.ContextOrigin
									.SHARED_VALIDATED_CACHE));
		}
		assertThat(acquisitions).hasValue(21);
		assertThat(cleanups).hasValue(21);
		assertThat(modelCalls).hasValue(1);
		assertThat(extractionCalls).hasValue(1);
		assertThat(insertions).hasValue(1);
		assertThat(kakaoCalls).hasValue(21);
	}

	@Test
	void eightConcurrentHitsUseDistinctAdmissionsWithoutCrossRequestCancellation()
			throws Exception {
		String caption = "카페";
		SourceContextSnapshot snapshot = onePlaceSnapshot();
		SourceContextDigests digests = new SourceContextCanonicalizer().digests(caption, snapshot);
		SourceContextCacheRecord committed = new SourceContextCacheRecord(
				UUID.randomUUID(), snapshot, digests);
		SourceContextCache cache = new SourceContextCache() {
			@Override
			public SourceContextCacheResult find(
					com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheKey key,
					String exactCaption,
					long remainingBudgetMillis) {
				return new SourceContextCacheResult.Found(
						committed, SourceContextCacheResult.Origin.HIT);
			}

			@Override
			public SourceContextCacheResult insertOrRead(
					com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheWrite write,
					long remainingBudgetMillis) {
				throw new AssertionError("preloaded HIT must not insert");
			}
		};
		ProviderConcurrencyCoordinator coordinator =
				new BoundedProviderConcurrencyCoordinator(
						ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		AtomicInteger acquisitions = new AtomicInteger();
		AtomicInteger cleanups = new AtomicInteger();
		OpenCaptionAcquisitionUseCase acquisition = command -> {
			acquisitions.incrementAndGet();
			completeActualStage(
					coordinator, command.admissionLease(), ProviderStage.APIFY,
					command.cancellation()::isCancelled, true);
			return new OpenCaptionAcquisitionResult.Open(
					countingSession(command, caption, cleanups));
		};
		AtomicInteger modelCalls = new AtomicInteger();
		CheckModelInferenceReadinessUseCase model = () -> {
			modelCalls.incrementAndGet();
			return new ModelInferenceReadiness.Ready(new ModelInferenceSession() { });
		};
		CountDownLatch firstWave = new CountDownLatch(4);
		CountDownLatch releaseFirstWave = new CountDownLatch(1);
		AtomicInteger kakaoCalls = new AtomicInteger();
		AtomicInteger activeCalls = new AtomicInteger();
		AtomicInteger maximumActive = new AtomicInteger();
		try (coordinator;
				KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(command -> {
			kakaoCalls.incrementAndGet();
			int active = activeCalls.incrementAndGet();
			maximumActive.accumulateAndGet(active, Math::max);
			try {
				if (firstWave.getCount() > 0) {
					firstWave.countDown();
					if (!releaseFirstWave.await(5, TimeUnit.SECONDS)) {
						throw new AssertionError("concurrent HIT first wave did not release");
					}
				}
				return new PlaceLookupResult.Delivered(
						new PlaceLookupDelivery(List.of(), false));
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new AssertionError("concurrent HIT lookup was interrupted", exception);
			}
			finally {
				activeCalls.decrementAndGet();
			}
		}, coordinator)) {
			SourceContextExtraction unexpectedExtraction = command -> {
				throw new AssertionError("cache HIT must not call Gemini");
			};
			PlaceCandidateResolutionService service = cacheReuseService(
					model, acquisition, dispatcher, coordinator,
					unexpectedExtraction, digests, cache);
			try (var executor = Executors.newFixedThreadPool(8)) {
				CountDownLatch start = new CountDownLatch(1);
				List<Future<PlaceCandidateResolutionResponseV3>> responses =
						java.util.stream.IntStream.range(0, 8)
								.mapToObj(index -> executor.submit(() -> {
									if (!start.await(5, TimeUnit.SECONDS)) {
										throw new AssertionError("concurrent HIT start gate timed out");
									}
									return resolve(service, "req-cache-concurrent-" + index);
								}))
								.toList();
				start.countDown();
				assertThat(firstWave.await(5, TimeUnit.SECONDS)).isTrue();
				releaseFirstWave.countDown();
				for (Future<PlaceCandidateResolutionResponseV3> pending : responses) {
					PlaceCandidateResolutionResponseV3 response =
							pending.get(10, TimeUnit.SECONDS);
					assertThat(response.status()).isEqualTo(
							PlaceCandidateResolutionResponseV3.ResolutionStatus.NO_CANDIDATE);
					assertThat(response.contextExtraction().origin()).isEqualTo(
							PlaceCandidateResolutionResponseV3.ContextOrigin
									.SHARED_VALIDATED_CACHE);
				}
			}
		}
		finally {
			releaseFirstWave.countDown();
		}
		assertThat(acquisitions).hasValue(8);
		assertThat(cleanups).hasValue(8);
		assertThat(modelCalls).hasValue(0);
		assertThat(kakaoCalls).hasValue(8);
		assertThat(activeCalls).hasValue(0);
		assertThat(maximumActive.get()).isBetween(1, 4);
	}

	@Test
	void mismatchCountElevenKeepsMissAndHitPartialSnapshotParity() {
		assertMissAndHitSnapshotParity("카페", partialOnePlaceSnapshot());
	}

	@ParameterizedTest
	@ValueSource(ints = { 3, 4, 10 })
	void normalizedTitleReachesV3ResponseAndProofInputOnMissAndHit(int count) {
		List<String> quotes = java.util.stream.IntStream.range(0, count)
				.mapToObj(i -> "근거" + i).toList();
		String caption = String.join(" ", quotes) + "\n카페";
		String response = """
				{"collectionContext":{"collectionRegionText":{"value":null,"evidenceQuote":null},
				"declaredPlaceCount":{"value":null,"evidenceQuote":null}},
				"sourcePresentation":{"status":"AVAILABLE","title":{"value":"주말 카페 안내",
				"evidenceQuotes":%s},"tags":[]},"sharedPlaceClaims":[],"places":[{
				"placeName":{"value":"카페","evidenceQuote":"카페"},
				"branchHint":{"value":null,"evidenceQuote":null},
				"regionHint":{"value":null,"evidenceQuote":null},
				"addressHint":{"value":null,"evidenceQuote":null},
				"contextHint":{"value":null,"evidenceQuote":null},
				"attribution":{"status":"NOT_STATED_FOR_PLACE","ambiguousEvidenceQuotes":[]},
				"summary":{"value":null,"evidenceQuotes":[]},
				"keywords":[],"mentionedItems":[],"businessHours":[]}]}
				""".formatted(JsonMapper.builder().build()
						.writeValueAsString(quotes.reversed()));
		SourceContextExtractionResult mapped =
				new SourceContextMapperV2().validate(
						response, caption,
						new SourceContextProfileV2().extraction());
		assertThat(mapped.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(mapped.snapshot().sourcePresentation().title().evidenceRefs()).hasSize(3);
		assertMissAndHitSnapshotParity(caption, mapped.snapshot());
	}

	@Test
	void repeatedAssignedNamesReachV3AndProofWithIdenticalMissAndHitOutcomes() {
		String caption = "😀 안내\n카페\n성수점\n카페\n합정점";
		var mapped = new SourceContextMapperV2().validate(
				assignedResponse("카페", "성수점", "카페", "합정점"), caption,
				new SourceContextProfileV2().extraction());
		assertThat(mapped.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(mapped.snapshot().placeContexts()).hasSize(2);
		assertMissAndHitSnapshotParity(caption, mapped.snapshot());
	}

	@Test
	void finalMapperOwnershipFailureStopsBeforeCacheInsertKakaoAndProof() {
		String caption = "😀 안내\n서울카페";
		var mapped = new SourceContextMapperV2().validate(
				assignedResponse("서울카페", null, "카페", null), caption,
				new SourceContextProfileV2().extraction());
		assertThat(mapped.outcome().status()).isEqualTo(ContextExtractionStatus.INVALID_OUTPUT);
		assertThat(mapped.outcome().reasonCode()).isEqualTo("EVIDENCE_MISMATCH");
		OpenCaptionAcquisitionUseCase acquisition = command ->
				new OpenCaptionAcquisitionResult.Open(session(command, caption));
		var model = mock(CheckModelInferenceReadinessUseCase.class);
		when(model.check()).thenReturn(new ModelInferenceReadiness.Ready(new ModelInferenceSession() { }));
		var authorization = mock(AuthorizeDerivedPersistenceUseCase.class);
		when(authorization.ready()).thenReturn(true);
		when(authorization.authorize(org.mockito.ArgumentMatchers.any())).thenReturn(
				new DerivedPersistenceAuthorization(DerivedPersistenceAuthorization.Decision
						.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED, DerivedPersistenceAuthorization.POLICY_VERSION));
		var cache = mock(SourceContextCache.class);
		when(cache.find(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(caption),
				org.mockito.ArgumentMatchers.anyLong())).thenReturn(new SourceContextCacheResult.NotFound());
		var kakao = mock(KakaoLookupDispatcher.class);
		var proof = mock(PlaceSaveProofV2Issuer.class);
		var service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true, true, true),
				new NormalizeInstagramUrlService(), model, acquisition,
				mock(CollectionContextExtraction.class), kakao,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				mock(PlaceSaveProofIssuer.class), authorization, () -> true, command -> mapped,
				ignored -> new SourceContextCacheIdentityUseCase.Identity(new byte[32], new byte[32]),
				cache, proof);
		var response = resolve(service, "req-invalid-assigned");
		assertThat(response.status()).isEqualTo(PlaceCandidateResolutionResponseV3.ResolutionStatus.INVALID_OUTPUT);
		assertThat(response.places()).isEmpty();
		assertThat(response.saveProof()).isNull();
		verify(cache, never()).insertOrRead(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong());
		org.mockito.Mockito.verifyNoInteractions(kakao, proof);
	}

	private static String assignedResponse(String firstName, String firstBranch, String secondName, String secondBranch) {
		var json = JsonMapper.builder().build();
		var root = (tools.jackson.databind.node.ObjectNode) json.readTree("""
				{"collectionContext":{"collectionRegionText":{"value":null,"evidenceQuote":null},
				"declaredPlaceCount":{"value":null,"evidenceQuote":null}},
				"sourcePresentation":{"status":"AVAILABLE","title":{"value":"카페 안내","evidenceQuotes":["안내"]},
				"tags":[]},"sharedPlaceClaims":[],"places":[]}
				""");
		var places = (tools.jackson.databind.node.ArrayNode) root.get("places");
		for (int index = 0; index < 2; index++) {
			var place = (tools.jackson.databind.node.ObjectNode) json.readTree("""
					{"placeName":{"value":null,"evidenceQuote":null},
					"branchHint":{"value":null,"evidenceQuote":null},
					"regionHint":{"value":null,"evidenceQuote":null},
					"addressHint":{"value":null,"evidenceQuote":null},
					"contextHint":{"value":null,"evidenceQuote":null},
					"attribution":{"status":"NOT_STATED_FOR_PLACE","ambiguousEvidenceQuotes":[]},
					"summary":{"value":null,"evidenceQuotes":[]},"keywords":[],"mentionedItems":[],"businessHours":[]}
					""");
			String name = index == 0 ? firstName : secondName;
			String branch = index == 0 ? firstBranch : secondBranch;
			((tools.jackson.databind.node.ObjectNode) place.get("placeName")).put("value", name).put("evidenceQuote", name);
			((tools.jackson.databind.node.ObjectNode) place.get("branchHint")).put("value", branch).put("evidenceQuote", branch);
			places.add(place);
		}
		return root.toString();
	}

	private void assertMissAndHitSnapshotParity(String caption, SourceContextSnapshot snapshot) {
		String previewUrl = "https://cdninstagram.com/current-public.jpg?token=opaque";
		String collectedAt = "2026-09-08T12:34:56.789Z";
		OpenCaptionAcquisitionUseCase acquisition = command ->
				new OpenCaptionAcquisitionResult.Open(
						session(command, caption, previewUrl, collectedAt));
		CheckModelInferenceReadinessUseCase model = mock(CheckModelInferenceReadinessUseCase.class);
		when(model.check()).thenReturn(new ModelInferenceReadiness.Ready(
				new ModelInferenceSession() { }));
		AuthorizeDerivedPersistenceUseCase authorization = mock(
				AuthorizeDerivedPersistenceUseCase.class);
		when(authorization.ready()).thenReturn(true);
		when(authorization.authorize(org.mockito.ArgumentMatchers.any())).thenReturn(
				new DerivedPersistenceAuthorization(
						DerivedPersistenceAuthorization.Decision
								.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,
						DerivedPersistenceAuthorization.POLICY_VERSION));
		SourceContextDigests digests = new SourceContextCanonicalizer().digests(caption, snapshot);
		SourceContextCacheRecord committed = new SourceContextCacheRecord(
				UUID.randomUUID(), snapshot, digests);
		SourceContextCache cache = mock(SourceContextCache.class);
		when(cache.find(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.eq(caption), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(
						new SourceContextCacheResult.Found(
								committed, SourceContextCacheResult.Origin.HIT),
						new SourceContextCacheResult.NotFound());
		when(cache.insertOrRead(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.anyLong())).thenReturn(
						new SourceContextCacheResult.Found(
								committed, SourceContextCacheResult.Origin.MISS_WON));
		AtomicReference<CollectionContextExtractionCommand> extractionInput =
				new AtomicReference<>();
		SourceContextExtraction extraction = command -> {
			extractionInput.set(command);
			return new SourceContextExtractionResult(
					new ContextExtractionOutcome(snapshot.contextExtraction().status(),
							snapshot.contextExtraction().reasonCode(), false, List.of()),
					snapshot.contextExtraction().counts(), snapshot, digests);
		};
		PlaceObservation observation = new PlaceObservation(
				"KAKAO", "123", "카페", null, null, null, null,
				"서울특별시 성동구 성수동 1", null,
				new BigDecimal("127.1"), new BigDecimal("37.5"),
				URI.create("https://place.map.kakao.com/123"), 1);
		var dispatcher = com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.dispatcher(
				ignored -> new PlaceLookupResult.Delivered(new PlaceLookupDelivery(
						List.of(new PlaceLookupDelivery.ReadyDocument(observation)), false)));
		List<PlaceSaveProofClaimsV2.Input> proofInputs = new CopyOnWriteArrayList<>();
		PlaceSaveProofV2Issuer proof = input -> {
			proofInputs.add(input);
			return new PlaceSaveProofIssueResult.Issued(
					"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA");
		};
		PlaceCandidateResolutionService service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true, true, true),
				new NormalizeInstagramUrlService(), model, acquisition,
				mock(CollectionContextExtraction.class), dispatcher,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				mock(PlaceSaveProofIssuer.class), authorization, () -> true, extraction,
				ignored -> new SourceContextCacheIdentityUseCase.Identity(
						digests.sourceContentSha256(), digests.extractionContractSha256()),
				cache, proof);

		PlaceCandidateResolutionResponseV3 hit = resolve(service, "req-mismatch-hit");
		PlaceCandidateResolutionResponseV3 miss = resolve(service, "req-mismatch-miss");

		assertThat(hit.contextExtraction().status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ContextExtractionStatus.valueOf(
						snapshot.contextExtraction().status().name()));
		assertThat(hit.contextExtraction().reasonCode()).isEqualTo(snapshot.contextExtraction().reasonCode());
		assertThat(hit.sourcePresentation().title()).isEqualTo(snapshot.sourcePresentation().title().value());
		assertThat(hit.contextExtraction().origin()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ContextOrigin.SHARED_VALIDATED_CACHE);
		assertThat(miss.contextExtraction().status()).isEqualTo(hit.contextExtraction().status());
		assertThat(miss.contextExtraction().reasonCode()).isEqualTo(
				hit.contextExtraction().reasonCode());
		assertThat(miss.contextExtraction().warningCodes()).isEqualTo(
				hit.contextExtraction().warningCodes());
		assertThat(miss.contextExtraction().origin()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ContextOrigin.GEMINI_CURRENT_REQUEST);
		assertThat(miss.collectionContext()).isEqualTo(hit.collectionContext());
		assertThat(miss.sourcePresentation()).isEqualTo(hit.sourcePresentation());
		assertThat(miss.places()).isEqualTo(hit.places());
		assertThat(hit.document().previewImageUrl()).isEqualTo(previewUrl);
		assertThat(miss.document().previewImageUrl()).isEqualTo(previewUrl);
		assertThat(extractionInput.get().boundedCaption()).isEqualTo(caption);
		assertThat(proofInputs).hasSize(2);
		assertThat(proofInputs)
				.extracting(input -> input.source().previewObservation().url())
				.containsOnly(previewUrl);
		assertThat(proofInputs.get(0).digests().canonicalOutputJson())
				.isEqualTo(proofInputs.get(1).digests().canonicalOutputJson())
				.contains("\"evidenceMismatchFieldCount\":"
						+ snapshot.contextExtraction().counts().evidenceMismatchFieldCount());
		verify(model).check();
	}

	@Test
	void shorthandRegionCandidatesSurviveBothValidatedCacheHitAndMiss() {
		String caption = "대구 삼덕동\n1. 합성카페1 대구 중구 테스트로1길 10"
				+ "\n2. 합성카페2 대구 중구 테스트로2길 10"
				+ "\n3. 합성카페3 대구 중구 테스트로3길 10";
		SourceContextSnapshot snapshot = shorthandRegionSnapshot(caption);
		SourceContextDigests digests = new SourceContextCanonicalizer().digests(caption, snapshot);
		var committed = new SourceContextCacheRecord(UUID.randomUUID(), snapshot, digests);
		SourceContextCache cache = mock(SourceContextCache.class);
		when(cache.find(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.eq(caption), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(new SourceContextCacheResult.Found(committed, SourceContextCacheResult.Origin.HIT),
						new SourceContextCacheResult.NotFound());
		when(cache.insertOrRead(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(new SourceContextCacheResult.Found(committed, SourceContextCacheResult.Origin.MISS_WON));
		SourceContextExtraction extraction = mock(SourceContextExtraction.class);
		when(extraction.extractSourceContext(org.mockito.ArgumentMatchers.any())).thenReturn(
				new SourceContextExtractionResult(new ContextExtractionOutcome(
						ContextExtractionStatus.SUCCEEDED, null, false, List.of()),
						new ContextExtractionCounts(3, 3, 0, 0), snapshot, digests));
		CheckModelInferenceReadinessUseCase model = mock(CheckModelInferenceReadinessUseCase.class);
		when(model.check()).thenReturn(new ModelInferenceReadiness.Ready(new ModelInferenceSession() { }));
		List<String> queries = new CopyOnWriteArrayList<>();
		try (var dispatcher = com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.dispatcher(
				command -> {
					queries.add(command.query());
					String ordinal = command.query().substring(command.query().length() - 1);
					String id = "930" + ordinal;
					var observation = new PlaceObservation("KAKAO", id, "합성카페" + ordinal,
							null, null, null, null, "대구 중구 삼덕동" + ordinal + "가 10",
							"대구 중구 테스트로" + ordinal + "길 10", new BigDecimal("128.6"),
							new BigDecimal("35.8"), URI.create("https://place.map.kakao.com/" + id), 1);
					return new PlaceLookupResult.Delivered(new PlaceLookupDelivery(
							List.of(new PlaceLookupDelivery.ReadyDocument(observation)), false));
				})) {
			var service = cacheReuseService(model,
					command -> new OpenCaptionAcquisitionResult.Open(session(command, caption)),
					dispatcher, com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
					extraction, digests, cache);
			var hit = resolve(service, "req-region-hit");
			var miss = resolve(service, "req-region-miss");
			assertThat(hit.contextExtraction().origin()).isEqualTo(
					PlaceCandidateResolutionResponseV3.ContextOrigin.SHARED_VALIDATED_CACHE);
			assertThat(miss.contextExtraction().origin()).isEqualTo(
					PlaceCandidateResolutionResponseV3.ContextOrigin.GEMINI_CURRENT_REQUEST);
			assertThat(hit.places()).isEqualTo(miss.places()).hasSize(3);
			assertThat(hit.places()).allSatisfy(place -> {
				assertThat(place.effectiveRegion().displayText()).isEqualTo("대구 삼덕동");
				assertThat(place.effectiveRegion().lowerLevelTokens()).containsExactly("삼덕동");
				assertThat(place.lookup().observedCount()).isEqualTo(1);
				assertThat(place.lookup().retainedCount()).isEqualTo(1);
				assertThat(place.lookup().rejectedCount()).isZero();
				assertThat(place.lookup().requiresSelection()).isTrue();
				assertThat(place.lookup().candidates().getFirst().regionMatch().name()).isEqualTo("VERIFIED");
			});
		}
		List<String> expected = List.of("대구 삼덕동 합성카페1", "대구 삼덕동 합성카페2", "대구 삼덕동 합성카페3");
		assertThat(queries).hasSize(6);
		assertThat(queries.subList(0, 3)).containsExactlyInAnyOrderElementsOf(expected);
		assertThat(queries.subList(3, 6)).containsExactlyInAnyOrderElementsOf(expected);
		verify(model).check();
		verify(extraction).extractSourceContext(org.mockito.ArgumentMatchers.any());
	}

	@Test
	void eightPlaceHitAndMissKeepTheSamePerContextKakaoCallOrder() {
		String caption = eightPlaceCaption();
		OpenCaptionAcquisitionUseCase acquisition = command ->
				new OpenCaptionAcquisitionResult.Open(session(command, caption));
		CheckModelInferenceReadinessUseCase model = mock(CheckModelInferenceReadinessUseCase.class);
		when(model.check()).thenReturn(new ModelInferenceReadiness.Ready(
				new ModelInferenceSession() { }));
		AuthorizeDerivedPersistenceUseCase authorization = mock(
				AuthorizeDerivedPersistenceUseCase.class);
		when(authorization.ready()).thenReturn(true);
		when(authorization.authorize(org.mockito.ArgumentMatchers.any())).thenReturn(
				new DerivedPersistenceAuthorization(
						DerivedPersistenceAuthorization.Decision
								.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,
						DerivedPersistenceAuthorization.POLICY_VERSION));
		byte[] content = new byte[32];
		byte[] contract = new byte[32];
		contract[0] = 1;
		SourceContextSnapshot snapshot = eightPlaceSnapshot(caption);
		SourceContextDigests digests = new SourceContextDigests(
				content, contract, new byte[32], "{}");
		SourceContextCacheRecord committed = new SourceContextCacheRecord(
				UUID.randomUUID(), snapshot, digests);
		SourceContextCache cache = mock(SourceContextCache.class);
		when(cache.find(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.eq(caption), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(
						new SourceContextCacheResult.Found(
								committed, SourceContextCacheResult.Origin.HIT),
						new SourceContextCacheResult.NotFound());
		when(cache.insertOrRead(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.anyLong())).thenReturn(
						new SourceContextCacheResult.Found(
								committed, SourceContextCacheResult.Origin.MISS_WON));
		SourceContextExtraction extraction = mock(SourceContextExtraction.class);
		when(extraction.extractSourceContext(org.mockito.ArgumentMatchers.any())).thenReturn(
				new SourceContextExtractionResult(
						new ContextExtractionOutcome(ContextExtractionStatus.SUCCEEDED,
								null, false, List.of()),
						new ContextExtractionCounts(8, 8, 0, 0), snapshot, digests));
		List<String> queries = new CopyOnWriteArrayList<>();
		AtomicInteger successfulDispatches = new AtomicInteger();
		var dispatcher = com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.dispatcher(
				new PlaceLookup() {
					@Override
					public PlaceLookupResult lookup(PlaceLookupCommand command) {
						throw new AssertionError("dispatcher must use the dispatch callback");
					}

					@Override
					public PlaceLookupResult lookup(
							PlaceLookupCommand command, Runnable beforeDispatch) {
						// Record FIFO port entry before the callback releases the dequeue lock.
						queries.add(command.query());
						beforeDispatch.run();
						successfulDispatches.incrementAndGet();
						return new PlaceLookupResult.Delivered(
								new PlaceLookupDelivery(List.of(), false));
					}
				});
		try (dispatcher) {
			PlaceCandidateResolutionService service = new PlaceCandidateResolutionService(
					new PlaceResolutionRuntimePolicy(true, true, true, true, true),
					new NormalizeInstagramUrlService(), model, acquisition,
					mock(CollectionContextExtraction.class), dispatcher,
					com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
					mock(PlaceSaveProofIssuer.class), authorization, () -> true, extraction,
					ignored -> new SourceContextCacheIdentityUseCase.Identity(content, contract),
					cache, mock(PlaceSaveProofV2Issuer.class));

			resolve(service, "req-eight-hit");
			resolve(service, "req-eight-miss");

			List<String> expected = java.util.stream.IntStream.rangeClosed(1, 8)
					.mapToObj(index -> "카페" + index).toList();
			assertThat(queries).hasSize(16);
			assertThat(successfulDispatches).hasValue(16);
			assertThat(queries.subList(0, 8)).containsExactlyElementsOf(expected);
			assertThat(queries.subList(8, 16)).containsExactlyElementsOf(expected);
			verify(model).check();
			verify(extraction).extractSourceContext(org.mockito.ArgumentMatchers.any());
		}
	}

	@Test
	void cacheMissChecksGeminiReadinessAfterAcquisitionAndPreservesTheAcquiredDocument() {
		OpenCaptionAcquisitionUseCase acquisition = command ->
				new OpenCaptionAcquisitionResult.Open(session(command));
		CheckModelInferenceReadinessUseCase model = mock(CheckModelInferenceReadinessUseCase.class);
		when(model.check()).thenReturn(new ModelInferenceReadiness.NotReady(
				ModelInferenceReadiness.NotReady.Reason.DISABLED));
		SourceContextCache cache = mock(SourceContextCache.class);
		when(cache.find(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(new SourceContextCacheResult.NotFound());
		AuthorizeDerivedPersistenceUseCase authorization = mock(
				AuthorizeDerivedPersistenceUseCase.class);
		when(authorization.ready()).thenReturn(true);
		when(authorization.authorize(org.mockito.ArgumentMatchers.any())).thenReturn(
				new DerivedPersistenceAuthorization(
						DerivedPersistenceAuthorization.Decision
								.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,
						DerivedPersistenceAuthorization.POLICY_VERSION));
		byte[] content = new byte[32];
		byte[] contract = new byte[32];
		contract[0] = 1;
		PlaceCandidateResolutionService service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true, true, true),
				new NormalizeInstagramUrlService(), model, acquisition,
				mock(CollectionContextExtraction.class), mock(KakaoLookupDispatcher.class),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				mock(PlaceSaveProofIssuer.class), authorization, () -> true,
				mock(SourceContextExtraction.class), ignored ->
						new SourceContextCacheIdentityUseCase.Identity(content, contract),
				cache, mock(PlaceSaveProofV2Issuer.class));

		PlaceCandidateResolutionResponseV3 response = ((ResolvePlaceCandidatesV2Result.Resolved)
				service.resolveV2(new ResolvePlaceCandidatesCommand(
						"req-miss-disabled", "https://www.instagram.com/p/DemoPlace0X/",
						() -> false, Duration.ofSeconds(120)))).response();

		assertThat(response.document()).isNotNull();
		assertThat(response.acquisition().status()).isEqualTo(
				com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse
						.AcquisitionStatus.SUCCEEDED);
		assertThat(response.contextExtraction().origin()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ContextOrigin.NONE);
		assertThat(response.contextExtraction().reasonCode()).isEqualTo("GEMINI_DISABLED");
		assertThat(response.reasonCode()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ResolutionReasonCode.PROVIDER_DISABLED);
		verify(model).check();
		verify(cache, never()).insertOrRead(
				org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong());
	}

	@Test
	void proofV2BindsTheProviderIdentityRatherThanThePublicCandidateRowId() {
		String opaqueProof =
				"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA";
		String previewUrl = "https://cdninstagram.com/current-public.jpg?token=opaque";
		String collectedAt = "2026-09-08T12:34:56.789Z";
		OpenCaptionAcquisitionUseCase acquisition = command ->
				new OpenCaptionAcquisitionResult.Open(
						session(command, "카페", previewUrl, collectedAt));
		SourceContextCache cache = mock(SourceContextCache.class);
		AuthorizeDerivedPersistenceUseCase authorization = mock(
				AuthorizeDerivedPersistenceUseCase.class);
		when(authorization.ready()).thenReturn(true);
		when(authorization.authorize(org.mockito.ArgumentMatchers.any())).thenReturn(
				new DerivedPersistenceAuthorization(
						DerivedPersistenceAuthorization.Decision
								.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,
						DerivedPersistenceAuthorization.POLICY_VERSION));
		byte[] content = new byte[32];
		byte[] contract = new byte[32];
		contract[0] = 1;
		SourceContextSnapshot snapshot = onePlaceSnapshot();
		SourceContextDigests digests = new SourceContextDigests(content, contract,
				new byte[32], "{}");
		when(cache.find(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.eq("카페"), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(new SourceContextCacheResult.Found(
						new SourceContextCacheRecord(UUID.randomUUID(), snapshot, digests),
						SourceContextCacheResult.Origin.HIT));
		PlaceObservation observation = new PlaceObservation(
				"KAKAO", "123", "카페", null, null, null, null,
				"서울특별시 성동구 성수동 1", null,
				new BigDecimal("127.1"), new BigDecimal("37.5"),
				URI.create("https://place.map.kakao.com/123"), 1);
		AtomicReference<String> kakaoQuery = new AtomicReference<>();
		var dispatcher = com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.dispatcher(
				command -> {
					kakaoQuery.set(command.query());
					return new PlaceLookupResult.Delivered(new PlaceLookupDelivery(
							List.of(new PlaceLookupDelivery.ReadyDocument(observation)), false));
				});
		AtomicReference<PlaceSaveProofClaimsV2.Input> proofInput = new AtomicReference<>();
		AtomicReference<String> identityCaption = new AtomicReference<>();
		PlaceSaveProofV2Issuer proof = input -> {
			proofInput.set(input);
			return new PlaceSaveProofIssueResult.Issued(opaqueProof);
		};
		PlaceCandidateResolutionService service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true, true, true),
				new NormalizeInstagramUrlService(), mock(CheckModelInferenceReadinessUseCase.class),
				acquisition, mock(CollectionContextExtraction.class), dispatcher,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				mock(PlaceSaveProofIssuer.class), authorization, () -> true,
				mock(SourceContextExtraction.class), exactCaption -> {
					identityCaption.set(exactCaption);
					return new SourceContextCacheIdentityUseCase.Identity(content, contract);
				},
				cache, proof);

		PlaceCandidateResolutionResponseV3 response = ((ResolvePlaceCandidatesV2Result.Resolved)
				service.resolveV2(new ResolvePlaceCandidatesCommand(
						"req-proof", "https://www.instagram.com/p/DemoPlace0X/",
						() -> false, Duration.ofSeconds(120)))).response();

		assertThat(response.status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ResolutionStatus.READY);
		assertThat(response.saveProof()).isEqualTo(opaqueProof);
		assertThat(response.document().previewImageUrl()).isEqualTo(previewUrl);
		assertThat(identityCaption).hasValue("카페");
		assertThat(kakaoQuery).hasValue("카페");
		assertThat(response.places().getFirst().lookup().candidates().getFirst().candidateId())
				.isEqualTo("kc-1-1");
		assertThat(proofInput.get().candidates().getFirst().candidateId())
				.isEqualTo("pc-1:kakao:123");
		assertThat(proofInput.get().source().previewObservation().url())
				.isEqualTo(previewUrl);
		assertThat(proofInput.get().source().previewObservation().observedAt())
				.isEqualTo(Instant.parse(collectedAt).getEpochSecond());
		assertThat(proofInput.get().source().previewObservation().retentionClass())
				.isEqualTo("PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");
		assertThat(response.toString())
				.doesNotContain("https://www.instagram.com", "카페", opaqueProof)
				.contains("input=<redacted>", "sourcePresentation=<redacted>",
						"saveProof=<redacted>");
	}

	@ParameterizedTest
	@CsvSource({
			"HIT, false, true", "HIT, true, true",
			"MISS_WON, false, true", "MISS_WON, true, true",
			"MISS_LOST, false, true", "MISS_LOST, true, true",
			"HIT, false, false", "MISS_WON, false, false", "MISS_LOST, false, false",
			"HIT, true, false", "MISS_WON, true, false", "MISS_LOST, true, false"
	})
	void asyncPreparationDefersProofWithoutBreakingValidatedResultsOrLaterSyncCalls(
			SourceContextCacheResult.Origin cacheOrigin, boolean partial, boolean hasCandidate)
			throws Exception {
		String caption = "카페";
		String collectedAt = "2026-09-08T12:34:56.789Z";
		String opaqueProof = "ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA";
		SourceContextSnapshot snapshot = partial ? partialOnePlaceSnapshot() : onePlaceSnapshot();
		SourceContextDigests digests = new SourceContextCanonicalizer().digests(caption, snapshot);
		SourceContextCacheRecord winner = new SourceContextCacheRecord(
				UUID.randomUUID(), snapshot, digests);
		SourceContextCache cache = mock(SourceContextCache.class);
		when(cache.find(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.eq(caption), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(cacheOrigin == SourceContextCacheResult.Origin.HIT
						? new SourceContextCacheResult.Found(winner, cacheOrigin)
						: new SourceContextCacheResult.NotFound());
		when(cache.insertOrRead(org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(new SourceContextCacheResult.Found(winner, cacheOrigin));
		AuthorizeDerivedPersistenceUseCase authorization = mock(AuthorizeDerivedPersistenceUseCase.class);
		when(authorization.ready()).thenReturn(true);
		when(authorization.authorize(org.mockito.ArgumentMatchers.any())).thenReturn(
				new DerivedPersistenceAuthorization(
						DerivedPersistenceAuthorization.Decision.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,
						DerivedPersistenceAuthorization.POLICY_VERSION));
		AtomicInteger acquisitions = new AtomicInteger();
		AtomicInteger extractionCalls = new AtomicInteger();
		AtomicInteger kakaoCalls = new AtomicInteger();
		AtomicInteger proofCalls = new AtomicInteger();
		var diagnostics = mock(com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.class);
		var capture = mock(com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.Capture.class);
		when(diagnostics.open(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
				.thenReturn(capture);
		Path diagnosticPath = Files.createTempDirectory(Path.of("/tmp"),
				"pp210-diagnostic-parity-").toRealPath();
		var boundedDiagnostics = boundedDiagnostics(diagnosticPath);
		com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics combined =
				(extractionMetadata, contractDigest) -> {
					var observed = diagnostics.open(extractionMetadata, contractDigest);
					var bounded = boundedDiagnostics.open(extractionMetadata, contractDigest);
					return new com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.Capture() {
						@Override public void cache(SourceContextCacheResult result) {
							observed.cache(result);
							bounded.cache(result);
						}
					};
				};
		ProviderConcurrencyCoordinator coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		OpenCaptionAcquisitionUseCase acquisition = command -> {
			acquisitions.incrementAndGet();
			completeActualStage(coordinator, command.admissionLease(), ProviderStage.APIFY,
					command.cancellation()::isCancelled, true);
			return new OpenCaptionAcquisitionResult.Open(session(command, caption,
					"https://cdninstagram.com/current-public.jpg", collectedAt));
		};
		SourceContextExtraction extraction = command -> {
			extractionCalls.incrementAndGet();
			completeActualStage(coordinator, command.admissionLease(), ProviderStage.GEMINI,
					command.cancellation()::isCancelled, false);
			var context = snapshot.contextExtraction();
			return new SourceContextExtractionResult(new ContextExtractionOutcome(
					context.status(), context.reasonCode(), context.retryable(), context.warningCodes()),
				context.counts(), snapshot, digests);
		};
		PlaceObservation observation = new PlaceObservation(
				"KAKAO", "123", caption, null, null, null, null,
				"서울특별시 성동구 성수동 1", null,
				new BigDecimal("127.1"), new BigDecimal("37.5"),
				URI.create("https://place.map.kakao.com/123"), 1);
		try (boundedDiagnostics; coordinator;
				KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(command -> {
					kakaoCalls.incrementAndGet();
					return new PlaceLookupResult.Delivered(new PlaceLookupDelivery(hasCandidate
							? List.of(new PlaceLookupDelivery.ReadyDocument(observation)) : List.of(), false));
				}, coordinator)) {
			PlaceCandidateResolutionService service = new PlaceCandidateResolutionService(
					new PlaceResolutionRuntimePolicy(true, true, true, true, true),
					new NormalizeInstagramUrlService(),
					() -> new ModelInferenceReadiness.Ready(new ModelInferenceSession() { }),
					acquisition, mock(CollectionContextExtraction.class), dispatcher, coordinator,
					mock(PlaceSaveProofIssuer.class), authorization, () -> true, extraction,
					ignored -> new SourceContextCacheIdentityUseCase.Identity(
							digests.sourceContentSha256(), digests.extractionContractSha256()),
					cache, input -> {
						proofCalls.incrementAndGet();
						return new PlaceSaveProofIssueResult.Issued(opaqueProof);
					}).withDiagnostics(combined, new SourceContextProfileV2().extraction());
			var prepared = service.prepare(new ResolvePlaceCandidatesCommand(
					"req-async-proof", "https://www.instagram.com/p/DemoPlace0X/",
					() -> false, Duration.ofSeconds(120)));

			assertThat(prepared.outcome()).isEqualTo(hasCandidate
					? PreparedAsyncPlaceCandidateResolution.Outcome.READY
					: PreparedAsyncPlaceCandidateResolution.Outcome.NO_CANDIDATE);
			assertThat(proofCalls).hasValue(0);
			if (hasCandidate) {
				assertThat(prepared.selection().candidateCount()).isEqualTo(1);
				assertThat(prepared.selection().places().getFirst().candidates().getFirst().candidateId())
						.isEqualTo("pc-1:kakao:123");
				assertThat(prepared.snapshotReference().snapshotId()).isEqualTo(winner.snapshotId());
				assertThat(prepared.snapshotReference().extractionOutputSha256())
						.containsExactly(digests.extractionOutputSha256());
				assertThat(prepared.snapshotReference().providerSnapshotObservedAt())
						.isEqualTo(Instant.parse(collectedAt));
			} else {
				assertThat(prepared.selection()).isNull();
				assertThat(prepared.snapshotReference()).isNull();
			}

			// The same thread must leave async mode and retain synchronous proof issuance.
			var sync = resolve(service, "req-sync-after-async");
			assertThat(sync.saveProof()).isEqualTo(hasCandidate ? opaqueProof : null);
			assertThat(sync.warningCodes()).doesNotContain(
					com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse
							.ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
			assertThat(proofCalls).hasValue(hasCandidate ? 1 : 0);

			assertThat(diagnosticsHealthy(boundedDiagnostics)).isTrue();
			drainDiagnostics(boundedDiagnostics);
			List<Path> diagnosticFiles;
			try (var files = Files.list(diagnosticPath)) {
				diagnosticFiles = files.filter(file -> file.toString().endsWith(".jsonl")).toList();
			}
			assertThat(diagnosticFiles).singleElement();
			var diagnosticLines = Files.readAllLines(diagnosticFiles.getFirst());
			assertThat(diagnosticLines).hasSize(1);
			assertThat(JsonMapper.builder().build().readTree(diagnosticLines.getFirst())
					.path("cacheStatus").stringValue()).isEqualTo(cacheOrigin.name());
			Files.setPosixFilePermissions(diagnosticFiles.getFirst(),
					PosixFilePermissions.fromString("rw-r--r--"));
			var beforeWriteFailure = resolve(service, "req-before-diagnostic-write-failure");
			assertThat(beforeWriteFailure.status()).isEqualTo(sync.status());
			drainDiagnostics(boundedDiagnostics);
			assertThat(diagnosticsHealthy(boundedDiagnostics)).isFalse();
			var afterWriteFailure = resolve(service, "req-after-diagnostic-write-failure");
			assertThat(afterWriteFailure.status()).isEqualTo(sync.status());
			assertThat(afterWriteFailure.contextExtraction()).isEqualTo(sync.contextExtraction());
			assertThat(afterWriteFailure.places()).isEqualTo(sync.places());
			assertThat(afterWriteFailure.saveProof()).isEqualTo(sync.saveProof());
		}
		assertThat(acquisitions).hasValue(4);
		assertThat(kakaoCalls).hasValue(4);
		assertThat(extractionCalls).hasValue(cacheOrigin == SourceContextCacheResult.Origin.HIT ? 0 : 4);
		assertThat(proofCalls).hasValue(hasCandidate ? 3 : 0);
		var observed = org.mockito.ArgumentCaptor.forClass(SourceContextCacheResult.class);
		verify(capture, org.mockito.Mockito.times(cacheOrigin == SourceContextCacheResult.Origin.HIT ? 4 : 8))
				.cache(observed.capture());
		var found = observed.getAllValues().stream()
				.filter(SourceContextCacheResult.Found.class::isInstance)
				.map(SourceContextCacheResult.Found.class::cast).toList();
		assertThat(found).extracting(SourceContextCacheResult.Found::origin).containsOnly(cacheOrigin);
		assertThat(found).allSatisfy(value -> assertThat(value.record()).isSameAs(winner));
		try (var files = Files.list(diagnosticPath)) {
			for (Path file : files.toList()) {
				Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
				Files.delete(file);
			}
		}
		Files.delete(diagnosticPath);
	}

	private static com.pinpop.placeresolution.infrastructure.diagnostics.PrivatePlaceExtractionDiagnostics
			boundedDiagnostics(Path path) {
		try {
			Class<?> type = Class.forName("com.pinpop.placeresolution.infrastructure.diagnostics.PrivatePlaceExtractionDiagnostics$Limits");
			var limits = type.getDeclaredConstructor(int.class, long.class, long.class,
					Duration.class, int.class);
			limits.setAccessible(true);
			Object value = limits.newInstance(64 * 1024, 64L * 1024, 1024L * 1024,
					Duration.ofDays(7), 1);
			var constructor = com.pinpop.placeresolution.infrastructure.diagnostics.PrivatePlaceExtractionDiagnostics.class
					.getDeclaredConstructor(boolean.class, String.class, String.class,
							Clock.class, type, boolean.class);
			constructor.setAccessible(true);
			return constructor.newInstance(true, path.toString(), "API", Clock.systemUTC(), value, false);
		}
		catch (ReflectiveOperationException failure) {
			throw new IllegalStateException(failure);
		}
	}

	private static void drainDiagnostics(Object diagnostics) {
		invokeDiagnostics(diagnostics, "drainForTest");
	}

	private static boolean diagnosticsHealthy(Object diagnostics) {
		return (boolean) invokeDiagnostics(diagnostics, "healthyForTest");
	}

	private static Object invokeDiagnostics(Object diagnostics, String methodName) {
		try {
			var method = diagnostics.getClass().getDeclaredMethod(methodName);
			method.setAccessible(true);
			return method.invoke(diagnostics);
		}
		catch (ReflectiveOperationException failure) {
			throw new IllegalStateException(failure);
		}
	}

	@Test
	void cleanupFailurePreservesPreviewButStopsAuthorizationCacheGeminiKakaoAndProof() {
		String previewUrl = "https://cdninstagram.com/current-public.jpg?token=opaque";
		OpenCaptionAcquisitionUseCase acquisition = command ->
				new OpenCaptionAcquisitionResult.Open(cleanupFailedSession(
						command, "카페", previewUrl, "2026-09-08T12:34:56.789Z"));
		CheckModelInferenceReadinessUseCase model = mock(CheckModelInferenceReadinessUseCase.class);
		AuthorizeDerivedPersistenceUseCase authorization = mock(
				AuthorizeDerivedPersistenceUseCase.class);
		when(authorization.ready()).thenReturn(true);
		SourceContextCacheIdentityUseCase identity = mock(SourceContextCacheIdentityUseCase.class);
		SourceContextCache cache = mock(SourceContextCache.class);
		SourceContextExtraction extraction = mock(SourceContextExtraction.class);
		KakaoLookupDispatcher dispatcher = mock(KakaoLookupDispatcher.class);
		PlaceSaveProofV2Issuer proof = mock(PlaceSaveProofV2Issuer.class);
		PlaceCandidateResolutionService service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true, true, true),
				new NormalizeInstagramUrlService(), model, acquisition,
				mock(CollectionContextExtraction.class), dispatcher,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				mock(PlaceSaveProofIssuer.class), authorization, () -> true, extraction,
				identity, cache, proof);

		PlaceCandidateResolutionResponseV3 response = resolve(service, "req-cleanup-failed");

		assertThat(response.status()).isEqualTo(
				PlaceCandidateResolutionResponseV3.ResolutionStatus.FAILED);
		assertThat(response.cleanup().status().name()).isEqualTo("FAILED");
		assertThat(response.document().previewImageUrl()).isEqualTo(previewUrl);
		verify(authorization, never()).authorize(org.mockito.ArgumentMatchers.any());
		verify(identity, never()).identify(org.mockito.ArgumentMatchers.anyString());
		verify(model, never()).check();
		verify(cache, never()).find(
				org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
				org.mockito.ArgumentMatchers.anyLong());
		org.mockito.Mockito.verifyNoInteractions(extraction, dispatcher, proof);
	}

	@Test
	void exactLateAndCancellationFenceResultsStayOutOfBothV2ResponseAndProof() {
		for (long terminalMillis : List.of(25_000L, 25_001L, 10_000L)) {
			AtomicLong clock = new AtomicLong();
			AtomicBoolean cancelled = new AtomicBoolean();
			boolean cancellationFence = terminalMillis == 10_000L;
			OpenCaptionAcquisitionUseCase acquisition = command ->
					new OpenCaptionAcquisitionResult.Open(session(command, "카페"));
			AuthorizeDerivedPersistenceUseCase authorization = mock(
					AuthorizeDerivedPersistenceUseCase.class);
			when(authorization.ready()).thenReturn(true);
			when(authorization.authorize(org.mockito.ArgumentMatchers.any())).thenReturn(
					new DerivedPersistenceAuthorization(
							DerivedPersistenceAuthorization.Decision
									.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,
							DerivedPersistenceAuthorization.POLICY_VERSION));
			byte[] content = new byte[32];
			byte[] contract = new byte[32];
			contract[0] = 1;
			SourceContextSnapshot snapshot = onePlaceSnapshot();
			SourceContextDigests digests = new SourceContextDigests(
					content, contract, new byte[32], "{}");
			SourceContextCache cache = mock(SourceContextCache.class);
			when(cache.find(org.mockito.ArgumentMatchers.any(),
					org.mockito.ArgumentMatchers.eq("카페"),
					org.mockito.ArgumentMatchers.anyLong())).thenReturn(
							new SourceContextCacheResult.Found(
									new SourceContextCacheRecord(
											UUID.randomUUID(), snapshot, digests),
									SourceContextCacheResult.Origin.HIT));
			PlaceObservation observation = new PlaceObservation(
					"KAKAO", "123", "카페", null, null, null, null,
					"서울특별시 성동구 성수동 1", null,
					new BigDecimal("127.1"), new BigDecimal("37.5"),
					URI.create("https://place.map.kakao.com/123"), 1);
			ProviderConcurrencyCoordinator dispatcherCoordinator =
					com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator();
			KakaoLookupDispatcher.TaskLifecycleObserver terminalObserver =
					new KakaoLookupDispatcher.TaskLifecycleObserver() {
						@Override
						public void workerTerminal(AdmissionLease admission, int ordinal) {
							if (cancellationFence) {
								clock.addAndGet(Duration.ofSeconds(1).toNanos());
							}
						}

						@Override
						public void started() {
						}

						@Override
						public void terminal() {
						}
					};
			KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(command -> {
				clock.set(TimeUnit.MILLISECONDS.toNanos(terminalMillis));
				cancelled.set(cancellationFence);
				return new PlaceLookupResult.Delivered(new PlaceLookupDelivery(
						List.of(new PlaceLookupDelivery.ReadyDocument(observation)), false));
			}, dispatcherCoordinator, clock::get, terminalObserver);
			ProviderConcurrencyCoordinator requestCoordinator =
					com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator();
			AtomicInteger proofCalls = new AtomicInteger();
			PlaceSaveProofV2Issuer proof = input -> {
				proofCalls.incrementAndGet();
				return new PlaceSaveProofIssueResult.Issued(
						"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA");
			};
			PlaceCandidateResolutionService service = new PlaceCandidateResolutionService(
					new PlaceResolutionRuntimePolicy(true, true, true, true, true),
					new NormalizeInstagramUrlService(),
					mock(CheckModelInferenceReadinessUseCase.class), acquisition,
					mock(CollectionContextExtraction.class), dispatcher, requestCoordinator,
					mock(PlaceSaveProofIssuer.class), authorization, () -> true,
					mock(SourceContextExtraction.class), ignored ->
							new SourceContextCacheIdentityUseCase.Identity(content, contract),
					cache, proof, clock::get);

			try {
				PlaceCandidateResolutionResponseV3 response =
						((ResolvePlaceCandidatesV2Result.Resolved) service.resolveV2(
								new ResolvePlaceCandidatesCommand(
										"req-v2-fence-" + terminalMillis,
										"https://www.instagram.com/p/DemoPlace0X/",
										cancelled::get,
										Duration.ofSeconds(120)))).response();

				assertThat(response.status()).isEqualTo(
						PlaceCandidateResolutionResponseV3.ResolutionStatus.TIMED_OUT);
				assertThat(response.reasonCode()).isEqualTo(
						cancellationFence
								? PlaceCandidateResolutionResponseV3.ResolutionReasonCode
										.REQUEST_DEADLINE_EXCEEDED
								: PlaceCandidateResolutionResponseV3.ResolutionReasonCode
										.KAKAO_TIMED_OUT);
				assertThat(response.places().getFirst().lookup().candidates()).isEmpty();
				assertThat(response.saveProof()).isNull();
				assertThat(proofCalls).hasValue(0);
			}
			finally {
				dispatcher.close();
				dispatcherCoordinator.close();
				requestCoordinator.close();
			}
		}
	}

    @ParameterizedTest @ValueSource(strings={"NO_CANDIDATE","FAILED","TIMED_OUT","RATE_LIMITED"})
    void qualityRowsRetainOwnInformationAcrossAllLookupOutcomes(String status) {
        for (boolean addressOnly : List.of(false,true)) {
            var prepared = qualityPrepared(UUID.randomUUID(), "quality-projection", "https://www.instagram.com/p/Daegu123/", status, addressOnly);
            var response = ((com.pinpop.placeresolution.application.port.in.ResolveQualityPlaceCandidatesUseCase.Resolved)prepared.result()).response();
            assertThat(response.status()).isEqualTo(status);
            assertThat(response.places()).hasSize(1);
            var row = response.places().getFirst();
            assertThat(row.identityKind()).isEqualTo(addressOnly ? "ADDRESS_ONLY" : "NAMED");
            assertThat(row.sourceInformation().summary()).isEqualTo("작업하기 좋은 공간이에요");
            assertThat(row.sourceInformation().keywords()).containsExactly("콘센트");
            assertThat(row.sourceInformation().mentionedItems().getFirst().text()).isEqualTo("크림커피");
            assertThat(row.lookup().status().name()).isEqualTo(status);
            assertThat(row.lookup().candidates()).isEmpty();
            assertThat(response.saveProof()).isNull();
        }
    }
    @Test
    void qualityCacheHitPreservesAllCoarseObserverBoundariesForSyncAndAsync() {
        var stages = new java.util.ArrayList<String>();
        qualityPrepared(UUID.randomUUID(), "quality-progress", "https://www.instagram.com/p/Daegu123/",
                "CANDIDATES", false, stage -> stages.add(stage.name()));
        assertThat(stages).containsExactly("COLLECTING_SOURCE", "ORGANIZING_PLACES", "CHECKING_LOCATIONS",
                "COLLECTING_SOURCE", "ORGANIZING_PLACES", "CHECKING_LOCATIONS");
    }
    /** Real acquisition/cache projection/lookup orchestration; only provider and cache I/O are fixtures. */
    public static com.pinpop.placeresolution.application.port.in.PrepareQualityPlaceCandidatesUseCase.Prepared qualityPrepared(
            UUID owner, String requestId, String url, String status, boolean addressOnly) {
        return qualityPrepared(owner, requestId, url, status, addressOnly,
                com.pinpop.placeresolution.application.port.in.PlaceResolutionProgressObserver.NONE);
    }
    private static com.pinpop.placeresolution.application.port.in.PrepareQualityPlaceCandidatesUseCase.Prepared qualityPrepared(
            UUID owner, String requestId, String url, String status, boolean addressOnly,
            com.pinpop.placeresolution.application.port.in.PlaceResolutionProgressObserver observer) {
        String caption = (addressOnly ? "" : "☕️느린꿈\n") + "📍 대구 남구 현충로 267\n작업하기 좋은 공간이에요 콘센트 크림커피";
        var base = onePlaceSnapshot();
        var profile = new com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3().extraction();
        var place = new SourceContextSnapshot.Place("pc-1",1,
            new SourceContextSnapshot.IdentityContext(addressOnly ? SourceContextField.absent() : sourceField(caption,"느린꿈"),
                SourceContextField.absent(),SourceContextField.absent(),sourceField(caption,"대구 남구 현충로 267"),sourceField(caption,"현충로")),
            new SourceContextSnapshot.PlaceContextDetails(SourceContextSnapshot.PlaceContextStatus.AVAILABLE,
                new SourceContextSnapshot.Summary("작업하기 좋은 공간이에요",List.of(sourceField(caption,"작업하기 좋은 공간이에요").evidenceRef())),
                List.of(new SourceContextSnapshot.Keyword("콘센트",sourceField(caption,"콘센트").evidenceRef())),
                List.of(new SourceContextSnapshot.MentionedItem(SourceContextSnapshot.MentionedItemType.MENU_ITEM,"크림커피",sourceField(caption,"크림커피").evidenceRef())),List.of()),
            addressOnly ? SourceContextSnapshot.IdentityKind.ADDRESS_ONLY : SourceContextSnapshot.IdentityKind.NAMED,
            new CaptionEvidenceRef(EvidenceChannel.CAPTION,0,caption.codePointCount(0,caption.length())));
        var snapshot = new SourceContextSnapshot(SourceContextSnapshot.QUALITY_SCHEMA_VERSION,profile,
            new SourceContextSnapshot.ContextExtraction(ContextExtractionStatus.SUCCEEDED,null,false,List.of(),
                new ContextExtractionCounts(1,addressOnly ? 0 : 1,0,0),
                new SourceContextSnapshot.QualityCounts(1,addressOnly ? 0 : 1,addressOnly ? 1 : 0,0,0,0),List.of()),
            new SourceContextSnapshot.Collection(SourceContextField.absent(),new SourceContextSnapshot.IntegerField(null,null,List.of()),new SourceContextSnapshot.BooleanField(null,null,List.of())),
            new SourceContextSnapshot.SourcePresentation(SourceContextSnapshot.SourcePresentationStatus.NOT_STATED,new SourceContextSnapshot.Title(null,List.of()),List.of()),List.of(),List.of(place));
        var digests = new SourceContextCanonicalizer().digests(caption,snapshot);
        var cache = mock(SourceContextCache.class);
        when(cache.find(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.eq(caption),org.mockito.ArgumentMatchers.anyLong()))
            .thenReturn(new SourceContextCacheResult.Found(new SourceContextCacheRecord(UUID.randomUUID(),snapshot,digests),SourceContextCacheResult.Origin.HIT));
        try (var coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {});
             var dispatcher = new KakaoLookupDispatcher(command -> {
                 if (status.equals("CANDIDATES")) return new PlaceLookupResult.Delivered(new PlaceLookupDelivery(List.of(
                     new PlaceLookupDelivery.ReadyDocument(new PlaceObservation("KAKAO","123","느린꿈",null,null,null,null,
                         "대구광역시 남구 현충로 267",null,new BigDecimal("128.59"),new BigDecimal("35.85"),
                         URI.create("https://place.map.kakao.com/123"),1))),false));
                 if (status.equals("NO_CANDIDATE")) return new PlaceLookupResult.Delivered(new PlaceLookupDelivery(List.of(),false));
                 var reason = switch (status) {
                     case "FAILED" -> com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupFailure.Reason.TRANSPORT_FAILED;
                     case "TIMED_OUT" -> com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupFailure.Reason.TIMED_OUT;
                     case "RATE_LIMITED" -> com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupFailure.Reason.RATE_LIMITED;
                     default -> throw new IllegalArgumentException(status);
                 };
                 String code = status.equals("FAILED") ? "KAKAO_UPSTREAM_UNAVAILABLE" : "KAKAO_" + status;
                 return new PlaceLookupResult.Failed(new com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupFailure(reason,code,true));
             },coordinator)) {
            OpenCaptionAcquisitionUseCase acquisition = command -> {
                completeActualStage(coordinator,command.admissionLease(),ProviderStage.APIFY,command.cancellation()::isCancelled,true);
                return new OpenCaptionAcquisitionResult.Open(session(command,caption));
            };
            var extraction = mock(SourceContextExtraction.class);
            var pipeline = cacheReuseService(mock(CheckModelInferenceReadinessUseCase.class),acquisition,dispatcher,coordinator,extraction,digests,cache);
            var service = new QualityPlaceCandidateResolutionService(pipeline,extraction,profile,
                ignored -> new SourceContextCacheIdentityUseCase.Identity(digests.sourceContentSha256(),digests.extractionContractSha256()),
                () -> true,() -> true,() -> null,java.time.Clock.systemUTC());
            var command = new ResolvePlaceCandidatesCommand(requestId,url,() -> false,Duration.ofSeconds(120), observer);
            var synchronous = (com.pinpop.placeresolution.application.port.in.ResolveQualityPlaceCandidatesUseCase.Resolved)service.resolveQuality(owner,command);
            var prepared = service.prepareQuality(owner,command);
            var asynchronous = (com.pinpop.placeresolution.application.port.in.ResolveQualityPlaceCandidatesUseCase.Resolved)prepared.result();
            assertThat(asynchronous.response().places()).isEqualTo(synchronous.response().places());
            return prepared;
        }
    }


    @ParameterizedTest @ValueSource(strings={"MUNE","NO_REGION","ADDRESS_ONLY","CONFLICT","TEN"})
    void firstLevelPolicyRunsAfterCacheHitForBothSyncAndAsyncWithoutExtraCalls(String scenario) {
        boolean addressOnly = scenario.equals("ADDRESS_ONLY");
        boolean noRegion = scenario.equals("NO_REGION");
        int count = scenario.equals("TEN") ? 10 : 1;
        String address = noRegion ? "청파로45길 3 3층" : "서울 용산구 청파로45길 3 3층";
        String local = scenario.equals("CONFLICT") || addressOnly ? "부산" : "남영동";
        var blocks = java.util.stream.IntStream.rangeClosed(1,count)
                .mapToObj(i -> (addressOnly ? "" : "📍카페무네" + i + "\n") + local + " 아지트\n" + address).toList();
        String caption = String.join("\n", blocks);
        var profile = new com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3().extraction();
        var entries = java.util.stream.IntStream.rangeClosed(1,count).mapToObj(i -> {
            int offset = caption.indexOf(blocks.get(i-1));
            java.util.function.Function<String, SourceContextField> field = value -> {
                int start = caption.indexOf(value,offset);
                return new SourceContextField(value,new CaptionEvidenceRef(EvidenceChannel.CAPTION,
                        caption.codePointCount(0,start),caption.codePointCount(0,start+value.length())),List.of());
            };
            return new SourceContextSnapshot.Place("pc-"+i,i,
            new SourceContextSnapshot.IdentityContext(addressOnly ? SourceContextField.absent() : field.apply("카페무네"+i),
                SourceContextField.absent(),field.apply(local),field.apply(address),SourceContextField.absent()),
            new SourceContextSnapshot.PlaceContextDetails(SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE,null,List.of(),List.of(),List.of()),
            addressOnly ? SourceContextSnapshot.IdentityKind.ADDRESS_ONLY : SourceContextSnapshot.IdentityKind.NAMED,
            new CaptionEvidenceRef(EvidenceChannel.CAPTION,caption.codePointCount(0,offset),
                    caption.codePointCount(0,offset+blocks.get(i-1).length()))); }).toList();
        var snapshot = new SourceContextSnapshot(SourceContextSnapshot.QUALITY_SCHEMA_VERSION,profile,
            new SourceContextSnapshot.ContextExtraction(ContextExtractionStatus.SUCCEEDED,null,false,List.of(),
                new ContextExtractionCounts(count,addressOnly?0:count,0,0),
                new SourceContextSnapshot.QualityCounts(count,addressOnly?0:count,addressOnly?count:0,0,0,0),List.of()),
            new SourceContextSnapshot.Collection(SourceContextField.absent(),new SourceContextSnapshot.IntegerField(null,null,List.of()),new SourceContextSnapshot.BooleanField(null,null,List.of())),
            new SourceContextSnapshot.SourcePresentation(SourceContextSnapshot.SourcePresentationStatus.NOT_STATED,new SourceContextSnapshot.Title(null,List.of()),List.of()),List.of(),entries);
        var digests = new SourceContextCanonicalizer().digests(caption,snapshot);
        var record = new SourceContextCacheRecord(UUID.randomUUID(),snapshot,digests);
        var cache = mock(SourceContextCache.class);
        when(cache.find(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.eq(caption),org.mockito.ArgumentMatchers.anyLong()))
            .thenReturn(new SourceContextCacheResult.Found(record,SourceContextCacheResult.Origin.HIT));
        var queries = new CopyOnWriteArrayList<String>();
        try (var coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {});
             var dispatcher = new KakaoLookupDispatcher(command -> {
                 queries.add(command.query());
                 var known = new PlaceObservation("KAKAO","2133755715","카페무네",null,null,null,null,
                    "서울 용산구 청파동3가 24-50","서울 용산구 청파로45길 3",new BigDecimal("126.97"),new BigDecimal("37.54"),URI.create("https://place.map.kakao.com/2133755715"),1);
                 var unknown = new PlaceObservation("KAKAO","456","카페무네",null,null,null,null,
                    "용산구 청파동3가 24-50",null,new BigDecimal("126.97"),new BigDecimal("37.54"),URI.create("https://place.map.kakao.com/456"),2);
                 return new PlaceLookupResult.Delivered(new PlaceLookupDelivery(List.of(
                    new PlaceLookupDelivery.ReadyDocument(known),new PlaceLookupDelivery.ReadyDocument(unknown),
                    new PlaceLookupDelivery.MalformedDocument(3),new PlaceLookupDelivery.InvalidPlaceUrlDocument(4,"789"),
                    new PlaceLookupDelivery.InvalidPlaceUrlDocument(5,"2133755715")),false));
             },coordinator)) {
            OpenCaptionAcquisitionUseCase acquisition = command -> {
                completeActualStage(coordinator,command.admissionLease(),ProviderStage.APIFY,command.cancellation()::isCancelled,true);
                return new OpenCaptionAcquisitionResult.Open(session(command,caption));
            };
            var extraction = mock(SourceContextExtraction.class);
            var pipeline = cacheReuseService(mock(CheckModelInferenceReadinessUseCase.class),acquisition,dispatcher,coordinator,extraction,digests,cache);
            var service = new QualityPlaceCandidateResolutionService(pipeline,extraction,profile,
                ignored -> new SourceContextCacheIdentityUseCase.Identity(digests.sourceContentSha256(),digests.extractionContractSha256()),
                () -> true,() -> true,() -> null,Clock.systemUTC());
            var command = new ResolvePlaceCandidatesCommand("first-level", "https://www.instagram.com/p/Demo7f8/",() -> false,Duration.ofSeconds(120));
            for(boolean async:List.of(false,true)) {
                queries.clear();
                var result = async ? service.prepareQuality(UUID.randomUUID(),command).result() : service.resolveQuality(UUID.randomUUID(),command);
                var response=((com.pinpop.placeresolution.application.port.in.ResolveQualityPlaceCandidatesUseCase.Resolved)result).response();
                assertThat(response.contextExtraction().origin().name()).isEqualTo("SHARED_VALIDATED_CACHE");
                assertThat(response.places()).hasSize(count);
                if(scenario.equals("CONFLICT")) {
                    assertThat(queries).isEmpty();
                    assertThat(response.places().getFirst().lookup().reasonCode()).isEqualTo("SOURCE_REGION_CONFLICT");
                    continue;
                }
                assertThat(queries).hasSize(count);
                for(int i=1;i<=count;i++) assertThat(queries).contains(addressOnly ? address : (noRegion?"":"서울 ")+"카페무네"+i);
                for(var row:response.places()) {
                    assertThat(row.lookup().regionPolicyVersion()).isEqualTo("korean-first-level-region-v1");
                    assertThat(row.lookup().observedCount()).isEqualTo(5);
                    assertThat(row.lookup().retainedCount()).isEqualTo(addressOnly?1:2);
                    assertThat(row.lookup().rejectionReasonCounts().malformedDocument()).isEqualTo(1);
                    assertThat(row.lookup().rejectionReasonCounts().invalidPlaceUrl()).isEqualTo(1);
                    assertThat(row.lookup().rejectionReasonCounts().duplicateProviderId()).isEqualTo(1);
                    assertThat(row.lookup().candidates().getFirst().regionMatch().name()).isEqualTo(noRegion?"NOT_CONSTRAINED":"VERIFIED");
                    if(!addressOnly) assertThat(row.lookup().candidates().get(1).regionMatch().name()).isEqualTo(noRegion?"NOT_CONSTRAINED":"UNVERIFIED");
                    else assertThat(row.recovery().nextAction()).isEqualTo("SELECT");
                    if(noRegion) assertThat(row.effectiveRegion()).isNull();
                    else if(!addressOnly) assertThat(row.effectiveRegion().lowerLevelTokens()).isEmpty();
                }
                var mapper=JsonMapper.builder().build();
                String wire=mapper.writeValueAsString(response);
                for(String marker:List.of("korean-first-level-region-v1","korean-admin-region-v2")) {
                    String historical = wire.replace("korean-first-level-region-v1",marker);
                    if (marker.equals("korean-admin-region-v2")) historical=historical.replace("\"regionMatch\":\"UNVERIFIED\"", "\"regionMatch\":\"VERIFIED\"");
                    var decoded=mapper.readValue(historical,com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV4.class);
                    assertThat(decoded.places().getFirst().lookup().regionPolicyVersion()).isEqualTo(marker);
                }
            }
            org.mockito.Mockito.verifyNoInteractions(extraction);
            assertThat(new SourceContextCanonicalizer().digests(caption,record.snapshot()).canonicalOutputJson()).isEqualTo(digests.canonicalOutputJson());
        }
    }

	private static Fixture fixture(boolean enabled, boolean authorizationReady, boolean dbReady) {
		OpenCaptionAcquisitionUseCase acquisition = mock(OpenCaptionAcquisitionUseCase.class);
		CheckModelInferenceReadinessUseCase model = mock(CheckModelInferenceReadinessUseCase.class);
		SourceContextCache cache = mock(SourceContextCache.class);
		AuthorizeDerivedPersistenceUseCase authorization = mock(
				AuthorizeDerivedPersistenceUseCase.class);
		when(authorization.ready()).thenReturn(authorizationReady);
		CheckSourceContextCacheReadinessUseCase readiness = () -> dbReady;
		CollectionContextExtraction v1Extraction = mock(CollectionContextExtraction.class);
		SourceContextExtraction v2Extraction = mock(SourceContextExtraction.class);
		SourceContextCacheIdentityUseCase identity = mock(SourceContextCacheIdentityUseCase.class);
		KakaoLookupDispatcher dispatcher = mock(KakaoLookupDispatcher.class);
		ProviderConcurrencyCoordinator concurrency = mock(ProviderConcurrencyCoordinator.class);
		PlaceSaveProofIssuer proofV1 = mock(PlaceSaveProofIssuer.class);
		PlaceSaveProofV2Issuer proofV2 = mock(PlaceSaveProofV2Issuer.class);
		NormalizeInstagramUrlUseCase normalizer = new NormalizeInstagramUrlService();
		PlaceCandidateResolutionService service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true, enabled, enabled),
				normalizer, model, acquisition, v1Extraction, dispatcher, concurrency, proofV1,
				authorization, readiness, v2Extraction, identity, cache, proofV2);
		return new Fixture(service, acquisition, model, cache);
	}

    @ParameterizedTest @ValueSource(booleans={false,true})
    void flightFollowersInBothProfilesFreshlyAuthorizeAndComputeOwnLookupAndProof(boolean quality) {
        String caption="서울\n카페";
        var base=onePlaceSnapshot();
        var metadata=quality?new com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3().extraction():base.extraction();
        var sourcePlace=base.placeContexts().getFirst();
        var identity=new SourceContextSnapshot.IdentityContext(sourceField(caption,"카페"),SourceContextField.absent(),
                SourceContextField.absent(),SourceContextField.absent(),SourceContextField.absent());
        var place=new SourceContextSnapshot.Place("pc-1",1,identity,sourcePlace.placeContext(),SourceContextSnapshot.IdentityKind.NAMED,
                quality?new CaptionEvidenceRef(EvidenceChannel.CAPTION,3,5):null);
        var context=quality?new SourceContextSnapshot.ContextExtraction(ContextExtractionStatus.SUCCEEDED,null,false,List.of(),
                new ContextExtractionCounts(1,1,0,0),new SourceContextSnapshot.QualityCounts(1,1,0,0,0,0),List.of()):base.contextExtraction();
        var snapshot=new SourceContextSnapshot(quality?SourceContextSnapshot.QUALITY_SCHEMA_VERSION:SourceContextSnapshot.SCHEMA_VERSION,
                metadata,context,new SourceContextSnapshot.Collection(sourceField(caption,"서울"),base.collectionContext().declaredPlaceCount(),base.collectionContext().multiPlaceIntent()),
                base.sourcePresentation(),List.of(),List.of(place));
        var digests=new SourceContextCanonicalizer().digests(caption,snapshot);var winner=new SourceContextCacheRecord(UUID.randomUUID(),snapshot,digests);
        var cache=mock(SourceContextCache.class);AtomicInteger reads=new AtomicInteger(),acquisitions=new AtomicInteger(),cleanups=new AtomicInteger(),rights=new AtomicInteger(),lookups=new AtomicInteger();
        when(cache.find(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.eq(caption),org.mockito.ArgumentMatchers.anyLong()))
                .thenAnswer(call->reads.incrementAndGet()%2==1?new SourceContextCacheResult.NotFound():new SourceContextCacheResult.Found(winner,SourceContextCacheResult.Origin.HIT));
        var flights=mock(com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.class);
        var key=new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheKey(digests.sourceContentSha256(),digests.extractionContractSha256());
        when(flights.claim(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyBoolean(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Follower(
                        new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Handle(key,UUID.randomUUID(),1)));
        var extraction=mock(SourceContextExtraction.class);var proofRequests=new ArrayList<String>();var proofOwners=new ArrayList<UUID>();
        try(var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{});
            var dispatcher=new KakaoLookupDispatcher(command->{lookups.incrementAndGet();return new PlaceLookupResult.Delivered(new PlaceLookupDelivery(List.of(new PlaceLookupDelivery.ReadyDocument(
                new PlaceObservation("KAKAO","901","카페",null,null,null,null,"서울 성동구 성수동 1","서울 성동구 성수로 1",new BigDecimal("127.04"),new BigDecimal("37.54"),URI.create("https://place.map.kakao.com/901"),1))),false));},coordinator)) {
            var authorization=new AuthorizeDerivedPersistenceUseCase(){
                public boolean ready(){return true;}
                public DerivedPersistenceAuthorization authorize(Command command){rights.incrementAndGet();return new DerivedPersistenceAuthorization(
                    DerivedPersistenceAuthorization.Decision.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,DerivedPersistenceAuthorization.POLICY_VERSION);}
            };
            OpenCaptionAcquisitionUseCase acquisition=command->{
                acquisitions.incrementAndGet();completeActualStage(coordinator,command.admissionLease(),ProviderStage.APIFY,command.cancellation()::isCancelled,true);
                var fresh=session(command,caption);return new OpenCaptionAcquisitionResult.Open(new CaptionAcquisitionSession(){public CaptionAcquisitionHandoff result(){return fresh.result();}
                    public void close(){cleanups.incrementAndGet();fresh.close();}});
            };
            var pipeline=new PlaceCandidateResolutionService(new PlaceResolutionRuntimePolicy(true,true,true,true,true),new NormalizeInstagramUrlService(),
                    ()->new ModelInferenceReadiness.Ready(new ModelInferenceSession(){}),acquisition,mock(CollectionContextExtraction.class),dispatcher,coordinator,
                    mock(PlaceSaveProofIssuer.class),authorization,()->true,extraction,
                    ignored->new SourceContextCacheIdentityUseCase.Identity(digests.sourceContentSha256(),digests.extractionContractSha256()),cache,
                    input->{proofRequests.add(input.requestId());return new PlaceSaveProofIssueResult.Unavailable(PlaceSaveProofIssueResult.Reason.CAPABILITY_UNAVAILABLE);})
                    .withCacheFlights(flights,true,1000);
            if(quality) {
                var issuer=mock(com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV4Service.class);
                when(issuer.issueInventory(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.isNull()))
                    .thenAnswer(call->{proofOwners.add(call.getArgument(0));proofRequests.add(call.getArgument(1));return null;});
                var qualityService=new QualityPlaceCandidateResolutionService(pipeline,extraction,metadata,
                    ignored->new SourceContextCacheIdentityUseCase.Identity(digests.sourceContentSha256(),digests.extractionContractSha256()),()->true,()->true,()->issuer,Clock.systemUTC());
                for(int i=1;i<=2;i++) {
                    var owner=UUID.randomUUID();var result=(com.pinpop.placeresolution.application.port.in.ResolveQualityPlaceCandidatesUseCase.Resolved)
                        qualityService.resolveQuality(owner,new ResolvePlaceCandidatesCommand("flight-own-"+i,"https://www.instagram.com/p/DemoPlace0X/",()->false,Duration.ofSeconds(120)));
                    assertThat(result.response().places()).as("quality terminal: %s/%s",result.response().status(),result.response().reasonCode()).hasSize(1);assertThat(result.response().contextExtraction().origin().name()).isEqualTo("SHARED_VALIDATED_CACHE");
                }
                assertThat(proofOwners).hasSize(2).doesNotHaveDuplicates();
            } else {
                for(int i=1;i<=2;i++){var result=resolve(pipeline,"flight-own-"+i);assertThat(result.places()).hasSize(1);
                    assertThat(result.contextExtraction().origin()).isEqualTo(PlaceCandidateResolutionResponseV3.ContextOrigin.SHARED_VALIDATED_CACHE);}
            }
            assertThat(acquisitions).hasValue(2);assertThat(cleanups).hasValue(2);assertThat(rights).hasValue(2);assertThat(lookups).hasValue(2);
            assertThat(proofRequests).containsExactly("flight-own-1","flight-own-2");
            verify(extraction,never()).extractSourceContext(org.mockito.ArgumentMatchers.any());
        }
    }

	private static CaptionAcquisitionSession session(
			com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand command) {
		return session(command, "성수 카페 모음");
	}

	private static CaptionAcquisitionSession countingSession(
			com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand command,
			String caption,
			AtomicInteger cleanups) {
		CaptionAcquisitionSession delegate = session(command, caption);
		AtomicBoolean closed = new AtomicBoolean();
		return new CaptionAcquisitionSession() {
			@Override
			public CaptionAcquisitionHandoff result() {
				return delegate.result();
			}

			@Override
			public void close() {
				if (closed.compareAndSet(false, true)) {
					cleanups.incrementAndGet();
					delegate.close();
				}
			}
		};
	}

	private static void completeActualStage(
			ProviderConcurrencyCoordinator coordinator,
			AdmissionLease admission,
			ProviderStage stage,
			CancellationSignal cancellation,
			boolean apifyCleanup) {
		StageAdmissionResult result = coordinator.acquireStage(new StageAdmissionCommand(
				admission, stage, admission.deadlineNanos(), cancellation));
		if (!(result instanceof StageAdmissionResult.Granted granted)) {
			throw new AssertionError("synthetic provider stage was not admitted: " + result);
		}
		try (StageLease lease = granted.lease()) {
			lease.bindExecutionOwner();
			lease.recordDispatch(1);
			if (apifyCleanup) {
				coordinator.recordCleanupTerminal(
						admission, "SUCCEEDED", "PROVIDER_TERMINAL");
			}
			lease.complete("SUCCEEDED", "PROVIDER_TERMINAL");
		}
	}

	private static PlaceCandidateResolutionService cacheReuseService(
			CheckModelInferenceReadinessUseCase model,
			OpenCaptionAcquisitionUseCase acquisition,
			KakaoLookupDispatcher dispatcher,
			ProviderConcurrencyCoordinator coordinator,
			SourceContextExtraction extraction,
			SourceContextDigests digests,
			SourceContextCache cache) {
		AuthorizeDerivedPersistenceUseCase authorization =
				new AuthorizeDerivedPersistenceUseCase() {
					@Override
					public boolean ready() {
						return true;
					}

					@Override
					public DerivedPersistenceAuthorization authorize(Command command) {
						return new DerivedPersistenceAuthorization(
								DerivedPersistenceAuthorization.Decision
										.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,
								DerivedPersistenceAuthorization.POLICY_VERSION);
					}
				};
		return new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true, true, true),
				new NormalizeInstagramUrlService(), model, acquisition,
				mock(CollectionContextExtraction.class), dispatcher, coordinator,
				mock(PlaceSaveProofIssuer.class), authorization, () -> true, extraction,
				ignored -> new SourceContextCacheIdentityUseCase.Identity(
						digests.sourceContentSha256(), digests.extractionContractSha256()),
				cache, input -> new PlaceSaveProofIssueResult.Unavailable(
						PlaceSaveProofIssueResult.Reason.CAPABILITY_UNAVAILABLE));
	}

	private static CaptionAcquisitionSession session(
			com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand command,
			String captionText) {
		return session(command, Caption.fromRawText(captionText));
	}

	private static CaptionAcquisitionSession session(
			com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand command,
			Caption caption) {
		return session(command, caption,
				new CleanupOutcome(CleanupStatus.SUCCEEDED, null, false, List.of()), null);
	}

	private static CaptionAcquisitionSession session(
			com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand command,
			String captionText,
			String previewUrl,
			String collectedAt) {
		return session(command, Caption.fromRawText(captionText),
				new CleanupOutcome(CleanupStatus.SUCCEEDED, null, false, List.of()),
				new SourcePreviewObservation(previewUrl, collectedAt));
	}

	private static CaptionAcquisitionSession cleanupFailedSession(
			com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand command,
			String captionText,
			String previewUrl,
			String collectedAt) {
		return session(command, Caption.fromRawText(captionText),
				new CleanupOutcome(CleanupStatus.FAILED,
						"PROVIDER_CLEANUP_FAILED", false, List.of()),
				new SourcePreviewObservation(previewUrl, collectedAt));
	}

	private static CaptionAcquisitionSession session(
			com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand command,
			Caption caption,
			CleanupOutcome cleanup,
			SourcePreviewObservation sourcePreview) {
		String collectedAt = sourcePreview == null
				? "2026-08-09T00:00:00.000Z" : sourcePreview.collectedAt();
		CaptionAcquisitionHandoff handoff = new CaptionAcquisitionHandoff(
				new InputDescriptor(PreviewContract.INPUT_PLATFORM,
						command.target().normalizedUrl(), command.target().inputRouteKind()),
				new AccessDescriptor(AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW,
						PreviewContract.ACCESS_POLICY_VERSION),
				new SourceDocument(command.target().normalizedUrl(), command.target().shortcode(),
						ResolvedContentType.POST, caption, Coverage.forCaption(caption),
						new Provenance("APIFY_ACTOR", "apify/instagram-scraper", "3.1.24",
								"3.1.24", "apify-instagram-caption-public-derived-cache-v1",
								collectedAt)),
				new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED, null, false, List.of()),
				cleanup,
				sourcePreview);
		AtomicBoolean closed = new AtomicBoolean();
		return new CaptionAcquisitionSession() {
			@Override public CaptionAcquisitionHandoff result() { return handoff; }
			@Override public void close() { closed.compareAndSet(false, true); }
		};
	}

	private static PlaceCandidateResolutionService activeService(
			OpenCaptionAcquisitionUseCase acquisition,
			CheckModelInferenceReadinessUseCase model,
			SourceContextCache cache,
			AuthorizeDerivedPersistenceUseCase authorization) {
		byte[] content = new byte[32];
		byte[] contract = new byte[32];
		contract[0] = 1;
		return new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true, true, true),
				new NormalizeInstagramUrlService(), model, acquisition,
				mock(CollectionContextExtraction.class), mock(KakaoLookupDispatcher.class),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				mock(PlaceSaveProofIssuer.class), authorization, () -> true,
				mock(SourceContextExtraction.class), ignored ->
						new SourceContextCacheIdentityUseCase.Identity(content, contract),
				cache, mock(PlaceSaveProofV2Issuer.class));
	}

	private static PlaceCandidateResolutionResponseV3 resolve(
			PlaceCandidateResolutionService service,
			String requestId) {
		return ((ResolvePlaceCandidatesV2Result.Resolved) service.resolveV2(
				new ResolvePlaceCandidatesCommand(
						requestId, "https://www.instagram.com/p/DemoPlace0X/",
						() -> false, Duration.ofSeconds(120)))).response();
	}

	private static CaptionAcquisitionSession unauthorizedSession(
			com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand command) {
		CaptionAcquisitionHandoff handoff = new CaptionAcquisitionHandoff(
				new InputDescriptor(PreviewContract.INPUT_PLATFORM,
						command.target().normalizedUrl(), command.target().inputRouteKind()),
				new AccessDescriptor(AccessDecision.NOT_EVALUATED,
						PreviewContract.ACCESS_POLICY_VERSION),
				null,
				new AcquisitionOutcome(AcquisitionStatus.FAILED,
						"SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED", false, List.of()),
				new CleanupOutcome(CleanupStatus.SUCCEEDED, null, false, List.of()));
		return new CaptionAcquisitionSession() {
			@Override public CaptionAcquisitionHandoff result() { return handoff; }
			@Override public void close() { }
		};
	}

	private static SourceContextSnapshot noCandidateSnapshot() {
		SourceContextSnapshot.Extraction extraction = new SourceContextSnapshot.Extraction(
				"gemini-3.5-flash-lite", "gemini-place-collection-context-v2",
				"caption-source-presentation-and-place-context-v2", "1".repeat(64),
				"2".repeat(64), "place-context-mapper-v2");
		SourceContextSnapshot.ContextExtraction context =
				new SourceContextSnapshot.ContextExtraction(
						ContextExtractionStatus.NO_CANDIDATE, "NO_SUPPORTED_PLACE", false,
						List.of(), ContextExtractionCounts.empty());
		SourceContextSnapshot.Collection collection = new SourceContextSnapshot.Collection(
				SourceContextField.absent(),
				new SourceContextSnapshot.IntegerField(null, null, List.of()),
				new SourceContextSnapshot.BooleanField(null, null, List.of()));
		SourceContextSnapshot.SourcePresentation presentation =
				new SourceContextSnapshot.SourcePresentation(
						SourceContextSnapshot.SourcePresentationStatus.AVAILABLE,
						new SourceContextSnapshot.Title("성수 카페 모음",
								List.of(new CaptionEvidenceRef(EvidenceChannel.CAPTION, 0, 8))),
						List.of());
		return new SourceContextSnapshot(SourceContextSnapshot.SCHEMA_VERSION,
				extraction, context, collection, presentation, List.of(), List.of());
	}

	private static SourceContextSnapshot onePlaceSnapshot() {
		return onePlaceSnapshot(new SourceContextSnapshot.ContextExtraction(
				ContextExtractionStatus.SUCCEEDED, null, false, List.of(),
				new ContextExtractionCounts(1, 1, 0, 0)));
	}

	private static SourceContextSnapshot partialOnePlaceSnapshot() {
		return onePlaceSnapshot(new SourceContextSnapshot.ContextExtraction(
				ContextExtractionStatus.PARTIAL, "EVIDENCE_MISMATCH", false, List.of(),
				new ContextExtractionCounts(1, 1, 0, 11)));
	}

	private static SourceContextSnapshot onePlaceSnapshot(
			SourceContextSnapshot.ContextExtraction context) {
		SourceContextSnapshot.Extraction extraction = new SourceContextSnapshot.Extraction(
				"gemini-3.5-flash-lite", "gemini-place-collection-context-v2",
				"caption-source-presentation-and-place-context-v2", "1".repeat(64),
				"2".repeat(64), "place-context-mapper-v2");
		SourceContextSnapshot.Collection collection = new SourceContextSnapshot.Collection(
				SourceContextField.absent(),
				new SourceContextSnapshot.IntegerField(null, null, List.of()),
				new SourceContextSnapshot.BooleanField(null, null, List.of()));
		SourceContextSnapshot.SourcePresentation presentation =
				new SourceContextSnapshot.SourcePresentation(
						SourceContextSnapshot.SourcePresentationStatus.NOT_STATED,
						new SourceContextSnapshot.Title(null, List.of()), List.of());
		SourceContextSnapshot.IdentityContext identity = new SourceContextSnapshot.IdentityContext(
				new SourceContextField("카페",
						new CaptionEvidenceRef(EvidenceChannel.CAPTION, 0, 2), List.of()),
				SourceContextField.absent(), SourceContextField.absent(),
				SourceContextField.absent(), SourceContextField.absent());
		SourceContextSnapshot.PlaceContextDetails details =
				new SourceContextSnapshot.PlaceContextDetails(
						SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE,
						null, List.of(), List.of(), List.of());
		return new SourceContextSnapshot(SourceContextSnapshot.SCHEMA_VERSION,
				extraction, context, collection, presentation, List.of(),
				List.of(new SourceContextSnapshot.Place("pc-1", 1, identity, details)));
	}

	private static SourceContextSnapshot shorthandRegionSnapshot(String caption) {
		SourceContextSnapshot base = onePlaceSnapshot();
		List<SourceContextSnapshot.Place> places = java.util.stream.IntStream.rangeClosed(1, 3)
				.mapToObj(index -> new SourceContextSnapshot.Place("pc-" + index, index,
						new SourceContextSnapshot.IdentityContext(
								sourceField(caption, "합성카페" + index), SourceContextField.absent(),
								SourceContextField.absent(),
								sourceField(caption, "대구 중구 테스트로" + index + "길 10"),
								SourceContextField.absent()), base.placeContexts().getFirst().placeContext()))
				.toList();
		return new SourceContextSnapshot(SourceContextSnapshot.SCHEMA_VERSION, base.extraction(),
				new SourceContextSnapshot.ContextExtraction(ContextExtractionStatus.SUCCEEDED,
						null, false, List.of(), new ContextExtractionCounts(3, 3, 0, 0)),
				new SourceContextSnapshot.Collection(sourceField(caption, "대구 삼덕동"),
						base.collectionContext().declaredPlaceCount(), base.collectionContext().multiPlaceIntent()),
				base.sourcePresentation(), List.of(), places);
	}

	private static SourceContextField sourceField(String caption, String value) {
		int start = caption.codePointCount(0, caption.indexOf(value));
		return new SourceContextField(value, new CaptionEvidenceRef(
				EvidenceChannel.CAPTION, start, start + value.codePointCount(0,value.length())), List.of());
	}

	private static String eightPlaceCaption() {
		return java.util.stream.IntStream.rangeClosed(1, 8)
				.mapToObj(index -> "카페" + index)
				.collect(java.util.stream.Collectors.joining("\n"));
	}

	private static SourceContextSnapshot eightPlaceSnapshot(String caption) {
		SourceContextSnapshot.Extraction extraction = new SourceContextSnapshot.Extraction(
				"gemini-3.5-flash-lite", "gemini-place-collection-context-v2",
				"caption-source-presentation-and-place-context-v2", "1".repeat(64),
				"2".repeat(64), "place-context-mapper-v2");
		SourceContextSnapshot.ContextExtraction context =
				new SourceContextSnapshot.ContextExtraction(
						ContextExtractionStatus.SUCCEEDED, null, false, List.of(),
						new ContextExtractionCounts(8, 8, 0, 0));
		SourceContextSnapshot.Collection collection = new SourceContextSnapshot.Collection(
				SourceContextField.absent(),
				new SourceContextSnapshot.IntegerField(null, null, List.of()),
				new SourceContextSnapshot.BooleanField(null, null, List.of()));
		SourceContextSnapshot.SourcePresentation presentation =
				new SourceContextSnapshot.SourcePresentation(
						SourceContextSnapshot.SourcePresentationStatus.NOT_STATED,
						new SourceContextSnapshot.Title(null, List.of()), List.of());
		List<SourceContextSnapshot.Place> places = java.util.stream.IntStream.rangeClosed(1, 8)
				.mapToObj(index -> {
					String name = "카페" + index;
					int start = caption.indexOf(name);
					SourceContextSnapshot.IdentityContext identity =
							new SourceContextSnapshot.IdentityContext(
									new SourceContextField(name,
											new CaptionEvidenceRef(
													EvidenceChannel.CAPTION,
													start, start + name.length()),
											List.of()),
									SourceContextField.absent(), SourceContextField.absent(),
									SourceContextField.absent(), SourceContextField.absent());
					SourceContextSnapshot.PlaceContextDetails details =
							new SourceContextSnapshot.PlaceContextDetails(
									SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE,
									null, List.of(), List.of(), List.of());
					return new SourceContextSnapshot.Place(
							"pc-" + index, index, identity, details);
				})
				.toList();
		return new SourceContextSnapshot(SourceContextSnapshot.SCHEMA_VERSION,
				extraction, context, collection, presentation, List.of(), places);
	}

	private record Fixture(
			PlaceCandidateResolutionService service,
			OpenCaptionAcquisitionUseCase captionAcquisition,
			CheckModelInferenceReadinessUseCase modelReadiness,
			SourceContextCache cache) {

		private PlaceCandidateResolutionResponseV3 resolve() {
			ResolvePlaceCandidatesV2Result result = this.service.resolveV2(
					new ResolvePlaceCandidatesCommand(
							"req-v3", "https://www.instagram.com/p/DemoPlace0X/",
							() -> false, Duration.ofSeconds(5)));
			return ((ResolvePlaceCandidatesV2Result.Resolved) result).response();
		}
	}

	private static final class RequestRecordingCoordinator
			implements ProviderConcurrencyCoordinator {

		private final List<AdmissionLease> requestAdmissions =
				new CopyOnWriteArrayList<>();
		private final List<AdmissionLease> kakaoAdmissions =
				new CopyOnWriteArrayList<>();

		private List<AdmissionLease> requestAdmissions() {
			return List.copyOf(this.requestAdmissions);
		}

		private List<AdmissionLease> kakaoAdmissions() {
			return List.copyOf(this.kakaoAdmissions);
		}

		@Override
		public AdmissionResult acquireRequest(RequestAdmissionCommand command) {
			AtomicBoolean active = new AtomicBoolean(true);
			AdmissionLease lease = new AdmissionLease() {
				@Override
				public com.pinpop.providerconcurrency.application.port.in.ProviderRoute route() {
					return command.route();
				}

				@Override
				public boolean isActive() {
					return active.get();
				}

				@Override
				public boolean isCancellationRequested() {
					return command.cancellation().isCancelled();
				}

				@Override
				public long deadlineNanos() {
					return command.deadlineNanos();
				}

				@Override
				public void close() {
					active.set(false);
				}
			};
			this.requestAdmissions.add(lease);
			return new AdmissionResult.Granted(lease);
		}

		@Override
		public StageAdmissionResult acquireStage(StageAdmissionCommand command) {
			return grant(command);
		}

		@Override
		public StageAdmissionResult tryAcquireStage(StageAdmissionCommand command) {
			if (command.stage() == ProviderStage.KAKAO) {
				this.kakaoAdmissions.add(command.requestLease());
			}
			return grant(command);
		}

		private static StageAdmissionResult grant(StageAdmissionCommand command) {
			AtomicBoolean active = new AtomicBoolean(true);
			return new StageAdmissionResult.Granted(new StageLease() {
				@Override
				public ProviderStage stage() {
					return command.stage();
				}

				@Override
				public boolean isActive() {
					return active.get();
				}

				@Override
				public void bindExecutionOwner() {
				}

				@Override
				public void recordDispatch(int callOrdinal) {
				}

				@Override
				public void complete(String outcome, String reason) {
				}

				@Override
				public void close() {
					active.set(false);
				}
			});
		}

		@Override
		public void recordStageBypass(StageBypassCommand command) {
			if (!command.requestLease().isActive()) {
				throw new IllegalStateException("test request lease is inactive");
			}
		}

		@Override
		public DispatcherWorkerLease registerDispatcherWorker() {
			return () -> { };
		}

		@Override
		public void recordCleanupTerminal(
				AdmissionLease requestLease, String outcome, String reason) {
		}

		@Override
		public void recordTaskSnapshot(
				com.pinpop.providerconcurrency.application.port.in.ProviderRoute route,
				long pending,
				long logicalLanes,
				long submitted,
				long live,
				long runnable) {
		}

		@Override
		public void recordRequestTaskSnapshot(
				AdmissionLease requestLease,
				long pending,
				long logicalLanes,
				long activeExecutions) {
		}

		@Override
		public void recordCancellationResidual(AdmissionLease requestLease) {
		}

		@Override
		public void recordCancellationRemoval(
				AdmissionLease requestLease,
				ProviderStage stage,
				AdmissionOutcome outcome) {
		}

		@Override
		public void close() {
		}
	}
}
