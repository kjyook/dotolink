package com.pinpop.placeresolution.concurrencystudy;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.Candidate;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.KakaoFairness;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.Outcome;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.RequestTrace;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.Route;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.TimingProfile;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyEvent;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyRole;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudySnapshot;

/** Candidate-independent logical traces executed by a closed, total-ordered event scheduler. */
final class EventSimulator {

	MetricCell run(
			Candidate candidate,
			String scenario,
			TimingProfile profile,
			List<RequestTrace> trace,
			long observationWindowMillis) {
		if ("cancel-deadline".equals(scenario)) {
			return cancellationSafetyCell(candidate, trace);
		}
		Simulation simulation = new Simulation(
				candidate, scenario, profile, trace, observationWindowMillis,
				OrderingFault.NONE);
		return simulation.run();
	}

	MetricCell runWithOrderingFaultForTest(
			Candidate candidate,
			String scenario,
			TimingProfile profile,
			List<RequestTrace> trace,
			long observationWindowMillis,
			OrderingFault fault) {
		return new Simulation(
				candidate, scenario, profile, trace, observationWindowMillis, fault).run();
	}

	StudySnapshot studySnapshot(Candidate candidate) {
		List<RequestTrace> trace = List.of(StudyProtocol.steadyTrace(Route.PREVIEW, 0).getFirst());
		Simulation simulation = new Simulation(
				candidate, "steady-single", StudyProtocol.PROFILES.getFirst(), trace, 90_000,
				OrderingFault.NONE);
		MetricCell metric = simulation.run();
		boolean safetyPass = metric.safetyViolationCount() == 0;
		boolean providerScoped = candidate.topology() == StudyProtocol.Topology.PROVIDER_SCOPED;
		long apifyCapacity = providerScoped ? candidate.apify() : candidate.n();
		long geminiCapacity = providerScoped ? candidate.gemini() : candidate.n();
		long kakaoCapacity = providerScoped ? candidate.kakao() : candidate.n() * 2L;
		long providerWaiterBound = providerScoped ? candidate.n() : 0L;
		return new StudySnapshot(
				candidate.id(),
				candidate.comparison()
						? StudyRole.COMPARISON_CANDIDATE : StudyRole.REQUIRED_CONTROL,
				simulation.adapterEvents.stream()
						.sorted(java.util.Comparator.comparing(StudyEvent::totalOrderKey))
						.toList(),
				java.util.Map.ofEntries(
						java.util.Map.entry("requestCapacity", (long) candidate.n()),
						java.util.Map.entry("requestQueueCapacity", (long) candidate.q()),
						java.util.Map.entry("apifyCapacity", apifyCapacity),
						java.util.Map.entry("geminiCapacity", geminiCapacity),
						java.util.Map.entry("kakaoCapacity", kakaoCapacity),
						java.util.Map.entry("apifyWaiterBound", providerWaiterBound),
						java.util.Map.entry("geminiWaiterBound", providerWaiterBound),
						java.util.Map.entry("kakaoRequestBucketBound", (long) candidate.n()),
						java.util.Map.entry("logicalLookupBound", candidate.n() * 10L),
						java.util.Map.entry("liveTaskBound", (long) candidate.n() * 2),
						java.util.Map.entry("runnableTaskBound", (long) candidate.n() * 2),
						java.util.Map.entry("maxAdmitted", (long) metric.maxAdmitted()),
						java.util.Map.entry("maxAdmissionQueued", 0L),
						java.util.Map.entry("maxApifyInFlight", (long) metric.maxApifyInFlight()),
						java.util.Map.entry("maxGeminiInFlight", (long) metric.maxGeminiInFlight()),
						java.util.Map.entry("maxKakaoInFlight", (long) metric.maxKakaoInFlight()),
						java.util.Map.entry("maxApifyWaiter", 0L),
						java.util.Map.entry("maxGeminiWaiter", 0L),
						java.util.Map.entry(
								"maxKakaoRequestBuckets", (long) metric.maxKakaoRequestBuckets()),
						java.util.Map.entry(
								"maxLogicalLookups", (long) metric.maxLogicalLookups()),
						java.util.Map.entry("maxLiveTasks", (long) metric.maxLiveTasks()),
						java.util.Map.entry(
								"maxRunnableTasks", (long) metric.maxRunnableTasks()),
						java.util.Map.entry(
								"providerCallCount", (long) metric.apifyCallCount()
										+ metric.geminiCallCount() + metric.kakaoCallCount()),
						java.util.Map.entry(
								"safetyViolationCount", (long) metric.safetyViolationCount()),
						java.util.Map.entry("postTerminalDispatchCount", 0L),
						java.util.Map.entry("waiterLeakCount", 0L),
						java.util.Map.entry("permitLeakCount", 0L),
						java.util.Map.entry("taskLeakCount", 0L),
						java.util.Map.entry("cleanupReleaseViolationCount", 0L),
						java.util.Map.entry("orderingViolationCount", 0L),
						java.util.Map.entry(
								"starvationCount", (long) metric.starvationCount()),
						java.util.Map.entry(
								"kakaoRequestRoundRobin",
								candidate.kakaoFairness() == StudyProtocol.KakaoFairness.REQUEST_ROUND_ROBIN
										? 1L : 0L)),
				safetyPass,
				safetyPass ? null : metric.firstSafetyFailure());
	}

	private static MetricCell cancellationSafetyCell(
			Candidate candidate, List<RequestTrace> trace) {
		CancellationSafetyMatrix.Result matrix = CancellationSafetyMatrix.run(
				StudyProtocol.EVENT_PRIORITY, candidate, trace);
		return new MetricCell(
				trace.size(), matrix.admittedCases(), 0,
				matrix.cancelledCases(), matrix.deadlineCases(),
				0, matrix.admittedTerminalCases(),
				null, null, null,
				null, null, null, null, null, null, null, null, null, null, null, null,
				matrix.queueDepthP50(), matrix.queueDepthP95(), matrix.maxQueueDepth(), 0,
				matrix.maxAdmitted(), matrix.maxApifyInFlight(), matrix.maxGeminiInFlight(),
				matrix.maxKakaoInFlight(), matrix.maxProviderWaiter(),
				matrix.maxKakaoRequestBuckets(), matrix.maxLogicalLookups(),
				matrix.maxRunnableTasks(), matrix.maxLiveTasks(),
				null, null, null,
				null, 0,
				0, 0, 0, 0, 0, 0, 0, 0,
				matrix.safetyViolationCount(),
				matrix.apifyCallCount(), matrix.geminiCallCount(), matrix.kakaoCallCount(),
				matrix.apifyCallCount() == 0 ? 0 : 1,
				matrix.geminiCallCount() == 0 ? 0 : 1,
				matrix.kakaoCallCount() == 0 ? 0 : 1,
				null);
	}

	private static final class Simulation {

