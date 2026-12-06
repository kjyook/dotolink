package com.pinpop.placeresolution.application.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookup;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupCommand;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupContract;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.DispatcherWorkerLease;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;

public final class KakaoLookupDispatcher implements AutoCloseable {

	public static final int WORKER_COUNT = 4;
	public static final int INTENT_CAPACITY = 80;
	public static final int REQUEST_LANE_CAPACITY = 2;
	private static final int PROCESS_LANE_CAPACITY = 16;
	private static final Duration CLOSE_BOUND = Duration.ofSeconds(5);

	private final PlaceLookup placeLookup;
	private final ProviderConcurrencyCoordinator concurrency;
	private final TaskLifecycleObserver taskObserver;
	private final LongSupplier nanoTime;
	private final ArrayBlockingQueue<CallIntent> intents =
			new ArrayBlockingQueue<>(INTENT_CAPACITY, true);
	private final ReentrantLock dequeueLock = new ReentrantLock(true);
	private final ReentrantLock lifecycleLock = new ReentrantLock();
	private final Object laneMonitor = new Object();
	private final Map<AdmissionLease, RequestState> requestStates = new IdentityHashMap<>();
	private final List<WorkerSlot> workers = new ArrayList<>(WORKER_COUNT);
	private final AtomicInteger logicalLanes = new AtomicInteger();
	private final AtomicInteger activeCalls = new AtomicInteger();
	private final AtomicBoolean closed = new AtomicBoolean();
	private volatile boolean closeComplete;
    private final com.pinpop.opsobservability.application.port.in.RuntimeTelemetry traces;

	public KakaoLookupDispatcher(
			PlaceLookup placeLookup,
			ProviderConcurrencyCoordinator concurrency) {
		this(placeLookup, concurrency, System::nanoTime, TaskLifecycleObserver.noOp());
	}

	public KakaoLookupDispatcher(
			PlaceLookup placeLookup,
			ProviderConcurrencyCoordinator concurrency,
			LongSupplier nanoTime) {
		this(placeLookup, concurrency, nanoTime, TaskLifecycleObserver.noOp());
	}

	public KakaoLookupDispatcher(
			PlaceLookup placeLookup,
			ProviderConcurrencyCoordinator concurrency,
			LongSupplier nanoTime,
			TaskLifecycleObserver taskObserver) {
        this(placeLookup,concurrency,nanoTime,taskObserver,com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.none());
    }
    public KakaoLookupDispatcher(PlaceLookup lookup, ProviderConcurrencyCoordinator concurrency,
            com.pinpop.opsobservability.application.port.in.RuntimeTelemetry traces) {
        this(lookup,concurrency,System::nanoTime,TaskLifecycleObserver.noOp(),traces);
    }
    private KakaoLookupDispatcher(PlaceLookup placeLookup, ProviderConcurrencyCoordinator concurrency,
            LongSupplier nanoTime, TaskLifecycleObserver taskObserver,
            com.pinpop.opsobservability.application.port.in.RuntimeTelemetry traces) {
        this.traces = Objects.requireNonNull(traces);
		this.placeLookup = Objects.requireNonNull(placeLookup, "placeLookup");
		this.concurrency = Objects.requireNonNull(concurrency, "concurrency");
		this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
		this.taskObserver = Objects.requireNonNull(taskObserver, "taskObserver");
		for (int index = 0; index < WORKER_COUNT; index++) {
			DispatcherWorkerLease workerLease = this.concurrency.registerDispatcherWorker();
			WorkerSlot slot = new WorkerSlot(workerLease);
			Thread worker = Thread.ofVirtual()
					.name("pinpop-kakao-dispatcher-" + index)
					.unstarted(() -> workerLoop(slot));
			slot.thread = worker;
			this.workers.add(slot);
		}
		this.workers.forEach(slot -> slot.thread.start());
	}

