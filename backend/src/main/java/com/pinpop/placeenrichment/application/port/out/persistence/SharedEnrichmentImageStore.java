package com.pinpop.placeenrichment.application.port.out.persistence;
import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile;
import java.util.*;
public interface SharedEnrichmentImageStore {
    record Asset(UUID id,UUID runId,SharedEnrichmentSourceProfile source,String origin,String pageDigest,String hash,int width,int height,int bytes){}
    Optional<UUID> beginImages(SharedEnrichmentStore.Job job);
    default Optional<UUID> beginProgressiveImages(SharedEnrichmentStore.Job job) { throw new IllegalStateException("progressive images unavailable"); }
    default boolean alreadyDisplayable(SharedEnrichmentStore.Job job, String hash, List<SharedEnrichmentSourceProfile> current) { return false; }
    default boolean hasDisplayableNormal(SharedEnrichmentStore.Job job, List<SharedEnrichmentSourceProfile> current) { return false; }
    default void publishProgressiveImages(SharedEnrichmentStore.Job job, UUID run, List<UUID> ids, boolean normal,
            List<SharedEnrichmentSourceProfile> current) { throw new IllegalStateException("progressive images unavailable"); }
    /** Number of this run’s assets published; -1 if the owning run could not be finished. */
    default int finishProgressiveImages(SharedEnrichmentStore.Job job, UUID run) { throw new IllegalStateException("progressive images unavailable"); }
    boolean reserveImage(SharedEnrichmentStore.Job job,Asset asset);
    boolean imageUploaded(SharedEnrichmentStore.Job job,UUID imageId,String version);
    boolean publishImages(SharedEnrichmentStore.Job job,UUID run,List<UUID> images,List<SharedEnrichmentSourceProfile> current);
    default com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.Publication publishImagesObserved(
            SharedEnrichmentStore.Job job,UUID run,List<UUID> images,List<SharedEnrichmentSourceProfile> current){
        return new com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.Publication(publishImages(job,run,images,current),null);
    }
    void abandonImages(SharedEnrichmentStore.Job job,UUID run,String state);
}