		private final Candidate candidate;
		private final String scenario;
		private final TimingProfile profile;
		private final long windowMillis;
		private final PriorityQueue<Event> events = new PriorityQueue<>();
		private final Set<EventKey> eventKeys = new HashSet<>();
		private final List<RequestState> requests;
		private final Admission admission;
		private final Resource apify;
		private final Resource gemini;
		private final Resource kakao;
		private final Deque<RequestState> kakaoRoundRobin = new ArrayDeque<>();
		private final Deque<RequestState> admissionPolicyLedger = new ArrayDeque<>();
		private final Deque<RequestState> kakaoPolicyLedger = new ArrayDeque<>();
		private final List<Long> queueDepthSamples = new ArrayList<>();
		private final List<Long> latencySamples = new ArrayList<>();
		private final List<Long> totalWaitSamples = new ArrayList<>();
		private final List<Long> admissionWaitSamples = new ArrayList<>();
		private final List<Long> apifyWaitSamples = new ArrayList<>();
		private final List<Long> geminiWaitSamples = new ArrayList<>();
		private final List<Long> kakaoWaitSamples = new ArrayList<>();
		private final List<StudyEvent> adapterEvents = new ArrayList<>();
		private final Set<RequestState> starvedRequests = new HashSet<>();
		private final Map<RequestState, Set<RequestState>> kakaoBypassWitnesses =
				new HashMap<>();
		private final OrderingFault orderingFault;
		private boolean orderingFaultInjected;
		private long now;
		private int currentPriority;
		private int maxAdmitted;
		private int maxProviderWaiter;
		private int maxKakaoBuckets;
		private int maxLogicalLookups;
		private int maxRunnableTasks;
		private int maxLiveTasks;
		private int liveTasks;
		private int runnableTasks;
		private long maxQueueAge;
		private int safetyViolations;
		private int permitCapViolations;
		private int queueTaskBoundViolations;
		private int postTerminalDispatches;
		private int cleanupMisses;
		private int leaks;
		private int orderingViolations;
		private int callCapOrStageOrderViolations;
		private int eagerSubmissionViolations;
		private String firstSafetyFailure;

		private Simulation(
				Candidate candidate,
				String scenario,
				TimingProfile profile,
				List<RequestTrace> trace,
				long windowMillis,
				OrderingFault orderingFault) {
			this.candidate = candidate;
			this.scenario = scenario;
			this.profile = profile;
			this.windowMillis = windowMillis;
			this.orderingFault = orderingFault;
			this.requests = trace.stream().map(RequestState::new).toList();
			this.admission = new Admission(candidate.n(), candidate.q());
			boolean providerScoped = candidate.topology()
					== StudyProtocol.Topology.PROVIDER_SCOPED;
			this.apify = new Resource(
					ResourceKind.APIFY,
					providerScoped ? candidate.apify() : candidate.n(),
					windowMillis);
			this.gemini = new Resource(
					ResourceKind.GEMINI,
					providerScoped ? candidate.gemini() : candidate.n(),
					windowMillis);
			this.kakao = new Resource(
					ResourceKind.KAKAO,
					providerScoped ? candidate.kakao() : candidate.n() * 2,
					windowMillis);
			for (RequestState request : this.requests) {
				schedule(new Event(
						request.trace.offerAtMillis(), EventType.NEW_OFFER_ENQUEUE,
						request, Stage.ADMISSION, ResourceKind.ADMISSION, -1, 0));
				schedule(new Event(
						request.deadlineAt, EventType.DEADLINE_EXPIRE,
						request, Stage.TERMINAL, ResourceKind.NONE, -1, 0));
			}
		}

		private MetricCell run() {
			while (!this.events.isEmpty()) {
				Event event = this.events.remove();
				this.now = event.atMillis;
				handle(event);
			}
			this.apify.finalizeIntegral(this.windowMillis);
			this.gemini.finalizeIntegral(this.windowMillis);
			this.kakao.finalizeIntegral(this.windowMillis);
			return result();
		}

		private void handle(Event event) {
			this.currentPriority = event.type.ordinal();
			switch (event.type) {
				case EXPLICIT_CANCEL -> cancel(event.request);
				case STAGE_TASK_COMPLETE -> completeTask(event);
				case CLEANUP_COMPLETE -> completeCleanup(event.request);
				case FINAL_TERMINAL_COMMIT -> commitTerminal(event.request);
				case DEADLINE_EXPIRE -> expire(event.request);
				case WAITER_REMOVE -> removeWaiters(event.request);
				case PERMIT_RELEASE -> release(event);
				case EXISTING_WAITER_GRANT -> grantExisting(event);
				case NEW_OFFER_ENQUEUE -> offer(event.request);
				case ACQUIRE -> acquire(event);
				case TASK_CREATE -> createTask(event);
				case PROVIDER_DISPATCH -> dispatch(event);
			}
			sampleBounds();
		}

		private void offer(RequestState request) {
			if (request.terminal || request.expired || request.cancelled) {
				return;
			}
			adapterEvent(StudyEvent.Kind.OFFERED, request, Stage.ADMISSION,
					ResourceKind.ADMISSION, -1);
			if (this.admission.active + this.admission.reserved < this.admission.capacity) {
				this.admission.reserved++;
				scheduleAcquire(request, Stage.ADMISSION, ResourceKind.ADMISSION, -1);
			}
			else if (this.admission.waiters.size() < this.admission.queueCapacity) {
				request.admissionEnqueuedAt = this.now;
				request.waitingAdmission = true;
				this.admission.waiters.addLast(request);
				this.admissionPolicyLedger.addLast(request);
				adapterEvent(StudyEvent.Kind.QUEUED, request, Stage.ADMISSION,
						ResourceKind.ADMISSION, -1, 1);
			}
			else {
				request.rejected = true;
				adapterEvent(StudyEvent.Kind.REJECTED, request, Stage.ADMISSION,
						ResourceKind.ADMISSION, -1, 1);
			}
		}

		private void acquire(Event event) {
			RequestState request = event.request;
			if (request.cancelled || request.expired || request.terminal
					|| request.remainingBudget(this.now) <= 0) {
				if (event.resource == ResourceKind.ADMISSION) {
					recordAdmissionWait(request);
				}
				unreserve(event);
				scheduleTerminalIfDrained(request);
				return;
			}
			if (event.resource == ResourceKind.ADMISSION) {
				this.admission.reserved--;
				this.admission.active++;
				request.admitted = true;
				request.waitingAdmission = false;
				recordAdmissionWait(request);
				adapterEvent(StudyEvent.Kind.ADMITTED, request, Stage.ADMISSION,
						ResourceKind.ADMISSION, -1);
				enqueueProvider(request, Stage.APIFY, -1);
				return;
			}
			Resource resource = resource(event.resource);
			resource.reserved--;
			resource.changeActive(this.now, 1);
			Task task = resource.reservations.remove(event.key());
			if (task == null || task.request != request) {
				violation("MISSING_RESOURCE_RESERVATION");
				return;
			}
			request.inFlight++;
			adapterEvent(StudyEvent.Kind.ACQUIRED, request, event.stage,
					event.resource, event.callOrdinal);
			if (event.resource == ResourceKind.KAKAO) {
				request.kakaoReserved--;
				request.kakaoInFlight++;
				if (request.kakaoInFlight > 2) {
					violation("REQUEST_LOCAL_KAKAO_CAP_EXCEEDED");
				}
			}
			long wait = Math.max(0, this.now - task.enqueuedAt);
			request.addWait(event.resource, wait);
			waitSamples(event.resource).add(wait);
			this.maxQueueAge = Math.max(this.maxQueueAge, wait);
			schedule(new Event(
					this.now, EventType.TASK_CREATE, request,
					event.stage, event.resource, event.callOrdinal, 0));
		}

