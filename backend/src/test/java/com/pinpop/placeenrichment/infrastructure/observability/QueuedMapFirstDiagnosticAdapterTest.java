package com.pinpop.placeenrichment.infrastructure.observability;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext;
import org.junit.jupiter.api.Test;

class QueuedMapFirstDiagnosticAdapterTest {
	private static final String INVOCATION = "01234567-89ab-4def-8123-456789abcdef";

	@Test void productionWorkerRetainsInterleavedHoldAcrossIdlePollsUntilItsOwnEnd() throws Exception {
		List<String> lines = new CopyOnWriteArrayList<>();
		CountDownLatch started = new CountDownLatch(1), prematureHold = new CountDownLatch(1), ended = new CountDownLatch(1);
		try (var sink = new QueuedMapFirstDiagnosticAdapter(line -> {
			lines.add(line);
			if (line.contains("\"reason\":\"NO_JOB\"")) started.countDown();
			if (line.contains("\"outcome\":\"HOLD\"")) prematureHold.countDown();
			if (line.contains("\"invocation_trace\":\"" + INVOCATION + "\"")
					&& line.contains("\"kind\":\"INVOCATION_END\"")) ended.countDown();
		}, reason -> {}, 16, true)) {
			// A different invocation supplies a real worker startup handshake without shifting A/B/A positions.
			sink.record(opening(UUID.randomUUID().toString()));
			assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
			for (int sequence = 1; sequence <= 3; sequence++) {
				assertThat(sink.record(hold(INVOCATION, Stage.CONSUMER, Branch.CONSUMER_DECIDE,
						sequence == 2 ? Reason.NOT_DUE : Reason.ACTIVE_CLAIM, sequence))).isEqualTo(Delivery.QUEUED_LOCAL);
				// Exceed the old 100ms production idle/timer boundary, not the business cooldown.
				assertThat(prematureHold.await(250, TimeUnit.MILLISECONDS)).isFalse();
			}
			sink.record(end(INVOCATION, 4, 3, 0));
			assertThat(ended.await(2, TimeUnit.SECONDS)).isTrue();
			assertThat(sink.dropped(Reason.QUEUE_OVERFLOW)).isZero();
			assertThat(sink.dropped(Reason.WRITE_FAILED)).isZero();
		}
		var own = lines.stream().filter(line -> line.contains("\"invocation_trace\":\"" + INVOCATION + "\"")).toList();
		assertThat(own).hasSize(3);
		assertThat(own.get(0)).contains("\"count\":2", "\"first_seq\":1", "\"last_seq\":3", "\"reason\":\"ACTIVE_CLAIM\"");
		assertThat(own.get(1)).contains("\"count\":1", "\"first_seq\":2", "\"last_seq\":2", "\"reason\":\"NOT_DUE\"");
		assertThat(own.getLast()).contains("\"expected\":3", "\"emitted\":3", "\"dropped\":0");
	}

	@Test void sameHoldKeyAggregatesInterleavedAbaWithExactCountAndSequences() {
		List<String> lines = new ArrayList<>();
		try (var sink = new QueuedMapFirstDiagnosticAdapter(lines::add, reason -> {}, 16, false)) {
			assertThat(sink.record(hold(INVOCATION, Stage.CONSUMER, Branch.CONSUMER_DECIDE, Reason.ACTIVE_CLAIM, 1))).isEqualTo(Delivery.QUEUED_LOCAL);
			sink.record(hold(INVOCATION, Stage.CONSUMER, Branch.CONSUMER_DECIDE, Reason.NOT_DUE, 2));
			sink.record(hold(INVOCATION, Stage.CONSUMER, Branch.CONSUMER_DECIDE, Reason.ACTIVE_CLAIM, 3));
		}
		assertThat(lines).hasSize(2);
		assertThat(lines.get(0)).contains("\"count\":2", "\"first_seq\":1", "\"last_seq\":3", "\"reason\":\"ACTIVE_CLAIM\"");
		assertThat(lines.get(1)).contains("\"count\":1", "\"first_seq\":2", "\"last_seq\":2", "\"reason\":\"NOT_DUE\"");
	}

