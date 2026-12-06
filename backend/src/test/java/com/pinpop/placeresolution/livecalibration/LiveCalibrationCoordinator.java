package com.pinpop.placeresolution.livecalibration;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesUseCase;

/** Exact one-request-at-a-time 3x5 scheduler with cooperative and absolute watchdogs. */
final class LiveCalibrationCoordinator {

	static final Timing APPROVED_TIMING = new Timing(
			Duration.ofSeconds(120),
			Duration.ofSeconds(125),
			Duration.ofSeconds(150),
			Duration.ofMinutes(39).plusSeconds(35),
			Duration.ofMinutes(40),
			Duration.ofMillis(100),
			Duration.ofSeconds(5));

	@FunctionalInterface
	interface HardStop {

		void exit22();
	}

	@FunctionalInterface
	interface Sleeper {

		void sleep(Duration duration) throws InterruptedException;
	}

	interface WatchdogSchedulerFactory {

		ScheduledThreadPoolExecutor createAttemptCooperativeScheduler();

		ScheduledThreadPoolExecutor createAttemptAbsoluteScheduler();

		ScheduledThreadPoolExecutor createProcessCooperativeScheduler();

		ScheduledThreadPoolExecutor createProcessAbsoluteScheduler();
	}

	static final class DefaultWatchdogSchedulerFactory implements WatchdogSchedulerFactory {

		@Override
		public ScheduledThreadPoolExecutor createAttemptCooperativeScheduler() {
			return scheduler("pinpop-live-calibration-watchdog");
		}

		@Override
		public ScheduledThreadPoolExecutor createAttemptAbsoluteScheduler() {
			return scheduler("pinpop-live-calibration-hard-stop");
		}

		@Override
		public ScheduledThreadPoolExecutor createProcessCooperativeScheduler() {
			return scheduler("pinpop-live-calibration-process-watchdog");
		}

		@Override
		public ScheduledThreadPoolExecutor createProcessAbsoluteScheduler() {
			return scheduler("pinpop-live-calibration-process-hard-stop");
		}
	}

	private static final WatchdogSchedulerFactory DEFAULT_WATCHDOG_SCHEDULER_FACTORY =
			new DefaultWatchdogSchedulerFactory();

	record Timing(
			Duration requestBudget,
			Duration attemptTrigger,
			Duration attemptHardBound,
			Duration processTrigger,
			Duration processHardBound,
			Duration killPoll,
			Duration cooldown) {

		Timing {
			if (requestBudget.isZero() || requestBudget.isNegative()
					|| attemptTrigger.compareTo(requestBudget) <= 0
					|| attemptHardBound.compareTo(attemptTrigger) <= 0
					|| processTrigger.isZero() || processTrigger.isNegative()
					|| processHardBound.compareTo(processTrigger) <= 0
					|| killPoll.isZero() || killPoll.isNegative()
					|| cooldown.isNegative()) {
				throw new IllegalArgumentException("invalid live calibration timing profile");
			}
		}
	}

	static final class ProcessWatchdog implements AutoCloseable {

		private final AtomicReference<LiveCalibrationReport.Reason> reason =
				new AtomicReference<>();
		private final AtomicBoolean hardStopped = new AtomicBoolean();
		private final LiveCalibrationRunState state;
		private final ScheduledThreadPoolExecutor cooperative;
		private final ScheduledThreadPoolExecutor absolute;
		private final ScheduledFuture<?> cooperativeTrigger;
		private boolean cooperativeSettled;

		private ProcessWatchdog(
				LiveCalibrationRunState state,
				HardStop hardStop,
				Timing timing,
				WatchdogSchedulerFactory watchdogSchedulerFactory) {
			Objects.requireNonNull(state, "state");
			Objects.requireNonNull(hardStop, "hardStop");
			Objects.requireNonNull(timing, "timing");
			Objects.requireNonNull(watchdogSchedulerFactory, "watchdogSchedulerFactory");
			this.state = state;
			this.cooperative = Objects.requireNonNull(
					watchdogSchedulerFactory.createProcessCooperativeScheduler(),
					"process cooperative scheduler");
			this.absolute = Objects.requireNonNull(
					watchdogSchedulerFactory.createProcessAbsoluteScheduler(),
					"process absolute scheduler");
			long startedNanos = System.nanoTime();
			long triggerNanos = Math.addExact(
					startedNanos, timing.processTrigger.toNanos());
			long hardBoundNanos = Math.addExact(
					startedNanos, timing.processHardBound.toNanos());
			this.cooperativeTrigger = this.cooperative.schedule(() -> signal(
					state, this.reason,
					LiveCalibrationReport.Reason.PROCESS_WATCHDOG_EXCEEDED),
					remainingNanos(triggerNanos), TimeUnit.NANOSECONDS);
			this.absolute.schedule(() -> {
				this.hardStopped.set(true);
				hardStop.exit22();
			}, remainingNanos(hardBoundNanos), TimeUnit.NANOSECONDS);
		}