		private void createTask(Event event) {
			if (event.request.cancelled || event.request.expired
					|| event.request.remainingBudget(this.now) <= 0) {
				schedule(new Event(
						this.now, EventType.PERMIT_RELEASE, event.request,
						event.stage, event.resource, event.callOrdinal, 1));
				return;
			}
			if (!event.request.admitted) {
				violation("EAGER_TASK_SUBMISSION_BEFORE_ADMISSION");
			}
			this.liveTasks++;
			this.runnableTasks++;
			adapterEvent(StudyEvent.Kind.TASK_CREATED, event.request, event.stage,
					event.resource, event.callOrdinal);
			schedule(new Event(
					this.now, EventType.PROVIDER_DISPATCH, event.request,
					event.stage, event.resource, event.callOrdinal, 0));
		}

		private void dispatch(Event event) {
			RequestState request = event.request;
			if (request.cancelled || request.expired || request.remainingBudget(this.now) <= 0) {
				violation("POST_CANCEL_OR_DEADLINE_DISPATCH");
				this.liveTasks--;
				this.runnableTasks--;
				schedule(new Event(
						this.now, EventType.PERMIT_RELEASE, request,
						event.stage, event.resource, event.callOrdinal, 2));
				return;
			}
			this.runnableTasks--;
			request.providerDispatched = true;
			adapterEvent(StudyEvent.Kind.PROVIDER_DISPATCHED, request, event.stage,
					event.resource, event.callOrdinal);
			switch (event.resource) {
				case APIFY -> request.apifyCalls++;
				case GEMINI -> request.geminiCalls++;
				case KAKAO -> request.kakaoCalls++;
				default -> throw new IllegalStateException("provider dispatch resource drift");
			}
			long duration = switch (event.resource) {
				case APIFY -> this.profile.apifyMillis();
				case GEMINI -> this.profile.geminiMillis();
				case KAKAO -> this.profile.kakaoCallMillis();
				default -> 0;
			};
			schedule(new Event(
					this.now + duration, EventType.STAGE_TASK_COMPLETE, request,
					event.stage, event.resource, event.callOrdinal, 0));
		}

		private void completeTask(Event event) {
			RequestState request = event.request;
			this.liveTasks--;
			adapterEvent(StudyEvent.Kind.TASK_COMPLETED, request, event.stage,
					event.resource, event.callOrdinal);
			if (event.resource == ResourceKind.APIFY) {
				schedule(new Event(
						this.now + this.profile.cleanupMillis(), EventType.CLEANUP_COMPLETE,
						request, Stage.CLEANUP, ResourceKind.APIFY, -1, 0));
				return;
			}
			request.inFlight--;
			if (event.resource == ResourceKind.GEMINI) {
				scheduleRelease(request, Stage.GEMINI, ResourceKind.GEMINI, -1);
				if (request.cancelled || request.expired) {
					scheduleTerminalIfDrained(request);
				}
				else if (request.trace.route() == Route.PREVIEW) {
					scheduleTerminal(request);
				}
				else {
					openKakaoBucket(request);
				}
				return;
			}
			request.kakaoInFlight--;
			confirmKakaoStarvationWitness(request);
			request.kakaoCompleted++;
			scheduleRelease(request, Stage.KAKAO, ResourceKind.KAKAO, event.callOrdinal);
			if (request.cancelled || request.expired) {
				scheduleTerminalIfDrained(request);
			}
			else if (request.kakaoCompleted >= request.kakaoEligible) {
				scheduleTerminal(request);
			}
			else {
				registerKakaoBucket(request);
			}
		}

		private void completeCleanup(RequestState request) {
			request.cleanupComplete = true;
			adapterEvent(StudyEvent.Kind.CLEANUP_COMPLETED, request, Stage.CLEANUP,
					ResourceKind.APIFY, -1);
			request.inFlight--;
			scheduleRelease(request, Stage.APIFY, ResourceKind.APIFY, -1);
			if (request.cancelled || request.expired
					|| "cleanup-tail".equals(this.scenario)
					|| request.trace.outcome() == Outcome.PROVIDER_FAILURE
					|| request.trace.outcome() == Outcome.PROVIDER_TIMEOUT) {
				scheduleTerminal(request);
			}
			else {
				enqueueProvider(request, Stage.GEMINI, -1);
			}
		}

		private void openKakaoBucket(RequestState request) {
			request.kakaoNextCall = 0;
			registerKakaoBucket(request);
		}

		private void registerKakaoBucket(RequestState request) {
			if (request.terminal || request.cancelled || request.expired
					|| request.kakaoNextCall >= request.kakaoEligible) {
				return;
			}
			if (!request.inKakaoBucket) {
				request.inKakaoBucket = true;
				request.everQueuedForKakao = true;
				request.kakaoEnqueuedAt = this.now;
				this.kakaoRoundRobin.addLast(request);
				this.kakaoPolicyLedger.addLast(request);
				if (this.kakao.active + this.kakao.reserved >= this.kakao.capacity
						|| request.kakaoInFlight + request.kakaoReserved >= 2) {
					adapterEvent(StudyEvent.Kind.QUEUED, request, Stage.KAKAO,
							ResourceKind.KAKAO, request.kakaoNextCall, 1);
				}
			}
			grantKakao();
		}

