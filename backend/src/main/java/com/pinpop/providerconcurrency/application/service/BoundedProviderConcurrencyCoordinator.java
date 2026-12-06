package com.pinpop.providerconcurrency.application.service;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.VerifiedDirectSourceAdmission;
import com.pinpop.providerconcurrency.application.port.in.NaverDiscoveryMode;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.CancellationSignal;
import com.pinpop.providerconcurrency.application.port.in.DispatcherWorkerLease;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.StageBypassCommand;
import com.pinpop.providerconcurrency.application.port.in.StageBypassReason;
import com.pinpop.providerconcurrency.application.port.in.StageLease;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservationPort;

public final class BoundedProviderConcurrencyCoordinator
		implements ProviderConcurrencyCoordinator {

	private static final long CANCELLATION_POLL_NANOS = Duration.ofMillis(10).toNanos();
	private static final long SHUTDOWN_DRAIN_NANOS = Duration.ofSeconds(25).toNanos();
	/** Per-instance pet question cap; waiting is further bounded by the caller's admission deadline. */
	static final int PET_ACTIVE_REQUESTS = 2;
	static final int PET_WAITING_REQUESTS = 4;

	private final Object monitor = new Object();
	private final ProviderConcurrencyMode mode;
	private final ProviderConcurrencyProfile profile;
	private final ProviderConcurrencyObservationPort observations;
	private final LongSupplier nanoTime;
	private final Deque<RequestWaiter> admissionWaiters = new ArrayDeque<>();
	private int petWaiters;
	private final Map<ProviderStage, Deque<StageWaiter>> stageWaiters =
			new EnumMap<>(ProviderStage.class);
	private final Map<ProviderStage, Integer> stageActive =
			new EnumMap<>(ProviderStage.class);
	private final Set<RequestLease> activeRequests =
			Collections.newSetFromMap(new IdentityHashMap<>());

	private int admitted;
	private int dispatcherWorkers;
	private boolean shuttingDown;

	public BoundedProviderConcurrencyCoordinator(
			ProviderConcurrencyMode mode,
			ProviderConcurrencyObservationPort observations) {
		this(mode, observations, System::nanoTime);
	}

	public BoundedProviderConcurrencyCoordinator(
			ProviderConcurrencyMode mode,
			ProviderConcurrencyObservationPort observations,
			LongSupplier nanoTime) {
		this(mode, observations, nanoTime, ProviderConcurrencyProfile.forMode(mode));
    }

    public BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode mode,
            ProviderConcurrencyObservationPort observations, int workerApifyCapacity) {
        this(mode, observations, System::nanoTime, workerProfile(mode, workerApifyCapacity));
    }

    private static ProviderConcurrencyProfile workerProfile(ProviderConcurrencyMode mode, int capacity) {
        return ProviderConcurrencyProfile.forMode(mode).withWorkerApifyCapacity(capacity);
    }

    public BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode mode,
            ProviderConcurrencyObservationPort observations,
            com.pinpop.providerconcurrency.application.port.in.EnrichmentWorkerCapacity capacity) {
        this(mode, observations, System::nanoTime, ProviderConcurrencyProfile.forMode(mode).withWorkerCapacity(capacity));
    }

    public BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode mode,
            ProviderConcurrencyObservationPort observations, int workerApifyCapacity,
            com.pinpop.providerconcurrency.application.port.in.EnrichmentWorkerCapacity capacity) {
        this(mode, observations, System::nanoTime, workerProfile(mode, workerApifyCapacity).withWorkerCapacity(capacity));
    }

    private BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode mode,
            ProviderConcurrencyObservationPort observations, LongSupplier nanoTime,
            ProviderConcurrencyProfile profile) {
        this.mode = Objects.requireNonNull(mode, "mode");
        this.profile = profile;
		this.observations = Objects.requireNonNull(observations, "observations");
		this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
		for (ProviderStage stage : ProviderStage.values()) {
			this.stageWaiters.put(stage, new ArrayDeque<>());
			this.stageActive.put(stage, 0);
		}
	}

	public ProviderConcurrencyMode mode() {
		return this.mode;
	}

    @Override public void recordVerifiedDirectSource(VerifiedDirectSourceAdmission command) {
        Objects.requireNonNull(command, "command");
        synchronized (this.monitor) {
            RequestLease request = requireRequestLease(command.requestLease());
            if (this.shuttingDown || request.shutdownRequested || request.cancellation.isCancelled()
                    || request.deadlineNanos - now() <= 0) throw new CancellationException();
            boolean waiting = this.stageWaiters.values().stream().flatMap(Deque::stream)
                    .anyMatch(waiter -> waiter.request == request);
            if (!request.directSourcePolicy() || request.directSourceVerified || request.lastStage != null
                    || request.discoveryMode != null || request.currentStage != null || request.activeStageCount != 0
                    || !request.activeStageLeases.isEmpty() || waiting
                    || request.taskPending != 0 || request.taskLogical != 0 || request.taskActive != 0
                    || request.calls.values().stream().anyMatch(count -> count != 0))
                throw new IllegalStateException("direct source approval requires an idle fresh Naver request");
            request.directSourceVerified = true;
        }
    }

    @Override public boolean openSourceOcrPhase(AdmissionLease lease, SourceOcrTrigger trigger) {
        Objects.requireNonNull(trigger);
        synchronized (this.monitor) {
            RequestLease request = requireRequestLease(lease);
            int calls = request.calls.get(ProviderStage.GEMINI);
            boolean captionReady = request.lastStage == ProviderStage.GEMINI
                    && (calls == 1 || request.validatedSourceCacheBypass);
            boolean afterCaptionLookup = trigger == SourceOcrTrigger.TIKTOK_VERIFIED_COUNT_SHORTFALL;
            boolean eligible = switch (trigger) {
                case VERIFIED_EMPTY -> request.lastStage == null && calls == 0;
                case NO_SUPPORTED_PLACE, DECLARED_COUNT_SHORTFALL -> captionReady;
                case TIKTOK_VERIFIED_COUNT_SHORTFALL -> request.discoveryMode == NaverDiscoveryMode.SOURCE
                        && calls == 1 && discoveryStage(request.lastStage)
                        && request.calls.get(ProviderStage.NAVER_LOCAL) < discoveryMaximum(request, ProviderStage.NAVER_LOCAL)
                        && discoveryCalls(request) < 40;
            };
            if (!eligible || calls >= 2 || !request.sourceRecovery() || !request.directSourceVerified
                    || request.sourceOcrOpen || !afterCaptionLookup && request.discoveryMode != null || request.currentStage != null
                    || request.activeStageCount != 0 || terminalOutcome(request.deadlineNanos, request.cancellation) != null
                    || request.shutdownRequested) return false;
            request.sourceOcrOpen = true;
            request.sourceOcrAfterLookup = afterCaptionLookup;
            return true;
        }
    }

    @Override public void activateNaverDiscovery(AdmissionLease lease, NaverDiscoveryMode mode) {
        Objects.requireNonNull(mode);
        synchronized (this.monitor) {
            RequestLease request = requireRequestLease(lease);
            if (request.discoveryMode != null || request.activeStageCount != 0 || request.currentStage != null
                    || request.shutdownRequested || request.deadlineNanos - now() <= 0)
                throw new IllegalStateException("discovery activation requires an idle current request");
            boolean source = mode == NaverDiscoveryMode.SOURCE;
            boolean expectedRoute = source ? request.route == ProviderRoute.PLACE_RESOLUTION
                    : mode == NaverDiscoveryMode.MANUAL ? request.route == ProviderRoute.MANUAL_PLACE_SEARCH
                    : request.route == ProviderRoute.MAP_PLACE_SEARCH;
            boolean captionReady = request.lastStage == ProviderStage.GEMINI && request.sourceVerified()
                    && (!request.directSourcePolicy() || request.calls.get(ProviderStage.GEMINI) >= 1
                        && request.calls.get(ProviderStage.GEMINI) <= (request.sourceRecovery() ? 2 : 1)
                        || request.validatedSourceCacheBypass)
                    && request.calls.get(ProviderStage.KAKAO) == 0;
            boolean expectedHistory = source ? (request.youtubeSource()
                    ? request.directSourceVerified && (request.lastStage == null || request.lastStage == ProviderStage.GEMINI)
                    : captionReady)
                    : request.lastStage == null && request.calls.values().stream().allMatch(count -> count == 0);
            if (!expectedRoute || !expectedHistory) throw new IllegalStateException("discovery activation order violation");
            request.discoveryMode = mode;
        }
    }

	@Override
	public AdmissionResult acquireRequest(RequestAdmissionCommand command) {
		Objects.requireNonNull(command, "command");
		long started = now();
		synchronized (this.monitor) {
			AdmissionOutcome terminal = terminalOutcome(command.waitDeadlineNanos(), command.cancellation());
			if (terminal != null) {
				return rejectRequest(command.route(), terminal, false, started);
			}
			if (command.route() == ProviderRoute.PET_INTERPRETATION) {
				return acquirePetRequest(command, started);
			}
			if (canGrantRequest(null)) {
				return grantRequest(command, started);
			}
			if (this.admissionWaiters.size() >= this.profile.admissionWaiterBound()) {
				return rejectRequest(command.route(), AdmissionOutcome.QUEUE_FULL, false, started);
			}

			RequestWaiter waiter = new RequestWaiter(command);
			this.admissionWaiters.addLast(waiter);
			emitGlobalCurrent("pinpop.provider.concurrency.admission.depth",
					"ADMISSION", "GRANTED", "NONE", "QUEUED",
					this.admissionWaiters.size());
			while (true) {
				terminal = terminalOutcome(command.waitDeadlineNanos(), command.cancellation());
				if (terminal != null) {
					this.admissionWaiters.remove(waiter);
					emitAdmissionDepth(command.route(), terminal, "REMOVED");
					this.monitor.notifyAll();
					return rejectRequest(command.route(), terminal, true, started);
				}
				if (canGrantRequest(waiter)) {
					this.admissionWaiters.removeFirst();
					emitAdmissionDepth(command.route(), AdmissionOutcome.GRANTED, "ACQUIRED");
					return grantRequest(command, started);
				}
				AdmissionOutcome interrupted = awaitTurn(command.waitDeadlineNanos());
				if (interrupted != null) {
					AdmissionOutcome afterWake = terminalOutcome(
							command.waitDeadlineNanos(), command.cancellation());
					if (afterWake != null) {
						interrupted = afterWake;
					}
					this.admissionWaiters.remove(waiter);
					emitAdmissionDepth(command.route(), interrupted, "REMOVED");
					this.monitor.notifyAll();
					return rejectRequest(command.route(), interrupted, true, started);
				}
			}
		}
	}

	@Override
	public StageAdmissionResult acquireStage(StageAdmissionCommand command) {
		return acquireStage(command, true);
	}

	@Override
	public StageAdmissionResult tryAcquireStage(StageAdmissionCommand command) {
		return acquireStage(command, false);
	}

	private StageAdmissionResult acquireStage(StageAdmissionCommand command, boolean waitAllowed) {
		Objects.requireNonNull(command, "command");
		long started = now();
		long waitStarted = command.waitStartedNanos()
				== StageAdmissionCommand.START_AT_ACQUIRE
						? started : command.waitStartedNanos();
		if (waitStarted > started) {
			throw new IllegalArgumentException("stage wait start cannot be in the future");
		}
		synchronized (this.monitor) {
			RequestLease request = requireRequestLease(command.requestLease());
			long effectiveDeadline = Math.min(
					command.deadlineNanos(), request.deadlineNanos);
			requireStageOrder(request, command.stage());
			AdmissionOutcome terminal = terminalOutcome(effectiveDeadline, command.cancellation());
			if (terminal != null) {
				return rejectStage(request.route, command.stage(), terminal, false, waitStarted);
			}
			if (canGrantStage(command.stage(), null, request)) {
				return grantStage(request, command.stage(), waitStarted);
			}
			if (!waitAllowed || this.mode == ProviderConcurrencyMode.CURRENT_GLOBAL_FAIL_FAST) {
				return rejectStage(request.route, command.stage(), AdmissionOutcome.QUEUE_FULL,
						false, waitStarted);
			}
			Deque<StageWaiter> queue = this.stageWaiters.get(command.stage());
			if (queue.size() >= this.profile.providerWaiterBound()) {
				return rejectStage(request.route, command.stage(), AdmissionOutcome.QUEUE_FULL,
						false, waitStarted);
			}

			StageWaiter waiter = new StageWaiter(request, command);
			queue.addLast(waiter);
			while (true) {
				terminal = terminalOutcome(effectiveDeadline, command.cancellation());
				if (terminal != null || !request.active) {
					queue.remove(waiter);
					this.monitor.notifyAll();
					return rejectStage(request.route, command.stage(),
							request.active ? terminal : AdmissionOutcome.CANCELLED, true, waitStarted);
				}
				if (canGrantStage(command.stage(), waiter, request)) {
					queue.removeFirst();
					return grantStage(request, command.stage(), waitStarted);
				}
				AdmissionOutcome interrupted = awaitTurn(effectiveDeadline);
				if (interrupted != null) {
					AdmissionOutcome afterWake = terminalOutcome(
							effectiveDeadline, command.cancellation());
					if (afterWake != null) {
						interrupted = afterWake;
					}
					queue.remove(waiter);
					this.monitor.notifyAll();
					return rejectStage(request.route, command.stage(), interrupted, true, waitStarted);
				}
			}
		}
	}

	@Override
	public void recordStageBypass(StageBypassCommand command) {
		Objects.requireNonNull(command, "command");
		synchronized (this.monitor) {
			RequestLease request = requireRequestLease(command.requestLease());
			if (command.stage() != ProviderStage.GEMINI
					|| command.reason()
							!= StageBypassReason.VALIDATED_SOURCE_CONTEXT_CACHE) {
				throw new IllegalArgumentException("unsupported provider stage bypass");
			}
			if (request.route != ProviderRoute.PLACE_RESOLUTION) {
				throw new IllegalStateException(
						"provider stage bypass requires place resolution admission");
			}
			if (request.shutdownRequested || request.deadlineNanos - now() <= 0) {
				throw new CancellationException();
			}
			if (request.currentStage != null || request.activeStageCount != 0) {
				throw new IllegalStateException(
						"provider stage bypass requires no active provider stage");
			}
			if (!request.sourceVerified()
                    || !(request.lastStage == ProviderStage.APIFY
                        || request.directSourceVerified && request.lastStage == null)
					|| request.calls.get(ProviderStage.GEMINI) != 0
					|| request.calls.get(ProviderStage.KAKAO) != 0) {
				throw new IllegalStateException("provider stage bypass order violation");
			}
			request.lastStage = ProviderStage.GEMINI;
            request.validatedSourceCacheBypass = true;
		}
	}

	@Override
	public DispatcherWorkerLease registerDispatcherWorker() {
		synchronized (this.monitor) {
			if (this.shuttingDown) {
				throw new IllegalStateException("coordinator is shutting down");
			}
			this.dispatcherWorkers++;
			if (this.dispatcherWorkers > 4) {
				this.dispatcherWorkers--;
				throw new IllegalStateException("dispatcher worker bound exceeded");
			}
		}
		AtomicBoolean closed = new AtomicBoolean();
		return () -> {
			if (closed.compareAndSet(false, true)) {
				synchronized (this.monitor) {
					this.dispatcherWorkers--;
					this.monitor.notifyAll();
				}
			}
		};
	}

	private void recordProviderDispatch(ProviderStageLease stageLease, int callOrdinal) {
		synchronized (this.monitor) {
			RequestLease request = requireRequestLease(stageLease.request);
			if (request.shutdownRequested && !stageLease.executionBound) {
				throw new CancellationException();
			}
			if (!stageLease.active
					|| request.discoveryMode == null && request.currentStage != stageLease.stage
					|| !request.activeStageLeases.contains(stageLease)) {
				throw new IllegalStateException("provider dispatch requires its active stage permit");
			}
			if (stageLease.dispatched && !(request.sourceRecovery() && stageLease.stage == ProviderStage.GEMINI
                    && request.calls.get(ProviderStage.GEMINI) == 1 && callOrdinal == 2)) {
				throw new IllegalStateException("provider stage dispatch must be recorded exactly once");
			}
			if (stageLease.executionOwner == null) {
				stageLease.executionOwner = Thread.currentThread();
			}
			else if (stageLease.executionOwner != Thread.currentThread()) {
				throw new IllegalStateException("provider dispatch owner drift");
			}
			ProviderStage stage = stageLease.stage;
            requireDirectSourceStage(request, stage);
			int nextCallCount = request.calls.get(stage) + 1;
            if (request.discoveryMode != null && stage != ProviderStage.GEMINI) {
                if (callOrdinal != 1) throw new IllegalStateException("discovery dispatch ordinal must be one per exchange");
                requireDiscoveryStage(request, stage);
                if (nextCallCount > discoveryMaximum(request, stage)
                        || discoveryCalls(request) >= 40)
                    throw new IllegalStateException("discovery request call cap exceeded");
                request.calls.put(stage, nextCallCount); stageLease.dispatched = true;
                emitGlobalCurrent("pinpop.provider.concurrency.stage.inflight", stage.name(), "GRANTED", "NONE", "DISPATCHED", this.stageActive.get(stage));
                return;
            }
			int maximum = request.route==ProviderRoute.DAY_RECOMMENDATION ? 3 : request.recommendation() ? (request.route==ProviderRoute.RECOMMENDATION?2:1) : request.sourceRecovery() && stage == ProviderStage.GEMINI ? 2 : request.route == ProviderRoute.MAP_PLACE_SEARCH ? (stage==ProviderStage.KAKAO?2:0) : request.route == ProviderRoute.PLACE_ENRICHMENT
					? request.enrichmentStageCap(stage) : stage == ProviderStage.KAKAO
					&& request.route != ProviderRoute.MANUAL_PLACE_SEARCH
					&& request.route != ProviderRoute.WALKING_ROUTE ? 10 : 1;
			boolean sequential = stage == ProviderStage.KAKAO || request.sourceRecovery() && stage == ProviderStage.GEMINI;
            boolean sourceOcr = stage == ProviderStage.GEMINI && request.sourceOcrStageClaimed;
            if (sourceOcr && stageLease.dispatched
                    || callOrdinal != (sequential && !sourceOcr ? nextCallCount : 1)) {
				throw new IllegalStateException("provider call ordinal drift");
			}
			if (nextCallCount > maximum) {
				throw new IllegalStateException("request provider call cap exceeded");
			}
			request.calls.put(stage, nextCallCount);
			stageLease.dispatched = true;
			emitGlobalCurrent("pinpop.provider.concurrency.stage.inflight", stage.name(),
					"GRANTED", "NONE", "DISPATCHED", this.stageActive.get(stage));
		}
	}

	@Override
	public void recordCleanupTerminal(
			AdmissionLease requestLease,
			String outcome,
			String reason) {
		synchronized (this.monitor) {
			RequestLease request = requireRequestLease(requestLease);
			if (request.currentStage != ProviderStage.APIFY) {
				throw new IllegalStateException("cleanup terminal requires the active Apify stage");
			}
			if (request.calls.get(ProviderStage.APIFY) != 1) {
				throw new IllegalStateException("cleanup terminal requires one Apify dispatch");
			}
			if (request.apifyCleanupTerminal) {
				throw new IllegalStateException("cleanup terminal must be recorded exactly once");
			}
			request.apifyCleanupTerminal = true;
			emitValue("pinpop.provider.concurrency.cleanup.terminal", request.route, "CLEANUP",
					outcome, reason, "COMPLETED", 1);
		}
	}

	@Override
	public void recordTaskSnapshot(
			ProviderRoute route,
			long pending,
			long logicalLanes,
			long submitted,
			long live,
			long runnable) {
		requireBounded(pending, 80, "pending");
		requireBounded(logicalLanes, 16, "logical lanes");
		requireBounded(submitted, 4, "submitted");
		requireBounded(live, 4, "live");
		requireBounded(runnable, 4, "runnable");
		emitTaskValue("pinpop.provider.concurrency.task.pending", route, pending);
		emitTaskValue("pinpop.provider.concurrency.task.logical.lanes", route, logicalLanes);
		emitTaskValue("pinpop.provider.concurrency.task.submitted", route, submitted);
		emitTaskValue("pinpop.provider.concurrency.task.live", route, live);
		emitTaskValue("pinpop.provider.concurrency.task.runnable", route, runnable);
	}

	@Override
	public void recordRequestTaskSnapshot(
			AdmissionLease requestLease,
			long pending,
			long logicalLanes,
			long activeExecutions) {
		requireBounded(pending, 80, "request pending");
		requireBounded(logicalLanes, 2, "request logical lanes");
		requireBounded(activeExecutions, 2, "request active executions");
		synchronized (this.monitor) {
			RequestLease request = requireRequestLease(requestLease);
			request.taskPending = pending;
			request.taskLogical = logicalLanes;
			request.taskActive = activeExecutions;
		}
	}

	@Override
	public void recordCancellationResidual(AdmissionLease requestLease) {
		long waiters;
		long permits;
		long tasks;
		long logical;
		ProviderRoute route;
		synchronized (this.monitor) {
			RequestLease request = requireRequestLease(requestLease);
			route = request.route;
			waiters = this.stageWaiters.values().stream()
					.flatMap(Deque::stream)
					.filter(waiter -> waiter.request == request)
					.count();
			permits = request.activeStageCount;
			tasks = request.taskPending + request.taskActive;
			logical = request.taskLogical;
		}
		emitResidual("pinpop.provider.concurrency.residual.waiters", route, waiters);
		emitResidual("pinpop.provider.concurrency.residual.permits", route, permits);
		emitResidual("pinpop.provider.concurrency.residual.tasks", route, tasks);
		emitResidual("pinpop.provider.concurrency.residual.logical", route, logical);
		if (waiters != 0 || permits != 0 || tasks != 0 || logical != 0) {
			throw new IllegalStateException("request cancellation residual did not drain");
		}
	}

	@Override
	public void recordCancellationRemoval(
			AdmissionLease requestLease, ProviderStage stage, AdmissionOutcome outcome) {
		Objects.requireNonNull(stage, "stage");
		Objects.requireNonNull(outcome, "outcome");
		if (outcome != AdmissionOutcome.CANCELLED
				&& outcome != AdmissionOutcome.DEADLINE_EXCEEDED
				&& outcome != AdmissionOutcome.SHUTTING_DOWN) {
			throw new IllegalArgumentException("removal outcome must be terminal cancellation");
		}
		synchronized (this.monitor) {
			RequestLease request = requireRequestLease(requestLease);
			emitValue("pinpop.provider.concurrency.cancellation.removed", request.route,
					stage.name(), observationOutcome(outcome), observationReason(outcome),
					"REMOVED", 1);
		}
	}

	@Override
	public void recordCancellationRemoval(
			AdmissionLease requestLease,
			ProviderStage stage,
			AdmissionOutcome outcome,
			long waitStartedNanos) {
		long current = now();
		if (waitStartedNanos < 0 || waitStartedNanos > current) {
			throw new IllegalArgumentException("cancellation wait start is invalid");
		}
		Objects.requireNonNull(stage, "stage");
		Objects.requireNonNull(outcome, "outcome");
		if (outcome != AdmissionOutcome.CANCELLED
				&& outcome != AdmissionOutcome.DEADLINE_EXCEEDED
				&& outcome != AdmissionOutcome.SHUTTING_DOWN) {
			throw new IllegalArgumentException("removal outcome must be terminal cancellation");
		}
		synchronized (this.monitor) {
			RequestLease request = requireRequestLease(requestLease);
			emitDuration("pinpop.provider.concurrency.stage.wait", request.route,
					stage.name(), observationOutcome(outcome), observationReason(outcome),
					"REMOVED", waitStartedNanos);
			emitValue("pinpop.provider.concurrency.cancellation.removed", request.route,
					stage.name(), observationOutcome(outcome), observationReason(outcome),
					"REMOVED", 1);
		}
	}

	@Override
	public void close() {
		boolean interrupted = false;
		long deadline = saturatedAdd(System.nanoTime(), SHUTDOWN_DRAIN_NANOS);
		synchronized (this.monitor) {
			if (this.shuttingDown && drained()) {
				return;
			}
			this.shuttingDown = true;
			this.activeRequests.forEach(request -> {
				request.shutdownRequested = true;
				request.requestOwner.interrupt();
				request.activeStageLeases.forEach(lease -> {
					Thread owner = lease.executionOwner;
					if (owner != null) {
						owner.interrupt();
					}
				});
			});
			this.monitor.notifyAll();
			while (!drained()) {
				long remaining = deadline - System.nanoTime();
				if (remaining <= 0) {
					if (interrupted) {
						Thread.currentThread().interrupt();
					}
					throw new IllegalStateException("provider concurrency shutdown did not drain");
				}
				try {
					long millis = remaining / 1_000_000L;
					int nanos = (int) (remaining % 1_000_000L);
					this.monitor.wait(millis, nanos);
				}
				catch (InterruptedException exception) {
					interrupted = true;
				}
			}
		}
		emitValue("pinpop.provider.concurrency.residual.dispatcher.workers",
				ProviderRoute.PLACE_RESOLUTION, "TERMINAL", "SHUTDOWN",
				"EXECUTOR_SHUTDOWN", "DRAINED", 0);
		if (interrupted) {
			Thread.currentThread().interrupt();
		}
	}

	private boolean drained() {
		if (this.admitted != 0 || this.dispatcherWorkers != 0
				|| !this.admissionWaiters.isEmpty() || !this.activeRequests.isEmpty()) {
			return false;
		}
		for (ProviderStage stage : ProviderStage.values()) {
			if (this.stageActive.get(stage) != 0 || !this.stageWaiters.get(stage).isEmpty()) {
				return false;
			}
		}
		return true;
	}

	/** Caller holds the monitor. Pet requests never join the shared FIFO, so a full pet route cannot block other routes. */
	private AdmissionResult acquirePetRequest(RequestAdmissionCommand command, long started) {
		if (canGrantPetRequest()) {
			return grantRequest(command, started);
		}
		if (this.petWaiters >= Math.min(PET_WAITING_REQUESTS, this.profile.admissionWaiterBound())) {
			return rejectRequest(command.route(), AdmissionOutcome.QUEUE_FULL, false, started);
		}
		this.petWaiters++;
		try {
			while (true) {
				AdmissionOutcome terminal = terminalOutcome(command.waitDeadlineNanos(), command.cancellation());
				if (terminal != null) {
					return rejectRequest(command.route(), terminal, true, started);
				}
				if (canGrantPetRequest()) {
					return grantRequest(command, started);
				}
				AdmissionOutcome interrupted = awaitTurn(command.waitDeadlineNanos());
				if (interrupted != null) {
					AdmissionOutcome afterWake = terminalOutcome(command.waitDeadlineNanos(), command.cancellation());
					return rejectRequest(command.route(), afterWake != null ? afterWake : interrupted, true, started);
				}
			}
		}
		finally {
			this.petWaiters--;
			this.monitor.notifyAll();
		}
	}

	private boolean canGrantPetRequest() {
		return canGrantRequest(null) && this.activeRequests.stream()
				.filter(request -> request.route == ProviderRoute.PET_INTERPRETATION).count() < PET_ACTIVE_REQUESTS;
	}

	private boolean canGrantRequest(RequestWaiter waiter) {
		return !this.shuttingDown
				&& this.admitted < this.profile.admissionCapacity()
				&& (this.admissionWaiters.isEmpty()
						|| this.admissionWaiters.peekFirst() == waiter);
	}

	private AdmissionResult grantRequest(RequestAdmissionCommand command, long started) {
        ProviderRoute route = command.route();
		this.admitted++;
		RequestLease lease = new RequestLease(route, command.deadlineNanos(), command.callBudgetPolicy(), command.sourceAcquisitionPolicy(), command.cancellation());
		this.activeRequests.add(lease);
		emitDuration("pinpop.provider.concurrency.admission.wait", route, "ADMISSION",
				"GRANTED", "NONE", "ACQUIRED", started);
		emitGlobalCurrent("pinpop.provider.concurrency.admission.active", "ADMISSION",
				"GRANTED", "NONE", "ACQUIRED", this.admitted);
		return new AdmissionResult.Granted(lease);
	}

	private void emitAdmissionDepth(
			ProviderRoute route, AdmissionOutcome outcome, String state) {
		emitGlobalCurrent("pinpop.provider.concurrency.admission.depth", "ADMISSION",
				observationOutcome(outcome), observationReason(outcome), state,
				this.admissionWaiters.size());
	}

	private AdmissionResult rejectRequest(
			ProviderRoute route,
			AdmissionOutcome outcome,
			boolean removed,
			long started) {
		emitDuration("pinpop.provider.concurrency.admission.wait", route, "ADMISSION",
				observationOutcome(outcome), observationReason(outcome),
				removed ? "REMOVED" : "COMPLETED", started);
		emitValue("pinpop.provider.concurrency.admission.rejected", route, "ADMISSION",
				observationOutcome(outcome), observationReason(outcome),
				removed ? "REMOVED" : "COMPLETED", 1);
		if (removed) {
			emitValue("pinpop.provider.concurrency.cancellation.removed", route,
					"ADMISSION", observationOutcome(outcome), observationReason(outcome),
					"REMOVED", 1);
		}
		return new AdmissionResult.Rejected(outcome);
	}

	private boolean canGrantStage(ProviderStage stage, StageWaiter waiter, RequestLease request) {
		Deque<StageWaiter> queue = this.stageWaiters.get(stage);
		return !this.shuttingDown
				&& this.stageActive.get(stage) < this.profile.stageCapacity(stage)
                && (!request.recommendation() || this.activeRequests.stream().filter(RequestLease::recommendation).mapToInt(r->r.activeStageCount).sum()<2)
				&& (queue.isEmpty() || queue.peekFirst() == waiter);
	}

	private StageAdmissionResult grantStage(
			RequestLease request, ProviderStage stage, long started) {
        requireDirectSourceStage(request, stage);
        if (request.discoveryMode != null || request.directSourcePolicy()) {
            requireStageOrder(request, stage);
        }
        else if (request.currentStage != null
				&& (request.currentStage != ProviderStage.KAKAO
						|| stage != ProviderStage.KAKAO
						|| request.activeStageCount >= 2)) {
			throw new IllegalStateException("request already owns a provider stage");
		}
        if (stage == ProviderStage.GEMINI && request.sourceOcrOpen) request.sourceOcrStageClaimed = true;
		request.currentStage = stage;
		request.activeStageCount++;
		this.stageActive.put(stage, this.stageActive.get(stage) + 1);
		emitDuration("pinpop.provider.concurrency.stage.wait", request.route, stage.name(),
				"GRANTED", "NONE", "ACQUIRED", started);
		emitGlobalCurrent("pinpop.provider.concurrency.stage.inflight", stage.name(),
				"GRANTED", "NONE", "ACQUIRED", this.stageActive.get(stage));
		ProviderStageLease lease = new ProviderStageLease(request, stage, now());
		request.activeStageLeases.add(lease);
		return new StageAdmissionResult.Granted(lease);
	}

	private StageAdmissionResult rejectStage(
			ProviderRoute route,
			ProviderStage stage,
			AdmissionOutcome outcome,
			boolean removed,
			long started) {
		emitDuration("pinpop.provider.concurrency.stage.wait", route, stage.name(),
				observationOutcome(outcome), observationReason(outcome),
				removed ? "REMOVED" : "COMPLETED", started);
		if (removed) {
			emitValue("pinpop.provider.concurrency.cancellation.removed", route,
					stage.name(), observationOutcome(outcome), observationReason(outcome),
					"REMOVED", 1);
		}
		return new StageAdmissionResult.Rejected(outcome);
	}

	private RequestLease requireRequestLease(AdmissionLease lease) {
		if (!(lease instanceof RequestLease request) || !request.active || !this.activeRequests.contains(request)) {
			throw new IllegalArgumentException("stage admission requires an active owned request lease");
		}
		return request;
	}

    private static boolean discoveryStage(ProviderStage stage) {
        return stage == ProviderStage.NAVER_LOCAL || stage == ProviderStage.NAVER_GEOCODE || stage == ProviderStage.NAVER_SERP_DISCOVERY;
    }
    private static int discoveryCalls(RequestLease request) {
        return request.calls.get(ProviderStage.NAVER_LOCAL) + request.calls.get(ProviderStage.NAVER_GEOCODE) + request.calls.get(ProviderStage.NAVER_SERP_DISCOVERY);
    }
    private static int discoveryMaximum(RequestLease request, ProviderStage stage) {
        if (request.youtubeSource()) return stage == ProviderStage.NAVER_LOCAL ? 10 : 0;
        return switch (request.discoveryMode) {
            case SOURCE -> stage == ProviderStage.NAVER_LOCAL ? 30 : stage == ProviderStage.NAVER_SERP_DISCOVERY ? 10 : 0;
            case MAP -> stage == ProviderStage.NAVER_LOCAL || stage == ProviderStage.NAVER_GEOCODE ? 1 : 0;
            case MANUAL -> stage == ProviderStage.NAVER_LOCAL ? 1 : 0;
            case ADDRESS_FOCUS -> stage == ProviderStage.NAVER_GEOCODE ? 1 : 0;
        };
    }
    private static void requireDiscoveryStage(RequestLease request, ProviderStage next) {
        if (!discoveryStage(next) || request.activeStageCount > 2
                || request.activeStageLeases.stream().anyMatch(lease -> !discoveryStage(lease.stage))
                || request.calls.get(next) >= discoveryMaximum(request, next) || discoveryCalls(request) >= 40
                || request.discoveryMode != NaverDiscoveryMode.SOURCE && request.activeStageCount > 1
                || request.discoveryMode == NaverDiscoveryMode.MAP && next == ProviderStage.NAVER_LOCAL
                    && request.calls.get(ProviderStage.NAVER_GEOCODE) != 0)
            throw new IllegalStateException("discovery stage order or cap violation");
    }
    private static void requireDirectSourceStage(RequestLease request, ProviderStage next) {
        if (request.youtubeSource()) {
            boolean normalization = next == ProviderStage.GEMINI && request.discoveryMode == null && request.directSourceVerified;
            boolean localDiscovery = next == ProviderStage.NAVER_LOCAL && request.discoveryMode == NaverDiscoveryMode.SOURCE;
            if (!normalization && !localDiscovery) {
                throw new IllegalStateException("YouTube source allows one normalization followed by local discovery");
            }
        }
        if (request.directSourcePolicy() && (next == ProviderStage.KAKAO
                || request.directSourceVerified && next == ProviderStage.APIFY))
            throw new IllegalStateException("provider is excluded from this Naver source history");
    }

	private static void requireStageOrder(RequestLease request, ProviderStage next) {
        requireDirectSourceStage(request, next);
        if (request.route == ProviderRoute.PET_INTERPRETATION) {
            if (next != ProviderStage.GEMINI || request.activeStageCount != 0 || request.calls.get(next) >= 1)
                throw new IllegalStateException("Pet interpretation permits exactly one Gemini stage");
            return;
        }
        if(request.route==ProviderRoute.DAY_RECOMMENDATION) {
            if((next!=ProviderStage.GEMINI&&next!=ProviderStage.NAVER_LOCAL)||request.activeStageCount!=0||request.calls.get(next)>=3)
                throw new IllegalStateException("Day recommendation stage order or cap violation");
            return;
        }
        if (request.sourceOcrAfterLookup && next == ProviderStage.GEMINI) {
            if (request.activeStageCount != 0 || request.sourceOcrStageClaimed || request.calls.get(next) >= 2)
                throw new IllegalStateException("OCR model phase is already consumed or busy");
            return;
        }
        if (request.discoveryMode != null) {
            requireDiscoveryStage(request, next);
            if (request.activeStageCount >= 2 || request.discoveryMode != NaverDiscoveryMode.SOURCE && request.activeStageCount != 0)
                throw new IllegalStateException("request discovery concurrency exceeded");
            return;
        }
        if(request.recommendation()) {
            if(next!=ProviderStage.GEMINI||request.activeStageCount!=0||request.calls.get(next)>=(request.route==ProviderRoute.RECOMMENDATION?2:1))
                throw new IllegalStateException("Recommendation Gemini order or cap violation");
            return;
        }
		if (request.currentStage != null
				&& (request.currentStage != ProviderStage.KAKAO
						|| next != ProviderStage.KAKAO
						|| request.activeStageCount >= 2)) {
			throw new IllegalStateException("a provider stage cannot wait while another is held");
		}
		if (request.route == ProviderRoute.MAP_PLACE_SEARCH) {
            if(next!=ProviderStage.KAKAO || request.activeStageCount!=0 || request.calls.get(ProviderStage.KAKAO)>=2)
                throw new IllegalStateException("map search stage order or cap violation");
            return;
        }
        if (request.route == ProviderRoute.MANUAL_PLACE_SEARCH
				|| request.route == ProviderRoute.WALKING_ROUTE) {
			if (next != ProviderStage.KAKAO || request.lastStage != null
					|| request.activeStageCount != 0) {
				throw new IllegalStateException(
						"provider stage order violation: route permits exactly one Kakao stage");
			}
			return;
		}
		if (request.route == ProviderRoute.PLACE_ENRICHMENT) {
			// One map/search/extract sequence, with bounded Gemini output recovery in between.
			// Concrete phase ordering stays with the enrichment orchestrator. No fake Apify call.
			if ((next != ProviderStage.TAVILY && next != ProviderStage.GEMINI
                        && !(request.neutralEnrichment() && next == ProviderStage.NAVER_DIRECT_HTTP))
					|| (next == ProviderStage.GEMINI
							&& request.calls.get(ProviderStage.TAVILY) == 0
                            && !(request.neutralEnrichment() && request.calls.get(ProviderStage.NAVER_DIRECT_HTTP) > 0))
					|| request.calls.values().stream().mapToInt(Integer::intValue).sum() >= request.enrichmentTotalCap()
					|| request.calls.get(next) >= request.enrichmentStageCap(next)) {
				throw new IllegalStateException("enrichment provider stage order or cap violation");
			}
			return;
		}
        if (next == ProviderStage.GEMINI && request.sourceOcrOpen) {
            if (request.sourceOcrStageClaimed || request.calls.get(next) >= 2)
                throw new IllegalStateException("OCR model phase is already consumed");
            return;
        }
		boolean valid = switch (next) {
			case APIFY -> request.lastStage == null;
			case GEMINI -> request.lastStage == ProviderStage.APIFY
                    || request.directSourceVerified && request.lastStage == null;
			case KAKAO -> request.lastStage == ProviderStage.GEMINI
					|| request.lastStage == ProviderStage.KAKAO;
			case TAVILY, NAVER_LOCAL, NAVER_GEOCODE, NAVER_SERP_DISCOVERY, NAVER_DIRECT_HTTP -> false;
		};
		if (!valid) {
			throw new IllegalStateException("provider stage order violation");
		}
	}

	private AdmissionOutcome terminalOutcome(long deadlineNanos, CancellationSignal cancellation) {
		if (this.shuttingDown) {
			return AdmissionOutcome.SHUTTING_DOWN;
		}
		if (cancellation.isCancelled()) {
			return AdmissionOutcome.CANCELLED;
		}
		if (deadlineNanos - now() <= 0) {
			return AdmissionOutcome.DEADLINE_EXCEEDED;
		}
		return null;
	}

	private AdmissionOutcome awaitTurn(long deadlineNanos) {
		long remaining = deadlineNanos - now();
		if (remaining <= 0) {
			return AdmissionOutcome.DEADLINE_EXCEEDED;
		}
		long waitNanos = Math.min(remaining, CANCELLATION_POLL_NANOS);
		try {
			long millis = waitNanos / 1_000_000L;
			int nanos = (int) (waitNanos % 1_000_000L);
			this.monitor.wait(millis, nanos);
			return null;
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			return AdmissionOutcome.CANCELLED;
		}
	}

	private long now() {
		return this.nanoTime.getAsLong();
	}

	private static long saturatedAdd(long left, long right) {
		try {
			return Math.addExact(left, right);
		}
		catch (ArithmeticException ignored) {
			return Long.MAX_VALUE;
		}
	}

	private static String observationOutcome(AdmissionOutcome outcome) {
		return switch (outcome) {
			case GRANTED -> "GRANTED";
			case QUEUE_FULL -> "REJECTED";
			case DEADLINE_EXCEEDED -> "DEADLINE_EXPIRED";
			case CANCELLED -> "CANCELLED";
			case SHUTTING_DOWN -> "SHUTDOWN";
		};
	}

	private static String observationReason(AdmissionOutcome outcome) {
		return switch (outcome) {
			case GRANTED -> "NONE";
			case QUEUE_FULL -> "CONCURRENCY_LIMITED";
			case DEADLINE_EXCEEDED -> "REQUEST_DEADLINE_EXCEEDED";
			case CANCELLED -> "REQUEST_CANCELLED";
			case SHUTTING_DOWN -> "EXECUTOR_SHUTDOWN";
		};
	}

	private void emitDuration(
			String metric,
			ProviderRoute route,
			String stage,
			String outcome,
			String reason,
			String state,
			long started) {
		this.observations.observe(new ProviderConcurrencyObservation(
				metric, route.name(), stage, outcome, reason, state, 1,
				Math.max(0L, now() - started)));
	}

	private void emitValue(
			String metric,
			ProviderRoute route,
			String stage,
			String outcome,
			String reason,
			String state,
			long value) {
		this.observations.observe(new ProviderConcurrencyObservation(
				metric, route.name(), stage, outcome, reason, state, value, null));
	}

	private void emitGlobalCurrent(
			String metric,
			String stage,
			String outcome,
			String reason,
			String state,
			long value) {
		for (ProviderRoute route : ProviderRoute.values()) {
			emitValue(metric, route, stage, outcome, reason, state, value);
		}
	}

	private void emitTaskValue(String metric, ProviderRoute route, long value) {
		emitValue(metric, route, "KAKAO", "SUCCEEDED", "NONE", "COMPLETED", value);
	}

	private void emitResidual(String metric, ProviderRoute route, long value) {
		emitValue(metric, route, "TERMINAL", "CANCELLED", "REQUEST_CANCELLED",
				"DRAINED", value);
	}

	private static void requireBounded(long value, long maximum, String field) {
		requireNonnegative(value, field);
		if (value > maximum) {
			throw new IllegalStateException(field + " bound exceeded");
		}
	}

	private static void requireNonnegative(long value, String field) {
		if (value < 0) {
			throw new IllegalArgumentException(field + " must be nonnegative");
		}
	}

	private record RequestWaiter(RequestAdmissionCommand command) {
	}

	private record StageWaiter(RequestLease request, StageAdmissionCommand command) {
	}

    @Override public AdmissionLease requireDayRecommendation(java.util.UUID admissionId) {
        synchronized (monitor) {
            return activeRequests.stream().filter(r -> r.route == ProviderRoute.DAY_RECOMMENDATION
                && r.admissionId.equals(admissionId) && !r.shutdownRequested
                && !r.cancellation.isCancelled() && r.deadlineNanos - nanoTime.getAsLong() > 0)
                .findFirst().orElseThrow(() -> new IllegalStateException("inactive day recommendation admission"));
        }
    }

	private final class RequestLease implements AdmissionLease {
        private final java.util.UUID admissionId = java.util.UUID.randomUUID();
        @Override public java.util.UUID admissionId() { return admissionId; }

		private final ProviderRoute route;
		private final RequestAdmissionCommand.CallBudgetPolicy callBudgetPolicy;
        private final RequestAdmissionCommand.SourceAcquisitionPolicy sourceAcquisitionPolicy;
        private final CancellationSignal cancellation;
        private boolean directSourceVerified;
        private boolean validatedSourceCacheBypass;
        private boolean sourceOcrOpen;
        private boolean sourceOcrAfterLookup;
        private boolean sourceOcrStageClaimed;
		private final long deadlineNanos;
		private final Thread requestOwner = Thread.currentThread();
		private boolean active = true;
		private ProviderStage currentStage;
        private NaverDiscoveryMode discoveryMode;
		private ProviderStage lastStage;
		private int activeStageCount;
		private boolean apifyCleanupTerminal;
		private boolean shutdownRequested;
		private long taskPending;
		private long taskLogical;
		private long taskActive;
		private final java.util.List<ProviderStageLease> activeStageLeases =
				new java.util.ArrayList<>();
		private final Map<ProviderStage, Integer> calls = new EnumMap<>(ProviderStage.class);

		private RequestLease(ProviderRoute route, long deadlineNanos, RequestAdmissionCommand.CallBudgetPolicy callBudgetPolicy,
                RequestAdmissionCommand.SourceAcquisitionPolicy sourceAcquisitionPolicy, CancellationSignal cancellation) {
            this.sourceAcquisitionPolicy = sourceAcquisitionPolicy;
            this.cancellation = cancellation;
			this.route = route;
			this.callBudgetPolicy = callBudgetPolicy;
			this.deadlineNanos = deadlineNanos;
			for (ProviderStage stage : ProviderStage.values()) {
				this.calls.put(stage, 0);
			}
		}

        private boolean directSourcePolicy() {
            return this.sourceAcquisitionPolicy != RequestAdmissionCommand.SourceAcquisitionPolicy.APIFY_ONLY;
        }
        private boolean youtubeSource() {
            return this.sourceAcquisitionPolicy == RequestAdmissionCommand.SourceAcquisitionPolicy.YOUTUBE_ASK;
        }
        private boolean sourceVerified() {
            return this.directSourceVerified && this.calls.get(ProviderStage.APIFY) == 0
                    || this.apifyCleanupTerminal && this.calls.get(ProviderStage.APIFY) == 1;
        }

        private boolean recommendation() { return route==ProviderRoute.RECOMMENDATION||route==ProviderRoute.RECOMMENDATION_EMBEDDING||route==ProviderRoute.DAY_RECOMMENDATION; }
        private boolean sourceRecovery() {
            return callBudgetPolicy == RequestAdmissionCommand.CallBudgetPolicy.NAVER_SOURCE_RECOVERY_V1;
        }
        private boolean neutralEnrichment() {
            return callBudgetPolicy == RequestAdmissionCommand.CallBudgetPolicy.NAVER_DIRECT_ENRICHMENT_V1;
        }
        private int enrichmentModelCap() {
            return callBudgetPolicy == RequestAdmissionCommand.CallBudgetPolicy.LEGACY ? 9 : 10;
        }
        private int enrichmentTotalCap() {
            return callBudgetPolicy == RequestAdmissionCommand.CallBudgetPolicy.LEGACY ? 15 : 16;
        }
        private int enrichmentStageCap(ProviderStage stage) {
            return switch (stage) {
                case TAVILY -> neutralEnrichment() ? 5 : 6;
                case GEMINI -> enrichmentModelCap();
                case NAVER_DIRECT_HTTP -> neutralEnrichment() ? 1 : 0;
                default -> 0;
            };
        }

		@Override
		public ProviderRoute route() {
			return this.route;
		}

		@Override
		public boolean isActive() {
			synchronized (monitor) {
				return this.active;
			}
		}

		@Override
		public boolean isCancellationRequested() {
			synchronized (monitor) {
				return this.shutdownRequested;
			}
		}

		@Override
		public long deadlineNanos() {
			return this.deadlineNanos;
		}

		@Override
		public void close() {
			synchronized (monitor) {
				if (!this.active) {
					return;
				}
				boolean hasStageWaiter = stageWaiters.values().stream()
						.flatMap(Deque::stream)
						.anyMatch(waiter -> waiter.request == this);
				if (hasStageWaiter) {
					throw new IllegalStateException(
							"request lease closed with a provider waiter");
				}
				if (this.currentStage != null || this.activeStageCount != 0) {
					throw new IllegalStateException("request lease closed with an active provider stage");
				}
				if (this.taskPending != 0 || this.taskLogical != 0 || this.taskActive != 0) {
					throw new IllegalStateException("request lease closed with task residual");
				}
				this.active = false;
				admitted--;
				activeRequests.remove(this);
				for (ProviderStage stage : ProviderStage.values()) {
                    if (stage == ProviderStage.NAVER_DIRECT_HTTP && !neutralEnrichment()) continue;
                    if (discoveryStage(stage) && this.discoveryMode == null) continue;
                    if (this.discoveryMode != null && (stage == ProviderStage.KAKAO || stage == ProviderStage.TAVILY)) continue;
					// Preserve the existing routes' APIFY/GEMINI/KAKAO ledger verbatim.
					if (this.route == ProviderRoute.PLACE_ENRICHMENT
							? stage == ProviderStage.APIFY || stage == ProviderStage.KAKAO
							: stage == ProviderStage.TAVILY) {
						continue;
					}
					emitValue("pinpop.provider.concurrency.request.calls", this.route,
							stage.name(), "SUCCEEDED", "NONE", "COMPLETED",
							this.calls.get(stage));
				}
				emitGlobalCurrent("pinpop.provider.concurrency.admission.active",
						"ADMISSION", "SUCCEEDED", "NONE", "RELEASED", admitted);
				monitor.notifyAll();
			}
		}
	}

	private final class ProviderStageLease implements StageLease {

		private final RequestLease request;
		private final ProviderStage stage;
		private final long started;
		private boolean active = true;
		private String outcome = "SUCCEEDED";
		private String reason = "PROVIDER_TERMINAL";
		private Thread executionOwner;
		private boolean executionBound;
		private boolean dispatched;

		private ProviderStageLease(RequestLease request, ProviderStage stage, long started) {
			this.request = request;
			this.stage = stage;
			this.started = started;
		}

		@Override
		public ProviderStage stage() {
			return this.stage;
		}

		@Override
		public boolean isActive() {
			synchronized (monitor) {
				return this.active;
			}
		}

		@Override
		public void bindExecutionOwner() {
			synchronized (monitor) {
				if (!this.active || !this.request.active
						|| !this.request.activeStageLeases.contains(this)) {
					throw new IllegalStateException("provider execution owner requires an active stage");
				}
				if (shuttingDown || this.request.shutdownRequested) {
					throw new CancellationException();
				}
				if (this.executionOwner != null) {
					throw new IllegalStateException("provider execution owner must bind exactly once");
				}
				this.executionOwner = Thread.currentThread();
				this.executionBound = true;
			}
		}

		@Override
		public void recordDispatch(int callOrdinal) {
			BoundedProviderConcurrencyCoordinator.this.recordProviderDispatch(this, callOrdinal);
		}

		@Override
		public void complete(String nextOutcome, String nextReason) {
			synchronized (monitor) {
				if (!this.active) {
					throw new IllegalStateException("provider stage already released");
				}
				this.outcome = Objects.requireNonNull(nextOutcome, "outcome");
				this.reason = Objects.requireNonNull(nextReason, "reason");
			}
		}

		@Override
		public void close() {
			synchronized (monitor) {
				if (!this.active) {
					return;
				}
				if (!this.request.active || this.request.discoveryMode == null && this.request.currentStage != this.stage) {
					throw new IllegalStateException("provider stage lease ownership drift");
				}
				if (this.stage == ProviderStage.APIFY
						&& this.request.calls.get(ProviderStage.APIFY) == 1
						&& !this.request.apifyCleanupTerminal) {
					throw new IllegalStateException(
							"Apify permit cannot release before cleanup terminal");
				}
				this.active = false;
				this.request.activeStageLeases.remove(this);
				this.request.activeStageCount--;
				if (this.request.activeStageCount == 0) {
					this.request.currentStage = null;
					this.request.lastStage = this.stage;
				}
				stageActive.put(this.stage, stageActive.get(this.stage) - 1);
				emitDuration("pinpop.provider.concurrency.stage.execution", this.request.route,
						this.stage.name(), this.outcome, this.reason, "COMPLETED",
						this.started);
				emitDuration("pinpop.provider.concurrency.stage.terminal", this.request.route,
						this.stage.name(), this.outcome, this.reason, "RELEASED",
						this.started);
				emitGlobalCurrent("pinpop.provider.concurrency.stage.inflight",
						this.stage.name(), this.outcome, this.reason, "RELEASED",
						stageActive.get(this.stage));
				monitor.notifyAll();
			}
		}
	}
}
