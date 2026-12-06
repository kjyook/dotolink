package com.pinpop.placeresolution.concurrencystudy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupCommand;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupDelivery;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult;
import com.pinpop.placeresolution.application.service.KakaoLookupDispatcher;
import com.pinpop.placeresolution.concurrencystudy.adapter.FunctionalStudySubjectAdapter;
import com.pinpop.placeresolution.concurrencystudy.adapter.ProtocolRunner;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyConfiguration;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyEvent;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyHandoffIdentity;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyRequestExpectation;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyRole;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudySnapshot;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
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
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import org.junit.jupiter.api.Test;

class ProviderConcurrencyProtocolAdapterTest {

	private static final StudyHandoffIdentity HANDOFF = new StudyHandoffIdentity(
			"67d8450ae31ecd11baa5fdb3b82225737f625b488d342ed88730435f2aa90b41",
			"80b31cad7aff763b4e5aa392b88a8e0fd5b7490edd17f26dc519de19715edf2a");
	private static final List<StudyRequestExpectation> EXPECTATIONS = List.of(
			new StudyRequestExpectation(
					0, 0, 90_000, 11, 1, 1, 1, true,
					StudyRequestExpectation.TerminalExpectation.SUCCESS_OR_PARTIAL));
	private static final StudyConfiguration BEFORE_CONFIGURATION = new StudyConfiguration(
			StudyConfiguration.Topology.CURRENT_GLOBAL_FAIL_FAST,
			1, 0, 1, 1, 1, StudyConfiguration.KakaoFairness.CALL_FIFO);
	private static final StudyConfiguration AFTER_CONFIGURATION = new StudyConfiguration(
			StudyConfiguration.Topology.PROVIDER_SCOPED,
			8, 8, 2, 2, 4, StudyConfiguration.KakaoFairness.CALL_FIFO);
	private static final List<StudyRequestExpectation> WAITER_EXPECTATIONS = List.of(
			new StudyRequestExpectation(0, 0, 100, 8, 1, 0, 0, true,
					StudyRequestExpectation.TerminalExpectation.SUCCESS_OR_PARTIAL),
			new StudyRequestExpectation(1, 0, 100, 8, 1, 0, 0, true,
					StudyRequestExpectation.TerminalExpectation.SUCCESS_OR_PARTIAL),
			new StudyRequestExpectation(2, 0, 100, 4, 0, 0, 0, false,
					StudyRequestExpectation.TerminalExpectation.CANCELLED),
			new StudyRequestExpectation(3, 0, 100, 8, 1, 0, 0, true,
					StudyRequestExpectation.TerminalExpectation.SUCCESS_OR_PARTIAL),
			new StudyRequestExpectation(4, 0, 4, 4, 0, 0, 0, false,
					StudyRequestExpectation.TerminalExpectation.DEADLINE));
	private static final List<StudyRequestExpectation> KAKAO_EXPECTATIONS = List.of(
			new StudyRequestExpectation(0, 0, 100, 11, 1, 1, 2, true,
					StudyRequestExpectation.TerminalExpectation.SUCCESS_OR_PARTIAL),
			new StudyRequestExpectation(1, 0, 100, 11, 1, 1, 2, true,
					StudyRequestExpectation.TerminalExpectation.SUCCESS_OR_PARTIAL));

	static List<StudySnapshot> verifyForEvidence(ProviderConcurrencyMode mode) {
		StudySnapshot main = mode == ProviderConcurrencyMode.PROVIDER_SCOPED
				? run("provider-n8-q8-a2-g2-k4-call-fifo", mode,
						StudyRole.COMPARISON_CANDIDATE, AFTER_CONFIGURATION)
				: run("current-global-fail-fast", mode,
						StudyRole.REQUIRED_CONTROL, BEFORE_CONFIGURATION);
		if (mode == ProviderConcurrencyMode.CURRENT_GLOBAL_FAIL_FAST) {
			return List.of(main);
		}
		var runner = new ProtocolRunner(HANDOFF);
		StudySnapshot waiter = executeProductionWaiterPath();
		StudySnapshot kakao = executeProductionKakaoPath();
		StudySnapshot admission = executeProductionAdmissionQueuePath();
		runner.run(adapterFor(waiter), WAITER_EXPECTATIONS);
		runner.run(adapterFor(kakao), KAKAO_EXPECTATIONS);
		runner.run(adapterFor(admission), admissionExpectations());
		return List.of(main, waiter, kakao, admission);
	}

	@Test
	void rollbackAndSelectedProductionCoordinatorsPassTheImmutablePp154Runner() {
		StudySnapshot before = run(
				"current-global-fail-fast",
				ProviderConcurrencyMode.CURRENT_GLOBAL_FAIL_FAST,
				StudyRole.REQUIRED_CONTROL,
				BEFORE_CONFIGURATION);
		StudySnapshot after = run(
				"provider-n8-q8-a2-g2-k4-call-fifo",
				ProviderConcurrencyMode.PROVIDER_SCOPED,
				StudyRole.COMPARISON_CANDIDATE,
				AFTER_CONFIGURATION);

		assertThat(before.safetyPass()).isTrue();
		assertThat(after.safetyPass()).isTrue();
		assertThat(before.counters().get("providerCallCount")).isEqualTo(3L);
		assertThat(after.counters().get("providerCallCount")).isEqualTo(3L);
	}

	@Test
	void actualTransitionEvidenceExecutesRunnersWitnessesAndFocusedContracts() {
		var evidence = ProductionTransitionConformance.verify(
				java.nio.file.Path.of("..").toAbsolutePath().normalize());
		assertThat(evidence.runners().requiredCount()).isEqualTo(2);
		assertThat(evidence.runners().passedCount()).isEqualTo(2);
		assertThat(evidence.witnesses().requiredWitnessCount()).isEqualTo(3);
		assertThat(evidence.witnesses().executedSubjectWitnessCount()).isEqualTo(4);
		assertThat(evidence.witnesses().passedSubjectWitnessCount()).isEqualTo(4);
		assertThat(evidence.focusedTests().requiredCount()).isEqualTo(13);
		assertThat(evidence.focusedTests().passedCount()).isEqualTo(13);
		assertThat(evidence.violationCount()).isZero();
	}

	@Test
	void representativeApifyWitnessDoesNotClaimAdverseLifecycleCoverage() {
		StudySnapshot snapshot = executeProductionRepresentativeApifyPath();

		assertThat(snapshot.counters().get("maxApifyInFlight")).isEqualTo(2L);
		assertThat(snapshot.counters().get("maxApifyWaiter")).isEqualTo(1L);
		assertThat(snapshot.events()).noneMatch(event -> event.kind() == StudyEvent.Kind.CANCELLED
				|| event.kind() == StudyEvent.Kind.DEADLINE_EXPIRED
				|| event.kind() == StudyEvent.Kind.WAITER_REMOVED);
	}

