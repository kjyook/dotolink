package com.pinpop.recommendation.application.port.in;

import java.time.Instant;
import java.util.*;

/** Source-owned preparation hands off only permitted fields; this capability never calls the source back. */
public interface MaintainRecommendationPlacesUseCase {
    Update accept(Input input, ExpectedCurrent replacement);
    Optional<Current> current(UUID publicPlaceId);
    default Optional<Update> pending(UUID publicPlaceId){return Optional.empty();}
    default Optional<Current> currentObservation(UUID observationId){return Optional.empty();}
    default boolean linkBinding(UUID owner,UUID epoch,UUID binding,UUID placeId){return false;}
    default boolean linkCard(UUID owner,UUID card,UUID placeId){return false;}
    default void linkPublic(UUID epoch,UUID publicPlaceId,UUID placeId){}
    default boolean remove(UUID publicPlaceId,ExpectedCurrent expected){return false;}
    boolean invalidate(UUID publicPlaceId, ExpectedCurrent expected);
    boolean storeVector(UUID placeId, String inputHash, List<Float> vector);
    List<Current> publicRepairs(UUID afterPlaceId, int limit);
    record FieldUse(boolean description,List<String> keywords) {
        public FieldUse { keywords=List.copyOf(keywords); }
        @Override public String toString(){return "RecommendationFieldUse[redacted]";}
    }
    record Permission(String source, String profileId, String revision, Instant validUntil,FieldUse fields,Map<String,String> shared) {
        public Permission(String source,String profileId,String revision,Instant validUntil,FieldUse fields){this(source,profileId,revision,validUntil,fields,null);}
        public Permission(String source,String profileId,String revision,Instant validUntil){this(source,profileId,revision,validUntil,null);}
        public Permission{if(shared!=null)shared=Map.copyOf(shared);}
        @Override public String toString() { return "RecommendationPermission[redacted]"; }
    }
    record Input(String origin, UUID publicPlaceId, UUID ownerId, UUID cardId, UUID manualDraftId,
            String name, String address, String category, String description, List<String> keywords,
            Instant observedAt, UUID observationId, String status, UUID resultId, List<Permission> permissions, Instant permittedUntil) {
        public Input { keywords=List.copyOf(keywords); permissions=List.copyOf(permissions); }
        @Override public String toString() { return "PreparedRecommendationInput[redacted]"; }
    }
    /** Legacy replacement requires ineligibility; shared replacement is source-authoritative. */
    record ExpectedCurrent(Instant observedAt, UUID observationId, String inputHash, boolean ineligible) {
        public ExpectedCurrent {
            Objects.requireNonNull(observedAt); Objects.requireNonNull(observationId); Objects.requireNonNull(inputHash);
        }
        @Override public String toString() { return "ExpectedRecommendationSelection[redacted]"; }
    }
    record Current(UUID placeId, Input input, String inputHash, boolean vectorReady) {
        @Override public String toString() { return "CurrentRecommendation[redacted]"; }
    }
    record Update(UUID placeId, String inputHash, String document, boolean needsEmbedding, boolean applied) {
        @Override public String toString() { return "RecommendationUpdate[redacted]"; }
    }
}