	public LookupHandle submit(
			AdmissionLease admission,
			int resultOrdinal,
			PlaceLookupCommand command,
			long deadlineNanos,
			com.pinpop.providerconcurrency.application.port.in.CancellationSignal cancellation) {
		Objects.requireNonNull(admission, "admission");
		Objects.requireNonNull(command, "command");
		Objects.requireNonNull(cancellation, "cancellation");
		CompletionHandoff handoff;
		CallIntent intent;
		this.lifecycleLock.lock();
		try {
			if (resultOrdinal < 1 || !admission.isActive() || this.closed.get()) {
				throw new IllegalStateException("dispatcher cannot accept the lookup intent");
			}
			long decisionDeadline = Math.min(deadlineNanos, admission.deadlineNanos());
			long dispatchCutoff = saturatedSubtract(
					decisionDeadline,
					com.pinpop.placeresolution.application.port.in.PlaceResolutionContract
							.LOOKUP_DISPATCH_RESERVE.toNanos());
			if (this.nanoTime.getAsLong() >= dispatchCutoff
					|| admission.isCancellationRequested() || cancellation.isCancelled()) {
				throw new CancellationException();
			}
			acquireLane(admission, resultOrdinal);
			handoff = new CompletionHandoff(admission, command);
			intent = new CallIntent(
					resultOrdinal,
					decisionDeadline,
					dispatchCutoff,
					cancellation,
					this.nanoTime.getAsLong(),
					handoff, traces.capture());
			handoff.intent = intent;
			markPending(admission, 1);
			if (!this.intents.offer(intent)) {
				markPending(admission, -1);
				releaseLane(handoff);
				throw new IllegalStateException("bounded Kakao call-intent FIFO is full");
			}
			try {
				this.taskObserver.intentQueued(admission, resultOrdinal);
			}
			catch (Throwable failure) {
				handoff.publishFailure(failure);
			}
			try {
				recordSnapshot(admission);
			}
			catch (Throwable failure) {
				handoff.publishFailure(failure);
			}
		}
		finally {
			this.lifecycleLock.unlock();
		}
		return new LookupHandle(intent);
	}

	public void completeRequest(AdmissionLease admission) {
		Objects.requireNonNull(admission, "admission");
		this.lifecycleLock.lock();
		try {
			synchronized (this.laneMonitor) {
				RequestState state = this.requestStates.get(admission);
				if (state == null) {
					return;
				}
				if (state.activeLanes != 0) {
					throw new IllegalStateException(
							"Kakao request completed with active logical lanes");
				}
				this.requestStates.remove(admission);
			}
			recordSnapshot(admission);
		}
		finally {
			this.lifecycleLock.unlock();
		}
	}

	private void workerLoop(WorkerSlot slot) {
		try (slot.lease) {
			while (true) {
				try {
					dispatchNext(slot);
				}
				catch (InterruptedException exception) {
					if (this.closed.get()) {
						break;
					}
				}
				if (this.closed.get()) {
					break;
				}
			}
		}
	}

