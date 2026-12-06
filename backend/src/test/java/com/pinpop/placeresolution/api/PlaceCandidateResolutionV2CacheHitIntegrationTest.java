package com.pinpop.placeresolution.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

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
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionResult;
import com.pinpop.extraction.application.port.in.PreviewContract;
import com.pinpop.extraction.application.port.in.Provenance;
import com.pinpop.extraction.application.port.in.ResolvedContentType;
import com.pinpop.extraction.application.port.in.SourceDocument;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.placeresolution.application.port.in.SourceContextCacheIdentityUseCase;
import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtraction;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionCounts;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.context.SourceContextDigests;
import com.pinpop.placeresolution.application.port.out.context.SourceContextField;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCache;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheRecord;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupDelivery;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult;
import com.pinpop.placeresolution.application.service.KakaoLookupDispatcher;
import com.pinpop.placeresolution.application.service.PlaceCandidateResolutionService;
import com.pinpop.placeresolution.application.service.PlaceResolutionRuntimePolicy;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofIssueResult;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofIssuer;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

class PlaceCandidateResolutionV2CacheHitIntegrationTest {

	@Test
	@SuppressWarnings("unchecked")
	void validatedCacheHitCrossesTheRealStageCoordinatorAndReturnsHttp200() throws Exception {
		String captionText = "카페";
		Caption caption = Caption.fromRawText(captionText);
		SourceContextSnapshot snapshot = onePlaceSnapshot();
		byte[] contractDigest = new byte[32];
		contractDigest[0] = 1;
		SourceContextDigests digests = new SourceContextDigests(
				new byte[32], contractDigest, new byte[32], "{}");
		SourceContextCacheRecord cached = new SourceContextCacheRecord(
				UUID.randomUUID(), snapshot, digests);
		AtomicInteger acquisitions = new AtomicInteger();
		AtomicInteger cleanups = new AtomicInteger();
		AtomicInteger modelCalls = new AtomicInteger();
		AtomicInteger extractionCalls = new AtomicInteger();
		AtomicInteger kakaoCalls = new AtomicInteger();

		ProviderConcurrencyCoordinator coordinator =
				new BoundedProviderConcurrencyCoordinator(
						ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		try (coordinator;
				KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(command -> {
					kakaoCalls.incrementAndGet();
					return new PlaceLookupResult.Delivered(
							new PlaceLookupDelivery(List.of(), false));
				}, coordinator)) {
			PlaceCandidateResolutionService service = new PlaceCandidateResolutionService(
					new PlaceResolutionRuntimePolicy(true, true, true, true, true),
					new NormalizeInstagramUrlService(), () -> {
						modelCalls.incrementAndGet();
						return new ModelInferenceReadiness.Ready(new ModelInferenceSession() { });
					}, command -> {
						acquisitions.incrementAndGet();
						completeStage(coordinator, command.admissionLease(), ProviderStage.APIFY,
								command.cancellation()::isCancelled, true);
						return new OpenCaptionAcquisitionResult.Open(
								captionSession(command, caption, cleanups));
					}, mock(CollectionContextExtraction.class), dispatcher, coordinator,
					mock(PlaceSaveProofIssuer.class), authorization(), () -> true, command -> {
						extractionCalls.incrementAndGet();
						throw new AssertionError("cache HIT must not call Gemini");
					}, ignored -> new SourceContextCacheIdentityUseCase.Identity(
							digests.sourceContentSha256(), digests.extractionContractSha256()),
					new SourceContextCache() {
						@Override
						public SourceContextCacheResult find(
								com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheKey key,
								String exactCaption,
								long remainingBudgetMillis) {
							assertThat(exactCaption).isEqualTo(captionText);
							return new SourceContextCacheResult.Found(
									cached, SourceContextCacheResult.Origin.HIT);
						}

						@Override
						public SourceContextCacheResult insertOrRead(
								com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheWrite write,
								long remainingBudgetMillis) {
							throw new AssertionError("cache HIT must not insert");
						}
					}, input -> new PlaceSaveProofIssueResult.Unavailable(
							PlaceSaveProofIssueResult.Reason.CAPABILITY_UNAVAILABLE));
			PlaceCandidateResolutionV2Controller controller =
					new PlaceCandidateResolutionV2Controller(service,
							PlaceResolutionRequestDecoderFixture.decoder(),
							new PlaceResolutionHttpRequestContextFactory());

			MockHttpServletRequest request = new MockHttpServletRequest(
					"POST", "/api/v2/place-candidate-resolutions");
			request.setContentType("application/json");
			request.setContent(("{\"url\":\"https://www.instagram.com/p/DemoPlace0X/\"}")
					.getBytes(StandardCharsets.UTF_8));
			ResponseEntity<byte[]> http = (ResponseEntity<byte[]>) controller.resolve(request)
					.getCallable().call();
			String body = new String(http.getBody(), StandardCharsets.UTF_8);

			assertThat(http.getStatusCode().value()).isEqualTo(200);
			assertThat(body).contains("\"origin\":\"SHARED_VALIDATED_CACHE\"")
					.doesNotContain("INTERNAL_ERROR", "UNEXPECTED_RUNTIME");
		}
		assertThat(acquisitions).hasValue(1);
		assertThat(cleanups).hasValue(1);
		assertThat(modelCalls).hasValue(0);
		assertThat(extractionCalls).hasValue(0);
		assertThat(kakaoCalls).hasValue(1);
	}

	private static AuthorizeDerivedPersistenceUseCase authorization() {
		return new AuthorizeDerivedPersistenceUseCase() {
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
	}

	private static CaptionAcquisitionSession captionSession(
			com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand command,
			Caption caption,
			AtomicInteger cleanups) {
		CaptionAcquisitionHandoff handoff = new CaptionAcquisitionHandoff(
				new InputDescriptor(PreviewContract.INPUT_PLATFORM,
						command.target().normalizedUrl(), command.target().inputRouteKind()),
				new AccessDescriptor(AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW,
						PreviewContract.ACCESS_POLICY_VERSION),
				new SourceDocument(command.target().normalizedUrl(), command.target().shortcode(),
						ResolvedContentType.POST, caption, Coverage.forCaption(caption),
						new Provenance("APIFY_ACTOR", "apify/instagram-scraper", "3.1.24",
								"3.1.24", "apify-instagram-caption-public-derived-cache-v1",
								"2026-09-10T00:00:00.000Z")),
				new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED, null, false, List.of()),
				new CleanupOutcome(CleanupStatus.SUCCEEDED, null, false, List.of()));
		AtomicBoolean closed = new AtomicBoolean();
		return new CaptionAcquisitionSession() {
			@Override
			public CaptionAcquisitionHandoff result() {
				return handoff;
			}

			@Override
			public void close() {
				if (closed.compareAndSet(false, true)) {
					cleanups.incrementAndGet();
				}
			}
		};
	}

	private static void completeStage(
			ProviderConcurrencyCoordinator coordinator,
			AdmissionLease admission,
			ProviderStage stage,
			com.pinpop.providerconcurrency.application.port.in.CancellationSignal cancellation,
			boolean apifyCleanup) {
		StageAdmissionResult result = coordinator.acquireStage(new StageAdmissionCommand(
				admission, stage, admission.deadlineNanos(), cancellation));
		assertThat(result).isInstanceOf(StageAdmissionResult.Granted.class);
		try (var lease = ((StageAdmissionResult.Granted) result).lease()) {
			lease.bindExecutionOwner();
			lease.recordDispatch(1);
			if (apifyCleanup) {
				coordinator.recordCleanupTerminal(
						admission, "SUCCEEDED", "PROVIDER_TERMINAL");
			}
			lease.complete("SUCCEEDED", "PROVIDER_TERMINAL");
		}
	}

	private static SourceContextSnapshot onePlaceSnapshot() {
		SourceContextSnapshot.Extraction extraction = new SourceContextSnapshot.Extraction(
				"gemini-3.5-flash-lite", "gemini-place-collection-context-v2",
				"caption-source-presentation-and-place-context-v2", "1".repeat(64),
				"2".repeat(64), "place-context-mapper-v2");
		SourceContextSnapshot.ContextExtraction context =
				new SourceContextSnapshot.ContextExtraction(
						ContextExtractionStatus.SUCCEEDED, null, false, List.of(),
						new ContextExtractionCounts(1, 1, 0, 0));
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
}
