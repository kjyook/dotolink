package com.pinpop.placeenrichment.worker.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import com.pinpop.placeenrichment.application.port.in.scheduling.RunPlaceEnrichmentOutboxRelayUseCase.RelayResult;
import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentRelayPrerequisites.Check;
import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentRelayReadiness.Reason;

import org.junit.jupiter.api.Test;

class PlaceEnrichmentOutboxWorkerTest {

	@Test
	void shutdownDuringRelayPreservesCurrentCallAndDoesNotReschedule() throws Exception {
		var scheduler = new java.util.concurrent.ScheduledThreadPoolExecutor(1);
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var interrupted = new AtomicInteger();
		var calls = new AtomicInteger();
		var worker = new PlaceEnrichmentOutboxWorker(() -> {
			calls.incrementAndGet(); entered.countDown();
			try { release.await(5, TimeUnit.SECONDS); }
			catch (InterruptedException failure) { interrupted.incrementAndGet(); }
			return empty();
		}, Check::up, new PlaceEnrichmentRelayReadiness(), scheduler);
		try {
			worker.start();
			assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
			worker.close();
			release.countDown();
			assertThat(scheduler.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
			assertThat(calls).hasValue(1);
			assertThat(interrupted).hasValue(0);
			assertThat(scheduler.getQueue()).isEmpty();
		}
		finally { release.countDown(); scheduler.shutdownNow(); }
	}

	@Test
	void missingStartupPrerequisiteFailsBeforeAnyTaskIsScheduled() throws Exception {
		ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
		AtomicInteger calls = new AtomicInteger();
		PlaceEnrichmentRelayReadiness state = new PlaceEnrichmentRelayReadiness();
		PlaceEnrichmentOutboxWorker worker = new PlaceEnrichmentOutboxWorker(() -> {
			calls.incrementAndGet();
			return empty();
		}, () -> Check.down(Reason.DATABASE_NOT_READY), state, scheduler,
				Duration.ofMillis(10));

		try {
			assertThatThrownBy(worker::start).isInstanceOf(IllegalStateException.class);
			assertThat(calls).hasValue(0);
			assertThat(state.reason()).isEqualTo(Reason.DATABASE_NOT_READY);
		}
		finally {
			closeAndAssertStopped(worker, scheduler);
		}
	}

	@Test
	void runsImmediatelyThenFiveSecondPolicyAsCompletionBasedSingleFlight() throws Exception {
		ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
		AtomicInteger calls = new AtomicInteger();
		AtomicInteger inFlight = new AtomicInteger();
		AtomicInteger maximum = new AtomicInteger();
		AtomicLong firstFinished = new AtomicLong();
		AtomicLong secondStarted = new AtomicLong();
		CountDownLatch firstStarted = new CountDownLatch(1);
		CountDownLatch releaseFirst = new CountDownLatch(1);
		CountDownLatch completed = new CountDownLatch(2);
		PlaceEnrichmentOutboxWorker worker = new PlaceEnrichmentOutboxWorker(() -> {
			int call = calls.incrementAndGet();
			int active = inFlight.incrementAndGet();
			maximum.accumulateAndGet(active, Math::max);
			if (call == 1) {
				firstStarted.countDown();
				try {
					if (!releaseFirst.await(2, TimeUnit.SECONDS)) {
						throw new IllegalStateException("first relay was not released");
					}
				}
				catch (InterruptedException failure) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException("first relay was interrupted", failure);
				}
				firstFinished.set(System.nanoTime());
			}
			else if (call == 2) {
				secondStarted.set(System.nanoTime());
			}
			inFlight.decrementAndGet();
			completed.countDown();
			return empty();
		}, Check::up, new PlaceEnrichmentRelayReadiness(), scheduler,
				Duration.ofMillis(20));

		try {
			worker.start();
			assertThat(firstStarted.await(2, TimeUnit.SECONDS)).isTrue();
			assertThat(calls).hasValue(1);
			releaseFirst.countDown();
			assertThat(completed.await(2, TimeUnit.SECONDS)).isTrue();
			assertThat(maximum).hasValue(1);
			assertThat(secondStarted.get() - firstFinished.get())
					.isGreaterThanOrEqualTo(Duration.ofMillis(15).toNanos());
		}
		finally {
			releaseFirst.countDown();
			closeAndAssertStopped(worker, scheduler);
		}
	}