	private void dispatchNext(WorkerSlot slot) throws InterruptedException {
		CallIntent intent = null;
		CompletionHandoff handoff = null;
		com.pinpop.providerconcurrency.application.port.in.StageLease stageLease = null;
		AtomicBoolean dequeueHeld = new AtomicBoolean(true);
		boolean executionCounted = false;
		this.dequeueLock.lockInterruptibly();
		try {
			intent = this.intents.take();
			handoff = intent.completion();
			slot.handoff = handoff;
			CallIntent acceptedIntent = intent;
			CompletionHandoff acceptedHandoff = handoff;
			markPending(handoff.admission, -1);
			try {
				this.taskObserver.intentDequeued(handoff.admission, intent.resultOrdinal());
			}
			catch (Throwable failure) {
				handoff.publishFailure(failure);
			}
			if (handoff.hasFailure()) {
				return;
			}
			if (shouldStopBeforeDispatch(intent, handoff)) {
				recordCancellationRemoval(intent, handoff);
				handoff.cancelBeforeDispatch();
				return;
			}
			StageAdmissionResult stageResult = this.concurrency.tryAcquireStage(new StageAdmissionCommand(
					handoff.admission,
					ProviderStage.KAKAO,
					intent.dispatchCutoffNanos(),
					() -> shouldStopBeforeDispatch(acceptedIntent, acceptedHandoff),
					intent.waitStartedNanos()));
			if (stageResult instanceof StageAdmissionResult.Rejected rejected) {
				if (rejected.outcome() == AdmissionOutcome.CANCELLED
						|| rejected.outcome() == AdmissionOutcome.DEADLINE_EXCEEDED
						|| rejected.outcome() == AdmissionOutcome.SHUTTING_DOWN) {
					handoff.cancelBeforeDispatch();
				}
				else {
					handoff.publishFailure(new IllegalStateException(
							"Kakao dispatcher worker could not acquire its zero-wait permit"));
				}
				return;
			}
			stageLease = ((StageAdmissionResult.Granted) stageResult).lease();
			try {
				this.taskObserver.permitGranted(handoff.admission, intent.resultOrdinal());
			}
			catch (Throwable failure) {
				handoff.publishFailure(failure);
			}
			this.lifecycleLock.lock();
			try {
				if (handoff.hasFailure()) {
					return;
				}
				if (shouldStopBeforeDispatch(intent, handoff)) {
					completeCancellation(stageLease, cancellationOutcome(intent, handoff));
					handoff.cancelBeforeDispatch();
					return;
				}
				stageLease.bindExecutionOwner();
				handoff.worker = Thread.currentThread();
				handoff.executionActive.set(true);
				markActiveExecution(handoff.admission, 1);
				this.activeCalls.incrementAndGet();
				executionCounted = true;
				try {
					this.taskObserver.started();
				}
				catch (Throwable failure) {
					handoff.publishFailure(failure);
				}
				try {
					recordSnapshot(handoff.admission);
				}
				catch (Throwable failure) {
					handoff.publishFailure(failure);
				}
			}
			finally {
				this.lifecycleLock.unlock();
			}
			if (handoff.hasFailure()) {
				return;
			}
			long now = this.nanoTime.getAsLong();
			long callDeadline = Math.min(
					saturatedAdd(now, PlaceLookupCommand.CALL_DEADLINE.toNanos()),
					saturatedSubtract(
							intent.decisionDeadlineNanos(),
							PlaceLookupCommand.TERMINALIZATION_RESERVE.toNanos()));
			long remaining = callDeadline - now;
			if (remaining <= 0) {
				handoff.cancelBeforeDispatch();
				completeCancellation(stageLease, AdmissionOutcome.DEADLINE_EXCEEDED);
				return;
			}
			PlaceLookupCommand bounded = new PlaceLookupCommand(
					handoff.command.query(),
					Duration.ofNanos(remaining),
					() -> shouldStopBeforeDispatch(acceptedIntent, acceptedHandoff)
							|| Thread.currentThread().isInterrupted(),
					intent.decisionDeadlineNanos(),
					this.nanoTime, handoff.command.kind());
			PlaceLookupResult result;
			if (PlaceLookupContract.utf8Length(bounded.query())
					> bounded.maximumQueryBytes()) {
				result = new PlaceLookupResult.QueryRejected();
			}
			else {
				var acceptedLease = stageLease;
				try (var trace = traces.attach(intent.traceparent())) {
				result = this.placeLookup.lookup(bounded, () -> {
					this.lifecycleLock.lock();
					try {
						if (shouldStopBeforeDispatch(acceptedIntent, acceptedHandoff)) {
							throw new CancellationException();
						}
						if (acceptedHandoff.dispatched.compareAndSet(false, true)) {
							acceptedLease.recordDispatch(
									nextProviderCallOrdinal(acceptedHandoff.admission));
							try {
								this.taskObserver.dispatchCommitted(
										acceptedHandoff.admission, acceptedIntent.resultOrdinal());
							}
							catch (Throwable failure) {
								acceptedHandoff.publishFailure(failure);
							}
						}
					}
					finally {
						this.lifecycleLock.unlock();
					}
					if (dequeueHeld.compareAndSet(true, false)) {
						this.dequeueLock.unlock();
					}
				});
                }
			}
			recordTerminal(handoff, intent.resultOrdinal());
			stageLease.complete(stageOutcome(result), "PROVIDER_TERMINAL");
			handoff.publish(result);
		}
		catch (Throwable failure) {
			if (handoff != null && handoff.dispatched.get()) {
				recordTerminal(handoff, intent == null ? 0 : intent.resultOrdinal());
			}
			if (handoff != null) {
				// The provider/dispatcher failure is primary; cleanup failures are suppressed.
				handoff.publishFailure(failure);
			}
			if (stageLease != null && stageLease.isActive()) {
				try {
					if (failure instanceof CancellationException && intent != null && handoff != null) {
						completeCancellation(stageLease, cancellationOutcome(intent, handoff));
						handoff.cancelBeforeDispatch();
					}
					else {
						stageLease.complete("FAILED", "PROVIDER_TERMINAL");
					}
				}
				catch (Throwable completionFailure) {
					if (handoff != null) {
						handoff.publishFailure(completionFailure);
					}
				}
			}
		}
		finally {
			if (dequeueHeld.compareAndSet(true, false)) {
				this.dequeueLock.unlock();
			}
			if (handoff != null) {
				if (stageLease != null) {
					try {
						stageLease.close();
					}
					catch (Throwable failure) {
						handoff.publishFailure(failure);
					}
				}
				handoff.worker = null;
				this.lifecycleLock.lock();
				try {
					if (executionCounted) {
						this.activeCalls.decrementAndGet();
					}
					try {
						releaseLane(handoff);
					}
					catch (Throwable failure) {
						handoff.publishFailure(failure);
					}
				}
				finally {
					this.lifecycleLock.unlock();
				}
				if (executionCounted) {
					try {
						this.taskObserver.workerTerminal(
								handoff.admission, intent == null ? 0 : intent.resultOrdinal());
					}
					catch (Throwable failure) {
						handoff.publishFailure(failure);
					}
					try {
						this.taskObserver.terminal();
					}
					catch (Throwable failure) {
						handoff.publishFailure(failure);
					}
				}
				try {
					recordSnapshot(handoff.admission);
				}
				catch (Throwable failure) {
					handoff.publishFailure(failure);
				}
				signalCompletion(
						handoff, intent == null ? 0 : intent.resultOrdinal());
				slot.handoff = null;
			}
		}
	}

