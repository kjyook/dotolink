package com.pinpop.providerconcurrency.infrastructure.observability;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservationPort;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Measurement;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Statistic;
import io.micrometer.core.instrument.Timer;

public final class MicrometerProviderConcurrencyObservationAdapter
		implements ProviderConcurrencyObservationPort {

	private static final Set<String> CURRENT_AND_MAX_METRICS = Set.of(
			"pinpop.provider.concurrency.admission.depth",
			"pinpop.provider.concurrency.admission.active",
			"pinpop.provider.concurrency.stage.inflight",
			"pinpop.provider.concurrency.task.pending",
			"pinpop.provider.concurrency.task.logical.lanes",
			"pinpop.provider.concurrency.task.submitted",
			"pinpop.provider.concurrency.task.live",
			"pinpop.provider.concurrency.task.runnable");
	private static final String[] AGGREGATE_STATE_TAGS = {
			"outcome", "SUCCEEDED",
			"reason", "NONE",
			"state", "COMPLETED"
	};

	private final MeterRegistry registry;
	private final ConcurrentMap<StateKey, CurrentAndMax> states = new ConcurrentHashMap<>();

	public MicrometerProviderConcurrencyObservationAdapter(MeterRegistry registry) {
		if (registry == null) {
			throw new IllegalArgumentException("meter registry must be present");
		}
		this.registry = registry;
	}

	@Override
	public void observe(ProviderConcurrencyObservation observation) {
		String[] tags = {
				"route", observation.route(),
				"stage", observation.stage(),
				"outcome", observation.outcome(),
				"reason", observation.reason(),
				"state", observation.state()
		};
		if (observation.durationNanos() != null) {
			Timer.builder(observation.metricName())
					.tags(tags)
					.register(this.registry)
					.record(observation.durationNanos(), TimeUnit.NANOSECONDS);
			return;
		}
		if (CURRENT_AND_MAX_METRICS.contains(observation.metricName())) {
			StateKey key = new StateKey(
					observation.metricName(), observation.route(), observation.stage());
			CurrentAndMax state = this.states.computeIfAbsent(key, this::registerState);
			state.update(observation.value());
			return;
		}
		DistributionSummary.builder(observation.metricName())
				.tags(tags)
				.register(this.registry)
				.record(observation.value());
	}

	private CurrentAndMax registerState(StateKey key) {
		CurrentAndMax state = new CurrentAndMax();
		Meter.builder(
				key.metricName(),
				Meter.Type.GAUGE,
				List.of(
						new Measurement(state.current::doubleValue, Statistic.VALUE),
						new Measurement(state.maximum::doubleValue, Statistic.MAX)))
				.tags("route", key.route(), "stage", key.stage())
				.tags(AGGREGATE_STATE_TAGS)
				.register(this.registry);
		return state;
	}

	private record StateKey(String metricName, String route, String stage) {
	}

	private static final class CurrentAndMax {

		private final AtomicLong current = new AtomicLong();
		private final AtomicLong maximum = new AtomicLong();

		private void update(long value) {
			this.current.set(value);
			this.maximum.accumulateAndGet(value, Math::max);
		}
	}
}
