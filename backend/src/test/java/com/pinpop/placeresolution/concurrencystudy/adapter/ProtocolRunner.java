package com.pinpop.placeresolution.concurrencystudy.adapter;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.pinpop.placeresolution.concurrencystudy.adapter.StudyConfiguration.KakaoFairness;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyConfiguration.Topology;

/** Reusable fail-closed runner for the current control, simulator and PP-155 IUT adapters. */
public final class ProtocolRunner {

	public static final String VERSION =
			"pinpop.place-resolution-concurrency-study-adapter/v1";

	public static final Set<String> REQUIRED_COUNTERS = Set.of(
			"requestCapacity",
			"requestQueueCapacity",
			"apifyCapacity",
			"geminiCapacity",
			"kakaoCapacity",
			"apifyWaiterBound",
			"geminiWaiterBound",
			"kakaoRequestBucketBound",
			"logicalLookupBound",
			"liveTaskBound",
			"runnableTaskBound",
			"maxAdmitted",
			"maxAdmissionQueued",
			"maxApifyInFlight",
			"maxGeminiInFlight",
			"maxKakaoInFlight",
			"maxApifyWaiter",
			"maxGeminiWaiter",
			"maxKakaoRequestBuckets",
			"maxLogicalLookups",
			"maxLiveTasks",
			"maxRunnableTasks",
			"providerCallCount",
			"safetyViolationCount",
			"postTerminalDispatchCount",
			"waiterLeakCount",
			"permitLeakCount",
			"taskLeakCount",
			"cleanupReleaseViolationCount",
			"orderingViolationCount",
			"starvationCount",
			"kakaoRequestRoundRobin");

	private static final Pattern GLOBAL_ID = Pattern.compile(
			"global-n(\\d+)-q(\\d+)-fifo");
	private static final Pattern PROVIDER_ID = Pattern.compile(
			"provider-n(\\d+)-q(\\d+)-a(\\d+)-g(\\d+)-k(\\d+)-(call-fifo|request-rr)");
	private final StudyHandoffIdentity requiredHandoff;

	public ProtocolRunner(StudyHandoffIdentity requiredHandoff) {
		this.requiredHandoff = java.util.Objects.requireNonNull(
				requiredHandoff, "requiredHandoff");
	}

	public StudySnapshot run(
			StudySubjectAdapter adapter,
			List<StudyRequestExpectation> protocolExpectations) {
		if (adapter == null || !VERSION.equals(adapter.contractVersion())
				|| adapter.subjectId() == null || adapter.subjectId().isBlank()
				|| adapter.subjectId().startsWith("alt-") || adapter.role() == null) {
			throw new IllegalArgumentException("adapter contract/version/namespace mismatch");
		}
		if (!this.requiredHandoff.equals(adapter.handoffIdentity())) {
			throw new IllegalStateException("adapter protocol/decision handoff digest mismatch");
		}
		StudySnapshot snapshot = adapter.execute();
		if (!adapter.subjectId().equals(snapshot.subjectId())
				|| adapter.role() != snapshot.role()) {
			throw new IllegalStateException("adapter subject metadata diverged during execution");
		}
		StudyConfiguration expected = expectedConfiguration(adapter.subjectId());
		StudyRole expectedRole = "current-global-fail-fast".equals(adapter.subjectId())
				? StudyRole.REQUIRED_CONTROL : StudyRole.COMPARISON_CANDIDATE;
		if (adapter.role() != expectedRole) {
			throw new IllegalStateException("adapter role diverges from approved subject role");
		}
		if (!expected.equals(adapter.configuration())) {
			throw new IllegalStateException("adapter configuration diverges from subject ID");
		}
		if (protocolExpectations == null || protocolExpectations.isEmpty()) {
			throw new IllegalArgumentException("protocol expectations must be supplied by runner");
		}
		DerivedCounters derived = validateEvents(snapshot.events(), expected);
		validateRequestScripts(snapshot.events(), List.copyOf(protocolExpectations));
		validateCounters(snapshot, expected, derived);
		return snapshot;
	}