		private void grantKakao() {
			int guard = this.kakaoRoundRobin.size() * 4 + 4;
			while (this.kakao.active + this.kakao.reserved < this.kakao.capacity
					&& !this.kakaoRoundRobin.isEmpty() && guard-- > 0) {
				RequestState request = removeActualKakaoWaiter();
				recordKakaoBypassAtGrant(request);
				RequestState expected = this.kakaoPolicyLedger.removeFirst();
				if (request != expected) {
					violation("KAKAO_POLICY_ORDERING_VIOLATION");
				}
				request.inKakaoBucket = false;
				if (request.terminal || request.cancelled || request.expired
						|| request.kakaoNextCall >= request.kakaoEligible) {
					continue;
				}
				if (request.kakaoInFlight + request.kakaoReserved >= 2) {
					request.inKakaoBucket = true;
					this.kakaoRoundRobin.addLast(request);
					this.kakaoPolicyLedger.addLast(request);
					continue;
				}
				int call = request.kakaoNextCall++;
				Task task = new Task(
						request, Stage.KAKAO, ResourceKind.KAKAO, call,
						request.kakaoEnqueuedAt);
				reserve(this.kakao, task);
				if (request.kakaoNextCall < request.kakaoEligible) {
					request.inKakaoBucket = true;
					request.kakaoEnqueuedAt = this.now;
					if (this.candidate.kakaoFairness() == KakaoFairness.REQUEST_ROUND_ROBIN) {
						this.kakaoRoundRobin.addLast(request);
						this.kakaoPolicyLedger.addLast(request);
					}
					else {
						this.kakaoRoundRobin.addFirst(request);
						this.kakaoPolicyLedger.addFirst(request);
					}
				}
			}
		}

		private void enqueueProvider(RequestState request, Stage stage, int call) {
			ResourceKind kind = stage == Stage.APIFY ? ResourceKind.APIFY : ResourceKind.GEMINI;
			Resource resource = resource(kind);
			Task task = new Task(request, stage, kind, call, this.now);
			resource.waiters.addLast(task);
			resource.policyLedger.addLast(task);
			if (resource.active + resource.reserved >= resource.capacity) {
				adapterEvent(StudyEvent.Kind.QUEUED, request, stage, kind, call, 1);
			}
			grantResource(resource);
		}

		private void grantResource(Resource resource) {
			while (resource.active + resource.reserved < resource.capacity
					&& !resource.waiters.isEmpty()) {
				Task task = removeActualProviderWaiter(resource);
				Task expected = resource.policyLedger.removeFirst();
				if (task != expected) {
					violation("PROVIDER_FIFO_ORDERING_VIOLATION");
				}
				if (task.request.terminal || task.request.cancelled || task.request.expired) {
					continue;
				}
				reserve(resource, task);
			}
		}

		private void reserve(Resource resource, Task task) {
			resource.reserved++;
			if (resource.kind == ResourceKind.KAKAO) {
				task.request.kakaoReserved++;
			}
			Event event = new Event(
					this.now, EventType.ACQUIRE, task.request,
					task.stage, task.resource, task.callOrdinal, 0);
			resource.reservations.put(event.key(), task);
			schedule(event);
		}

		private void release(Event event) {
			adapterEvent(StudyEvent.Kind.PERMIT_RELEASED, event.request, event.stage,
					event.resource, event.callOrdinal, event.stableEventOrdinal);
			if (event.resource == ResourceKind.ADMISSION) {
				if (this.admission.active <= 0) {
					violation("ADMISSION_PERMIT_LEAK_OR_DOUBLE_RELEASE");
					return;
				}
				this.admission.active--;
				RequestState next = nextAdmissionWaiter();
				if (next != null) {
					schedule(new Event(
							this.now, EventType.EXISTING_WAITER_GRANT, next,
							Stage.ADMISSION, ResourceKind.ADMISSION, -1,
							grantStableOrdinal(event)));
				}
				return;
			}
			Resource resource = resource(event.resource);
			resource.changeActive(this.now, -1);
			if (resource.active < 0) {
				violation("PROVIDER_PERMIT_DOUBLE_RELEASE");
				resource.active = 0;
			}
			if (event.resource == ResourceKind.KAKAO) {
				grantKakaoWithPriority(grantStableOrdinal(event));
			}
			else {
				Task next = resource.waiters.peekFirst();
				if (next != null) {
					schedule(new Event(
							this.now, EventType.EXISTING_WAITER_GRANT, next.request,
							next.stage, next.resource, next.callOrdinal,
							grantStableOrdinal(event)));
				}
			}
		}

		private void grantExisting(Event event) {
			if (event.resource == ResourceKind.ADMISSION) {
				if (this.admission.waiters.isEmpty()) {
					return;
				}
				RequestState request = removeActualAdmissionWaiter();
				RequestState expected = this.admissionPolicyLedger.removeFirst();
				if (request != expected) {
					violation("ADMISSION_FIFO_NO_BARGING_ORDERING_VIOLATION");
				}
				if (this.admission.active + this.admission.reserved >= this.admission.capacity) {
					this.admission.waiters.addFirst(request);
					this.admissionPolicyLedger.addFirst(expected);
					return;
				}
				request.waitingAdmission = false;
				adapterEvent(StudyEvent.Kind.WAITER_GRANTED, request, Stage.ADMISSION,
						ResourceKind.ADMISSION, -1, event.stableEventOrdinal);
				this.admission.reserved++;
				scheduleAcquire(request, Stage.ADMISSION, ResourceKind.ADMISSION, -1);
				return;
			}
			if (event.resource == ResourceKind.KAKAO) {
				adapterEvent(StudyEvent.Kind.WAITER_GRANTED, event.request, Stage.KAKAO,
						ResourceKind.KAKAO, event.callOrdinal, event.stableEventOrdinal);
				grantKakao();
				return;
			}
			adapterEvent(StudyEvent.Kind.WAITER_GRANTED, event.request, event.stage,
					event.resource, event.callOrdinal, event.stableEventOrdinal);
			grantResource(resource(event.resource));
		}

		private void grantKakaoWithPriority(int stableEventOrdinal) {
			RequestState next = this.kakaoRoundRobin.peekFirst();
			if (next != null) {
				schedule(new Event(
						this.now, EventType.EXISTING_WAITER_GRANT, next,
						Stage.KAKAO, ResourceKind.KAKAO, next.kakaoNextCall,
						stableEventOrdinal));
			}
		}

		private static int grantStableOrdinal(Event release) {
			return release.request.trace.traceOrdinal() * 32 + release.callOrdinal + 2;
		}

		private void expire(RequestState request) {
			if (request.terminal) {
				return;
			}
			request.expired = true;
			adapterEvent(StudyEvent.Kind.DEADLINE_EXPIRED, request, Stage.TERMINAL,
					ResourceKind.NONE, -1);
			scheduleRemove(request);
		}

		private void cancel(RequestState request) {
			if (request.terminal) {
				return;
			}
			request.cancelled = true;
			adapterEvent(StudyEvent.Kind.CANCELLED, request, Stage.TERMINAL,
					ResourceKind.NONE, -1);
			scheduleRemove(request);
		}

		private void scheduleRemove(RequestState request) {
			if (!request.waiterRemovalScheduled) {
				request.waiterRemovalScheduled = true;
				schedule(new Event(
						this.now, EventType.WAITER_REMOVE, request,
						Stage.TERMINAL, ResourceKind.NONE, -1, 0));
			}
		}

