package com.pinpop.placeenrichment.application.port.in.recommendation;

import java.time.Instant;
import java.util.*;

/** Source-side boundary. No raw citation, URL, note, provider body or cross-feature DTO is exported. */
public interface PrepareRecommendationInputUseCase {
    Result prepare(Request request);
    Result retained(Prepared publicSnapshot);
    /** Source-owned current permissions; composition passes this snapshot with ready searches. */
    List<Permission> permissions();
    enum State { READY, WAITING, INELIGIBLE, UNAVAILABLE, LEGACY_ID_MISSING }
    record Request(UUID ownerId,UUID dataEpoch,UUID ownerBindingId,UUID jobId) {
        public Request(UUID ownerId,UUID dataEpoch,UUID ownerBindingId){this(ownerId,dataEpoch,ownerBindingId,null);}
        public Request { Objects.requireNonNull(ownerId); Objects.requireNonNull(dataEpoch); Objects.requireNonNull(ownerBindingId); }
        @Override public String toString() { return "RecommendationPreparationRequest[redacted]"; }
    }
    record FieldUse(boolean description,List<String> keywords) {
        public FieldUse { keywords=List.copyOf(keywords); }
        @Override public String toString(){return "PreparedRecommendationFieldUse[redacted]";}
    }
    record Permission(String source,String profileId,String revision,Instant validUntil,FieldUse fields) {
        public Permission(String source,String profileId,String revision,Instant validUntil){this(source,profileId,revision,validUntil,null);}
        @Override public String toString() { return "PreparedRecommendationPermission[redacted]"; }
    }
    record Prepared(UUID publicPlaceId,UUID ownerId,UUID ownerBindingId,UUID observationId,Instant observedAt,
            String name,String address,String category,String description,List<String> keywords,
            String status,UUID resultId,List<Permission> permissions,Instant permittedUntil) {
        public Prepared { keywords=List.copyOf(keywords); permissions=List.copyOf(permissions); }
        @Override public String toString() { return "PreparedRecommendationPlace[redacted]"; }
    }
    record Result(State state,Prepared input,boolean currentInputValid) {
        public Result(State state,Prepared input){this(state,input,state==State.READY);}
        public Result { Objects.requireNonNull(state); if((state==State.READY)!=(input!=null))throw new IllegalArgumentException("Invalid recommendation preparation result"); }
        @Override public String toString() { return "RecommendationPreparationResult["+state+"]"; }
    }
}