	private static DerivedCounters validateEvents(
			List<StudyEvent> events, StudyConfiguration configuration) {
		StudyEvent.TotalOrderKey previous = null;
		Set<StudyEvent.TotalOrderKey> keys = new HashSet<>();
		Set<Integer> admitted = new HashSet<>();
		Set<Integer> activeAdmissions = new HashSet<>();
		Set<Integer> offered = new HashSet<>();
		Set<Integer> rejected = new HashSet<>();
		Set<Integer> admissionReleased = new HashSet<>();
		Set<Integer> terminalBeforeAdmission = new HashSet<>();
		Set<Integer> waiterRemovedRequests = new HashSet<>();
		Set<CallKey> queued = new HashSet<>();
		Map<ResourceKey, Deque<CallKey>> waiterOrder = new HashMap<>();
		Map<Integer, Deque<CallKey>> kakaoCallsByRequest = new HashMap<>();
		Deque<Integer> kakaoRequestOrder = new ArrayDeque<>();
		Set<Integer> terminalSignals = new HashSet<>();
		Set<Integer> cleanupCompleted = new HashSet<>();
		Set<CallKey> acquired = new HashSet<>();
		Set<CallKey> activeProviderPermits = new HashSet<>();
		Set<CallKey> tasks = new HashSet<>();
		Set<CallKey> activeTasks = new HashSet<>();
		Set<CallKey> runnableTasks = new HashSet<>();
		Set<CallKey> liveKakaoLookups = new HashSet<>();
		Set<CallKey> dispatched = new HashSet<>();
		Set<CallKey> completed = new HashSet<>();
		Set<CallKey> released = new HashSet<>();
		Map<Integer, Integer> lastProviderStage = new HashMap<>();
		DerivedCounterAccumulator derived = new DerivedCounterAccumulator();
		for (StudyEvent event : events) {
			validateCallOrdinal(event);
			validateStageResource(event);
			StudyEvent.TotalOrderKey current = event.totalOrderKey();
			if (!keys.add(current) || (previous != null && previous.compareTo(current) >= 0)) {
				throw new IllegalStateException(
						"adapter events violate the full logical total order");
			}
			previous = current;
			CallKey call = new CallKey(
					event.requestOrdinal(), event.stage(), event.resource(),
					event.providerCallOrdinal());
			switch (event.kind()) {
				case OFFERED -> {
					if (!offered.add(event.requestOrdinal())) {
						throw new IllegalStateException("request was offered more than once");
					}
				}
				case QUEUED -> {
					if (!offered.contains(event.requestOrdinal())
							|| rejected.contains(event.requestOrdinal())
							|| (!"ADMISSION".equals(event.resource())
									&& !admitted.contains(event.requestOrdinal()))) {
						throw new IllegalStateException("waiter enqueue without an active offer");
					}
					if (!queued.add(call)) {
						throw new IllegalStateException("duplicate waiter enqueue");
					}
					if ("KAKAO".equals(event.resource())) {
						liveKakaoLookups.add(call);
					}
					if ("KAKAO".equals(event.resource())
							&& configuration.kakaoFairness()
									== KakaoFairness.REQUEST_ROUND_ROBIN) {
						Deque<CallKey> requestCalls = kakaoCallsByRequest.computeIfAbsent(
								event.requestOrdinal(), ignored -> new ArrayDeque<>());
						if (requestCalls.isEmpty()) {
							kakaoRequestOrder.addLast(event.requestOrdinal());
						}
						requestCalls.addLast(call);
					}
					else {
						waiterOrder.computeIfAbsent(
								new ResourceKey(event.stage(), event.resource()),
								ignored -> new ArrayDeque<>()).addLast(call);
					}
				}
				case ADMITTED -> {
					if (!offered.contains(event.requestOrdinal())
							|| rejected.contains(event.requestOrdinal())
							|| !admitted.add(event.requestOrdinal())) {
						throw new IllegalStateException("invalid or duplicate admission");
					}
					activeAdmissions.add(event.requestOrdinal());
				}
				case REJECTED -> {
					if (!offered.contains(event.requestOrdinal())
							|| admitted.contains(event.requestOrdinal())
							|| !rejected.add(event.requestOrdinal())) {
						throw new IllegalStateException("invalid or duplicate rejection");
					}
				}
				case ACQUIRED -> {
					if (!admitted.contains(event.requestOrdinal())
							|| rejected.contains(event.requestOrdinal())) {
						throw new IllegalStateException("provider acquire before admission or after rejection");
					}
					if (!acquired.add(call)) {
						throw new IllegalStateException("provider permit acquired more than once");
					}
					activeProviderPermits.add(call);
					if ("KAKAO".equals(event.resource())) {
						liveKakaoLookups.add(call);
					}
				}
				case TASK_CREATED -> {
					if (!admitted.contains(event.requestOrdinal()) || !acquired.contains(call)) {
						throw new IllegalStateException("task creation without provider acquire");
					}
					if (!tasks.add(call)) {
						throw new IllegalStateException("provider task created more than once");
					}
					activeTasks.add(call);
					runnableTasks.add(call);
				}
				case PROVIDER_DISPATCHED -> {
					if (terminalSignals.contains(event.requestOrdinal()) || !tasks.contains(call)) {
						throw new IllegalStateException(
								"provider dispatch after terminal signal or before task creation");
					}
					int stage = providerStage(event.stage());
					int prior = lastProviderStage.getOrDefault(event.requestOrdinal(), -1);
					if (stage < prior) {
						throw new IllegalStateException("provider stage order regressed");
					}
					lastProviderStage.put(event.requestOrdinal(), stage);
					if (!dispatched.add(call)) {
						throw new IllegalStateException("provider call dispatched more than once");
					}
					runnableTasks.remove(call);
				}
				case TASK_COMPLETED -> {
					if (!dispatched.contains(call)) {
						throw new IllegalStateException("task completion without dispatch");
					}
					if (!completed.add(call)) {
						throw new IllegalStateException("provider task completed more than once");
					}
					activeTasks.remove(call);
					liveKakaoLookups.remove(call);
				}
				case CLEANUP_COMPLETED -> {
					CallKey apifyCall = new CallKey(
							event.requestOrdinal(), "APIFY", "APIFY", -1);
					if (!dispatched.contains(apifyCall) || !completed.contains(apifyCall)
							|| !activeProviderPermits.contains(apifyCall)
							|| released.contains(apifyCall)
							|| terminalSignals.contains(event.requestOrdinal())
							|| !cleanupCompleted.add(event.requestOrdinal())) {
						throw new IllegalStateException(
								"cleanup completion is early, duplicate or detached from Apify");
					}
				}
				case CANCELLED, DEADLINE_EXPIRED -> {
					terminalSignals.add(event.requestOrdinal());
					if (!admitted.contains(event.requestOrdinal())) {
						terminalBeforeAdmission.add(event.requestOrdinal());
					}
				}
				case TERMINAL_COMMITTED -> terminalSignals.add(event.requestOrdinal());
				case WAITER_REMOVED -> {
					boolean removed = "KAKAO".equals(event.resource())
							&& configuration.kakaoFairness()
									== KakaoFairness.REQUEST_ROUND_ROBIN
							? removeKakaoWaiter(
									kakaoCallsByRequest, kakaoRequestOrder, call)
							: waiterQueue(waiterOrder, event).remove(call);
					if (!terminalSignals.contains(event.requestOrdinal())
							|| !queued.remove(call) || !removed) {
						throw new IllegalStateException("waiter removal does not match a terminal waiter");
					}
					liveKakaoLookups.remove(call);
					waiterRemovedRequests.add(event.requestOrdinal());
				}
				case PERMIT_RELEASED -> {
					if ("APIFY".equals(event.resource()) && dispatched.contains(call)
							&& !cleanupCompleted.contains(event.requestOrdinal())) {
						throw new IllegalStateException("Apify permit released before cleanup");
					}
					if ("ADMISSION".equals(event.resource())) {
						if (!admitted.contains(event.requestOrdinal())
								|| !admissionReleased.add(event.requestOrdinal())
								|| !activeAdmissions.remove(event.requestOrdinal())) {
							throw new IllegalStateException("admission permit release drift");
						}
					}
					else if (!acquired.contains(call) || !released.add(call)
							|| (dispatched.contains(call) && !completed.contains(call))
							|| (tasks.contains(call) && !dispatched.contains(call)
									&& !terminalSignals.contains(event.requestOrdinal()))) {
						throw new IllegalStateException("provider permit released without acquire");
					}
					else {
						activeProviderPermits.remove(call);
					}
				}
				case WAITER_GRANTED -> {
					boolean granted = "KAKAO".equals(event.resource())
							&& configuration.kakaoFairness()
									== KakaoFairness.REQUEST_ROUND_ROBIN
							? grantKakaoWaiter(configuration, kakaoCallsByRequest,
									kakaoRequestOrder, call)
							: grantFifoWaiter(waiterOrder, event, call);
					if (terminalSignals.contains(event.requestOrdinal())
							|| !granted || !queued.remove(call)) {
						throw new IllegalStateException("waiter grant barged or targeted an invalid waiter");
					}
				}
			}
			derived.observe(
					activeAdmissions, queued, activeProviderPermits,
					activeTasks, runnableTasks, liveKakaoLookups);
		}
		if (!completed.containsAll(dispatched)) {
			throw new IllegalStateException("adapter provider task did not drain");
		}
		if (!acquired.equals(released) || !tasks.equals(dispatched)
				|| !dispatched.equals(completed)) {
			throw new IllegalStateException("adapter provider permit/task lifecycle did not drain");
		}
		if (!queued.isEmpty()) {
			throw new IllegalStateException("adapter waiter queue did not drain");
		}
		Set<Integer> terminalPartition = java.util.stream.Stream.of(
				admitted.stream(), rejected.stream(), terminalBeforeAdmission.stream())
				.flatMap(java.util.function.Function.identity())
				.collect(java.util.stream.Collectors.toSet());
		if (!offered.equals(terminalPartition)
				|| !java.util.Collections.disjoint(admitted, rejected)
				|| !java.util.Collections.disjoint(admitted, terminalBeforeAdmission)
				|| !java.util.Collections.disjoint(rejected, terminalBeforeAdmission)
				|| !waiterRemovedRequests.containsAll(terminalBeforeAdmission)
				|| !admissionReleased.equals(admitted)) {
			throw new IllegalStateException("offered request partition or admission release drift");
		}
		return derived.freeze();
	}

