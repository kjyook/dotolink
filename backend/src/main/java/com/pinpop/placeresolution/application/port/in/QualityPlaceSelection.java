package com.pinpop.placeresolution.application.port.in;
import java.util.List;
import java.util.Objects;
/** Durable, quote-free selection projection. Source names are never synthesized from provider data. */
public record QualityPlaceSelection(PreparedAsyncPlaceCandidateResolution.Source source, List<Entry> places,
        PlaceCandidateResolutionResponseV4.Recovery recovery) {
    public QualityPlaceSelection { Objects.requireNonNull(source); places = List.copyOf(places); Objects.requireNonNull(recovery);
        if (places.size() > 10) throw new IllegalArgumentException("quality entry limit");
        for (int i=0;i<places.size();i++) if (!places.get(i).placeContextId().equals("pc-"+(i+1))) throw new IllegalArgumentException("entry order");
    }
    public int candidateCount() { return places.stream().mapToInt(p -> p.lookup().retainedCount()).sum(); }
    public record Field(String value, List<String> warningCodes) {
        public Field { warningCodes = List.copyOf(warningCodes);
            if (value != null && (value.isBlank() || value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 512 || !warningCodes.isEmpty())) throw new IllegalArgumentException("identity field");
            if (!warningCodes.isEmpty() && !warningCodes.equals(List.of("EVIDENCE_MISMATCH"))) throw new IllegalArgumentException("field warnings");
        }
    }
    public record Entry(String placeContextId, Field placeName, Field branchHint, Field regionHint,
            Field addressHint, Field contextHint, PlaceCandidateResolutionResponseV4.Region effectiveRegion,
            PlaceCandidateResolutionResponse.RegionStatus regionStatus, PlaceCandidateResolutionResponseV4.Lookup lookup,
            String identityKind, PlaceCandidateResolutionResponseV4.Recovery recovery, PlaceSourceInformation sourceInformation) {
        @Override public String toString() { return "QualityEntry[redacted]"; }
        public Entry {
            if (!("NAMED".equals(identityKind) && placeName.value() != null || "ADDRESS_ONLY".equals(identityKind) && placeName.value() == null && addressHint.value() != null)) throw new IllegalArgumentException("quality identity");
        }
    }
    @Override public String toString() { return "QualityPlaceSelection[entries="+places.size()+"]"; }
}