		LiveCalibrationReport.Reason reason() {
			return this.reason.get();
		}

		boolean hardStopped() {
			return this.hardStopped.get();
		}

		synchronized void settleCooperative() {
			if (this.cooperativeSettled) {
				return;
			}
			settle(this.cooperativeTrigger);
			this.cooperative.shutdownNow();
			awaitTermination(this.cooperative, this.hardStopped::get);
			this.cooperativeSettled = true;
			LiveCalibrationReport.Reason settledReason = this.reason.get();
			if (settledReason != null) {
				this.state.signalStop(settledReason);
			}
		}

		@Override
		public void close() {
			settleCooperative();
			this.absolute.shutdownNow();
			awaitTermination(this.absolute, this.hardStopped::get);
			if (this.hardStopped.get()) {
				throw new IllegalStateException("process hard stop returned");
			}
		}

	}

	private final Sleeper sleeper;
	private final HardStop hardStop;
	private final Timing timing;
	private final WatchdogSchedulerFactory watchdogSchedulerFactory;

	LiveCalibrationCoordinator() {
		this(duration -> Thread.sleep(duration), () -> Runtime.getRuntime().halt(22),
				APPROVED_TIMING);
	}

	LiveCalibrationCoordinator(Sleeper sleeper, HardStop hardStop) {
		this(sleeper, hardStop, APPROVED_TIMING);
	}

	LiveCalibrationCoordinator(Sleeper sleeper, HardStop hardStop, Timing timing) {
		this(sleeper, hardStop, timing, DEFAULT_WATCHDOG_SCHEDULER_FACTORY);
	}

	LiveCalibrationCoordinator(
			Sleeper sleeper,
			HardStop hardStop,
			Timing timing,
			WatchdogSchedulerFactory watchdogSchedulerFactory) {
		this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
		this.hardStop = Objects.requireNonNull(hardStop, "hardStop");
		this.timing = Objects.requireNonNull(timing, "timing");
		this.watchdogSchedulerFactory = Objects.requireNonNull(
				watchdogSchedulerFactory, "watchdogSchedulerFactory");
	}

	LiveCalibrationReport.Report run(
			LiveCalibrationProtocol.Manifest manifest,
			LiveCalibrationRunState state,
			ResolvePlaceCandidatesUseCase resolver) {
		try (ProcessWatchdog processWatchdog = processWatchdog(state)) {
			return run(manifest, state, resolver, processWatchdog);
		}
	}

	ProcessWatchdog processWatchdog(LiveCalibrationRunState state) {
		return new ProcessWatchdog(
				state, this.hardStop, this.timing, this.watchdogSchedulerFactory);
	}

	LiveCalibrationReport.Report run(
			LiveCalibrationProtocol.Manifest manifest,
			LiveCalibrationRunState state,
			ResolvePlaceCandidatesUseCase resolver,
			ProcessWatchdog processWatchdog) {
		runAttempts(manifest, state, resolver, processWatchdog);
		processWatchdog.settleCooperative();
		return state.finishRun();
	}