	@Test void changingOnlyInvocationStageBranchOrReasonNeverCoalesces() {
		for (int difference = 0; difference < 4; difference++) {
			List<String> lines = new ArrayList<>();
			try (var sink = new QueuedMapFirstDiagnosticAdapter(lines::add, reason -> {}, 16, false)) {
				sink.record(hold(INVOCATION, Stage.CONSUMER, Branch.CONSUMER_DECIDE, Reason.ACTIVE_CLAIM, 1));
				sink.record(hold(difference == 0 ? UUID.randomUUID().toString() : INVOCATION,
						difference == 1 ? Stage.CLAIM : Stage.CONSUMER,
						difference == 2 ? Branch.RECONCILE : Branch.CONSUMER_DECIDE,
						difference == 3 ? Reason.NOT_DUE : Reason.ACTIVE_CLAIM, 2));
			}
			assertThat(lines).hasSize(2).allMatch(line -> line.contains("\"count\":1"));
		}
	}

	@Test void overflowAndWriterFailureReturnNoBusinessExceptionAndKeepExplicitDropCounters() {
		var sink = new QueuedMapFirstDiagnosticAdapter(line -> { throw new IllegalStateException("RAW_URL_CANARY"); },
				reason -> { throw new IllegalStateException("PRIVATE_AUTH_CANARY"); }, 1, false);
		assertThat(sink.record(hold(INVOCATION, Stage.CONSUMER, Branch.CONSUMER_DECIDE, Reason.ACTIVE_CLAIM, 1)))
				.isEqualTo(Delivery.QUEUED_LOCAL);
		assertThat(sink.record(hold(INVOCATION, Stage.CONSUMER, Branch.CONSUMER_DECIDE, Reason.ACTIVE_CLAIM, 2)))
				.isEqualTo(Delivery.DROPPED);
		assertThat(sink.dropped(Reason.QUEUE_OVERFLOW)).isEqualTo(1);
		assertThatCode(sink::close).doesNotThrowAnyException();
		assertThat(sink.dropped(Reason.WRITE_FAILED)).isEqualTo(1);
	}

	@Test void normalLoggerReturnDoesNotClaimCollectorPersistenceAndMarkerUsesActualWrittenCounts() {
		List<String> lines = new ArrayList<>();
		try (var sink = new QueuedMapFirstDiagnosticAdapter(lines::add, reason -> {}, 16, false)) {
			try (var scope = MapFirstDiagnosticContext.open(sink::record)) {
				MapFirstDiagnosticContext.report(Stage.MODEL, Branch.MODEL_SCHEMA, Outcome.PASSED, Reason.GENERIC_SCHEMA_PASSED);
			}
			assertThat(lines).isEmpty();
		}
		assertThat(lines).hasSize(3);
		assertThat(lines.getLast()).contains("\"kind\":\"INVOCATION_END\"", "\"expected\":2", "\"emitted\":2", "\"dropped\":0",
				"\"reason\":\"MARKER_UNCONFIRMED\"").doesNotContain("COMPLETE", "PERSISTED");
		assertThat(lines).allMatch(line -> line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 1_024);
	}

	private static MapFirstDiagnosticEvent hold(String invocation, Stage stage, Branch branch, Reason reason, long sequence) {
		return new MapFirstDiagnosticEvent(Kind.DECISION, "NOT_BOUND", invocation, sequence, sequence, sequence, 1,
				1_791_621_000_000L, 0, -1, -1, stage, branch, Outcome.HOLD, reason, Field.NONE,
				SourceKind.NONE, Block.NONE, Coverage.NONE, -1, -1, 0, 0, 0, false, 0, 0, 0);
	}

