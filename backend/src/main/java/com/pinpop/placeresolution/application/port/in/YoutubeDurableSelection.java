package com.pinpop.placeresolution.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Private result payload containing verified candidate observations and no Ask transcript. */
public record YoutubeDurableSelection(String schemaVersion, UUID dataEpoch, YoutubeSelectionSource source,
        List<NaverPlaceSelection.Entry> places, PlaceCandidateResolutionResponseV4.Recovery recovery,
        PlaceProviderDiagnostic lookupDiagnostic, List<NaverSelectionProofUseCase.Observed> observations,
        List<NeutralPlaceAccessUseCase.Binding> rightsBindings, Instant observedAt) {
    public static final String SCHEMA_VERSION = "naver-source-durable.youtube.v1";

    public YoutubeDurableSelection {
        Objects.requireNonNull(dataEpoch);
        Objects.requireNonNull(source);
        Objects.requireNonNull(recovery);
        Objects.requireNonNull(observedAt);
        places = List.copyOf(places);
        observations = List.copyOf(observations);
        rightsBindings = List.copyOf(rightsBindings);
        if (!SCHEMA_VERSION.equals(schemaVersion) || places.size() > 10 || rightsBindings.isEmpty()
                || observedAt.isBefore(Instant.EPOCH) || observedAt.getNano() != 0) {
            throw new IllegalArgumentException("Invalid YouTube durable selection");
        }
        for (int i = 0; i < places.size(); i++) {
            if (!("pc-" + (i + 1)).equals(places.get(i).placeContextId())) {
                throw new IllegalArgumentException("Invalid YouTube entry ordering");
            }
        }
        var candidates = places.stream().flatMap(place -> place.lookup().candidates().stream()).toList();
        if (candidates.size() != observations.size()) throw new IllegalArgumentException("Invalid YouTube inventory");
        for (int i = 0; i < candidates.size(); i++) {
            var candidate = candidates.get(i);
            var observed = observations.get(i);
            NaverPlaceObservation.requireCoverage(observed.observation().content(), observed.rightsBindings());
            if (!dataEpoch.equals(candidate.dataEpoch()) || !candidate.candidateId().equals(observed.candidateId())
                    || !Objects.equals(candidate.sourceEntryId(), observed.sourceEntryId())
                    || !candidate.observationDigest().equals(observed.observation().observationDigest())
                    || !observed.observation().content().digest().equals(observed.observation().observationDigest())) {
                throw new IllegalArgumentException("Invalid YouTube observation");
            }
        }
    }

    @Override
    public String toString() {
        return "YoutubeDurableSelection[redacted]";
    }
}
