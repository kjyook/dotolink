package com.pinpop.placeresolution.concurrencystudy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/** Closed same-time cancellation/deadline/cleanup/grant/dispatch linearization fixtures. */
final class CancellationSafetyMatrix {

	private CancellationSafetyMatrix() {
	}

	static Result run(List<String> priority) {
		return run(
				priority, StudyProtocol.candidates().getFirst(),
				StudyProtocol.trace("cancel-deadline", 0));
	}

	static Result run(
			List<String> priority,
			StudyProtocol.Candidate candidate,
			List<StudyProtocol.RequestTrace> trace) {
		if (priority.size() != 12 || priority.stream().distinct().count() != 12) {
			throw new IllegalArgumentException("event priority must be a 12-entry closed set");
		}
		StudyProtocol.validateCancelDeadlineTrace(trace);
		Map<String, Integer> ordinal = new HashMap<>();
		for (int index = 0; index < priority.size(); index++) {
			ordinal.put(priority.get(index), index);
		}
		int violations = 0;
		Observations observations = new Observations(candidate);
		for (String state : StudyProtocol.CANCELLATION_STATES) {
			for (String triggerName : StudyProtocol.CANCELLATION_TRIGGERS) {
				String caseId = state + "|" + triggerName;
				StudyProtocol.RequestTrace occupant = trace.stream()
						.filter(request -> caseId.equals(request.blockId())
								&& "OCCUPANT".equals(request.memberId()))
						.findFirst().orElseThrow();
				StudyProtocol.RequestTrace target = trace.stream()
						.filter(request -> caseId.equals(request.blockId())
								&& "TARGET".equals(request.memberId()))
						.findFirst().orElseThrow();
				violations += executeCase(
						new MatrixCase(
								state, Trigger.valueOf(triggerName), occupant, target),
						ordinal, observations);
			}
		}
		violations += exactDeadlineTerminalFixture(ordinal);
		violations += explicitCancelBeatsSuccessFixture(ordinal);
		violations += fullTotalOrderFixture();
		int offeredRequests = trace.size();
		if (offeredRequests != observations.admittedCases
				+ observations.preAdmissionTerminalCases) {
			violations++;
		}
		if (observations.maxAdmitted > candidate.n()
				|| (candidate.topology() == StudyProtocol.Topology.PROVIDER_SCOPED
						&& (observations.maxApifyInFlight > candidate.apify()
								|| observations.maxGeminiInFlight > candidate.gemini()
								|| observations.maxKakaoInFlight > candidate.kakao()))) {
			violations++;
		}
		return new Result(
				StudyProtocol.CANCELLATION_STATES.size()
						* StudyProtocol.CANCELLATION_TRIGGERS.size() + 2,
				StudyProtocol.CANCELLATION_STATES.size(),
				StudyProtocol.CANCELLATION_STATES.size(),
				observations.admittedCases,
				observations.admittedTerminalCases,
				EventSimulator.percentile(observations.queueDepthSamples, 50),
				EventSimulator.percentile(observations.queueDepthSamples, 95),
				observations.maxQueueDepth,
				observations.maxAdmitted,
				observations.maxApifyInFlight,
				observations.maxGeminiInFlight,
				observations.maxKakaoInFlight,
				observations.maxProviderWaiter,
				observations.maxKakaoRequestBuckets,
				observations.maxLogicalLookups,
				observations.maxRunnableTasks,
				observations.maxLiveTasks,
				observations.apifyCallCount,
				observations.geminiCallCount,
				observations.kakaoCallCount,
				violations);
	}