	@Test void droppedEndMarkersDoNotBlackholeFreshInvocationsAfterBoundedOrphanEviction() {
		List<String> lines = new ArrayList<>();
		try (var sink = new QueuedMapFirstDiagnosticAdapter(lines::add, reason -> {}, 1, false)) {
			for (int i = 0; i < QUEUE_CAP + 2; i++) {
				// The production context creates OPEN and END; capacity one drops END, not a fake marker.
				try (var scope = MapFirstDiagnosticContext.open(sink::record)) { }
				sink.drain();
			}
			String fresh;
			try (var scope = MapFirstDiagnosticContext.open(event -> {
				Delivery delivery = sink.record(event); sink.drain(); return delivery;
			})) {
				MapFirstDiagnosticContext.bindJob(UUID.randomUUID(), 1, -1);
				MapFirstDiagnosticContext.report(Stage.MODEL, Branch.MODEL_SCHEMA, Outcome.PASSED, Reason.GENERIC_SCHEMA_PASSED);
				fresh = lines.getLast().split("\"invocation_trace\":\"")[1].split("\"")[0];
			}
			assertThat(lines).anyMatch(line -> line.contains("\"kind\":\"GAP\"") && line.contains("\"reason\":\"QUEUE_OVERFLOW\""));
			assertThat(lines.getLast()).contains("\"invocation_trace\":\"" + fresh + "\"",
					"\"kind\":\"INVOCATION_END\"", "\"expected\":3", "\"emitted\":3", "\"dropped\":0");
			assertThat(sink.dropped(Reason.QUEUE_OVERFLOW)).isGreaterThan(QUEUE_CAP);
		}
	}

	@Test void nullAndOversizeEncodingFailClosedBeforeEnqueueWithoutRawOutput() {
		List<String> lines = new ArrayList<>();
		try (var sink = new QueuedMapFirstDiagnosticAdapter(lines::add, reason -> {}, 16, false)) {
			assertThat(sink.record(null)).isEqualTo(Delivery.DROPPED);
			var oversized = spy(hold(INVOCATION, Stage.CONSUMER, Branch.CONSUMER_DECIDE, Reason.ACTIVE_CLAIM, 1));
			// Synthetic corrupted capability only, not a constructible provider/business event.
			doReturn("PRIVATE_RAW_CANARY".repeat(100)).when(oversized).jobTrace();
			assertThatThrownBy(() -> MapFirstDiagnosticEncoder.encode(oversized)).isInstanceOf(IllegalArgumentException.class);
			assertThat(sink.record(oversized)).isEqualTo(Delivery.DROPPED);
			assertThat(sink.dropped(Reason.ENCODE_REJECTED)).isEqualTo(2);
		}
		assertThat(lines).isEmpty();
	}

	@Test void exactQueueCapIsNonblockingAndFirstExtraEventIsAnExplicitDrop() {
		List<String> lines = new ArrayList<>();
		try (var sink = new QueuedMapFirstDiagnosticAdapter(lines::add, reason -> {}, QUEUE_CAP, false)) {
			for (int sequence = 1; sequence <= QUEUE_CAP; sequence++)
				assertThat(sink.record(hold(INVOCATION, Stage.CONSUMER, Branch.CONSUMER_DECIDE, Reason.ACTIVE_CLAIM, sequence)))
						.isEqualTo(Delivery.QUEUED_LOCAL);
			assertThat(lines).isEmpty();
			assertThat(sink.record(hold(INVOCATION, Stage.CONSUMER, Branch.CONSUMER_DECIDE, Reason.ACTIVE_CLAIM, QUEUE_CAP + 1)))
					.isEqualTo(Delivery.DROPPED);
			assertThat(sink.dropped(Reason.QUEUE_OVERFLOW)).isEqualTo(1);
		}
		assertThat(lines).hasSize(1);
		assertThat(lines.getFirst()).contains("\"count\":2048", "\"first_seq\":1", "\"last_seq\":2048");
		assertThat(lines).noneMatch(line -> line.contains("INVOCATION_END") || line.contains("COMPLETE"));
	}

