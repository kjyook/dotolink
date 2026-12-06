package com.pinpop.placeenrichment.application.port.out.persistence;

import com.pinpop.placeenrichment.domain.persistence.*;
import java.time.Instant;
import java.util.*;

public interface SharedRecommendationStore {
    record Snapshot(UUID id,long generation,SharedEnrichmentStore.Root root,NeutralEnrichmentResult result,
                    Instant collectedAt,Map<UUID,SharedEnrichmentPolicy.Use> uses){}
    record Authorization(SharedEnrichmentStore.Root root,long generation,SharedEnrichmentPolicy.Use use){}
    Optional<Authorization> authorization(UUID sourceUse);
    Map<UUID,Authorization> authorizations(UUID epoch, Set<UUID> sourceUses);
    boolean ready();
    UUID epoch();
    Optional<Snapshot> current(UUID publicId,boolean lock);
    Optional<Snapshot> snapshot(UUID id);
    List<UUID> page(UUID after,int limit);
}