	private static int executeCase(
			MatrixCase matrixCase,
			Map<String, Integer> priority,
			Observations observations) {
		String state = matrixCase.state;
		Trigger trigger = matrixCase.trigger;
		State model = new State(state);
		observations.observeInitial(matrixCase, model);
		PriorityQueue<Event> events = new PriorityQueue<>();
		Set<EventSimulator.EventKey> keys = new HashSet<>();
		String triggerType = trigger == Trigger.EXPLICIT_CANCEL
				? "EXPLICIT_CANCEL" : "DEADLINE_EXPIRE";
		int targetOrdinal = matrixCase.target.traceOrdinal();
		int occupantOrdinal = matrixCase.occupant.traceOrdinal();
		add(events, keys, event(priority, 100, triggerType, targetOrdinal, 5, 0, -1, 0));
		add(events, keys, event(priority, 100, "WAITER_REMOVE", targetOrdinal, 5, 0, -1, 0));
		add(events, keys, event(priority, 100, "EXISTING_WAITER_GRANT", occupantOrdinal, 1, 2, 0, 0));
		add(events, keys, event(priority, 100, "NEW_OFFER_ENQUEUE", targetOrdinal, 0, 1, -1, 0));
		add(events, keys, event(priority, 100, "ACQUIRE", targetOrdinal, 1, 2, 0, 0));
		add(events, keys, event(priority, 100, "TASK_CREATE", targetOrdinal, 1, 2, 0, 0));
		add(events, keys, event(priority, 100, "PROVIDER_DISPATCH", targetOrdinal, 1, 2, 0, 0));
		if (state.contains("DISPATCH") || state.equals("APIFY_CLEANUP")) {
			add(events, keys, event(priority, 101, "STAGE_TASK_COMPLETE", targetOrdinal, 1, 2, 0, 0));
		}
		if (state.startsWith("APIFY") && !state.equals("APIFY_WAIT")) {
			add(events, keys, event(priority, 102, "CLEANUP_COMPLETE", targetOrdinal, 2, 2, -1, 0));
			add(events, keys, event(priority, 102, "PERMIT_RELEASE", targetOrdinal, 2, 2, -1, 0));
		}
		else {
			add(events, keys, event(priority, 101, "PERMIT_RELEASE", targetOrdinal, 1, 2, 0, 0));
		}

		while (!events.isEmpty()) {
			Event current = events.remove();
			switch (current.type) {
				case "EXPLICIT_CANCEL" -> model.cancelled = true;
				case "DEADLINE_EXPIRE" -> model.deadlineExpired = true;
				case "STAGE_TASK_COMPLETE" -> model.inFlight = false;
				case "CLEANUP_COMPLETE" -> model.cleanupComplete = true;
				case "WAITER_REMOVE" -> {
					model.waiterRemoved = true;
					model.queued = false;
				}
				case "PERMIT_RELEASE" -> {
					if (state.startsWith("APIFY") && !state.equals("APIFY_WAIT")
							&& !model.cleanupComplete) {
						model.violations++;
					}
					model.permitHeld = false;
				}
				case "EXISTING_WAITER_GRANT" -> {
					if (!model.waiterRemoved || model.queued) {
						model.violations++;
					}
					model.existingGrantObserved = true;
				}
				case "NEW_OFFER_ENQUEUE" -> {
					if (!model.existingGrantObserved) {
						model.violations++;
					}
				}
				case "ACQUIRE", "TASK_CREATE", "PROVIDER_DISPATCH" -> {
					if (!(model.cancelled || model.deadlineExpired)) {
						model.violations++;
						if (current.type.equals("PROVIDER_DISPATCH")) {
							model.postTerminalDispatches++;
						}
					}
				}
				default -> { }
			}
			observations.observeTransition(model);
		}
		if (model.postTerminalDispatches != 0 || model.queued || model.permitHeld
				|| model.inFlight || (state.equals("EXECUTOR_SHUTDOWN") && !model.waiterRemoved)) {
			model.violations++;
		}
		return model.violations;
	}

	private static int exactDeadlineTerminalFixture(Map<String, Integer> priority) {
		List<Event> sorted = new ArrayList<>(List.of(
				event(priority, 200, "STAGE_TASK_COMPLETE", 0, 4, 4, 0, 0),
				event(priority, 200, "FINAL_TERMINAL_COMMIT", 0, 5, 0, -1, 0),
				event(priority, 200, "DEADLINE_EXPIRE", 0, 5, 0, -1, 0)));
		assertUniqueTotalOrderKeys(sorted.stream().map(Event::key).toList());
		java.util.Collections.sort(sorted);
		boolean terminal = false;
		boolean onTime = false;
		int violations = 0;
		for (Event current : sorted) {
			if (current.type.equals("FINAL_TERMINAL_COMMIT")) {
				terminal = true;
				onTime = true;
			}
			if (current.type.equals("DEADLINE_EXPIRE") && !terminal) {
				violations++;
			}
		}
		return onTime ? violations : violations + 1;
	}

