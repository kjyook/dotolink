package com.pinpop.savedplacecard.application.port.out.recommendation;
import java.time.Instant;
import java.util.*;
public interface SavedRecommendationProjection {
    Optional<Current> current(UUID publicId);
    Update accept(UUID owner,UUID card,Payload input,Current ineligible);
    void invalidate(Current ineligible);
    default boolean link(UUID owner,UUID card,UUID place){return false;}
    int embed(List<Update> updates,boolean afterCommit);
    List<Current> publicRepairs(UUID after,int limit);
    record FieldUse(boolean description,List<String> keywords) {
        public FieldUse { keywords=List.copyOf(keywords); }
        @Override public String toString(){return "SavedRecommendationFieldUse[redacted]";}
    }
    record Permission(String source,String profileId,String revision,Instant validUntil,FieldUse fields,Map<String,String> shared) {
        public Permission(String source,String profileId,String revision,Instant validUntil,FieldUse fields){this(source,profileId,revision,validUntil,fields,null);}
        public Permission(String source,String profileId,String revision,Instant validUntil){this(source,profileId,revision,validUntil,null);}
        @Override public String toString(){return "SavedRecommendationPermission[redacted]";}
    }
    record Payload(UUID publicId,UUID observationId,Instant observedAt,String name,String address,String category,String description,List<String> keywords,
            String status,UUID resultId,List<Permission> permissions,Instant permittedUntil){
        public Payload{keywords=List.copyOf(keywords);permissions=List.copyOf(permissions);}
        @Override public String toString(){return "SavedRecommendationPayload[redacted]";}
    }
    record Current(UUID placeId,Payload input,String hash,boolean vectorReady){@Override public String toString(){return "SavedRecommendationCurrent[redacted]";}}
    record Update(UUID placeId,String hash,String document,boolean needsEmbedding,boolean applied){@Override public String toString(){return "SavedRecommendationUpdate[redacted]";}}
}