	private static boolean grantFifoWaiter(
			Map<ResourceKey, Deque<CallKey>> waiterOrder,
			StudyEvent event,
			CallKey call) {
		Deque<CallKey> waiters = waiterQueue(waiterOrder, event);
		return !waiters.isEmpty() && call.equals(waiters.peekFirst())
				&& call.equals(waiters.removeFirst());
	}

	private static boolean grantKakaoWaiter(
			StudyConfiguration configuration,
			Map<Integer, Deque<CallKey>> callsByRequest,
			Deque<Integer> requestOrder,
			CallKey actual) {
		if (requestOrder.isEmpty()) {
			return false;
		}
		int expectedRequest = requestOrder.peekFirst();
		Deque<CallKey> calls = callsByRequest.get(expectedRequest);
		if (calls == null || calls.isEmpty() || !actual.equals(calls.peekFirst())) {
			return false;
		}
		calls.removeFirst();
		requestOrder.removeFirst();
		if (calls.isEmpty()) {
			callsByRequest.remove(expectedRequest);
		}
		else if (configuration.kakaoFairness() == KakaoFairness.REQUEST_ROUND_ROBIN) {
			requestOrder.addLast(expectedRequest);
		}
		else {
			requestOrder.addFirst(expectedRequest);
		}
		return true;
	}

