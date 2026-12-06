package com.pinpop.auth.bootstrap.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import com.pinpop.auth.application.port.in.maintenance.RekeyAuthPiiUseCase;
import com.pinpop.auth.application.port.in.maintenance.RunAuthMaintenanceUseCase.MaintenanceResult;
import com.pinpop.auth.bootstrap.account.AuthUnlinkTopologyReadiness;
import com.pinpop.auth.bootstrap.account.AuthWorkerAccountBootstrapConfiguration.AuthOperationsTaskScheduler;
import com.pinpop.auth.infrastructure.observability.AuthOperationsSnapshot;
import com.pinpop.auth.worker.account.AuthOperationsInitialSweepReadiness;
import com.pinpop.auth.worker.account.AuthOperationsWorker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.SchedulingAwareRunnable;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.config.FixedRateTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.scheduling.support.ScheduledMethodRunnable;

class AuthOperationsRuntimeReadinessTest {

	private static final String PREFIX = AuthOperationsWorker.class.getName() + ".";

	@Test
	void missingTriggerExecutorAndInitialSweepAreBlocked() {
		AuthOperationsRuntimeReadiness readiness = new AuthOperationsRuntimeReadiness(
				readyOperations(), null, null, null, List.of());

		assertThat(readiness.triggerStatus()).isEqualTo(AuthOperationsRuntimeReadiness.Status.BLOCKED);
		assertThat(readiness.executorStatus()).isEqualTo(AuthOperationsRuntimeReadiness.Status.BLOCKED);
		assertThat(readiness.initialSweepStatus()).isEqualTo(AuthOperationsRuntimeReadiness.Status.BLOCKED);
		assertThat(readiness.status()).isEqualTo(AuthOperationsRuntimeReadiness.Status.BLOCKED);
	}

	@Test
	void actualSpringWrappersAndCompletedSweepsMakeTheRuntimeReady() {
		try (WorkerContext fixture = new WorkerContext(null, false)) {
			fixture.awaitReservations();
			assertThat(fixture.tasks()).extracting(Object::toString).containsExactlyInAnyOrder(
					PREFIX + "maintain", PREFIX + "rekeyIdentities", PREFIX + "rekeyProfiles",
					PREFIX + "retryWithdrawals");
			assertThat(fixture.tasks()).allSatisfy(task ->
					assertThat(task.getTask().getRunnable()).isNotInstanceOf(ScheduledMethodRunnable.class));
			assertThat(fixture.runtime().status()).isEqualTo(AuthOperationsRuntimeReadiness.Status.READY);
		}
	}

	@Test
	void eachMissingTriggerIsBlockedAndForeignOrUnlistedTasksCannotSubstitute() throws Exception {
		try (WorkerContext fixture = new WorkerContext(null, false)) {
			fixture.awaitReservations();
			ScheduledTask foreign = fixture.extra(new ScheduledMethodRunnable(
					new ForeignWorker(), ForeignWorker.class.getMethod("maintain")));
			ScheduledTask unlisted = fixture.extra(describedTask(PREFIX + "unlisted", () -> { }));
			Set<ScheduledTask> augmented = new HashSet<>(fixture.tasks());
			augmented.add(foreign);
			augmented.add(unlisted);
			assertThat(fixture.runtime(augmented).triggerStatus())
					.isEqualTo(AuthOperationsRuntimeReadiness.Status.READY);
			for (ScheduledTask missing : fixture.tasks()) {
				Set<ScheduledTask> incomplete = new HashSet<>(augmented);
				incomplete.remove(missing);
				assertThat(fixture.runtime(incomplete).triggerStatus()).as("missing %s", missing)
						.isEqualTo(AuthOperationsRuntimeReadiness.Status.BLOCKED);
			}
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "maintain", "rekeyIdentities" })
	void observerRecognizesRunningTaskAndItsNextReservation(String method) throws Exception {
		try (WorkerContext fixture = new WorkerContext(method, false)) {
			fixture.awaitExecuting(method);
			assertThat(fixture.task(method).nextExecution()).isNull();
			for (int sample = 0; sample < 20; sample++) {
				assertThat(fixture.observe(() -> fixture.runtime().triggerStatus()))
						.isEqualTo(AuthOperationsRuntimeReadiness.Status.READY);
			}
			Set<ScheduledTask> missingRunningTask = new HashSet<>(fixture.tasks());
			missingRunningTask.remove(fixture.task(method));
			assertThat(fixture.runtime(missingRunningTask).triggerStatus())
					.isEqualTo(AuthOperationsRuntimeReadiness.Status.BLOCKED);
			fixture.release.countDown();
			fixture.awaitReservations();
			assertThat(fixture.scheduler.isExecuting(PREFIX + method)).isFalse();
			assertThat(fixture.observe(() -> fixture.runtime().status()))
					.isEqualTo(AuthOperationsRuntimeReadiness.Status.READY);
		}
	}