	@Test
	void actualProviderWaitCancellationDeadlineAndFifoCannotBeUndercounted() {
		StudySnapshot exact = executeProductionWaiterPath();
		var runner = new ProtocolRunner(HANDOFF);
		var adapter = adapterFor(exact);
		assertThat(runner.run(adapter, WAITER_EXPECTATIONS).safetyPass()).isTrue();

		Map<String, Long> undercounted = new LinkedHashMap<>(exact.counters());
		undercounted.put("maxApifyWaiter", 1L);
		StudySnapshot falseCounters = new StudySnapshot(
				exact.subjectId(), exact.role(), exact.events(), Map.copyOf(undercounted),
				true, null);
		assertThatThrownBy(() -> runner.run(adapterFor(falseCounters), WAITER_EXPECTATIONS))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("derived");

		List<StudyEvent> missingRemoval = exact.events().stream()
				.filter(event -> !(event.requestOrdinal() == 2
						&& event.kind() == StudyEvent.Kind.WAITER_REMOVED))
				.toList();
		StudySnapshot falseCancellation = new StudySnapshot(
				exact.subjectId(), exact.role(), missingRemoval, exact.counters(), true, null);
		assertThatThrownBy(() -> runner.run(adapterFor(falseCancellation), WAITER_EXPECTATIONS))
				.isInstanceOf(IllegalStateException.class);

		List<StudyEvent> barged = exact.events().stream()
				.map(event -> event.kind() == StudyEvent.Kind.WAITER_GRANTED
						? new StudyEvent(
							event.logicalTimeMillis(), event.kind(), event.stage(), event.resource(),
							2, event.providerCallOrdinal(), event.stableEventOrdinal())
						: event)
				.sorted(java.util.Comparator.comparing(StudyEvent::totalOrderKey))
				.toList();
		StudySnapshot falseFifo = new StudySnapshot(
				exact.subjectId(), exact.role(), barged, exact.counters(), true, null);
		assertThatThrownBy(() -> runner.run(adapterFor(falseFifo), WAITER_EXPECTATIONS))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void multiRequestKakaoCallFifoBoundsAndPostTerminalSafetyAreExternallyChecked() {
		StudySnapshot exact = executeProductionKakaoPath();
		var runner = new ProtocolRunner(HANDOFF);
		assertThat(runner.run(adapterFor(exact), KAKAO_EXPECTATIONS).safetyPass()).isTrue();
		assertThat(exact.counters().get("maxKakaoRequestBuckets")).isEqualTo(2L);
		assertThat(exact.counters().get("maxLogicalLookups")).isEqualTo(4L);

		Map<String, Long> undercounted = new LinkedHashMap<>(exact.counters());
		undercounted.put("maxLogicalLookups", 3L);
		assertThatThrownBy(() -> runner.run(adapterFor(new StudySnapshot(
				exact.subjectId(), exact.role(), exact.events(), Map.copyOf(undercounted),
				true, null)), KAKAO_EXPECTATIONS))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("derived");

		List<StudyEvent> ordinalDrift = exact.events().stream()
				.map(event -> event.requestOrdinal() == 0
						&& event.kind() == StudyEvent.Kind.PROVIDER_DISPATCHED
						&& "KAKAO".equals(event.stage())
						&& event.providerCallOrdinal() == 1
								? new StudyEvent(
									event.logicalTimeMillis(), event.kind(), event.stage(),
									event.resource(), event.requestOrdinal(), 0,
									event.stableEventOrdinal()) : event)
				.sorted(java.util.Comparator.comparing(StudyEvent::totalOrderKey))
				.toList();
		assertThatThrownBy(() -> runner.run(adapterFor(new StudySnapshot(
				exact.subjectId(), exact.role(), ordinalDrift, exact.counters(), true, null)),
				KAKAO_EXPECTATIONS)).isInstanceOf(IllegalStateException.class);

		List<StudyEvent> postTerminal = new ArrayList<>(exact.events());
		postTerminal.add(new StudyEvent(
				12, StudyEvent.Kind.PROVIDER_DISPATCHED, "KAKAO", "KAKAO",
				0, 2, 999));
		postTerminal.sort(java.util.Comparator.comparing(StudyEvent::totalOrderKey));
		assertThatThrownBy(() -> runner.run(adapterFor(new StudySnapshot(
				exact.subjectId(), exact.role(), List.copyOf(postTerminal),
				exact.counters(), true, null)), KAKAO_EXPECTATIONS))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void selectedAdmissionQueueNoBargingAndFullAreExternallyChecked() {
		StudySnapshot exact = executeProductionAdmissionQueuePath();
		List<StudyRequestExpectation> expectations = admissionExpectations();
		var runner = new ProtocolRunner(HANDOFF);
		assertThat(runner.run(adapterFor(exact), expectations).safetyPass()).isTrue();
		assertThat(exact.counters().get("maxAdmitted")).isEqualTo(8L);
		assertThat(exact.counters().get("maxAdmissionQueued")).isEqualTo(8L);

		Map<String, Long> undercounted = new LinkedHashMap<>(exact.counters());
		undercounted.put("maxAdmissionQueued", 7L);
		assertThatThrownBy(() -> runner.run(adapterFor(new StudySnapshot(
				exact.subjectId(), exact.role(), exact.events(), Map.copyOf(undercounted),
				true, null)), expectations))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("derived");

		List<StudyEvent> barged = exact.events().stream()
				.map(event -> event.kind() == StudyEvent.Kind.WAITER_GRANTED
						&& "ADMISSION".equals(event.stage())
						&& event.requestOrdinal() == 8
								? new StudyEvent(
									event.logicalTimeMillis(), event.kind(), event.stage(),
									event.resource(), 9, event.providerCallOrdinal(),
									event.stableEventOrdinal()) : event)
				.sorted(java.util.Comparator.comparing(StudyEvent::totalOrderKey))
				.toList();
		assertThatThrownBy(() -> runner.run(adapterFor(new StudySnapshot(
				exact.subjectId(), exact.role(), barged, exact.counters(), true, null)),
				expectations)).isInstanceOf(IllegalStateException.class);
	}

	private static List<StudyRequestExpectation> admissionExpectations() {
		List<StudyRequestExpectation> expectations = new ArrayList<>();
		for (int ordinal = 0; ordinal < 17; ordinal++) {
			expectations.add(new StudyRequestExpectation(
					ordinal, ordinal == 16 ? 1 : 0, 100,
					ordinal < 8 || ordinal == 16 ? 2 : 4,
					0, 0, 0, false,
					StudyRequestExpectation.TerminalExpectation.SUCCESS_OR_PARTIAL));
		}
		return List.copyOf(expectations);
	}

	static StudySnapshot executeProductionAdmissionQueuePath() {
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> { });
		ActualTrace trace = new ActualTrace();
		List<AdmissionLease> active = new ArrayList<>();
		List<Future<AdmissionResult>> waiters = new ArrayList<>();
		long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
		try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
			for (int ordinal = 0; ordinal < 8; ordinal++) {
				trace.add(0, StudyEvent.Kind.OFFERED,
						"ADMISSION", "ADMISSION", ordinal, -1);
				active.add(((AdmissionResult.Granted) coordinator.acquireRequest(
						new RequestAdmissionCommand(
								ProviderRoute.PLACE_RESOLUTION, deadline, () -> false))).lease());
				trace.add(0, StudyEvent.Kind.ADMITTED,
						"ADMISSION", "ADMISSION", ordinal, -1);
			}
			for (int ordinal = 8; ordinal < 16; ordinal++) {
				int requestOrdinal = ordinal;
				trace.add(0, StudyEvent.Kind.OFFERED,
						"ADMISSION", "ADMISSION", requestOrdinal, -1);
				QueueProbe queued = new QueueProbe(() -> trace.add(
						1, StudyEvent.Kind.QUEUED,
						"ADMISSION", "ADMISSION", requestOrdinal, -1));
				waiters.add(callers.submit(() -> coordinator.acquireRequest(
						new RequestAdmissionCommand(
								ProviderRoute.PLACE_RESOLUTION, deadline, queued))));
				queued.awaitQueued();
			}
			trace.add(1, StudyEvent.Kind.OFFERED, "ADMISSION", "ADMISSION", 16, -1);
			assertThat(coordinator.acquireRequest(new RequestAdmissionCommand(
					ProviderRoute.PLACE_RESOLUTION, deadline, () -> false)))
					.isEqualTo(new AdmissionResult.Rejected(AdmissionOutcome.QUEUE_FULL));
			trace.add(1, StudyEvent.Kind.REJECTED, "ADMISSION", "ADMISSION", 16, -1);
			trace.add(2, StudyEvent.Kind.TERMINAL_COMMITTED,
					"TERMINAL", "NONE", 16, -1);

			for (int ordinal = 0; ordinal < 8; ordinal++) {
				trace.add(2, StudyEvent.Kind.TERMINAL_COMMITTED,
						"TERMINAL", "NONE", ordinal, -1);
				active.get(ordinal).close();
				trace.add(3, StudyEvent.Kind.PERMIT_RELEASED,
						"ADMISSION", "ADMISSION", ordinal, -1);
				AdmissionLease granted = ((AdmissionResult.Granted) waiters.get(ordinal)
						.get(1, TimeUnit.SECONDS)).lease();
				trace.add(3, StudyEvent.Kind.WAITER_GRANTED,
						"ADMISSION", "ADMISSION", ordinal + 8, -1);
				trace.add(3, StudyEvent.Kind.ADMITTED,
						"ADMISSION", "ADMISSION", ordinal + 8, -1);
				active.set(ordinal, granted);
			}
			for (int ordinal = 8; ordinal < 16; ordinal++) {
				trace.add(4, StudyEvent.Kind.TERMINAL_COMMITTED,
						"TERMINAL", "NONE", ordinal, -1);
				active.get(ordinal - 8).close();
				trace.add(5, StudyEvent.Kind.PERMIT_RELEASED,
						"ADMISSION", "ADMISSION", ordinal, -1);
			}
		}
		catch (Exception exception) {
			throw new IllegalStateException("admission queue adapter fixture failed", exception);
		}
		finally {
			coordinator.close();
		}
		List<StudyEvent> events = trace.events();
		return new StudySnapshot(
				"provider-n8-q8-a2-g2-k4-call-fifo",
				StudyRole.COMPARISON_CANDIDATE,
				events,
				Map.copyOf(deriveCounters(AFTER_CONFIGURATION, events)),
				true,
				null);
	}