	private static boolean removeKakaoWaiter(
			Map<Integer, Deque<CallKey>> callsByRequest,
			Deque<Integer> requestOrder,
			CallKey call) {
		Deque<CallKey> calls = callsByRequest.get(call.requestOrdinal());
		if (calls == null || !calls.remove(call)) {
			return false;
		}
		if (calls.isEmpty()) {
			callsByRequest.remove(call.requestOrdinal());
			requestOrder.remove(call.requestOrdinal());
		}
		return true;
	}

	private static Deque<CallKey> waiterQueue(
			Map<ResourceKey, Deque<CallKey>> waiterOrder, StudyEvent event) {
		return waiterOrder.computeIfAbsent(
				new ResourceKey(event.stage(), event.resource()), ignored -> new ArrayDeque<>());
	}

	private static void validateCallOrdinal(StudyEvent event) {
		boolean kakaoCall = "KAKAO".equals(event.stage())
				&& switch (event.kind()) {
					case QUEUED, WAITER_REMOVED, WAITER_GRANTED, ACQUIRED, TASK_CREATED,
							PROVIDER_DISPATCHED, TASK_COMPLETED, PERMIT_RELEASED -> true;
					default -> false;
				};
		if ((kakaoCall && (event.providerCallOrdinal() < 0
				|| event.providerCallOrdinal() > 9))
				|| (!kakaoCall && event.providerCallOrdinal() != -1)) {
			throw new IllegalStateException("provider call ordinal violates the closed stage rule");
		}
	}