	@Test
	void runtimeLossPausesPollsAndFirstHealthyProbeResumesImmediately() throws Exception {
		ArrayDeque<Runnable> pendingTasks = new ArrayDeque<>();
		ScheduledExecutorService scheduler = manualScheduler(pendingTasks);
		ConcurrentLinkedQueue<Check> checks = new ConcurrentLinkedQueue<>(List.of(
				Check.up(), Check.up(),
				Check.down(Reason.RABBIT_NOT_READY), Check.up()));
		AtomicInteger calls = new AtomicInteger();
		PlaceEnrichmentRelayReadiness state = new PlaceEnrichmentRelayReadiness();
		PlaceEnrichmentOutboxWorker worker = new PlaceEnrichmentOutboxWorker(() -> {
			calls.incrementAndGet();
			return empty();
		}, () -> checks.isEmpty() ? Check.up() : checks.remove(), state, scheduler,
				Duration.ofMillis(15));

		try {
			worker.start();
			assertThat(pendingTasks).hasSize(1);

			runNext(pendingTasks);
			assertThat(calls).hasValue(1);
			assertThat(state.status()).isEqualTo(PlaceEnrichmentRelayReadiness.Status.READY);

			runNext(pendingTasks);
			assertThat(calls).hasValue(1);
			assertThat(state.reason()).isEqualTo(Reason.RABBIT_NOT_READY);

			runNext(pendingTasks);
			assertThat(calls).hasValue(2);
			assertThat(state.status()).isEqualTo(PlaceEnrichmentRelayReadiness.Status.READY);
		}
		finally {
			closeAndAssertStopped(worker, scheduler);
		}
	}

	@Test
	void relayDatabaseFailureMarksReadinessDownBeforeTheNextHealthyProbe() throws Exception {
		assertRelayFailurePauses(
				new IllegalStateException(new SQLException("database unavailable")),
				Reason.DATABASE_NOT_READY);
	}

	@Test
	void unexpectedRelayFailureMarksReadinessDownBeforeTheNextHealthyProbe() throws Exception {
		assertRelayFailurePauses(
				new IllegalStateException("unexpected relay failure"),
				Reason.UNEXPECTED_INTERNAL);
	}

	private static void assertRelayFailurePauses(
			RuntimeException failure, Reason expectedReason) throws Exception {
		ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
		AtomicInteger calls = new AtomicInteger();
		CountDownLatch recovered = new CountDownLatch(1);
		PlaceEnrichmentRelayReadiness state = new PlaceEnrichmentRelayReadiness();
		PlaceEnrichmentOutboxWorker worker = new PlaceEnrichmentOutboxWorker(() -> {
			if (calls.incrementAndGet() == 1) {
				throw failure;
			}
			recovered.countDown();
			return empty();
		}, Check::up, state, scheduler, Duration.ofMillis(200));

		try {
			worker.start();
			await(() -> state.status() == PlaceEnrichmentRelayReadiness.Status.DOWN);
			assertThat(state.reason()).isEqualTo(expectedReason);
			assertThat(calls).hasValue(1);
			assertThat(recovered.await(2, TimeUnit.SECONDS)).isTrue();
			assertThat(calls).hasValue(2);
			assertThat(state.status()).isEqualTo(PlaceEnrichmentRelayReadiness.Status.READY);
		}
		finally {
			closeAndAssertStopped(worker, scheduler);
		}
	}

	private static void closeAndAssertStopped(
			PlaceEnrichmentOutboxWorker worker,
			ScheduledExecutorService scheduler) throws Exception {
		worker.close();
		assertThat(scheduler.awaitTermination(2, TimeUnit.SECONDS)).isTrue();
	}

	private static void await(BooleanSupplier condition) throws Exception {
		long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
		while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
			Thread.sleep(5);
		}
		assertThat(condition.getAsBoolean()).isTrue();
	}

	private static RelayResult empty() {
		return new RelayResult(0, 0, 0, 0);
	}

	private static ScheduledExecutorService manualScheduler(
			ArrayDeque<Runnable> pendingTasks) throws Exception {
		ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
		ScheduledFuture<?> scheduled = mock(ScheduledFuture.class);
		doAnswer(invocation -> {
			pendingTasks.addLast(invocation.getArgument(0));
			return null;
		}).when(scheduler).execute(any(Runnable.class));
		doAnswer(invocation -> {
			pendingTasks.addLast(invocation.getArgument(0));
			return scheduled;
		}).when(scheduler).schedule(
				any(Runnable.class), anyLong(), any(TimeUnit.class));
		when(scheduler.awaitTermination(anyLong(), any(TimeUnit.class))).thenReturn(true);
		return scheduler;
	}

	private static void runNext(ArrayDeque<Runnable> pendingTasks) {
		assertThat(pendingTasks).isNotEmpty();
		pendingTasks.removeFirst().run();
	}
}
