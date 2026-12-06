package com.pinpop.placeresolution.concurrencystudy;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import com.pinpop.placeresolution.concurrencystudy.adapter.FunctionalStudySubjectAdapter;
import com.pinpop.placeresolution.concurrencystudy.adapter.ProtocolRunner;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyConfiguration;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyEvent;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyHandoffIdentity;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyRequestExpectation;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyRole;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudySnapshot;
import org.junit.jupiter.api.Test;

class AdapterContractTest {

	private static final StudyHandoffIdentity HANDOFF = new StudyHandoffIdentity(
			"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
			"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
	private final ProtocolRunner runner = new ProtocolRunner(HANDOFF);
	private static final String SUBJECT = "global-n1-q0-fifo";

	@Test
	void versionAlternativeNamespaceAndSnapshotIdentityDriftFailClosed() {
		assertThatThrownBy(() -> run(adapter(
				"v0", SUBJECT, SUBJECT, orderedEvents())))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> run(adapter(
				ProtocolRunner.VERSION, "alt-unbounded-queue",
				"alt-unbounded-queue", orderedEvents())))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> run(adapter(
				ProtocolRunner.VERSION, SUBJECT, "different", orderedEvents())))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void outsideGridAndAdapterOwnedOrEmptyExpectationsFailClosed() {
		assertThatThrownBy(() -> this.runner.run(adapter(
				ProtocolRunner.VERSION, "global-n3-q999-fifo",
				"global-n3-q999-fifo", orderedEvents()), expectations()))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("approved global grid");
		assertThatThrownBy(() -> this.runner.run(adapter(
				ProtocolRunner.VERSION, SUBJECT, SUBJECT, orderedEvents()), List.of()))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("supplied by runner");
	}