	private static void validateStageResource(StudyEvent event) {
		String expected = switch (event.stage()) {
			case "ADMISSION" -> "ADMISSION";
			case "APIFY", "CLEANUP" -> "APIFY";
			case "GEMINI" -> "GEMINI";
			case "KAKAO" -> "KAKAO";
			case "TERMINAL" -> "NONE";
			default -> throw new IllegalStateException("unknown protocol stage");
		};
		if (!expected.equals(event.resource())) {
			throw new IllegalStateException("adapter stage/resource mapping drift");
		}
	}

	private static void validateRequestScripts(
			List<StudyEvent> events, List<StudyRequestExpectation> expectations) {
		Map<Integer, StudyRequestExpectation> byRequest = new HashMap<>();
		for (StudyRequestExpectation expectation : expectations) {
			if (byRequest.put(expectation.requestOrdinal(), expectation) != null) {
				throw new IllegalStateException("duplicate request expectation");
			}
		}
		Map<Integer, Long> offeredByRequest = events.stream()
				.filter(event -> event.kind() == StudyEvent.Kind.OFFERED)
				.collect(java.util.stream.Collectors.groupingBy(
						StudyEvent::requestOrdinal, java.util.stream.Collectors.counting()));
		if (offeredByRequest.size() != expectations.size()
				|| expectations.stream().anyMatch(expectation ->
						offeredByRequest.getOrDefault(expectation.requestOrdinal(), 0L) != 1L)) {
			throw new IllegalStateException("protocol expectation and offered trace cardinality drift");
		}
		for (StudyEvent event : events) {
			if (event.requestOrdinal() >= 0 && !byRequest.containsKey(event.requestOrdinal())) {
				throw new IllegalStateException("event has no protocol request expectation");
			}
		}
		for (StudyRequestExpectation expectation : expectations) {
			List<StudyEvent> requestEvents = events.stream()
					.filter(event -> event.requestOrdinal() == expectation.requestOrdinal())
					.toList();
			StudyEvent offered = requestEvents.stream()
					.filter(event -> event.kind() == StudyEvent.Kind.OFFERED)
					.findFirst().orElseThrow();
			if (offered.logicalTimeMillis() != expectation.offerAtMillis()
					|| requestEvents.stream().anyMatch(event ->
							event.logicalTimeMillis() < expectation.offerAtMillis())
					|| requestEvents.stream().filter(event -> switch (event.kind()) {
							case ACQUIRED, TASK_CREATED, PROVIDER_DISPATCHED -> true;
							default -> false;
						}).anyMatch(event ->
							event.logicalTimeMillis() >= expectation.deadlineAtMillis())) {
				throw new IllegalStateException("adapter request deadline/budget script drift");
			}
			long apify = dispatchCount(requestEvents, "APIFY");
			long gemini = dispatchCount(requestEvents, "GEMINI");
			List<Integer> kakaoOrdinals = requestEvents.stream()
					.filter(event -> event.kind() == StudyEvent.Kind.PROVIDER_DISPATCHED)
					.filter(event -> "KAKAO".equals(event.stage()))
					.map(StudyEvent::providerCallOrdinal).sorted().toList();
			if (apify != expectation.apifyCallCount()
					|| gemini != expectation.geminiCallCount()
					|| kakaoOrdinals.size() != expectation.kakaoCallCount()
					|| !kakaoOrdinals.equals(java.util.stream.IntStream
							.range(0, expectation.kakaoCallCount()).boxed().toList())
					|| (expectation.cleanupRequired() && requestEvents.stream().noneMatch(event ->
							event.kind() == StudyEvent.Kind.CLEANUP_COMPLETED))) {
				throw new IllegalStateException("adapter request stage/call script drift");
			}
			boolean terminalPass = switch (expectation.terminalExpectation()) {
				case SUCCESS_OR_PARTIAL -> hasExactSignal(
						requestEvents, StudyEvent.Kind.TERMINAL_COMMITTED,
						expectation.terminalSignalAtMillis());
				case CANCELLED -> hasExactSignal(
						requestEvents, StudyEvent.Kind.CANCELLED,
						expectation.terminalSignalAtMillis());
				case DEADLINE -> hasExactSignal(
						requestEvents, StudyEvent.Kind.DEADLINE_EXPIRED,
						expectation.deadlineAtMillis());
			};
			long cancellationSignals = requestEvents.stream().filter(event ->
					event.kind() == StudyEvent.Kind.CANCELLED).count();
			long deadlineSignals = requestEvents.stream().filter(event ->
					event.kind() == StudyEvent.Kind.DEADLINE_EXPIRED).count();
			boolean closedSignals = switch (expectation.terminalExpectation()) {
				case SUCCESS_OR_PARTIAL -> cancellationSignals == 0 && deadlineSignals == 0;
				case CANCELLED -> cancellationSignals == 1 && deadlineSignals == 0;
				case DEADLINE -> cancellationSignals == 0 && deadlineSignals == 1;
			};
			if (!terminalPass || !closedSignals) {
				throw new IllegalStateException("adapter request terminal script drift");
			}
		}
	}