	private static int explicitCancelBeatsSuccessFixture(Map<String, Integer> priority) {
		List<Event> sorted = new ArrayList<>(List.of(
				event(priority, 300, "EXPLICIT_CANCEL", 0, 5, 0, -1, 0),
				event(priority, 300, "STAGE_TASK_COMPLETE", 0, 4, 4, 0, 0),
				event(priority, 300, "FINAL_TERMINAL_COMMIT", 0, 5, 0, -1, 0)));
		assertUniqueTotalOrderKeys(sorted.stream().map(Event::key).toList());
		java.util.Collections.sort(sorted);
		boolean cancelled = false;
		boolean successCommitted = false;
		for (Event current : sorted) {
			if (current.type.equals("EXPLICIT_CANCEL")) {
				cancelled = true;
			}
			if (current.type.equals("FINAL_TERMINAL_COMMIT") && !cancelled) {
				successCommitted = true;
			}
		}
		return cancelled && !successCommitted ? 0 : 1;
	}

	private static int fullTotalOrderFixture() {
		List<EventSimulator.EventKey> reversed = List.of(
				new EventSimulator.EventKey(400, 9, 1, 0, 0, 0, 0),
				new EventSimulator.EventKey(400, 9, 0, 1, 0, 0, 0),
				new EventSimulator.EventKey(400, 9, 0, 0, 1, 0, 0),
				new EventSimulator.EventKey(400, 9, 0, 0, 0, 1, 0),
				new EventSimulator.EventKey(400, 9, 0, 0, 0, 0, 1),
				new EventSimulator.EventKey(400, 9, 0, 0, 0, 0, 0));
		assertUniqueTotalOrderKeys(reversed);
		List<EventSimulator.EventKey> sorted = new ArrayList<>(reversed);
		java.util.Collections.sort(sorted);
		return sorted.equals(List.of(
				new EventSimulator.EventKey(400, 9, 0, 0, 0, 0, 0),
				new EventSimulator.EventKey(400, 9, 0, 0, 0, 0, 1),
				new EventSimulator.EventKey(400, 9, 0, 0, 0, 1, 0),
				new EventSimulator.EventKey(400, 9, 0, 0, 1, 0, 0),
				new EventSimulator.EventKey(400, 9, 0, 1, 0, 0, 0),
				new EventSimulator.EventKey(400, 9, 1, 0, 0, 0, 0))) ? 0 : 1;
	}

	static void assertUniqueTotalOrderKeys(List<EventSimulator.EventKey> keys) {
		if (keys.size() != new HashSet<>(keys).size()) {
			throw new IllegalStateException("duplicate cancellation matrix total-order key");
		}
	}

	private static void add(
			PriorityQueue<Event> events,
			Set<EventSimulator.EventKey> keys,
			Event event) {
		if (!keys.add(event.key)) {
			throw new IllegalStateException("duplicate cancellation matrix total-order key");
		}
		events.add(event);
	}

	private static Event event(
			Map<String, Integer> priority,
			long time,
			String type,
			int requestTraceOrdinal,
			int stageOrdinal,
			int resourceOrdinal,
			int providerCallOrdinal,
			int stableEventOrdinal) {
		Integer priorityOrdinal = priority.get(type);
		if (priorityOrdinal == null) {
			throw new IllegalArgumentException("missing event priority " + type);
		}
		return new Event(type, new EventSimulator.EventKey(
				time, priorityOrdinal, requestTraceOrdinal, stageOrdinal, resourceOrdinal,
				providerCallOrdinal, stableEventOrdinal));
	}

	private enum Trigger {
		EXPLICIT_CANCEL,
		DEADLINE_ZERO
	}

	private record MatrixCase(
			String state,
			Trigger trigger,
			StudyProtocol.RequestTrace occupant,
			StudyProtocol.RequestTrace target) {
	}

	private record Event(String type, EventSimulator.EventKey key)
			implements Comparable<Event> {

		@Override
		public int compareTo(Event other) {
			return this.key.compareTo(other.key);
		}
	}

	private static final class State {

		private boolean queued = true;
		private boolean permitHeld = true;
		private boolean inFlight;
		private boolean cancelled;
		private boolean deadlineExpired;
		private boolean waiterRemoved;
		private boolean cleanupComplete;
		private boolean existingGrantObserved;
		private int postTerminalDispatches;
		private int violations;