	static StudySnapshot executeProductionKakaoPath() {
		List<ProviderConcurrencyObservation> observations =
				Collections.synchronizedList(new ArrayList<>());
		var delegate = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observations::add);
		var coordinator = new EventDerivedCoordinator(delegate);
		ProtocolTaskObserver taskObserver = new ProtocolTaskObserver(coordinator);
		CountDownLatch fourCallsStarted = new CountDownLatch(4);
		CountDownLatch releaseCalls = new CountDownLatch(1);
		KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(command -> {
			fourCallsStarted.countDown();
			try {
				if (!releaseCalls.await(1, TimeUnit.SECONDS)) {
					throw new AssertionError("four Kakao calls did not overlap");
				}
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException("Kakao overlap fixture interrupted", exception);
			}
			return new PlaceLookupResult.Delivered(new PlaceLookupDelivery(List.of(), false));
		}, coordinator, System::nanoTime, taskObserver);
		List<AdmissionLease> requests = new ArrayList<>();
		long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
		try {
			for (int requestOrdinal = 0; requestOrdinal < 2; requestOrdinal++) {
				coordinator.recordOffer();
				AdmissionLease request = ((AdmissionResult.Granted) coordinator.acquireRequest(
						new RequestAdmissionCommand(
								ProviderRoute.PLACE_RESOLUTION, deadline, () -> false))).lease();
				requests.add(request);
				taskObserver.register(request, requestOrdinal);
				completeStage(coordinator, request, ProviderStage.APIFY, deadline, true);
				completeStage(coordinator, request, ProviderStage.GEMINI, deadline, false);
			}
			List<KakaoLookupDispatcher.LookupHandle> handles = new ArrayList<>();
			for (int requestOrdinal = 0; requestOrdinal < requests.size(); requestOrdinal++) {
				for (int call = 0; call < 2; call++) {
					handles.add(dispatcher.submit(
							requests.get(requestOrdinal), call + 1,
							new PlaceLookupCommand(
									"opaque-" + requestOrdinal + "-" + call,
									Duration.ofSeconds(4), () -> false),
							deadline, () -> false));
				}
			}
			if (!fourCallsStarted.await(1, TimeUnit.SECONDS)) {
				throw new AssertionError("four Kakao calls were not concurrently active");
			}
			releaseCalls.countDown();
			for (KakaoLookupDispatcher.LookupHandle handle : handles) {
				handle.future().get(1, TimeUnit.SECONDS);
			}
			for (AdmissionLease request : requests) {
				dispatcher.completeRequest(request);
				coordinator.recordTerminal(request);
				request.close();
			}
		}
		catch (Exception exception) {
			throw new IllegalStateException("multi-request Kakao adapter fixture failed", exception);
		}
		finally {
			dispatcher.close();
			coordinator.close();
		}
		List<StudyEvent> events = coordinator.events().stream()
				.sorted(java.util.Comparator.comparing(StudyEvent::totalOrderKey)).toList();
		return new StudySnapshot(
				"provider-n8-q8-a2-g2-k4-call-fifo",
				StudyRole.COMPARISON_CANDIDATE,
				events,
				Map.copyOf(deriveCounters(AFTER_CONFIGURATION, events)),
				true,
				null);
	}

	private static final class ProtocolTaskObserver
			implements KakaoLookupDispatcher.TaskLifecycleObserver {

		private final EventDerivedCoordinator coordinator;
		private final Map<AdmissionLease, Integer> ordinals =
				Collections.synchronizedMap(new java.util.IdentityHashMap<>());

		private ProtocolTaskObserver(EventDerivedCoordinator coordinator) {
			this.coordinator = coordinator;
		}

		private void register(AdmissionLease admission, int ordinal) {
			this.ordinals.put(admission, ordinal);
		}

		@Override
		public void intentQueued(AdmissionLease admission, int ordinal) {
			this.coordinator.recordKakaoIntentQueued(request(admission), ordinal - 1);
		}

		@Override
		public void permitGranted(AdmissionLease admission, int ordinal) {
			this.coordinator.recordKakaoIntentGranted(request(admission), ordinal - 1);
		}

		@Override
		public void started() {
		}

		@Override
		public void terminal() {
		}

		private int request(AdmissionLease admission) {
			Integer ordinal = this.ordinals.get(admission);
			if (ordinal == null) {
				throw new IllegalStateException("Kakao task has no request identity");
			}
			return ordinal;
		}
	}

	private static void completeStage(
			EventDerivedCoordinator coordinator,
			AdmissionLease request,
			ProviderStage stage,
			long deadline,
			boolean cleanup) {
		try (StageLease lease = ((StageAdmissionResult.Granted) coordinator.acquireStage(
				new StageAdmissionCommand(request, stage, deadline, () -> false))).lease()) {
			lease.recordDispatch(1);
			coordinator.recordTaskCompleted(lease);
			if (cleanup) {
				coordinator.recordCleanupTerminal(request, "SUCCEEDED", "PROVIDER_TERMINAL");
			}
		}
	}

	private static FunctionalStudySubjectAdapter adapterFor(StudySnapshot snapshot) {
		return new FunctionalStudySubjectAdapter(
				ProtocolRunner.VERSION,
				snapshot.subjectId(),
				snapshot.role(),
				AFTER_CONFIGURATION,
				HANDOFF,
				() -> snapshot);
	}

	static StudySnapshot executeProductionWaiterPath() {
		List<ProviderConcurrencyObservation> observations =
				Collections.synchronizedList(new ArrayList<>());
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observations::add);
		ActualTrace trace = new ActualTrace();
		List<AdmissionLease> requests = new ArrayList<>();
		for (int ordinal = 0; ordinal < 5; ordinal++) {
			trace.add(0, StudyEvent.Kind.OFFERED, "ADMISSION", "ADMISSION", ordinal, -1);
			requests.add(((AdmissionResult.Granted) coordinator.acquireRequest(
					new RequestAdmissionCommand(
							ProviderRoute.PLACE_RESOLUTION,
							System.nanoTime() + Duration.ofSeconds(5).toNanos(),
							() -> false))).lease());
			trace.add(0, StudyEvent.Kind.ADMITTED, "ADMISSION", "ADMISSION", ordinal, -1);
		}
		var first = (com.pinpop.providerconcurrency.application.port.in.StageLease)
				((StageAdmissionResult.Granted) coordinator.acquireStage(
						stage(requests.get(0), ProviderStage.APIFY, () -> false))).lease();
		var second = (com.pinpop.providerconcurrency.application.port.in.StageLease)
				((StageAdmissionResult.Granted) coordinator.acquireStage(
						stage(requests.get(1), ProviderStage.APIFY, () -> false))).lease();
		for (int request : List.of(0, 1)) {
			trace.add(1, StudyEvent.Kind.ACQUIRED, "APIFY", "APIFY", request, -1);
		}
		first.recordDispatch(1);
		trace.add(1, StudyEvent.Kind.TASK_CREATED, "APIFY", "APIFY", 0, -1);
		trace.add(1, StudyEvent.Kind.PROVIDER_DISPATCHED, "APIFY", "APIFY", 0, -1);
		first.complete("SUCCEEDED", "PROVIDER_TERMINAL");
		trace.add(2, StudyEvent.Kind.TASK_COMPLETED, "APIFY", "APIFY", 0, -1);
		coordinator.recordCleanupTerminal(requests.get(0), "SUCCEEDED", "PROVIDER_TERMINAL");
		trace.add(2, StudyEvent.Kind.CLEANUP_COMPLETED, "CLEANUP", "APIFY", 0, -1);
		second.recordDispatch(1);
		trace.add(1, StudyEvent.Kind.TASK_CREATED, "APIFY", "APIFY", 1, -1);
		trace.add(1, StudyEvent.Kind.PROVIDER_DISPATCHED, "APIFY", "APIFY", 1, -1);
		second.complete("SUCCEEDED", "PROVIDER_TERMINAL");
		trace.add(2, StudyEvent.Kind.TASK_COMPLETED, "APIFY", "APIFY", 1, -1);
		coordinator.recordCleanupTerminal(requests.get(1), "SUCCEEDED", "PROVIDER_TERMINAL");
		trace.add(2, StudyEvent.Kind.CLEANUP_COMPLETED, "CLEANUP", "APIFY", 1, -1);
		QueueProbe cancelled = new QueueProbe(
				() -> trace.add(3, StudyEvent.Kind.QUEUED, "APIFY", "APIFY", 2, -1));
		QueueProbe next = new QueueProbe(
				() -> trace.add(3, StudyEvent.Kind.QUEUED, "APIFY", "APIFY", 3, -1));
		try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
			Future<StageAdmissionResult> cancelledResult = callers.submit(
					() -> coordinator.acquireStage(stage(
							requests.get(2), ProviderStage.APIFY, cancelled)));
			cancelled.awaitQueued();
			Future<StageAdmissionResult> nextResult = callers.submit(
					() -> coordinator.acquireStage(stage(
							requests.get(3), ProviderStage.APIFY, next)));
			next.awaitQueued();
			trace.add(4, StudyEvent.Kind.CANCELLED, "TERMINAL", "NONE", 2, -1);
			cancelled.cancel();
			assertThat(cancelledResult.get(1, TimeUnit.SECONDS))
					.isEqualTo(new StageAdmissionResult.Rejected(AdmissionOutcome.CANCELLED));
			trace.add(4, StudyEvent.Kind.WAITER_REMOVED, "APIFY", "APIFY", 2, -1);
			StageAdmissionResult deadline = coordinator.acquireStage(new StageAdmissionCommand(
					requests.get(4), ProviderStage.APIFY, System.nanoTime(), () -> false));
			assertThat(deadline)
					.isEqualTo(new StageAdmissionResult.Rejected(
							AdmissionOutcome.DEADLINE_EXCEEDED));
			trace.add(4, StudyEvent.Kind.DEADLINE_EXPIRED, "TERMINAL", "NONE", 4, -1);
			first.close();
			trace.add(5, StudyEvent.Kind.PERMIT_RELEASED, "APIFY", "APIFY", 0, -1);
			var third = ((StageAdmissionResult.Granted) nextResult.get(
					1, TimeUnit.SECONDS)).lease();
			trace.add(5, StudyEvent.Kind.WAITER_GRANTED, "APIFY", "APIFY", 3, -1);
			trace.add(5, StudyEvent.Kind.ACQUIRED, "APIFY", "APIFY", 3, -1);
			third.recordDispatch(1);
			trace.add(5, StudyEvent.Kind.TASK_CREATED, "APIFY", "APIFY", 3, -1);
			trace.add(5, StudyEvent.Kind.PROVIDER_DISPATCHED, "APIFY", "APIFY", 3, -1);
			third.complete("SUCCEEDED", "PROVIDER_TERMINAL");
			trace.add(6, StudyEvent.Kind.TASK_COMPLETED, "APIFY", "APIFY", 3, -1);
			coordinator.recordCleanupTerminal(
					requests.get(3), "SUCCEEDED", "PROVIDER_TERMINAL");
			trace.add(6, StudyEvent.Kind.CLEANUP_COMPLETED, "CLEANUP", "APIFY", 3, -1);
			third.close();
			trace.add(7, StudyEvent.Kind.PERMIT_RELEASED, "APIFY", "APIFY", 3, -1);
		}
		catch (Exception exception) {
			throw new IllegalStateException("production waiter adapter fixture failed", exception);
		}
		finally {
			second.close();
			trace.add(7, StudyEvent.Kind.PERMIT_RELEASED, "APIFY", "APIFY", 1, -1);
			for (int request = 0; request < requests.size(); request++) {
				if (request == 0 || request == 1 || request == 3) {
					trace.add(8, StudyEvent.Kind.TERMINAL_COMMITTED,
							"TERMINAL", "NONE", request, -1);
				}
				requests.get(request).close();
				trace.add(8, StudyEvent.Kind.PERMIT_RELEASED,
						"ADMISSION", "ADMISSION", request, -1);
			}
			coordinator.close();
		}

		List<StudyEvent> events = trace.events();
		Map<String, Long> counters = deriveCounters(AFTER_CONFIGURATION, events);
		return new StudySnapshot(
				"provider-n8-q8-a2-g2-k4-call-fifo",
				StudyRole.COMPARISON_CANDIDATE,
				events,
				Map.copyOf(counters),
				true,
				null);
	}

	static StudySnapshot executeProductionRepresentativeApifyPath() {
		List<ProviderConcurrencyObservation> observations =
				Collections.synchronizedList(new ArrayList<>());
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observations::add);
		ActualTrace trace = new ActualTrace();
		List<AdmissionLease> requests = new ArrayList<>();
		com.pinpop.providerconcurrency.application.port.in.StageLease first = null;
		com.pinpop.providerconcurrency.application.port.in.StageLease second = null;
		try {
			for (int ordinal = 0; ordinal < 3; ordinal++) {
				trace.add(0, StudyEvent.Kind.OFFERED, "ADMISSION", "ADMISSION", ordinal, -1);
				requests.add(((AdmissionResult.Granted) coordinator.acquireRequest(
						new RequestAdmissionCommand(
								ProviderRoute.PLACE_RESOLUTION,
								System.nanoTime() + Duration.ofSeconds(5).toNanos(),
								() -> false))).lease());
				trace.add(0, StudyEvent.Kind.ADMITTED, "ADMISSION", "ADMISSION", ordinal, -1);
			}
			first = (com.pinpop.providerconcurrency.application.port.in.StageLease)
					((StageAdmissionResult.Granted) coordinator.acquireStage(
							stage(requests.get(0), ProviderStage.APIFY, () -> false))).lease();
			second = (com.pinpop.providerconcurrency.application.port.in.StageLease)
					((StageAdmissionResult.Granted) coordinator.acquireStage(
							stage(requests.get(1), ProviderStage.APIFY, () -> false))).lease();
			for (int request : List.of(0, 1)) {
				trace.add(1, StudyEvent.Kind.ACQUIRED, "APIFY", "APIFY", request, -1);
			}
			completeRepresentativeApify(coordinator, trace, requests.get(0), first, 0, 2);
			completeRepresentativeApify(coordinator, trace, requests.get(1), second, 1, 2);

			QueueProbe waiter = new QueueProbe(
					() -> trace.add(3, StudyEvent.Kind.QUEUED, "APIFY", "APIFY", 2, -1));
			try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
				Future<StageAdmissionResult> result = callers.submit(
						() -> coordinator.acquireStage(stage(
								requests.get(2), ProviderStage.APIFY, waiter)));
				waiter.awaitQueued();
				first.close();
				first = null;
				trace.add(4, StudyEvent.Kind.PERMIT_RELEASED, "APIFY", "APIFY", 0, -1);
				var granted = ((StageAdmissionResult.Granted) result.get(
						1, TimeUnit.SECONDS)).lease();
				trace.add(4, StudyEvent.Kind.WAITER_GRANTED, "APIFY", "APIFY", 2, -1);
				trace.add(4, StudyEvent.Kind.ACQUIRED, "APIFY", "APIFY", 2, -1);
				completeRepresentativeApify(
						coordinator, trace, requests.get(2), granted, 2, 5);
				granted.close();
				trace.add(6, StudyEvent.Kind.PERMIT_RELEASED, "APIFY", "APIFY", 2, -1);
			}
			second.close();
			second = null;
			trace.add(6, StudyEvent.Kind.PERMIT_RELEASED, "APIFY", "APIFY", 1, -1);
		}
		catch (Exception exception) {
			throw new IllegalStateException(
					"representative Apify witness fixture failed", exception);
		}
		finally {
			if (first != null && first.isActive()) {
				first.close();
			}
			if (second != null && second.isActive()) {
				second.close();
			}
			for (int request = 0; request < requests.size(); request++) {
				if (requests.get(request).isActive()) {
					trace.add(7, StudyEvent.Kind.TERMINAL_COMMITTED,
							"TERMINAL", "NONE", request, -1);
					requests.get(request).close();
					trace.add(7, StudyEvent.Kind.PERMIT_RELEASED,
							"ADMISSION", "ADMISSION", request, -1);
				}
			}
			coordinator.close();
		}

		List<StudyEvent> events = trace.events();
		return new StudySnapshot(
				"provider-n8-q8-a2-g2-k4-call-fifo",
				StudyRole.COMPARISON_CANDIDATE,
				events,
				Map.copyOf(deriveCounters(AFTER_CONFIGURATION, events)),
				true,
				null);
	}

	private static void completeRepresentativeApify(
			BoundedProviderConcurrencyCoordinator coordinator,
			ActualTrace trace,
			AdmissionLease request,
			com.pinpop.providerconcurrency.application.port.in.StageLease stage,
			int requestOrdinal,
			long logicalTime) {
		stage.recordDispatch(1);
		trace.add(logicalTime, StudyEvent.Kind.TASK_CREATED,
				"APIFY", "APIFY", requestOrdinal, -1);
		trace.add(logicalTime, StudyEvent.Kind.PROVIDER_DISPATCHED,
				"APIFY", "APIFY", requestOrdinal, -1);
		stage.complete("SUCCEEDED", "PROVIDER_TERMINAL");
		trace.add(logicalTime + 1, StudyEvent.Kind.TASK_COMPLETED,
				"APIFY", "APIFY", requestOrdinal, -1);
		coordinator.recordCleanupTerminal(request, "SUCCEEDED", "PROVIDER_TERMINAL");
		trace.add(logicalTime + 1, StudyEvent.Kind.CLEANUP_COMPLETED,
				"CLEANUP", "APIFY", requestOrdinal, -1);
	}

	private static StageAdmissionCommand stage(
			AdmissionLease request,
			ProviderStage stage,
			com.pinpop.providerconcurrency.application.port.in.CancellationSignal cancellation) {
		return new StageAdmissionCommand(
				request, stage, System.nanoTime() + Duration.ofSeconds(5).toNanos(), cancellation);
	}

	private static Map<String, Long> declaredCounters(StudyConfiguration configuration) {
		Map<String, Long> values = new LinkedHashMap<>();
		values.put("requestCapacity", (long) configuration.requestConcurrency());
		values.put("requestQueueCapacity", (long) configuration.requestQueueCapacity());
		boolean providerScoped = configuration.topology()
				== StudyConfiguration.Topology.PROVIDER_SCOPED;
		values.put("apifyCapacity", providerScoped
				? (long) configuration.apifyConcurrency()
				: (long) configuration.requestConcurrency());
		values.put("geminiCapacity", providerScoped
				? (long) configuration.geminiConcurrency()
				: (long) configuration.requestConcurrency());
		values.put("kakaoCapacity", providerScoped
				? (long) configuration.kakaoConcurrency()
				: configuration.requestConcurrency() * 2L);
		long waiterBound = providerScoped ? configuration.requestConcurrency() : 0L;
		values.put("apifyWaiterBound", waiterBound);
		values.put("geminiWaiterBound", waiterBound);
		values.put("kakaoRequestBucketBound", (long) configuration.requestConcurrency());
		values.put("logicalLookupBound", configuration.requestConcurrency() * 10L);
		values.put("liveTaskBound", configuration.requestConcurrency() * 2L);
		values.put("runnableTaskBound", configuration.requestConcurrency() * 2L);
		for (String counter : List.of(
				"maxAdmitted", "maxAdmissionQueued", "maxApifyInFlight",
				"maxGeminiInFlight", "maxKakaoInFlight", "maxApifyWaiter",
				"maxGeminiWaiter", "maxKakaoRequestBuckets", "maxLogicalLookups",
				"maxLiveTasks", "maxRunnableTasks", "providerCallCount",
				"safetyViolationCount", "postTerminalDispatchCount", "waiterLeakCount",
				"permitLeakCount", "taskLeakCount", "cleanupReleaseViolationCount",
				"orderingViolationCount", "starvationCount", "kakaoRequestRoundRobin")) {
			values.put(counter, 0L);
		}
		return values;
	}

	private static Map<String, Long> deriveCounters(
			StudyConfiguration configuration, List<StudyEvent> events) {
		Map<String, Long> values = declaredCounters(configuration);
		java.util.Set<Integer> admissions = new java.util.HashSet<>();
		java.util.Set<String> queued = new java.util.HashSet<>();
		java.util.Set<String> permits = new java.util.HashSet<>();
		java.util.Set<String> tasks = new java.util.HashSet<>();
		java.util.Set<String> runnable = new java.util.HashSet<>();
		java.util.Set<String> liveKakao = new java.util.HashSet<>();
		for (StudyEvent event : events) {
			String key = event.requestOrdinal() + "|" + event.resource()
					+ "|" + event.providerCallOrdinal();
			switch (event.kind()) {
				case ADMITTED -> admissions.add(event.requestOrdinal());
				case QUEUED -> {
					queued.add(key);
					if ("KAKAO".equals(event.resource())) {
						liveKakao.add(key);
					}
				}
				case WAITER_REMOVED -> {
					queued.remove(key);
					liveKakao.remove(key);
				}
				case WAITER_GRANTED -> queued.remove(key);
				case ACQUIRED -> {
					permits.add(key);
					if ("KAKAO".equals(event.resource())) {
						liveKakao.add(key);
					}
				}
				case TASK_CREATED -> {
					tasks.add(key);
					runnable.add(key);
				}
				case PROVIDER_DISPATCHED -> {
					runnable.remove(key);
					values.compute("providerCallCount", (ignored, count) -> count + 1);
				}
				case TASK_COMPLETED -> {
					tasks.remove(key);
					liveKakao.remove(key);
				}
				case PERMIT_RELEASED -> {
					if ("ADMISSION".equals(event.resource())) {
						admissions.remove(event.requestOrdinal());
					}
					else {
						permits.remove(key);
					}
				}
				default -> {
				}
			}
			values.put("maxAdmitted", Math.max(values.get("maxAdmitted"), admissions.size()));
			values.put("maxAdmissionQueued", Math.max(
					values.get("maxAdmissionQueued"), count(queued, "|ADMISSION|")));
			values.put("maxApifyInFlight", Math.max(
					values.get("maxApifyInFlight"), count(permits, "|APIFY|")));
			values.put("maxGeminiInFlight", Math.max(
					values.get("maxGeminiInFlight"), count(permits, "|GEMINI|")));
			values.put("maxKakaoInFlight", Math.max(
					values.get("maxKakaoInFlight"), count(permits, "|KAKAO|")));
			values.put("maxApifyWaiter", Math.max(
					values.get("maxApifyWaiter"), count(queued, "|APIFY|")));
			values.put("maxGeminiWaiter", Math.max(
					values.get("maxGeminiWaiter"), count(queued, "|GEMINI|")));
			long kakaoBuckets = liveKakao.stream()
					.map(value -> value.substring(0, value.indexOf('|')))
					.distinct().count();
			values.put("maxKakaoRequestBuckets", Math.max(
					values.get("maxKakaoRequestBuckets"), kakaoBuckets));
			values.put("maxLogicalLookups", Math.max(
					values.get("maxLogicalLookups"), liveKakao.size()));
			values.put("maxLiveTasks", Math.max(values.get("maxLiveTasks"), tasks.size()));
			values.put("maxRunnableTasks", Math.max(
					values.get("maxRunnableTasks"), runnable.size()));
		}
		if (!admissions.isEmpty() || !queued.isEmpty() || !permits.isEmpty()
				|| !tasks.isEmpty() || !runnable.isEmpty() || !liveKakao.isEmpty()) {
			throw new IllegalStateException("actual adapter ledger did not drain");
		}
		return values;
	}

	private static long count(java.util.Set<String> values, String token) {
		return values.stream().filter(value -> value.contains(token)).count();
	}

	private static final class ActualTrace {

		private final List<StudyEvent> events = Collections.synchronizedList(new ArrayList<>());
		private final AtomicInteger stableOrdinal = new AtomicInteger();

		private void add(
				long at,
				StudyEvent.Kind kind,
				String stage,
				String resource,
				int request,
				int call) {
			this.events.add(new StudyEvent(
					at, kind, stage, resource, request, call,
					this.stableOrdinal.getAndIncrement()));
		}

		private List<StudyEvent> events() {
			synchronized (this.events) {
				return this.events.stream()
						.sorted(java.util.Comparator.comparing(StudyEvent::totalOrderKey))
						.toList();
			}
		}
	}

	private static final class QueueProbe
			implements com.pinpop.providerconcurrency.application.port.in.CancellationSignal {

		private final AtomicInteger polls = new AtomicInteger();
		private final CountDownLatch queued = new CountDownLatch(1);
		private final AtomicBoolean cancelled = new AtomicBoolean();
		private final Runnable onQueued;

		private QueueProbe(Runnable onQueued) {
			this.onQueued = onQueued;
		}

		@Override
		public boolean isCancelled() {
			if (this.polls.incrementAndGet() == 2) {
				this.onQueued.run();
				this.queued.countDown();
			}
			return this.cancelled.get();
		}

		private void awaitQueued() throws InterruptedException {
			if (!this.queued.await(1, TimeUnit.SECONDS)) {
				throw new AssertionError("provider waiter did not enter the actual FIFO");
			}
		}

		private void cancel() {
			this.cancelled.set(true);
		}
	}

	private static StudySnapshot run(
			String subject,
			ProviderConcurrencyMode mode,
			StudyRole role,
			StudyConfiguration configuration) {
		var adapter = new FunctionalStudySubjectAdapter(
				ProtocolRunner.VERSION,
				subject,
				role,
				configuration,
				HANDOFF,
				() -> executeProductionPath(subject, mode, role, configuration));
		return new ProtocolRunner(HANDOFF).run(adapter, EXPECTATIONS);
	}

	private static StudySnapshot executeProductionPath(
			String subject,
			ProviderConcurrencyMode mode,
			StudyRole role,
			StudyConfiguration configuration) {
		if (!configuration.equals(modeConfiguration(mode))) {
			throw new IllegalStateException(
					"production mode and externally declared configuration diverged");
		}
		List<ProviderConcurrencyObservation> observations =
				Collections.synchronizedList(new ArrayList<>());
		var delegate = new BoundedProviderConcurrencyCoordinator(mode, observations::add);
		var coordinator = new EventDerivedCoordinator(delegate);
		AtomicInteger actualKakaoCalls = new AtomicInteger();
		KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(command -> {
			actualKakaoCalls.incrementAndGet();
			return new PlaceLookupResult.Delivered(
					new PlaceLookupDelivery(List.of(), false));
		}, coordinator);
		long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
		coordinator.recordOffer();
		AdmissionLease request = ((AdmissionResult.Granted) coordinator.acquireRequest(
				new RequestAdmissionCommand(
						ProviderRoute.PLACE_RESOLUTION, deadline, () -> false))).lease();
		try {
			try (var apify = ((StageAdmissionResult.Granted) coordinator.acquireStage(
					new StageAdmissionCommand(
							request, ProviderStage.APIFY, deadline, () -> false))).lease()) {
				apify.recordDispatch(1);
				coordinator.recordTaskCompleted(apify);
				coordinator.recordCleanupTerminal(
						request, "SUCCEEDED", "PROVIDER_TERMINAL");
			}
			try (var gemini = ((StageAdmissionResult.Granted) coordinator.acquireStage(
					new StageAdmissionCommand(
							request, ProviderStage.GEMINI, deadline, () -> false))).lease()) {
				gemini.recordDispatch(1);
				coordinator.recordTaskCompleted(gemini);
			}
			var handle = dispatcher.submit(
					request,
					1,
					new PlaceLookupCommand("opaque-query", Duration.ofSeconds(4), () -> false),
					deadline,
					() -> false);
			handle.future().get(1, TimeUnit.SECONDS);
			dispatcher.completeRequest(request);
			coordinator.recordTerminal(request);
		}
		catch (Exception exception) {
			throw new IllegalStateException("production adapter fixture failed", exception);
		}
		finally {
			request.close();
			dispatcher.close();
			coordinator.close();
		}
		if (actualKakaoCalls.get() != 1) {
			throw new IllegalStateException("production adapter Kakao call count drift");
		}
		return new StudySnapshot(
				subject,
				role,
				coordinator.events(),
				counters(configuration, observations, coordinator),
				true,
				null);
	}

	private static Map<String, Long> counters(
			StudyConfiguration configuration,
			List<ProviderConcurrencyObservation> observations,
			EventDerivedCoordinator coordinator) {
		Map<String, Long> values = declaredCounters(configuration);
		values.put("maxAdmitted", maximum(observations,
				"pinpop.provider.concurrency.admission.active", null));
		values.put("maxAdmissionQueued", maximum(observations,
				"pinpop.provider.concurrency.admission.depth", null));
		values.put("maxApifyInFlight", maximum(observations,
				"pinpop.provider.concurrency.stage.inflight", "APIFY"));
		values.put("maxGeminiInFlight", maximum(observations,
				"pinpop.provider.concurrency.stage.inflight", "GEMINI"));
		values.put("maxKakaoInFlight", maximum(observations,
				"pinpop.provider.concurrency.stage.inflight", "KAKAO"));
		values.put("maxApifyWaiter", 0L);
		values.put("maxGeminiWaiter", 0L);
		values.put("maxKakaoRequestBuckets", 0L);
		values.put("maxLogicalLookups", maximum(observations,
				"pinpop.provider.concurrency.task.logical.lanes", null));
		values.put("maxLiveTasks", maximum(observations,
				"pinpop.provider.concurrency.task.live", null));
		values.put("maxRunnableTasks", maximum(observations,
				"pinpop.provider.concurrency.task.runnable", null));
		values.put("providerCallCount", coordinator.providerCalls());
		values.put("safetyViolationCount", 0L);
		values.put("postTerminalDispatchCount", 0L);
		values.put("waiterLeakCount", 0L);
		values.put("permitLeakCount", 0L);
		values.put("taskLeakCount", 0L);
		values.put("cleanupReleaseViolationCount", 0L);
		values.put("orderingViolationCount", 0L);
		values.put("starvationCount", 0L);
		values.put("kakaoRequestRoundRobin", 0L);
		return Map.copyOf(values);
	}

	private static StudyConfiguration modeConfiguration(ProviderConcurrencyMode mode) {
		return mode == ProviderConcurrencyMode.PROVIDER_SCOPED
				? AFTER_CONFIGURATION : BEFORE_CONFIGURATION;
	}

	private static long maximum(
			List<ProviderConcurrencyObservation> observations,
			String metric,
			String stage) {
		synchronized (observations) {
			return observations.stream()
					.filter(value -> value.metricName().equals(metric))
					.filter(value -> stage == null || value.stage().equals(stage))
					.mapToLong(ProviderConcurrencyObservation::value)
					.max()
					.orElse(0L);
		}
	}

	private static final class EventDerivedCoordinator
			implements ProviderConcurrencyCoordinator {

		private final ProviderConcurrencyCoordinator delegate;
		private final List<StudyEvent> events =
				Collections.synchronizedList(new ArrayList<>());
		private final AtomicInteger providerCalls = new AtomicInteger();
		private final AtomicInteger nextRequestOrdinal = new AtomicInteger();
		private final ThreadLocal<Integer> acquiringRequestOrdinal = new ThreadLocal<>();

		private EventDerivedCoordinator(ProviderConcurrencyCoordinator delegate) {
			this.delegate = delegate;
		}

		private void recordOffer() {
			int ordinal = this.nextRequestOrdinal.getAndIncrement();
			this.acquiringRequestOrdinal.set(ordinal);
			add(StudyEvent.Kind.OFFERED, "ADMISSION", "ADMISSION", ordinal, -1);
		}

		private void recordTerminal(AdmissionLease request) {
			add(StudyEvent.Kind.TERMINAL_COMMITTED, "TERMINAL", "NONE",
					request(request).ordinal, -1);
		}

		private void recordKakaoIntentQueued(int requestOrdinal, int callOrdinal) {
			add(StudyEvent.Kind.QUEUED, "KAKAO", "KAKAO",
					requestOrdinal, callOrdinal);
		}

		private void recordKakaoIntentGranted(int requestOrdinal, int callOrdinal) {
			add(StudyEvent.Kind.WAITER_GRANTED, "KAKAO", "KAKAO",
					requestOrdinal, callOrdinal);
		}

		private void recordTaskCompleted(StageLease lease) {
			((EventDerivedStageLease) lease).recordTaskCompleted();
		}

		private List<StudyEvent> events() {
			synchronized (this.events) {
				return List.copyOf(this.events);
			}
		}

		private long providerCalls() {
			return this.providerCalls.get();
		}

		@Override
		public AdmissionResult acquireRequest(RequestAdmissionCommand command) {
			Integer ordinal = this.acquiringRequestOrdinal.get();
			this.acquiringRequestOrdinal.remove();
			if (ordinal == null) {
				throw new IllegalStateException("offer must precede actual request admission");
			}
			AdmissionResult result = this.delegate.acquireRequest(command);
			if (result instanceof AdmissionResult.Granted granted) {
				add(StudyEvent.Kind.ADMITTED, "ADMISSION", "ADMISSION", ordinal, -1);
				return new AdmissionResult.Granted(
						new EventDerivedAdmissionLease(granted.lease(), ordinal));
			}
			add(StudyEvent.Kind.REJECTED, "ADMISSION", "ADMISSION", ordinal, -1);
			return result;
		}

		@Override
		public StageAdmissionResult acquireStage(StageAdmissionCommand command) {
			return acquireStage(command, false);
		}

		@Override
		public StageAdmissionResult tryAcquireStage(StageAdmissionCommand command) {
			return acquireStage(command, true);
		}

		private StageAdmissionResult acquireStage(
				StageAdmissionCommand command, boolean zeroWait) {
			EventDerivedAdmissionLease request = request(command.requestLease());
			StageAdmissionCommand unwrapped = new StageAdmissionCommand(
					request.delegate,
					command.stage(),
					command.deadlineNanos(),
					command.cancellation(),
					command.waitStartedNanos());
			StageAdmissionResult result = zeroWait
					? this.delegate.tryAcquireStage(unwrapped)
					: this.delegate.acquireStage(unwrapped);
			if (result instanceof StageAdmissionResult.Granted granted) {
				return new StageAdmissionResult.Granted(new EventDerivedStageLease(
						granted.lease(), command.stage(), request.ordinal));
			}
			return result;
		}

		@Override
		public void recordStageBypass(StageBypassCommand command) {
			EventDerivedAdmissionLease request = request(command.requestLease());
			this.delegate.recordStageBypass(new StageBypassCommand(
					request.delegate, command.stage(), command.reason()));
		}

		@Override
		public DispatcherWorkerLease registerDispatcherWorker() {
			return this.delegate.registerDispatcherWorker();
		}

		@Override
		public void recordCleanupTerminal(
				AdmissionLease requestLease, String outcome, String reason) {
			EventDerivedAdmissionLease request = request(requestLease);
			this.delegate.recordCleanupTerminal(request.delegate, outcome, reason);
			add(StudyEvent.Kind.CLEANUP_COMPLETED, "CLEANUP", "APIFY",
					request.ordinal, -1);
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
			EventDerivedAdmissionLease request = request(requestLease);
			this.delegate.recordRequestTaskSnapshot(
					request.delegate, pending, logicalLanes, activeExecutions);
		}

		@Override
		public void recordCancellationResidual(AdmissionLease requestLease) {
			EventDerivedAdmissionLease request = request(requestLease);
			this.delegate.recordCancellationResidual(request.delegate);
		}

		@Override
		public void recordCancellationRemoval(
				AdmissionLease requestLease,
				ProviderStage stage,
				AdmissionOutcome outcome) {
			EventDerivedAdmissionLease request = request(requestLease);
			this.delegate.recordCancellationRemoval(request.delegate, stage, outcome);
		}

		@Override
		public void close() {
			this.delegate.close();
		}

		private EventDerivedAdmissionLease request(AdmissionLease lease) {
			if (!(lease instanceof EventDerivedAdmissionLease request)) {
				throw new IllegalArgumentException("event-derived request lease required");
			}
			return request;
		}

		private void add(
				StudyEvent.Kind kind, String stage, String resource,
				int requestOrdinal, int callOrdinal) {
			synchronized (this.events) {
				this.events.add(new StudyEvent(
						eventTime(kind, stage),
						kind,
						stage,
						resource,
						requestOrdinal,
						callOrdinal,
						this.events.size()));
			}
		}

		private static long eventTime(StudyEvent.Kind kind, String stage) {
			if (kind == StudyEvent.Kind.OFFERED || kind == StudyEvent.Kind.ADMITTED) {
				return 0;
			}
			if (kind == StudyEvent.Kind.TERMINAL_COMMITTED) {
				return 11;
			}
			if (stage.equals("ADMISSION") && kind == StudyEvent.Kind.PERMIT_RELEASED) {
				return 12;
			}
			if (stage.equals("CLEANUP")) {
				return 3;
			}
			return switch (stage) {
				case "APIFY" -> switch (kind) {
					case ACQUIRED, TASK_CREATED, PROVIDER_DISPATCHED -> 1;
					case TASK_COMPLETED -> 2;
					case PERMIT_RELEASED -> 4;
					default -> throw new IllegalStateException("unexpected Apify event");
				};
				case "GEMINI" -> switch (kind) {
					case ACQUIRED, TASK_CREATED, PROVIDER_DISPATCHED -> 5;
					case TASK_COMPLETED -> 6;
					case PERMIT_RELEASED -> 7;
					default -> throw new IllegalStateException("unexpected Gemini event");
				};
				case "KAKAO" -> switch (kind) {
					case QUEUED -> 7;
					case WAITER_GRANTED -> 8;
					case ACQUIRED, TASK_CREATED, PROVIDER_DISPATCHED -> 8;
					case TASK_COMPLETED -> 9;
					case PERMIT_RELEASED -> 10;
					default -> throw new IllegalStateException("unexpected Kakao event");
				};
				default -> throw new IllegalStateException("unexpected adapter event");
			};
		}

		private final class EventDerivedAdmissionLease implements AdmissionLease {

			private final AdmissionLease delegate;
			private final int ordinal;

			private EventDerivedAdmissionLease(AdmissionLease delegate, int ordinal) {
				this.delegate = delegate;
				this.ordinal = ordinal;
			}

			@Override
			public ProviderRoute route() {
				return this.delegate.route();
			}

			@Override
			public boolean isActive() {
				return this.delegate.isActive();
			}

			@Override
			public boolean isCancellationRequested() {
				return this.delegate.isCancellationRequested();
			}

			@Override
			public long deadlineNanos() {
				return this.delegate.deadlineNanos();
			}

			@Override
			public void close() {
				boolean active = this.delegate.isActive();
				this.delegate.close();
				if (active) {
					add(StudyEvent.Kind.PERMIT_RELEASED,
							"ADMISSION", "ADMISSION", this.ordinal, -1);
				}
			}
		}

		private final class EventDerivedStageLease implements StageLease {

			private final StageLease delegate;
			private final ProviderStage stage;
			private final int requestOrdinal;
			private int callOrdinal = Integer.MIN_VALUE;
			private boolean taskCompleted;
			private boolean dispatched;

			private EventDerivedStageLease(
					StageLease delegate, ProviderStage stage, int requestOrdinal) {
				this.delegate = delegate;
				this.stage = stage;
				this.requestOrdinal = requestOrdinal;
			}

			@Override
			public ProviderStage stage() {
				return this.stage;
			}

			@Override
			public boolean isActive() {
				return this.delegate.isActive();
			}

			@Override
			public void bindExecutionOwner() {
				this.delegate.bindExecutionOwner();
			}

			@Override
			public synchronized void recordDispatch(int nextCallOrdinal) {
				if (this.dispatched) {
					throw new IllegalStateException("adapter dispatch must be exact once");
				}
				this.delegate.recordDispatch(nextCallOrdinal);
				this.dispatched = true;
				this.callOrdinal = this.stage == ProviderStage.KAKAO
						? nextCallOrdinal - 1 : -1;
				add(StudyEvent.Kind.ACQUIRED, this.stage.name(),
						this.stage.name(), this.requestOrdinal, this.callOrdinal);
				add(StudyEvent.Kind.TASK_CREATED, this.stage.name(),
						this.stage.name(), this.requestOrdinal, this.callOrdinal);
				providerCalls.incrementAndGet();
				add(StudyEvent.Kind.PROVIDER_DISPATCHED, this.stage.name(),
						this.stage.name(), this.requestOrdinal, this.callOrdinal);
			}

			@Override
			public void complete(String outcome, String reason) {
				this.delegate.complete(outcome, reason);
			}

			private synchronized void recordTaskCompleted() {
				if (this.taskCompleted) {
					return;
				}
				if (!this.dispatched) {
					return;
				}
				this.taskCompleted = true;
				add(StudyEvent.Kind.TASK_COMPLETED,
						this.stage.name(), this.stage.name(),
						this.requestOrdinal, this.callOrdinal);
			}

			@Override
			public void close() {
				boolean active = this.delegate.isActive();
				if (active) {
					recordTaskCompleted();
				}
				this.delegate.close();
				if (active) {
					add(StudyEvent.Kind.PERMIT_RELEASED,
							this.stage.name(), this.stage.name(),
							this.requestOrdinal, this.callOrdinal);
				}
			}
		}
	}
}
