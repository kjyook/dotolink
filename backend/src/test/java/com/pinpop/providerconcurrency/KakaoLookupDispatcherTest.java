package com.pinpop.providerconcurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookup;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupCommand;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupDelivery;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupContract;
import com.pinpop.placeresolution.application.service.KakaoLookupDispatcher;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.DispatcherWorkerLease;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.StageBypassCommand;
import com.pinpop.providerconcurrency.application.port.in.StageLease;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KakaoLookupDispatcherTest {

	private static final Duration CHILD_PROCESS_BOUND = Duration.ofSeconds(15);
	private static final Duration CHILD_TERMINATION_BOUND = Duration.ofSeconds(5);
	private static final int CHILD_DIAGNOSTIC_LIMIT = 16 * 1024;

	@Test
	void singleCarrierSubmitDispatchAndShutdownRemainLiveInForkedJvm(
			@TempDir Path temporaryDirectory) throws Exception {
		Path output = temporaryDirectory.resolve("single-carrier-dispatcher.log");
		ProcessBuilder builder = new ProcessBuilder(
				Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"-Djdk.virtualThreadScheduler.parallelism=1",
				"-Djdk.virtualThreadScheduler.maxPoolSize=1",
				"-cp",
				System.getProperty("java.class.path"),
				SingleCarrierProbe.class.getName())
				.redirectErrorStream(true)
				.redirectOutput(output.toFile());
		builder.environment().clear();
		Process process = builder.start();

		boolean exited = false;
		try {
			exited = process.waitFor(CHILD_PROCESS_BOUND.toMillis(), TimeUnit.MILLISECONDS);
		}
		finally {
			if (!exited) {
				terminateChild(process);
			}
		}
		String diagnostic = readChildDiagnostic(output);
		assertThat(exited)
				.withFailMessage("single-carrier child did not finish:%n%s", diagnostic)
				.isTrue();
		assertThat(process.isAlive()).isFalse();
		assertThat(process.exitValue())
				.withFailMessage("single-carrier child failed:%n%s", diagnostic)
				.isZero();
	}

	@Test
	void noncooperativeTransportKeepsOwnedResourcesUntilItsChildProcessRelease(
			@TempDir Path temporaryDirectory) throws Exception {
		Path output = temporaryDirectory.resolve("noncooperative-dispatcher.log");
		ProcessBuilder builder = new ProcessBuilder(
				Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"-cp",
				System.getProperty("java.class.path"),
				NoncooperativeTransportProbe.class.getName())
				.redirectErrorStream(true)
				.redirectOutput(output.toFile());
		builder.environment().clear();
		Process process = builder.start();

		boolean exited = false;
		try {
			exited = process.waitFor(CHILD_PROCESS_BOUND.toMillis(), TimeUnit.MILLISECONDS);
		}
		finally {
			if (!exited) {
				terminateChild(process);
			}
		}
		String diagnostic = readChildDiagnostic(output);
		assertThat(exited)
				.withFailMessage("noncooperative child did not finish:%n%s", diagnostic)
				.isTrue();
		assertThat(process.isAlive()).isFalse();
		assertThat(process.exitValue())
				.withFailMessage("noncooperative child failed:%n%s", diagnostic)
				.isZero();
	}

	@Test
	void idleDispatchersDoNotPinCarrierThreadsWhileTheirFifosAreEmpty()
			throws Exception {
		List<BoundedProviderConcurrencyCoordinator> coordinators = new ArrayList<>();
		List<KakaoLookupDispatcher> dispatchers = new ArrayList<>();
		try {
			for (int index = 0; index < 16; index++) {
				var coordinator = new BoundedProviderConcurrencyCoordinator(
						ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
				coordinators.add(coordinator);
				dispatchers.add(new KakaoLookupDispatcher(
						command -> delivered(), coordinator));
			}
			CountDownLatch unrelatedVirtualTask = new CountDownLatch(1);
			Thread.ofVirtual().start(unrelatedVirtualTask::countDown);
			assertThat(unrelatedVirtualTask.await(5, TimeUnit.SECONDS)).isTrue();
		}
		finally {
			dispatchers.forEach(KakaoLookupDispatcher::close);
			coordinators.forEach(BoundedProviderConcurrencyCoordinator::close);
		}
	}

	@Test
	void callIntentFifoLinearizesProviderDispatchInSubmissionOrder() throws Exception {
		var delegate = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		var coordinator = new DispatchRecordingCoordinator(delegate);
		List<AdmissionLease> requests = List.of(
				readyForKakao(coordinator),
				readyForKakao(coordinator),
				readyForKakao(coordinator));
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger active = new AtomicInteger();
		PlaceLookup lookup = command -> {
			active.incrementAndGet();
			try {
				release.await(5, TimeUnit.SECONDS);
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(exception);
			}
			finally {
				active.decrementAndGet();
			}
			return delivered();
		};

		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(lookup, coordinator)) {
			List<KakaoLookupDispatcher.LookupHandle> handles = new ArrayList<>();
			for (int index = 0; index < requests.size(); index++) {
				handles.add(dispatcher.submit(
						requests.get(index), 1, command("q" + index), deadline(), () -> false));
			}
			awaitValue(active, 3);
			assertThat(coordinator.kakaoDispatchOrder()).containsExactlyElementsOf(requests);
			release.countDown();
			for (KakaoLookupDispatcher.LookupHandle handle : handles) {
				handle.future().get(5, TimeUnit.SECONDS);
			}
			requests.forEach(dispatcher::completeRequest);
		}
		requests.forEach(AdmissionLease::close);
		coordinator.close();
	}

	@Test
	void fifoPortEntryCannotBeOvertakenWhenTheFirstCallPausesAfterLinearization()
			throws Exception {
		var delegate = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		var coordinator = new DispatchRecordingCoordinator(delegate);
		AdmissionLease first = readyForKakao(coordinator);
		AdmissionLease second = readyForKakao(coordinator);
		List<String> entries = Collections.synchronizedList(new ArrayList<>());
		CountDownLatch bothEntered = new CountDownLatch(2);
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger active = new AtomicInteger();
		AtomicInteger maximum = new AtomicInteger();
		PlaceLookup lookup = new PlaceLookup() {
			@Override
			public PlaceLookupResult lookup(PlaceLookupCommand command) {
				throw new AssertionError("dispatcher must use the linearized port overload");
			}

			@Override
			public PlaceLookupResult lookup(
					PlaceLookupCommand command, Runnable beforeDispatch) {
				beforeDispatch.run();
				entries.add(command.query());
				int current = active.incrementAndGet();
				maximum.accumulateAndGet(current, Math::max);
				bothEntered.countDown();
				try {
					assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
				}
				catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException(exception);
				}
				finally {
					active.decrementAndGet();
				}
				return delivered();
			}
		};

		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(lookup, coordinator)) {
			var firstHandle = dispatcher.submit(
					first, 1, command("first"), deadline(), () -> false);
			var secondHandle = dispatcher.submit(
					second, 1, command("second"), deadline(), () -> false);
			assertThat(bothEntered.await(5, TimeUnit.SECONDS)).isTrue();
			assertThat(entries).containsExactly("first", "second");
			assertThat(coordinator.kakaoDispatchOrder()).containsExactly(first, second);
			assertThat(maximum).hasValue(2);
			release.countDown();
			firstHandle.future().get(5, TimeUnit.SECONDS);
			secondHandle.future().get(5, TimeUnit.SECONDS);
			dispatcher.completeRequest(first);
			dispatcher.completeRequest(second);
		}
		first.close();
		second.close();
		coordinator.close();
	}

	@Test
	void exactCutoffAndPostGrantCutoffRaceConsumeNoProviderCall() throws Exception {
		AtomicLong clock = new AtomicLong();
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { }, clock::get);
		long exactShortDecision = PlaceResolutionContract.LOOKUP_DISPATCH_RESERVE.toNanos();
		AdmissionLease exactShort = readyForKakao(
				coordinator, exactShortDecision, clock.get());
		AtomicInteger calls = new AtomicInteger();

		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
				command -> {
					calls.incrementAndGet();
					return delivered();
				}, coordinator, clock::get)) {
			assertThatThrownBy(() -> dispatcher.submit(
					exactShort, 1, command("short-phase"), exactShortDecision, () -> false))
					.isInstanceOf(CancellationException.class);
			dispatcher.completeRequest(exactShort);
		}
		exactShort.close();

		clock.set(0L);
		long postGrantDecision = PlaceResolutionContract.LOOKUP_DISPATCH_RESERVE
				.plusSeconds(1).toNanos();
		AdmissionLease postGrant = readyForKakao(
				coordinator, postGrantDecision, clock.get());
		KakaoLookupDispatcher.TaskLifecycleObserver cutoffObserver =
				new KakaoLookupDispatcher.TaskLifecycleObserver() {
					@Override
					public void permitGranted(AdmissionLease admission, int ordinal) {
						clock.set(postGrantDecision
								- PlaceResolutionContract.LOOKUP_DISPATCH_RESERVE.toNanos());
					}

					@Override
					public void started() {
					}

					@Override
					public void terminal() {
					}
				};
		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
				command -> {
					calls.incrementAndGet();
					return delivered();
				}, coordinator, clock::get, cutoffObserver)) {
			var handle = dispatcher.submit(
					postGrant, 1, command("post-grant"), postGrantDecision, () -> false);
			assertThatThrownBy(() -> handle.future().get(5, TimeUnit.SECONDS))
					.isInstanceOf(CancellationException.class);
			assertThat(handle.dispatched()).isFalse();
			assertThat(calls).hasValue(0);
			dispatcher.completeRequest(postGrant);
		}
		postGrant.close();
		coordinator.close();
	}

	@Test
	void cancellationAfterDequeueButBeforeGrantConsumesNoProviderCall() throws Exception {
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		AdmissionLease request = readyForKakao(coordinator);
		AtomicBoolean cancelled = new AtomicBoolean();
		AtomicInteger calls = new AtomicInteger();
		KakaoLookupDispatcher.TaskLifecycleObserver observer =
				new KakaoLookupDispatcher.TaskLifecycleObserver() {
					@Override
					public void intentDequeued(AdmissionLease admission, int ordinal) {
						cancelled.set(true);
					}

					@Override
					public void started() {
					}

					@Override
					public void terminal() {
					}
				};

		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
				command -> {
					calls.incrementAndGet();
					return delivered();
				}, coordinator, System::nanoTime, observer)) {
			var handle = dispatcher.submit(
					request, 1, command("pre-grant"), deadline(), cancelled::get);
			assertThatThrownBy(() -> handle.future().get(5, TimeUnit.SECONDS))
					.isInstanceOf(CancellationException.class);
			assertThat(handle.dispatched()).isFalse();
			assertThat(calls).hasValue(0);
			dispatcher.completeRequest(request);
		}
		request.close();
		coordinator.close();
	}

	@Test
	void successfulCallEmitsTheExactSyntheticLifecycleTraceOnce() throws Exception {
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		AdmissionLease request = readyForKakao(coordinator);
		List<String> trace = Collections.synchronizedList(new ArrayList<>());
		KakaoLookupDispatcher.TaskLifecycleObserver observer =
				new KakaoLookupDispatcher.TaskLifecycleObserver() {
					@Override
					public void intentQueued(AdmissionLease admission, int ordinal) {
						trace.add("QUEUED");
					}

					@Override
					public void intentDequeued(AdmissionLease admission, int ordinal) {
						trace.add("DEQUEUED");
					}

					@Override
					public void permitGranted(AdmissionLease admission, int ordinal) {
						trace.add("PERMIT_GRANTED");
					}

					@Override
					public void started() {
						trace.add("STARTED");
					}

					@Override
					public void dispatchCommitted(AdmissionLease admission, int ordinal) {
						trace.add("DISPATCH_COMMITTED");
					}

					@Override
					public void laneReleased(AdmissionLease admission, int ordinal) {
						trace.add("LANE_RELEASED");
					}

					@Override
					public void workerTerminal(AdmissionLease admission, int ordinal) {
						trace.add("WORKER_TERMINAL");
					}

					@Override
					public void terminal() {
						trace.add("TERMINAL");
					}

					@Override
					public void futureTerminal(AdmissionLease admission, int ordinal) {
						trace.add("FUTURE_TERMINAL");
					}
				};

		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
				command -> delivered(), coordinator, System::nanoTime, observer)) {
			var handle = dispatcher.submit(
					request, 1, command("trace"), deadline(), () -> false);
			assertThat(handle.future().get(5, TimeUnit.SECONDS)).isEqualTo(delivered());
			assertThat(trace).containsExactly(
					"QUEUED", "DEQUEUED", "PERMIT_GRANTED", "STARTED",
					"DISPATCH_COMMITTED", "LANE_RELEASED", "WORKER_TERMINAL",
					"TERMINAL", "FUTURE_TERMINAL");
			dispatcher.completeRequest(request);
		}
		request.close();
		coordinator.close();
		assertThat(PlaceLookupCommand.CALL_DEADLINE.plus(
				PlaceLookupCommand.TERMINALIZATION_RESERVE))
				.isEqualTo(PlaceResolutionContract.LOOKUP_DISPATCH_RESERVE);
	}

	@Test
	void exactFourWorkersBoundCallsAndRequestLocalLogicalLanesToTwo() throws Exception {
		List<ProviderConcurrencyObservation> observations =
				Collections.synchronizedList(new ArrayList<>());
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observations::add);
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger active = new AtomicInteger();
		AtomicInteger maximum = new AtomicInteger();
		PlaceLookup lookup = command -> {
			int current = active.incrementAndGet();
			maximum.accumulateAndGet(current, Math::max);
			try {
				assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(exception);
			}
			finally {
				active.decrementAndGet();
			}
			return delivered();
		};

		List<AdmissionLease> requests = List.of(
				readyForKakao(coordinator),
				readyForKakao(coordinator),
				readyForKakao(coordinator));
		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(lookup, coordinator)) {
			List<KakaoLookupDispatcher.LookupHandle> handles = new ArrayList<>();
			for (AdmissionLease request : requests) {
				handles.add(dispatcher.submit(request, 1, command("q1"), deadline(), () -> false));
				handles.add(dispatcher.submit(request, 2, command("q2"), deadline(), () -> false));
				assertThatThrownBy(() -> dispatcher.submit(
						request, 3, command("q3"), deadline(), () -> false))
						.isInstanceOf(IllegalStateException.class)
						.hasMessageContaining("lane bound");
			}

			awaitValue(active, 4);
			awaitValue(maximum, 4);
			assertThat(maximum).hasValue(4);
			release.countDown();
			for (KakaoLookupDispatcher.LookupHandle handle : handles) {
				assertThat(handle.future().get(5, TimeUnit.SECONDS))
						.isInstanceOf(PlaceLookupResult.Delivered.class);
			}
			requests.forEach(dispatcher::completeRequest);
		}
		requests.forEach(AdmissionLease::close);
		coordinator.close();
		assertThat(observations).anySatisfy(observation -> {
			assertThat(observation.metricName()).isEqualTo(
					"pinpop.provider.concurrency.residual.dispatcher.workers");
			assertThat(observation.value()).isZero();
		});
	}

	@Test
	void eightRequestSaturationStartsNoQueuedCallAtTheExactCutoff() throws Exception {
		AtomicLong clock = new AtomicLong();
		long decisionDeadline = PlaceResolutionContract.LOOKUP_DISPATCH_RESERVE
				.plusSeconds(1).toNanos();
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { }, clock::get);
		List<AdmissionLease> requests = new ArrayList<>();
		for (int index = 0; index < 8; index++) {
			requests.add(readyForKakao(coordinator, decisionDeadline, clock.get()));
		}
		CountDownLatch fourRunning = new CountDownLatch(4);
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger calls = new AtomicInteger();
		PlaceLookup lookup = command -> {
			calls.incrementAndGet();
			fourRunning.countDown();
			try {
				assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(exception);
			}
			return delivered();
		};

		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
				lookup, coordinator, clock::get)) {
			List<KakaoLookupDispatcher.LookupHandle> handles = new ArrayList<>();
			for (int index = 0; index < requests.size(); index++) {
				handles.add(dispatcher.submit(
						requests.get(index), 1, command("saturated-" + index),
						decisionDeadline, () -> false));
			}
			assertThat(fourRunning.await(5, TimeUnit.SECONDS)).isTrue();
			clock.set(decisionDeadline
					- PlaceResolutionContract.LOOKUP_DISPATCH_RESERVE.toNanos());
			release.countDown();

			for (int index = 0; index < 4; index++) {
				assertThat(handles.get(index).future().get(5, TimeUnit.SECONDS))
						.isEqualTo(delivered());
			}
			for (int index = 4; index < handles.size(); index++) {
				KakaoLookupDispatcher.LookupHandle queued = handles.get(index);
				assertThatThrownBy(() -> queued.future().get(
						5, TimeUnit.SECONDS)).isInstanceOf(CancellationException.class);
			}
			assertThat(calls).hasValue(4);
			requests.forEach(dispatcher::completeRequest);
		}
		requests.forEach(AdmissionLease::close);
		coordinator.close();
	}

	@Test
	void queuedCancellationRemovesTheIntentBeforeDispatchAndLeavesNoLogicalResidual()
			throws Exception {
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger calls = new AtomicInteger();
		PlaceLookup lookup = command -> {
			calls.incrementAndGet();
			try {
				release.await(5, TimeUnit.SECONDS);
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
			}
			return delivered();
		};
		AdmissionLease first = readyForKakao(coordinator);
		AdmissionLease second = readyForKakao(coordinator);
		AdmissionLease queuedRequest = readyForKakao(coordinator);
		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(lookup, coordinator)) {
			List<KakaoLookupDispatcher.LookupHandle> running = List.of(
					dispatcher.submit(first, 1, command("a1"), deadline(), () -> false),
					dispatcher.submit(first, 2, command("a2"), deadline(), () -> false),
					dispatcher.submit(second, 1, command("b1"), deadline(), () -> false),
					dispatcher.submit(second, 2, command("b2"), deadline(), () -> false));
			awaitValue(calls, 4);
			var queued = dispatcher.submit(
					queuedRequest, 1, command("cancelled"), deadline(), () -> false);
			assertThat(queued.cancel()).isTrue();
			assertThat(queued.future()).isCancelled();
			release.countDown();
			for (var handle : running) {
				handle.future().get(5, TimeUnit.SECONDS);
			}
			assertThat(calls).hasValue(4);
			dispatcher.completeRequest(first);
			dispatcher.completeRequest(second);
			dispatcher.completeRequest(queuedRequest);
		}
		first.close();
		second.close();
		queuedRequest.close();
		coordinator.close();
	}

	@Test
	void resultOrdinalGapsAndPreDispatchCancellationDoNotConsumeProviderCallOrdinals()
			throws Exception {
		var delegate = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		var coordinator = new DispatchRecordingCoordinator(delegate);
		List<AdmissionLease> blockers = List.of(
				readyForKakao(coordinator),
				readyForKakao(coordinator),
				readyForKakao(coordinator),
				readyForKakao(coordinator));
		AdmissionLease target = readyForKakao(coordinator);
		CountDownLatch running = new CountDownLatch(4);
		CountDownLatch release = new CountDownLatch(1);
		PlaceLookup lookup = command -> {
			if (command.query().startsWith("block")) {
				running.countDown();
				try {
					assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
				}
				catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException(exception);
				}
			}
			return delivered();
		};

		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(lookup, coordinator)) {
			List<KakaoLookupDispatcher.LookupHandle> runningHandles = new ArrayList<>();
			for (int index = 0; index < blockers.size(); index++) {
				runningHandles.add(dispatcher.submit(
						blockers.get(index), 1, command("block-" + index),
						deadline(), () -> false));
			}
			assertThat(running.await(5, TimeUnit.SECONDS)).isTrue();
			var cancelled = dispatcher.submit(
					target, 2, command("cancel-before-dispatch"), deadline(), () -> false);
			assertThat(cancelled.cancel()).isTrue();
			assertThat(cancelled.future()).isCancelled();
			release.countDown();
			for (var handle : runningHandles) {
				handle.future().get(5, TimeUnit.SECONDS);
			}
			blockers.forEach(dispatcher::completeRequest);

			var firstActualCall = dispatcher.submit(
					target, 4, command("actual-4"), deadline(), () -> false);
			var secondActualCall = dispatcher.submit(
					target, 7, command("actual-7"), deadline(), () -> false);
			firstActualCall.future().get(5, TimeUnit.SECONDS);
			secondActualCall.future().get(5, TimeUnit.SECONDS);

			assertThat(firstActualCall.ordinal()).isEqualTo(4);
			assertThat(secondActualCall.ordinal()).isEqualTo(7);
			assertThat(coordinator.kakaoCallOrdinals(target)).containsExactly(1, 2);
			dispatcher.completeRequest(target);
		}
		blockers.forEach(AdmissionLease::close);
		target.close();
		coordinator.close();
	}

	@Test
	void runningCancellationWaitsForNaturalTransportTerminalBeforeReleasingTheLane()
			throws Exception {
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		CountDownLatch started = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger interrupts = new AtomicInteger();
		PlaceLookup lookup = command -> {
			started.countDown();
			try {
				release.await();
			}
			catch (InterruptedException exception) {
				interrupts.incrementAndGet();
				throw new AssertionError("ordinary cancellation must not interrupt the worker", exception);
			}
			return delivered();
		};
		AdmissionLease request = readyForKakao(coordinator);
		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(lookup, coordinator)) {
			var handle = dispatcher.submit(
					request, 1, command("running"), deadline(), () -> false);
			assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
			assertThat(handle.cancel()).isTrue();
			assertThat(handle.future().isDone()).isFalse();
			assertThat(interrupts).hasValue(0);
			assertThatThrownBy(() -> dispatcher.completeRequest(request))
					.isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("active logical lanes");
			release.countDown();
			assertThat(handle.future().get(5, TimeUnit.SECONDS)).isEqualTo(delivered());
			assertThat(interrupts).hasValue(0);
			dispatcher.completeRequest(request);
		}
		request.close();
		coordinator.close();
	}

	@Test
	void cancellationWaitsAtTheSameLifecycleBarrierAsTerminalTimestampRecording()
			throws Exception {
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		AdmissionLease request = readyForKakao(coordinator);
		CountDownLatch lookupStarted = new CountDownLatch(1);
		CountDownLatch allowLookupReturn = new CountDownLatch(1);
		CountDownLatch terminalLockHeld = new CountDownLatch(1);
		CountDownLatch releaseTerminalLock = new CountDownLatch(1);
		CountDownLatch cancelStarted = new CountDownLatch(1);
		CountDownLatch cancelFinished = new CountDownLatch(1);
		AtomicBoolean cancelResult = new AtomicBoolean();
		KakaoLookupDispatcher.TaskLifecycleObserver observer =
				new KakaoLookupDispatcher.TaskLifecycleObserver() {
					@Override
					public void providerTerminalRecorded(
							AdmissionLease admission, int ordinal) {
						terminalLockHeld.countDown();
						try {
							assertThat(releaseTerminalLock.await(5, TimeUnit.SECONDS)).isTrue();
						}
						catch (InterruptedException exception) {
							Thread.currentThread().interrupt();
							throw new AssertionError(exception);
						}
					}

					@Override
					public void started() {
					}

					@Override
					public void terminal() {
					}
				};
		PlaceLookup lookup = command -> {
			lookupStarted.countDown();
			try {
				assertThat(allowLookupReturn.await(5, TimeUnit.SECONDS)).isTrue();
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new AssertionError(exception);
			}
			return delivered();
		};

		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
				lookup, coordinator, System::nanoTime, observer)) {
			var handle = dispatcher.submit(
					request, 1, command("terminal-cancel-race"), deadline(), () -> false);
			assertThat(lookupStarted.await(5, TimeUnit.SECONDS)).isTrue();
			allowLookupReturn.countDown();
			assertThat(terminalLockHeld.await(5, TimeUnit.SECONDS)).isTrue();
			Thread canceller = Thread.ofPlatform().start(() -> {
				cancelStarted.countDown();
				cancelResult.set(handle.cancel());
				cancelFinished.countDown();
			});
			try {
				assertThat(cancelStarted.await(5, TimeUnit.SECONDS)).isTrue();
				assertThat(cancelFinished.await(100, TimeUnit.MILLISECONDS)).isFalse();
				assertThat(handle.terminalAtNanos()).isNotEqualTo(Long.MAX_VALUE);
				assertThat(handle.terminalBeforeCancellation()).isTrue();
			}
			finally {
				releaseTerminalLock.countDown();
			}
			assertThat(cancelFinished.await(5, TimeUnit.SECONDS)).isTrue();
			canceller.join();
			assertThat(cancelResult).isTrue();
			assertThat(handle.future().get(5, TimeUnit.SECONDS)).isEqualTo(delivered());
			dispatcher.completeRequest(request);
		}
		request.close();
		coordinator.close();
	}

	@Test
	void acceptedPublicationFailureReturnsAnOwnedHandleAndKeepsCleanupSecondary()
			throws Exception {
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		AdmissionLease request = readyForKakao(coordinator);
		IllegalStateException primary = new IllegalStateException("publication failure");
		IllegalStateException cleanup = new IllegalStateException("observer cleanup failure");
		AtomicInteger calls = new AtomicInteger();
		AtomicInteger futureSignals = new AtomicInteger();
		KakaoLookupDispatcher.TaskLifecycleObserver observer =
				new KakaoLookupDispatcher.TaskLifecycleObserver() {
					@Override
					public void intentQueued(AdmissionLease admission, int ordinal) {
						throw primary;
					}

					@Override
					public void laneReleased(AdmissionLease admission, int ordinal) {
						throw cleanup;
					}

					@Override
					public void futureTerminal(AdmissionLease admission, int ordinal) {
						futureSignals.incrementAndGet();
					}

					@Override
					public void started() {
					}

					@Override
					public void terminal() {
					}
				};
		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
				command -> {
					calls.incrementAndGet();
					return delivered();
				}, coordinator, System::nanoTime, observer)) {
			var handle = dispatcher.submit(
					request, 1, command("publication"), deadline(), () -> false);
			assertThatThrownBy(() -> handle.future().get(5, TimeUnit.SECONDS))
					.isInstanceOf(ExecutionException.class)
					.satisfies(failure -> assertThat(failure.getCause()).isSameAs(primary));
			assertThat(primary.getSuppressed()).containsExactly(cleanup);
			assertThat(calls).hasValue(0);
			assertThat(futureSignals).hasValue(1);
			dispatcher.completeRequest(request);
		}
		request.close();
		coordinator.close();
	}

	@Test
	void adapterFailureRemainsPrimaryWhenStageCompletionAndCloseAlsoFail()
			throws Exception {
		ProviderConcurrencyCoordinator coordinator =
				org.mockito.Mockito.mock(ProviderConcurrencyCoordinator.class);
		AdmissionLease request = org.mockito.Mockito.mock(AdmissionLease.class);
		StageLease stage = org.mockito.Mockito.mock(StageLease.class);
		org.mockito.Mockito.when(request.isActive()).thenReturn(true);
		org.mockito.Mockito.when(request.deadlineNanos()).thenReturn(deadline());
		org.mockito.Mockito.when(request.isCancellationRequested()).thenReturn(false);
		org.mockito.Mockito.when(stage.isActive()).thenReturn(true);
		org.mockito.Mockito.when(coordinator.tryAcquireStage(
				org.mockito.ArgumentMatchers.any())).thenReturn(
						new StageAdmissionResult.Granted(stage));
		org.mockito.Mockito.when(coordinator.registerDispatcherWorker()).thenAnswer(
				ignored -> (DispatcherWorkerLease) () -> { });
		IllegalStateException primary = new IllegalStateException("adapter failure");
		IllegalStateException completion = new IllegalStateException("completion failure");
		IllegalStateException close = new IllegalStateException("close failure");
		org.mockito.Mockito.doThrow(completion).when(stage).complete(
				org.mockito.ArgumentMatchers.anyString(),
				org.mockito.ArgumentMatchers.anyString());
		org.mockito.Mockito.doThrow(close).when(stage).close();
		AtomicInteger futureSignals = new AtomicInteger();
		KakaoLookupDispatcher.TaskLifecycleObserver observer =
				new KakaoLookupDispatcher.TaskLifecycleObserver() {
					@Override
					public void futureTerminal(AdmissionLease admission, int ordinal) {
						futureSignals.incrementAndGet();
					}

					@Override
					public void started() {
					}

					@Override
					public void terminal() {
					}
				};
		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
				command -> { throw primary; }, coordinator, System::nanoTime, observer)) {
			var handle = dispatcher.submit(
					request, 1, command("adapter"), deadline(), () -> false);
			assertThatThrownBy(() -> handle.future().get(5, TimeUnit.SECONDS))
					.isInstanceOf(ExecutionException.class)
					.satisfies(failure -> assertThat(failure.getCause()).isSameAs(primary));
			assertThat(primary.getSuppressed()).containsExactly(completion, close);
			assertThat(futureSignals).hasValue(1);
			dispatcher.completeRequest(request);
		}
	}

	@Test
	void shutdownRemovesEveryDrainedRequestBucketEvenWithoutCallerCompletion() throws Exception {
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> { });
		AdmissionLease request = readyForKakao(coordinator);
		AtomicInteger calls = new AtomicInteger();
		KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
				command -> {
					calls.incrementAndGet();
					return delivered();
				}, coordinator);
		var handle = dispatcher.submit(
				request, 1, command("shutdown-bucket"), deadline(), () -> false);
		assertThat(handle.future().get(5, TimeUnit.SECONDS)).isEqualTo(delivered());
		assertThat(calls).hasValue(1);
		request.close();
		assertThatThrownBy(() -> dispatcher.submit(
				request, 2, command("post-terminal"), deadline(), () -> false))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("cannot accept");
		assertThat(calls).hasValue(1);

		dispatcher.close();
		coordinator.close();
	}

	@Test
	void kakaoStageWaitStartsAtSuccessfulIntentPublicationAndEndsAtPermitGrant()
			throws Exception {
		AtomicLong clock = new AtomicLong(10);
		long decisionDeadline = clock.get() + Duration.ofSeconds(10).toNanos();
		List<ProviderConcurrencyObservation> observations =
				Collections.synchronizedList(new ArrayList<>());
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observations::add, clock::get);
		List<AdmissionLease> requests = new ArrayList<>();
		for (int index = 0; index < 5; index++) {
			requests.add(readyForKakao(coordinator, decisionDeadline, clock.get()));
		}
		CountDownLatch running = new CountDownLatch(4);
		CountDownLatch release = new CountDownLatch(1);
		PlaceLookup lookup = command -> {
			running.countDown();
			try {
				assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(exception);
			}
			return delivered();
		};

		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
				lookup, coordinator, clock::get)) {
			List<KakaoLookupDispatcher.LookupHandle> handles = new ArrayList<>();
			for (int index = 0; index < 4; index++) {
				handles.add(dispatcher.submit(
						requests.get(index), 1, command("running-" + index),
						decisionDeadline, () -> false));
			}
			assertThat(running.await(5, TimeUnit.SECONDS)).isTrue();
			handles.add(dispatcher.submit(
					requests.get(4), 1, command("queued"), decisionDeadline, () -> false));
			clock.set(40);
			release.countDown();
			for (KakaoLookupDispatcher.LookupHandle handle : handles) {
				handle.future().get(5, TimeUnit.SECONDS);
			}
			requests.forEach(dispatcher::completeRequest);
		}
		requests.forEach(AdmissionLease::close);
		coordinator.close();
		assertThat(observations).anySatisfy(observation -> {
			assertThat(observation.metricName())
					.isEqualTo("pinpop.provider.concurrency.stage.wait");
			assertThat(observation.stage()).isEqualTo("KAKAO");
			assertThat(observation.state()).isEqualTo("ACQUIRED");
			assertThat(observation.durationNanos()).isEqualTo(30);
		});
	}

	private static AdmissionLease readyForKakao(
			ProviderConcurrencyCoordinator coordinator) {
		AdmissionLease request = ((AdmissionResult.Granted) coordinator.acquireRequest(
				new RequestAdmissionCommand(
						ProviderRoute.PLACE_RESOLUTION, deadline(), () -> false))).lease();
		try (var apify = ((StageAdmissionResult.Granted) coordinator.acquireStage(
				new StageAdmissionCommand(
						request, ProviderStage.APIFY, deadline(), () -> false))).lease()) {
			apify.recordDispatch(1);
			coordinator.recordCleanupTerminal(request, "SUCCEEDED", "PROVIDER_TERMINAL");
		}
		try (var gemini = ((StageAdmissionResult.Granted) coordinator.acquireStage(
				new StageAdmissionCommand(
						request, ProviderStage.GEMINI, deadline(), () -> false))).lease()) {
			gemini.recordDispatch(1);
		}
		return request;
	}

	private static AdmissionLease readyForKakao(
			ProviderConcurrencyCoordinator coordinator, long deadline, long now) {
		AdmissionLease request = ((AdmissionResult.Granted) coordinator.acquireRequest(
				new RequestAdmissionCommand(
						ProviderRoute.PLACE_RESOLUTION, deadline, () -> false))).lease();
		try (var apify = ((StageAdmissionResult.Granted) coordinator.acquireStage(
				new StageAdmissionCommand(
						request, ProviderStage.APIFY, deadline, () -> false, now))).lease()) {
			apify.recordDispatch(1);
			coordinator.recordCleanupTerminal(request, "SUCCEEDED", "PROVIDER_TERMINAL");
		}
		try (var gemini = ((StageAdmissionResult.Granted) coordinator.acquireStage(
				new StageAdmissionCommand(
						request, ProviderStage.GEMINI, deadline, () -> false, now))).lease()) {
			gemini.recordDispatch(1);
		}
		return request;
	}

	private static PlaceLookupCommand command(String query) {
		return new PlaceLookupCommand(query, Duration.ofSeconds(10), () -> false);
	}

	private static PlaceLookupResult delivered() {
		return new PlaceLookupResult.Delivered(new PlaceLookupDelivery(List.of(), false));
	}

	private static long deadline() {
		return System.nanoTime() + Duration.ofSeconds(10).toNanos();
	}

	private static void awaitValue(AtomicInteger value, int expected) throws InterruptedException {
		long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
		while (System.nanoTime() < deadline) {
			if (value.get() == expected) {
				return;
			}
			Thread.sleep(1);
		}
		throw new AssertionError("expected value was not observed");
	}

	private static void terminateChild(Process process) throws InterruptedException {
		process.destroy();
		if (!process.waitFor(1, TimeUnit.SECONDS)) {
			process.destroyForcibly();
			if (!process.waitFor(CHILD_TERMINATION_BOUND.toMillis(), TimeUnit.MILLISECONDS)) {
				throw new AssertionError("single-carrier child could not be terminated");
			}
		}
	}

	private static String readChildDiagnostic(Path output) throws IOException {
		try (InputStream input = Files.newInputStream(output)) {
			byte[] bytes = input.readNBytes(CHILD_DIAGNOSTIC_LIMIT + 1);
			int length = Math.min(bytes.length, CHILD_DIAGNOSTIC_LIMIT);
			String diagnostic = new String(bytes, 0, length, StandardCharsets.UTF_8);
			return bytes.length > CHILD_DIAGNOSTIC_LIMIT
					? diagnostic + System.lineSeparator() + "[truncated]"
					: diagnostic;
		}
	}

	public static final class SingleCarrierProbe {

		private SingleCarrierProbe() {
		}

		public static void main(String[] args) throws Exception {
			require(args.length == 0, "single-carrier probe does not accept arguments");
			require("1".equals(System.getProperty("jdk.virtualThreadScheduler.parallelism")),
					"virtual-thread scheduler parallelism must be one");
			require("1".equals(System.getProperty("jdk.virtualThreadScheduler.maxPoolSize")),
					"virtual-thread scheduler max pool size must be one");

			List<ProviderConcurrencyObservation> observations =
					Collections.synchronizedList(new ArrayList<>());
			AtomicInteger calls = new AtomicInteger();
			var coordinator = new BoundedProviderConcurrencyCoordinator(
					ProviderConcurrencyMode.PROVIDER_SCOPED, observations::add);
			try {
				AdmissionLease request = readyForKakao(coordinator);
				try (request; KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
						command -> {
							calls.incrementAndGet();
							return delivered();
						}, coordinator)) {
					awaitVirtualMarker("pinpop-kakao-single-carrier-ready");
					CompletableFuture<KakaoLookupDispatcher.LookupHandle> submitted =
							new CompletableFuture<>();
					Thread submitter = Thread.ofVirtual()
							.name("pinpop-kakao-single-carrier-submitter")
							.start(() -> {
								try {
									require(Thread.currentThread().isVirtual(),
											"submitter must be virtual");
									submitted.complete(dispatcher.submit(
											request, 1, command("single-carrier"),
											deadline(), () -> false));
								}
								catch (Throwable failure) {
									submitted.completeExceptionally(failure);
								}
							});

					KakaoLookupDispatcher.LookupHandle handle =
							submitted.get(5, TimeUnit.SECONDS);
					submitter.join(Duration.ofSeconds(5));
					require(!submitter.isAlive(), "virtual submitter did not terminate");
					require(handle.future().get(5, TimeUnit.SECONDS)
							instanceof PlaceLookupResult.Delivered,
						"fake lookup did not deliver a terminal result");
					require(handle.dispatched(), "fake lookup was not dispatched");
					require(calls.get() == 1, "fake lookup must dispatch exactly once");
					dispatcher.completeRequest(request);
				}
			}
			finally {
				coordinator.close();
			}

			awaitVirtualMarker("pinpop-kakao-single-carrier-final");
			synchronized (observations) {
				for (String metric : List.of(
						"pinpop.provider.concurrency.task.pending",
						"pinpop.provider.concurrency.task.logical.lanes",
						"pinpop.provider.concurrency.task.submitted",
						"pinpop.provider.concurrency.task.live",
						"pinpop.provider.concurrency.task.runnable",
						"pinpop.provider.concurrency.residual.dispatcher.workers")) {
					require(lastObservationValue(observations, metric) == 0,
							metric + " did not drain to zero");
				}
			}
		}

		private static long lastObservationValue(
				List<ProviderConcurrencyObservation> observations, String metric) {
			return observations.stream()
					.filter(observation -> observation.metricName().equals(metric))
					.reduce((first, second) -> second)
					.orElseThrow(() -> new AssertionError(metric + " was not observed"))
					.value();
		}

		private static void awaitVirtualMarker(String name) throws InterruptedException {
			CountDownLatch marker = new CountDownLatch(1);
			Thread.ofVirtual().name(name).start(marker::countDown);
			require(marker.await(5, TimeUnit.SECONDS), name + " did not run");
		}

		private static void require(boolean condition, String message) {
			if (!condition) {
				throw new AssertionError(message);
			}
		}
	}

	public static final class NoncooperativeTransportProbe {

		private NoncooperativeTransportProbe() {
		}

		public static void main(String[] args) throws Exception {
			require(args.length == 0, "noncooperative probe does not accept arguments");
			List<ProviderConcurrencyObservation> observations =
					Collections.synchronizedList(new ArrayList<>());
			var coordinator = new BoundedProviderConcurrencyCoordinator(
					ProviderConcurrencyMode.PROVIDER_SCOPED, observations::add);
			AdmissionLease request = readyForKakao(coordinator);
			CountDownLatch started = new CountDownLatch(1);
			CountDownLatch release = new CountDownLatch(1);
			AtomicInteger calls = new AtomicInteger();
			KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(command -> {
				calls.incrementAndGet();
				started.countDown();
				try {
					release.await();
				}
				catch (InterruptedException exception) {
					throw new AssertionError(
							"noncooperative fake must not be force-interrupted", exception);
				}
				return delivered();
			}, coordinator);
			try {
				KakaoLookupDispatcher.LookupHandle handle = dispatcher.submit(
						request, 1, command("noncooperative"), deadline(), () -> false);
				require(started.await(5, TimeUnit.SECONDS), "fake lookup did not start");
				CompletableFuture<Throwable> closeResult = new CompletableFuture<>();
				Thread closer = Thread.ofPlatform().start(() -> {
					try {
						dispatcher.close();
						closeResult.complete(null);
					}
					catch (Throwable failure) {
						closeResult.complete(failure);
					}
				});
				Throwable closeFailure = closeResult.get(7, TimeUnit.SECONDS);
				closer.join(Duration.ofSeconds(1));
				require(closeFailure instanceof IllegalStateException,
						"close must refuse success while the task is alive");
				require(!handle.future().isDone(),
						"noncooperative task must remain owned before release");
				require(lastObservationValue(observations,
						"pinpop.provider.concurrency.task.logical.lanes") > 0,
						"live task logical lane was falsely reported as zero");
				try {
					dispatcher.submit(request, 2, command("must-not-dispatch"),
							deadline(), () -> false);
					throw new AssertionError("closed dispatcher accepted a new call");
				}
				catch (IllegalStateException expected) {
					// Closed admission is the required bounded refusal.
				}
				require(calls.get() == 1, "shutdown started a new provider call");
				release.countDown();
				require(handle.future().get(5, TimeUnit.SECONDS)
						instanceof PlaceLookupResult.Delivered,
						"released fake did not finish naturally");
				dispatcher.completeRequest(request);
				dispatcher.close();
			}
			finally {
				release.countDown();
				request.close();
				try {
					dispatcher.close();
				}
				finally {
					coordinator.close();
				}
			}
		}

		private static long lastObservationValue(
				List<ProviderConcurrencyObservation> observations, String metric) {
			synchronized (observations) {
				return observations.stream()
						.filter(observation -> observation.metricName().equals(metric))
						.reduce((first, second) -> second)
						.orElseThrow(() -> new AssertionError(metric + " was not observed"))
						.value();
			}
		}

		private static void require(boolean condition, String message) {
			if (!condition) {
				throw new AssertionError(message);
			}
		}
	}

	private static final class DispatchRecordingCoordinator
			implements ProviderConcurrencyCoordinator {

		private final ProviderConcurrencyCoordinator delegate;
		private final List<AdmissionLease> kakaoDispatchOrder =
				Collections.synchronizedList(new ArrayList<>());
		private final List<DispatchRecord> kakaoDispatchRecords =
				Collections.synchronizedList(new ArrayList<>());

		private DispatchRecordingCoordinator(ProviderConcurrencyCoordinator delegate) {
			this.delegate = delegate;
		}

		private List<AdmissionLease> kakaoDispatchOrder() {
			synchronized (this.kakaoDispatchOrder) {
				return List.copyOf(this.kakaoDispatchOrder);
			}
		}

		private List<Integer> kakaoCallOrdinals(AdmissionLease request) {
			synchronized (this.kakaoDispatchRecords) {
				return this.kakaoDispatchRecords.stream()
						.filter(record -> record.request() == request)
						.map(DispatchRecord::callOrdinal)
						.toList();
			}
		}

		@Override
		public AdmissionResult acquireRequest(RequestAdmissionCommand command) {
			return this.delegate.acquireRequest(command);
		}

		@Override
		public StageAdmissionResult acquireStage(StageAdmissionCommand command) {
			return wrap(command.requestLease(), this.delegate.acquireStage(command));
		}

		@Override
		public StageAdmissionResult tryAcquireStage(StageAdmissionCommand command) {
			return wrap(command.requestLease(), this.delegate.tryAcquireStage(command));
		}

		@Override
		public void recordStageBypass(StageBypassCommand command) {
			this.delegate.recordStageBypass(command);
		}

		@Override
		public DispatcherWorkerLease registerDispatcherWorker() {
			return this.delegate.registerDispatcherWorker();
		}

		private StageAdmissionResult wrap(
				AdmissionLease requestLease, StageAdmissionResult result) {
			if (!(result instanceof StageAdmissionResult.Granted granted)) {
				return result;
			}
			var delegateLease = granted.lease();
			return new StageAdmissionResult.Granted(
					new com.pinpop.providerconcurrency.application.port.in.StageLease() {
						@Override
						public ProviderStage stage() {
							return delegateLease.stage();
						}

						@Override
						public boolean isActive() {
							return delegateLease.isActive();
						}

						@Override
						public void bindExecutionOwner() {
							delegateLease.bindExecutionOwner();
						}

						@Override
						public void recordDispatch(int callOrdinal) {
							delegateLease.recordDispatch(callOrdinal);
							if (delegateLease.stage() == ProviderStage.KAKAO) {
								kakaoDispatchOrder.add(requestLease);
								kakaoDispatchRecords.add(
										new DispatchRecord(requestLease, callOrdinal));
							}
						}

						@Override
						public void complete(String outcome, String reason) {
							delegateLease.complete(outcome, reason);
						}

						@Override
						public void close() {
							delegateLease.close();
						}
					});
		}

		@Override
		public void recordCleanupTerminal(
				AdmissionLease requestLease, String outcome, String reason) {
			this.delegate.recordCleanupTerminal(requestLease, outcome, reason);
		}

		@Override
		public void recordTaskSnapshot(
				ProviderRoute route,
				long pending,
				long logicalLanes,
				long submitted,
				long live,
				long runnable) {
			this.delegate.recordTaskSnapshot(
					route, pending, logicalLanes, submitted, live, runnable);
		}

		@Override
		public void recordRequestTaskSnapshot(
				AdmissionLease requestLease,
				long pending,
				long logicalLanes,
				long activeExecutions) {
			this.delegate.recordRequestTaskSnapshot(
					requestLease, pending, logicalLanes, activeExecutions);
		}

		@Override
		public void recordCancellationResidual(AdmissionLease requestLease) {
			this.delegate.recordCancellationResidual(requestLease);
		}

		@Override
		public void recordCancellationRemoval(
				AdmissionLease requestLease,
				ProviderStage stage,
				com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome outcome) {
			this.delegate.recordCancellationRemoval(requestLease, stage, outcome);
		}

		@Override
		public void close() {
			this.delegate.close();
		}
	}

	private record DispatchRecord(AdmissionLease request, int callOrdinal) {
	}
}