	@Test void holdFlushAndEndReconcileAggregatedWriterLossWithoutCountingItAsNormalAggregation() {
		List<String> lines = new ArrayList<>();
		try (var sink = new QueuedMapFirstDiagnosticAdapter(line -> {
			if (line.contains("\"reason\":\"ACTIVE_CLAIM\"")) throw new IllegalStateException("PRIVATE_RAW_CANARY");
			lines.add(line);
		}, reason -> {}, 16, false)) {
			try (var scope = MapFirstDiagnosticContext.open(sink::record)) {
				MapFirstDiagnosticContext.report(Stage.CONSUMER, Branch.CONSUMER_DECIDE, Outcome.HOLD, Reason.ACTIVE_CLAIM);
				MapFirstDiagnosticContext.report(Stage.CONSUMER, Branch.CONSUMER_DECIDE, Outcome.HOLD, Reason.NOT_DUE);
				MapFirstDiagnosticContext.report(Stage.CONSUMER, Branch.CONSUMER_DECIDE, Outcome.HOLD, Reason.ACTIVE_CLAIM);
			}
			sink.drain();
			assertThat(sink.dropped(Reason.WRITE_FAILED)).isEqualTo(1); // one failed write, two constituent events
		}
		assertThat(lines).hasSize(3);
		assertThat(lines.getLast()).contains("\"kind\":\"INVOCATION_END\"", "\"expected\":4", "\"emitted\":2", "\"dropped\":2");
		assertThat(lines).noneMatch(line -> line.contains("PRIVATE_RAW_CANARY") || line.contains("COMPLETE"));
	}

	@Test void aggregationRejectsAnOutOfOrderCapabilityAndMarkerShowsTheLostConstituent() {
		List<String> lines = new ArrayList<>();
		try (var sink = new QueuedMapFirstDiagnosticAdapter(lines::add, reason -> {}, 16, false)) {
			sink.record(hold(INVOCATION, Stage.CONSUMER, Branch.CONSUMER_DECIDE, Reason.ACTIVE_CLAIM, 2));
			sink.record(hold(INVOCATION, Stage.CONSUMER, Branch.CONSUMER_DECIDE, Reason.ACTIVE_CLAIM, 1));
			sink.record(end(INVOCATION, 3, 2, 0));
			sink.drain();
			assertThat(sink.dropped(Reason.ENCODE_REJECTED)).isEqualTo(1);
		}
		assertThat(lines).hasSize(2);
		assertThat(lines.getLast()).contains("\"expected\":2", "\"emitted\":1", "\"dropped\":1");
	}

	@Test void queueOverflowBeforeEndIsReconciledWithActualContextDroppedCounts() {
		List<String> lines = new ArrayList<>();
		try (var sink = new QueuedMapFirstDiagnosticAdapter(lines::add, reason -> {}, 1, false)) {
			try (var scope = MapFirstDiagnosticContext.open(event -> {
				if (event.kind() == Kind.INVOCATION_END) sink.drain();
				return sink.record(event);
			})) {
				sink.drain(); // OPEN is actually written; only one of the following three events fits.
				MapFirstDiagnosticContext.report(Stage.CONSUMER, Branch.CONSUMER_DECIDE, Outcome.HOLD, Reason.ACTIVE_CLAIM);
				MapFirstDiagnosticContext.report(Stage.CONSUMER, Branch.CONSUMER_DECIDE, Outcome.HOLD, Reason.NOT_DUE);
				MapFirstDiagnosticContext.report(Stage.POLICY, Branch.CANDIDATE_VALIDATE, Outcome.PASSED, Reason.CANDIDATE_COMPLETE);
			}
			sink.drain();
			assertThat(sink.dropped(Reason.QUEUE_OVERFLOW)).isEqualTo(2);
		}
		assertThat(lines.getLast()).contains("\"expected\":4", "\"emitted\":2", "\"dropped\":2");
	}