		private void removeWaiters(RequestState request) {
			request.waiterRemovalScheduled = false;
			if (this.admission.waiters.remove(request)) {
				adapterEvent(StudyEvent.Kind.WAITER_REMOVED, request, Stage.ADMISSION,
						ResourceKind.ADMISSION, -1);
				this.admissionPolicyLedger.remove(request);
				recordAdmissionWait(request);
			}
			request.waitingAdmission = false;
			removeProviderWaiters(this.apify, request);
			removeProviderWaiters(this.gemini, request);
			if (this.kakaoRoundRobin.remove(request)) {
				adapterEvent(StudyEvent.Kind.WAITER_REMOVED, request, Stage.KAKAO,
						ResourceKind.KAKAO, request.kakaoNextCall);
				this.kakaoPolicyLedger.remove(request);
				recordProviderWait(
						request, ResourceKind.KAKAO, request.kakaoEnqueuedAt);
			}
			request.inKakaoBucket = false;
			if (request.inFlight == 0) {
				scheduleTerminal(request);
			}
		}

		private void removeProviderWaiters(Resource resource, RequestState request) {
			java.util.Iterator<Task> iterator = resource.waiters.iterator();
			while (iterator.hasNext()) {
				Task task = iterator.next();
				if (task.request == request) {
					adapterEvent(StudyEvent.Kind.WAITER_REMOVED, request, task.stage,
							task.resource, task.callOrdinal);
					recordProviderWait(request, task.resource, task.enqueuedAt);
					iterator.remove();
					resource.policyLedger.remove(task);
				}
			}
		}

		private RequestState removeActualAdmissionWaiter() {
			return removeActual(this.admission.waiters, OrderingFault.ADMISSION_BARGE);
		}

		private Task removeActualProviderWaiter(Resource resource) {
			return removeActual(resource.waiters, OrderingFault.PROVIDER_BARGE);
		}

		private RequestState removeActualKakaoWaiter() {
			if (!this.orderingFaultInjected
					&& this.orderingFault == OrderingFault.KAKAO_BARGE
					&& this.kakaoRoundRobin.size() > 2) {
				List<RequestState> queued = new ArrayList<>(this.kakaoRoundRobin);
				for (int index = 1; index < queued.size(); index++) {
					RequestState barging = queued.get(index);
					boolean bypassesZeroService = queued.subList(0, index).stream()
							.anyMatch(older -> older.trace.traceOrdinal()
									< barging.trace.traceOrdinal()
									&& older.kakaoCompleted == 0
									&& older.kakaoInFlight == 0
									&& older.kakaoReserved == 0);
					if (bypassesZeroService) {
						this.kakaoRoundRobin.remove(barging);
						this.orderingFaultInjected = true;
						return barging;
					}
				}
			}
			return removeActual(this.kakaoRoundRobin, OrderingFault.KAKAO_BARGE);
		}

		private <T> T removeActual(Deque<T> queue, OrderingFault applicableFault) {
			if (!this.orderingFaultInjected && this.orderingFault == applicableFault
					&& queue.size() > 1) {
				java.util.Iterator<T> iterator = queue.iterator();
				iterator.next();
				T barging = iterator.next();
				queue.remove(barging);
				this.orderingFaultInjected = true;
				return barging;
			}
			return queue.removeFirst();
		}

		private void recordAdmissionWait(RequestState request) {
			if (request.admissionWaitRecorded) {
				return;
			}
			long wait = Math.max(0, this.now - request.admissionEnqueuedAt);
			request.admissionWait += wait;
			request.admissionWaitRecorded = true;
			this.admissionWaitSamples.add(wait);
			this.maxQueueAge = Math.max(this.maxQueueAge, wait);
		}

		private void recordProviderWait(
				RequestState request, ResourceKind resource, long enqueuedAt) {
			long wait = Math.max(0, this.now - enqueuedAt);
			request.addWait(resource, wait);
			waitSamples(resource).add(wait);
			this.maxQueueAge = Math.max(this.maxQueueAge, wait);
		}

		private void recordKakaoBypassAtGrant(RequestState granted) {
			for (RequestState older : this.kakaoRoundRobin) {
				if (older != granted
						&& older.trace.traceOrdinal() < granted.trace.traceOrdinal()
						&& older.inKakaoBucket
						&& !older.terminal && !older.cancelled && !older.expired
						&& older.kakaoCompleted == 0
						&& older.kakaoInFlight == 0 && older.kakaoReserved == 0) {
					this.kakaoBypassWitnesses
							.computeIfAbsent(granted, ignored -> new HashSet<>())
							.add(older);
				}
			}
		}

		private void confirmKakaoStarvationWitness(RequestState completing) {
			Set<RequestState> bypassed = this.kakaoBypassWitnesses.remove(completing);
			if (bypassed != null) {
				bypassed.stream().filter(older -> older.kakaoCompleted == 0)
						.forEach(this.starvedRequests::add);
			}
		}

		private void scheduleTerminalIfDrained(RequestState request) {
			if (request.inFlight == 0) {
				scheduleTerminal(request);
			}
		}

		private void scheduleTerminal(RequestState request) {
			if (!request.terminal && !request.terminalScheduled) {
				request.terminalScheduled = true;
				long terminalAt = this.currentPriority > EventType.FINAL_TERMINAL_COMMIT.ordinal()
						? this.now + 1 : this.now;
				schedule(new Event(
						terminalAt, EventType.FINAL_TERMINAL_COMMIT, request,
						Stage.TERMINAL, ResourceKind.NONE, -1, 0));
			}
		}

		private void commitTerminal(RequestState request) {
			if (request.terminal) {
				return;
			}
			request.terminalScheduled = false;
			if (request.inFlight != 0) {
				return;
			}
			request.terminal = true;
			request.terminalAt = this.now;
			adapterEvent(StudyEvent.Kind.TERMINAL_COMMITTED, request, Stage.TERMINAL,
					ResourceKind.NONE, -1);
			if (request.admitted) {
				scheduleRelease(request, Stage.ADMISSION, ResourceKind.ADMISSION, -1);
			}
		}

		private void scheduleAcquire(
				RequestState request, Stage stage, ResourceKind resource, int call) {
			schedule(new Event(
					this.now, EventType.ACQUIRE, request, stage, resource, call, 0));
		}

		private void adapterEvent(
				StudyEvent.Kind kind,
				RequestState request,
				Stage stage,
				ResourceKind resource,
				int providerCallOrdinal) {
			adapterEvent(kind, request, stage, resource, providerCallOrdinal, 0);
		}

		private void adapterEvent(
				StudyEvent.Kind kind,
				RequestState request,
				Stage stage,
				ResourceKind resource,
				int providerCallOrdinal,
				int stableEventOrdinal) {
			this.adapterEvents.add(new StudyEvent(
					this.now, kind, stage.name(),
					resource == null ? "NONE" : resource.name(),
					request == null ? -1 : request.trace.traceOrdinal(),
					providerCallOrdinal,
					stableEventOrdinal));
		}

