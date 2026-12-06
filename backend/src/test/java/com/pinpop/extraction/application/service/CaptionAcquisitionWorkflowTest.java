package com.pinpop.extraction.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;

import com.pinpop.extraction.api.PreviewJson;
import com.pinpop.extraction.application.port.in.AccessDecision;
import com.pinpop.extraction.application.port.in.AcquisitionStatus;
import com.pinpop.extraction.application.port.in.CaptionAcquisitionSession;
import com.pinpop.extraction.application.port.in.CaptionAcquisitionProfile;
import com.pinpop.extraction.application.port.in.CleanupStatus;
import com.pinpop.extraction.application.port.in.ExtractionPreviewResponse;
import com.pinpop.extraction.application.port.in.ExtractionRequestContext;
import com.pinpop.extraction.application.port.in.InstagramUrlValidation;
import com.pinpop.extraction.application.port.in.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionResult;
import com.pinpop.extraction.application.port.out.CaptionAcquisition;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionResult;
import com.pinpop.extraction.application.port.out.PlaceExtraction;
import com.pinpop.extraction.application.port.out.ProviderPreflight;
import com.pinpop.extraction.application.port.out.ProviderPreflightResult;
import com.pinpop.extraction.bootstrap.LocalProviderPhaseGate;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class CaptionAcquisitionWorkflowTest {

	private static final ObjectMapper MAPPER = PreviewJson.canonicalMapper();
	private static final NormalizedInstagramUrl TARGET = target();
	private static final CaptionAcquisition.Context CAPTION_CONTEXT =
			new CaptionAcquisition.Context() { };
	private static final PlaceExtraction.Context PLACE_CONTEXT =
			new PlaceExtraction.Context() { };
	private final ExecutorService providerExecutor =
			Executors.newThreadPerTaskExecutor(Thread.ofVirtual().factory());

	@AfterEach
	void closeProviderExecutor() {
		this.providerExecutor.close();
	}

	@Test
	void commandRequiresBoundedBudgetAndCancellationWithoutDisclosingTheTarget() {
		assertThatThrownBy(() -> new OpenCaptionAcquisitionCommand(
				"req", TARGET, Duration.ZERO, () -> false,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.previewAdmission()))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new OpenCaptionAcquisitionCommand(
				"req", TARGET, Duration.ofSeconds(121), () -> false,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.previewAdmission()))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new OpenCaptionAcquisitionCommand(
				"req", TARGET, Duration.ofSeconds(120), null,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.previewAdmission()))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new OpenCaptionAcquisitionCommand(
				"req", TARGET, Duration.ofSeconds(120), () -> false,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.previewAdmission(), null))
				.isInstanceOf(IllegalArgumentException.class);

		assertThat(command(() -> false).profile()).isEqualTo(CaptionAcquisitionProfile.CAPTION_ONLY_V1);
		assertThat(command(() -> false).toString())
				.contains("remainingRequestBudget=PT2M", "target=<redacted>")
				.doesNotContain("instagram.com", TARGET.shortcode());
	}

	@Test
	void legacyAcquisitionRejectsThePreviewProfileBeforeCallingTheAdapter() {
		AtomicInteger calls = new AtomicInteger();
		CaptionAcquisition legacy = (requestId, target, context) -> {
			calls.incrementAndGet();
			return readyAcquisition();
		};

		assertThatThrownBy(() -> legacy.acquire(
				"req-unsupported-profile",
				ExtractionPortMapper.target(TARGET),
				CAPTION_CONTEXT,
				com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile
						.CAPTION_WITH_SOURCE_PREVIEW_V2))
			.isInstanceOf(IllegalStateException.class)
			.hasMessage("caption acquisition profile is unsupported");
		assertThat(calls).hasValue(0);

		assertThat(legacy.acquire(
				"req-v1-profile",
				ExtractionPortMapper.target(TARGET),
				CAPTION_CONTEXT,
				com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile.CAPTION_ONLY_V1))
			.isNotNull();
		assertThat(calls).hasValue(1);
	}

	@Test
	void workflowForwardsAnExplicitPreviewProfileWithoutChangingLegacyCallers() {
		AtomicReference<com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile> profile =
				new AtomicReference<>();
		CaptionAcquisition profileAware = new CaptionAcquisition() {
			@Override
			public CaptionAcquisitionResult acquire(
					String requestId,
					com.pinpop.extraction.application.port.out.NormalizedInstagramUrl target,
					Context context) {
				throw new AssertionError("the profile-aware overload must be used");
			}

			@Override
			public CaptionAcquisitionResult acquire(
					String requestId,
					com.pinpop.extraction.application.port.out.NormalizedInstagramUrl target,
					Context context,
					com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile selected) {
				profile.set(selected);
				return readyAcquisition();
			}
		};
		CaptionAcquisitionWorkflow workflow = workflow(new LocalProviderPhaseGate(), profileAware);
		OpenCaptionAcquisitionCommand command = new OpenCaptionAcquisitionCommand(
				"req-preview-profile",
				TARGET,
				Duration.ofSeconds(120),
				() -> false,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.previewAdmission(),
				CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2);

		OpenCaptionAcquisitionResult result = workflow.open(command);
		try (CaptionAcquisitionSession session =
				((OpenCaptionAcquisitionResult.Open) result).session()) {
			assertThat(session.result().document()).isNotNull();
			assertThat(session.result().sourcePreview()).isNull();
		}
		assertThat(profile.get()).isEqualTo(
				com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile
						.CAPTION_WITH_SOURCE_PREVIEW_V2);
	}

	@Test
	void workflowPreservesPublicDerivedPreviewInTheTypedCleanupFailureHandoff() {
		CaptionAcquisition profileAware = new CaptionAcquisition() {
			@Override
			public CaptionAcquisitionResult acquire(
					String requestId,
					com.pinpop.extraction.application.port.out.NormalizedInstagramUrl target,
					Context context) {
				throw new AssertionError("the profile-aware overload must be used");
			}

			@Override
			public CaptionAcquisitionResult acquire(
					String requestId,
					com.pinpop.extraction.application.port.out.NormalizedInstagramUrl target,
					Context context,
					com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile profile) {
				assertThat(profile).isEqualTo(
						com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile
								.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1);
				return publicDerivedAcquisitionWithCleanupFailure();
			}
		};
		CaptionAcquisitionWorkflow workflow = workflow(new LocalProviderPhaseGate(), profileAware);
		OpenCaptionAcquisitionCommand command = new OpenCaptionAcquisitionCommand(
				"req-public-derived-cleanup-failure",
				TARGET,
				Duration.ofSeconds(120),
				() -> false,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.admission(),
				CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1);

		OpenCaptionAcquisitionResult result = workflow.open(command);
		try (CaptionAcquisitionSession session =
				((OpenCaptionAcquisitionResult.Open) result).session()) {
			assertThat(session.result().cleanup().status()).isEqualTo(CleanupStatus.FAILED);
			assertThat(session.result().sourcePreview().url())
					.isEqualTo("https://cdninstagram.com/public-derived.jpg");
			assertThat(session.result().sourcePreview().collectedAt())
					.isEqualTo(session.result().document().provenance().collectedAt());
			assertThat(session.result().document().provenance().profileVersion())
					.isEqualTo("apify-instagram-caption-public-derived-cache-v1");
		}
	}

	@Test
	void rejectedPreflightReturnsTheExactInputTupleBeforeProviderOrGateUse() {
		AtomicInteger calls = new AtomicInteger();
		LocalProviderPhaseGate gate = new LocalProviderPhaseGate();
		CaptionAcquisitionWorkflow workflow = new CaptionAcquisitionWorkflow(
				() -> disabledPreflight("PROVIDER_DISABLED"),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				(requestId, target, context) -> {
					calls.incrementAndGet();
					return readyAcquisition();
				},
				this.providerExecutor);

		OpenCaptionAcquisitionResult result = workflow.open(command(() -> false));

		assertThat(result).isInstanceOfSatisfying(
				OpenCaptionAcquisitionResult.Rejected.class,
				rejected -> {
					assertThat(rejected.input().normalizedUrl()).isEqualTo(TARGET.normalizedUrl());
					assertThat(rejected.access().decision()).isEqualTo(AccessDecision.NOT_EVALUATED);
					assertThat(rejected.document()).isNull();
					assertThat(rejected.acquisition().status()).isEqualTo(AcquisitionStatus.DISABLED);
					assertThat(rejected.acquisition().reasonCode()).isEqualTo("PROVIDER_DISABLED");
					assertThat(rejected.cleanup().status()).isEqualTo(CleanupStatus.NOT_APPLICABLE);
					assertThat(rejected.toString()).doesNotContain("instagram.com", TARGET.shortcode());
				});
		assertThat(calls).hasValue(0);
		ProviderLeaseAssertions.assertAvailable(gate);
	}

	@Test
	void acquisitionCannotRebasePastTheOriginalRequestDeadline() {
		AtomicLong now = new AtomicLong();
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> { }, now::get);
		var admission = ((AdmissionResult.Granted) coordinator.acquireRequest(
				new RequestAdmissionCommand(ProviderRoute.PREVIEW, 100L, () -> false))).lease();
		now.set(101L);
		AtomicInteger calls = new AtomicInteger();
		CaptionAcquisitionWorkflow workflow = new CaptionAcquisitionWorkflow(
				() -> new CaptionAcquisitionPreflight.Ready(CAPTION_CONTEXT),
				coordinator,
				(requestId, target, context) -> {
					calls.incrementAndGet();
					return readyAcquisition();
				},
				this.providerExecutor,
				now::get);
		OpenCaptionAcquisitionCommand command = new OpenCaptionAcquisitionCommand(
				"req-original-deadline", TARGET, Duration.ofSeconds(120), () -> false, admission);

		assertThatThrownBy(() -> workflow.open(command))
				.isInstanceOf(CancellationException.class);
		assertThat(calls).hasValue(0);
		admission.close();
		coordinator.close();
	}

	@Test
	void apifyGrantRechecksTheSeventySecondStartBudgetBeforeThePaidDispatch() {
		AtomicLong now = new AtomicLong();
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> { }, now::get);
		var admission = ((AdmissionResult.Granted) coordinator.acquireRequest(
				new RequestAdmissionCommand(
						ProviderRoute.PREVIEW,
						Duration.ofSeconds(200).toNanos(),
						() -> false))).lease();
		AtomicInteger calls = new AtomicInteger();
		CaptionAcquisitionWorkflow workflow = new CaptionAcquisitionWorkflow(
				() -> new CaptionAcquisitionPreflight.Ready(CAPTION_CONTEXT),
				coordinator,
				(requestId, target, context) -> {
					calls.incrementAndGet();
					return readyAcquisition();
				},
				this.providerExecutor,
				now::get);
		OpenCaptionAcquisitionCommand command = new OpenCaptionAcquisitionCommand(
				"req-post-grant-budget", TARGET, Duration.ofSeconds(120), () -> false,
				admission);

		assertThatThrownBy(() -> workflow.openPrepared(
				command,
				CAPTION_CONTEXT,
				() -> now.set(Duration.ofSeconds(51).toNanos()),
				Duration.ofSeconds(70).toNanos()))
				.isInstanceOf(CancellationException.class);

		assertThat(calls).hasValue(0);
		admission.close();
		coordinator.close();
	}

	@Test
	void openSessionPreservesHandoffAfterTheCleanupScopedPermitWasReleased() {
		AtomicInteger calls = new AtomicInteger();
		LocalProviderPhaseGate gate = new LocalProviderPhaseGate();
		CaptionAcquisitionWorkflow workflow = workflow(gate, (requestId, target, context) -> {
			calls.incrementAndGet();
			assertThat(target.normalizedUrl()).isEqualTo(TARGET.normalizedUrl());
			assertThat(context).isSameAs(CAPTION_CONTEXT);
			return readyAcquisition();
		});

		OpenCaptionAcquisitionResult result = workflow.open(command(() -> false));
		CaptionAcquisitionSession session =
				((OpenCaptionAcquisitionResult.Open) result).session();

		assertThat(calls).hasValue(1);
		assertThat(session.result().document().caption().text()).isNotBlank();
		assertThat(session.result().document().coverage().channels().body().omittedReason().name())
				.isEqualTo("NOT_REQUESTED_BY_SCOPE");
		ProviderLeaseAssertions.assertAvailable(gate);
		assertThat(session.toString()).doesNotContain(
				TARGET.normalizedUrl(), session.result().document().caption().text());

		session.close();
		session.close();
		ProviderLeaseAssertions.assertAvailable(gate);
	}

	@Test
	void preDispatchCancellationMakesZeroCallsAndNeverLeaksAStagePermit() {
		AtomicInteger calls = new AtomicInteger();
		LocalProviderPhaseGate gate = new LocalProviderPhaseGate();
		CaptionAcquisitionWorkflow workflow = workflow(gate, (requestId, target, context) -> {
			calls.incrementAndGet();
			return readyAcquisition();
		});

		assertThatThrownBy(() -> workflow.open(command(() -> true)))
				.isInstanceOf(CancellationException.class);
		assertThat(calls).hasValue(0);
		ProviderLeaseAssertions.assertAvailable(gate);
	}

	@Test
	void cancellationRestoredAfterCleanupAndUnexpectedFailureBothReleaseTheLease() {
		AtomicBoolean cancelled = new AtomicBoolean();
		LocalProviderPhaseGate canceledGate = new LocalProviderPhaseGate();
		CaptionAcquisitionWorkflow canceled = workflow(canceledGate, (requestId, target, context) -> {
			cancelled.set(true);
			return readyAcquisition();
		});
		assertThatThrownBy(() -> canceled.open(command(cancelled::get)))
				.isInstanceOf(CancellationException.class);
		ProviderLeaseAssertions.assertEventuallyAvailable(canceledGate);

		LocalProviderPhaseGate failedGate = new LocalProviderPhaseGate();
		CaptionAcquisitionWorkflow failed = workflow(failedGate, (requestId, target, context) -> {
			throw new IllegalStateException("synthetic provider defect");
		});
		assertThatThrownBy(() -> failed.open(command(() -> false)))
				.isInstanceOf(IllegalStateException.class);
		ProviderLeaseAssertions.assertAvailable(failedGate);
	}

	@Test
	void oneMillisecondBudgetMakesZeroProviderCallsAndLeavesTheGateAvailable() {
		AtomicInteger calls = new AtomicInteger();
		LocalProviderPhaseGate gate = new LocalProviderPhaseGate();
		CaptionAcquisitionWorkflow workflow = workflow(gate, (requestId, target, context) -> {
			calls.incrementAndGet();
			return readyAcquisition();
		});
		OpenCaptionAcquisitionCommand oneMillisecond = new OpenCaptionAcquisitionCommand(
				"req-expired-budget",
				TARGET,
				Duration.ofMillis(1),
				() -> false,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.previewAdmission());

		assertThatThrownBy(() -> workflow.open(oneMillisecond))
				.isInstanceOf(CancellationException.class);

		assertThat(calls).hasValue(0);
		ProviderLeaseAssertions.assertAvailable(gate);
	}

	@Test
	void midAcquisitionCancellationStopsFurtherCallsAndCompletesCleanup() throws Exception {
		AtomicBoolean cancelled = new AtomicBoolean();
		AtomicBoolean cleanupComplete = new AtomicBoolean();
		AtomicInteger acquisitionCalls = new AtomicInteger();
		AtomicInteger callsAfterCancellation = new AtomicInteger();
		CountDownLatch acquisitionStarted = new CountDownLatch(1);
		CountDownLatch cleanupFinished = new CountDownLatch(1);
		LocalProviderPhaseGate gate = new LocalProviderPhaseGate();
		CaptionAcquisitionWorkflow workflow = workflow(gate, (requestId, target, context) -> {
			acquisitionCalls.incrementAndGet();
			acquisitionStarted.countDown();
			try {
				new CountDownLatch(1).await();
				callsAfterCancellation.incrementAndGet();
			}
			catch (InterruptedException exception) {
				cleanupComplete.set(true);
				cleanupFinished.countDown();
				Thread.currentThread().interrupt();
			}
			return readyAcquisition();
		});

		try (ExecutorService caller = Executors.newVirtualThreadPerTaskExecutor()) {
			Future<OpenCaptionAcquisitionResult> result = caller.submit(
					() -> workflow.open(command(cancelled::get)));
			assertThat(acquisitionStarted.await(1, TimeUnit.SECONDS)).isTrue();

			cancelled.set(true);

			assertThatThrownBy(() -> result.get(2, TimeUnit.SECONDS))
					.isInstanceOf(ExecutionException.class)
					.hasCauseInstanceOf(CancellationException.class);
		}

		assertThat(cleanupFinished.await(1, TimeUnit.SECONDS)).isTrue();
		assertThat(cleanupComplete).isTrue();
		assertThat(acquisitionCalls).hasValue(1);
		assertThat(callsAfterCancellation).hasValue(0);
		ProviderLeaseAssertions.assertEventuallyAvailable(gate);
	}

	@Test
	void cancellationBeforeQueuedAcquisitionStartsDrainsWithoutInvokingProvider() throws Exception {
		CountDownLatch blockerStarted = new CountDownLatch(1);
		CountDownLatch releaseBlocker = new CountDownLatch(1);
		ThreadPoolExecutor stalledExecutor = new ThreadPoolExecutor(
				1, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
		AtomicBoolean cancelled = new AtomicBoolean();
		AtomicInteger providerCalls = new AtomicInteger();
		AtomicReference<Throwable> failure = new AtomicReference<>();
		var coordinator = com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator();
		try {
			stalledExecutor.submit(() -> {
				blockerStarted.countDown();
				releaseBlocker.await();
				return null;
			});
			assertThat(blockerStarted.await(1, TimeUnit.SECONDS)).isTrue();
			CaptionAcquisitionWorkflow workflow = new CaptionAcquisitionWorkflow(
					() -> new CaptionAcquisitionPreflight.Ready(CAPTION_CONTEXT),
					coordinator,
					(requestId, target, context) -> {
						providerCalls.incrementAndGet();
						return readyAcquisition();
					},
					stalledExecutor);

			Thread caller = Thread.ofVirtual().start(() -> {
				try {
					workflow.open(command(cancelled::get));
				}
				catch (Throwable throwable) {
					failure.set(throwable);
				}
			});
			awaitQueueSize(stalledExecutor, 1);
			cancelled.set(true);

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
	void completedAcquisitionSessionDoesNotHoldApifyWhileTheNextStageStarts() {
		AtomicInteger acquisitionCalls = new AtomicInteger();
		LocalProviderPhaseGate gate = new LocalProviderPhaseGate();
		CaptionAcquisition acquisition = (requestId, target, context) -> {
			acquisitionCalls.incrementAndGet();
			return readyAcquisition();
		};
		CaptionAcquisitionWorkflow workflow = workflow(gate, acquisition);
		CaptionAcquisitionSession publicSession = ((OpenCaptionAcquisitionResult.Open)
				workflow.open(command(() -> false))).session();

		ProviderPreflight combinedReady = () ->
				new ProviderPreflightResult.Ready(CAPTION_CONTEXT, PLACE_CONTEXT);
		try (ExecutorService executor = Executors.newThreadPerTaskExecutor(
				Thread.ofVirtual().factory())) {
			ExtractionPreviewService preview = new ExtractionPreviewService(
					combinedReady,
					workflow,
					(requestId, route, caption, context, budget, admission) -> {
						throw new AssertionError("busy preview must not reach model inference");
					},
					executor,
					com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator());

			assertThatThrownBy(() -> preview.preview(
					"req-preview-next-stage",
					TARGET,
					ExtractionRequestContext.startDefault()))
					.isInstanceOf(AssertionError.class)
					.hasMessageContaining("must not reach model inference");
			assertThat(acquisitionCalls).hasValue(2);
		}
		finally {
			publicSession.close();
		}
		ProviderLeaseAssertions.assertAvailable(gate);
	}

	private CaptionAcquisitionWorkflow workflow(
			LocalProviderPhaseGate gate,
			CaptionAcquisition acquisition) {
		return new CaptionAcquisitionWorkflow(
				() -> new CaptionAcquisitionPreflight.Ready(CAPTION_CONTEXT),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				acquisition,
				this.providerExecutor);
	}

	private static void awaitQueueSize(ThreadPoolExecutor executor, int expected) {
		long deadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
		while (executor.getQueue().size() < expected && System.nanoTime() < deadline) {
			Thread.onSpinWait();
		}
		assertThat(executor.getQueue()).hasSize(expected);
	}

	private static OpenCaptionAcquisitionCommand command(
			com.pinpop.extraction.application.port.in.CancellationSignal cancellation) {
		return new OpenCaptionAcquisitionCommand(
				"req-caption-boundary",
				TARGET,
				Duration.ofSeconds(120),
				cancellation,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.previewAdmission());
	}

	private static CaptionAcquisitionPreflight.Rejected disabledPreflight(String reasonCode) {
		return new CaptionAcquisitionPreflight.Rejected(
				new com.pinpop.extraction.application.port.out.AcquisitionOutcome(
						com.pinpop.extraction.application.port.out.AcquisitionStatus.DISABLED,
						reasonCode,
						false,
						List.of()),
				new com.pinpop.extraction.application.port.out.CleanupOutcome(
						com.pinpop.extraction.application.port.out.CleanupStatus.NOT_APPLICABLE,
						null,
						false,
						List.of()));
	}

	private static CaptionAcquisitionResult readyAcquisition() {
		try {
			JsonNode root = MAPPER.readTree(CaptionAcquisitionWorkflowTest.class.getClassLoader()
					.getResourceAsStream(
							"url-preview/contract/preview-response-ready-one-candidate.json")
					.readAllBytes());
			return new CaptionAcquisitionResult(
					MAPPER.treeToValue(root.get("acquisition"),
							com.pinpop.extraction.application.port.out.AcquisitionOutcome.class),
					MAPPER.treeToValue(root.get("cleanup"),
							com.pinpop.extraction.application.port.out.CleanupOutcome.class),
					MAPPER.treeToValue(root.get("access"),
							com.pinpop.extraction.application.port.out.AccessDescriptor.class),
					MAPPER.treeToValue(root.get("document"),
							com.pinpop.extraction.application.port.out.SourceDocument.class));
		}
		catch (Exception exception) {
			throw new IllegalStateException("failed to load canonical acquisition fixture", exception);
		}
	}

	private static CaptionAcquisitionResult publicDerivedAcquisitionWithCleanupFailure() {
		String collectedAt = "2026-09-08T12:34:56.789Z";
		com.pinpop.extraction.application.port.out.Caption caption =
				com.pinpop.extraction.application.port.out.Caption.fromRawText(
						"현재 공개 Caption");
		return new CaptionAcquisitionResult(
				new com.pinpop.extraction.application.port.out.AcquisitionOutcome(
						com.pinpop.extraction.application.port.out.AcquisitionStatus.SUCCEEDED,
						null, false, List.of()),
				new com.pinpop.extraction.application.port.out.CleanupOutcome(
						com.pinpop.extraction.application.port.out.CleanupStatus.FAILED,
						"PROVIDER_CLEANUP_FAILED", false, List.of()),
				new com.pinpop.extraction.application.port.out.AccessDescriptor(
						com.pinpop.extraction.application.port.out.AccessDecision
								.PUBLIC_URL_TRANSIENT_PREVIEW,
						com.pinpop.extraction.application.port.out.PreviewContract
								.ACCESS_POLICY_VERSION),
				new com.pinpop.extraction.application.port.out.SourceDocument(
						TARGET.normalizedUrl(), TARGET.shortcode(),
						com.pinpop.extraction.application.port.out.ResolvedContentType.POST,
						caption,
						com.pinpop.extraction.application.port.out.Coverage.forCaption(caption),
						new com.pinpop.extraction.application.port.out.Provenance(
								"APIFY_ACTOR", "apify/instagram-scraper", "3.1.24", "3.1.24",
								"apify-instagram-caption-public-derived-cache-v1",
								collectedAt)),
				new com.pinpop.extraction.application.port.out.SourcePreviewObservation(
						"https://cdninstagram.com/public-derived.jpg", collectedAt));
	}

	private static NormalizedInstagramUrl target() {
		return ((InstagramUrlValidation.Valid) InstagramUrlValidation.validate(
				"https://www.instagram.com/p/DLxk2AbcDe/")).url();
	}

	private static final class ProviderLeaseAssertions {

		private ProviderLeaseAssertions() {
		}

		private static void assertAvailable(LocalProviderPhaseGate gate) {
			var lease = gate.tryAcquire();
			assertThat(lease).isPresent();
			lease.orElseThrow().close();
		}

		private static void assertEventuallyAvailable(LocalProviderPhaseGate gate) {
			long deadlineNanos = System.nanoTime() + Duration.ofSeconds(1).toNanos();
			while (System.nanoTime() < deadlineNanos) {
				var lease = gate.tryAcquire();
				if (lease.isPresent()) {
					lease.orElseThrow().close();
					return;
				}
				Thread.onSpinWait();
			}
			var lease = gate.tryAcquire();
			assertThat(lease).as("provider lease released after cleanup").isPresent();
			lease.orElseThrow().close();
		}
	}
}
