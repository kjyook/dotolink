package com.pinpop.extraction.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

import com.pinpop.extraction.api.PreviewJson;
import com.pinpop.extraction.application.port.in.ExtractionRequestContext;
import com.pinpop.extraction.bootstrap.ExtractionProviderProperties;
import com.pinpop.extraction.bootstrap.ConfiguredProviderPreflight;
import com.pinpop.extraction.bootstrap.ConfiguredCaptionAcquisitionPreflight;
import com.pinpop.extraction.bootstrap.ConfiguredProviderPreflightTest;
import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.extraction.bootstrap.LocalProviderPhaseGate;
import com.pinpop.extraction.bootstrap.ModelInferencePlaceExtractionBridge;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionObservationSink;
import com.pinpop.modelinference.application.service.StructuredPromptService;
import com.pinpop.extraction.application.port.out.CaptionAcquisition;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionResult;
import com.pinpop.extraction.application.port.out.PlaceExtraction;
import com.pinpop.extraction.application.port.out.PlaceExtractionResult;
import com.pinpop.extraction.application.port.out.ProviderPhaseGate;
import com.pinpop.extraction.application.port.in.AccessDecision;
import com.pinpop.extraction.application.port.in.AcquisitionStatus;
import com.pinpop.extraction.application.port.in.CleanupStatus;
import com.pinpop.extraction.application.port.in.ExtractionPreviewResponse;
import com.pinpop.extraction.application.port.in.ExtractionStatus;
import com.pinpop.extraction.application.port.in.InstagramUrlValidation;
import com.pinpop.extraction.application.port.in.NormalizedInstagramUrl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ExtractionPreviewServiceTest {

	private static final ObjectMapper MAPPER = PreviewJson.canonicalMapper();
	private static final NormalizedInstagramUrl TARGET = validTarget();

	private final ExecutorService providerExecutor =
			Executors.newThreadPerTaskExecutor(Thread.ofVirtual().factory());

	@AfterEach
	void closeProviderExecutor() {
		this.providerExecutor.close();
	}

	@Test
	void preflightRejectsBeforeEitherProvider() {
		ExtractionProviderProperties properties = new ExtractionProviderProperties();
		AtomicInteger acquisitionCalls = new AtomicInteger();
		AtomicInteger extractionCalls = new AtomicInteger();
		ExtractionPreviewService service = service(
				properties,
				new LocalProviderPhaseGate(),
				(requestId, target, providerContext) -> {
					acquisitionCalls.incrementAndGet();
					return readyAcquisition();
				},
				(requestId, route, caption, providerContext, budget, admission) -> {
					extractionCalls.incrementAndGet();
					return readyExtraction();
				});

		ExtractionPreviewResponse response =
				service.preview("req-disabled", TARGET, context());

		assertThat(acquisitionCalls).hasValue(0);
		assertThat(extractionCalls).hasValue(0);
		assertThat(response.acquisition().status()).isEqualTo(AcquisitionStatus.DISABLED);
		assertThat(response.acquisition().reasonCode()).isEqualTo("FEATURE_DISABLED");
		assertThat(response.cleanup().status()).isEqualTo(CleanupStatus.NOT_APPLICABLE);
		assertThat(response.extraction().status()).isEqualTo(ExtractionStatus.NOT_STARTED);
		assertThat(response.access().decision()).isEqualTo(AccessDecision.NOT_EVALUATED);
		assertThat(response.document()).isNull();
		assertThat(response.retryable()).isFalse();
	}

	@Test
	void geminiPreflightFailureAlsoKeepsAcquisitionAtZeroCalls() {
		ExtractionProviderProperties properties = readyProperties();
		CheckModelInferenceReadinessUseCase readiness = () -> new ModelInferenceReadiness.NotReady(
				ModelInferenceReadiness.NotReady.Reason.DISABLED);
		AtomicInteger acquisitionCalls = new AtomicInteger();
		AtomicInteger extractionCalls = new AtomicInteger();
		ExtractionPreviewService service = service(
				properties,
				readiness,
				new LocalProviderPhaseGate(),
				(requestId, target, providerContext) -> {
					acquisitionCalls.incrementAndGet();
					return readyAcquisition();
				},
				(requestId, route, caption, providerContext, budget, admission) -> {
					extractionCalls.incrementAndGet();
					return readyExtraction();
				});

		ExtractionPreviewResponse response =
				service.preview("req-gemini-disabled", TARGET, context());

		assertThat(acquisitionCalls).hasValue(0);
		assertThat(extractionCalls).hasValue(0);
		assertThat(response.acquisition().status()).isEqualTo(AcquisitionStatus.NOT_STARTED);
		assertThat(response.extraction().status()).isEqualTo(ExtractionStatus.DISABLED);
		assertThat(response.extraction().reasonCode()).isEqualTo("PROVIDER_DISABLED");
	}

	@Test
	void busyGateRejectsBeforeProvidersAndIsRetryable() {
		var coordinator = new com.pinpop.providerconcurrency.application.service
				.BoundedProviderConcurrencyCoordinator(
						com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode
								.CURRENT_GLOBAL_FAIL_FAST,
						observation -> { });
		var held = ((com.pinpop.providerconcurrency.application.port.in.AdmissionResult.Granted)
				coordinator.acquireRequest(new com.pinpop.providerconcurrency.application.port.in
						.RequestAdmissionCommand(
								com.pinpop.providerconcurrency.application.port.in.ProviderRoute.PREVIEW,
								System.nanoTime() + Duration.ofSeconds(5).toNanos(),
								() -> false))).lease();
		AtomicInteger providerCalls = new AtomicInteger();
		try {
			ExtractionPreviewService service = service(
					readyProperties(),
					new LocalProviderPhaseGate(),
					(requestId, target, providerContext) -> {
						providerCalls.incrementAndGet();
						return readyAcquisition();
					},
					(requestId, route, caption, providerContext, budget, admission) -> {
						providerCalls.incrementAndGet();
						return readyExtraction();
					},
					coordinator);

			ExtractionPreviewResponse response =
					service.preview("req-busy", TARGET, context());

			assertThat(providerCalls).hasValue(0);
			assertThat(response.acquisition().status()).isEqualTo(AcquisitionStatus.BUSY);
			assertThat(response.acquisition().reasonCode()).isEqualTo("CONCURRENCY_LIMITED");
			assertThat(response.retryable()).isTrue();
		}
		finally {
			held.close();
			coordinator.close();
		}
	}

	@Test
	void acquisitionCleanupAndCaptionGatesKeepExtractionAtZeroCalls() {
		AtomicInteger extractionCalls = new AtomicInteger();
		PlaceExtraction extraction = (requestId, route, caption, providerContext, budget, admission) -> {
			extractionCalls.incrementAndGet();
			return readyExtraction();
		};

		ExtractionPreviewResponse acquisitionFailed = service(
				readyProperties(),
				new LocalProviderPhaseGate(),
				(requestId, target, providerContext) -> cleanAcquisitionFailure(),
				extraction).preview("req-source-failed", TARGET, context());
		ExtractionPreviewResponse cleanupFixture =
				responseFixture("preview-response-cleanup-failed.json");
		ExtractionPreviewResponse cleanupFailed = service(
				readyProperties(),
				new LocalProviderPhaseGate(),
				(requestId, target, providerContext) ->
						providerFixture("preview-response-cleanup-failed.json").acquisitionResult(),
				extraction).preview("req-cleanup-failed", targetFrom(cleanupFixture), context());
		ExtractionPreviewResponse captionFixture =
				responseFixture("preview-response-no-candidate-caption-missing.json");
		ExtractionPreviewResponse captionMissing = service(
				readyProperties(),
				new LocalProviderPhaseGate(),
				(requestId, target, providerContext) ->
						providerFixture("preview-response-no-candidate-caption-missing.json")
							.acquisitionResult(),
				extraction).preview("req-caption-missing", targetFrom(captionFixture), context());

		assertThat(extractionCalls).hasValue(0);
		assertThat(acquisitionFailed.extraction().status()).isEqualTo(ExtractionStatus.NOT_STARTED);
		assertThat(cleanupFailed.extraction().status()).isEqualTo(ExtractionStatus.SKIPPED);
		assertThat(cleanupFailed.extraction().reasonCode())
			.isEqualTo(cleanupFailed.cleanup().reasonCode());
		assertThat(cleanupFailed.document()).isNotNull();
		assertThat(cleanupFailed.retryable()).isFalse();
		assertThat(captionMissing.extraction().status()).isEqualTo(ExtractionStatus.SKIPPED);
		assertThat(captionMissing.extraction().reasonCode()).isEqualTo("CAPTION_NOT_FOUND");
	}

	@Test
	void successCallsEachProviderOnceAndReturnsTheExtractionTuple() {
		AtomicInteger acquisitionCalls = new AtomicInteger();
		AtomicInteger extractionCalls = new AtomicInteger();
		ExtractionPreviewService service = service(
				readyProperties(),
				new LocalProviderPhaseGate(),
				(requestId, target, providerContext) -> {
					acquisitionCalls.incrementAndGet();
					return readyAcquisition();
				},
				(requestId, route, caption, providerContext, budget, admission) -> {
					extractionCalls.incrementAndGet();
					assertThat(caption).doesNotContain("https://");
					assertThat(budget).isPositive();
					return readyExtraction();
				});

		ExtractionPreviewResponse response =
				service.preview("req-ready", TARGET, context());

		assertThat(acquisitionCalls).hasValue(1);
		assertThat(extractionCalls).hasValue(1);
		assertThat(response.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
		assertThat(response.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
		assertThat(response.extraction().status()).isEqualTo(ExtractionStatus.SUCCEEDED);
		assertThat(response.places()).hasSize(1);
		assertThat(response.retryable()).isFalse();
	}

	@Test
	void extractionFailureStillReleasesTheProviderPhaseLease() {
		ProviderPhaseGate gate = new LocalProviderPhaseGate();
		ExtractionPreviewService failing = service(
				readyProperties(),
				gate,
				(requestId, target, providerContext) -> readyAcquisition(),
				(requestId, route, caption, providerContext, budget, admission) -> {
					throw new IllegalStateException("synthetic application defect");
				});

		assertThatThrownBy(() ->
				failing.preview("req-throws", TARGET, context()))
			.isInstanceOf(IllegalStateException.class);

		ExtractionPreviewService succeeding = service(
				readyProperties(),
				gate,
				(requestId, target, providerContext) -> readyAcquisition(),
				(requestId, route, caption, providerContext, budget, admission) -> readyExtraction());
		assertThat(succeeding.preview(
				"req-after-throws", TARGET, context()).extraction().status())
			.isEqualTo(ExtractionStatus.SUCCEEDED);
	}

	@Test
	void restoredCancellationAfterCleanupSkipsExtractionAndReleasesTheLease() {
		ProviderPhaseGate gate = new LocalProviderPhaseGate();
		AtomicInteger extractionCalls = new AtomicInteger();
		ExtractionPreviewService canceled = service(
				readyProperties(),
				gate,
				(requestId, target, providerContext) -> {
					Thread.currentThread().interrupt();
					return readyAcquisition();
				},
				(requestId, route, caption, providerContext, budget, admission) -> {
					extractionCalls.incrementAndGet();
					return readyExtraction();
				});

		assertThatThrownBy(() ->
				canceled.preview("req-canceled", TARGET, context()))
			.isInstanceOf(CancellationException.class);
		assertThat(extractionCalls).hasValue(0);

		ExtractionPreviewService succeeding = service(
				readyProperties(),
				gate,
				(requestId, target, providerContext) -> readyAcquisition(),
				(requestId, route, caption, providerContext, budget, admission) -> readyExtraction());
		assertThat(succeeding.preview(
				"req-after-cancel", TARGET, context()).extraction().status())
			.isEqualTo(ExtractionStatus.SUCCEEDED);
	}

	@Test
	void asyncRequestCancellationInterruptsProviderAndSkipsExtraction() throws Exception {
		CountDownLatch acquisitionStarted = new CountDownLatch(1);
		CountDownLatch waitForCancellation = new CountDownLatch(1);
		AtomicInteger extractionCalls = new AtomicInteger();
		AtomicReference<Throwable> failure = new AtomicReference<>();
		ExtractionRequestContext requestContext = context();
		ExtractionPreviewService service = service(
				readyProperties(),
				new LocalProviderPhaseGate(),
				(requestId, target, providerContext) -> {
					acquisitionStarted.countDown();
					try {
						waitForCancellation.await(5, TimeUnit.SECONDS);
					}
					catch (InterruptedException exception) {
						Thread.currentThread().interrupt();
					}
					return readyAcquisition();
				},
				(requestId, route, caption, providerContext, budget, admission) -> {
					extractionCalls.incrementAndGet();
					return readyExtraction();
				});

		Thread caller = Thread.ofVirtual().start(() -> {
			try {
				service.preview("req-async-canceled", TARGET, requestContext);
			}
			catch (Throwable throwable) {
				failure.set(throwable);
			}
		});
		assertThat(acquisitionStarted.await(2, TimeUnit.SECONDS)).isTrue();
		requestContext.cancel();
		assertThat(caller.join(Duration.ofSeconds(2))).isTrue();

		assertThat(failure.get()).isInstanceOf(CancellationException.class);
		assertThat(extractionCalls).hasValue(0);
	}

	@Test
	void cancellationBeforeQueuedProviderTaskStartsDrainsWithoutWaitingForItsCallable()
			throws Exception {
		CountDownLatch blockerStarted = new CountDownLatch(1);
		CountDownLatch releaseBlocker = new CountDownLatch(1);
		ThreadPoolExecutor stalledExecutor = new ThreadPoolExecutor(
				1, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
		var coordinator = com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator();
		AtomicInteger providerCalls = new AtomicInteger();
		AtomicReference<Throwable> failure = new AtomicReference<>();
		ExtractionRequestContext requestContext = context();
		try {
			stalledExecutor.submit(() -> {
				blockerStarted.countDown();
				releaseBlocker.await();
				return null;
			});
			assertThat(blockerStarted.await(1, TimeUnit.SECONDS)).isTrue();

			ConfiguredCaptionAcquisitionPreflight captionPreflight =
					new ConfiguredCaptionAcquisitionPreflight(readyProperties());
			ExtractionPreviewService service = new ExtractionPreviewService(
					new ConfiguredProviderPreflight(
							captionPreflight, ConfiguredProviderPreflightTest.ready()),
					new CaptionAcquisitionWorkflow(
							captionPreflight,
							coordinator,
							(requestId, target, context) -> {
								providerCalls.incrementAndGet();
								return readyAcquisition();
							},
							stalledExecutor),
					(requestId, route, caption, context, budget, admission) -> {
						providerCalls.incrementAndGet();
						return readyExtraction();
					},
					stalledExecutor,
					coordinator);

			Thread caller = Thread.ofVirtual().start(() -> {
				try {
					service.preview("req-cancel-before-start", TARGET, requestContext);
				}
				catch (Throwable throwable) {
					failure.set(throwable);
				}
			});
			awaitQueueSize(stalledExecutor, 1);
			requestContext.cancel();

			assertThat(caller.join(Duration.ofSeconds(2))).isTrue();
			assertThat(failure.get()).isInstanceOf(CancellationException.class);
			assertThat(providerCalls).hasValue(0);
		}
		finally {
			releaseBlocker.countDown();
			stalledExecutor.shutdownNow();
			coordinator.close();
		}
	}

	@Test
	void insufficientBudgetRejectsBeforeStartingPaidProviders() {
		AtomicInteger providerCalls = new AtomicInteger();
		AtomicInteger clockReads = new AtomicInteger();
		long elapsedBeforeProvider = Duration.ofSeconds(6).toNanos();
		LongSupplier clock =
				() -> clockReads.getAndIncrement() == 0 ? 0 : elapsedBeforeProvider;
		ExtractionRequestContext requestContext = ExtractionRequestContext.start(
				ExtractionRequestContext.APPROVED_DEADLINE, clock);
		ExtractionPreviewService service = service(
				readyProperties(),
				new LocalProviderPhaseGate(),
				(requestId, target, providerContext) -> {
					providerCalls.incrementAndGet();
					return readyAcquisition();
				},
				(requestId, route, caption, providerContext, budget, admission) -> {
					providerCalls.incrementAndGet();
					return readyExtraction();
				});

		assertThatThrownBy(() ->
				service.preview("req-insufficient-budget", TARGET, requestContext))
			.isInstanceOf(RuntimeException.class);
		assertThat(providerCalls).hasValue(0);
	}

	@Test
	void busyGateStillWinsBeforeTheLegacyProviderStartBudgetCheck() {
		var coordinator = new com.pinpop.providerconcurrency.application.service
				.BoundedProviderConcurrencyCoordinator(
						com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode
								.CURRENT_GLOBAL_FAIL_FAST,
						observation -> { });
		var held = ((com.pinpop.providerconcurrency.application.port.in.AdmissionResult.Granted)
				coordinator.acquireRequest(new com.pinpop.providerconcurrency.application.port.in
						.RequestAdmissionCommand(
								com.pinpop.providerconcurrency.application.port.in.ProviderRoute.PREVIEW,
								System.nanoTime() + Duration.ofSeconds(5).toNanos(),
								() -> false))).lease();
		AtomicInteger providerCalls = new AtomicInteger();
		AtomicInteger clockReads = new AtomicInteger();
		long elapsedBeforeProvider = Duration.ofSeconds(6).toNanos();
		LongSupplier clock =
				() -> clockReads.getAndIncrement() == 0 ? 0 : elapsedBeforeProvider;
		ExtractionRequestContext requestContext = ExtractionRequestContext.start(
				ExtractionRequestContext.APPROVED_DEADLINE, clock);
		try {
			ExtractionPreviewResponse response = service(
					readyProperties(),
					new LocalProviderPhaseGate(),
					(requestId, target, providerContext) -> {
						providerCalls.incrementAndGet();
						return readyAcquisition();
					},
					(requestId, route, caption, providerContext, budget, admission) -> {
						providerCalls.incrementAndGet();
						return readyExtraction();
					},
					coordinator).preview("req-busy-low-budget", TARGET, requestContext);

			assertThat(response.acquisition().status()).isEqualTo(AcquisitionStatus.BUSY);
			assertThat(response.acquisition().reasonCode()).isEqualTo("CONCURRENCY_LIMITED");
			assertThat(providerCalls).hasValue(0);
		}
		finally {
			held.close();
			coordinator.close();
		}
	}

	@Test
	void retryabilityComesOnlyFromTheExplicitProviderOutcome() {
		PlaceExtractionResult rateLimited = new PlaceExtractionResult(
				new com.pinpop.extraction.application.port.out.ExtractionOutcome(
						com.pinpop.extraction.application.port.out.ExtractionStatus.RATE_LIMITED,
						"GEMINI_RATE_LIMITED",
						true,
						List.of()),
				List.of());
		ExtractionPreviewResponse response = service(
				readyProperties(),
				new LocalProviderPhaseGate(),
				(requestId, target, providerContext) -> readyAcquisition(),
				(requestId, route, caption, providerContext, budget, admission) -> rateLimited)
			.preview("req-rate-limited", TARGET, context());

		assertThat(response.extraction().status()).isEqualTo(ExtractionStatus.RATE_LIMITED);
		assertThat(response.retryable()).isTrue();
	}

	/**
	 * The provider phase runs only after a caption has been acquired and cleaned up, so an
	 * extraction outcome produced there must be one the response contract allows in that tuple.
	 * A capability refusal detected after the preflight is the one failure that can arrive late,
	 * and it has to assemble into the published response like any other provider failure rather
	 * than breaking an invariant on the way out.
	 */
	@Test
	void aLateCapabilityRefusalAssemblesIntoThePublishedProviderOutcome() {
		/*
		 * The real bridge decides the outcome, so this guards the assembled response against the
		 * mapping the bridge actually publishes rather than against a literal restated here. An
		 * uncomposed transport is the one late refusal reachable without a provider.
		 */
		PlaceExtraction lateRefusal = new ModelInferencePlaceExtractionBridge(
				new StructuredPromptService(
						Optional.empty(),
						com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
						System::nanoTime),
				new ObjectMapper(),
				PlaceExtractionObservationSink.noOp());

		ExtractionPreviewResponse response = service(
				readyProperties(),
				new LocalProviderPhaseGate(),
				(requestId, target, providerContext) -> readyAcquisition(),
				lateRefusal)
			.preview("req-late-refusal", TARGET, context());

		assertThat(response.extraction().status()).isEqualTo(ExtractionStatus.FAILED);
		assertThat(response.extraction().reasonCode()).isEqualTo("GEMINI_UNEXPECTED_RESPONSE");
		assertThat(response.retryable()).isFalse();
		assertThat(response.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
	}

	private ExtractionPreviewService service(
			ExtractionProviderProperties properties,
			ProviderPhaseGate gate,
			CaptionAcquisition acquisition,
			PlaceExtraction extraction) {
		return service(
				properties, ConfiguredProviderPreflightTest.ready(), gate, acquisition, extraction);
	}

	private ExtractionPreviewService service(
			ExtractionProviderProperties properties,
			ProviderPhaseGate gate,
			CaptionAcquisition acquisition,
			PlaceExtraction extraction,
			com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator
					coordinator) {
		return service(
				properties, ConfiguredProviderPreflightTest.ready(), gate, acquisition, extraction,
				coordinator);
	}

	private ExtractionPreviewService service(
			ExtractionProviderProperties properties,
			CheckModelInferenceReadinessUseCase readiness,
			ProviderPhaseGate gate,
			CaptionAcquisition acquisition,
			PlaceExtraction extraction) {
		return service(
				properties, readiness, gate, acquisition, extraction,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator());
	}

	private ExtractionPreviewService service(
			ExtractionProviderProperties properties,
			CheckModelInferenceReadinessUseCase readiness,
			ProviderPhaseGate gate,
			CaptionAcquisition acquisition,
			PlaceExtraction extraction,
			com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator
					coordinator) {
		ConfiguredCaptionAcquisitionPreflight captionPreflight =
				new ConfiguredCaptionAcquisitionPreflight(properties);
		return new ExtractionPreviewService(
				new ConfiguredProviderPreflight(captionPreflight, readiness),
				new CaptionAcquisitionWorkflow(
						captionPreflight,
						coordinator,
						acquisition,
						this.providerExecutor),
				extraction,
				this.providerExecutor,
				coordinator);
	}

	private static ExtractionRequestContext context() {
		return ExtractionRequestContext.startDefault();
	}

	private static void awaitQueueSize(ThreadPoolExecutor executor, int expected) {
		long deadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
		while (executor.getQueue().size() < expected && System.nanoTime() < deadline) {
			Thread.onSpinWait();
		}
		assertThat(executor.getQueue()).hasSize(expected);
	}

	private static ExtractionProviderProperties readyProperties() {
		ExtractionProviderProperties properties = new ExtractionProviderProperties();
		properties.setProvidersEnabled(true);
		properties.getApify().setEnabled(true);
		properties.getApify().setApiToken("apify-test-token");
		properties.getApify().setActorBuild("3.1.24");
		properties.getApify().setMaxTotalChargeUsd("0.05");
		return properties;
	}

	private static CaptionAcquisitionResult readyAcquisition() {
		return providerFixture("preview-response-ready-one-candidate.json").acquisitionResult();
	}

	private static CaptionAcquisitionResult cleanAcquisitionFailure() {
		return new CaptionAcquisitionResult(
				new com.pinpop.extraction.application.port.out.AcquisitionOutcome(
						com.pinpop.extraction.application.port.out.AcquisitionStatus.FAILED,
						"APIFY_RUN_FAILED",
						false,
						List.of()),
				new com.pinpop.extraction.application.port.out.CleanupOutcome(
						com.pinpop.extraction.application.port.out.CleanupStatus.SUCCEEDED,
						null,
						false,
						List.of()),
				new com.pinpop.extraction.application.port.out.AccessDescriptor(
						com.pinpop.extraction.application.port.out.AccessDecision.NOT_EVALUATED,
						com.pinpop.extraction.application.port.out.PreviewContract.ACCESS_POLICY_VERSION),
				null);
	}

	private static PlaceExtractionResult readyExtraction() {
		ProviderFixture fixture = providerFixture("preview-response-ready-one-candidate.json");
		return new PlaceExtractionResult(fixture.extraction(), fixture.places());
	}

	private static ProviderFixture providerFixture(String name) {
		try {
			byte[] bytes = ExtractionPreviewServiceTest.class.getClassLoader()
				.getResourceAsStream("url-preview/contract/" + name)
				.readAllBytes();
			return MAPPER.readValue(bytes, ProviderFixture.class);
		}
		catch (Exception exception) {
			throw new IllegalStateException("failed to load provider fixture " + name, exception);
		}
	}

	private static ExtractionPreviewResponse responseFixture(String name) {
		try {
			byte[] bytes = ExtractionPreviewServiceTest.class.getClassLoader()
				.getResourceAsStream("url-preview/contract/" + name)
				.readAllBytes();
			return MAPPER.readValue(
					new String(bytes, StandardCharsets.UTF_8),
					ExtractionPreviewResponse.class);
		}
		catch (Exception exception) {
			throw new IllegalStateException("failed to load fixture " + name, exception);
		}
	}

	private static NormalizedInstagramUrl validTarget() {
		return ((InstagramUrlValidation.Valid) InstagramUrlValidation.validate(
				"https://www.instagram.com/p/DLxk2AbcDe/")).url();
	}

	private static NormalizedInstagramUrl targetFrom(ExtractionPreviewResponse fixture) {
		return ((InstagramUrlValidation.Valid) InstagramUrlValidation.validate(
				fixture.input().normalizedUrl())).url();
	}

	private record ProviderFixture(
			String schemaVersion,
			String requestId,
			String processingPolicy,
			tools.jackson.databind.JsonNode input,
			com.pinpop.extraction.application.port.out.AccessDescriptor access,
			com.pinpop.extraction.application.port.out.SourceDocument document,
			com.pinpop.extraction.application.port.out.AcquisitionOutcome acquisition,
			com.pinpop.extraction.application.port.out.CleanupOutcome cleanup,
			com.pinpop.extraction.application.port.out.ExtractionOutcome extraction,
			List<com.pinpop.extraction.application.port.out.PlaceCandidate> places,
			List<String> warningCodes,
			boolean retryable) {

		private CaptionAcquisitionResult acquisitionResult() {
			return new CaptionAcquisitionResult(this.acquisition, this.cleanup, this.access, this.document);
		}
	}
}
