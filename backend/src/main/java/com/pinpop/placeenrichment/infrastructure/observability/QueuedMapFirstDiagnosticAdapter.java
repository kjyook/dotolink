package com.pinpop.placeenrichment.infrastructure.observability;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import com.pinpop.placeenrichment.application.port.out.ObserveMapFirstDiagnosticsPort;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;

/** Nonblocking, bounded diagnostics. Accepted enqueue is not logger or collector persistence. */
public final class QueuedMapFirstDiagnosticAdapter implements ObserveMapFirstDiagnosticsPort, AutoCloseable {
	private final ArrayBlockingQueue<MapFirstDiagnosticEvent> queue;
	private final Consumer<String> writer;
	private final Consumer<Reason> dropObservation;
	private final Consumer<MapFirstDiagnosticEvent> emittedObservation;
	private final AtomicBoolean accepting = new AtomicBoolean(true);
	private final Map<Reason, AtomicLong> drops = new java.util.EnumMap<>(Reason.class);
	private final Map<String, Counts> invocations = new LinkedHashMap<>();
	private final Map<HoldKey, MapFirstDiagnosticEvent> holds = new LinkedHashMap<>();
	private final Thread worker;

	public QueuedMapFirstDiagnosticAdapter(Consumer<String> writer, Consumer<Reason> dropObservation) {
		this(writer, dropObservation, event -> {}, QUEUE_CAP, true);
	}

	public QueuedMapFirstDiagnosticAdapter(Consumer<String> writer, Consumer<Reason> dropObservation,
			Consumer<MapFirstDiagnosticEvent> emittedObservation) {
		this(writer, dropObservation, emittedObservation, QUEUE_CAP, true);
	}

	QueuedMapFirstDiagnosticAdapter(Consumer<String> writer, Consumer<Reason> dropObservation,
			int capacity, boolean startWorker) {
		this(writer, dropObservation, event -> {}, capacity, startWorker);
	}

	QueuedMapFirstDiagnosticAdapter(Consumer<String> writer, Consumer<Reason> dropObservation,
			Consumer<MapFirstDiagnosticEvent> emittedObservation, int capacity, boolean startWorker) {
		if (capacity < 1 || capacity > QUEUE_CAP) throw new IllegalArgumentException("diagnostic queue bound");
		this.queue = new ArrayBlockingQueue<>(capacity);
		this.writer = Objects.requireNonNull(writer);
		this.dropObservation = Objects.requireNonNull(dropObservation);
		this.emittedObservation = Objects.requireNonNull(emittedObservation);
		for (Reason reason : new Reason[] {Reason.ENCODE_REJECTED, Reason.QUEUE_OVERFLOW,
				Reason.WRITE_FAILED, Reason.AFTER_INVOCATION_END}) drops.put(reason, new AtomicLong());
		this.worker = startWorker ? Thread.ofPlatform().daemon(true)
				.name("pinpop-map-first-diagnostics").start(this::run) : null;
	}

	@Override public Delivery record(MapFirstDiagnosticEvent event) {
		try {
			if (!accepting.get()) { drop(Reason.AFTER_INVOCATION_END); return Delivery.DROPPED; }
			MapFirstDiagnosticEncoder.encode(event);
			if (!queue.offer(event)) { drop(Reason.QUEUE_OVERFLOW); return Delivery.DROPPED; }
			return Delivery.QUEUED_LOCAL;
		}
		catch (RuntimeException malformed) { drop(Reason.ENCODE_REJECTED); return Delivery.DROPPED; }
	}

	public long dropped(Reason reason) {
		AtomicLong count = drops.get(reason);
		return count == null ? 0 : count.get();
	}

	private void drop(Reason reason) {
		AtomicLong counter = drops.get(reason);
		if (counter == null) return;
		long previous = counter.getAndUpdate(value -> Math.min(COUNT_CAP, value + 1));
		if (previous < COUNT_CAP) {
			try { dropObservation.accept(reason); }
			catch (RuntimeException unavailable) { /* No available channel means observation UNKNOWN. */ }
		}
	}