		private void scheduleRelease(
				RequestState request, Stage stage, ResourceKind resource, int call) {
			schedule(new Event(
					this.now, EventType.PERMIT_RELEASE, request, stage, resource, call, 0));
		}

		private void schedule(Event event) {
			if (!this.eventKeys.add(event.key())) {
				throw new IllegalStateException("duplicate logical event total-order key: " + event.key());
			}
			this.events.add(event);
		}

		private void unreserve(Event event) {
			ResourceKind resource = event.resource;
			if (resource == ResourceKind.ADMISSION) {
				this.admission.reserved = Math.max(0, this.admission.reserved - 1);
			}
			else if (resource != ResourceKind.NONE) {
				Resource provider = resource(resource);
				provider.reserved = Math.max(0, provider.reserved - 1);
				Task task = provider.reservations.remove(event.key());
				if (task != null) {
					recordProviderWait(task.request, task.resource, task.enqueuedAt);
				}
				if (resource == ResourceKind.KAKAO) {
					event.request.kakaoReserved = Math.max(0, event.request.kakaoReserved - 1);
				}
			}
		}

		private RequestState nextAdmissionWaiter() {
			while (!this.admission.waiters.isEmpty()) {
				RequestState request = this.admission.waiters.peekFirst();
				if (!request.cancelled && !request.expired && !request.terminal) {
					return request;
				}
				this.admission.waiters.removeFirst();
				this.admissionPolicyLedger.remove(request);
			}
			return null;
		}

		private Resource resource(ResourceKind kind) {
			return switch (kind) {
				case APIFY -> this.apify;
				case GEMINI -> this.gemini;
				case KAKAO -> this.kakao;
				default -> throw new IllegalArgumentException("not a provider resource: " + kind);
			};
		}

		private List<Long> waitSamples(ResourceKind kind) {
			return switch (kind) {
				case APIFY -> this.apifyWaitSamples;
				case GEMINI -> this.geminiWaitSamples;
				case KAKAO -> this.kakaoWaitSamples;
				default -> throw new IllegalArgumentException("wait sample resource drift");
			};
		}

		private void sampleBounds() {
			int queueDepth = this.admission.waiters.size() + this.apify.waiters.size()
					+ this.gemini.waiters.size() + this.kakaoRoundRobin.size();
			this.queueDepthSamples.add((long) queueDepth);
			this.maxAdmitted = Math.max(this.maxAdmitted, this.admission.active);
			this.maxProviderWaiter = Math.max(
					this.maxProviderWaiter,
					Math.max(this.apify.waiters.size(), this.gemini.waiters.size()));
			this.maxKakaoBuckets = Math.max(this.maxKakaoBuckets, this.kakaoRoundRobin.size());
			int logical = this.requests.stream()
					.filter(request -> request.inKakaoBucket || request.kakaoInFlight > 0)
					.mapToInt(request -> Math.max(0,
							request.kakaoEligible - request.kakaoCompleted)).sum();
			this.maxLogicalLookups = Math.max(this.maxLogicalLookups, logical);
			this.maxRunnableTasks = Math.max(this.maxRunnableTasks, this.runnableTasks);
			this.maxLiveTasks = Math.max(this.maxLiveTasks, this.liveTasks);
			for (RequestState request : this.admission.waiters) {
				this.maxQueueAge = Math.max(
						this.maxQueueAge, this.now - request.admissionEnqueuedAt);
			}
			for (Task task : this.apify.waiters) {
				this.maxQueueAge = Math.max(this.maxQueueAge, this.now - task.enqueuedAt);
			}
			for (Task task : this.gemini.waiters) {
				this.maxQueueAge = Math.max(this.maxQueueAge, this.now - task.enqueuedAt);
			}
			for (RequestState request : this.kakaoRoundRobin) {
				this.maxQueueAge = Math.max(
						this.maxQueueAge, this.now - request.kakaoEnqueuedAt);
			}
			checkBounds();
		}

		private void checkBounds() {
			if (this.admission.active > this.candidate.n()) {
				violation("REQUEST_PERMIT_CAP_EXCEEDED");
			}
			if (this.admission.waiters.size() > this.candidate.q()) {
				violation("QUEUE_OR_TASK_BOUND_EXCEEDED");
			}
			if (this.candidate.topology() == StudyProtocol.Topology.PROVIDER_SCOPED
					&& (this.apify.active > this.candidate.apify()
							|| this.gemini.active > this.candidate.gemini()
							|| this.kakao.active > this.candidate.kakao())) {
				violation("PROVIDER_PERMIT_CAP_EXCEEDED");
			}
			if (this.candidate.topology() == StudyProtocol.Topology.PROVIDER_SCOPED
					&& (this.maxProviderWaiter > this.candidate.n()
							|| this.maxKakaoBuckets > this.candidate.n()
							|| this.maxLogicalLookups > this.candidate.n() * 10
							|| this.maxRunnableTasks > this.candidate.n() * 2
							|| this.maxLiveTasks > this.candidate.n() * 2)) {
				violation("QUEUE_OR_TASK_BOUND_EXCEEDED");
			}
		}

		private void violation(String reason) {
			this.safetyViolations++;
			if (reason.contains("PERMIT_CAP") || reason.contains("REQUEST_LOCAL_KAKAO_CAP")) {
				this.permitCapViolations++;
			}
			else if (reason.contains("BOUND_EXCEEDED")) {
				this.queueTaskBoundViolations++;
			}
			else if (reason.contains("POST_CANCEL_OR_DEADLINE_DISPATCH")) {
				this.postTerminalDispatches++;
			}
			else if (reason.contains("CLEANUP_MISSED")) {
				this.cleanupMisses++;
			}
			else if (reason.contains("LEAK") || reason.contains("DOUBLE_RELEASE")
					|| reason.contains("MISSING_RESOURCE_RESERVATION")) {
				this.leaks++;
			}
			else if (reason.contains("ORDERING")) {
				this.orderingViolations++;
			}
			else if (reason.contains("CALL_CAP") || reason.contains("STAGE_ORDER")) {
				this.callCapOrStageOrderViolations++;
			}
			else if (reason.contains("EAGER_TASK_SUBMISSION")) {
				this.eagerSubmissionViolations++;
			}
			if (this.firstSafetyFailure == null) {
				this.firstSafetyFailure = reason;
			}
		}

