package com.pinpop.extractionjob.bootstrap.operations;

import com.pinpop.extractionjob.application.port.out.ExtractionJobOperationsSnapshotPort;
import com.pinpop.extractionjob.application.port.out.ExtractionJobOperationsSnapshotPort.Snapshot;
import com.pinpop.extractionjob.application.port.out.ExtractionJobOperationsSnapshotPort.State;
import com.pinpop.extractionjob.domain.ExtractionJobFailureCode;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.time.Clock;
import java.util.Locale;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Cached per-worker DB snapshot. Scrapes never issue SQL; replicas must not be summed. */
public final class ExtractionJobOperationsMetricsBinder implements MeterBinder, AutoCloseable {
	private final ExtractionJobOperationsSnapshotPort reader;
	private final Clock clock;
	private final ScheduledExecutorService scheduler;
	private volatile Reading reading = new Reading(null, false, -1);
	private ScheduledFuture<?> refresh;

	public ExtractionJobOperationsMetricsBinder(ExtractionJobOperationsSnapshotPort reader,
			Clock clock, ScheduledExecutorService scheduler) {
		this.reader = reader;
		this.clock = clock;
		this.scheduler = scheduler;
	}
	public void start() {
		this.refresh = this.scheduler.scheduleWithFixedDelay(this::refresh, 0, 60, TimeUnit.SECONDS);
	}
	public synchronized void refresh() {
		try {
			Snapshot snapshot = java.util.Objects.requireNonNull(this.reader.read());
			for (State state : State.values()) java.util.Objects.requireNonNull(snapshot.backlog().get(state));
			for (var reason : ExtractionJobFailureCode.values()) java.util.Objects.requireNonNull(snapshot.failures().get(reason));
			this.reading = new Reading(snapshot, true, this.clock.instant().getEpochSecond());
		}
		catch (RuntimeException ignored) {
			this.reading = new Reading(this.reading.snapshot(), false, this.reading.lastSuccess());
		}
	}
	@Override public void bindTo(MeterRegistry registry) {
		Gauge.builder("pinpop.extraction.jobs.snapshot.valid", this, b -> b.reading.valid() ? 1 : 0).register(registry);
		Gauge.builder("pinpop.extraction.jobs.snapshot.last.success.timestamp", this,
				b -> b.reading.lastSuccess()).register(registry);
		for (State state : State.values()) {
			Gauge.builder("pinpop.extraction.jobs.backlog", this, b -> b.value(s -> s.backlog().get(state).count()))
					.tag("state", state.name().toLowerCase(Locale.ROOT)).register(registry);
			Gauge.builder("pinpop.extraction.jobs.oldest.age", this, b -> b.value(s -> s.backlog().get(state).oldestAgeSeconds()))
					.baseUnit("seconds").tag("state", state.name().toLowerCase(Locale.ROOT)).register(registry);
		}
		Gauge.builder("pinpop.extraction.jobs.deadline.overdue", this, b -> b.value(Snapshot::deadlineOverdue)).register(registry);
		for (var reason : ExtractionJobFailureCode.values()) {
			Gauge.builder("pinpop.extraction.jobs.failures", this, b -> b.value(s -> s.failures().get(reason)))
					.tag("reason", reason.name()).register(registry);
		}
	}
	private double value(java.util.function.ToDoubleFunction<Snapshot> value) {
		Snapshot snapshot = this.reading.snapshot();
		return snapshot == null ? Double.NaN : value.applyAsDouble(snapshot);
	}
	@Override public void close() {
		if (this.refresh != null) this.refresh.cancel(false);
		this.scheduler.shutdown();
	}
	private record Reading(Snapshot snapshot, boolean valid, long lastSuccess) { }
}
