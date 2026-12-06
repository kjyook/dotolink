package com.pinpop.placeresolution.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.pinpop.extraction.application.port.in.AccessDecision;
import com.pinpop.extraction.application.port.in.AccessDescriptor;
import com.pinpop.extraction.application.port.in.AcquisitionOutcome;
import com.pinpop.extraction.application.port.in.AcquisitionStatus;
import com.pinpop.extraction.application.port.in.Caption;
import com.pinpop.extraction.application.port.in.CaptionAcquisitionHandoff;
import com.pinpop.extraction.application.port.in.CaptionAcquisitionProfile;
import com.pinpop.extraction.application.port.in.CaptionAcquisitionSession;
import com.pinpop.extraction.application.port.in.CleanupOutcome;
import com.pinpop.extraction.application.port.in.CleanupStatus;
import com.pinpop.extraction.application.port.in.Coverage;
import com.pinpop.extraction.application.port.in.InputDescriptor;
import com.pinpop.extraction.application.port.in.InputRouteKind;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionPreflightResult;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionResult;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionUseCase;
import com.pinpop.extraction.application.port.in.PreviewContract;
import com.pinpop.extraction.application.port.in.Provenance;
import com.pinpop.extraction.application.port.in.ResolvedContentType;
import com.pinpop.extraction.application.port.in.SourceDocument;
import com.pinpop.extraction.application.port.in.SourcePreviewObservation;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CandidateRegionMatch;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceLookupStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.RegionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionReasonCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionWarningCode;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult;
import com.pinpop.placeresolution.application.port.out.context.CollectionContext;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtraction;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtractionResult;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionCounts;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionFailure;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionOutcome;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.ContextField;
import com.pinpop.placeresolution.application.port.out.context.Evidence;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.context.PlaceContext;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookup;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupDelivery;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupFailure;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceObservation;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofClaims;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofIssueResult;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofIssuer;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;

class PlaceCandidateResolutionServiceTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,false","true,false","false,true","true,true"})
    void originalV1EndpointKeepsItsOwnContractWhenV2FlightIsUnresolved(boolean enabled,boolean unresolved) {
        String caption="서울 카페A";
        var cleanup=new AtomicInteger();var inference=new AtomicInteger();var lookups=new AtomicInteger();
        var key=new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheKey(new byte[32],new byte[32]);
        var flights=org.mockito.Mockito.mock(com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.class);
        org.mockito.Mockito.when(flights.claim(org.mockito.ArgumentMatchers.eq(key),org.mockito.ArgumentMatchers.eq(false),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(unresolved?new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Follower(
                    new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Handle(key,java.util.UUID.randomUUID(),1))
                    :new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Bypass());
        var service=new PlaceCandidateResolutionService(new PlaceResolutionRuntimePolicy(true,true,true),new NormalizeInstagramUrlService(),
                PlaceCandidateResolutionServiceTest::readyModel,open(caption,cleanup),command->{inference.incrementAndGet();return success(caption,null,List.of(place(caption,1,"카페A","서울",null)));},
                dispatcher(command->{lookups.incrementAndGet();return delivered(observation("123","서울특별시 성동구 1"));}),
                com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
                input->new PlaceSaveProofIssueResult.Unavailable(PlaceSaveProofIssueResult.Reason.CAPABILITY_UNAVAILABLE),
                org.mockito.Mockito.mock(com.pinpop.extraction.application.port.in.AuthorizeDerivedPersistenceUseCase.class),()->true,
                org.mockito.Mockito.mock(com.pinpop.placeresolution.application.port.out.context.SourceContextExtraction.class),
                ignored->{throw new AssertionError("uncached V1 must not consult the distinct V2 cache identity");},
                org.mockito.Mockito.mock(com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCache.class),
                input->new PlaceSaveProofIssueResult.Unavailable(PlaceSaveProofIssueResult.Reason.CAPABILITY_UNAVAILABLE)).withCacheFlights(flights,enabled,20_000);
        var result=(ResolvePlaceCandidatesResult.Resolved)service.resolve(new ResolvePlaceCandidatesCommand("v1-flight-guard",URL,()->false,Duration.ofSeconds(120)));
        assertThat(cleanup).hasValue(1);
        assertThat(result.response().places()).hasSize(1);
        assertThat(inference).hasValue(1);assertThat(lookups).hasValue(1);
        org.mockito.Mockito.verifyNoInteractions(flights);
    }

	@Test
	void progressObserverSurvivesLegacyCommandRecreationAndPrecedesEachProviderBoundary() {
		var events = new java.util.concurrent.CopyOnWriteArrayList<String>();
		String caption = "서울 카페A";
		var delegate = open(caption, new AtomicInteger());
		var service = service(new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel, command -> {
					assertThat(events.getLast()).isEqualTo("COLLECTING_SOURCE"); events.add("source"); return delegate.open(command);
				}, command -> {
					assertThat(events.getLast()).isEqualTo("ORGANIZING_PLACES"); events.add("context");
					return success(caption, null, List.of(place(caption, 1, "카페A", "서울", null)));
				}, command -> {
					assertThat(events.getLast()).isEqualTo("CHECKING_LOCATIONS"); events.add("lookup");
					return delivered(observation("123", "서울특별시 성동구 1"));
				});
		service.resolve(new ResolvePlaceCandidatesCommand("progress", URL, () -> false, Duration.ofSeconds(120), stage -> events.add(stage.name())));
		assertThat(events).containsExactly("COLLECTING_SOURCE", "source", "ORGANIZING_PLACES", "context", "CHECKING_LOCATIONS", "lookup");
	}

	@Test
	void progressObservationConsumesTheOriginalDeadlineWithoutStartingTheProvider() {
		AtomicLong clock = new AtomicLong();
		var service = new PlaceCandidateResolutionService(new PlaceResolutionRuntimePolicy(true, true, true),
				new NormalizeInstagramUrlService(), PlaceCandidateResolutionServiceTest::readyModel,
				command -> { throw new AssertionError("observation used the deadline"); },
				command -> { throw new AssertionError("context must not start"); },
				dispatcher(command -> { throw new AssertionError("lookup must not start"); }, clock::get),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(), clock::get);
		var stages = new ArrayList<String>();
		var result = (ResolvePlaceCandidatesResult.Resolved) service.resolve(new ResolvePlaceCandidatesCommand(
				"progress-budget", URL, () -> false, Duration.ofSeconds(120), stage -> {
					stages.add(stage.name()); clock.set(TimeUnit.SECONDS.toNanos(121));
				}));
		assertThat(result.response().status()).isEqualTo(ResolutionStatus.TIMED_OUT);
		assertThat(stages).containsExactly("COLLECTING_SOURCE");
	}

	private static final String URL = "https://www.instagram.com/p/Abcde12345/";
	private static final String SOURCE_PREVIEW_URL =
			"https://scontent.cdninstagram.com/v/pinpop/source.jpg?fixture=service";
	private static final String SAVE_PROOF =
			"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA";

	private final List<ExecutorService> executors = new ArrayList<>();
	private final List<KakaoLookupDispatcher> dispatchers = new ArrayList<>();

	@AfterEach
	void stopExecutors() throws InterruptedException {
		for (KakaoLookupDispatcher dispatcher : this.dispatchers) {
			dispatcher.close();
		}
		for (ExecutorService executor : this.executors) {
			executor.shutdownNow();
			executor.awaitTermination(5, TimeUnit.SECONDS);
		}
	}

	@Test
	void invalidInputAndEachLocalPreflightShortCircuitBeforeAcquisition() {
		AtomicInteger modelChecks = new AtomicInteger();
		AtomicInteger acquisitions = new AtomicInteger();
		OpenCaptionAcquisitionUseCase acquisition = command -> {
			acquisitions.incrementAndGet();
			throw new AssertionError("acquisition must not run");
		};
		var readiness = (com.pinpop.modelinference.application.port.in
				.CheckModelInferenceReadinessUseCase) () -> {
			modelChecks.incrementAndGet();
			return readyModel();
		};

		var featureOff = service(
				new PlaceResolutionRuntimePolicy(false, true, true),
				readiness, acquisition, command -> {
					throw new AssertionError();
				}, command -> {
					throw new AssertionError();
				});
		assertThat(resolve(featureOff, URL).status()).isEqualTo(ResolutionStatus.DISABLED);
		assertThat(modelChecks).hasValue(0);

		var modelOff = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				() -> new ModelInferenceReadiness.NotReady(
						ModelInferenceReadiness.NotReady.Reason.DISABLED),
				acquisition, command -> {
					throw new AssertionError();
				}, command -> {
					throw new AssertionError();
				});
		var modelOffResponse = resolve(modelOff, URL);
		assertThat(modelOffResponse.status()).isEqualTo(ResolutionStatus.DISABLED);
		assertThat(modelOffResponse.reasonCode()).isEqualTo(ResolutionReasonCode.PROVIDER_DISABLED);

		var kakaoOff = service(
				new PlaceResolutionRuntimePolicy(true, false, false),
				readiness, acquisition, command -> {
					throw new AssertionError();
				}, command -> {
					throw new AssertionError();
				});
		assertThat(resolve(kakaoOff, URL).reasonCode())
				.isEqualTo(ResolutionReasonCode.PROVIDER_DISABLED);
		assertThat(modelChecks).hasValue(1);
		assertThat(acquisitions).hasValue(0);

		ResolvePlaceCandidatesResult invalid = featureOff.resolve(
				new ResolvePlaceCandidatesCommand("req-invalid", "javascript:bad", () -> false));
		assertThat(invalid).isInstanceOf(ResolvePlaceCandidatesResult.Rejected.class);
		assertThat(modelChecks).hasValue(1);
	}

	@Test
	void v2AcquisitionPreviewAndExactProviderSnapshotAreSealedOnce() {
		String caption = "카페A";
		AtomicReference<CaptionAcquisitionProfile> profile = new AtomicReference<>();
		AtomicReference<AdmissionLease> admission = new AtomicReference<>();
		AtomicInteger closeCount = new AtomicInteger();
		AtomicInteger lookupCalls = new AtomicInteger();
		AtomicInteger issueCalls = new AtomicInteger();
		AtomicReference<PlaceSaveProofClaims.Input> sealed = new AtomicReference<>();
		OpenCaptionAcquisitionUseCase acquisition = command -> {
			profile.set(command.profile());
			admission.set(command.admissionLease());
			CaptionAcquisitionHandoff handoff = successfulHandoff(
					command,
					caption,
					new CleanupOutcome(CleanupStatus.SUCCEEDED, null, false, List.of()),
					new SourcePreviewObservation(
							SOURCE_PREVIEW_URL, "2026-08-09T00:00:00.000Z"));
			return new OpenCaptionAcquisitionResult.Open(session(handoff, closeCount));
		};
		PlaceLookup lookup = command -> {
			lookupCalls.incrementAndGet();
			return delivered(observation("123", "서울특별시 마포구 1"));
		};
		PlaceSaveProofIssuer issuer = input -> {
			assertThat(lookupCalls).hasValue(1);
			assertThat(closeCount).hasValue(0);
			assertThat(admission.get().isActive()).isTrue();
			issueCalls.incrementAndGet();
			sealed.set(input);
			return new PlaceSaveProofIssueResult.Issued(SAVE_PROOF);
		};
		var service = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				acquisition,
				ignored -> success(
						caption, null, List.of(place(caption, 1, "카페A", null, null))),
				lookup,
				issuer);

		var response = resolve(service, URL);

		assertThat(profile).hasValue(CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2);
		assertThat(response.document().previewImageUrl()).isEqualTo(SOURCE_PREVIEW_URL);
		assertThat(response.saveProof()).isEqualTo(SAVE_PROOF);
		assertThat(response.warningCodes())
				.containsExactly(ResolutionWarningCode.SOME_CANDIDATES_UNVERIFIED);
		assertThat(issueCalls).hasValue(1);
		assertThat(closeCount).hasValue(1);
		assertThat(admission.get().isActive()).isFalse();

		PlaceSaveProofClaims.Input input = sealed.get();
		assertThat(input.requestId()).isEqualTo("req-pp78");
		assertThat(input.source().normalizedUrl()).isEqualTo(URL);
		assertThat(input.source().platform()).isEqualTo("INSTAGRAM");
		assertThat(input.source().resolvedContentType()).isEqualTo("POST");
		assertThat(input.source().previewObservation().url()).isEqualTo(SOURCE_PREVIEW_URL);
		assertThat(input.source().previewObservation().observedAt()).isEqualTo(1_786_233_600L);
		assertThat(input.source().previewObservation().retentionClass())
				.isEqualTo("PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");
		assertThat(input.candidates()).hasSize(1);
		assertThat(input.candidates().getFirst().placeContextId()).isEqualTo("pc-1");
		assertThat(input.candidates().getFirst().captionPlaceName()).isEqualTo("카페A");
		assertThat(input.candidates().getFirst().candidateId()).isEqualTo("kc-1-1");
		assertThat(input.candidates().getFirst().providerPlaceId()).isEqualTo("123");
		assertThat(input.candidates().getFirst().providerRank()).isEqualTo(1);
	}

	@Test
	void providerPreviewOutsideThePublicPerimeterDegradesToNull() {
		String caption = "카페A";
		OpenCaptionAcquisitionUseCase acquisition = command -> {
			CaptionAcquisitionHandoff handoff = successfulHandoff(
					command,
					caption,
					new CleanupOutcome(CleanupStatus.SUCCEEDED, null, false, List.of()),
					new SourcePreviewObservation(
							"https://edge.fbcdn.net:0443/v/source.jpg",
							"2026-08-09T00:00:00.000Z"));
			return new OpenCaptionAcquisitionResult.Open(session(handoff, new AtomicInteger()));
		};
		var service = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				acquisition,
				ignored -> success(caption, null, List.of()),
				command -> {
					throw new AssertionError("no lookup expected");
				});

		var response = resolve(service, URL);

		assertThat(response.status()).isEqualTo(ResolutionStatus.NO_CANDIDATE);
		assertThat(response.document().previewImageUrl()).isNull();
		assertThat(response.saveProof()).isNull();
		assertThat(response.warningCodes()).isEmpty();
	}

	@Test
	void unavailableProofIsExactLastAndIneligibleResponsesDoNotCallIssuer() {
		String caption = "카페A";
		AtomicInteger issueCalls = new AtomicInteger();
		AtomicReference<PlaceSaveProofIssueResult.Reason> unavailableReason =
				new AtomicReference<>(PlaceSaveProofIssueResult.Reason.CAPABILITY_UNAVAILABLE);
		PlaceSaveProofIssuer unavailable = input -> {
			issueCalls.incrementAndGet();
			return new PlaceSaveProofIssueResult.Unavailable(unavailableReason.get());
		};
		var eligible = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()),
				ignored -> success(
						caption, null, List.of(place(caption, 1, "카페A", null, null))),
				command -> delivered(observation("123", "서울특별시 마포구 1")),
				unavailable);

		for (PlaceSaveProofIssueResult.Reason reason : PlaceSaveProofIssueResult.Reason.values()) {
			unavailableReason.set(reason);
			var eligibleResponse = resolve(eligible, URL);
			assertThat(eligibleResponse.status()).isEqualTo(ResolutionStatus.READY);
			assertThat(eligibleResponse.reasonCode()).isNull();
			assertThat(eligibleResponse.retryable()).isFalse();
			assertThat(eligibleResponse.places()).hasSize(1);
			assertThat(eligibleResponse.saveProof()).isNull();
			assertThat(eligibleResponse.warningCodes().getLast())
					.isEqualTo(ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
		}
		assertThat(issueCalls).hasValue(3);

		var ineligible = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()),
				ignored -> success(
						caption, null, List.of(place(caption, 1, "카페A", null, null))),
				command -> new PlaceLookupResult.Delivered(
						new PlaceLookupDelivery(List.of(), false)),
				unavailable);

		var ineligibleResponse = resolve(ineligible, URL);
		assertThat(issueCalls).hasValue(3);
		assertThat(ineligibleResponse.saveProof()).isNull();
		assertThat(ineligibleResponse.warningCodes())
				.doesNotContain(ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
	}

	@Test
	void invalidProofIssuerInvariantIsNotHiddenAsAnUnavailableWarning() {
		String caption = "카페A";
		var service = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()),
				ignored -> success(
						caption, null, List.of(place(caption, 1, "카페A", null, null))),
				command -> delivered(observation("123", "서울특별시 마포구 1")),
				input -> null);

		assertThatThrownBy(() -> resolve(service, URL))
				.isInstanceOf(NullPointerException.class)
				.hasMessage("proof issuer result");
	}

	@Test
	void captionProviderPreflightRejectsBeforeRequestAdmission() {
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.CURRENT_GLOBAL_FAIL_FAST, ignored -> { });
		var occupied = ((AdmissionResult.Granted) coordinator.acquireRequest(
				new RequestAdmissionCommand(
						ProviderRoute.PLACE_RESOLUTION,
						System.nanoTime() + Duration.ofSeconds(5).toNanos(),
						() -> false))).lease();
		OpenCaptionAcquisitionUseCase acquisition = new OpenCaptionAcquisitionUseCase() {
			@Override
			public OpenCaptionAcquisitionPreflightResult preflight(
					com.pinpop.extraction.application.port.in.NormalizedInstagramUrl target) {
				return new OpenCaptionAcquisitionPreflightResult.Rejected(
						new AcquisitionOutcome(
								AcquisitionStatus.DISABLED,
								"PROVIDER_CONFIGURATION_INVALID", false, List.of()),
						new CleanupOutcome(
								CleanupStatus.NOT_APPLICABLE, null, false, List.of()));
			}

			@Override
			public OpenCaptionAcquisitionResult open(OpenCaptionAcquisitionCommand command) {
				throw new AssertionError("caption acquisition must not start");
			}
		};
		KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
				command -> { throw new AssertionError("Kakao must not start"); }, coordinator);
		this.dispatchers.add(dispatcher);
		var service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true),
				new NormalizeInstagramUrlService(),
				PlaceCandidateResolutionServiceTest::readyModel,
				acquisition,
				command -> { throw new AssertionError("Gemini must not start"); },
				dispatcher,
				coordinator);

		var response = resolve(service, URL);

		assertThat(response.status()).isEqualTo(ResolutionStatus.DISABLED);
		assertThat(response.reasonCode()).isEqualTo(
				ResolutionReasonCode.PROVIDER_CONFIGURATION_INVALID);
		occupied.close();
		dispatcher.close();
		coordinator.close();
	}

	@Test
	void canonicalRawAndMissingPlacesAreEachLookedUpOnceAndUnparseableHintIsCarryOnly() {
		String caption = "서울 카페A 마포구 백범로 12 성수 카페B 카페C";
		List<PlaceContext> places = List.of(
				place(caption, 1, "카페A", "서울", "마포구 백범로 12"),
				place(caption, 2, "카페B", "성수", null),
				place(caption, 3, "카페C", null, null));
		CollectionContextExtractionResult contexts = success(caption, null, places);
		AtomicInteger closeCount = new AtomicInteger();
		List<String> queries = Collections.synchronizedList(new ArrayList<>());
		AtomicInteger providerId = new AtomicInteger(100);
		PlaceLookup lookup = command -> {
			queries.add(command.query());
			return delivered(observation(
					String.valueOf(providerId.incrementAndGet()),
					"서울특별시 성동구 성수동1가 1"));
		};
		var service = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, closeCount), ignored -> contexts, lookup);

		var response = resolve(service, URL);

		assertThat(response.status()).isEqualTo(ResolutionStatus.READY);
		assertThat(response.places()).extracting(place -> place.regionStatus())
				.containsExactly(RegionStatus.CANONICAL, RegionStatus.RAW, RegionStatus.MISSING);
		assertThat(response.places()).extracting(place ->
				place.lookup().candidates().getFirst().regionMatch())
				.containsExactly(
						CandidateRegionMatch.VERIFIED,
						CandidateRegionMatch.UNVERIFIED,
						CandidateRegionMatch.NOT_CONSTRAINED);
		assertThat(queries).containsExactlyInAnyOrder("서울 카페A", "성수 카페B", "카페C");
		assertThat(queries).noneMatch(query -> query.contains("백범로"));
		assertThat(response.places().get(1).lookup().rejectionReasonCounts().total()).isZero();
		assertThat(response.places().get(2).lookup().rejectionReasonCounts().total()).isZero();
		assertThat(response.places().getFirst().addressHint().value())
				.isEqualTo("마포구 백범로 12");
		assertThat(response.warningCodes())
				.containsExactly(
						ResolutionWarningCode.SOME_CANDIDATES_UNVERIFIED,
						ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
		assertThat(closeCount).hasValue(1);
	}

	@Test
	void threeShorthandRegionPlacesKeepOneCandidateEachWithoutChangingQueriesOrEvidence() {
		String region = "대구 삼덕동";
		List<String> names = List.of("합성카페A", "합성카페B", "합성카페C");
		List<String> roads = List.of("대구 중구 테스트로10길 11",
				"대구 중구 테스트로20길 22", "대구 중구 테스트길 33-1");
		String caption = region + "\n" + names.get(0) + " " + roads.get(0)
				+ "\n" + names.get(1) + " " + roads.get(1)
				+ "\n" + names.get(2) + " " + roads.get(2);
		List<PlaceContext> places = java.util.stream.IntStream.range(0, 3)
				.mapToObj(index -> place(caption, index + 1, names.get(index),
						index == 0 ? region : null, roads.get(index))).toList();
		CollectionContextExtractionResult base = success(caption, null, places);
		var contexts = new CollectionContextExtractionResult(base.outcome(),
				CollectionContext.of(field(caption, region), CollectionContext.DeclaredCount.absent()),
				places, base.counts());
		List<String> queries = Collections.synchronizedList(new ArrayList<>());
		PlaceLookup lookup = command -> {
			queries.add(command.query());
			int index = names.indexOf(command.query().substring(region.length() + 1));
			String id = String.valueOf(910 + index);
			return delivered(new PlaceObservation("KAKAO", id, names.get(index),
					null, null, null, null, "대구 중구 삼덕동" + (index + 1) + "가 10",
					roads.get(index), BigDecimal.valueOf(128.6), BigDecimal.valueOf(35.8),
					URI.create("https://place.map.kakao.com/" + id), 1));
		};
		var response = resolve(service(new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()), ignored -> contexts, lookup), URL);

		assertThat(queries).containsExactlyInAnyOrderElementsOf(
				names.stream().map(name -> region + " " + name).toList());
		assertThat(response.places()).hasSize(3).allSatisfy(place -> {
			assertThat(place.effectiveRegion().displayText()).isEqualTo(region);
			assertThat(place.effectiveRegion().lowerLevelTokens()).containsExactly("삼덕동");
			assertThat(place.lookup().observedCount()).isEqualTo(1);
			assertThat(place.lookup().retainedCount()).isEqualTo(1);
			assertThat(place.lookup().rejectedCount()).isZero();
			assertThat(place.lookup().rejectionReasonCounts().total()).isZero();
			assertThat(place.lookup().requiresSelection()).isTrue();
			assertThat(place.lookup().candidates().getFirst().regionMatch())
					.isEqualTo(CandidateRegionMatch.VERIFIED);
		});
		assertThat(response.places()).extracting(place -> place.addressHint().value())
				.containsExactlyElementsOf(roads);
		assertThat(response.places()).extracting(place -> place.effectiveRegion().source().name())
				.containsExactly("PLACE", "COLLECTION", "COLLECTION");
	}

	@Test
	void canonicalCandidateIsVetoedByAnEvidenceBackedAddressHintInAnotherDistrict() {
		String caption = "대구 삼덕동 합성카페 대구 수성구 테스트로 10";
		AtomicInteger calls = new AtomicInteger();
		var response = resolve(service(new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()), ignored -> success(caption, null,
						List.of(place(caption, 1, "합성카페", "대구 삼덕동", "대구 수성구 테스트로 10"))),
				command -> {
					calls.incrementAndGet();
					assertThat(command.query()).isEqualTo("대구 삼덕동 합성카페");
					return delivered(observation("919", "대구 중구 삼덕동1가 10"));
				}), URL);
		assertThat(calls).hasValue(1);
		var lookup = response.places().getFirst().lookup();
		assertThat(lookup.observedCount()).isEqualTo(1);
		assertThat(lookup.retainedCount()).isZero();
		assertThat(lookup.rejectionReasonCounts().regionMismatch()).isEqualTo(1);
	}

	@Test
	void canonicalOffRegionDocumentsAreRejectedButRawAndMissingNeverRegionFilter() {
		String caption = "서울 카페A 성수 카페B 카페C";
		List<PlaceContext> places = List.of(
				place(caption, 1, "카페A", "서울", null),
				place(caption, 2, "카페B", "성수", null),
				place(caption, 3, "카페C", null, null));
		AtomicInteger calls = new AtomicInteger();
		PlaceLookup lookup = command -> delivered(observation(
				String.valueOf(800 + calls.incrementAndGet()), "부산광역시 해운대구 1"));
		var service = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()),
				ignored -> success(caption, null, places),
				lookup);

		var response = resolve(service, URL);

		assertThat(calls).hasValue(3);
		assertThat(response.places().getFirst().lookup().reasonCode())
				.isEqualTo(com.pinpop.placeresolution.application.port.in
						.PlaceCandidateResolutionResponse.PlaceLookupReasonCode.NO_REGION_MATCH);
		assertThat(response.places().getFirst().lookup().rejectionReasonCounts().regionMismatch())
				.isEqualTo(1);
		assertThat(response.places().get(1).lookup().retainedCount()).isEqualTo(1);
		assertThat(response.places().get(2).lookup().retainedCount()).isEqualTo(1);
		assertThat(response.places().subList(1, 3)).allSatisfy(place -> {
			assertThat(place.lookup().rejectionReasonCounts().regionAddressConflict()).isZero();
			assertThat(place.lookup().rejectionReasonCounts().regionMismatch()).isZero();
			assertThat(place.lookup().rejectionReasonCounts().regionUnverifiable()).isZero();
		});
	}

	@Test
	void declaredShortfallPrecedesCandidateSuccessAndOnlyExtractedPlacesAreLookedUp() {
		String caption = "8곳 서울 카페A";
		var contexts = success(caption, 8, List.of(place(caption, 1, "카페A", "서울", null)));
		AtomicInteger calls = new AtomicInteger();
		var service = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()),
				ignored -> contexts,
				command -> {
					calls.incrementAndGet();
					return delivered(observation("201", "서울특별시 마포구 합정동 1"));
				});

		var response = resolve(service, URL);

		assertThat(response.status()).isEqualTo(ResolutionStatus.PARTIAL);
		assertThat(response.reasonCode()).isEqualTo(ResolutionReasonCode.DECLARED_COUNT_SHORTFALL);
		assertThat(response.places().getFirst().lookup().retainedCount()).isEqualTo(1);
		assertThat(calls).hasValue(1);
	}

	@Test
	void declaredCollectionCompletenessCoversEightOfZeroEightOfFiveAndCountConflict() {
		String emptyCaption = "8곳";
		CollectionContext declaredEight = CollectionContext.of(
				ContextField.absent(),
				new CollectionContext.DeclaredCount(
						8, evidence(emptyCaption, "8곳"), List.of()));
		CollectionContextExtractionResult eightOfZero = new CollectionContextExtractionResult(
				new ContextExtractionOutcome(
						ContextExtractionStatus.NO_CANDIDATE,
						"NO_SUPPORTED_PLACE", false, List.of()),
				declaredEight,
				List.of(),
				new ContextExtractionCounts(0, 0, 0, 0));
		var zeroService = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(emptyCaption, new AtomicInteger()),
				ignored -> eightOfZero,
				command -> {
					throw new AssertionError("zero extracted places must not call Kakao");
				});
		var zero = resolve(zeroService, URL);
		assertThat(zero.status()).isEqualTo(ResolutionStatus.SOURCE_INCOMPLETE);
		assertThat(zero.reasonCode()).isEqualTo(ResolutionReasonCode.PLACE_NAMES_MISSING);

		StringBuilder captionBuilder = new StringBuilder("8곳 ");
		List<PlaceContext> fivePlaces = new ArrayList<>();
		for (int index = 1; index <= 5; index++) {
			captionBuilder.append("카페").append(index).append(' ');
		}
		String fiveCaption = captionBuilder.toString();
		for (int index = 1; index <= 5; index++) {
			fivePlaces.add(place(fiveCaption, index, "카페" + index, null, null));
		}
		AtomicInteger fiveCalls = new AtomicInteger();
		var fiveService = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(fiveCaption, new AtomicInteger()),
				ignored -> success(fiveCaption, 8, fivePlaces),
				command -> delivered(observation(
						String.valueOf(900 + fiveCalls.incrementAndGet()), "서울특별시 중구 1")),
				2);
		var five = resolve(fiveService, URL);
		assertThat(five.status()).isEqualTo(ResolutionStatus.PARTIAL);
		assertThat(five.reasonCode()).isEqualTo(ResolutionReasonCode.DECLARED_COUNT_SHORTFALL);
		assertThat(fiveCalls).hasValue(5);

		String conflictCaption = "1곳 카페A 카페B";
		List<PlaceContext> twoPlaces = List.of(
				place(conflictCaption, 1, "카페A", null, null),
				place(conflictCaption, 2, "카페B", null, null));
		var conflictService = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(conflictCaption, new AtomicInteger()),
				ignored -> success(conflictCaption, 1, twoPlaces),
				command -> new PlaceLookupResult.Delivered(
						new PlaceLookupDelivery(List.of(), false)));
		var conflict = resolve(conflictService, URL);
		assertThat(conflict.status()).isEqualTo(ResolutionStatus.PARTIAL);
		assertThat(conflict.reasonCode()).isEqualTo(ResolutionReasonCode.DECLARED_COUNT_CONFLICT);
	}

	@Test
	void anOversizedQuerySkipsOnlyThatPlaceAndAllOversizedQueriesSkipKakaoEntirely() {
		String name = "가".repeat(171);
		String caption = name;
		var contexts = success(caption, null, List.of(place(caption, 1, name, null, null)));
		AtomicInteger calls = new AtomicInteger();
		var service = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()),
				ignored -> contexts,
				command -> {
					calls.incrementAndGet();
					throw new AssertionError("oversized query must not reach the adapter");
				});

		var response = resolve(service, URL);

		assertThat(response.status()).isEqualTo(ResolutionStatus.SOURCE_INCOMPLETE);
		assertThat(response.reasonCode()).isEqualTo(ResolutionReasonCode.QUERY_TOO_LONG);
		assertThat(response.places().getFirst().lookup().status())
				.isEqualTo(PlaceLookupStatus.SOURCE_INCOMPLETE);
		assertThat(calls).hasValue(0);

		String declaredCaption = "2곳 " + name;
		var declaredResponse = resolve(service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(declaredCaption, new AtomicInteger()),
				ignored -> success(declaredCaption, 2, List.of(
						place(declaredCaption, 1, name, null, null))),
				command -> { throw new AssertionError("all oversized queries must skip Kakao"); }), URL);
		assertThat(declaredResponse.status()).isEqualTo(ResolutionStatus.SOURCE_INCOMPLETE);
		assertThat(declaredResponse.reasonCode()).isEqualTo(ResolutionReasonCode.QUERY_TOO_LONG);
	}

	@Test
	void tenLookupsRespectTheHardCallAndConcurrencyCaps() {
		StringBuilder captionBuilder = new StringBuilder("10곳 ");
		List<PlaceContext> places = new ArrayList<>();
		for (int index = 1; index <= 10; index++) {
			captionBuilder.append("카페").append(index).append(' ');
		}
		String caption = captionBuilder.toString();
		for (int index = 1; index <= 10; index++) {
			places.add(place(caption, index, "카페" + index, null, null));
		}
		var contexts = success(caption, 10, places);
		AtomicInteger active = new AtomicInteger();
		AtomicInteger maximum = new AtomicInteger();
		AtomicInteger calls = new AtomicInteger();
		PlaceLookup lookup = command -> {
			int current = active.incrementAndGet();
			maximum.accumulateAndGet(current, Math::max);
			int id = calls.incrementAndGet();
			try {
				Thread.sleep(20);
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
			}
			finally {
				active.decrementAndGet();
			}
			return delivered(observation(String.valueOf(300 + id), "서울특별시 성동구 1"));
		};
		var service = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()), ignored -> contexts, lookup, 10);

		var response = resolve(service, URL);

		assertThat(response.status()).isEqualTo(ResolutionStatus.READY);
		assertThat(calls).hasValue(10);
		assertThat(maximum.get()).isBetween(1, 2);
		assertThat(response.warningCodes())
				.containsExactly(
						ResolutionWarningCode.PLACE_CONTEXT_LIMIT_REACHED,
						ResolutionWarningCode.SOME_CANDIDATES_UNVERIFIED,
						ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
	}

	@Test
	void overallDeadlineAfterContextPreservesContextAndClosesTheAcquisitionSession() {
		String caption = "서울 카페A";
		AtomicLong clock = new AtomicLong();
		AtomicInteger closeCount = new AtomicInteger();
		var contexts = success(caption, null, List.of(place(caption, 1, "카페A", "서울", null)));
		CollectionContextExtraction extraction = command -> {
			clock.set(TimeUnit.SECONDS.toNanos(121));
			return contexts;
		};
		ExecutorService executor = executor(2);
		var service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true),
				new NormalizeInstagramUrlService(),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, closeCount),
				extraction,
				dispatcher(command -> {
					throw new AssertionError("deadline must prevent Kakao dispatch");
				}, clock::get),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				clock::get);

		var response = resolve(service, URL);

		assertThat(response.status()).isEqualTo(ResolutionStatus.TIMED_OUT);
		assertThat(response.reasonCode()).isEqualTo(ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED);
		assertThat(response.collectionContext()).isNotNull();
		assertThat(response.places()).hasSize(1);
		assertThat(response.places().getFirst().lookup().status())
				.isEqualTo(PlaceLookupStatus.NOT_STARTED);
		assertThat(closeCount).hasValue(1);
	}

	@Test
	void overallDeadlineIsRecheckedBetweenModelReadinessAndAcquisition() {
		AtomicLong clock = new AtomicLong();
		AtomicInteger acquisitions = new AtomicInteger();
		ExecutorService executor = executor(1);
		var service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true),
				new NormalizeInstagramUrlService(),
				() -> {
					clock.set(TimeUnit.SECONDS.toNanos(121));
					return readyModel();
				},
				command -> {
					acquisitions.incrementAndGet();
					throw new AssertionError("expired request must not start acquisition");
				},
				command -> {
					throw new AssertionError("expired request must not start context extraction");
				},
				dispatcher(command -> {
					throw new AssertionError("expired request must not start lookup");
				}, clock::get),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				clock::get);

		var response = resolve(service, URL);

		assertThat(response.status()).isEqualTo(ResolutionStatus.TIMED_OUT);
		assertThat(response.reasonCode()).isEqualTo(ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED);
		assertThat(response.acquisition().status())
				.isEqualTo(com.pinpop.placeresolution.application.port.in
						.PlaceCandidateResolutionResponse.AcquisitionStatus.NOT_STARTED);
		assertThat(acquisitions).hasValue(0);
	}

	@Test
	void httpBodyTimeIsSubtractedFromTheApplicationOverallDeadline() {
		AtomicLong clock = new AtomicLong();
		AtomicInteger acquisitions = new AtomicInteger();
		ExecutorService executor = executor(1);
		var service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true),
				new NormalizeInstagramUrlService(),
				() -> {
					clock.set(TimeUnit.SECONDS.toNanos(115));
					return readyModel();
				},
				command -> {
					acquisitions.incrementAndGet();
					throw new AssertionError("the carried request budget must expire first");
				},
				command -> {
					throw new AssertionError("expired request must not start context extraction");
				},
				dispatcher(command -> {
					throw new AssertionError("expired request must not start lookup");
				}, clock::get),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				clock::get);

		ResolvePlaceCandidatesResult result = service.resolve(
				new ResolvePlaceCandidatesCommand(
						"req-http-budget",
						URL,
						() -> false,
						Duration.ofSeconds(114)));
		var response = ((ResolvePlaceCandidatesResult.Resolved) result).response();

		assertThat(response.status()).isEqualTo(ResolutionStatus.TIMED_OUT);
		assertThat(response.reasonCode()).isEqualTo(
				ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED);
		assertThat(acquisitions).hasValue(0);
		assertThat(new ResolvePlaceCandidatesCommand("req-default-budget", URL, () -> false)
				.requestBudget()).isEqualTo(Duration.ofSeconds(120));
	}

	@Test
	void preDecisionTerminalSurvivesLateServiceWakeup() {
		String caption = "카페A";
		AtomicLong clock = new AtomicLong();
		AtomicInteger calls = new AtomicInteger();
		PlaceLookup lookup = command -> {
			calls.incrementAndGet();
			clock.set(TimeUnit.SECONDS.toNanos(24));
			return delivered(observation("961", "서울특별시 중구 1"));
		};
		KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
				lookup,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				clock::get,
				new KakaoLookupDispatcher.TaskLifecycleObserver() {
					@Override
					public void started() {
					}

					@Override
					public void terminal() {
					}

					@Override
					public void laneReleased(
							com.pinpop.providerconcurrency.application.port.in.AdmissionLease admission,
							int ordinal) {
						clock.set(TimeUnit.SECONDS.toNanos(26));
					}
				});
		this.dispatchers.add(dispatcher);
		var service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true),
				new NormalizeInstagramUrlService(),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()),
				ignored -> success(caption, null, List.of(
						place(caption, 1, "카페A", null, null))),
				dispatcher,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				clock::get);

		var response = resolve(service, URL);

		assertThat(response.status()).isEqualTo(ResolutionStatus.READY);
		assertThat(response.places().getFirst().lookup().retainedCount()).isEqualTo(1);
		assertThat(calls).hasValue(1);
	}

	@Test
	void exactAndLateDecisionTerminalsAreRejectedFromCandidates() {
		for (long terminalMillis : List.of(25_000L, 25_001L)) {
			String caption = "카페A";
			AtomicLong clock = new AtomicLong();
			AtomicInteger calls = new AtomicInteger();
			PlaceLookup lookup = command -> {
				calls.incrementAndGet();
				clock.set(TimeUnit.MILLISECONDS.toNanos(terminalMillis));
				return delivered(observation("971", "서울특별시 중구 1"));
			};
			var service = new PlaceCandidateResolutionService(
					new PlaceResolutionRuntimePolicy(true, true, true),
					new NormalizeInstagramUrlService(),
					PlaceCandidateResolutionServiceTest::readyModel,
					open(caption, new AtomicInteger()),
					ignored -> success(caption, null, List.of(
							place(caption, 1, "카페A", null, null))),
					dispatcher(lookup, clock::get),
					com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
					clock::get);

			var response = resolve(service, URL);

			assertThat(response.status()).isEqualTo(ResolutionStatus.TIMED_OUT);
			assertThat(response.reasonCode()).isEqualTo(ResolutionReasonCode.KAKAO_TIMED_OUT);
			assertThat(response.places().getFirst().lookup().retainedCount()).isZero();
			assertThat(response.places().getFirst().lookup().status())
					.isEqualTo(PlaceLookupStatus.TIMED_OUT);
			assertThat(calls).hasValue(1);
		}
	}

	@Test
	void completedSecondLaneRefillsTheThirdBeforeTheFirstLaneReturns() throws Exception {
		String caption = "카페A 카페B 카페C";
		CountDownLatch firstAndSecondStarted = new CountDownLatch(2);
		CountDownLatch thirdStarted = new CountDownLatch(1);
		CountDownLatch releaseFirst = new CountDownLatch(1);
		AtomicInteger active = new AtomicInteger();
		AtomicInteger maximum = new AtomicInteger();
		PlaceLookup lookup = command -> {
			int current = active.incrementAndGet();
			maximum.accumulateAndGet(current, Math::max);
			try {
				return switch (command.query()) {
					case "카페A" -> {
						firstAndSecondStarted.countDown();
						assertThat(releaseFirst.await(5, TimeUnit.SECONDS)).isTrue();
						yield delivered(observation("1", "서울특별시 중구 1"));
					}
					case "카페B" -> {
						firstAndSecondStarted.countDown();
						yield delivered(observation("2", "서울특별시 중구 2"));
					}
					case "카페C" -> {
						thirdStarted.countDown();
						yield delivered(observation("3", "서울특별시 중구 3"));
					}
					default -> throw new AssertionError("unexpected query: " + command.query());
				};
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(exception);
			}
			finally {
				active.decrementAndGet();
			}
		};
		var service = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()),
				ignored -> success(caption, null, List.of(
						place(caption, 1, "카페A", null, null),
						place(caption, 2, "카페B", null, null),
						place(caption, 3, "카페C", null, null))),
				lookup);
		Future<ResolvePlaceCandidatesResult> pending = executor(1).submit(() ->
				service.resolve(new ResolvePlaceCandidatesCommand(
						"req-completion-first", URL, () -> false)));

		assertThat(firstAndSecondStarted.await(2, TimeUnit.SECONDS)).isTrue();
		try {
			assertThat(thirdStarted.await(2, TimeUnit.SECONDS)).isTrue();
		}
		finally {
			releaseFirst.countDown();
		}
		var result = (ResolvePlaceCandidatesResult.Resolved) pending.get(5, TimeUnit.SECONDS);

		assertThat(maximum).hasValue(2);
		assertThat(active).hasValue(0);
		assertThat(result.response().places()).extracting(place ->
				place.lookup().candidates().getFirst().providerPlaceId())
				.containsExactly("1", "2", "3");
	}

	@Test
	void cancellationNaturallyDrainsRunningLookupsWithoutStartingQueuedTasks()
			throws Exception {
		StringBuilder captionBuilder = new StringBuilder("10곳 ");
		List<PlaceContext> places = new ArrayList<>();
		for (int index = 1; index <= 10; index++) {
			captionBuilder.append("카페").append(index).append(' ');
		}
		String caption = captionBuilder.toString();
		for (int index = 1; index <= 10; index++) {
			places.add(place(caption, index, "카페" + index, null, null));
		}

		AtomicBoolean cancelled = new AtomicBoolean();
		AtomicInteger active = new AtomicInteger();
		AtomicInteger calls = new AtomicInteger();
		AtomicInteger closeCount = new AtomicInteger();
		CountDownLatch twoStarted = new CountDownLatch(2);
		CountDownLatch allowTerminal = new CountDownLatch(1);
		AtomicInteger workerInterrupts = new AtomicInteger();
		PlaceLookup lookup = command -> {
			calls.incrementAndGet();
			active.incrementAndGet();
			twoStarted.countDown();
			try {
				allowTerminal.await();
			}
			catch (InterruptedException exception) {
				workerInterrupts.incrementAndGet();
				throw new AssertionError("ordinary cancellation must not interrupt lookup workers", exception);
			}
			finally {
				active.decrementAndGet();
			}
			return failed(
					PlaceLookupFailure.Reason.CANCELLED, "KAKAO_TIMED_OUT", true);
		};
		var service = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, closeCount),
				ignored -> success(caption, 10, places),
				lookup,
				2);
		ExecutorService requestExecutor = executor(1);
		Future<ResolvePlaceCandidatesResult> pending = requestExecutor.submit(() -> service.resolve(
				new ResolvePlaceCandidatesCommand("req-cancel", URL, cancelled::get)));

		assertThat(twoStarted.await(2, TimeUnit.SECONDS)).isTrue();
		cancelled.set(true);
		assertThat(active).hasValue(2);
		assertThat(workerInterrupts).hasValue(0);
		allowTerminal.countDown();
		var result = (ResolvePlaceCandidatesResult.Resolved) pending.get(2, TimeUnit.SECONDS);

		assertThat(result.response().status()).isEqualTo(ResolutionStatus.TIMED_OUT);
		assertThat(result.response().reasonCode())
				.isEqualTo(ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED);
		assertThat(calls).hasValue(2);
		assertThat(result.response().places()).extracting(place -> place.lookup().status())
				.containsExactly(
						PlaceLookupStatus.TIMED_OUT,
						PlaceLookupStatus.TIMED_OUT,
						PlaceLookupStatus.NOT_STARTED,
						PlaceLookupStatus.NOT_STARTED,
						PlaceLookupStatus.NOT_STARTED,
						PlaceLookupStatus.NOT_STARTED,
						PlaceLookupStatus.NOT_STARTED,
						PlaceLookupStatus.NOT_STARTED,
						PlaceLookupStatus.NOT_STARTED,
						PlaceLookupStatus.NOT_STARTED);
		assertThat(active).hasValue(0);
		assertThat(workerInterrupts).hasValue(0);
		assertThat(closeCount).hasValue(1);
	}

	@Test
	void actualCoordinatorAuditsCancellationResidualBeforeTheRequestLeaseCloses() {
		List<com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation>
				observations = Collections.synchronizedList(new ArrayList<>());
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observations::add);
		AtomicBoolean cancelled = new AtomicBoolean();
		AtomicInteger closeCount = new AtomicInteger();
		OpenCaptionAcquisitionUseCase acquisition = command -> {
			try (var stage = ((com.pinpop.providerconcurrency.application.port.in
					.StageAdmissionResult.Granted) coordinator.acquireStage(
						new com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand(
								command.admissionLease(),
								com.pinpop.providerconcurrency.application.port.in.ProviderStage.APIFY,
								command.admissionLease().deadlineNanos(),
								() -> false))).lease()) {
				stage.recordDispatch(1);
				coordinator.recordCleanupTerminal(
						command.admissionLease(), "SUCCEEDED", "PROVIDER_TERMINAL");
			}
			cancelled.set(true);
			return open("카페A", closeCount).open(command);
		};
		KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
				command -> { throw new AssertionError("cancelled request must not call Kakao"); },
				coordinator);
		this.dispatchers.add(dispatcher);
		var service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true),
				new NormalizeInstagramUrlService(),
				PlaceCandidateResolutionServiceTest::readyModel,
				acquisition,
				command -> { throw new AssertionError("cancelled request must not call Gemini"); },
				dispatcher,
				coordinator);

		var result = service.resolve(new ResolvePlaceCandidatesCommand(
				"req-real-residual", URL, cancelled::get));
		var response = ((ResolvePlaceCandidatesResult.Resolved) result).response();

		assertThat(response.status()).isEqualTo(ResolutionStatus.TIMED_OUT);
		assertThat(closeCount).hasValue(1);
		assertThat(observations.stream()
				.filter(value -> value.metricName().startsWith(
						"pinpop.provider.concurrency.residual."))
				.filter(value -> !value.metricName().endsWith("dispatcher.workers"))
				.mapToLong(value -> value.value()).boxed().toList())
				.containsExactly(0L, 0L, 0L, 0L);
	}

	@Test
	void requestThreadInterruptNaturallyDrainsLookupClosesSessionAndRestoresInterrupt()
			throws Exception {
		String caption = "카페A";
		CountDownLatch lookupStarted = new CountDownLatch(1);
		AtomicInteger active = new AtomicInteger();
		AtomicInteger closeCount = new AtomicInteger();
		AtomicInteger workerInterrupts = new AtomicInteger();
		CountDownLatch allowTerminal = new CountDownLatch(1);
		PlaceLookup lookup = command -> {
			active.incrementAndGet();
			lookupStarted.countDown();
			try {
				allowTerminal.await();
			}
			catch (InterruptedException exception) {
				workerInterrupts.incrementAndGet();
				throw new AssertionError("request interruption must not reach lookup workers", exception);
			}
			finally {
				active.decrementAndGet();
			}
			return failed(
					PlaceLookupFailure.Reason.CANCELLED, "KAKAO_TIMED_OUT", true);
		};
		var service = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, closeCount),
				ignored -> success(caption, null, List.of(
						place(caption, 1, "카페A", null, null))),
				lookup,
				1);
		AtomicReference<Thread> requestThread = new AtomicReference<>();
		AtomicBoolean interruptRestored = new AtomicBoolean();
		ExecutorService requestExecutor = executor(1);
		Future<ResolvePlaceCandidatesResult> pending = requestExecutor.submit(() -> {
			requestThread.set(Thread.currentThread());
			ResolvePlaceCandidatesResult result = service.resolve(
					new ResolvePlaceCandidatesCommand("req-interrupt", URL, () -> false));
			interruptRestored.set(Thread.currentThread().isInterrupted());
			return result;
		});

		assertThat(lookupStarted.await(2, TimeUnit.SECONDS)).isTrue();
		requestThread.get().interrupt();
		assertThat(active).hasValue(1);
		assertThat(workerInterrupts).hasValue(0);
		allowTerminal.countDown();
		var result = (ResolvePlaceCandidatesResult.Resolved) pending.get(2, TimeUnit.SECONDS);

		assertThat(result.response().status()).isEqualTo(ResolutionStatus.TIMED_OUT);
		assertThat(result.response().reasonCode())
				.isEqualTo(ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED);
		assertThat(result.response().places().getFirst().lookup().status())
				.isEqualTo(PlaceLookupStatus.TIMED_OUT);
		assertThat(active).hasValue(0);
		assertThat(workerInterrupts).hasValue(0);
		assertThat(closeCount).hasValue(1);
		assertThat(interruptRestored).isTrue();
	}

	@Test
	void anAcquisitionFailureInsideAnOpenSessionKeepsItsTypedRootOutcomeAndCloses() {
		AtomicInteger closeCount = new AtomicInteger();
		OpenCaptionAcquisitionUseCase acquisition = command -> {
			CaptionAcquisitionHandoff handoff = new CaptionAcquisitionHandoff(
					new InputDescriptor(
							PreviewContract.INPUT_PLATFORM,
							command.target().normalizedUrl(),
							command.target().inputRouteKind()),
					new AccessDescriptor(
							AccessDecision.NOT_EVALUATED,
							PreviewContract.ACCESS_POLICY_VERSION),
					null,
					new AcquisitionOutcome(
							AcquisitionStatus.FAILED, "UPSTREAM_UNAVAILABLE", true, List.of()),
					new CleanupOutcome(CleanupStatus.SUCCEEDED, null, false, List.of()));
			return new OpenCaptionAcquisitionResult.Open(session(handoff, closeCount));
		};
		var service = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				acquisition,
				command -> {
					throw new AssertionError("context must not run after acquisition failure");
				},
				command -> {
					throw new AssertionError("lookup must not run after acquisition failure");
				});

		var response = resolve(service, URL);

		assertThat(response.status()).isEqualTo(ResolutionStatus.FAILED);
		assertThat(response.reasonCode()).isEqualTo(ResolutionReasonCode.ACQUISITION_FAILED);
		assertThat(response.retryable()).isTrue();
		assertThat(closeCount).hasValue(1);
	}

	@Test
	void acquisitionBusyCleanupFailureAndMissingCaptionKeepTheirExactRootOutcomes() {
		OpenCaptionAcquisitionUseCase busy = command ->
				new OpenCaptionAcquisitionResult.Rejected(
						new InputDescriptor(
								PreviewContract.INPUT_PLATFORM,
								command.target().normalizedUrl(),
								command.target().inputRouteKind()),
						new AccessDescriptor(
								AccessDecision.NOT_EVALUATED,
								PreviewContract.ACCESS_POLICY_VERSION),
						null,
						new AcquisitionOutcome(
								AcquisitionStatus.BUSY, "CONCURRENCY_LIMITED", true, List.of()),
						new CleanupOutcome(
								CleanupStatus.NOT_APPLICABLE, null, false, List.of()));
		var busyResponse = resolve(service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				busy,
				command -> { throw new AssertionError("busy acquisition must stop context"); },
				command -> { throw new AssertionError("busy acquisition must stop lookup"); }), URL);
		assertThat(busyResponse.status()).isEqualTo(ResolutionStatus.BUSY);
		assertThat(busyResponse.reasonCode()).isEqualTo(ResolutionReasonCode.CONCURRENCY_LIMITED);
		assertThat(busyResponse.retryable()).isTrue();

		AtomicInteger cleanupCloseCount = new AtomicInteger();
		OpenCaptionAcquisitionUseCase cleanupFailed = command -> {
			CaptionAcquisitionHandoff handoff = successfulHandoff(
					command, "카페A",
					new CleanupOutcome(
							CleanupStatus.FAILED, "PROVIDER_CLEANUP_FAILED", false, List.of()));
			return new OpenCaptionAcquisitionResult.Open(session(handoff, cleanupCloseCount));
		};
		var cleanupResponse = resolve(service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				cleanupFailed,
				command -> { throw new AssertionError("cleanup failure must stop context"); },
				command -> { throw new AssertionError("cleanup failure must stop lookup"); }), URL);
		assertThat(cleanupResponse.status()).isEqualTo(ResolutionStatus.FAILED);
		assertThat(cleanupResponse.reasonCode())
				.isEqualTo(ResolutionReasonCode.PROVIDER_CLEANUP_FAILED);
		assertThat(cleanupResponse.contextExtraction().status())
				.isEqualTo(com.pinpop.placeresolution.application.port.in
						.PlaceCandidateResolutionResponse.ContextExtractionStatus.SKIPPED);
		assertThat(cleanupCloseCount).hasValue(1);

		AtomicInteger missingCloseCount = new AtomicInteger();
		var missingResponse = resolve(service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(null, missingCloseCount),
				command -> { throw new AssertionError("missing caption must stop context"); },
				command -> { throw new AssertionError("missing caption must stop lookup"); }), URL);
		assertThat(missingResponse.status()).isEqualTo(ResolutionStatus.SOURCE_INCOMPLETE);
		assertThat(missingResponse.reasonCode()).isEqualTo(ResolutionReasonCode.CAPTION_NOT_FOUND);
		assertThat(missingResponse.contextExtraction().status())
				.isEqualTo(com.pinpop.placeresolution.application.port.in
						.PlaceCandidateResolutionResponse.ContextExtractionStatus.SKIPPED);
		assertThat(missingCloseCount).hasValue(1);
	}

	@Test
	void homogeneousKakaoNoCandidateTimeoutAndRateLimitProjectExactRoots() {
		String caption = "카페A";
		List<LookupRootCase> cases = List.of(
				new LookupRootCase(
						new PlaceLookupResult.Delivered(new PlaceLookupDelivery(List.of(), false)),
						ResolutionStatus.NO_CANDIDATE,
						ResolutionReasonCode.NO_MATCHING_CANDIDATE,
						false),
				new LookupRootCase(
						failed(PlaceLookupFailure.Reason.TIMED_OUT, "KAKAO_TIMED_OUT", true),
						ResolutionStatus.TIMED_OUT,
						ResolutionReasonCode.KAKAO_TIMED_OUT,
						true),
				new LookupRootCase(
						failed(PlaceLookupFailure.Reason.RATE_LIMITED, "KAKAO_RATE_LIMITED", true),
						ResolutionStatus.RATE_LIMITED,
						ResolutionReasonCode.KAKAO_RATE_LIMITED,
						true));

		for (LookupRootCase testCase : cases) {
			var response = resolve(service(
					new PlaceResolutionRuntimePolicy(true, true, true),
					PlaceCandidateResolutionServiceTest::readyModel,
					open(caption, new AtomicInteger()),
					ignored -> success(caption, null, List.of(
							place(caption, 1, "카페A", null, null))),
					command -> testCase.result()), URL);

			assertThat(response.status()).isEqualTo(testCase.status());
			assertThat(response.reasonCode()).isEqualTo(testCase.reason());
			assertThat(response.retryable()).isEqualTo(testCase.retryable());
		}
	}

	@Test
	void everyTerminalContextFailureCopiesItsExactRootStatusReasonAndRetryability() {
		String caption = "카페A";
		List<ContextFailureCase> cases = List.of(
				contextFailure(ContextExtractionFailure.Reason.DISABLED, null,
						ResolutionStatus.FAILED, ResolutionReasonCode.GEMINI_UNEXPECTED_RESPONSE, false),
				contextFailure(ContextExtractionFailure.Reason.MISCONFIGURED, null,
						ResolutionStatus.FAILED, ResolutionReasonCode.GEMINI_UNEXPECTED_RESPONSE, false),
				contextFailure(ContextExtractionFailure.Reason.TIMED_OUT, null,
						ResolutionStatus.TIMED_OUT, ResolutionReasonCode.GEMINI_TIMED_OUT, true),
				contextFailure(ContextExtractionFailure.Reason.CANCELLED, null,
						ResolutionStatus.TIMED_OUT, ResolutionReasonCode.GEMINI_TIMED_OUT, true),
				contextFailure(ContextExtractionFailure.Reason.RATE_LIMITED, null,
						ResolutionStatus.RATE_LIMITED, ResolutionReasonCode.GEMINI_RATE_LIMITED, true),
				contextFailure(ContextExtractionFailure.Reason.SAFETY_BLOCKED, null,
						ResolutionStatus.SAFETY_BLOCKED, ResolutionReasonCode.GEMINI_SAFETY_BLOCKED, false),
				contextFailure(ContextExtractionFailure.Reason.INVALID_OUTPUT, "GEMINI_INVALID_JSON",
						ResolutionStatus.INVALID_OUTPUT, ResolutionReasonCode.GEMINI_INVALID_JSON, false),
				contextFailure(ContextExtractionFailure.Reason.INVALID_OUTPUT, "GEMINI_OUTPUT_LIMIT",
						ResolutionStatus.INVALID_OUTPUT, ResolutionReasonCode.GEMINI_OUTPUT_LIMIT, false),
				contextFailure(ContextExtractionFailure.Reason.INVALID_OUTPUT, "GEMINI_SCHEMA_MISMATCH",
						ResolutionStatus.INVALID_OUTPUT, ResolutionReasonCode.GEMINI_SCHEMA_MISMATCH, false),
				contextFailure(ContextExtractionFailure.Reason.INVALID_OUTPUT, "GEMINI_UNEXPECTED_RESPONSE",
						ResolutionStatus.INVALID_OUTPUT,
						ResolutionReasonCode.GEMINI_UNEXPECTED_RESPONSE, false),
				contextFailure(ContextExtractionFailure.Reason.RESPONSE_TOO_LARGE, null,
						ResolutionStatus.INVALID_OUTPUT,
						ResolutionReasonCode.PROVIDER_RESPONSE_TOO_LARGE, false),
				contextFailure(ContextExtractionFailure.Reason.TRANSPORT_FAILED,
						"UPSTREAM_UNAVAILABLE",
						ResolutionStatus.FAILED, ResolutionReasonCode.UPSTREAM_UNAVAILABLE, true),
				contextFailure(ContextExtractionFailure.Reason.TRANSPORT_FAILED,
						"GEMINI_UNEXPECTED_RESPONSE",
						ResolutionStatus.FAILED, ResolutionReasonCode.GEMINI_UNEXPECTED_RESPONSE, false));

		for (ContextFailureCase testCase : cases) {
			AtomicInteger closeCount = new AtomicInteger();
			var service = service(
					new PlaceResolutionRuntimePolicy(true, true, true),
					PlaceCandidateResolutionServiceTest::readyModel,
					open(caption, closeCount),
					ignored -> CollectionContextExtractionResult.failed(testCase.failure()),
					command -> {
						throw new AssertionError("terminal context must prevent Kakao lookup");
					});

			var response = resolve(service, URL);
			assertThat(response.status()).isEqualTo(testCase.status());
			assertThat(response.reasonCode()).isEqualTo(testCase.reason());
			assertThat(response.retryable()).isEqualTo(testCase.retryable());
			assertThat(closeCount).hasValue(1);
		}

		var evidenceMismatch = resolve(service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()),
				ignored -> new CollectionContextExtractionResult(
						new ContextExtractionOutcome(
								ContextExtractionStatus.INVALID_OUTPUT,
								"EVIDENCE_MISMATCH", false, List.of()),
						null, List.of(), ContextExtractionCounts.empty()),
				command -> { throw new AssertionError("invalid evidence must stop lookup"); }), URL);
		assertThat(evidenceMismatch.status()).isEqualTo(ResolutionStatus.INVALID_OUTPUT);
		assertThat(evidenceMismatch.reasonCode()).isEqualTo(ResolutionReasonCode.EVIDENCE_MISMATCH);
	}

	@Test
	void rootWarningsCoverTruncatedCaptionAndDroppedPlaceNamesInDeclaredOrder() {
		String rawCaption = "서울 카페A " + "가".repeat(20_000);
		String boundedCaption = Caption.fromRawText(rawCaption).text();
		List<PlaceContext> places = List.of(
				place(boundedCaption, 1, "카페A", "서울", null));
		CollectionContextExtractionResult partial = new CollectionContextExtractionResult(
				new ContextExtractionOutcome(
						ContextExtractionStatus.PARTIAL,
						"EVIDENCE_MISMATCH", false, List.of()),
				CollectionContext.of(ContextField.absent(), CollectionContext.DeclaredCount.absent()),
				places,
				new ContextExtractionCounts(2, 1, 0, 1));
		var service = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(rawCaption, new AtomicInteger()),
				ignored -> partial,
				command -> delivered(observation("951", "서울특별시 중구 1")));

		var response = resolve(service, URL);

		assertThat(response.status()).isEqualTo(ResolutionStatus.PARTIAL);
		assertThat(response.warningCodes()).containsExactly(
				ResolutionWarningCode.CAPTION_TRUNCATED,
				ResolutionWarningCode.SOME_PLACE_NAMES_MISSING,
				ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
	}

	@Test
	void providerCommandsReceiveTheExactApplicationBudgetCaps() {
		String caption = "카페A";
		AtomicReference<Duration> acquisitionBudget = new AtomicReference<>();
		AtomicReference<Duration> contextBudget = new AtomicReference<>();
		AtomicReference<Duration> lookupBudget = new AtomicReference<>();
		AtomicInteger closeCount = new AtomicInteger();
		OpenCaptionAcquisitionUseCase acquisition = command -> {
			acquisitionBudget.set(command.remainingRequestBudget());
			return open(caption, closeCount).open(command);
		};
		CollectionContextExtraction extraction = command -> {
			contextBudget.set(command.remainingRequestBudget());
			return success(caption, null, List.of(place(caption, 1, "카페A", null, null)));
		};
		PlaceLookup lookup = command -> {
			lookupBudget.set(command.remainingRequestBudget());
			return delivered(observation("952", "서울특별시 중구 1"));
		};
		ExecutorService executor = executor(2);
		var service = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true),
				new NormalizeInstagramUrlService(),
				PlaceCandidateResolutionServiceTest::readyModel,
				acquisition,
				extraction,
				dispatcher(lookup, () -> 0L),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				() -> 0L);

		var response = resolve(service, URL);

		assertThat(response.status()).isEqualTo(ResolutionStatus.READY);
		assertThat(acquisitionBudget).hasValue(Duration.ofSeconds(110));
		assertThat(contextBudget).hasValue(Duration.ofSeconds(15));
		assertThat(lookupBudget).hasValue(Duration.ofSeconds(4));
		assertThat(closeCount).hasValue(1);
	}

	@Test
	void applicationPreservesExclusiveRejectionOrderAndRetainedProviderRank() {
		String caption = "카페A";
		var contexts = success(caption, null, List.of(place(caption, 1, "카페A", null, null)));
		PlaceObservation retained = observation("777", "서울특별시 성동구 1", 3);
		PlaceLookupDelivery delivery = new PlaceLookupDelivery(
				List.of(
						new PlaceLookupDelivery.MalformedDocument(1),
						new PlaceLookupDelivery.InvalidPlaceUrlDocument(2, "777"),
						new PlaceLookupDelivery.ReadyDocument(retained)),
				true);
		var service = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()), ignored -> contexts,
				command -> new PlaceLookupResult.Delivered(delivery));

		var response = resolve(service, URL);
		var lookup = response.places().getFirst().lookup();

		assertThat(lookup.observedCount()).isEqualTo(3);
		assertThat(lookup.retainedCount()).isEqualTo(1);
		assertThat(lookup.rejectionReasonCounts().malformedDocument()).isEqualTo(1);
		assertThat(lookup.rejectionReasonCounts().invalidPlaceUrl()).isEqualTo(1);
		assertThat(lookup.rejectionReasonCounts().duplicateProviderId()).isZero();
		assertThat(lookup.candidates().getFirst().candidateId()).isEqualTo("kc-1-3");
		assertThat(response.warningCodes()).containsExactly(
				ResolutionWarningCode.SOME_CANDIDATES_UNVERIFIED,
				ResolutionWarningCode.CANDIDATE_LIMIT_REACHED,
				ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
	}

	@Test
	void mixedProviderFailureIsPartialAndAllProtocolFailuresAreNonRetryableFailed() {
		String caption = "카페A 카페B";
		var contexts = success(caption, null, List.of(
				place(caption, 1, "카페A", null, null),
				place(caption, 2, "카페B", null, null)));
		AtomicInteger calls = new AtomicInteger();
		PlaceLookup mixed = command -> calls.incrementAndGet() == 1
				? failed(PlaceLookupFailure.Reason.TRANSPORT_FAILED, "KAKAO_UPSTREAM_UNAVAILABLE", true)
				: new PlaceLookupResult.Delivered(new PlaceLookupDelivery(List.of(), false));
		var mixedService = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()), ignored -> contexts, mixed, 1);

		var mixedResponse = resolve(mixedService, URL);
		assertThat(mixedResponse.status()).isEqualTo(ResolutionStatus.PARTIAL);
		assertThat(mixedResponse.reasonCode()).isEqualTo(ResolutionReasonCode.MIXED_PLACE_RESULTS);
		assertThat(mixedResponse.retryable()).isTrue();
		assertThat(mixedResponse.warningCodes())
				.containsExactly(ResolutionWarningCode.SOME_LOOKUPS_FAILED);

		PlaceLookup protocol = command -> failed(
				PlaceLookupFailure.Reason.PROTOCOL_ERROR, "KAKAO_PROTOCOL_ERROR", false);
		var failedService = service(
				new PlaceResolutionRuntimePolicy(true, true, true),
				PlaceCandidateResolutionServiceTest::readyModel,
				open(caption, new AtomicInteger()), ignored -> contexts, protocol, 2);
		var failedResponse = resolve(failedService, URL);
		assertThat(failedResponse.status()).isEqualTo(ResolutionStatus.FAILED);
		assertThat(failedResponse.reasonCode()).isEqualTo(ResolutionReasonCode.KAKAO_FAILED);
		assertThat(failedResponse.retryable()).isFalse();
	}

	private PlaceCandidateResolutionService service(
			PlaceResolutionRuntimePolicy policy,
			com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase readiness,
			OpenCaptionAcquisitionUseCase acquisition,
			CollectionContextExtraction extraction,
			PlaceLookup lookup) {
		return service(policy, readiness, acquisition, extraction, lookup, 4);
	}

	private PlaceCandidateResolutionService service(
			PlaceResolutionRuntimePolicy policy,
			com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase readiness,
			OpenCaptionAcquisitionUseCase acquisition,
			CollectionContextExtraction extraction,
			PlaceLookup lookup,
			int threads) {
		return new PlaceCandidateResolutionService(
				policy,
				new NormalizeInstagramUrlService(),
				readiness,
				acquisition,
				extraction,
				dispatcher(lookup),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator());
	}

	private PlaceCandidateResolutionService service(
			PlaceResolutionRuntimePolicy policy,
			com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase readiness,
			OpenCaptionAcquisitionUseCase acquisition,
			CollectionContextExtraction extraction,
			PlaceLookup lookup,
			PlaceSaveProofIssuer proofIssuer) {
		return new PlaceCandidateResolutionService(
				policy,
				new NormalizeInstagramUrlService(),
				readiness,
				acquisition,
				extraction,
				dispatcher(lookup),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				proofIssuer);
	}

	private ExecutorService executor(int threads) {
		ExecutorService executor = Executors.newFixedThreadPool(threads);
		this.executors.add(executor);
		return executor;
	}

	private KakaoLookupDispatcher dispatcher(PlaceLookup lookup) {
		KakaoLookupDispatcher dispatcher =
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.dispatcher(lookup);
		this.dispatchers.add(dispatcher);
		return dispatcher;
	}

	private KakaoLookupDispatcher dispatcher(PlaceLookup lookup, LongSupplier nanoTime) {
		KakaoLookupDispatcher dispatcher =
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.dispatcher(
						lookup, nanoTime);
		this.dispatchers.add(dispatcher);
		return dispatcher;
	}

	private static ModelInferenceReadiness.Ready readyModel() {
		return new ModelInferenceReadiness.Ready(new ModelInferenceSession() { });
	}

	private static OpenCaptionAcquisitionUseCase open(
			String captionText,
			AtomicInteger closeCount) {
		return command -> {
			CaptionAcquisitionHandoff handoff = successfulHandoff(
					command, captionText,
					new CleanupOutcome(CleanupStatus.SUCCEEDED, null, false, List.of()));
			return new OpenCaptionAcquisitionResult.Open(session(handoff, closeCount));
		};
	}

	private static CaptionAcquisitionHandoff successfulHandoff(
			OpenCaptionAcquisitionCommand command,
			String captionText,
			CleanupOutcome cleanup) {
		return successfulHandoff(command, captionText, cleanup, null);
	}

	private static CaptionAcquisitionHandoff successfulHandoff(
			OpenCaptionAcquisitionCommand command,
			String captionText,
			CleanupOutcome cleanup,
			SourcePreviewObservation sourcePreview) {
		Caption caption = Caption.fromRawText(captionText);
		return new CaptionAcquisitionHandoff(
					new InputDescriptor(
							PreviewContract.INPUT_PLATFORM,
							command.target().normalizedUrl(),
							command.target().inputRouteKind()),
					new AccessDescriptor(
							AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW,
							PreviewContract.ACCESS_POLICY_VERSION),
					new SourceDocument(
							command.target().normalizedUrl(),
							command.target().shortcode(),
							ResolvedContentType.POST,
							caption,
							Coverage.forCaption(caption),
							new Provenance(
									"APIFY_ACTOR", "apify/instagram-scraper",
									"3.1.24", "3.1.24", "apify-instagram-caption-source-preview-v2",
									"2026-08-09T00:00:00.000Z")),
					new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED, null, false, List.of()),
					cleanup,
					sourcePreview);
	}

	private static CaptionAcquisitionSession session(
			CaptionAcquisitionHandoff handoff,
			AtomicInteger closeCount) {
		AtomicBoolean closed = new AtomicBoolean();
		return new CaptionAcquisitionSession() {
			@Override
			public CaptionAcquisitionHandoff result() {
				return handoff;
			}

			@Override
			public void close() {
				if (closed.compareAndSet(false, true)) {
					closeCount.incrementAndGet();
				}
			}
		};
	}

	private static CollectionContextExtractionResult success(
			String caption,
			Integer declaredCount,
			List<PlaceContext> places) {
		CollectionContext.DeclaredCount count = declaredCount == null
				? CollectionContext.DeclaredCount.absent()
				: new CollectionContext.DeclaredCount(
						declaredCount,
						evidence(caption, declaredCount + "곳"),
						List.of());
		CollectionContext collection = CollectionContext.of(ContextField.absent(), count);
		ContextExtractionCounts counts = new ContextExtractionCounts(
				places.size(), places.size(), 0, 0);
		ContextExtractionOutcome outcome;
		if (places.isEmpty() && declaredCount == null) {
			outcome = new ContextExtractionOutcome(
					ContextExtractionStatus.NO_CANDIDATE,
					"NO_SUPPORTED_PLACE",
					false,
					List.of());
		}
		else if (declaredCount != null && declaredCount != places.size()) {
			outcome = new ContextExtractionOutcome(
					ContextExtractionStatus.PARTIAL,
					declaredCount < places.size()
							? "DECLARED_COUNT_CONFLICT"
							: "DECLARED_COUNT_SHORTFALL",
					false,
					List.of());
		}
		else {
			outcome = new ContextExtractionOutcome(
					ContextExtractionStatus.SUCCEEDED, null, false, List.of());
		}
		return new CollectionContextExtractionResult(
				outcome,
				collection,
				places,
				counts);
	}

	private static PlaceContext place(
			String caption,
			int ordinal,
			String name,
			String region,
			String address) {
		return new PlaceContext(
				"pc-" + ordinal,
				field(caption, name),
				ContextField.absent(),
				region == null ? ContextField.absent() : field(caption, region),
				address == null ? ContextField.absent() : field(caption, address),
				ContextField.absent());
	}

	private static ContextField field(String caption, String value) {
		return new ContextField(value, evidence(caption, value), List.of());
	}

	private static Evidence evidence(String caption, String quote) {
		int utf16 = caption.indexOf(quote);
		if (utf16 < 0) {
			throw new IllegalArgumentException("fixture quote missing from caption: " + quote);
		}
		int start = caption.codePointCount(0, utf16);
		return new Evidence(
				EvidenceChannel.CAPTION,
				quote,
				start,
				start + quote.codePointCount(0, quote.length()));
	}

	private static PlaceLookupResult delivered(PlaceObservation observation) {
		return new PlaceLookupResult.Delivered(
				new PlaceLookupDelivery(
						List.of(new PlaceLookupDelivery.ReadyDocument(observation)),
						false));
	}

	private static PlaceObservation observation(String id, String address) {
		return observation(id, address, 1);
	}

	private static PlaceObservation observation(String id, String address, int rank) {
		return new PlaceObservation(
				"KAKAO", id, "카페 핀팝",
				null, null, null, null,
				address, null,
				BigDecimal.valueOf(127), BigDecimal.valueOf(37),
				URI.create("https://place.map.kakao.com/" + id),
				rank);
	}

	private static PlaceLookupResult failed(
			PlaceLookupFailure.Reason reason,
			String reasonCode,
			boolean retryable) {
		return new PlaceLookupResult.Failed(
				new PlaceLookupFailure(reason, reasonCode, retryable));
	}

	private static ContextFailureCase contextFailure(
			ContextExtractionFailure.Reason failure,
			String providerReason,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
		return new ContextFailureCase(
				new ContextExtractionFailure(failure, providerReason),
				status,
				reason,
				retryable);
	}

	private record ContextFailureCase(
			ContextExtractionFailure failure,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
	}

	private record LookupRootCase(
			PlaceLookupResult result,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
	}

	private static com.pinpop.placeresolution.application.port.in
			.PlaceCandidateResolutionResponse resolve(
					PlaceCandidateResolutionService service,
					String url) {
		ResolvePlaceCandidatesResult result = service.resolve(
				new ResolvePlaceCandidatesCommand("req-pp78", url, () -> false));
		return ((ResolvePlaceCandidatesResult.Resolved) result).response();
	}
}
