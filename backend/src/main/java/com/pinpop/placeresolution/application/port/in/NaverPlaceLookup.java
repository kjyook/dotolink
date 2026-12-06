package com.pinpop.placeresolution.application.port.in;

import java.util.List;
import static com.pinpop.placeresolution.application.port.in.PlaceProviderDiagnostic.Code.*;
/** D8 successor tuple. Old Kakao enums are never admitted or string-replaced here. */
public record NaverPlaceLookup(Status status,Reason reasonCode,boolean retryable,List<NaverPlaceCandidate> candidates,PlaceProviderDiagnostic diagnostic) {
    public enum Status {NOT_STARTED,SOURCE_INCOMPLETE,SINGLE_CANDIDATE,AMBIGUOUS,NO_CANDIDATE,TIMED_OUT,RATE_LIMITED,FAILED}
    public enum Reason {QUERY_TOO_LONG,PROVIDER_ZERO_RESULTS,NO_REGION_MATCH,ALL_DOCUMENTS_INVALID,PLACE_PROVIDER_TIMEOUT,PLACE_PROVIDER_RATE_LIMITED,PLACE_PROVIDER_FAILED}
    public NaverPlaceLookup{
        java.util.Objects.requireNonNull(status);candidates=List.copyOf(candidates);if(candidates.stream().anyMatch(c->c.regionMatch()==NaverPlaceCandidate.Match.CONFLICTED)||candidates.size()>5||candidates.stream().map(NaverPlaceCandidate::candidateId).distinct().count()!=candidates.size())throw invalid();
        boolean valid=switch(status){
            case NOT_STARTED->reasonCode==null&&!retryable&&candidates.isEmpty()&&diagnostic==null;
            case SOURCE_INCOMPLETE->reasonCode==Reason.QUERY_TOO_LONG&&!retryable&&candidates.isEmpty()&&diagnostic==null;
            case SINGLE_CANDIDATE,AMBIGUOUS->reasonCode==null&&(diagnostic==null?!retryable:retryable==diagnostic.retryable())&&(status==Status.SINGLE_CANDIDATE?candidates.size()==1:candidates.size()>=2)&&(diagnostic==null||diagnostic.stage()==PlaceProviderDiagnostic.Stage.NAVER_LOCAL);
            case NO_CANDIDATE->reasonCode!=null&&List.of(Reason.PROVIDER_ZERO_RESULTS,Reason.NO_REGION_MATCH,Reason.ALL_DOCUMENTS_INVALID).contains(reasonCode)&&!retryable&&candidates.isEmpty()&&diagnostic==null;
            case TIMED_OUT->reasonCode==Reason.PLACE_PROVIDER_TIMEOUT&&retryable&&candidates.isEmpty()&&diagnostic!=null&&List.of(UPSTREAM_TIMEOUT,TRANSPORT_TIMEOUT).contains(diagnostic.code());
            case RATE_LIMITED->reasonCode==Reason.PLACE_PROVIDER_RATE_LIMITED&&retryable&&candidates.isEmpty()&&diagnostic!=null&&List.of(THROTTLED,RATE_LIMITED).contains(diagnostic.code());
            case FAILED->reasonCode==Reason.PLACE_PROVIDER_FAILED&&candidates.isEmpty()&&diagnostic!=null&&retryable==diagnostic.retryable()&&!List.of(UPSTREAM_TIMEOUT,TRANSPORT_TIMEOUT,THROTTLED,RATE_LIMITED).contains(diagnostic.code());
        };if(!valid)throw invalid();
    }
    @Override public String toString(){return "NaverPlaceLookup[redacted]";}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("invalid Naver lookup tuple");}
}
