package com.pinpop.extractionjob.infrastructure.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.util.EnumMap;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public final class MicrometerExtractionJobRuntimeObservation implements ExtractionJobRuntimeObservation {
	private final EnumMap<Outcome, Timer> durations = new EnumMap<>(Outcome.class);
	private final EnumMap<PushOutcome, Counter> pushes = new EnumMap<>(PushOutcome.class);
	private final AtomicLong cleanup = new AtomicLong(-1);
	private final AtomicLong rejected = new AtomicLong();
	private final Clock clock;

	public MicrometerExtractionJobRuntimeObservation(MeterRegistry registry, Clock clock) {
		this.clock = clock;
		for (Outcome outcome : Outcome.values()) {
			this.durations.put(outcome, Timer.builder("pinpop.extraction.jobs.processing.duration")
					.tag("outcome", label(outcome)).register(registry));
		}
		for (PushOutcome outcome : PushOutcome.values()) {
			this.pushes.put(outcome, Counter.builder("pinpop.extraction.push.requests")
					.tags("provider", "apns", "platform", "ios", "outcome", label(outcome)).register(registry));
		}
		Gauge.builder("pinpop.extraction.jobs.cleanup.last.success.timestamp", this.cleanup, AtomicLong::get)
				.register(registry);
		Gauge.builder("pinpop.extraction.push.credential.rejected", this.rejected, AtomicLong::get)
				.tags("provider", "apns", "platform", "ios").register(registry);
	}

	@Override public void processed(Outcome outcome, long elapsedNanos) {
		this.durations.get(outcome).record(Math.max(0, elapsedNanos), TimeUnit.NANOSECONDS);
	}
	@Override public void cleanupSucceeded() { this.cleanup.set(this.clock.instant().getEpochSecond()); }
	@Override public void pushed(PushOutcome outcome) {
		this.pushes.get(outcome).increment();
		if (outcome == PushOutcome.CREDENTIAL_REJECTED) this.rejected.set(1);
		else if (outcome == PushOutcome.ACCEPTED) this.rejected.set(0);
	}
	private static String label(Enum<?> value) {
		return value.name().toLowerCase(Locale.ROOT).replace('_', '-');
	}
}