	@Test
	void waitingCancellationBlocksTheTriggerSet() {
		try (WorkerContext fixture = new WorkerContext(null, false)) {
			fixture.awaitReservations();
			fixture.task("rekeyProfiles").cancel(false);
			assertThat(fixture.runtime().triggerStatus())
					.isEqualTo(AuthOperationsRuntimeReadiness.Status.BLOCKED);
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void runningCancellationBlocksAfterNormalOrExceptionalExit(boolean fail) throws Exception {
		try (WorkerContext fixture = new WorkerContext("rekeyIdentities", fail)) {
			fixture.awaitExecuting("rekeyIdentities");
			fixture.task("rekeyIdentities").cancel(false);
			assertThat(fixture.observe(() -> fixture.runtime().triggerStatus()))
					.isEqualTo(AuthOperationsRuntimeReadiness.Status.READY);
			fixture.release.countDown();
			await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
				assertThat(fixture.observe(() -> fixture.runtime().triggerStatus()))
						.isEqualTo(AuthOperationsRuntimeReadiness.Status.BLOCKED);
				assertThat(fixture.scheduler.isExecuting(PREFIX + "rekeyIdentities")).isFalse();
			});
			assertThat(fixture.task("rekeyIdentities").nextExecution()).isNull();
			if (fail) {
				await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
						assertThat(fixture.failure.get()).isInstanceOf(IllegalStateException.class));
			}
		}
	}

	@Test
	void exceptionalExitClearsRunningStateAndKeepsSpringPeriodicErrorHandling() {
		try (WorkerContext fixture = new WorkerContext("rekeyIdentities", true)) {
			fixture.awaitExecuting("rekeyIdentities");
			fixture.release.countDown();
			fixture.awaitReservations();
			assertThat(fixture.failure.get()).isInstanceOf(IllegalStateException.class);
			assertThat(fixture.scheduler.isExecuting(PREFIX + "rekeyIdentities")).isFalse();
			assertThat(fixture.runtime().triggerStatus()).isEqualTo(AuthOperationsRuntimeReadiness.Status.READY);
			assertThat(fixture.runtime().initialSweepStatus()).isEqualTo(AuthOperationsRuntimeReadiness.Status.BLOCKED);
		}
	}

	@Test
	void stoppedExecutorBlocksOtherwiseCompleteRuntime() {
		try (WorkerContext fixture = new WorkerContext(null, false)) {
			fixture.awaitReservations();
			fixture.scheduler.stop();
			assertThat(fixture.runtime().triggerStatus()).isEqualTo(AuthOperationsRuntimeReadiness.Status.READY);
			assertThat(fixture.runtime().executorStatus()).isEqualTo(AuthOperationsRuntimeReadiness.Status.BLOCKED);
			assertThat(fixture.runtime().status()).isEqualTo(AuthOperationsRuntimeReadiness.Status.BLOCKED);
		}
	}

	@Test
	void triggerReadinessDoesNotBypassInitialSweepOperationsOrUnlinkFailure() {
		try (WorkerContext fixture = new WorkerContext(null, false)) {
			fixture.awaitReservations();
			AuthUnlinkTopologyReadiness unlink = mock(AuthUnlinkTopologyReadiness.class);
			when(unlink.status()).thenReturn(AuthUnlinkTopologyReadiness.Status.READY);
			AuthOperationsHealthIndicator health = new AuthOperationsHealthIndicator(
					fixture.operations, fixture.runtime(), unlink);
			assertThat(health.health().getStatus()).isEqualTo(Status.UP);
			when(unlink.status()).thenReturn(AuthUnlinkTopologyReadiness.Status.NOT_READY);
			assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);
			when(unlink.status()).thenReturn(AuthUnlinkTopologyReadiness.Status.READY);
			fixture.operations.maintenanceStarted();
			assertThat(fixture.runtime().triggerStatus()).isEqualTo(AuthOperationsRuntimeReadiness.Status.READY);
			assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);
			AuthOperationsRuntimeReadiness incompleteSweep = new AuthOperationsRuntimeReadiness(
					readyOperations(), new AuthOperationsInitialSweepReadiness(), fixture.worker,
					fixture.scheduler, List.of(() -> fixture.tasks()));
			assertThat(incompleteSweep.triggerStatus()).isEqualTo(AuthOperationsRuntimeReadiness.Status.READY);
			assertThat(incompleteSweep.status()).isEqualTo(AuthOperationsRuntimeReadiness.Status.BLOCKED);
		}
	}

	@ParameterizedTest
	@ValueSource(ints = { 0, 1, 2, 3 })
	void everyPeriodicOverloadTracksExecutionAndPreservesTheNativeFuture(int overload) {
		AuthOperationsTaskScheduler scheduler = new AuthOperationsTaskScheduler();
		scheduler.setRemoveOnCancelPolicy(true);
		scheduler.initialize();
		CountDownLatch release = new CountDownLatch(1);
		try {
			Runnable task = describedTask(PREFIX + "maintain", () -> hold(release));
			Duration interval = Duration.ofSeconds(30);
			Instant start = Instant.now().plusMillis(100);
			ScheduledFuture<?> future = switch (overload) {
				case 0 -> scheduler.scheduleAtFixedRate(task, interval);
				case 1 -> scheduler.scheduleAtFixedRate(task, start, interval);
				case 2 -> scheduler.scheduleWithFixedDelay(task, interval);
				default -> scheduler.scheduleWithFixedDelay(task, start, interval);
			};
			await().atMost(Duration.ofSeconds(5)).until(() -> scheduler.isExecuting(PREFIX + "maintain"));
			release.countDown();
			await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
				assertThat(scheduler.isExecuting(PREFIX + "maintain")).isFalse();
				assertThat(future.getDelay(TimeUnit.SECONDS)).isPositive();
				assertThat(scheduler.getScheduledThreadPoolExecutor().getQueue().contains(future)).isTrue();
			});
			assertThat(future.cancel(false)).isTrue();
			assertThat(future.isCancelled()).isTrue();
			assertThat(scheduler.getScheduledThreadPoolExecutor().getQueue().contains(future)).isFalse();
		}
		finally {
			release.countDown();
			scheduler.shutdown();
		}
	}

	private static SchedulingAwareRunnable describedTask(String description, Runnable action) {
		return new SchedulingAwareRunnable() {
			@Override
			public void run() { action.run(); }
			@Override
			public String getQualifier() { return AuthOperationsWorker.SCHEDULER; }
			@Override
			public String toString() { return description; }
		};
	}

	private static void hold(CountDownLatch release) {
		try {
			if (!release.await(10, TimeUnit.SECONDS)) {
				throw new IllegalStateException("synthetic execution gate timed out");
			}
		}
		catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("synthetic execution interrupted", interrupted);
		}
	}

	private static AuthOperationsState readyOperations() {
		AuthOperationsState state = new AuthOperationsState(
				() -> AuthOperationsSnapshot.EMPTY, Clock.systemUTC());
		state.maintenanceCompleted(new MaintenanceResult(0, 0, 0, 0, 0, 0, 0), 100);
		state.identityRekeyCompleted(false);
		state.profileRekeyCompleted(false);
		state.withdrawalCompleted(false);
		return state;
	}

	@TestConfiguration(proxyBeanMethods = false)
	@EnableScheduling
	static class SchedulingConfiguration { }

	static class ForeignWorker {
		public void maintain() { }
	}

	private static final class WorkerContext implements AutoCloseable {

		private final CountDownLatch release = new CountDownLatch(1);
		private final AtomicReference<Throwable> failure = new AtomicReference<>();
		private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
		private final ExecutorService observer = Executors.newSingleThreadExecutor();
		private final ScheduledTaskRegistrar extras = new ScheduledTaskRegistrar();
		private final AuthOperationsTaskScheduler scheduler = new AuthOperationsTaskScheduler();
		private final AuthOperationsInitialSweepReadiness initial = new AuthOperationsInitialSweepReadiness();
		private final AuthOperationsState operations = readyOperations();
		private final AuthOperationsWorker worker;

		WorkerContext(String blockedMethod, boolean fail) {
			this.scheduler.setPoolSize(4);
			this.scheduler.setErrorHandler(this.failure::set);
			this.worker = new AuthOperationsWorker(limit -> {
				gate("maintain", blockedMethod, fail);
				return new MaintenanceResult(0, 0, 0, 0, 0, 0, 0);
			}, new RekeyAuthPiiUseCase() {
				@Override
				public boolean rekeyOneIdentity() {
					gate("rekeyIdentities", blockedMethod, fail);
					return false;
				}
				@Override
				public boolean rekeyOneProfile() { return false; }
			}, budget -> false, this.initial);
			this.context.register(SchedulingConfiguration.class);
			this.context.registerBean(AuthOperationsWorker.SCHEDULER,
					AuthOperationsTaskScheduler.class, () -> this.scheduler);
			this.context.registerBean(AuthOperationsWorker.class, () -> this.worker);
			this.context.refresh();
			this.extras.setTaskScheduler(this.scheduler);
		}

		private void gate(String method, String blockedMethod, boolean fail) {
			if (method.equals(blockedMethod)) {
				hold(this.release);
				if (fail) { throw new IllegalStateException("synthetic operation failure"); }
			}
		}

		Set<ScheduledTask> tasks() {
			return this.context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks();
		}

		ScheduledTask task(String method) {
			return tasks().stream().filter(task -> task.toString().equals(PREFIX + method))
					.findFirst().orElseThrow();
		}

		ScheduledTask extra(Runnable runnable) {
			return this.extras.scheduleFixedRateTask(new FixedRateTask(runnable,
					Duration.ofHours(1), Duration.ofHours(1)));
		}

		AuthOperationsRuntimeReadiness runtime() { return runtime(tasks()); }

		AuthOperationsRuntimeReadiness runtime(Set<ScheduledTask> tasks) {
			ScheduledTaskHolder holder = () -> Set.copyOf(tasks);
			return new AuthOperationsRuntimeReadiness(this.operations, this.initial,
					this.worker, this.scheduler, List.of(holder));
		}

		<T> T observe(Supplier<T> observation) throws Exception {
			return this.observer.submit(observation::get).get(5, TimeUnit.SECONDS);
		}

		void awaitExecuting(String method) {
			// The latch only releases the task. Visibility is supplied by the production atomic slot.
			await().atMost(Duration.ofSeconds(5)).until(() -> this.scheduler.isExecuting(PREFIX + method));
			await().atMost(Duration.ofSeconds(5)).until(() -> tasks().stream().allMatch(task ->
					task.nextExecution() != null || this.scheduler.isExecuting(task.toString())));
		}

		void awaitReservations() {
			await().atMost(Duration.ofSeconds(5)).until(() -> tasks().size() == 4
					&& tasks().stream().allMatch(task -> task.nextExecution() != null));
		}

		@Override
		public void close() {
			this.release.countDown();
			this.extras.destroy();
			this.context.close();
			this.observer.shutdownNow();
		}
	}
}
