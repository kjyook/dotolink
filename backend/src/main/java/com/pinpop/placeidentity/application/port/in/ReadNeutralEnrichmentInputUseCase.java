package com.pinpop.placeidentity.application.port.in;

import java.time.Instant;
import java.util.*;

/** Current owner-private input authority. No provider URL, credential or model permission is exported. */
public interface ReadNeutralEnrichmentInputUseCase {
    Result read(Request request);
    default Map<UUID,Result> readBatch(UUID owner,UUID epoch,Map<UUID,UUID> observations) {
        if(observations.size()>50)throw new IllegalArgumentException("input batch cap");
        var result=new LinkedHashMap<UUID,Result>();observations.forEach((binding,input)->result.put(binding,read(new Request(owner,epoch,binding,input,false))));return Map.copyOf(result);
    }
    record Request(UUID ownerId, UUID dataEpoch, UUID ownerBindingId, UUID inputObservationId, boolean lock) {
        public Request { Objects.requireNonNull(ownerId); Objects.requireNonNull(dataEpoch); new NaverPublicPlaceIdentity.OwnerBindingId(ownerBindingId); Objects.requireNonNull(inputObservationId); }
        @Override public String toString() { return "EnrichmentInputRequest[redacted]"; }
    }
    enum State { AVAILABLE, OWNER_INACTIVE, STALE_TARGET, CAPABILITY_EXPIRED }
    /** rightsDeadline is a finite input execution snapshot window for a non-expiring service policy; it never expires the card. */
    record Input(String name, String roadAddress, String lotAddress, String category,
            Instant rightsDeadline, Set<String> queryFields, Selection selection) {
        public Input(String name,String roadAddress,String lotAddress,String category,Instant rightsDeadline,Set<String> queryFields) {
            this(name,roadAddress,lotAddress,category,rightsDeadline,queryFields,null);
        }
        public Input {
            Objects.requireNonNull(name); Objects.requireNonNull(category); Objects.requireNonNull(rightsDeadline);
            queryFields=Set.copyOf(queryFields);
            if(name.isBlank() || roadAddress==null && lotAddress==null
                    || !Set.of("name","roadAddress","lotAddress").containsAll(queryFields)) throw new IllegalArgumentException("invalid enrichment input");
        }
        public boolean permitsQuery(Set<String> fields) { return queryFields.containsAll(fields); }
        /** Narrow approved recommendation successor; general model permission remains unchanged. */
        public boolean permitsRecommendation(Set<String> fields) {
            return selection!=null && Set.of("name","address","category").containsAll(fields);
        }
        /** Existing candidate profiles intentionally never grant model input. */
        public boolean permitsModel(Set<String> fields) { return fields.isEmpty(); }
        @Override public String toString() { return "EnrichmentInput[redacted]"; }
    }
    record Selection(UUID publicPlaceId,UUID observationId,Instant observedAt) {
        public Selection { Objects.requireNonNull(publicPlaceId); Objects.requireNonNull(observationId); Objects.requireNonNull(observedAt); }
        @Override public String toString() { return "RecommendationInputSelection[redacted]"; }
    }
    record Result(State state, Input input, Instant evaluatedAt) {
        public Result { Objects.requireNonNull(state); Objects.requireNonNull(evaluatedAt); if((state==State.AVAILABLE)!=(input!=null)) throw new IllegalArgumentException("invalid input authority"); }
        @Override public String toString() { return "EnrichmentInputResult["+state+"]"; }
    }
}