		private MetricCell result() {
			int offered = this.requests.size();
			int admitted = 0;
			int rejected = 0;
			int cancelled = 0;
			int deadline = 0;
			int onTime = 0;
			int terminal = 0;
			int apifyCalls = 0;
			int geminiCalls = 0;
			int kakaoCalls = 0;
			int maxApifyCalls = 0;
			int maxGeminiCalls = 0;
			int maxKakaoCalls = 0;
			for (RequestState request : this.requests) {
				admitted += request.admitted ? 1 : 0;
				rejected += request.rejected ? 1 : 0;
				cancelled += request.cancelled ? 1 : 0;
				deadline += request.expired && !request.providerDispatched ? 1 : 0;
				boolean admittedTerminal = request.admitted && request.terminal;
				boolean admittedTerminalInWindow = admittedTerminal
						&& request.terminalAt <= this.windowMillis;
				terminal += admittedTerminalInWindow ? 1 : 0;
				if (admittedTerminal) {
					long latency = request.terminalAt - request.trace.offerAtMillis();
					this.latencySamples.add(latency);
					this.totalWaitSamples.add(request.totalWait());
				}
				boolean completed = admittedTerminal && !request.cancelled && !request.expired
						&& (request.trace.outcome() == Outcome.SUCCESS
								|| request.trace.outcome() == Outcome.PARTIAL);
				if (completed) {
					if (request.terminalAt <= request.deadlineAt) {
						onTime++;
					}
				}
				apifyCalls += request.apifyCalls;
				geminiCalls += request.geminiCalls;
				kakaoCalls += request.kakaoCalls;
				maxApifyCalls = Math.max(maxApifyCalls, request.apifyCalls);
				maxGeminiCalls = Math.max(maxGeminiCalls, request.geminiCalls);
				maxKakaoCalls = Math.max(maxKakaoCalls, request.kakaoCalls);
				if (request.apifyCalls > 1 || request.geminiCalls > 1
						|| request.kakaoCalls > request.trace.route().placeCount()) {
					violation("CALL_CAP_OR_STAGE_ORDER_VIOLATION");
				}
				if (request.apifyCalls > 0 && !request.cleanupComplete) {
					violation("REQUIRED_CLEANUP_MISSED");
				}
			}
			if (this.admission.active != 0 || this.admission.reserved != 0
					|| this.apify.active != 0 || this.apify.reserved != 0
					|| this.gemini.active != 0 || this.gemini.reserved != 0
					|| this.kakao.active != 0 || this.kakao.reserved != 0
					|| !this.admission.waiters.isEmpty() || !this.apify.waiters.isEmpty()
					|| !this.gemini.waiters.isEmpty() || !this.kakaoRoundRobin.isEmpty()
					|| this.liveTasks != 0 || this.runnableTasks != 0) {
				violation("PERMIT_QUEUE_OR_TASK_LEAK");
			}
			Long fairness = fairnessMicros();
			int starvation = starvationCount();
			if (starvation > 0) {
				violation("ELIGIBLE_REQUEST_STARVATION");
			}
			return new MetricCell(
					offered, admitted, rejected, cancelled, deadline, onTime, terminal,
					rateMicros(onTime, offered), throughputMicros(onTime),
					throughputMicros(terminal),
					percentile(this.latencySamples, 50), percentile(this.latencySamples, 95),
					percentile(this.totalWaitSamples, 50),
					percentile(this.totalWaitSamples, 95),
					percentile(this.admissionWaitSamples, 50),
					percentile(this.admissionWaitSamples, 95),
					percentile(this.apifyWaitSamples, 50),
					percentile(this.apifyWaitSamples, 95),
					percentile(this.geminiWaitSamples, 50),
					percentile(this.geminiWaitSamples, 95),
					percentile(this.kakaoWaitSamples, 50),
					percentile(this.kakaoWaitSamples, 95),
					percentile(this.queueDepthSamples, 50),
					percentile(this.queueDepthSamples, 95),
					this.queueDepthSamples.stream().mapToLong(Long::longValue).max().orElse(0),
					this.maxQueueAge, this.maxAdmitted,
					this.apify.maxActive, this.gemini.maxActive, this.kakao.maxActive,
					this.maxProviderWaiter, this.maxKakaoBuckets, this.maxLogicalLookups,
					this.maxRunnableTasks, this.maxLiveTasks,
					this.apify.saturationMicros(), this.gemini.saturationMicros(),
					this.kakao.saturationMicros(), fairness, starvation,
					this.permitCapViolations, this.queueTaskBoundViolations,
					this.postTerminalDispatches, this.cleanupMisses, this.leaks,
					this.orderingViolations, this.callCapOrStageOrderViolations,
					this.eagerSubmissionViolations, this.safetyViolations,
					apifyCalls, geminiCalls, kakaoCalls,
					maxApifyCalls, maxGeminiCalls, maxKakaoCalls,
					this.firstSafetyFailure);
		}

		private Long throughputMicros(int count) {
			return Math.round((double) count * 1_000_000_000d / this.windowMillis);
		}

		private Long fairnessMicros() {
			List<Double> ratios = new ArrayList<>();
			for (RequestState request : this.requests) {
				if (request.kakaoEligible > 0) {
					ratios.add((double) request.kakaoCompleted / request.kakaoEligible);
				}
			}
			if (ratios.isEmpty()) {
				return null;
			}
			double sum = ratios.stream().mapToDouble(Double::doubleValue).sum();
			double squares = ratios.stream().mapToDouble(value -> value * value).sum();
			return squares == 0 ? 0L
					: Math.round(sum * sum / (ratios.size() * squares) * 1_000_000d);
		}

		private int starvationCount() {
			return this.starvedRequests.size();
		}
	}

	static Long percentile(List<Long> samples, int percentile) {
		if (samples.isEmpty()) {
			return null;
		}
		long[] sorted = samples.stream().mapToLong(Long::longValue).sorted().toArray();
		int rank = (int) Math.ceil((percentile / 100d) * sorted.length);
		return sorted[Math.max(0, rank - 1)];
	}

	static Long rateMicros(long numerator, long denominator) {
		return denominator == 0 ? null : Math.round((double) numerator / denominator * 1_000_000d);
	}

	private enum EventType {
		EXPLICIT_CANCEL,
		STAGE_TASK_COMPLETE,
		CLEANUP_COMPLETE,
		FINAL_TERMINAL_COMMIT,
		DEADLINE_EXPIRE,
		WAITER_REMOVE,
		PERMIT_RELEASE,
		EXISTING_WAITER_GRANT,
		NEW_OFFER_ENQUEUE,
		ACQUIRE,
		TASK_CREATE,
		PROVIDER_DISPATCH
	}

	private enum Stage {
		ADMISSION,
		APIFY,
		CLEANUP,
		GEMINI,
		KAKAO,
		TERMINAL
	}

	private enum ResourceKind {
		NONE,
		ADMISSION,
		APIFY,
		GEMINI,
		KAKAO
	}

	enum OrderingFault {
		NONE,
		ADMISSION_BARGE,
		PROVIDER_BARGE,
		KAKAO_BARGE
	}

