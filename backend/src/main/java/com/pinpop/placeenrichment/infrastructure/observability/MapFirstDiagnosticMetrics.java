package com.pinpop.placeenrichment.infrastructure.observability;

import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;
import io.micrometer.core.instrument.MeterRegistry;

/** Closed, identifier-free aggregate only. No trace, branch value, URI or business ID tags. */
public final class MapFirstDiagnosticMetrics {
	private final MeterRegistry registry;
	public MapFirstDiagnosticMetrics(MeterRegistry registry) { this.registry = registry; }
	public void emitted(MapFirstDiagnosticEvent event) {
		if (registry == null) return;
		registry.counter("pinpop.place.enrichment.diagnostics.events",
				"kind", event.kind().name(), "stage", event.stage().name(),
				"outcome", event.outcome().name(), "reason", event.reason().name()).increment(event.count());
	}
	public void dropped(MapFirstDiagnosticEvent.Reason reason) {
		if (registry == null) return;
		switch (reason ){
			case ENCODE_REJECTED, QUEUE_OVERFLOW, WRITE_FAILED, AFTER_INVOCATION_END ->
				registry.counter("pinpop.place.enrichment.diagnostics.dropped", "reason", reason.name()).increment();
			default -> { /* Not an allowed queue/encoder drop label. */ }
		}
	}
}
