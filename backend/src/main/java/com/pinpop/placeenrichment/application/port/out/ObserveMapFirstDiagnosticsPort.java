package com.pinpop.placeenrichment.application.port.out;

import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;

/** Bootstrap-owned closed diagnostics, separate from coarse business observation. */
@FunctionalInterface
public interface ObserveMapFirstDiagnosticsPort {
	MapFirstDiagnosticEvent.Delivery record(MapFirstDiagnosticEvent event);

	static ObserveMapFirstDiagnosticsPort noop() {
		return event -> MapFirstDiagnosticEvent.Delivery.DROPPED;
	}
}