	private static String stageOutcome(PlaceLookupResult result) {
		if (result instanceof PlaceLookupResult.Delivered || result instanceof PlaceLookupResult.AddressDelivered) {
			return "SUCCEEDED";
		}
		if (result instanceof PlaceLookupResult.QueryRejected || result instanceof PlaceLookupResult.TooLarge) {
			return "FAILED";
		}
		return switch (((PlaceLookupResult.Failed) result).failure().reason()) {
			case CANCELLED, TIMED_OUT -> "TIMED_OUT";
			case RATE_LIMITED -> "RATE_LIMITED";
			default -> "FAILED";
		};
	}

	private boolean shouldStopBeforeDispatch(CallIntent intent, CompletionHandoff handoff) {
		return this.closed.get()
				|| handoff.admission.isCancellationRequested()
				|| handoff.cancelled.get()
				|| intent.cancellation().isCancelled()
				|| intent.dispatchCutoffNanos() - this.nanoTime.getAsLong() <= 0;
	}

	private AdmissionOutcome cancellationOutcome(CallIntent intent, CompletionHandoff handoff) {
		if (this.closed.get() || handoff.admission.isCancellationRequested()) {
			return AdmissionOutcome.SHUTTING_DOWN;
		}
		if (intent.dispatchCutoffNanos() - this.nanoTime.getAsLong() <= 0) {
			return AdmissionOutcome.DEADLINE_EXCEEDED;
		}
		return AdmissionOutcome.CANCELLED;
	}

	private void recordCancellationRemoval(CallIntent intent, CompletionHandoff handoff) {
		try {
			this.concurrency.recordCancellationRemoval(
					handoff.admission,
					ProviderStage.KAKAO,
					cancellationOutcome(intent, handoff),
					intent.waitStartedNanos());
		}
		catch (Throwable failure) {
			handoff.publishFailure(failure);
		}
	}

	private static void completeCancellation(
			com.pinpop.providerconcurrency.application.port.in.StageLease lease,
			AdmissionOutcome outcome) {
		lease.complete(
				switch (outcome) {
					case DEADLINE_EXCEEDED -> "TIMED_OUT";
					case SHUTTING_DOWN -> "SHUTDOWN";
					default -> "CANCELLED";
				},
				switch (outcome) {
					case DEADLINE_EXCEEDED -> "REQUEST_DEADLINE_EXCEEDED";
					case SHUTTING_DOWN -> "EXECUTOR_SHUTDOWN";
					default -> "REQUEST_CANCELLED";
				});
	}