	@Test void metricFailureIsNotAWriteFailureAndClosedSinkRejectsNewEvents() {
		List<String> lines = new ArrayList<>();
		var sink = new QueuedMapFirstDiagnosticAdapter(lines::add, reason -> {},
				event -> { throw new IllegalStateException("PRIVATE_AUTH_CANARY"); }, 16, false);
		sink.record(hold(INVOCATION, Stage.CONSUMER, Branch.CONSUMER_DECIDE, Reason.ACTIVE_CLAIM, 1));
		sink.close();
		assertThat(lines).hasSize(1);
		assertThat(sink.dropped(Reason.WRITE_FAILED)).isZero();
		assertThat(sink.dropped(Reason.NONE)).isZero();
		assertThat(sink.record(null)).isEqualTo(Delivery.DROPPED);
		assertThat(sink.dropped(Reason.AFTER_INVOCATION_END)).isEqualTo(1);
		assertThat(sink.dropped(Reason.ENCODE_REJECTED)).isZero();
	}

	@Test void boundedDropCounterSaturatesAndDoesNotRepeatedlyInvokeAFailingMetric() throws Exception {
		AtomicInteger observations = new AtomicInteger();
		try (var sink = new QueuedMapFirstDiagnosticAdapter(line -> {}, reason -> {
			observations.incrementAndGet(); throw new IllegalStateException("PRIVATE_AUTH_CANARY");
		}, 16, false)) {
			var field = QueuedMapFirstDiagnosticAdapter.class.getDeclaredField("drops"); field.setAccessible(true);
			@SuppressWarnings("unchecked") var counters = (java.util.Map<Reason, AtomicLong>) field.get(sink);
			// Inject a bounded preexisting counter, not a million paid calls or queued events.
			counters.get(Reason.ENCODE_REJECTED).set(COUNT_CAP - 1);
			for (int i = 0; i < 3; i++) assertThat(sink.record(null)).isEqualTo(Delivery.DROPPED);
			assertThat(sink.dropped(Reason.ENCODE_REJECTED)).isEqualTo(COUNT_CAP);
			assertThat(observations).hasValue(1);
		}
	}

	@Test void realWorkerCloseReturnsAtThreeSecondBoundAndUnflushedWriterRemainsUnknown() throws Exception {
		CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
		var sink = new QueuedMapFirstDiagnosticAdapter(line -> {
			entered.countDown();
			try { if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("synthetic writer not released"); }
			catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
		}, reason -> {});
		try {
			sink.record(opening(INVOCATION));
			assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
			long started = System.nanoTime(); sink.close();
			long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
			// Scheduling tolerance is test-only; production join remains exactly 3,000ms.
			assertThat(elapsed).isBetween(2_900L, 3_500L);
			assertThat(sink.dropped(Reason.WRITE_FAILED)).isEqualTo(1);
			assertThat(sink.record(null)).isEqualTo(Delivery.DROPPED);
		} finally {
			release.countDown();
			worker(sink).join(2_000L);
			assertThat(worker(sink).isAlive()).isFalse();
		}
	}

	@Test void actualWorkerInterruptionAndCallerCloseInterruptionKeepClosedLossAndInterruptState() throws Exception {
		var sink = new QueuedMapFirstDiagnosticAdapter(line -> {}, reason -> {});
		Thread worker = worker(sink); worker.interrupt(); worker.join(2_000L);
		assertThat(worker.isAlive()).isFalse();
		assertThat(worker.isInterrupted()).isTrue();
		assertThat(sink.dropped(Reason.WRITE_FAILED)).isEqualTo(1);
		assertThat(sink.record(null)).isEqualTo(Delivery.DROPPED);
		sink.close();
		var second = new QueuedMapFirstDiagnosticAdapter(line -> {}, reason -> {});
		try {
			Thread.currentThread().interrupt();
			assertThatCode(second::close).doesNotThrowAnyException();
			assertThat(Thread.currentThread().isInterrupted()).isTrue();
			assertThat(second.dropped(Reason.WRITE_FAILED)).isEqualTo(1);
		} finally {
			Thread.interrupted(); worker(second).join(2_000L); second.close();
			assertThat(worker(second).isAlive()).isFalse();
		}
	}

