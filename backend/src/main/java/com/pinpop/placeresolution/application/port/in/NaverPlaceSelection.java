package com.pinpop.placeresolution.application.port.in;

import java.util.List;
import java.util.Objects;

/** Durable source projection deliberately excludes Caption quotes and all opaque proof tokens. */
public record NaverPlaceSelection(PreparedAsyncPlaceCandidateResolution.Source source,List<Entry> places,
        PlaceCandidateResolutionResponseV4.Recovery recovery,PlaceProviderDiagnostic lookupDiagnostic) {
    public NaverPlaceSelection {
        Objects.requireNonNull(source);Objects.requireNonNull(recovery);places=List.copyOf(places);
        if(places.size()>10)throw new IllegalArgumentException("Naver entry limit");
        for(int i=0;i<places.size();i++)if(!places.get(i).placeContextId().equals("pc-"+(i+1)))throw new IllegalArgumentException("Naver entry order");
    }
    public int candidateCount(){return places.stream().mapToInt(p->p.lookup().retainedCount()).sum();}
    public record Entry(String placeContextId,QualityPlaceSelection.Field placeName,QualityPlaceSelection.Field branchHint,
            QualityPlaceSelection.Field regionHint,QualityPlaceSelection.Field addressHint,QualityPlaceSelection.Field contextHint,
            PlaceCandidateResolutionResponseV4.Region effectiveRegion,PlaceCandidateResolutionResponse.RegionStatus regionStatus,
            NaverPlaceCandidateResolutionResponse.Lookup lookup,String identityKind,PlaceCandidateResolutionResponseV4.Recovery recovery,PlaceSourceInformation sourceInformation) {
        public Entry {
            Objects.requireNonNull(lookup);Objects.requireNonNull(recovery);
            if(!("NAMED".equals(identityKind)&&placeName.value()!=null||"ADDRESS_ONLY".equals(identityKind)&&placeName.value()==null&&addressHint.value()!=null))throw new IllegalArgumentException("Naver entry identity");
        }
        @Override public String toString(){return "NaverSelectionEntry[redacted]";}
    }
    @Override public String toString(){return "NaverSelection[entries="+places.size()+"]";}
}