	private void acquireLane(AdmissionLease admission, int resultOrdinal) {
		synchronized (this.laneMonitor) {
			RequestState state = this.requestStates.get(admission);
			if (state == null) {
				if (this.requestStates.size() >= 8) {
					throw new IllegalStateException("Kakao request bucket bound exceeded");
				}
				state = new RequestState();
				this.requestStates.put(admission, state);
			}
			if (state.activeLanes >= REQUEST_LANE_CAPACITY) {
				throw new IllegalStateException("request-local Kakao lane bound exceeded");
			}
			if (state.submittedCalls >= 10) {
				throw new IllegalStateException("request-local Kakao call cap exceeded");
			}
			if (resultOrdinal <= state.lastResultOrdinal || resultOrdinal > 10) {
				throw new IllegalStateException("Kakao result ordinal must be stable and bounded");
			}
			if (this.logicalLanes.get() >= PROCESS_LANE_CAPACITY) {
				throw new IllegalStateException("process Kakao lane bound exceeded");
			}
			state.activeLanes++;
			state.submittedCalls++;
			state.lastResultOrdinal = resultOrdinal;
			this.logicalLanes.incrementAndGet();
		}
	}

	private int nextProviderCallOrdinal(AdmissionLease admission) {
		synchronized (this.laneMonitor) {
			RequestState state = this.requestStates.get(admission);
			if (state == null || state.dispatchedCalls >= 10) {
				throw new IllegalStateException("Kakao provider call ordinal drift");
			}
			state.dispatchedCalls++;
			return state.dispatchedCalls;
		}
	}

	private void releaseLane(CompletionHandoff handoff) {
		this.lifecycleLock.lock();
		try {
			if (!handoff.laneReleased.compareAndSet(false, true)) {
				return;
			}
			synchronized (this.laneMonitor) {
				RequestState state = this.requestStates.get(handoff.admission);
				if (state == null || state.activeLanes <= 0) {
					throw new IllegalStateException("Kakao logical lane accounting drift");
				}
				state.activeLanes--;
				if (handoff.executionActive.compareAndSet(true, false)) {
					if (state.activeExecutions <= 0) {
						throw new IllegalStateException(
								"Kakao active execution accounting drift");
					}
					state.activeExecutions--;
				}
				this.logicalLanes.decrementAndGet();
			}
			try {
				this.taskObserver.laneReleased(
						handoff.admission, handoff.intent.resultOrdinal());
			}
			catch (Throwable failure) {
				handoff.publishFailure(failure);
			}
		}
		finally {
			this.lifecycleLock.unlock();
		}
	}

	private void markPending(AdmissionLease admission, int delta) {
		this.lifecycleLock.lock();
		try {
			synchronized (this.laneMonitor) {
				RequestState state = this.requestStates.get(admission);
				if (state == null || state.pendingIntents + delta < 0) {
					throw new IllegalStateException("Kakao pending intent accounting drift");
				}
				state.pendingIntents += delta;
			}
		}
		finally {
			this.lifecycleLock.unlock();
		}
	}

	private void markActiveExecution(AdmissionLease admission, int delta) {
		synchronized (this.laneMonitor) {
			RequestState state = this.requestStates.get(admission);
			if (state == null || state.activeExecutions + delta < 0) {
				throw new IllegalStateException("Kakao active execution accounting drift");
			}
			state.activeExecutions += delta;
		}
	}

	private void recordSnapshot(AdmissionLease admission) {
		this.lifecycleLock.lock();
		try {
			int active = this.activeCalls.get();
			this.concurrency.recordTaskSnapshot(
					ProviderRoute.PLACE_RESOLUTION,
					this.intents.size(),
					this.logicalLanes.get(),
					active,
					active,
					active);
			if (admission != null) {
				long pending;
				long lanes;
				long executions;
				synchronized (this.laneMonitor) {
					RequestState state = this.requestStates.get(admission);
					pending = state == null ? 0 : state.pendingIntents;
					lanes = state == null ? 0 : state.activeLanes;
					executions = state == null ? 0 : state.activeExecutions;
				}
				this.concurrency.recordRequestTaskSnapshot(
						admission, pending, lanes, executions);
			}
		}
		finally {
			this.lifecycleLock.unlock();
		}
	}

	private void signalCompletion(CompletionHandoff handoff, int resultOrdinal) {
		handoff.signalCompletion();
		try {
			this.taskObserver.futureTerminal(handoff.admission, resultOrdinal);
		}
		catch (Throwable ignored) {
			// The future is already terminal; observation cannot change its outcome.
		}
	}

