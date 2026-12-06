package com.pinpop.placeenrichment.application.port.in.recommendation;
import java.time.Instant;
import java.util.*;
/** Source-owned input preparation and access proofs; no consumer DTO crosses this public boundary. */
public interface SharedRecommendationUseCase {
    interface Lease extends AutoCloseable {void close();}
    boolean enabled();
    Lease beginRead();
    enum Preparation { TEXT_PUBLISHED, SAVED, MANUAL }
    Update prepare(UUID publicId,Preparation purpose);
    List<UUID> page(UUID after,int limit);
    /** Empty owner selects all public documents. A present owner selects documents linked to their active cards. */
    Map<UUID,Proof> eligible(Optional<UUID> savedBy);
    Set<UUID> accessible(Collection<Proof> frozen);
    void cleanup();
    Set<UUID> retainedSources();
    record Update(UUID placeId,String inputHash,String document,boolean needsEmbedding,boolean applied){
        @Override public String toString(){return "SharedRecommendationUpdate[redacted]";}
    }
    record Contributor(String source,Instant validUntil,boolean description,List<String> keywords,Map<String,String> metadata){
        public Contributor{keywords=List.copyOf(keywords);metadata=Map.copyOf(metadata);}
        @Override public String toString(){return "SharedRecommendationContributor[redacted]";}
    }
    record Proof(UUID placeId,UUID snapshotId,Instant permittedUntil,List<Contributor> contributors){
        public Proof{contributors=List.copyOf(contributors);}
        @Override public String toString(){return "SharedRecommendationProof[redacted]";}
    }
}
