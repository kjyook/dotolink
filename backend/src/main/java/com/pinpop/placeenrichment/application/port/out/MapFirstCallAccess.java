package com.pinpop.placeenrichment.application.port.out;

import java.time.Duration;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCallObservation;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.SourceDocument;

/** Job-local runtime control. A reservation commits before any provider dispatch. */
public interface MapFirstCallAccess extends MapFirstEnrichmentPort.CallControl {
	Duration remaining(Duration maximum);
	Call reserve(MapFirstCallObservation.Stage stage);
	void failure(MapFirstProviderFailure failure);
	void source(SourceDocument source, String method);
	interface Call extends AutoCloseable {
		void complete(MapFirstCallObservation observation);
		@Override void close();
	}
}