	void runAttempts(
			LiveCalibrationProtocol.Manifest manifest,
			LiveCalibrationRunState state,
			ResolvePlaceCandidatesUseCase resolver,
			ProcessWatchdog processWatchdog) {
		Objects.requireNonNull(manifest, "manifest");
		Objects.requireNonNull(state, "state");
		Objects.requireNonNull(resolver, "resolver");
		Objects.requireNonNull(processWatchdog, "processWatchdog");
		AtomicReference<LiveCalibrationReport.Reason> cooperativeStop = new AtomicReference<>();
		ScheduledThreadPoolExecutor cooperativeWatchdog = Objects.requireNonNull(
				this.watchdogSchedulerFactory.createAttemptCooperativeScheduler(),
				"attempt cooperative scheduler");
		ScheduledThreadPoolExecutor absoluteWatchdog = Objects.requireNonNull(
				this.watchdogSchedulerFactory.createAttemptAbsoluteScheduler(),
				"attempt absolute scheduler");
		try (ExecutorService attemptExecutor = Executors.newThreadPerTaskExecutor(
						Thread.ofVirtual().name("pinpop-live-calibration-request-", 0).factory())) {
			cooperativeWatchdog.scheduleAtFixedRate(
					() -> pollKillSwitch(state, cooperativeStop),
					0, this.timing.killPoll.toMillis(), TimeUnit.MILLISECONDS);

			int ordinal = 0;
			outer:
			for (int round = 1; round <= LiveCalibrationProtocol.ROUND_COUNT; round++) {
				for (LiveCalibrationProtocol.ManifestCase manifestCase : manifest.cases()) {
					if (cooperativeStop.get() != null || processWatchdog.reason() != null
							|| processWatchdog.hardStopped()) {
						break outer;
					}
					ordinal++;
					int attemptOrdinal = ordinal;
					AtomicReference<LiveCalibrationReport.Reason> attemptStop =
							new AtomicReference<>();
					AtomicBoolean attemptHardStopped = new AtomicBoolean();
					long attemptStartedNanos = System.nanoTime();
					long attemptTriggerNanos = Math.addExact(
							attemptStartedNanos, this.timing.attemptTrigger.toNanos());
					long attemptHardBoundNanos = Math.addExact(
							attemptStartedNanos, this.timing.attemptHardBound.toNanos());
					ScheduledFuture<?> attemptWatchdog = cooperativeWatchdog.schedule(() -> {
						attemptStop.compareAndSet(
								null, LiveCalibrationReport.Reason.OUTER_WATCHDOG_EXCEEDED);
						signal(state, cooperativeStop,
								LiveCalibrationReport.Reason.OUTER_WATCHDOG_EXCEEDED);
						}, remainingNanos(attemptTriggerNanos), TimeUnit.NANOSECONDS);
					ScheduledFuture<?> attemptHardWatchdog = absoluteWatchdog.schedule(
							() -> fireHardStop(attemptHardStopped),
							remainingNanos(attemptHardBoundNanos), TimeUnit.NANOSECONDS);
					Future<ResolvePlaceCandidatesResult> future = null;
					try {
						state.beginAttempt(manifestCase.caseId(), round, attemptOrdinal);
						LiveCalibrationReport.Reason beforeDispatch = first(
								attemptStop.get(), first(
										cooperativeStop.get(), processWatchdog.reason()));
						if (attemptHardStopped.get() || processWatchdog.hardStopped()) {
							throw new IllegalStateException("hard stop returned");
						}
						if (beforeDispatch != null) {
							settle(attemptWatchdog);
							state.finish(null, beforeDispatch);
							break outer;
						}
						future = attemptExecutor.submit(() -> {
							ResolvePlaceCandidatesCommand command = new ResolvePlaceCandidatesCommand(
									"live-calibration-%02d".formatted(attemptOrdinal),
									manifestCase.url(),
									() -> state.cancellationSignal().get(),
									this.timing.requestBudget);
							state.beforeResolution();
							try {
								if (attemptStop.get() != null || cooperativeStop.get() != null
										|| processWatchdog.reason() != null
										|| state.cancellationSignal().get()) {
									return null;
								}
								return resolver.resolve(command);
							}
							finally {
								state.afterResolution();
							}
						});
						ResolvePlaceCandidatesResult result = null;
						LiveCalibrationReport.Reason forced = null;
						try {
							result = future.get(
									remainingNanos(attemptHardBoundNanos), TimeUnit.NANOSECONDS);
							forced = first(attemptStop.get(), first(
									cooperativeStop.get(), processWatchdog.reason()));
						}
						catch (TimeoutException exception) {
							future.cancel(true);
							fireHardStop(attemptHardStopped);
							throw new IllegalStateException("hard stop returned");
						}
						catch (InterruptedException exception) {
							Thread.currentThread().interrupt();
							forced = LiveCalibrationReport.Reason.CANCELLED;
							state.signalStop(forced);
						}
						catch (ExecutionException exception) {
							forced = reason(exception.getCause());
							state.signalStop(forced);
						}
						settle(attemptWatchdog);
						LiveCalibrationReport.Reason settledWatchdog = first(
								attemptStop.get(), first(
										cooperativeStop.get(), processWatchdog.reason()));
						if (settledWatchdog != null) {
							forced = settledWatchdog;
						}
						if (attemptHardStopped.get() || processWatchdog.hardStopped()) {
							throw new IllegalStateException("hard stop returned");
						}
						state.finish(result, forced);
						if (attemptHardStopped.get() || processWatchdog.hardStopped()) {
							throw new IllegalStateException("hard stop returned");
						}
					}
					finally {
						settle(attemptWatchdog);
						attemptHardWatchdog.cancel(false);
					}
					if (!state.lastAttemptEligible()) {
						break outer;
					}
					if (ordinal < LiveCalibrationProtocol.REQUEST_COUNT) {
						try {
								this.sleeper.sleep(this.timing.cooldown);
						}
						catch (InterruptedException exception) {
							Thread.currentThread().interrupt();
							state.signalStop(LiveCalibrationReport.Reason.CANCELLED);
							break outer;
						}
					}
				}
			}
		}
		finally {
			cooperativeWatchdog.shutdownNow();
			absoluteWatchdog.shutdownNow();
			awaitTermination(cooperativeWatchdog, processWatchdog::hardStopped);
			awaitTermination(absoluteWatchdog, processWatchdog::hardStopped);
		}
	}

