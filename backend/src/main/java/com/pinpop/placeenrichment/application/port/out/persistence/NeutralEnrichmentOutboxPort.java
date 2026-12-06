package com.pinpop.placeenrichment.application.port.out.persistence;

import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentScope;

public interface NeutralEnrichmentOutboxPort {
    List<Claim> claimBatch(UUID token);
    Optional<Claim> renew(UUID outboxId,UUID token);
    boolean published(UUID outboxId,UUID token);
    record Claim(UUID outboxId,UUID jobId,NeutralEnrichmentScope scope,Instant requestedAt,
            UUID token,Instant until,int publishCount,String originTraceparent) {
        public Claim(UUID outboxId,UUID jobId,NeutralEnrichmentScope scope,Instant requestedAt,UUID token,Instant until,int publishCount){this(outboxId,jobId,scope,requestedAt,token,until,publishCount,null);}
        public Claim { originTraceparent=com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext.normalize(originTraceparent); }
    }
}
