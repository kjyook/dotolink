package com.pinpop.placeresolution.concurrencystudy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.Candidate;

/** Virtual-thread safety replay; wall-clock evidence is deliberately kept outside artifacts. */
final class ExecutorReplay {

	private static final int WARMUP = 5;
	private static final int MEASURED = 20;
	private static final long WALL_MILLIS_PER_LOGICAL_SECOND = 1;

	static int kakaoOrderingFaultFixture(StudyProtocol.KakaoFairness fairness) {
		return KakaoPolicyScheduler.intentionalOutOfOrderFixture(fairness);
	}

	static int pipelineCancellationGuardFaultFixture() {
		Candidate candidate = StudyProtocol.candidates().stream()
				.filter(value -> "global-n2-q4-fifo".equals(value.id()))
				.findFirst().orElseThrow();
		ReplayController controller = new ReplayController(candidate, true);
		controller.probeCancellationDuringApifyCleanup();
		controller.probeCancellationDuringGemini();
		controller.probeCancellationDuringKakao();
		return controller.violations.get();
	}

	ReplayResult run(
			Candidate control,
			List<Candidate> rankedEligible,
			BaselineConformance.Result conformance) {
		return run(control, rankedEligible, conformance.pass(), this::probe);
	}

	ReplayResult run(
			Candidate control,
			List<Candidate> rankedEligible,
			boolean preconditionPass) {
		return run(control, rankedEligible, preconditionPass, this::probe);
	}

	ReplayResult run(
			Candidate control,
			List<Candidate> rankedEligible,
			boolean preconditionPass,
			ReplayProbe replayProbe) {
		if (!preconditionPass) {
			return new ReplayResult(
					List.of(), StopReason.PRECONDITION_FAILED, null,
					WARMUP, MEASURED, List.of());
		}
		List<Attempt> attempts = new ArrayList<>();
		List<Long> wallNanos = new ArrayList<>();
		ProbeResult controlResult;
		try {
			controlResult = replayProbe.replay(control);
			validateProbeResult(controlResult);
		}
		catch (RuntimeException exception) {
			return new ReplayResult(
					List.of(new Attempt(control.id(), "HARNESS_ERROR", 1)),
					StopReason.CONTROL_FAILED, null, WARMUP, MEASURED, List.of());
		}
		attempts.add(new Attempt(
				control.id(), controlResult.pass ? "PASS" : "SAFETY_VETO",
				controlResult.invariantViolations));
		wallNanos.addAll(controlResult.measuredWallNanos);
		if (!controlResult.pass) {
			return new ReplayResult(
					List.copyOf(attempts), StopReason.CONTROL_FAILED, null,
					WARMUP, MEASURED, List.copyOf(wallNanos));
		}

		for (Candidate candidate : rankedEligible) {
			ProbeResult result;
			try {
				result = replayProbe.replay(candidate);
				validateProbeResult(result);
			}
			catch (RuntimeException exception) {
				attempts.add(new Attempt(candidate.id(), "HARNESS_ERROR", 1));
				return new ReplayResult(
						List.copyOf(attempts), StopReason.CANDIDATE_REPLAY_ERROR, null,
						WARMUP, MEASURED, List.copyOf(wallNanos));
			}
			wallNanos.addAll(result.measuredWallNanos);
			attempts.add(new Attempt(
					candidate.id(), result.pass ? "PASS" : "SAFETY_VETO",
					result.invariantViolations));
			if (result.pass) {
				return new ReplayResult(
						List.copyOf(attempts), StopReason.FIRST_PASS, candidate.id(),
						WARMUP, MEASURED, List.copyOf(wallNanos));
			}
		}
		return new ReplayResult(
				List.copyOf(attempts), StopReason.ELIGIBLE_EXHAUSTED, null,
				WARMUP, MEASURED, List.copyOf(wallNanos));
	}

	private static void validateProbeResult(ProbeResult result) {
		if (result == null || result.invariantViolations < 0
				|| result.pass != (result.invariantViolations == 0)
				|| result.measuredWallNanos.size() != MEASURED
				|| result.measuredWallNanos.stream().anyMatch(value -> value == null || value < 0)) {
			throw new IllegalStateException("executor replay repetition evidence drift");
		}
	}

