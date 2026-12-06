package com.pinpop.placeenrichment.application.port.out.persistence;
import com.pinpop.placeenrichment.domain.persistence.*;
import java.time.Instant;
import java.util.*;
public interface SharedEnrichmentReadStore {
    record Graph(NeutralEnrichmentResult result,Instant freshUntil,Instant displayUntil,Instant collectedAt,List<UUID> sourceUses) {
        public Graph(NeutralEnrichmentResult r,Instant fresh,Instant display,List<UUID> uses){this(r,fresh,display,r.researchedAt(),uses);}
    }
    record DisplayComponent(Graph graph,long generation) {}
    record Image(UUID id,UUID runId,UUID sourceUse,String objectKey,String version,int width,int height,int bytes,int order,
                 Instant collectedAt,Instant displayUntil,Instant retentionUntil,Instant freshUntil) {}
    record Material(SharedEnrichmentStore.Root root,SharedEnrichmentStore.Job latest,Graph graph,List<Image> images,
                    Map<UUID,SharedEnrichmentPolicy.Use> uses, Map<String,DisplayComponent> displayComponents) {
        public Material(SharedEnrichmentStore.Root root,SharedEnrichmentStore.Job latest,Graph graph,List<Image> images,
                Map<UUID,SharedEnrichmentPolicy.Use> uses) {
            this(root, latest, graph, images, uses, Map.of());
        }
    }
    Map<UUID,Material> readBatch(UUID epoch,Collection<UUID> publicIds);
}