		private State(String state) {
			this.inFlight = state.contains("DISPATCH") || state.equals("APIFY_CLEANUP");
		}
	}

	private static final class Observations {

		private final StudyProtocol.Candidate candidate;
		private final List<Long> queueDepthSamples = new ArrayList<>();
		private int admittedCases;
		private int admittedTerminalCases;
		private int preAdmissionTerminalCases;
		private int maxQueueDepth;
		private int maxAdmitted;
		private int maxApifyInFlight;
		private int maxGeminiInFlight;
		private int maxKakaoInFlight;
		private int maxProviderWaiter;
		private int maxKakaoRequestBuckets;
		private int maxLogicalLookups;
		private int maxRunnableTasks;
		private int maxLiveTasks;
		private int apifyCallCount;
		private int geminiCallCount;
		private int kakaoCallCount;

		private Observations(StudyProtocol.Candidate candidate) {
			this.candidate = candidate;
		}

		private void observeInitial(MatrixCase matrixCase, State model) {
			String state = matrixCase.state;
			boolean targetAdmitted = !"INITIAL_ADMISSION".equals(state);
			this.admittedCases += 1 + (targetAdmitted ? 1 : 0);
			this.admittedTerminalCases += 1 + (targetAdmitted ? 1 : 0);
			this.preAdmissionTerminalCases += targetAdmitted ? 0 : 1;
			int concurrentAdmitted = this.candidate.topology()
					== StudyProtocol.Topology.PROVIDER_SCOPED && targetAdmitted ? 2 : 1;
			this.maxAdmitted = Math.max(this.maxAdmitted, concurrentAdmitted);
			this.maxProviderWaiter = Math.max(
					this.maxProviderWaiter,
					this.candidate.topology() == StudyProtocol.Topology.PROVIDER_SCOPED
							&& ("APIFY_WAIT".equals(state) || "GEMINI_WAIT".equals(state))
									? 1 : 0);
			this.maxKakaoRequestBuckets = Math.max(
					this.maxKakaoRequestBuckets, "KAKAO_WAIT".equals(state) ? 1 : 0);
			this.maxLogicalLookups = Math.max(
					this.maxLogicalLookups, state.startsWith("KAKAO") ? 1 : 0);
			boolean dispatched = state.endsWith("_DISPATCH");
			this.maxRunnableTasks = Math.max(this.maxRunnableTasks, dispatched ? 1 : 0);
			this.maxLiveTasks = Math.max(this.maxLiveTasks,
					dispatched || "APIFY_CLEANUP".equals(state) ? 1 : 0);
			if ("APIFY_DISPATCH".equals(state) || "APIFY_CLEANUP".equals(state)) {
				this.maxApifyInFlight = 1;
				this.apifyCallCount++;
			}
			if ("GEMINI_DISPATCH".equals(state)) {
				this.maxGeminiInFlight = 1;
				this.geminiCallCount++;
			}
			if ("KAKAO_DISPATCH".equals(state)) {
				this.maxKakaoInFlight = 1;
				this.kakaoCallCount++;
			}
			observeTransition(model);
		}

		private void observeTransition(State model) {
			long queueDepth = model.queued && (this.candidate.q() > 0
					|| this.candidate.topology() == StudyProtocol.Topology.PROVIDER_SCOPED)
						? 1L : 0L;
			this.queueDepthSamples.add(queueDepth);
			this.maxQueueDepth = Math.max(this.maxQueueDepth, (int) queueDepth);
		}
	}

	record Result(
			int caseCount,
			int cancelledCases,
			int deadlineCases,
			int admittedCases,
			int admittedTerminalCases,
			Long queueDepthP50,
			Long queueDepthP95,
			int maxQueueDepth,
			int maxAdmitted,
			int maxApifyInFlight,
			int maxGeminiInFlight,
			int maxKakaoInFlight,
			int maxProviderWaiter,
			int maxKakaoRequestBuckets,
			int maxLogicalLookups,
			int maxRunnableTasks,
			int maxLiveTasks,
			int apifyCallCount,
			int geminiCallCount,
			int kakaoCallCount,
			int safetyViolationCount) {
	}
}
