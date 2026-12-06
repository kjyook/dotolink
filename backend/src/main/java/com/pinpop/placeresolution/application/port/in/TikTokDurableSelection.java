package com.pinpop.placeresolution.application.port.in;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Owner-private, caption-free selection data for the TikTok-specific result envelope. */
public record TikTokDurableSelection(
        String schemaVersion, UUID dataEpoch, TikTokSelectionSource source,
        List<NaverPlaceSelection.Entry> places, PlaceCandidateResolutionResponseV4.Recovery recovery,
        PlaceProviderDiagnostic lookupDiagnostic, List<NaverSelectionProofUseCase.Observed> observations,
        List<NeutralPlaceAccessUseCase.Binding> rightsBindings, List<String> ocrEntryIds) {

    public TikTokDurableSelection(String schemaVersion, UUID dataEpoch, TikTokSelectionSource source,
            List<NaverPlaceSelection.Entry> places, PlaceCandidateResolutionResponseV4.Recovery recovery,
            PlaceProviderDiagnostic lookupDiagnostic, List<NaverSelectionProofUseCase.Observed> observations,
            List<NeutralPlaceAccessUseCase.Binding> rightsBindings) {
        this(schemaVersion, dataEpoch, source, places, recovery, lookupDiagnostic, observations, rightsBindings, List.of());
    }

    public static final String SCHEMA_VERSION = "naver-source-durable.v4";
    public static final String OCR_SCHEMA_VERSION = "naver-source-durable.v5";

    public TikTokDurableSelection {
        Objects.requireNonNull(dataEpoch);
        Objects.requireNonNull(source);
        Objects.requireNonNull(recovery);
        places = List.copyOf(places);
        observations = List.copyOf(observations);
        rightsBindings = List.copyOf(rightsBindings);
        ocrEntryIds = List.copyOf(ocrEntryIds);
        boolean photo = OCR_SCHEMA_VERSION.equals(schemaVersion);
        var ocrIds = ocrEntryIds;
        if ((!photo && !SCHEMA_VERSION.equals(schemaVersion)) || places.size() > 10 || rightsBindings.isEmpty()
                || photo != !ocrEntryIds.isEmpty()
                || photo && (source.contentType() != TikTokSelectionSource.ContentType.PHOTO
                    || !ocrEntryIds.equals(places.stream()
                        .filter(row -> !row.lookup().candidates().isEmpty() && ocrIds.contains(row.placeContextId()))
                        .map(NaverPlaceSelection.Entry::placeContextId).toList()))) {
            throw new IllegalArgumentException("invalid TikTok durable selection");
        }
        for (int i = 0; i < places.size(); i++) {
            if (!("pc-" + (i + 1)).equals(places.get(i).placeContextId()) || places.get(i).sourceInformation() != null) {
                throw new IllegalArgumentException("invalid TikTok entry");
            }
        }
        var candidates = places.stream().flatMap(place -> place.lookup().candidates().stream()).toList();
        if (candidates.size() != observations.size()) throw new IllegalArgumentException("invalid TikTok inventory");
        for (int i = 0; i < candidates.size(); i++) {
            var candidate = candidates.get(i);
            var observed = observations.get(i);
            NaverPlaceObservation.requireCoverage(observed.observation().content(), observed.rightsBindings());
            if (!dataEpoch.equals(candidate.dataEpoch()) || !candidate.candidateId().equals(observed.candidateId())
                    || !Objects.equals(candidate.sourceEntryId(), observed.sourceEntryId())
                    || !candidate.observationDigest().equals(observed.observation().observationDigest())
                    || !observed.observation().content().digest().equals(observed.observation().observationDigest())) {
                throw new IllegalArgumentException("invalid TikTok observation");
            }
        }
    }

    public boolean isOcrEntry(String id) { return ocrEntryIds.contains(id); }

    @Override
    public String toString() {
        return "TikTokDurableSelection[redacted]";
    }
}