	private void run() {
		try {
			while (accepting.get() || !queue.isEmpty()) {
				MapFirstDiagnosticEvent event = queue.poll(100, TimeUnit.MILLISECONDS);
				// Idle polls do not end an invocation: retain HOLD keys until END or bounded eviction.
				if (event != null) consume(event);
			}
			flushHolds(null);
		}
		catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			accepting.set(false);
			drop(Reason.WRITE_FAILED);
		}
		catch (RuntimeException unavailable) {
			accepting.set(false);
			drop(Reason.WRITE_FAILED);
		}
	}

	/** Test-local deterministic drain, with the same production consumer and aggregation. */
	void drain() {
		MapFirstDiagnosticEvent event;
		while ((event = queue.poll()) != null) consume(event);
		flushHolds(null);
	}

	private void consume(MapFirstDiagnosticEvent event) {
		Counts counts = invocations.get(event.invocationTrace());
		if (counts == null) {
			if (invocations.size() >= QUEUE_CAP) evictOrphan();
			counts = new Counts();
			invocations.put(event.invocationTrace(), counts);
		}
		counts.last = event;
		if (event.kind() == Kind.INVOCATION_END) {
			flushHolds(event.invocationTrace());
			write(event.totals(counts.emitted, Math.min(COUNT_CAP, counts.dropped + event.dropped())), counts);
			invocations.remove(event.invocationTrace());
			return;
		}
		if (event.outcome() == Outcome.HOLD) {
			HoldKey key = new HoldKey(event.invocationTrace(), event.stage(), event.branch(), event.reason());
			try {
				if (!holds.containsKey(key) && holds.size() >= QUEUE_CAP) flushHolds(null);
				holds.merge(key, event, MapFirstDiagnosticEvent::aggregate);
			}
			catch (RuntimeException invalidAggregate) {
				counts.dropped = Math.min(COUNT_CAP, counts.dropped + event.count());
				drop(Reason.ENCODE_REJECTED);
			}
			return;
		}
		write(event, counts);
	}

	/** A lost END cannot permanently exhaust state for unrelated later invocations. */
	private void evictOrphan() {
		String oldest = invocations.keySet().iterator().next();
		flushHolds(oldest);
		Counts counts = invocations.remove(oldest);
		drop(Reason.QUEUE_OVERFLOW);
		MapFirstDiagnosticEvent last = counts.last;
		// Reuse the last observed position, not an invented business sequence or terminal marker.
		// An explicit GAP (or no available writer) keeps this orphan UNKNOWN even if a late END arrives.
		write(new MapFirstDiagnosticEvent(Kind.GAP, last.jobTrace(), oldest,
				last.sequence(), last.sequence(), last.sequence(), 1,
				last.eventTimeMillis(), last.durationMillis(), last.attempt(), last.callOrdinal(),
				Stage.SINK, Branch.DIAGNOSTIC_GAP, Outcome.GAP, Reason.QUEUE_OVERFLOW,
				Field.NONE, SourceKind.NONE, Block.NONE, Coverage.NONE, -1, -1,
				0, 0, 0, false, 0, 0, 0), null);
	}

	private void flushHolds(String invocation) {
		for (HoldKey key : new ArrayList<>(holds.keySet())) {
			if (invocation == null || key.invocation.equals(invocation)) {
				MapFirstDiagnosticEvent event = holds.remove(key);
				write(event, invocations.get(key.invocation));
			}
		}
	}

	private void write(MapFirstDiagnosticEvent event, Counts counts) {
		try {
			writer.accept(MapFirstDiagnosticEncoder.encode(event));
			if (event.kind() != Kind.INVOCATION_END && counts != null)
				counts.emitted = Math.min(COUNT_CAP, counts.emitted + event.count());
			// A metric sink failure is not a failed logger write or a second business action.
			try { emittedObservation.accept(event); } catch (RuntimeException unavailable) { }
		}
		catch (RuntimeException unavailable) {
			if (counts != null) counts.dropped = Math.min(COUNT_CAP, counts.dropped + event.count());
			drop(Reason.WRITE_FAILED);
		}
	}

	@Override public void close() {
		accepting.set(false);
		if (worker == null) { drain(); return; }
		try {
			worker.join(3_000L);
			if (worker.isAlive() )drop(Reason.WRITE_FAILED);
		}
		catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			drop(Reason.WRITE_FAILED);
		}
	}

	private record HoldKey(String invocation, Stage stage, Branch branch, Reason reason) { }
	private static final class Counts { long emitted; long dropped; MapFirstDiagnosticEvent last; }
}
