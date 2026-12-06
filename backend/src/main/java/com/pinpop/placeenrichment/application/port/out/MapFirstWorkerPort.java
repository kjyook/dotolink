package com.pinpop.placeenrichment.application.port.out;

import java.time.Instant;
import java.time.Duration;
import java.util.List;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.AttemptLease;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.ProviderObservation;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCompletionPolicy.Result;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.SourceDocument;

/** Runs one pinned map-first job inside the existing consumer, never at API admission. */
public interface MapFirstWorkerPort {
	default boolean ready() { return true; }
	Run execute(AttemptLease lease, ProviderObservation place, Instant observedAt, Duration budget);
	record Source(SourceDocument document, String method) {
		@Override public String toString() { return "MapFirstSource[<redacted>]"; }
	}
	record Run(Result result, List<Source> sources, MapFirstProviderFailure failure,
            com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates.Selection images,
            com.pinpop.placeenrichment.domain.persistence.MapFirstSnapshot preparedSnapshot) implements AutoCloseable {
        public Run(Result result, List<Source> sources, MapFirstProviderFailure failure,
                com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates.Selection images) {
            this(result, sources, failure, images, null);
        }
        public Run(Result result, List<Source> sources, MapFirstProviderFailure failure) {
            this(result, sources, failure, null, null);
        }
        public Run { sources = List.copyOf(sources); }
        @Override public void close() { if (images != null) images.close(); }
		@Override public String toString() { return "MapFirstRun[<redacted>]"; }
	}
}