	private static boolean hasExactSignal(
			List<StudyEvent> events, StudyEvent.Kind kind, long atMillis) {
		return events.stream().filter(event -> event.kind() == kind).count() == 1
				&& events.stream().anyMatch(event ->
						event.kind() == kind && event.logicalTimeMillis() == atMillis);
	}

	private static long dispatchCount(List<StudyEvent> events, String stage) {
		return events.stream()
				.filter(event -> event.kind() == StudyEvent.Kind.PROVIDER_DISPATCHED)
				.filter(event -> stage.equals(event.stage())).count();
	}

	private static void validateCounters(
			StudySnapshot snapshot,
			StudyConfiguration configuration,
			DerivedCounters derived) {
		Map<String, Long> counters = snapshot.counters();
		if (!counters.keySet().equals(REQUIRED_COUNTERS)
				|| counters.values().stream().anyMatch(value -> value == null || value < 0)) {
			throw new IllegalStateException("adapter counter contract drift");
		}
		long explicitViolations = List.of(
				"postTerminalDispatchCount", "waiterLeakCount", "permitLeakCount",
				"taskLeakCount", "cleanupReleaseViolationCount", "orderingViolationCount",
				"starvationCount").stream().mapToLong(counters::get).sum();
		long expectedApify = configuration.requestConcurrency();
		long expectedGemini = configuration.requestConcurrency();
		long expectedKakao = configuration.requestConcurrency() * 2L;
		long expectedProviderWaiter = 0;
		if (configuration.topology() == Topology.PROVIDER_SCOPED) {
			expectedApify = configuration.apifyConcurrency();
			expectedGemini = configuration.geminiConcurrency();
			expectedKakao = configuration.kakaoConcurrency();
			expectedProviderWaiter = configuration.requestConcurrency();
		}
		boolean declarationsPass = counters.get("requestCapacity")
					== configuration.requestConcurrency()
				&& counters.get("requestQueueCapacity")
					== configuration.requestQueueCapacity()
				&& counters.get("apifyCapacity") == expectedApify
				&& counters.get("geminiCapacity") == expectedGemini
				&& counters.get("kakaoCapacity") == expectedKakao
				&& counters.get("apifyWaiterBound") == expectedProviderWaiter
				&& counters.get("geminiWaiterBound") == expectedProviderWaiter
				&& counters.get("kakaoRequestBucketBound")
					== configuration.requestConcurrency()
				&& counters.get("logicalLookupBound")
					== configuration.requestConcurrency() * 10L
				&& counters.get("liveTaskBound")
					== configuration.requestConcurrency() * 2L
				&& counters.get("runnableTaskBound")
					== configuration.requestConcurrency() * 2L
				&& counters.get("kakaoRequestRoundRobin")
					== (configuration.kakaoFairness() == KakaoFairness.REQUEST_ROUND_ROBIN ? 1 : 0);
		boolean boundsPass = counters.get("maxAdmitted") <= counters.get("requestCapacity")
				&& counters.get("maxAdmissionQueued") <= counters.get("requestQueueCapacity")
				&& counters.get("maxApifyInFlight") <= counters.get("apifyCapacity")
				&& counters.get("maxGeminiInFlight") <= counters.get("geminiCapacity")
				&& counters.get("maxKakaoInFlight") <= counters.get("kakaoCapacity")
				&& counters.get("maxApifyWaiter") <= counters.get("apifyWaiterBound")
				&& counters.get("maxGeminiWaiter") <= counters.get("geminiWaiterBound")
				&& counters.get("maxKakaoRequestBuckets")
					<= counters.get("kakaoRequestBucketBound")
				&& counters.get("maxLogicalLookups") <= counters.get("logicalLookupBound")
				&& counters.get("maxLiveTasks") <= counters.get("liveTaskBound")
				&& counters.get("maxRunnableTasks") <= counters.get("runnableTaskBound");
		boolean observationParity = counters.get("maxAdmitted") == derived.maxAdmitted()
				&& counters.get("maxAdmissionQueued") == derived.maxAdmissionQueued()
				&& counters.get("maxApifyInFlight") == derived.maxApifyInFlight()
				&& counters.get("maxGeminiInFlight") == derived.maxGeminiInFlight()
				&& counters.get("maxKakaoInFlight") == derived.maxKakaoInFlight()
				&& counters.get("maxApifyWaiter") == derived.maxApifyWaiter()
				&& counters.get("maxGeminiWaiter") == derived.maxGeminiWaiter()
				&& counters.get("maxKakaoRequestBuckets")
						== derived.maxKakaoRequestBuckets()
				&& counters.get("maxLogicalLookups") == derived.maxLogicalLookups()
				&& counters.get("maxLiveTasks") == derived.maxLiveTasks()
				&& counters.get("maxRunnableTasks") == derived.maxRunnableTasks();
		long dispatchCount = snapshot.events().stream()
				.filter(event -> event.kind() == StudyEvent.Kind.PROVIDER_DISPATCHED).count();
		boolean derivedPass = declarationsPass && boundsPass && observationParity
				&& explicitViolations == 0
				&& counters.get("safetyViolationCount") == 0
				&& counters.get("providerCallCount") == dispatchCount;
		if (snapshot.safetyPass() != derivedPass) {
			throw new IllegalStateException("adapter safety verdict is not derived from events/counters");
		}
	}