	private record Event(
			long atMillis,
			EventType type,
			RequestState request,
			Stage stage,
			ResourceKind resource,
			int callOrdinal,
			int stableEventOrdinal) implements Comparable<Event> {

		private EventKey key() {
			return new EventKey(
					this.atMillis,
					this.type.ordinal(),
					this.request == null ? -1 : this.request.trace.traceOrdinal(),
					this.stage == null ? -1 : this.stage.ordinal(),
					this.resource == null ? -1 : this.resource.ordinal(),
					this.callOrdinal,
					this.stableEventOrdinal);
		}

		@Override
		public int compareTo(Event other) {
			return this.key().compareTo(other.key());
		}
	}

	record EventKey(
			long logicalTimeMillis,
			int priorityOrdinal,
			int requestTraceOrdinal,
			int stageOrdinal,
			int resourceOrdinal,
			int providerCallOrdinal,
			int stableEventOrdinal) implements Comparable<EventKey> {

		@Override
		public int compareTo(EventKey other) {
			return Comparator.comparingLong(EventKey::logicalTimeMillis)
					.thenComparingInt(EventKey::priorityOrdinal)
					.thenComparingInt(EventKey::requestTraceOrdinal)
					.thenComparingInt(EventKey::stageOrdinal)
					.thenComparingInt(EventKey::resourceOrdinal)
					.thenComparingInt(EventKey::providerCallOrdinal)
					.thenComparingInt(EventKey::stableEventOrdinal)
					.compare(this, other);
		}
	}

	private static final class RequestState {

		private final RequestTrace trace;
		private final long deadlineAt;
		private long admissionEnqueuedAt;
		private boolean admissionWaitRecorded;
		private long kakaoEnqueuedAt;
		private boolean waitingAdmission;
		private boolean admitted;
		private boolean rejected;
		private boolean cancelled;
		private boolean expired;
		private boolean terminal;
		private boolean terminalScheduled;
		private boolean waiterRemovalScheduled;
		private boolean providerDispatched;
		private boolean cleanupComplete;
		private boolean inKakaoBucket;
		private boolean everQueuedForKakao;
		private long terminalAt;
		private int inFlight;
		private int kakaoEligible;
		private int kakaoNextCall;
		private int kakaoInFlight;
		private int kakaoReserved;
		private int kakaoCompleted;
		private int apifyCalls;
		private int geminiCalls;
		private int kakaoCalls;
		private long admissionWait;
		private long apifyWait;
		private long geminiWait;
		private long kakaoWait;

		private RequestState(RequestTrace trace) {
			this.trace = trace;
			this.deadlineAt = trace.offerAtMillis() + trace.route().deadlineMillis();
			this.admissionEnqueuedAt = trace.offerAtMillis();
			this.kakaoEligible = trace.outcome() == Outcome.SUCCESS
					|| trace.outcome() == Outcome.PARTIAL
						? trace.route().placeCount() : 0;
		}

		private long remainingBudget(long now) {
			return this.deadlineAt - now;
		}

		private void addWait(ResourceKind resource, long wait) {
			switch (resource) {
				case APIFY -> this.apifyWait += wait;
				case GEMINI -> this.geminiWait += wait;
				case KAKAO -> this.kakaoWait += wait;
				default -> throw new IllegalArgumentException("provider wait resource drift");
			}
		}

		private long totalWait() {
			return this.admissionWait + this.apifyWait + this.geminiWait + this.kakaoWait;
		}
	}

	private static final class Admission {

		private final int capacity;
		private final int queueCapacity;
		private final Deque<RequestState> waiters = new ArrayDeque<>();
		private int active;
		private int reserved;

		private Admission(int capacity, int queueCapacity) {
			this.capacity = capacity;
			this.queueCapacity = queueCapacity;
		}
	}

	private static final class Resource {

		private final ResourceKind kind;
		private final int capacity;
		private final long windowMillis;
		private final Deque<Task> waiters = new ArrayDeque<>();
		private final Deque<Task> policyLedger = new ArrayDeque<>();
		private final java.util.Map<EventKey, Task> reservations = new java.util.HashMap<>();
		private int active;
		private int reserved;
		private int maxActive;
		private long integral;
		private long lastChange;

		private Resource(ResourceKind kind, int capacity, long windowMillis) {
			this.kind = kind;
			this.capacity = capacity;
			this.windowMillis = windowMillis;
		}

		private void changeActive(long now, int delta) {
			integrate(now);
			this.active += delta;
			this.maxActive = Math.max(this.maxActive, this.active);
		}

		private void integrate(long now) {
			long bounded = Math.min(now, this.windowMillis);
			if (bounded > this.lastChange) {
				this.integral += (bounded - this.lastChange) * this.active;
				this.lastChange = bounded;
			}
		}

		private void finalizeIntegral(long now) {
			integrate(now);
		}

		private Long saturationMicros() {
			return this.capacity == 0 || this.windowMillis == 0
					? null
					: Math.round((double) this.integral
							/ (this.capacity * this.windowMillis) * 1_000_000d);
		}
	}

	private record Task(
			RequestState request,
			Stage stage,
			ResourceKind resource,
			int callOrdinal,
			long enqueuedAt) {
	}

	record MetricCell(
			int offered,
			int admitted,
			int queueRejected,
			int cancelled,
			int deadlineBeforeDispatch,
			int onTimeCompleted,
			int terminalCompleted,
			Long onTimeRateMicros,
			Long onTimeThroughputMicros,
			Long terminalThroughputMicros,
			Long totalLatencyP50Millis,
			Long totalLatencyP95Millis,
			Long completedTotalWaitP50Millis,
			Long completedTotalWaitP95Millis,
			Long admissionWaitP50Millis,
			Long admissionWaitP95Millis,
			Long apifyWaitP50Millis,
			Long apifyWaitP95Millis,
			Long geminiWaitP50Millis,
			Long geminiWaitP95Millis,
			Long kakaoWaitP50Millis,
			Long kakaoWaitP95Millis,
			Long queueDepthP50,
			Long queueDepthP95,
			long queueDepthMax,
			long queueAgeMaxMillis,
			int maxAdmitted,
			int maxApifyInFlight,
			int maxGeminiInFlight,
			int maxKakaoInFlight,
			int maxProviderWaiter,
			int maxKakaoRequestBuckets,
			int maxLogicalLookups,
			int maxRunnableTasks,
			int maxLiveTasks,
			Long apifySaturationMicros,
			Long geminiSaturationMicros,
			Long kakaoSaturationMicros,
			Long jainFairnessMicros,
			int starvationCount,
			int permitCapViolationCount,
			int queueTaskBoundViolationCount,
			int postTerminalDispatchCount,
			int cleanupMissedCount,
			int leakCount,
			int orderingViolationCount,
			int callCapOrStageOrderViolationCount,
			int eagerSubmissionViolationCount,
			int safetyViolationCount,
			int apifyCallCount,
			int geminiCallCount,
			int kakaoCallCount,
			int maxApifyCallsPerRequest,
			int maxGeminiCallsPerRequest,
			int maxKakaoCallsPerRequest,
			String firstSafetyFailure) {
	}
}