	private static void settle(ScheduledFuture<?> future) {
		if (future.cancel(false)) {
			return;
		}
		try {
			future.get();
		}
		catch (CancellationException ignored) {
			// A previous settlement already cancelled the exact task.
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("watchdog settlement interrupted", exception);
		}
		catch (ExecutionException exception) {
			throw new IllegalStateException("watchdog task failed", exception.getCause());
		}
	}

	private static ScheduledThreadPoolExecutor scheduler(String name) {
		ScheduledThreadPoolExecutor result = new ScheduledThreadPoolExecutor(
				1, Thread.ofPlatform().daemon(true).name(name).factory());
		result.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
		result.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
		return result;
	}

	private static void awaitTermination(
			ScheduledThreadPoolExecutor scheduler,
			BooleanSupplier hardStopped) {
		try {
			while (!scheduler.awaitTermination(1, TimeUnit.SECONDS)) {
				if (hardStopped.getAsBoolean()) {
					throw new IllegalStateException("hard stop returned");
				}
			}
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("watchdog shutdown interrupted", exception);
		}
	}

	private void fireHardStop(AtomicBoolean stopped) {
		if (stopped.compareAndSet(false, true)) {
			this.hardStop.exit22();
		}
	}

	private static long remainingNanos(long deadlineNanos) {
		return Math.max(0L, deadlineNanos - System.nanoTime());
	}

	private static void pollKillSwitch(
			LiveCalibrationRunState state,
			AtomicReference<LiveCalibrationReport.Reason> stop) {
		try {
			if (state.killSwitchTriggered()) {
				signal(state, stop, LiveCalibrationReport.Reason.OPERATOR_KILL_SWITCH);
			}
		}
		catch (RuntimeException exception) {
			signal(state, stop, LiveCalibrationReport.Reason.REPORT_INTEGRITY_FAILED);
		}
	}

	private static void signal(
			LiveCalibrationRunState state,
			AtomicReference<LiveCalibrationReport.Reason> stop,
			LiveCalibrationReport.Reason reason) {
		stop.compareAndSet(null, reason);
		state.signalStop(reason);
	}

	private static LiveCalibrationReport.Reason first(
			LiveCalibrationReport.Reason attempt,
			LiveCalibrationReport.Reason process) {
		return attempt != null ? attempt : process;
	}

	private static LiveCalibrationReport.Reason reason(Throwable failure) {
		return failure instanceof LiveCalibrationRunState.StateFailure stateFailure
				? stateFailure.reason()
				: LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID;
	}
}