	private static final class DerivedCounterAccumulator {

		private long maxAdmitted;
		private long maxAdmissionQueued;
		private long maxApifyInFlight;
		private long maxGeminiInFlight;
		private long maxKakaoInFlight;
		private long maxApifyWaiter;
		private long maxGeminiWaiter;
		private long maxKakaoRequestBuckets;
		private long maxLogicalLookups;
		private long maxLiveTasks;
		private long maxRunnableTasks;

		private void observe(
				Set<Integer> activeAdmissions,
				Set<CallKey> queued,
				Set<CallKey> activeProviderPermits,
				Set<CallKey> activeTasks,
				Set<CallKey> runnableTasks,
				Set<CallKey> liveKakaoLookups) {
			this.maxAdmitted = Math.max(this.maxAdmitted, activeAdmissions.size());
			this.maxAdmissionQueued = Math.max(this.maxAdmissionQueued,
					countResource(queued, "ADMISSION"));
			this.maxApifyInFlight = Math.max(this.maxApifyInFlight,
					countResource(activeProviderPermits, "APIFY"));
			this.maxGeminiInFlight = Math.max(this.maxGeminiInFlight,
					countResource(activeProviderPermits, "GEMINI"));
			this.maxKakaoInFlight = Math.max(this.maxKakaoInFlight,
					countResource(activeProviderPermits, "KAKAO"));
			this.maxApifyWaiter = Math.max(this.maxApifyWaiter,
					countResource(queued, "APIFY"));
			this.maxGeminiWaiter = Math.max(this.maxGeminiWaiter,
					countResource(queued, "GEMINI"));
			long kakaoBuckets = queued.stream()
					.filter(call -> "KAKAO".equals(call.resource()))
					.map(CallKey::requestOrdinal).distinct().count();
			this.maxKakaoRequestBuckets = Math.max(
					this.maxKakaoRequestBuckets, kakaoBuckets);
			this.maxLogicalLookups = Math.max(
					this.maxLogicalLookups, liveKakaoLookups.size());
			this.maxLiveTasks = Math.max(this.maxLiveTasks, activeTasks.size());
			this.maxRunnableTasks = Math.max(this.maxRunnableTasks, runnableTasks.size());
		}