	@Test void sequenceLimitEmitsGapAndReservesEndWithoutChangingBusinessDecisions() throws Exception {
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; })) {
			var invocation = MapFirstDiagnosticContext.capture().invocation();
			var field = invocation.getClass().getDeclaredField("sequence"); field.setAccessible(true);
			((AtomicLong) field.get(invocation)).set(COUNT_CAP - 2); // Synthetic prefix, never claimed complete read-back.
			MapFirstDiagnosticContext.report(Stage.POLICY, Branch.CANDIDATE_VALIDATE, Outcome.PASSED, Reason.CANDIDATE_COMPLETE);
			MapFirstDiagnosticContext.report(Stage.POLICY, Branch.CANDIDATE_VALIDATE, Outcome.REJECTED, Reason.CANDIDATE_INCOMPLETE);
		}
		assertThat(events).hasSize(3);
		assertThat(events.get(1).kind()).isEqualTo(Kind.GAP);
		assertThat(events.get(1).reason()).isEqualTo(Reason.SEQUENCE_LIMIT);
		assertThat(events.get(1).sequence()).isEqualTo(COUNT_CAP - 1);
		assertThat(events.getLast().kind()).isEqualTo(Kind.INVOCATION_END);
		assertThat(events.getLast().sequence()).isEqualTo(COUNT_CAP);
		assertThat(events.getLast().expected()).isEqualTo(COUNT_CAP - 1);
		assertThat(events.getLast().dropped()).isEqualTo(2);
		assertThat(events.stream().map(MapFirstDiagnosticEncoder::encode)).allMatch(line -> line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= EVENT_BYTE_CAP);
	}

	@Test void constructorRejectsOutOfBoundQueueAndMissingCapabilities() {
		for (int capacity : new int[] {0, QUEUE_CAP + 1})
			assertThatThrownBy(() -> new QueuedMapFirstDiagnosticAdapter(line -> {}, reason -> {}, capacity, false))
					.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new QueuedMapFirstDiagnosticAdapter(null, reason -> {}, 1, false)).isInstanceOf(NullPointerException.class);
		assertThatThrownBy(() -> new QueuedMapFirstDiagnosticAdapter(line -> {}, null, 1, false)).isInstanceOf(NullPointerException.class);
		assertThatThrownBy(() -> new QueuedMapFirstDiagnosticAdapter(line -> {}, reason -> {}, null, 1, false)).isInstanceOf(NullPointerException.class);
	}

	private static Thread worker(QueuedMapFirstDiagnosticAdapter sink) throws Exception {
		var field = QueuedMapFirstDiagnosticAdapter.class.getDeclaredField("worker"); field.setAccessible(true);
		return (Thread) field.get(sink);
	}
	private static MapFirstDiagnosticEvent opening(String invocation) {
		return new MapFirstDiagnosticEvent(Kind.DECISION, "NOT_BOUND", invocation, 1, 1, 1, 1,
				1_791_621_000_000L, 0, -1, -1, Stage.INVOCATION, Branch.INVOCATION_OPEN, Outcome.STARTED,
				Reason.NO_JOB, Field.NONE, SourceKind.NONE, Block.NONE, Coverage.NONE,
				-1, -1, 0, 0, 0, false, 0, 0, 0);
	}
	private static MapFirstDiagnosticEvent end(String invocation, long sequence, long expected, long dropped) {
		return new MapFirstDiagnosticEvent(Kind.INVOCATION_END, "NOT_BOUND", invocation, sequence, sequence, sequence, 1,
				1_791_621_000_000L, 0, -1, -1, Stage.CONSUMER, Branch.INVOCATION_CLOSE, Outcome.UNKNOWN,
				Reason.MARKER_UNCONFIRMED, Field.NONE, SourceKind.NONE, Block.NONE, Coverage.NONE,
				-1, -1, 0, 0, 0, false, expected, 0, dropped);
	}
}