	private void recordTerminal(CompletionHandoff handoff, int resultOrdinal) {
		this.lifecycleLock.lock();
		try {
			long terminalAt = this.nanoTime.getAsLong();
			boolean beforeCancellation = !this.closed.get()
					&& !handoff.cancelled.get()
					&& !handoff.admission.isCancellationRequested()
					&& !handoff.intent.cancellation().isCancelled();
			if (!handoff.recordTerminal(terminalAt, beforeCancellation)) {
				return;
			}
			try {
				this.taskObserver.providerTerminalRecorded(
						handoff.admission, resultOrdinal);
			}
			catch (Throwable failure) {
				handoff.publishFailure(failure);
			}
		}
		finally {
			this.lifecycleLock.unlock();
		}
	}

	@Override
	public synchronized void close() {
		this.lifecycleLock.lock();
		try {
			if (this.closeComplete) {
				return;
			}
			if (this.closed.compareAndSet(false, true)) {
				CallIntent queued;
				while ((queued = this.intents.poll()) != null) {
					CompletionHandoff handoff = queued.completion();
					try {
						markPending(handoff.admission, -1);
						recordCancellationRemoval(queued, handoff);
						handoff.cancelBeforeDispatch();
						releaseLane(handoff);
						recordSnapshot(handoff.admission);
					}
					catch (Throwable failure) {
						handoff.publishFailure(failure);
					}
					signalCompletion(handoff, queued.resultOrdinal());
				}
			}
		}
		finally {
			this.lifecycleLock.unlock();
		}
		this.lifecycleLock.lock();
		try {
			this.workers.forEach(slot -> {
				CompletionHandoff handoff = slot.handoff;
				if (handoff == null || !handoff.dispatched.get()) {
					slot.thread.interrupt();
				}
			});
		}
		finally {
			this.lifecycleLock.unlock();
		}
		long deadline = System.nanoTime() + CLOSE_BOUND.toNanos();
		for (WorkerSlot slot : this.workers) {
			long remaining = deadline - System.nanoTime();
			if (remaining <= 0) {
				break;
			}
			try {
				slot.thread.join(Duration.ofNanos(remaining));
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				break;
			}
		}
		if (this.workers.stream().anyMatch(slot -> slot.thread.isAlive())) {
			throw new IllegalStateException("Kakao dispatcher workers did not drain");
		}
		this.lifecycleLock.lock();
		try {
			synchronized (this.laneMonitor) {
				this.requestStates.entrySet().removeIf(entry -> entry.getValue().drained());
				if (!this.requestStates.isEmpty()) {
					throw new IllegalStateException("Kakao dispatcher request buckets did not drain");
				}
			}
		}
		finally {
			this.lifecycleLock.unlock();
		}
		recordSnapshot(null);
		this.closeComplete = true;
	}

	public final class LookupHandle {

		private final CallIntent intent;

		private LookupHandle(CallIntent intent) {
			this.intent = intent;
		}

		public int ordinal() {
			return this.intent.resultOrdinal();
		}

		CompletableFuture<PlaceLookupResult> completionStage() {
			return this.intent.completion().future;
		}

		public Future<PlaceLookupResult> future() {
			return this.intent.completion().future;
		}

		public boolean dispatched() {
			return this.intent.completion().dispatched.get();
		}

		public long terminalAtNanos() {
			return this.intent.completion().terminalAtNanos;
		}

		public boolean terminalBeforeCancellation() {
			return this.intent.completion().terminalBeforeCancellation;
		}

		public boolean cancel() {
			CompletionHandoff handoff = this.intent.completion();
			lifecycleLock.lock();
			try {
				if (!handoff.cancelled.compareAndSet(false, true)) {
					return false;
				}
				if (!handoff.dispatched.get() && intents.remove(this.intent)) {
					markPending(handoff.admission, -1);
					recordCancellationRemoval(this.intent, handoff);
					handoff.cancelBeforeDispatch();
					releaseLane(handoff);
					try {
						recordSnapshot(handoff.admission);
					}
					catch (Throwable failure) {
						handoff.publishFailure(failure);
					}
					signalCompletion(handoff, this.intent.resultOrdinal());
				}
				return true;
			}
			finally {
				lifecycleLock.unlock();
			}
		}
	}

