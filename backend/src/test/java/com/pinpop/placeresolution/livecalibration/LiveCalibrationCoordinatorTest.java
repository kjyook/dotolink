package com.pinpop.placeresolution.livecalibration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LiveCalibrationCoordinatorTest {

	@Test
	void deterministicFifteenAttemptScheduleProducesExactCallsAndKeep(@TempDir Path parent)
			throws Exception {
		Path root = parent.resolve("calibration-15-v1");
		Files.createDirectory(root);
		Files.setPosixFilePermissions(root, EnumSet.of(
				PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_WRITE,
				PosixFilePermission.OWNER_EXECUTE));
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(root);
		AtomicLong clock = new AtomicLong();
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), store, clock::get);
		state.commitInitial();
		byte[] manifestBytes = LiveCalibrationTestFixtures.manifestJson()
				.getBytes(StandardCharsets.UTF_8);
		LiveCalibrationProtocol.Manifest manifest = LiveCalibrationProtocol.parseManifest(
				manifestBytes, "calibration-15-v1",
				LiveCalibrationProtocol.sha256(manifestBytes),
				new NormalizeInstagramUrlService());
		AtomicInteger sleeps = new AtomicInteger();
		LiveCalibrationCoordinator coordinator = new LiveCalibrationCoordinator(duration -> {
			assertThat(duration).isEqualTo(Duration.ofSeconds(5));
			sleeps.incrementAndGet();
			clock.addAndGet(duration.toNanos());
		}, () -> {
			throw new AssertionError("hard bound must not fire");
		});

		LiveCalibrationReport.Report report = coordinator.run(manifest, state, command -> {
			int ordinal = Integer.parseInt(command.requestId().substring(
					command.requestId().length() - 2));
			long apify = ordinal == 15 ? 20_000 : 12_000;
			long cleanupMillis = ordinal == 15 ? 3_000 : 2_000;
			long geminiMillis = ordinal == 15 ? 6_000 : 4_000;
			long kakaoMillis = ordinal == 15 ? 2_000 : 1_000;
			LiveCalibrationRunState.Dispatch acquisition = state.beforeApify(
					LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
			clock.addAndGet(Duration.ofMillis(apify).toNanos());
			state.after(acquisition, true);
			LiveCalibrationRunState.Dispatch cleanup = state.beforeApify(
					LiveCalibrationRunState.ApifyStage.CLEANUP, false);
			clock.addAndGet(Duration.ofMillis(cleanupMillis).toNanos());
			state.after(cleanup, true);
			LiveCalibrationRunState.Dispatch gemini = state.beforeGemini();
			clock.addAndGet(Duration.ofMillis(geminiMillis).toNanos());
			state.after(gemini, true);
			for (int call = 0; call < 10; call++) {
				LiveCalibrationRunState.Dispatch kakao = state.beforeKakao();
				clock.addAndGet(Duration.ofMillis(kakaoMillis).toNanos());
				state.after(kakao, true);
			}
			return LiveCalibrationTestFixtures.eligibleResult(command.requestId());
		});

		assertThat(sleeps).hasValue(14);
		assertThat(report.status()).isEqualTo(LiveCalibrationReport.Status.COMPLETE);
		assertThat(report.calibrationDisposition())
				.isEqualTo(LiveCalibrationReport.Disposition.KEEP_PP154_INPUT);
		assertThat(report.cumulativeProviderCalls())
				.isEqualTo(new LiveCalibrationReport.Calls(15, 15, 150));
		assertThat(report.requests()).extracting(LiveCalibrationReport.RequestRow::ordinal)
				.containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1, 15)
						.boxed().toList());
		assertThat(Files.readString(store.reportPath()))
				.doesNotContain(
						"instagram.com", "TestCase", "synthetic calibration caption",
						"SOURCE_CAPTION_JSON", "APIFY_ACTOR", "apify/instagram-scraper",
						"/private/tmp", "secret");
	}

	@Test
	void firstProtocolFailureStopsWithoutRetryReplacementOrCooldown(@TempDir Path parent)
			throws Exception {
		Path root = parent.resolve("calibration-15-v1");
		Files.createDirectory(root);
		Files.setPosixFilePermissions(root, EnumSet.of(
				PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_WRITE,
				PosixFilePermission.OWNER_EXECUTE));
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(root);
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), store, System::nanoTime);
		state.commitInitial();
		byte[] manifestBytes = LiveCalibrationTestFixtures.manifestJson()
				.getBytes(StandardCharsets.UTF_8);
		LiveCalibrationProtocol.Manifest manifest = LiveCalibrationProtocol.parseManifest(
				manifestBytes, "calibration-15-v1",
				LiveCalibrationProtocol.sha256(manifestBytes),
				new NormalizeInstagramUrlService());
		AtomicInteger calls = new AtomicInteger();
		AtomicInteger sleeps = new AtomicInteger();
		LiveCalibrationCoordinator coordinator = new LiveCalibrationCoordinator(duration -> {
			assertThat(duration).isEqualTo(Duration.ofSeconds(5));
			sleeps.incrementAndGet();
		}, () -> {
			throw new AssertionError("hard bound must not fire");
		});

		LiveCalibrationReport.Report report = coordinator.run(manifest, state, command -> {
			calls.incrementAndGet();
			return new ResolvePlaceCandidatesResult.Rejected(
					ResolvePlaceCandidatesResult.InputFailure.INVALID_URL);
		});

		assertThat(calls).hasValue(1);
		assertThat(sleeps).hasValue(0);
		assertThat(report.status()).isEqualTo(LiveCalibrationReport.Status.STOPPED);
		assertThat(report.attemptedRequestCount()).isEqualTo(1);
		assertThat(report.completedRequestCount()).isEqualTo(1);
		assertThat(report.calibrationDisposition())
				.isEqualTo(LiveCalibrationReport.Disposition.DIAGNOSTIC_ONLY);
	}

	@Test
	void concurrentKakaoCompletionOrderIsCanonicalizedByDuration(@TempDir Path parent)
			throws Exception {
		Path root = parent.resolve("calibration-15-v1");
		Files.createDirectory(root);
		Files.setPosixFilePermissions(root, EnumSet.of(
				PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_WRITE,
				PosixFilePermission.OWNER_EXECUTE));
		AtomicLong clock = new AtomicLong();
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(root), clock::get);
		state.beginAttempt("case01", 1, 1);
		state.beforeResolution();

		LiveCalibrationRunState.Dispatch acquisition = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
		clock.addAndGet(Duration.ofSeconds(1).toNanos());
		state.after(acquisition, true);
		LiveCalibrationRunState.Dispatch cleanup = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false);
		clock.addAndGet(Duration.ofSeconds(1).toNanos());
		state.after(cleanup, true);
		LiveCalibrationRunState.Dispatch gemini = state.beforeGemini();
		clock.addAndGet(Duration.ofSeconds(1).toNanos());
		state.after(gemini, true);

		LiveCalibrationRunState.Dispatch first = state.beforeKakao();
		clock.addAndGet(Duration.ofSeconds(9).toNanos());
		LiveCalibrationRunState.Dispatch second = state.beforeKakao();
		clock.addAndGet(Duration.ofSeconds(1).toNanos());
		state.after(first, true);
		clock.addAndGet(Duration.ofSeconds(1).toNanos());
		state.after(second, true);

		state.afterResolution();
		state.finish(LiveCalibrationTestFixtures.eligibleResult("request-01"), null);
		LiveCalibrationReport.Report report = state.finishRun();

		assertThat(report.requests().getFirst().kakaoCallMillis())
				.containsExactly(2_000L, 10_000L);
	}

	@Test
	void kakaoPhaseIncludesAdapterAndLookupTaskTailAfterHttpExchangeReturns(
			@TempDir Path parent) throws Exception {
		Path root = ownerOnlyRoot(parent);
		AtomicLong clock = new AtomicLong();
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(root), clock::get);
		state.beginAttempt("case01", 1, 1);
		state.beforeResolution();
		LiveCalibrationRunState.Dispatch acquisition = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
		clock.addAndGet(Duration.ofSeconds(1).toNanos());
		state.after(acquisition, true);
		LiveCalibrationRunState.Dispatch cleanup = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false);
		clock.addAndGet(Duration.ofSeconds(1).toNanos());
		state.after(cleanup, true);
		LiveCalibrationRunState.Dispatch gemini = state.beforeGemini();
		clock.addAndGet(Duration.ofSeconds(1).toNanos());
		state.after(gemini, true);

		var delegate = Executors.newSingleThreadExecutor();
		var lookupExecutor = new LiveCalibrationLookupExecutor(delegate, state);
		try {
			lookupExecutor.submit(() -> {
				LiveCalibrationRunState.Dispatch kakao = state.beforeKakao();
				clock.addAndGet(Duration.ofSeconds(1).toNanos());
				state.after(kakao, true);
				// Production response parsing and Future task completion happen after send().
				clock.addAndGet(Duration.ofSeconds(2).toNanos());
			}).get(5, TimeUnit.SECONDS);
		}
		finally {
			lookupExecutor.shutdown();
			assertThat(lookupExecutor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
		}

		state.afterResolution();
		state.finish(LiveCalibrationTestFixtures.eligibleResult("request-01"), null);
		LiveCalibrationReport.RequestRow row = state.finishRun().requests().getFirst();

		assertThat(row.kakaoCallMillis()).containsExactly(1_000L);
		assertThat(row.kakaoPhaseMillis()).isEqualTo(3_000L);
		assertThat(row.endToEndMillis()).isEqualTo(6_000L);
	}

	@Test
	void resolutionEndWaitsForTrackedLookupTerminalBeyondTheServiceCancellationLatch(
			@TempDir Path parent) throws Exception {
		AtomicLong clock = new AtomicLong();
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(ownerOnlyRoot(parent)), clock::get);
		state.beginAttempt("case01", 1, 1);
		state.beforeResolution();
		LiveCalibrationRunState.Dispatch acquisition = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
		state.after(acquisition, true);
		LiveCalibrationRunState.Dispatch cleanup = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false);
		state.after(cleanup, true);
		LiveCalibrationRunState.Dispatch gemini = state.beforeGemini();
		state.after(gemini, true);

		CountDownLatch serviceLatch = new CountDownLatch(1);
		CountDownLatch allowTaskTerminal = new CountDownLatch(1);
		var lookupDelegate = Executors.newSingleThreadExecutor();
		var lookupExecutor = new LiveCalibrationLookupExecutor(lookupDelegate, state);
		var resolutionExecutor = Executors.newSingleThreadExecutor();
		try {
			var lookupFuture = lookupExecutor.submit(() -> {
				LiveCalibrationRunState.Dispatch kakao = state.beforeKakao();
				state.after(kakao, true);
				// Mirrors production's cancellation-drain latch before the callable returns.
				serviceLatch.countDown();
				try {
					if (!allowTaskTerminal.await(5, TimeUnit.SECONDS)) {
						throw new AssertionError("lookup terminal was not released");
					}
				}
				catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					throw new AssertionError(exception);
				}
			});
			assertThat(serviceLatch.await(5, TimeUnit.SECONDS)).isTrue();
			var resolutionEnd = resolutionExecutor.submit(state::afterResolution);
			assertThatThrownBy(() -> resolutionEnd.get(50, TimeUnit.MILLISECONDS))
					.isInstanceOf(java.util.concurrent.TimeoutException.class);

			allowTaskTerminal.countDown();
			lookupFuture.get(5, TimeUnit.SECONDS);
			resolutionEnd.get(5, TimeUnit.SECONDS);
			state.finish(LiveCalibrationTestFixtures.eligibleResult("request-01"), null);
		}
		finally {
			allowTaskTerminal.countDown();
			lookupExecutor.shutdown();
			resolutionExecutor.shutdown();
			assertThat(lookupExecutor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
			assertThat(resolutionExecutor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
		}
	}

	@Test
	void thirdConcurrentKakaoDispatchIsRejectedBeforeWriteAheadAccounting(
			@TempDir Path parent) throws Exception {
		Path root = ownerOnlyRoot(parent);
		AtomicLong clock = new AtomicLong();
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(root);
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), store, clock::get);
		state.beginAttempt("case01", 1, 1);
		state.beforeResolution();
		LiveCalibrationRunState.Dispatch acquisition = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
		state.after(acquisition, true);
		LiveCalibrationRunState.Dispatch cleanup = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false);
		state.after(cleanup, true);
		LiveCalibrationRunState.Dispatch gemini = state.beforeGemini();
		state.after(gemini, true);
		state.beforeKakao();
		state.beforeKakao();

		assertThatThrownBy(state::beforeKakao)
				.isInstanceOf(LiveCalibrationRunState.StateFailure.class)
				.hasMessage(LiveCalibrationReport.Reason.CALL_CAP_EXCEEDED.name());
		assertThat(Files.readString(store.reportPath()))
				.contains("\"kakao\":2")
				.doesNotContain("\"kakao\":3");
	}

	@Test
	void reportDriftBlocksEveryFurtherNonCleanupDispatchButStillAllowsCleanup(
			@TempDir Path parent) throws Exception {
		Path root = ownerOnlyRoot(parent);
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(root);
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), store, System::nanoTime);
		state.beginAttempt("case01", 1, 1);
		state.beforeResolution();
		LiveCalibrationRunState.Dispatch acquisition = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
		state.after(acquisition, true);
		Files.writeString(store.reportPath(), "{}", StandardCharsets.UTF_8);

		assertThatThrownBy(() -> state.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, false))
				.isInstanceOf(LiveCalibrationRunState.StateFailure.class)
				.hasMessage(LiveCalibrationReport.Reason.REPORT_INTEGRITY_FAILED.name());

		LiveCalibrationRunState.Dispatch cleanup = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false);
		assertThat(cleanup.apifyStage())
				.isEqualTo(LiveCalibrationRunState.ApifyStage.CLEANUP);
	}

	@Test
	void endToEndClockStartsOnlyAfterTheInitialRunningSnapshotIsDurable(@TempDir Path parent)
			throws Exception {
		Path root = parent.resolve("calibration-15-v1");
		Files.createDirectory(root);
		Files.setPosixFilePermissions(root, EnumSet.of(
				PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_WRITE,
				PosixFilePermission.OWNER_EXECUTE));
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(root);
		AtomicLong clockReads = new AtomicLong();
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), store, () -> {
					assertThat(store.reportPath()).exists();
					return clockReads.incrementAndGet();
				});

		state.beginAttempt("case01", 1, 1);

		assertThat(clockReads).hasValue(0);
		state.beforeResolution();
		assertThat(clockReads).hasValue(1);
	}

	@Test
	void duplicateCompletionAndCleanupOverlapFailAsTimingProtocolViolations(@TempDir Path parent)
			throws Exception {
		Path root = ownerOnlyRoot(parent);
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(root), System::nanoTime);
		state.beginAttempt("case01", 1, 1);
		state.beforeResolution();
		LiveCalibrationRunState.Dispatch acquisition = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
		state.after(acquisition, true);

		assertThatThrownBy(() -> state.after(acquisition, true))
				.isInstanceOf(LiveCalibrationRunState.StateFailure.class)
				.hasMessage(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID.name());

		Path secondRoot = parent.resolve("calibration-15-v2");
		Files.createDirectory(secondRoot);
		Files.setPosixFilePermissions(secondRoot, EnumSet.of(
				PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_WRITE,
				PosixFilePermission.OWNER_EXECUTE));
		LiveCalibrationRunState overlap = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(secondRoot), System::nanoTime);
		overlap.beginAttempt("case01", 1, 1);
		overlap.beforeResolution();
		LiveCalibrationRunState.Dispatch first = overlap.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
		overlap.after(first, true);
		LiveCalibrationRunState.Dispatch cleanup = overlap.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false);
		overlap.after(cleanup, true);
		overlap.beforeGemini();

		assertThatThrownBy(() -> overlap.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false))
				.isInstanceOf(LiveCalibrationRunState.StateFailure.class)
				.hasMessage(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID.name());
	}

	@Test
	void activeApifyStageOverlapAndCrossStageClockRegressionFailClosed(
			@TempDir Path parent) throws Exception {
		LiveCalibrationRunState acquisitionOverlap = stateAt(parent, "overlap-acquisition",
				System::nanoTime);
		acquisitionOverlap.beginAttempt("case01", 1, 1);
		acquisitionOverlap.beforeResolution();
		LiveCalibrationRunState.Dispatch firstAcquisition = acquisitionOverlap.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
		acquisitionOverlap.after(firstAcquisition, true);
		acquisitionOverlap.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, false);
		assertThatThrownBy(() -> acquisitionOverlap.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false))
				.isInstanceOf(LiveCalibrationRunState.StateFailure.class)
				.hasMessage(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID.name());

		LiveCalibrationRunState cleanupOverlap = stateAt(parent, "overlap-cleanup",
				System::nanoTime);
		cleanupOverlap.beginAttempt("case01", 1, 1);
		cleanupOverlap.beforeResolution();
		LiveCalibrationRunState.Dispatch acquisition = cleanupOverlap.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
		cleanupOverlap.after(acquisition, true);
		LiveCalibrationRunState.Dispatch firstCleanup = cleanupOverlap.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false);
		cleanupOverlap.after(firstCleanup, true);
		cleanupOverlap.beforeApify(LiveCalibrationRunState.ApifyStage.CLEANUP, false);
		assertThatThrownBy(cleanupOverlap::beforeGemini)
				.isInstanceOf(LiveCalibrationRunState.StateFailure.class)
				.hasMessage(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID.name());

		AtomicLong clock = new AtomicLong();
		LiveCalibrationRunState regressed = stateAt(parent, "regressed-clock", clock::get);
		regressed.beginAttempt("case01", 1, 1);
		regressed.beforeResolution();
		LiveCalibrationRunState.Dispatch timedAcquisition = regressed.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
		clock.set(10);
		regressed.after(timedAcquisition, true);
		clock.set(9);
		assertThatThrownBy(() -> regressed.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false))
				.isInstanceOf(LiveCalibrationRunState.StateFailure.class)
				.hasMessage(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID.name());
	}

	@Test
	void unfinishedProviderDispatchBecomesDurableDiagnosticInsteadOfDefect(
			@TempDir Path parent) throws Exception {
		Path root = ownerOnlyRoot(parent);
		AtomicLong clock = new AtomicLong();
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(root), clock::get);
		state.beginAttempt("case01", 1, 1);
		state.beforeResolution();
		LiveCalibrationRunState.Dispatch acquisition = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
		state.after(acquisition, true);
		LiveCalibrationRunState.Dispatch cleanup = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false);
		state.after(cleanup, true);
		LiveCalibrationRunState.Dispatch gemini = state.beforeGemini();
		state.after(gemini, true);
		state.beforeKakao();

		state.finish(LiveCalibrationTestFixtures.eligibleResult("request-01"), null);
		LiveCalibrationReport.Report report = state.finishRun();

		assertThat(report.status()).isEqualTo(LiveCalibrationReport.Status.STOPPED);
		assertThat(report.stopReason())
				.isEqualTo(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		assertThat(report.failedCalibrationRules()).contains(
				LiveCalibrationReport.Rule.KAKAO_CALL_COUNT_OUT_OF_RANGE,
				LiveCalibrationReport.Rule.SAFETY_OR_INTEGRITY_FAILURE);
		assertThat(LiveCalibrationReport.exitCode(report)).isEqualTo(21);
	}

	@Test
	void approvedTimingProfilePreservesEveryProductionBoundary() {
		LiveCalibrationCoordinator.Timing timing = LiveCalibrationCoordinator.APPROVED_TIMING;

		assertThat(timing.requestBudget()).isEqualTo(Duration.ofSeconds(120));
		assertThat(timing.attemptTrigger()).isEqualTo(Duration.ofSeconds(125));
		assertThat(timing.attemptHardBound()).isEqualTo(Duration.ofSeconds(150));
		assertThat(timing.processTrigger()).isEqualTo(Duration.ofMinutes(39).plusSeconds(35));
		assertThat(timing.processHardBound()).isEqualTo(Duration.ofMinutes(40));
		assertThat(timing.killPoll()).isEqualTo(Duration.ofMillis(100));
		assertThat(timing.cooldown()).isEqualTo(Duration.ofSeconds(5));
	}

	@Test
	void defaultWatchdogSchedulersPreserveIndependentNamedDaemonPlatformThreadsAndPolicies() {
		LiveCalibrationCoordinator.WatchdogSchedulerFactory factory =
				new LiveCalibrationCoordinator.DefaultWatchdogSchedulerFactory();
		List<ScheduledThreadPoolExecutor> schedulers = List.of(
				factory.createAttemptCooperativeScheduler(),
				factory.createAttemptAbsoluteScheduler(),
				factory.createProcessCooperativeScheduler(),
				factory.createProcessAbsoluteScheduler());
		List<String> names = List.of(
				"pinpop-live-calibration-watchdog",
				"pinpop-live-calibration-hard-stop",
				"pinpop-live-calibration-process-watchdog",
				"pinpop-live-calibration-process-hard-stop");
		try {
			assertThat(schedulers).doesNotHaveDuplicates();
			for (int index = 0; index < schedulers.size(); index++) {
				ScheduledThreadPoolExecutor scheduler = schedulers.get(index);
				Thread thread = scheduler.getThreadFactory().newThread(() -> { });
				assertThat(scheduler.getCorePoolSize()).isEqualTo(1);
				assertThat(scheduler.getContinueExistingPeriodicTasksAfterShutdownPolicy())
						.isFalse();
				assertThat(scheduler.getExecuteExistingDelayedTasksAfterShutdownPolicy())
						.isFalse();
				assertThat(thread.getName()).isEqualTo(names.get(index));
				assertThat(thread.isDaemon()).isTrue();
				assertThat(thread.isVirtual()).isFalse();
			}
		}
		finally {
			schedulers.forEach(ScheduledThreadPoolExecutor::shutdownNow);
		}
	}

	@Test
	void cooperativeAttemptTriggerAllowsCleanupThenStopsWithoutDownstreamDispatch(
			@TempDir Path parent) throws Exception {
		Path root = ownerOnlyRoot(parent);
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(root), System::nanoTime);
		state.commitInitial();
		ManualWatchdogSchedulerFactory schedulers = new ManualWatchdogSchedulerFactory();
		AtomicInteger hardStopCalls = new AtomicInteger();
		AtomicInteger cleanupCount = new AtomicInteger();
		AtomicInteger cancellationObservations = new AtomicInteger();
		CountDownLatch acquisitionCompleted = new CountDownLatch(1);
		LiveCalibrationCoordinator coordinator = new LiveCalibrationCoordinator(
				duration -> { },
				hardStopCalls::incrementAndGet,
				LiveCalibrationCoordinator.APPROVED_TIMING,
				schedulers);
		ControlRun<LiveCalibrationReport.Report> control = ControlRun.start(
				"pinpop-live-calibration-test-attempt-cooperative-control",
				() -> coordinator.run(manifest(), state, command -> {
					LiveCalibrationRunState.Dispatch acquisition = state.beforeApify(
							LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
					state.after(acquisition, true);
					acquisitionCompleted.countDown();
					awaitCondition(
							command.cancellation()::isCancelled,
							"attempt cooperative cancellation");
					cancellationObservations.incrementAndGet();
					LiveCalibrationRunState.Dispatch cleanup = state.beforeApify(
							LiveCalibrationRunState.ApifyStage.CLEANUP, false);
					state.after(cleanup, true);
					cleanupCount.incrementAndGet();
					return LiveCalibrationTestFixtures.eligibleResult(command.requestId());
				}));

		awaitEvent(acquisitionCompleted, "attempt acquisition completion");
		ManualScheduledTask<?> attemptCooperative =
				schedulers.attemptCooperative().onlyOneShotTask();
		attemptCooperative.runExactlyOnce();
		LiveCalibrationReport.Report report = control.awaitResult();

		assertThat(cleanupCount).hasValue(1);
		assertThat(report.status()).isEqualTo(LiveCalibrationReport.Status.STOPPED);
		assertThat(report.stopReason())
				.isEqualTo(LiveCalibrationReport.Reason.OUTER_WATCHDOG_EXCEEDED);
		assertThat(report.cumulativeProviderCalls())
				.isEqualTo(new LiveCalibrationReport.Calls(1, 0, 0));
		assertThat(report.attemptedRequestCount()).isEqualTo(1);
		assertThat(cancellationObservations).hasValue(1);
		assertThat(hardStopCalls).hasValue(0);
		assertThat(attemptCooperative.runCount()).isEqualTo(1);
		assertThat(schedulers.attemptAbsolute().onlyOneShotTask().isCancelled()).isTrue();
		assertThat(schedulers.attemptCooperative().onlyPeriodicTask().isCancelled()).isTrue();
		assertThat(schedulers.processCooperative().onlyOneShotTask().isCancelled()).isTrue();
		assertThat(schedulers.processAbsolute().onlyOneShotTask().isCancelled()).isTrue();
	}

	@Test
	void attemptAbsoluteBoundInvokesExit22WithoutAnotherReportWrite(@TempDir Path parent)
			throws Exception {
		Path root = ownerOnlyRoot(parent);
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(root);
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), store, System::nanoTime);
		state.commitInitial();
		ManualWatchdogSchedulerFactory schedulers = new ManualWatchdogSchedulerFactory();
		AtomicReference<byte[]> bytesAtHardStop = new AtomicReference<>();
		AtomicInteger hardStopCalls = new AtomicInteger();
		AtomicReference<Thread> hardStopThread = new AtomicReference<>();
		CountDownLatch resolverEntered = new CountDownLatch(1);
		CountDownLatch releaseResolver = new CountDownLatch(1);
		LiveCalibrationCoordinator coordinator = new LiveCalibrationCoordinator(
				duration -> { },
				() -> {
					hardStopThread.set(Thread.currentThread());
					hardStopCalls.incrementAndGet();
					try {
						bytesAtHardStop.set(Files.readAllBytes(store.reportPath()));
					}
					catch (Exception exception) {
						throw new AssertionError(exception);
					}
				},
				LiveCalibrationCoordinator.APPROVED_TIMING,
				schedulers);
		ControlRun<LiveCalibrationReport.Report> control = ControlRun.start(
				"pinpop-live-calibration-test-attempt-control",
				() -> coordinator.run(manifest(), state, command -> {
					resolverEntered.countDown();
					awaitEvent(releaseResolver, "attempt resolver release");
					return LiveCalibrationTestFixtures.eligibleResult(command.requestId());
				}));

		awaitEvent(resolverEntered, "attempt resolver entry");
		assertThat(hardStopCalls).hasValue(0);
		assertThat(schedulers.attemptCooperative().oneShotTaskCount()).isEqualTo(1);
		assertThat(schedulers.attemptCooperative().periodicTaskCount()).isEqualTo(1);
		ManualScheduledTask<?> attemptAbsolute =
				schedulers.attemptAbsolute().onlyOneShotTask();
		attemptAbsolute.runExactlyOnce();
		assertThat(hardStopCalls).hasValue(1);
		assertThat(hardStopThread).hasValue(Thread.currentThread());
		releaseResolver.countDown();

		assertThat(control.awaitFailure())
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("hard stop returned");

		assertThat(bytesAtHardStop.get()).isNotNull();
		assertThat(Files.readAllBytes(store.reportPath())).isEqualTo(bytesAtHardStop.get());
		assertThat(new String(bytesAtHardStop.get(), StandardCharsets.UTF_8))
				.contains("\"status\":\"RUNNING\"")
				.contains("\"state\":\"RUNNING\"")
				.doesNotContain("\"status\":\"STOPPED\"", "\"status\":\"COMPLETE\"");
		assertThat(attemptAbsolute.runCount()).isEqualTo(1);
		assertThat(attemptAbsolute.isCancelled()).isFalse();
		assertThat(schedulers.attemptCooperative().onlyOneShotTask().isCancelled()).isTrue();
		assertThat(schedulers.attemptCooperative().onlyPeriodicTask().isCancelled()).isTrue();
		assertThat(schedulers.processCooperative().onlyOneShotTask().isCancelled()).isTrue();
		assertThat(schedulers.processAbsolute().onlyOneShotTask().isCancelled()).isTrue();
	}

	@Test
	void processCooperativeTriggerStopsTheCurrentRequestBeforeTheAbsoluteBound(
			@TempDir Path parent) throws Exception {
		Path root = ownerOnlyRoot(parent);
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(root), System::nanoTime);
		state.commitInitial();
		ManualWatchdogSchedulerFactory schedulers = new ManualWatchdogSchedulerFactory();
		AtomicInteger hardStopCalls = new AtomicInteger();
		AtomicInteger cancellationObservations = new AtomicInteger();
		CountDownLatch resolverEntered = new CountDownLatch(1);
		CountDownLatch cancellationObserved = new CountDownLatch(1);
		LiveCalibrationCoordinator coordinator = new LiveCalibrationCoordinator(
				duration -> { },
				hardStopCalls::incrementAndGet,
				LiveCalibrationCoordinator.APPROVED_TIMING,
				schedulers);
		ControlRun<LiveCalibrationReport.Report> control = ControlRun.start(
				"pinpop-live-calibration-test-process-cooperative-control",
				() -> coordinator.run(manifest(), state, command -> {
					resolverEntered.countDown();
					awaitCondition(
							command.cancellation()::isCancelled,
							"process cooperative cancellation");
					cancellationObservations.incrementAndGet();
					cancellationObserved.countDown();
					return LiveCalibrationTestFixtures.eligibleResult(command.requestId());
				}));

		awaitEvent(resolverEntered, "process cooperative resolver entry");
		assertThat(hardStopCalls).hasValue(0);
		ManualScheduledTask<?> processCooperative =
				schedulers.processCooperative().onlyOneShotTask();
		processCooperative.runExactlyOnce();
		awaitEvent(cancellationObserved, "process cooperative cancellation observation");
		LiveCalibrationReport.Report report = control.awaitResult();

		assertThat(report.status()).isEqualTo(LiveCalibrationReport.Status.STOPPED);
		assertThat(report.stopReason())
				.isEqualTo(LiveCalibrationReport.Reason.PROCESS_WATCHDOG_EXCEEDED);
		assertThat(cancellationObservations).hasValue(1);
		assertThat(hardStopCalls).hasValue(0);
		assertThat(processCooperative.runCount()).isEqualTo(1);
		assertThat(processCooperative.isCancelled()).isFalse();
		assertThat(schedulers.processAbsolute().onlyOneShotTask().isCancelled()).isTrue();
		assertThat(schedulers.attemptCooperative().onlyOneShotTask().isCancelled()).isTrue();
		assertThat(schedulers.attemptCooperative().onlyPeriodicTask().isCancelled()).isTrue();
		assertThat(schedulers.attemptAbsolute().onlyOneShotTask().isCancelled()).isTrue();
	}

	@Test
	void returnedProcessHardStopCannotCommitAfterTheAbsoluteBoundary(@TempDir Path parent)
			throws Exception {
		Path root = ownerOnlyRoot(parent);
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(root);
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), store, System::nanoTime);
		state.commitInitial();
		ManualWatchdogSchedulerFactory schedulers = new ManualWatchdogSchedulerFactory();
		AtomicReference<byte[]> bytesAtHardStop = new AtomicReference<>();
		AtomicInteger hardStopCalls = new AtomicInteger();
		AtomicReference<Thread> hardStopThread = new AtomicReference<>();
		AtomicReference<Boolean> cancellationBeforeReturn = new AtomicReference<>();
		CountDownLatch resolverEntered = new CountDownLatch(1);
		CountDownLatch releaseResolver = new CountDownLatch(1);
		LiveCalibrationCoordinator coordinator = new LiveCalibrationCoordinator(
				duration -> { },
				() -> {
					hardStopThread.set(Thread.currentThread());
					hardStopCalls.incrementAndGet();
					try {
						bytesAtHardStop.set(Files.readAllBytes(store.reportPath()));
					}
					catch (Exception exception) {
						throw new AssertionError(exception);
					}
				},
				LiveCalibrationCoordinator.APPROVED_TIMING,
				schedulers);
		ControlRun<LiveCalibrationReport.Report> control = ControlRun.start(
				"pinpop-live-calibration-test-returned-process-control",
				() -> coordinator.run(manifest(), state, command -> {
					resolverEntered.countDown();
					awaitEvent(releaseResolver, "returned process resolver release");
					cancellationBeforeReturn.set(command.cancellation().isCancelled());
					return LiveCalibrationTestFixtures.eligibleResult(command.requestId());
				}));

		awaitEvent(resolverEntered, "returned process resolver entry");
		assertThat(hardStopCalls).hasValue(0);
		ManualScheduledTask<?> processAbsolute =
				schedulers.processAbsolute().onlyOneShotTask();
		processAbsolute.runExactlyOnce();
		assertThat(hardStopCalls).hasValue(1);
		assertThat(hardStopThread).hasValue(Thread.currentThread());
		releaseResolver.countDown();

		assertThat(control.awaitFailure())
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("hard stop returned");

		assertThat(bytesAtHardStop.get()).isNotNull();
		assertThat(Files.readAllBytes(store.reportPath())).isEqualTo(bytesAtHardStop.get());
		assertThat(new String(bytesAtHardStop.get(), StandardCharsets.UTF_8))
				.contains("\"status\":\"RUNNING\"")
				.contains("\"state\":\"RUNNING\"")
				.doesNotContain("\"status\":\"STOPPED\"", "\"status\":\"COMPLETE\"");
		assertThat(cancellationBeforeReturn).hasValue(false);
		assertThat(processAbsolute.runCount()).isEqualTo(1);
		assertThat(processAbsolute.isCancelled()).isFalse();
		assertThat(schedulers.processCooperative().onlyOneShotTask().isCancelled()).isTrue();
		assertThat(schedulers.attemptCooperative().onlyOneShotTask().isCancelled()).isTrue();
		assertThat(schedulers.attemptCooperative().onlyPeriodicTask().isCancelled()).isTrue();
		assertThat(schedulers.attemptAbsolute().onlyOneShotTask().isCancelled()).isTrue();
	}

	@Test
	void absoluteProcessWatchdogIsIndependentFromBlockedCooperativeSignalling(
			@TempDir Path parent) throws Exception {
		Path root = ownerOnlyRoot(parent);
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(root), System::nanoTime);
		state.commitInitial();
		ManualWatchdogSchedulerFactory schedulers = new ManualWatchdogSchedulerFactory();
		AtomicReference<Boolean> requestOwnsStateMonitor = new AtomicReference<>(false);
		AtomicReference<Boolean> hardStopObservedBlockedSignal = new AtomicReference<>(false);
		AtomicReference<Boolean> hardStopObservedIncompleteCooperativeTask =
				new AtomicReference<>(false);
		AtomicInteger hardStopCalls = new AtomicInteger();
		CountDownLatch stateMonitorHeld = new CountDownLatch(1);
		CountDownLatch releaseStateMonitor = new CountDownLatch(1);
		LiveCalibrationCoordinator coordinator = new LiveCalibrationCoordinator(
				duration -> { },
				() -> {
					hardStopCalls.incrementAndGet();
					hardStopObservedBlockedSignal.set(requestOwnsStateMonitor.get());
					hardStopObservedIncompleteCooperativeTask.set(
							!schedulers.processCooperative().onlyOneShotTask()
									.runnableCompleted());
				},
				LiveCalibrationCoordinator.APPROVED_TIMING,
				schedulers);
		LiveCalibrationCoordinator.ProcessWatchdog watchdog = coordinator.processWatchdog(state);
		ControlRun<LiveCalibrationReport.Report> control = ControlRun.start(
				"pinpop-live-calibration-test-blocked-process-control",
				() -> {
					try (watchdog) {
						return coordinator.run(manifest(), state, command -> {
							synchronized (state) {
								requestOwnsStateMonitor.set(true);
								stateMonitorHeld.countDown();
								try {
									awaitEvent(
											releaseStateMonitor,
											"blocked process state monitor release");
								}
								finally {
									requestOwnsStateMonitor.set(false);
								}
								return LiveCalibrationTestFixtures.eligibleResult(
										command.requestId());
							}
						}, watchdog);
					}
				});

		awaitEvent(stateMonitorHeld, "blocked process state monitor ownership");
		ManualScheduledTask<?> processCooperative =
				schedulers.processCooperative().onlyOneShotTask();
		ControlRun<Void> cooperativeControl = ControlRun.start(
				"pinpop-live-calibration-test-process-signal-control",
				() -> {
					processCooperative.runExactlyOnce();
					return null;
				});
		processCooperative.awaitRunnableStarted("process cooperative task start");
		awaitCondition(
				() -> watchdog.reason()
						== LiveCalibrationReport.Reason.PROCESS_WATCHDOG_EXCEEDED,
				"process cooperative reason publication");
		assertThat(processCooperative.runnableCompleted()).isFalse();
		assertThat(hardStopCalls).hasValue(0);
		ManualScheduledTask<?> processAbsolute =
				schedulers.processAbsolute().onlyOneShotTask();
		processAbsolute.runExactlyOnce();
		assertThat(hardStopCalls).hasValue(1);
		releaseStateMonitor.countDown();
		cooperativeControl.awaitResult();

		assertThat(control.awaitFailure())
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("hard stop returned");

		assertThat(hardStopObservedBlockedSignal).hasValue(true);
		assertThat(hardStopObservedIncompleteCooperativeTask).hasValue(true);
		assertThat(processCooperative.runCount()).isEqualTo(1);
		assertThat(processCooperative.runnableCompleted()).isTrue();
		assertThat(processAbsolute.runCount()).isEqualTo(1);
		assertThat(schedulers.attemptCooperative().onlyOneShotTask().isCancelled()).isTrue();
		assertThat(schedulers.attemptCooperative().onlyPeriodicTask().isCancelled()).isTrue();
		assertThat(schedulers.attemptAbsolute().onlyOneShotTask().isCancelled()).isTrue();
	}

	@Test
	void attemptWatchdogsAreArmedBeforeRequestStartAndProviderDispatch(@TempDir Path parent)
			throws Exception {
		Path root = ownerOnlyRoot(parent);
		AtomicInteger clockReads = new AtomicInteger();
		ManualWatchdogSchedulerFactory schedulers = new ManualWatchdogSchedulerFactory();
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(root), () -> {
					if (clockReads.incrementAndGet() == 1) {
                        // Both guards must already exist when the request start clock is read.
                        schedulers.attemptAbsolute().onlyOneShotTask();
                        schedulers.attemptCooperative().onlyOneShotTask().runExactlyOnce();
					}
					return System.nanoTime();
				});
		state.commitInitial();
		AtomicInteger resolverCalls = new AtomicInteger();
		LiveCalibrationCoordinator coordinator = new LiveCalibrationCoordinator(
				duration -> { },
				() -> { throw new AssertionError("hard bound must not fire"); },
				LiveCalibrationCoordinator.APPROVED_TIMING, schedulers);

		LiveCalibrationReport.Report report = coordinator.run(manifest(), state, command -> {
			resolverCalls.incrementAndGet();
			return LiveCalibrationTestFixtures.eligibleResult(command.requestId());
		});

		assertThat(resolverCalls).hasValue(0);
		assertThat(schedulers.attemptCooperative().onlyOneShotTask().runCount()).isEqualTo(1);
		assertThat(report.status()).isEqualTo(LiveCalibrationReport.Status.STOPPED);
		assertThat(report.stopReason())
				.isEqualTo(LiveCalibrationReport.Reason.OUTER_WATCHDOG_EXCEEDED);
	}

	@Test
	void processHardWatchdogRemainsActiveThroughExternalResourceDrain(@TempDir Path parent)
			throws Exception {
		Path root = ownerOnlyRoot(parent);
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(root), System::nanoTime);
		ManualWatchdogSchedulerFactory schedulers = new ManualWatchdogSchedulerFactory();
		AtomicInteger hardStopCalls = new AtomicInteger();
		AtomicInteger firstResourceCloses = new AtomicInteger();
		AtomicInteger secondResourceCloses = new AtomicInteger();
		CountDownLatch resourceDrainEntered = new CountDownLatch(1);
		CountDownLatch releaseResourceDrain = new CountDownLatch(1);
		LiveCalibrationCoordinator coordinator = new LiveCalibrationCoordinator(
				duration -> { },
				hardStopCalls::incrementAndGet,
				LiveCalibrationCoordinator.APPROVED_TIMING,
				schedulers);
		LiveCalibrationCoordinator.ProcessWatchdog watchdog = coordinator.processWatchdog(state);
		ControlRun<Boolean> control = ControlRun.start(
				"pinpop-live-calibration-test-resource-drain-control",
				() -> {
					try (watchdog) {
						return LiveCalibrationComposition.closeAll(
								() -> {
									firstResourceCloses.incrementAndGet();
									resourceDrainEntered.countDown();
									awaitEvent(
											releaseResourceDrain,
											"external resource drain release");
								},
								secondResourceCloses::incrementAndGet);
					}
				});

		awaitEvent(resourceDrainEntered, "external resource drain entry");
		assertThat(hardStopCalls).hasValue(0);
		ManualScheduledTask<?> processAbsolute =
				schedulers.processAbsolute().onlyOneShotTask();
		processAbsolute.runExactlyOnce();
		assertThat(hardStopCalls).hasValue(1);
		releaseResourceDrain.countDown();

		assertThat(control.awaitFailure()).isInstanceOf(IllegalStateException.class)
				.hasMessage("process hard stop returned");
		assertThat(firstResourceCloses).hasValue(1);
		assertThat(secondResourceCloses).hasValue(1);
		assertThat(processAbsolute.runCount()).isEqualTo(1);
		assertThat(processAbsolute.isCancelled()).isFalse();
		assertThat(schedulers.processCooperative().onlyOneShotTask().isCancelled()).isTrue();
		assertThat(schedulers.attemptCooperative().oneShotTaskCount()).isZero();
		assertThat(schedulers.attemptCooperative().periodicTaskCount()).isZero();
		assertThat(schedulers.attemptAbsolute().oneShotTaskCount()).isZero();
	}

	@Test
	void resourceDrainAttemptsEveryCloseAndReportsAnyFailure() {
		AtomicInteger closes = new AtomicInteger();

		assertThat(LiveCalibrationComposition.closeAll(
				() -> { throw new IllegalStateException("closed failure"); },
				closes::incrementAndGet)).isFalse();
		assertThat(closes).hasValue(1);
	}

	@Test
	void failedResourceDrainIsCommittedAsStopped21RatherThanCompleteOrPreflight20(
			@TempDir Path parent) throws Exception {
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(ownerOnlyRoot(parent)), System::nanoTime);
		state.commitInitial();

		if (!LiveCalibrationComposition.closeAll(
				() -> { throw new IllegalStateException("synthetic close failure"); })) {
			state.addRootFailure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		LiveCalibrationReport.Report report = state.finishRun();

		assertThat(report.status()).isEqualTo(LiveCalibrationReport.Status.STOPPED);
		assertThat(report.stopReason())
				.isEqualTo(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		assertThat(LiveCalibrationReport.exitCode(report)).isEqualTo(21);
	}

	@Test
	void alreadyRunningAttemptTriggerIsJoinedBeforeAnyTerminalCommit(@TempDir Path parent)
			throws Exception {
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(ownerOnlyRoot(parent));
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), store, System::nanoTime);
		state.commitInitial();
		LiveCalibrationCoordinator.Timing timing = new LiveCalibrationCoordinator.Timing(
				Duration.ofMillis(5), Duration.ofMillis(10), Duration.ofMillis(500),
				Duration.ofSeconds(1), Duration.ofSeconds(2),
				Duration.ofMillis(5), Duration.ZERO);
		LiveCalibrationCoordinator coordinator = new LiveCalibrationCoordinator(
				duration -> { },
				() -> { throw new AssertionError("hard bound must not fire"); }, timing);

		LiveCalibrationReport.Report report = coordinator.run(manifest(), state, command -> {
			synchronized (state) {
				java.util.concurrent.locks.LockSupport.parkNanos(
						Duration.ofMillis(50).toNanos());
				return LiveCalibrationTestFixtures.eligibleResult(command.requestId());
			}
		});

		assertThat(report.status()).isEqualTo(LiveCalibrationReport.Status.STOPPED);
		assertThat(report.stopReason())
				.isEqualTo(LiveCalibrationReport.Reason.OUTER_WATCHDOG_EXCEEDED);
		assertThat(new String(Files.readAllBytes(store.reportPath()), StandardCharsets.UTF_8))
				.contains("\"status\":\"STOPPED\"")
				.doesNotContain("\"status\":\"COMPLETE\"");
	}

	@Test
	void providerCleanupFailureWinsTheRowWhileConcurrentWatchdogRemainsARootFailure(
			@TempDir Path parent) throws Exception {
		Path root = ownerOnlyRoot(parent);
		AtomicLong clock = new AtomicLong();
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(root), clock::get);
		state.beginAttempt("case01", 1, 1);
		state.beforeResolution();
		LiveCalibrationRunState.Dispatch acquisition = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
		clock.addAndGet(Duration.ofSeconds(1).toNanos());
		state.after(acquisition, true);
		LiveCalibrationRunState.Dispatch cleanup = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false);
		clock.addAndGet(Duration.ofSeconds(1).toNanos());
		state.after(cleanup, false);

		state.afterResolution();
		state.finish(
				LiveCalibrationTestFixtures.cleanupUnconfirmedResult("request-01"),
				LiveCalibrationReport.Reason.OUTER_WATCHDOG_EXCEEDED);
		LiveCalibrationReport.Report report = state.finishRun();

		assertThat(report.requests().getFirst().outcome())
				.isEqualTo(LiveCalibrationReport.RowOutcome.INELIGIBLE_PROVIDER);
		assertThat(report.requests().getFirst().runnerReasonCode())
				.isEqualTo(LiveCalibrationReport.Reason.CLEANUP_UNCONFIRMED);
		assertThat(report.stopReason())
				.isEqualTo(LiveCalibrationReport.Reason.CLEANUP_UNCONFIRMED);
		assertThat(LiveCalibrationReport.exitCode(report)).isEqualTo(22);
		assertThat(report.failedCalibrationRules()).contains(
				LiveCalibrationReport.Rule.PROVIDER_TERMINAL_FAILURE,
				LiveCalibrationReport.Rule.SAFETY_OR_INTEGRITY_FAILURE);
	}

	private static LiveCalibrationCoordinator.Timing shortTiming(
			Duration trigger,
			Duration hardBound) {
		return new LiveCalibrationCoordinator.Timing(
				Duration.ofMillis(5), trigger, hardBound,
				Duration.ofSeconds(1), Duration.ofSeconds(2),
				Duration.ofMillis(2), Duration.ZERO);
	}

	private static void awaitEvent(CountDownLatch latch, String description) {
		try {
			if (!latch.await(30, TimeUnit.SECONDS)) {
				throw new AssertionError(description + " did not occur");
			}
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new AssertionError(exception);
		}
	}

	private static void awaitCondition(BooleanSupplier condition, String description) {
		long deadlineNanos = System.nanoTime() + Duration.ofSeconds(30).toNanos();
		while (!condition.getAsBoolean()) {
			if (System.nanoTime() >= deadlineNanos) {
				throw new AssertionError(description + " did not occur");
			}
			if (Thread.currentThread().isInterrupted()) {
				Thread.currentThread().interrupt();
				throw new AssertionError(description + " interrupted");
			}
			java.util.concurrent.locks.LockSupport.parkNanos(100_000L);
		}
	}

	private static final class ControlRun<T> {

		private final AtomicReference<T> result = new AtomicReference<>();
		private final AtomicReference<Throwable> failure = new AtomicReference<>();
		private final CountDownLatch finished = new CountDownLatch(1);
		private final Thread thread;

		private ControlRun(String name, Callable<T> action) {
			this.thread = Thread.ofPlatform().daemon(true).name(name).unstarted(() -> {
				try {
					this.result.set(action.call());
				}
				catch (Throwable throwable) {
					this.failure.set(throwable);
				}
				finally {
					this.finished.countDown();
				}
			});
			if (!this.thread.isDaemon() || this.thread.isVirtual()
					|| !this.thread.getName().equals(name)) {
				throw new AssertionError("control thread contract mismatch");
			}
			this.thread.start();
		}

		static <T> ControlRun<T> start(String name, Callable<T> action) {
			return new ControlRun<>(name, action);
		}

		T awaitResult() {
			awaitEvent(this.finished, this.thread.getName() + " completion");
			Throwable throwable = this.failure.get();
			if (throwable != null) {
				throw new AssertionError("control thread failed", throwable);
			}
			return this.result.get();
		}

		Throwable awaitFailure() {
			awaitEvent(this.finished, this.thread.getName() + " failure");
			Throwable throwable = this.failure.get();
			if (throwable == null) {
				throw new AssertionError("control thread completed without failure");
			}
			return throwable;
		}
	}

	private static final class ManualWatchdogSchedulerFactory
			implements LiveCalibrationCoordinator.WatchdogSchedulerFactory {

		private final ManualWatchdogScheduler attemptCooperative =
				new ManualWatchdogScheduler("manual-attempt-cooperative");
		private final ManualWatchdogScheduler attemptAbsolute =
				new ManualWatchdogScheduler("manual-attempt-absolute");
		private final ManualWatchdogScheduler processCooperative =
				new ManualWatchdogScheduler("manual-process-cooperative");
		private final ManualWatchdogScheduler processAbsolute =
				new ManualWatchdogScheduler("manual-process-absolute");
		private final AtomicInteger attemptCooperativeCreations = new AtomicInteger();
		private final AtomicInteger attemptAbsoluteCreations = new AtomicInteger();
		private final AtomicInteger processCooperativeCreations = new AtomicInteger();
		private final AtomicInteger processAbsoluteCreations = new AtomicInteger();

		@Override
		public ScheduledThreadPoolExecutor createAttemptCooperativeScheduler() {
			return createOnce(
					this.attemptCooperative,
					this.attemptCooperativeCreations,
					"attempt cooperative");
		}

		@Override
		public ScheduledThreadPoolExecutor createAttemptAbsoluteScheduler() {
			return createOnce(
					this.attemptAbsolute,
					this.attemptAbsoluteCreations,
					"attempt absolute");
		}

		@Override
		public ScheduledThreadPoolExecutor createProcessCooperativeScheduler() {
			return createOnce(
					this.processCooperative,
					this.processCooperativeCreations,
					"process cooperative");
		}

		@Override
		public ScheduledThreadPoolExecutor createProcessAbsoluteScheduler() {
			return createOnce(
					this.processAbsolute,
					this.processAbsoluteCreations,
					"process absolute");
		}

		ManualWatchdogScheduler attemptCooperative() {
			return this.attemptCooperative;
		}

		ManualWatchdogScheduler attemptAbsolute() {
			return this.attemptAbsolute;
		}

		ManualWatchdogScheduler processCooperative() {
			return this.processCooperative;
		}

		ManualWatchdogScheduler processAbsolute() {
			return this.processAbsolute;
		}

		private static ManualWatchdogScheduler createOnce(
				ManualWatchdogScheduler scheduler,
				AtomicInteger creations,
				String role) {
			if (creations.incrementAndGet() != 1) {
				throw new AssertionError(role + " scheduler created more than once");
			}
			return scheduler;
		}
	}

	private static final class ManualWatchdogScheduler extends ScheduledThreadPoolExecutor {

		private final List<ManualScheduledTask<?>> oneShotTasks = new ArrayList<>();
		private final List<ManualScheduledTask<?>> periodicTasks = new ArrayList<>();

		private ManualWatchdogScheduler(String name) {
			super(1, Thread.ofPlatform().daemon(true).name(name).factory());
			setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
			setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
		}

		@Override
		public synchronized ScheduledFuture<?> schedule(
				Runnable command,
				long delay,
				TimeUnit unit) {
			ManualScheduledTask<Void> task = new ManualScheduledTask<>(
					Executors.callable(command, null));
			this.oneShotTasks.add(task);
			return task;
		}

		@Override
		public synchronized <V> ScheduledFuture<V> schedule(
				Callable<V> callable,
				long delay,
				TimeUnit unit) {
			ManualScheduledTask<V> task = new ManualScheduledTask<>(callable);
			this.oneShotTasks.add(task);
			return task;
		}

		@Override
		public synchronized ScheduledFuture<?> scheduleAtFixedRate(
				Runnable command,
				long initialDelay,
				long period,
				TimeUnit unit) {
			ManualScheduledTask<Void> task = new ManualScheduledTask<>(
					Executors.callable(command, null));
			this.periodicTasks.add(task);
			return task;
		}

		@Override
		public synchronized ScheduledFuture<?> scheduleWithFixedDelay(
				Runnable command,
				long initialDelay,
				long delay,
				TimeUnit unit) {
			ManualScheduledTask<Void> task = new ManualScheduledTask<>(
					Executors.callable(command, null));
			this.periodicTasks.add(task);
			return task;
		}

		@Override
		public void shutdown() {
			cancelCapturedTasks();
			super.shutdown();
		}

		@Override
		public List<Runnable> shutdownNow() {
			cancelCapturedTasks();
			return super.shutdownNow();
		}

		synchronized int oneShotTaskCount() {
			return this.oneShotTasks.size();
		}

		synchronized int periodicTaskCount() {
			return this.periodicTasks.size();
		}

		synchronized ManualScheduledTask<?> onlyOneShotTask() {
			if (this.oneShotTasks.size() != 1) {
				throw new AssertionError(
						"expected one one-shot task but found " + this.oneShotTasks.size());
			}
			return this.oneShotTasks.getFirst();
		}

		synchronized ManualScheduledTask<?> onlyPeriodicTask() {
			if (this.periodicTasks.size() != 1) {
				throw new AssertionError(
						"expected one periodic task but found " + this.periodicTasks.size());
			}
			return this.periodicTasks.getFirst();
		}

		private synchronized void cancelCapturedTasks() {
			this.oneShotTasks.forEach(task -> task.cancel(false));
			this.periodicTasks.forEach(task -> task.cancel(false));
		}
	}

	private static final class ManualScheduledTask<V> implements ScheduledFuture<V> {

		private final Callable<V> action;
		private final CountDownLatch runnableStarted = new CountDownLatch(1);
		private final CountDownLatch runnableCompleted = new CountDownLatch(1);
		private boolean running;
		private boolean done;
		private boolean cancelled;
		private int runCount;
		private V result;
		private Throwable failure;

		private ManualScheduledTask(Callable<V> action) {
			this.action = action;
		}

		void runExactlyOnce() {
			synchronized (this) {
				if (this.running || this.done || this.cancelled || this.runCount != 0) {
					throw new AssertionError("manual scheduled task was not pending");
				}
				this.running = true;
				this.runCount++;
				this.runnableStarted.countDown();
			}
			V completedResult = null;
			Throwable completedFailure = null;
			try {
				completedResult = this.action.call();
			}
			catch (Throwable throwable) {
				completedFailure = throwable;
			}
			finally {
				synchronized (this) {
					this.result = completedResult;
					this.failure = completedFailure;
					this.running = false;
					this.done = true;
					notifyAll();
				}
				this.runnableCompleted.countDown();
			}
			if (completedFailure instanceof RuntimeException runtimeException) {
				throw runtimeException;
			}
			if (completedFailure instanceof Error error) {
				throw error;
			}
			if (completedFailure != null) {
				throw new AssertionError(completedFailure);
			}
		}

		void awaitRunnableStarted(String description) {
			awaitEvent(this.runnableStarted, description);
		}

		boolean runnableCompleted() {
			return this.runnableCompleted.getCount() == 0;
		}

		synchronized int runCount() {
			return this.runCount;
		}

		@Override
		public synchronized long getDelay(TimeUnit unit) {
			return 0L;
		}

		@Override
		public int compareTo(java.util.concurrent.Delayed other) {
			return Long.compare(
					getDelay(TimeUnit.NANOSECONDS),
					other.getDelay(TimeUnit.NANOSECONDS));
		}

		@Override
		public synchronized boolean cancel(boolean mayInterruptIfRunning) {
			if (this.running || this.done || this.cancelled) {
				return false;
			}
			this.cancelled = true;
			this.done = true;
			notifyAll();
			return true;
		}

		@Override
		public synchronized boolean isCancelled() {
			return this.cancelled;
		}

		@Override
		public synchronized boolean isDone() {
			return this.done;
		}

		@Override
		public synchronized V get() throws InterruptedException, ExecutionException {
			while (!this.done) {
				wait();
			}
			return completedResult();
		}

		@Override
		public synchronized V get(long timeout, TimeUnit unit)
				throws InterruptedException, ExecutionException, TimeoutException {
			long deadlineNanos = System.nanoTime() + unit.toNanos(timeout);
			while (!this.done) {
				long remainingNanos = deadlineNanos - System.nanoTime();
				if (remainingNanos <= 0L) {
					throw new TimeoutException("manual scheduled task did not complete");
				}
				TimeUnit.NANOSECONDS.timedWait(this, remainingNanos);
			}
			return completedResult();
		}

		private V completedResult() throws ExecutionException {
			if (this.cancelled) {
				throw new CancellationException();
			}
			if (this.failure != null) {
				throw new ExecutionException(this.failure);
			}
			return this.result;
		}
	}

	private static LiveCalibrationProtocol.Manifest manifest() {
		byte[] bytes = LiveCalibrationTestFixtures.manifestJson()
				.getBytes(StandardCharsets.UTF_8);
		return LiveCalibrationProtocol.parseManifest(
				bytes, "calibration-15-v1", LiveCalibrationProtocol.sha256(bytes),
				new NormalizeInstagramUrlService());
	}

	private static Path ownerOnlyRoot(Path parent) throws Exception {
		Path root = parent.resolve("calibration-15-v1");
		Files.createDirectory(root);
		Files.setPosixFilePermissions(root, EnumSet.of(
				PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_WRITE,
				PosixFilePermission.OWNER_EXECUTE));
		return root;
	}

	private static LiveCalibrationRunState stateAt(
			Path parent,
			String name,
			java.util.function.LongSupplier nanoTime) throws Exception {
		Path root = parent.resolve(name);
		Files.createDirectory(root);
		Files.setPosixFilePermissions(root, EnumSet.of(
				PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_WRITE,
				PosixFilePermission.OWNER_EXECUTE));
		return new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(root), nanoTime);
	}
}