	@Test
	void subjectRolePreAdmissionProviderCostAndPermitLeakFailClosed() {
		FunctionalStudySubjectAdapter wrongRole = new FunctionalStudySubjectAdapter(
				ProtocolRunner.VERSION,
				"current-global-fail-fast",
				StudyRole.COMPARISON_CANDIDATE,
				new StudyConfiguration(
						StudyConfiguration.Topology.CURRENT_GLOBAL_FAIL_FAST,
						1, 0, 1, 1, 1, StudyConfiguration.KakaoFairness.CALL_FIFO),
				HANDOFF,
				() -> new StudySnapshot(
						"current-global-fail-fast", StudyRole.COMPARISON_CANDIDATE,
						orderedEvents(), validCounters(), true, null));
		assertThatThrownBy(() -> this.runner.run(wrongRole, expectations()))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("approved subject role");

		List<StudyEvent> eager = List.of(
				new StudyEvent(0, StudyEvent.Kind.OFFERED, "ADMISSION", 0, -1),
				new StudyEvent(1, StudyEvent.Kind.ACQUIRED, "APIFY", 0, -1));
		assertThatThrownBy(() -> run(adapter(
				ProtocolRunner.VERSION, SUBJECT, SUBJECT, eager)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("before admission");

		List<StudyEvent> leaked = new java.util.ArrayList<>(orderedEvents());
		leaked.removeIf(event -> event.kind() == StudyEvent.Kind.PERMIT_RELEASED
				&& "APIFY".equals(event.resource()));
		assertThatThrownBy(() -> run(adapter(
				ProtocolRunner.VERSION, SUBJECT, SUBJECT, leaked)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("lifecycle did not drain");

		List<StudyEvent> earlyCleanup = new java.util.ArrayList<>();
		earlyCleanup.add(new StudyEvent(
				0, StudyEvent.Kind.CLEANUP_COMPLETED, "CLEANUP", "APIFY", 0, -1, 0));
		earlyCleanup.addAll(orderedEvents());
		assertThatThrownBy(() -> run(adapter(
				ProtocolRunner.VERSION, SUBJECT, SUBJECT, earlyCleanup)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("detached from Apify");
	}

	@Test
	void runtimeOrderedEventsCannotReplaceLogicalTimeOrder() {
		List<StudyEvent> reversed = List.of(
				new StudyEvent(2, StudyEvent.Kind.OFFERED, "ADMISSION", 0, -1),
				new StudyEvent(1, StudyEvent.Kind.OFFERED, "ADMISSION", 1, -1));

		assertThatThrownBy(() -> run(adapter(
				ProtocolRunner.VERSION, SUBJECT, SUBJECT, reversed)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("full logical total order");
	}

	@Test
	void sameTimeSwapDuplicateKeyFalseSafetyAndUnknownCounterFailClosed() {
		List<StudyEvent> sameTimeSwap = List.of(
				new StudyEvent(0, StudyEvent.Kind.OFFERED, "ADMISSION", 1, -1),
				new StudyEvent(0, StudyEvent.Kind.OFFERED, "ADMISSION", 0, -1));
		assertThatThrownBy(() -> run(adapter(
				ProtocolRunner.VERSION, SUBJECT, SUBJECT, sameTimeSwap)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("full logical total order");

		StudyEvent duplicate = new StudyEvent(
				0, StudyEvent.Kind.OFFERED, "ADMISSION", 0, -1);
		assertThatThrownBy(() -> run(adapter(
				ProtocolRunner.VERSION, SUBJECT, SUBJECT,
				java.util.List.of(duplicate, duplicate))))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("full logical total order");

		Map<String, Long> falseSafety = new java.util.HashMap<>(validCounters());
		falseSafety.put("postTerminalDispatchCount", 1L);
		assertThatThrownBy(() -> run(adapterWithCounters(
				SUBJECT, orderedEvents(), falseSafety, true, null)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("safety verdict");

		Map<String, Long> unknown = new java.util.HashMap<>(validCounters());
		unknown.put("unknown", 0L);
		assertThatThrownBy(() -> run(adapterWithCounters(
				SUBJECT, orderedEvents(), unknown, true, null)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("counter contract");
	}

	@Test
	void protocolDecisionDigestStageResourceAndCallOrdinalDriftFailClosed() {
		StudyHandoffIdentity wrong = new StudyHandoffIdentity(
				"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
				HANDOFF.decisionDigest());
		FunctionalStudySubjectAdapter wrongDigest = new FunctionalStudySubjectAdapter(
				ProtocolRunner.VERSION, SUBJECT, StudyRole.COMPARISON_CANDIDATE,
				configuration(), wrong,
				() -> new StudySnapshot(
						SUBJECT, StudyRole.COMPARISON_CANDIDATE, orderedEvents(),
						validCounters(), true, null));
		assertThatThrownBy(() -> this.runner.run(wrongDigest, expectations()))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("handoff digest");

		List<StudyEvent> wrongResource = new java.util.ArrayList<>(orderedEvents());
		wrongResource.set(2, new StudyEvent(
				1, StudyEvent.Kind.ACQUIRED, "APIFY", "GEMINI", 0, -1, 0));
		assertThatThrownBy(() -> run(adapter(
				ProtocolRunner.VERSION, SUBJECT, SUBJECT, wrongResource)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("stage/resource");

		List<StudyEvent> ordinalTen = List.of(
				new StudyEvent(0, StudyEvent.Kind.OFFERED, "ADMISSION", 0, -1),
				new StudyEvent(0, StudyEvent.Kind.ADMITTED, "ADMISSION", 0, -1),
				new StudyEvent(1, StudyEvent.Kind.ACQUIRED, "KAKAO", 0, 10));
		assertThatThrownBy(() -> run(adapter(
				ProtocolRunner.VERSION, SUBJECT, SUBJECT, ordinalTen)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("call ordinal");
	}

	@Test
	void terminalSignalsAndKakaoPolicyAreClosedAndRunnerOwned() {
		List<StudyEvent> competingSignal = new java.util.ArrayList<>(orderedEvents());
		competingSignal.add(new StudyEvent(
				4, StudyEvent.Kind.CANCELLED, "TERMINAL", "NONE", 0, -1, 0));
		assertThatThrownBy(() -> run(adapter(
				ProtocolRunner.VERSION, SUBJECT, SUBJECT, competingSignal)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("terminal script");

		assertThatThrownBy(() -> runPolicyViolation(
				StudyConfiguration.KakaoFairness.REQUEST_ROUND_ROBIN, 0))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("waiter grant barged");
		assertThatThrownBy(() -> runPolicyViolation(
				StudyConfiguration.KakaoFairness.CALL_FIFO, 1))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("waiter grant barged");
	}

	@Test
	void eventDerivedConcurrencyCannotBeUnderReportedByAdapterCounters() {
		List<StudyEvent> events = List.of(
				new StudyEvent(0, StudyEvent.Kind.OFFERED, "ADMISSION", 0, -1),
				new StudyEvent(0, StudyEvent.Kind.OFFERED, "ADMISSION", 1, -1),
				new StudyEvent(0, StudyEvent.Kind.ADMITTED, "ADMISSION", 0, -1),
				new StudyEvent(0, StudyEvent.Kind.ADMITTED, "ADMISSION", 1, -1),
				new StudyEvent(1, StudyEvent.Kind.TERMINAL_COMMITTED, "TERMINAL", 0, -1),
				new StudyEvent(1, StudyEvent.Kind.TERMINAL_COMMITTED, "TERMINAL", 1, -1),
				new StudyEvent(2, StudyEvent.Kind.PERMIT_RELEASED, "ADMISSION", 0, -1),
				new StudyEvent(2, StudyEvent.Kind.PERMIT_RELEASED, "ADMISSION", 1, -1));
		Map<String, Long> counters = new java.util.HashMap<>(validCounters());
		counters.put("providerCallCount", 0L);
		counters.put("maxApifyInFlight", 0L);
		counters.put("maxLiveTasks", 0L);
		counters.put("maxRunnableTasks", 0L);
		FunctionalStudySubjectAdapter underReported = new FunctionalStudySubjectAdapter(
				ProtocolRunner.VERSION, SUBJECT, StudyRole.COMPARISON_CANDIDATE,
				configuration(), HANDOFF,
				() -> new StudySnapshot(
						SUBJECT, StudyRole.COMPARISON_CANDIDATE, events,
						counters, true, null));
		List<StudyRequestExpectation> expected = List.of(
				new StudyRequestExpectation(
						0, 0, 90_000, 1, 0, 0, 0, false,
						StudyRequestExpectation.TerminalExpectation.SUCCESS_OR_PARTIAL),
				new StudyRequestExpectation(
						1, 0, 90_000, 1, 0, 0, 0, false,
						StudyRequestExpectation.TerminalExpectation.SUCCESS_OR_PARTIAL));

		assertThatThrownBy(() -> this.runner.run(underReported, expected))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("safety verdict");
	}

	private static StudySnapshot runPolicyViolation(
			StudyConfiguration.KakaoFairness fairness, int wrongSecondRequest) {
		String suffix = fairness == StudyConfiguration.KakaoFairness.REQUEST_ROUND_ROBIN
				? "request-rr" : "call-fifo";
		String subject = "provider-n2-q0-a1-g1-k2-" + suffix;
		StudyConfiguration configuration = new StudyConfiguration(
				StudyConfiguration.Topology.PROVIDER_SCOPED,
				2, 0, 1, 1, 2, fairness);
		List<StudyEvent> events = List.of(
				new StudyEvent(0, StudyEvent.Kind.OFFERED, "ADMISSION", 0, -1),
				new StudyEvent(0, StudyEvent.Kind.OFFERED, "ADMISSION", 1, -1),
				new StudyEvent(0, StudyEvent.Kind.ADMITTED, "ADMISSION", 0, -1),
				new StudyEvent(0, StudyEvent.Kind.ADMITTED, "ADMISSION", 1, -1),
				new StudyEvent(1, StudyEvent.Kind.QUEUED, "KAKAO", 0, 0),
				new StudyEvent(1, StudyEvent.Kind.QUEUED, "KAKAO", 0, 1),
				new StudyEvent(2, StudyEvent.Kind.QUEUED, "KAKAO", 1, 0),
				new StudyEvent(4, StudyEvent.Kind.WAITER_GRANTED, "KAKAO", 0, 0),
				new StudyEvent(5, StudyEvent.Kind.WAITER_GRANTED, "KAKAO",
						wrongSecondRequest, wrongSecondRequest == 0 ? 1 : 0));
		FunctionalStudySubjectAdapter adapter = new FunctionalStudySubjectAdapter(
				ProtocolRunner.VERSION, subject, StudyRole.COMPARISON_CANDIDATE,
				configuration, HANDOFF,
				() -> new StudySnapshot(
						subject, StudyRole.COMPARISON_CANDIDATE, events,
						validCounters(), true, null));
		return new ProtocolRunner(HANDOFF).run(adapter, List.of(
				new StudyRequestExpectation(
						0, 0, 120_000, 10_000, 0, 0, 2, false,
						StudyRequestExpectation.TerminalExpectation.SUCCESS_OR_PARTIAL),
				new StudyRequestExpectation(
						1, 0, 120_000, 10_000, 0, 0, 1, false,
						StudyRequestExpectation.TerminalExpectation.SUCCESS_OR_PARTIAL)));
	}

	private static FunctionalStudySubjectAdapter adapter(
			String version, String adapterId, String snapshotId, List<StudyEvent> events) {
		return new FunctionalStudySubjectAdapter(
				version,
				adapterId,
				StudyRole.COMPARISON_CANDIDATE,
				configuration(),
				HANDOFF,
				() -> new StudySnapshot(
						snapshotId,
						StudyRole.COMPARISON_CANDIDATE,
						events,
						validCounters(),
						true,
						null));
	}

	private static FunctionalStudySubjectAdapter adapterWithCounters(
			String subjectId,
			List<StudyEvent> events,
			Map<String, Long> counters,
			boolean safetyPass,
			String firstFailure) {
		return new FunctionalStudySubjectAdapter(
				ProtocolRunner.VERSION,
				subjectId,
				StudyRole.COMPARISON_CANDIDATE,
				configuration(),
				HANDOFF,
				() -> new StudySnapshot(
						subjectId, StudyRole.COMPARISON_CANDIDATE, events,
						counters, safetyPass, firstFailure));
	}

	private static Map<String, Long> validCounters() {
		Map<String, Long> counters = new java.util.HashMap<>();
		ProtocolRunner.REQUIRED_COUNTERS.forEach(key -> counters.put(key, 0L));
		counters.put("requestCapacity", 1L);
		counters.put("requestQueueCapacity", 0L);
		counters.put("apifyCapacity", 1L);
		counters.put("geminiCapacity", 1L);
		counters.put("kakaoCapacity", 2L);
		counters.put("kakaoRequestBucketBound", 1L);
		counters.put("logicalLookupBound", 10L);
		counters.put("liveTaskBound", 2L);
		counters.put("runnableTaskBound", 2L);
		counters.put("maxAdmitted", 1L);
		counters.put("maxApifyInFlight", 1L);
		counters.put("maxLiveTasks", 1L);
		counters.put("maxRunnableTasks", 1L);
		counters.put("providerCallCount", 1L);
		return Map.copyOf(counters);
	}

	private static StudyConfiguration configuration() {
		return new StudyConfiguration(
				StudyConfiguration.Topology.GLOBAL_PIPELINE,
				1, 0, 1, 1, 1, StudyConfiguration.KakaoFairness.CALL_FIFO);
	}

	private static List<StudyRequestExpectation> expectations() {
		return List.of(new StudyRequestExpectation(
				0, 0, 90_000, 2, 1, 0, 0, true,
				StudyRequestExpectation.TerminalExpectation.SUCCESS_OR_PARTIAL));
	}

	private static StudySnapshot run(FunctionalStudySubjectAdapter adapter) {
		return new ProtocolRunner(HANDOFF).run(adapter, expectations());
	}

	private static List<StudyEvent> orderedEvents() {
		return List.of(
				new StudyEvent(0, StudyEvent.Kind.OFFERED, "ADMISSION", 0, -1),
				new StudyEvent(0, StudyEvent.Kind.ADMITTED, "ADMISSION", 0, -1),
				new StudyEvent(1, StudyEvent.Kind.ACQUIRED, "APIFY", 0, -1),
				new StudyEvent(1, StudyEvent.Kind.TASK_CREATED, "APIFY", 0, -1),
				new StudyEvent(1, StudyEvent.Kind.PROVIDER_DISPATCHED, "APIFY", 0, -1),
				new StudyEvent(2, StudyEvent.Kind.TASK_COMPLETED, "APIFY", 0, -1),
				new StudyEvent(2, StudyEvent.Kind.CLEANUP_COMPLETED, "CLEANUP", "APIFY", 0, -1, 0),
				new StudyEvent(2, StudyEvent.Kind.TERMINAL_COMMITTED, "TERMINAL", "NONE", 0, -1, 0),
				new StudyEvent(2, StudyEvent.Kind.PERMIT_RELEASED, "APIFY", 0, -1),
				new StudyEvent(3, StudyEvent.Kind.PERMIT_RELEASED, "ADMISSION", 0, -1));
	}
}