	private record CallIntent(
			int resultOrdinal,
			long decisionDeadlineNanos,
			long dispatchCutoffNanos,
			com.pinpop.providerconcurrency.application.port.in.CancellationSignal cancellation,
			long waitStartedNanos,
			CompletionHandoff completion, String traceparent) {
	}

	private static final class CompletionHandoff {

		private final AdmissionLease admission;
		private final PlaceLookupCommand command;
		private final CompletableFuture<PlaceLookupResult> future = new CompletableFuture<>();
		private final AtomicBoolean cancelled = new AtomicBoolean();
		private final AtomicBoolean dispatched = new AtomicBoolean();
		private final AtomicBoolean executionActive = new AtomicBoolean();
		private final AtomicBoolean laneReleased = new AtomicBoolean();
		private final AtomicBoolean futureSignalled = new AtomicBoolean();
		private volatile CallIntent intent;
		private volatile Thread worker;
		private volatile long terminalAtNanos = Long.MAX_VALUE;
		private volatile boolean terminalBeforeCancellation;
		private PlaceLookupResult published;
		private Throwable failure;

		private CompletionHandoff(AdmissionLease admission, PlaceLookupCommand command) {
			this.admission = admission;
			this.command = command;
		}

		private synchronized void publish(PlaceLookupResult result) {
			this.published = result;
		}

		private synchronized void publishFailure(Throwable next) {
			Objects.requireNonNull(next, "next");
			if (this.failure == null) {
				this.failure = next;
			}
			else if (this.failure != next) {
				this.failure.addSuppressed(next);
			}
		}

		private synchronized boolean hasFailure() {
			return this.failure != null;
		}

		private synchronized void signalCompletion() {
			if (!this.futureSignalled.compareAndSet(false, true)) {
				return;
			}
			if (this.failure != null) {
				this.future.completeExceptionally(this.failure);
			}
			else if (this.published != null) {
				this.future.complete(this.published);
			}
			else {
				this.future.cancel(false);
			}
		}

		private void cancelBeforeDispatch() {
			this.cancelled.set(true);
		}

		private void fail(Throwable next) {
			publishFailure(next);
		}

		private boolean recordTerminal(long now, boolean beforeCancellation) {
			if (this.terminalAtNanos == Long.MAX_VALUE) {
				this.terminalBeforeCancellation = beforeCancellation;
				this.terminalAtNanos = now;
				return true;
			}
			return false;
		}
	}

	private static final class WorkerSlot {

		private final DispatcherWorkerLease lease;
		private volatile Thread thread;
		private volatile CompletionHandoff handoff;

		private WorkerSlot(DispatcherWorkerLease lease) {
			this.lease = lease;
		}
	}

	private static final class RequestState {

		private int activeLanes;
		private int submittedCalls;
		private int lastResultOrdinal;
		private int dispatchedCalls;
		private int pendingIntents;
		private int activeExecutions;

		private boolean drained() {
			return this.activeLanes == 0
					&& this.pendingIntents == 0
					&& this.activeExecutions == 0;
		}
	}

	public interface TaskLifecycleObserver {

		default void intentQueued(AdmissionLease admission, int ordinal) {
		}

		default void permitGranted(AdmissionLease admission, int ordinal) {
		}

		default void intentDequeued(AdmissionLease admission, int ordinal) {
		}

		default void dispatchCommitted(AdmissionLease admission, int ordinal) {
		}

		default void providerTerminalRecorded(AdmissionLease admission, int ordinal) {
		}

		default void laneReleased(AdmissionLease admission, int ordinal) {
		}

		default void futureTerminal(AdmissionLease admission, int ordinal) {
		}

		default void workerTerminal(AdmissionLease admission, int ordinal) {
		}

		void started();

		void terminal();

		static TaskLifecycleObserver noOp() {
			return new TaskLifecycleObserver() {
				@Override
				public void started() {
				}

				@Override
				public void terminal() {
				}
			};
		}
	}

	private static long saturatedSubtract(long left, long right) {
		try {
			return Math.subtractExact(left, right);
		}
		catch (ArithmeticException exception) {
			return Long.MIN_VALUE;
		}
	}

	private static long saturatedAdd(long left, long right) {
		try {
			return Math.addExact(left, right);
		}
		catch (ArithmeticException exception) {
			return Long.MAX_VALUE;
		}
	}
}
