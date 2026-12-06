package com.pinpop.placeenrichment.application.port.out.persistence;

import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.*;

/** Constant-count bulk reads; all rows stay within the caller's owner/epoch snapshot. */
public interface NeutralEnrichmentReadPort {
    Map<UUID,Row> latest(UUID owner,UUID epoch,Collection<UUID> bindings);
    Map<UUID,Row> byJob(UUID owner,UUID epoch,Collection<UUID> jobs);
    record Row(NeutralEnrichmentJob job,NeutralEnrichmentSnapshot snapshot,List<NeutralEnrichmentSourceUse> sourceUses){
        public Row {Objects.requireNonNull(job);sourceUses=List.copyOf(sourceUses);}
    }
}
