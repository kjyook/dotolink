package com.pinpop.placeenrichment.application.port.out.persistence;

import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.*;

public interface NeutralEnrichmentResultPort {
    /** Derives source-use membership and retention from locked durable rows, never from caller values. */
    boolean persist(UUID jobId,long fence,UUID token,UUID snapshotId,NeutralEnrichmentResult result);
    Optional<NeutralEnrichmentSnapshot> latest(NeutralEnrichmentScope scope);
    Optional<NeutralEnrichmentSnapshot> snapshot(UUID jobId);
}