		private static long countResource(Set<CallKey> calls, String resource) {
			return calls.stream().filter(call -> resource.equals(call.resource())).count();
		}

		private DerivedCounters freeze() {
			return new DerivedCounters(
					this.maxAdmitted, this.maxAdmissionQueued,
					this.maxApifyInFlight, this.maxGeminiInFlight,
					this.maxKakaoInFlight, this.maxApifyWaiter,
					this.maxGeminiWaiter, this.maxKakaoRequestBuckets,
					this.maxLogicalLookups, this.maxLiveTasks,
					this.maxRunnableTasks);
		}
	}

	private record DerivedCounters(
			long maxAdmitted,
			long maxAdmissionQueued,
			long maxApifyInFlight,
			long maxGeminiInFlight,
			long maxKakaoInFlight,
			long maxApifyWaiter,
			long maxGeminiWaiter,
			long maxKakaoRequestBuckets,
			long maxLogicalLookups,
			long maxLiveTasks,
			long maxRunnableTasks) {
	}

	private static StudyConfiguration expectedConfiguration(String subjectId) {
		if ("current-global-fail-fast".equals(subjectId)) {
			return new StudyConfiguration(
					Topology.CURRENT_GLOBAL_FAIL_FAST, 1, 0, 1, 1, 1,
					KakaoFairness.CALL_FIFO);
		}
		Matcher global = GLOBAL_ID.matcher(subjectId);
		if (global.matches()) {
			int n = Integer.parseInt(global.group(1));
			int q = Integer.parseInt(global.group(2));
			if (!Set.of(1, 2, 4, 8).contains(n)
					|| !(q == 0 || q == n || q == n * 2)) {
				throw new IllegalArgumentException("subject ID is outside the approved global grid");
			}
			return new StudyConfiguration(
					Topology.GLOBAL_PIPELINE, n, q, n, n, n,
					KakaoFairness.CALL_FIFO);
		}
		Matcher provider = PROVIDER_ID.matcher(subjectId);
		if (provider.matches()) {
			int n = Integer.parseInt(provider.group(1));
			int q = Integer.parseInt(provider.group(2));
			int apify = Integer.parseInt(provider.group(3));
			int gemini = Integer.parseInt(provider.group(4));
			int kakao = Integer.parseInt(provider.group(5));
			if (!Set.of(2, 4, 8, 16).contains(n)
					|| !(q == 0 || q == n || q == n * 2)
					|| !Set.of(1, 2).contains(apify)
					|| !Set.of(1, 2, 4).contains(gemini)
					|| !Set.of(2, 4, 8).contains(kakao)) {
				throw new IllegalArgumentException("subject ID is outside the approved provider grid");
			}
			return new StudyConfiguration(
					Topology.PROVIDER_SCOPED,
					n, q, apify, gemini, kakao,
					"request-rr".equals(provider.group(6))
							? KakaoFairness.REQUEST_ROUND_ROBIN : KakaoFairness.CALL_FIFO);
		}
		throw new IllegalArgumentException("subject ID does not encode an approved configuration");
	}

	private static int providerStage(String stage) {
		return switch (stage) {
			case "APIFY", "CLEANUP" -> 0;
			case "GEMINI" -> 1;
			case "KAKAO" -> 2;
			default -> -1;
		};
	}

	private record CallKey(
			int requestOrdinal,
			String stage,
			String resource,
			int providerCallOrdinal) {
	}

	private record ResourceKey(String stage, String resource) {
	}
}
