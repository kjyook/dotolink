package com.pinpop.recommendation.application.port.out;

import com.pinpop.recommendation.domain.RecommendationDocument;
import com.pinpop.recommendation.domain.Vector768;
import java.time.Instant;
import java.util.*;

public interface RecommendationStore {
    Optional<Stored> upsert(RecommendationDocument document, RecommendationDocument.Selection expected);
    Optional<Stored> publicCurrent(UUID publicPlaceId);
    default Optional<Stored> currentObservation(UUID observationId){return Optional.empty();}
    default boolean linkBinding(UUID owner,UUID epoch,UUID binding,UUID placeId){return false;}
    default Set<UUID> retainedSources(){return Set.of();}
    default void linkPublic(UUID epoch,UUID publicPlaceId,UUID placeId){}
    default boolean remove(UUID publicPlaceId,RecommendationDocument.Selection expected){return false;}
    boolean invalidate(UUID publicPlaceId, RecommendationDocument.Selection expected);
    boolean link(UUID ownerId, UUID cardId, UUID placeId, UUID manualDraftId);
    boolean storeVector(UUID placeId, String hash, Vector768 vector, Instant now);
    List<Stored> publicRepairs(UUID afterPlaceId, int limit, Instant now);
    List<Stored> savedPublicDocuments(UUID owner, UUID afterPlaceId, int limit);
    List<Frozen> ready(UUID owner, boolean myPlaces, String region, String category, Instant now,
            List<RecommendationDocument.SourcePermission> currentPermissions);
    default List<Frozen> ready(UUID owner,boolean my,String region,String category,Instant now,List<RecommendationDocument.SourcePermission> permissions,java.util.Set<UUID> shared){return ready(owner,my,region,category,now,permissions);}
    Map<UUID,UUID> accessible(UUID owner,boolean myPlaces,List<UUID> ids,Instant now,List<RecommendationDocument.SourcePermission> permissions);
    default Map<UUID,UUID> accessible(UUID owner,boolean my,List<UUID> ids,Instant now,List<RecommendationDocument.SourcePermission> permissions,java.util.Set<UUID> shared){return accessible(owner,my,ids,now,permissions);}
    List<Ranked> rank(List<Frozen> frozen, Vector768 query, Vector768 preference);
    Preference preference(UUID owner);
    void preference(UUID owner, String text);
    boolean preferenceVector(UUID owner, String expectedText, String hash, Vector768 vector);
    record Stored(RecommendationDocument document, String embeddingHash) {
        public boolean ready(Instant now) { return document.inputHash().equals(embeddingHash) && document.provenance().validAt(now); }
        @Override public String toString() { return "StoredRecommendation[redacted]"; }
    }
    record Frozen(UUID placeId, UUID cardId, String name, String address, String category, String document, Vector768 vector, Instant permittedUntil,UUID publicPlaceId) {
        public Frozen(UUID placeId,UUID cardId,String name,String address,String category,String document,Vector768 vector,Instant permittedUntil){this(placeId,cardId,name,address,category,document,vector,permittedUntil,null);}
        public Frozen(UUID placeId,UUID cardId,String name,String address,String category,String document,Vector768 vector){this(placeId,cardId,name,address,category,document,vector,Instant.MAX);}
        @Override public String toString() { return "FrozenRecommendation[redacted]"; }
    }
    record Ranked(UUID placeId, double score) { }
    record Preference(String text, String embeddingHash, Vector768 vector) {
        @Override public String toString() { return "RecommendationPreference[redacted]"; }
    }
}