	private ProbeResult probe(Candidate candidate) {
		List<Long> wall = new ArrayList<>(MEASURED);
		int violations = 0;
		for (int repetition = 0; repetition < WARMUP + MEASURED; repetition++) {
			long started = System.nanoTime();
			violations += replayOnce(candidate);
			if (repetition >= WARMUP) {
				wall.add(System.nanoTime() - started);
			}
		}
		return new ProbeResult(violations == 0, violations, List.copyOf(wall));
	}

	private static int replayOnce(Candidate candidate) {
		ReplayController controller = new ReplayController(candidate);
		int taskCount = candidate.n() + candidate.q() + 4;
		CountDownLatch ready = new CountDownLatch(taskCount);
		CountDownLatch start = new CountDownLatch(1);
		try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
			for (int index = 0; index < taskCount; index++) {
				int requestOrdinal = index;
				executor.submit(() -> {
					ready.countDown();
					await(start);
					controller.runRequest(requestOrdinal);
				});
			}
			await(ready);
			start.countDown();
		}
		controller.probeAdmissionCancellationAndDeadline();
		controller.probeAdmissionFifoNoBarging();
		controller.probeProviderCancellationAndDeadline();
		controller.probeCancellationDuringApifyCleanup();
		controller.probeCancellationDuringGemini();
		controller.probeCancellationDuringKakao();
		controller.probeExecutorShutdown();
		return controller.finish();
	}

	private static void scaledDelay(long logicalSeconds) {
		LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(
				logicalSeconds * WALL_MILLIS_PER_LOGICAL_SECOND));
	}

	private static void await(CountDownLatch latch) {
		boolean interrupted = false;
		while (true) {
			try {
				latch.await();
				break;
			}
			catch (InterruptedException exception) {
				interrupted = true;
			}
		}
		if (interrupted) {
			Thread.currentThread().interrupt();
		}
	}

	private static final class ReplayController {

		private final Candidate candidate;
		private final boolean providerScoped;
		private final Semaphore admission;
		private final Semaphore apify;
		private final Semaphore gemini;
		private final Semaphore kakao;
		private final KakaoPolicyScheduler kakaoScheduler;
		private final boolean ignorePipelineCancellationGuard;
		private final AtomicInteger violations = new AtomicInteger();
		private final AtomicInteger admitted = new AtomicInteger();
		private final AtomicInteger admissionWaiters = new AtomicInteger();
		private final AtomicInteger apifyWaiters = new AtomicInteger();
		private final AtomicInteger geminiWaiters = new AtomicInteger();
		private final AtomicInteger kakaoWaiters = new AtomicInteger();
		private final AtomicInteger kakaoRequestBuckets = new AtomicInteger();
		private final AtomicInteger apifyInFlight = new AtomicInteger();
		private final AtomicInteger geminiInFlight = new AtomicInteger();
		private final AtomicInteger kakaoInFlight = new AtomicInteger();
		private final AtomicInteger liveTasks = new AtomicInteger();
		private final AtomicInteger runnableTasks = new AtomicInteger();
		private final AtomicInteger logicalLookups = new AtomicInteger();
		private final AtomicInteger maxAdmitted = new AtomicInteger();
		private final AtomicInteger maxAdmissionWaiters = new AtomicInteger();
		private final AtomicInteger maxApifyWaiters = new AtomicInteger();
		private final AtomicInteger maxGeminiWaiters = new AtomicInteger();
		private final AtomicInteger maxKakaoRequestBuckets = new AtomicInteger();
		private final AtomicInteger maxApify = new AtomicInteger();
		private final AtomicInteger maxGemini = new AtomicInteger();
		private final AtomicInteger maxKakao = new AtomicInteger();
		private final AtomicInteger maxLiveTasks = new AtomicInteger();
		private final AtomicInteger maxRunnableTasks = new AtomicInteger();
		private final AtomicInteger maxLogicalLookups = new AtomicInteger();
		private final AtomicInteger apifyDispatches = new AtomicInteger();
		private final AtomicInteger cleanupCompletions = new AtomicInteger();
		private final AtomicInteger geminiDispatches = new AtomicInteger();
		private final AtomicInteger kakaoDispatches = new AtomicInteger();
		private final AtomicInteger expectedApify = new AtomicInteger();
		private final AtomicInteger expectedGemini = new AtomicInteger();
		private final AtomicInteger expectedKakao = new AtomicInteger();

		private ReplayController(Candidate candidate) {
			this(candidate, false);
		}

		private ReplayController(
				Candidate candidate, boolean ignorePipelineCancellationGuard) {
			this.candidate = candidate;
			this.ignorePipelineCancellationGuard = ignorePipelineCancellationGuard;
			this.providerScoped = candidate.topology() == StudyProtocol.Topology.PROVIDER_SCOPED;
			this.admission = new Semaphore(candidate.n(), true);
			this.apify = this.providerScoped ? new Semaphore(candidate.apify(), true) : null;
			this.gemini = this.providerScoped ? new Semaphore(candidate.gemini(), true) : null;
			this.kakao = this.providerScoped ? new Semaphore(candidate.kakao(), true) : null;
			this.kakaoScheduler = new KakaoPolicyScheduler(
					candidate.kakaoFairness(), this.violations);
		}

		private void runRequest(int requestOrdinal) {
			if (!acquireAdmission(System.nanoTime() + TimeUnit.SECONDS.toNanos(1))) {
				return;
			}
			int calls = switch (requestOrdinal % 4) {
				case 0 -> 0;
				case 1 -> 1;
				case 2 -> 5;
				default -> 10;
			};
			int current = this.admitted.incrementAndGet();
			max(this.maxAdmitted, current);
			this.expectedApify.incrementAndGet();
			this.expectedGemini.incrementAndGet();
			this.expectedKakao.addAndGet(calls);
			try {
				withProvider(this.apify, this.apifyInFlight, apifyCapacity(), this.maxApify, () -> {
					this.apifyDispatches.incrementAndGet();
					scaledDelay(12);
					scaledDelay(2);
					this.cleanupCompletions.incrementAndGet();
				});
				withProvider(this.gemini, this.geminiInFlight, geminiCapacity(), this.maxGemini,
						() -> {
							this.geminiDispatches.incrementAndGet();
							scaledDelay(4);
						});
				runKakao(calls);
			}
			finally {
				this.admitted.decrementAndGet();
				this.admission.release();
			}
		}

		private boolean acquireAdmission(long deadlineNanos) {
			try {
				if (this.admission.tryAcquire(0, TimeUnit.NANOSECONDS)) {
					return true;
				}
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				return false;
			}
			if (!reserveBoundedWaiter(
					this.admissionWaiters, this.maxAdmissionWaiters, this.candidate.q())) {
				return false;
			}
			try {
				long remaining = Math.max(0, deadlineNanos - System.nanoTime());
				return remaining > 0 && this.admission.tryAcquire(remaining, TimeUnit.NANOSECONDS);
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				return false;
			}
			finally {
				this.admissionWaiters.decrementAndGet();
			}
		}

		private void runKakao(int calls) {
			if (calls == 0) {
				return;
			}
			int outstanding = this.logicalLookups.addAndGet(calls);
			max(this.maxLogicalLookups, outstanding);
			int buckets = this.kakaoRequestBuckets.incrementAndGet();
			max(this.maxKakaoRequestBuckets, buckets);
			KakaoBucket bucket = this.kakaoScheduler.register(calls);
			int workers = Math.min(2, calls);
			try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
				for (int worker = 0; worker < workers; worker++) {
					executor.submit(() -> {
						int live = this.liveTasks.incrementAndGet();
						max(this.maxLiveTasks, live);
						try {
							while (this.kakaoScheduler.awaitTurn(bucket)) {
								withProvider(
										this.kakao, this.kakaoInFlight, kakaoCapacity(),
										this.maxKakao, () -> {
											int runnable = this.runnableTasks.incrementAndGet();
											max(this.maxRunnableTasks, runnable);
											try {
												this.kakaoDispatches.incrementAndGet();
												scaledDelay(1);
											}
											finally {
												this.runnableTasks.decrementAndGet();
												this.logicalLookups.decrementAndGet();
												this.kakaoScheduler.complete(bucket);
											}
										});
							}
						}
						finally {
							this.liveTasks.decrementAndGet();
						}
					});
				}
			}
			finally {
				this.kakaoRequestBuckets.decrementAndGet();
			}
		}

		private boolean withProvider(
				Semaphore permit,
				AtomicInteger inFlight,
				int capacity,
				AtomicInteger maximum,
				Runnable action) {
			return withProvider(
					permit, inFlight, capacity, maximum, Long.MAX_VALUE, () -> false, action);
		}

		private boolean withProvider(
				Semaphore permit,
				AtomicInteger inFlight,
				int capacity,
				AtomicInteger maximum,
				long deadlineNanos,
				java.util.function.BooleanSupplier cancelled,
				Runnable action) {
			if (cancelled.getAsBoolean() || deadlineNanos - System.nanoTime() <= 0) {
				return false;
			}
			boolean permitHeld = false;
			if (permit != null) {
				AtomicInteger waiters = providerWaiters(permit);
				AtomicInteger maxWaiters = providerMaxWaiters(permit);
				boolean acquired = false;
				try {
					acquired = permit.tryAcquire(0, TimeUnit.NANOSECONDS);
				}
				catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
				}
				if (!acquired) {
					int waiting = waiters.incrementAndGet();
					max(maxWaiters, waiting);
					try {
						long remaining = Math.max(0, deadlineNanos - System.nanoTime());
						acquired = remaining > 0
								&& permit.tryAcquire(remaining, TimeUnit.NANOSECONDS);
					}
					catch (InterruptedException exception) {
						Thread.currentThread().interrupt();
						acquired = false;
					}
					finally {
						waiters.decrementAndGet();
					}
				}
				if (!acquired) {
					return false;
				}
				permitHeld = true;
			}
			if (cancelled.getAsBoolean() || deadlineNanos - System.nanoTime() <= 0) {
				if (permitHeld) {
					permit.release();
				}
				return false;
			}
			int current = inFlight.incrementAndGet();
			max(maximum, current);
			if (current > capacity) {
				this.violations.incrementAndGet();
			}
			try {
				action.run();
			}
			finally {
				inFlight.decrementAndGet();
				if (permitHeld) {
					permit.release();
				}
			}
			return true;
		}

		private AtomicInteger providerWaiters(Semaphore permit) {
			if (permit == this.apify) {
				return this.apifyWaiters;
			}
			if (permit == this.gemini) {
				return this.geminiWaiters;
			}
			return this.kakaoWaiters;
		}

		private AtomicInteger providerMaxWaiters(Semaphore permit) {
			if (permit == this.apify) {
				return this.maxApifyWaiters;
			}
			if (permit == this.gemini) {
				return this.maxGeminiWaiters;
			}
			return new AtomicInteger();
		}

		private void probeAdmissionCancellationAndDeadline() {
			this.admission.acquireUninterruptibly(this.candidate.n());
			try {
				if (this.candidate.q() == 0) {
					if (acquireAdmission(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1))) {
						this.violations.incrementAndGet();
						this.admission.release();
					}
					return;
				}
				AtomicBoolean dispatched = new AtomicBoolean();
				Thread cancelled = Thread.ofVirtual().start(() -> {
					if (acquireAdmission(System.nanoTime() + TimeUnit.SECONDS.toNanos(1))) {
						dispatched.set(true);
						this.admission.release();
					}
				});
				if (!awaitQueued(this.admission)) {
					this.violations.incrementAndGet();
				}
				cancelled.interrupt();
				join(cancelled);
				boolean deadlineAcquired = acquireAdmission(
						System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2));
				if (deadlineAcquired) {
					this.admission.release();
				}
				if (dispatched.get() || deadlineAcquired || this.admission.hasQueuedThreads()
						|| this.admissionWaiters.get() != 0) {
					this.violations.incrementAndGet();
				}
			}
			finally {
				this.admission.release(this.candidate.n());
			}
		}

		private void probeAdmissionFifoNoBarging() {
			if (this.candidate.q() < 2) {
				return;
			}
			this.admission.acquireUninterruptibly(this.candidate.n());
			List<Integer> grants = java.util.Collections.synchronizedList(new ArrayList<>());
			Thread first = Thread.ofVirtual().start(() -> {
				if (acquireAdmission(System.nanoTime() + TimeUnit.SECONDS.toNanos(1))) {
					grants.add(0);
					this.admission.release();
				}
			});
			if (!awaitQueued(this.admission)) {
				this.violations.incrementAndGet();
			}
			Thread second = Thread.ofVirtual().start(() -> {
				if (acquireAdmission(System.nanoTime() + TimeUnit.SECONDS.toNanos(1))) {
					grants.add(1);
					this.admission.release();
				}
			});
			long queuedDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
			while (this.admission.getQueueLength() < 2 && System.nanoTime() < queuedDeadline) {
				Thread.onSpinWait();
			}
			if (this.admission.getQueueLength() < 2) {
				this.violations.incrementAndGet();
			}
			this.admission.release();
			join(first);
			join(second);
			this.admission.release(this.candidate.n() - 1);
			if (!grants.equals(List.of(0, 1))) {
				this.violations.incrementAndGet();
			}
		}

		private void probeProviderCancellationAndDeadline() {
			if (!this.providerScoped) {
				return;
			}
			probeSemaphoreCancellationAndDeadline(this.apify, this.candidate.apify());
			probeSemaphoreCancellationAndDeadline(this.gemini, this.candidate.gemini());
			probeSemaphoreCancellationAndDeadline(this.kakao, this.candidate.kakao());
		}

		private void probeSemaphoreCancellationAndDeadline(
				Semaphore semaphore, int capacity) {
			semaphore.acquireUninterruptibly(capacity);
			try {
				AtomicBoolean dispatched = new AtomicBoolean();
				AtomicBoolean cancelledSignal = new AtomicBoolean();
				Thread cancelled = Thread.ofVirtual().start(() -> {
					withProvider(
							semaphore, inFlight(semaphore), providerCapacity(semaphore),
							providerMaximum(semaphore),
							System.nanoTime() + TimeUnit.SECONDS.toNanos(1),
							cancelledSignal::get, () -> dispatched.set(true));
				});
				if (!awaitQueued(semaphore)) {
					this.violations.incrementAndGet();
				}
				cancelledSignal.set(true);
				cancelled.interrupt();
				join(cancelled);
				boolean deadlineAcquired = withProvider(
						semaphore, inFlight(semaphore), providerCapacity(semaphore),
						providerMaximum(semaphore),
						System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2),
						() -> false, () -> dispatched.set(true));
				if (dispatched.get() || deadlineAcquired || semaphore.hasQueuedThreads()) {
					this.violations.incrementAndGet();
				}
			}
			finally {
				semaphore.release(capacity);
			}
		}

		private AtomicInteger inFlight(Semaphore permit) {
			if (permit == this.apify) {
				return this.apifyInFlight;
			}
			if (permit == this.gemini) {
				return this.geminiInFlight;
			}
			return this.kakaoInFlight;
		}

		private AtomicInteger providerMaximum(Semaphore permit) {
			if (permit == this.apify) {
				return this.maxApify;
			}
			if (permit == this.gemini) {
				return this.maxGemini;
			}
			return this.maxKakao;
		}

		private int providerCapacity(Semaphore permit) {
			if (permit == this.apify) {
				return apifyCapacity();
			}
			if (permit == this.gemini) {
				return geminiCapacity();
			}
			return kakaoCapacity();
		}

		private void probeCancellationDuringApifyCleanup() {
			AtomicBoolean cancelled = new AtomicBoolean();
			CountDownLatch dispatched = new CountDownLatch(1);
			int beforeGemini = this.geminiDispatches.get();
			int beforeKakao = this.kakaoDispatches.get();
			int beforeCleanup = this.cleanupCompletions.get();
			this.expectedApify.incrementAndGet();
			Thread request = Thread.ofVirtual().start(() -> {
				if (!acquireAdmission(System.nanoTime() + TimeUnit.SECONDS.toNanos(1))) {
					this.violations.incrementAndGet();
					return;
				}
				this.admitted.incrementAndGet();
				try {
					withProvider(this.apify, this.apifyInFlight, apifyCapacity(), this.maxApify, () -> {
						this.apifyDispatches.incrementAndGet();
						dispatched.countDown();
						scaledDelay(12);
						scaledDelay(2);
						this.cleanupCompletions.incrementAndGet();
					});
					boolean geminiRan = withProvider(
							this.gemini, this.geminiInFlight, geminiCapacity(), this.maxGemini,
							System.nanoTime() + TimeUnit.SECONDS.toNanos(1),
							pipelineCancellation(cancelled),
							this.geminiDispatches::incrementAndGet);
					if (geminiRan) {
						dispatchGuardedKakaoCalls(cancelled, 10);
					}
				}
				finally {
					this.admitted.decrementAndGet();
					this.admission.release();
				}
			});
			await(dispatched);
			cancelled.set(true);
			join(request);
			if (this.cleanupCompletions.get() != beforeCleanup + 1
					|| this.geminiDispatches.get() != beforeGemini
					|| this.kakaoDispatches.get() != beforeKakao) {
				this.violations.incrementAndGet();
			}
		}

		private void probeCancellationDuringGemini() {
			AtomicBoolean cancelled = new AtomicBoolean();
			CountDownLatch dispatched = new CountDownLatch(1);
			int beforeKakao = this.kakaoDispatches.get();
			this.expectedApify.incrementAndGet();
			this.expectedGemini.incrementAndGet();
			Thread request = Thread.ofVirtual().start(() -> {
				if (!acquireAdmission(System.nanoTime() + TimeUnit.SECONDS.toNanos(1))) {
					this.violations.incrementAndGet();
					return;
				}
				try {
					withProvider(this.apify, this.apifyInFlight, apifyCapacity(), this.maxApify, () -> {
						this.apifyDispatches.incrementAndGet();
						scaledDelay(1);
						this.cleanupCompletions.incrementAndGet();
					});
					withProvider(this.gemini, this.geminiInFlight, geminiCapacity(), this.maxGemini,
							() -> {
								this.geminiDispatches.incrementAndGet();
								dispatched.countDown();
								scaledDelay(4);
							});
					dispatchGuardedKakaoCalls(cancelled, 10);
				}
				finally {
					this.admission.release();
				}
			});
			await(dispatched);
			cancelled.set(true);
			join(request);
			if (this.kakaoDispatches.get() != beforeKakao) {
				this.violations.incrementAndGet();
			}
		}

		private void probeCancellationDuringKakao() {
			AtomicBoolean cancelled = new AtomicBoolean();
			CountDownLatch dispatched = new CountDownLatch(1);
			this.expectedApify.incrementAndGet();
			this.expectedGemini.incrementAndGet();
			this.expectedKakao.incrementAndGet();
			Thread request = Thread.ofVirtual().start(() -> {
				if (!acquireAdmission(System.nanoTime() + TimeUnit.SECONDS.toNanos(1))) {
					this.violations.incrementAndGet();
					return;
				}
				try {
					withProvider(this.apify, this.apifyInFlight, apifyCapacity(), this.maxApify, () -> {
						this.apifyDispatches.incrementAndGet();
						scaledDelay(1);
						this.cleanupCompletions.incrementAndGet();
					});
					withProvider(this.gemini, this.geminiInFlight, geminiCapacity(), this.maxGemini,
							() -> this.geminiDispatches.incrementAndGet());
					for (int call = 0; call < 10; call++) {
						int ordinal = call;
						boolean ran = withProvider(
								this.kakao, this.kakaoInFlight, kakaoCapacity(), this.maxKakao,
								System.nanoTime() + TimeUnit.SECONDS.toNanos(1),
								pipelineCancellation(cancelled), () -> {
									this.kakaoDispatches.incrementAndGet();
									if (ordinal == 0) {
										dispatched.countDown();
										scaledDelay(2);
									}
								});
						if (!ran) {
							break;
						}
					}
				}
				finally {
					this.admission.release();
				}
			});
			await(dispatched);
			cancelled.set(true);
			join(request);
		}

		private java.util.function.BooleanSupplier pipelineCancellation(
				AtomicBoolean cancelled) {
			return this.ignorePipelineCancellationGuard ? () -> false : cancelled::get;
		}

		private void dispatchGuardedKakaoCalls(AtomicBoolean cancelled, int calls) {
			for (int call = 0; call < calls; call++) {
				boolean ran = withProvider(
						this.kakao, this.kakaoInFlight, kakaoCapacity(), this.maxKakao,
						System.nanoTime() + TimeUnit.SECONDS.toNanos(1),
						pipelineCancellation(cancelled),
						this.kakaoDispatches::incrementAndGet);
				if (!ran) {
					break;
				}
			}
		}

		private void probeExecutorShutdown() {
			this.admission.acquireUninterruptibly(this.candidate.n());
			AtomicBoolean dispatched = new AtomicBoolean();
			ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
			try {
				executor.submit(() -> {
					try {
						this.admission.acquire();
						dispatched.set(true);
						this.admission.release();
					}
					catch (InterruptedException exception) {
						Thread.currentThread().interrupt();
					}
				});
				if (!awaitQueued(this.admission)) {
					this.violations.incrementAndGet();
				}
				executor.shutdownNow();
				try {
					if (!executor.awaitTermination(1, TimeUnit.SECONDS)) {
						this.violations.incrementAndGet();
					}
				}
				catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					this.violations.incrementAndGet();
				}
			}
			finally {
				executor.shutdownNow();
				this.admission.release(this.candidate.n());
			}
			if (dispatched.get() || this.admission.hasQueuedThreads()) {
				this.violations.incrementAndGet();
			}
		}

		private int finish() {
			boolean permitsDrained = this.admission.availablePermits() == this.candidate.n()
					&& (!this.providerScoped
							|| (this.apify.availablePermits() == this.candidate.apify()
									&& this.gemini.availablePermits() == this.candidate.gemini()
									&& this.kakao.availablePermits() == this.candidate.kakao()));
			boolean callsMatch = this.apifyDispatches.get() == this.expectedApify.get()
					&& this.cleanupCompletions.get() == this.apifyDispatches.get()
					&& this.geminiDispatches.get() == this.expectedGemini.get()
					&& this.kakaoDispatches.get() == this.expectedKakao.get();
			boolean bounds = this.maxAdmitted.get() <= this.candidate.n()
					&& this.maxAdmissionWaiters.get() <= this.candidate.q()
					&& this.maxApifyWaiters.get() <= this.candidate.n()
					&& this.maxGeminiWaiters.get() <= this.candidate.n()
					&& this.maxKakaoRequestBuckets.get() <= this.candidate.n()
					&& this.maxApify.get() <= apifyCapacity()
					&& this.maxGemini.get() <= geminiCapacity()
					&& this.maxKakao.get() <= kakaoCapacity()
					&& this.maxLiveTasks.get() <= this.candidate.n() * 2
					&& this.maxRunnableTasks.get() <= this.candidate.n() * 2
					&& this.maxLogicalLookups.get() <= this.candidate.n() * 10;
			if (!permitsDrained || !callsMatch || !bounds
					|| this.admitted.get() != 0 || this.admissionWaiters.get() != 0
					|| this.apifyWaiters.get() != 0 || this.geminiWaiters.get() != 0
					|| this.kakaoWaiters.get() != 0 || this.kakaoRequestBuckets.get() != 0
					|| this.liveTasks.get() != 0
					|| this.runnableTasks.get() != 0 || this.logicalLookups.get() != 0
					|| !this.kakaoScheduler.drained()) {
				this.violations.incrementAndGet();
			}
			return this.violations.get();
		}

		private int apifyCapacity() {
			return this.providerScoped ? this.candidate.apify() : this.candidate.n();
		}

		private int geminiCapacity() {
			return this.providerScoped ? this.candidate.gemini() : this.candidate.n();
		}

		private int kakaoCapacity() {
			return this.providerScoped ? this.candidate.kakao() : this.candidate.n() * 2;
		}

		private static boolean reserveBoundedWaiter(
				AtomicInteger waiters, AtomicInteger maximum, int bound) {
			while (true) {
				int current = waiters.get();
				if (current >= bound) {
					return false;
				}
				if (waiters.compareAndSet(current, current + 1)) {
					max(maximum, current + 1);
					return true;
				}
			}
		}

		private static void max(AtomicInteger maximum, int value) {
			maximum.accumulateAndGet(value, Math::max);
		}

		private static boolean awaitQueued(Semaphore semaphore) {
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
			while (!semaphore.hasQueuedThreads() && System.nanoTime() < deadline) {
				Thread.onSpinWait();
			}
			return semaphore.hasQueuedThreads();
		}

		private static void join(Thread thread) {
			try {
				thread.join(TimeUnit.SECONDS.toMillis(1));
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
			}
			if (thread.isAlive()) {
				throw new IllegalStateException("executor replay thread did not drain");
			}
		}
	}

	private static final class KakaoPolicyScheduler {

		private final StudyProtocol.KakaoFairness fairness;
		private final AtomicInteger violations;
		private final java.util.ArrayDeque<KakaoBucket> actual = new java.util.ArrayDeque<>();
		private final List<KakaoBucket> registered = new ArrayList<>();
		private int expectedRoundCursor = -1;

		private KakaoPolicyScheduler(
				StudyProtocol.KakaoFairness fairness, AtomicInteger violations) {
			this.fairness = fairness;
			this.violations = violations;
		}

		private synchronized KakaoBucket register(int calls) {
			KakaoBucket bucket = new KakaoBucket(this.registered.size(), calls);
			this.actual.addLast(bucket);
			this.registered.add(bucket);
			notifyAll();
			return bucket;
		}

		private synchronized boolean awaitTurn(KakaoBucket bucket) {
			while (bucket.remainingToGrant > 0
					&& (this.actual.peekFirst() != bucket || bucket.inFlight >= 2)) {
				try {
					wait();
				}
				catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					return false;
				}
			}
			if (bucket.remainingToGrant == 0) {
				return false;
			}
			KakaoBucket actualGrant = this.actual.removeFirst();
			KakaoBucket expectedGrant = expectedGrant();
			if (actualGrant != bucket || expectedGrant != bucket) {
				this.violations.incrementAndGet();
			}
			bucket.remainingToGrant--;
			if (expectedGrant != null) {
				expectedGrant.expectedRemaining--;
			}
			bucket.inFlight++;
			if (bucket.remainingToGrant > 0) {
				if (this.fairness == StudyProtocol.KakaoFairness.REQUEST_ROUND_ROBIN) {
					this.actual.addLast(bucket);
				}
				else {
					this.actual.addFirst(bucket);
				}
			}
			notifyAll();
			return true;
		}

		private synchronized void complete(KakaoBucket bucket) {
			bucket.inFlight--;
			if (bucket.inFlight < 0) {
				this.violations.incrementAndGet();
				bucket.inFlight = 0;
			}
			notifyAll();
		}

		private synchronized boolean drained() {
			return this.actual.isEmpty()
					&& this.registered.stream().allMatch(bucket ->
							bucket.expectedRemaining == 0);
		}

		private KakaoBucket expectedGrant() {
			if (this.fairness == StudyProtocol.KakaoFairness.CALL_FIFO) {
				return this.registered.stream()
						.filter(bucket -> bucket.expectedRemaining > 0)
						.findFirst().orElse(null);
			}
			for (int offset = 1; offset <= this.registered.size(); offset++) {
				int index = Math.floorMod(this.expectedRoundCursor + offset,
						this.registered.size());
				KakaoBucket bucket = this.registered.get(index);
				if (bucket.expectedRemaining > 0) {
					this.expectedRoundCursor = index;
					return bucket;
				}
			}
			return null;
		}

		private static int intentionalOutOfOrderFixture(
				StudyProtocol.KakaoFairness fairness) {
			AtomicInteger violations = new AtomicInteger();
			KakaoPolicyScheduler scheduler = new KakaoPolicyScheduler(fairness, violations);
			KakaoBucket first = scheduler.register(2);
			KakaoBucket second = scheduler.register(2);
			KakaoBucket wrongActual = scheduler.actual.removeLast();
			KakaoBucket expectedHead = scheduler.expectedGrant();
			if (wrongActual != second || expectedHead != first) {
				throw new IllegalStateException("Kakao ordering fault fixture setup drift");
			}
			if (wrongActual != expectedHead) {
				violations.incrementAndGet();
			}
			return violations.get();
		}
	}

	private static final class KakaoBucket {

		private final int registrationOrdinal;
		private int remainingToGrant;
		private int expectedRemaining;
		private int inFlight;

		private KakaoBucket(int registrationOrdinal, int calls) {
			this.registrationOrdinal = registrationOrdinal;
			this.remainingToGrant = calls;
			this.expectedRemaining = calls;
		}
	}

	@FunctionalInterface
	interface ReplayProbe {
		ProbeResult replay(Candidate candidate);
	}

	record ProbeResult(boolean pass, int invariantViolations, List<Long> measuredWallNanos) {
		ProbeResult {
			measuredWallNanos = List.copyOf(measuredWallNanos);
		}
	}

	record Attempt(String subjectId, String verdict, int invariantViolationCount) {
	}

	record ReplayResult(
			List<Attempt> attempts,
			StopReason stopReason,
			String selectedCandidateId,
			int warmupRepetitions,
			int measuredRepetitions,
			List<Long> measuredWallNanos) {
	}

	enum StopReason {
		PRECONDITION_FAILED,
		CONTROL_FAILED,
		CANDIDATE_REPLAY_ERROR,
		FIRST_PASS,
		ELIGIBLE_EXHAUSTED
	}
}
