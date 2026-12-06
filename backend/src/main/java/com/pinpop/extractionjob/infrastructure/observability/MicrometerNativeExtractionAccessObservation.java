package com.pinpop.extractionjob.infrastructure.observability;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import com.pinpop.extractionjob.application.port.out.NativeExtractionAccessObservation;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/** Exports only closed operation/outcome/reason/state/channel values; never IDs or credentials. */
public final class MicrometerNativeExtractionAccessObservation implements NativeExtractionAccessObservation {

	public static final String COUNTER = "pinpop.extraction.native.grant.mutations";

	private static final Set<String> REASONS = reasons();
	private static final Set<String> CHANNELS = Set.of("unbound", "bound", "none");

	private final MeterRegistry registry;

	public MicrometerNativeExtractionAccessObservation(MeterRegistry registry) {
		this.registry = Objects.requireNonNull(registry, "registry");
	}

	@Override
	public void grantMutation(Operation operation, Outcome outcome, String reason, boolean expectedZero,
			String channel) {
		if (operation == null || outcome == null || !REASONS.contains(reason) || !CHANNELS.contains(channel)) {
			return;
		}
		Counter.builder(COUNTER)
				.tag("role", "api")
				.tag("operation", operation.name().toLowerCase(Locale.ROOT))
				.tag("outcome", outcome.name().toLowerCase(Locale.ROOT))
				.tag("reason", reason)
				.tag("state", expectedZero ? "expected_zero" : "expected_positive")
				.tag("channel", channel)
				.register(this.registry)
				.increment();
	}

	private static Set<String> reasons() {
		var values = new java.util.HashSet<String>();
		values.add("none");
		for (var reason : NativeExtractionAccessUseCase.Reason.values()) {
			if (reason != NativeExtractionAccessUseCase.Reason.OK) values.add(reason.name().toLowerCase(Locale.ROOT));
		}
		return Set.copyOf(values);
	}
}
