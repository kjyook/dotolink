package com.pinpop.placeenrichment.domain.persistence;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** Thirty-day annotation only; it never changes the stored result or acquisition mask. */
public record NeutralEnrichmentFreshness(Instant evaluatedAt,List<UUID> staleCitationIds) {
    public static final long STALE_SECONDS=2592000;
    public NeutralEnrichmentFreshness {staleCitationIds=List.copyOf(staleCitationIds);}
    public static NeutralEnrichmentFreshness evaluate(NeutralEnrichmentResult value,Instant now) {
        if(value==null||value.status()!=NeutralEnrichmentResult.Status.READY&&value.status()!=NeutralEnrichmentResult.Status.PARTIAL)return null;
        Instant evaluated=now.truncatedTo(ChronoUnit.SECONDS);if(evaluated.isBefore(value.researchedAt()))evaluated=value.researchedAt();
        var stale=new ArrayList<UUID>();for(var citation:value.citations()){
            Instant basis=citation.publishedAt()!=null?citation.publishedAt():citation.observedAt();
            if(!evaluated.isBefore(basis.plusSeconds(STALE_SECONDS)))stale.add(citation.id());
        }
        return new NeutralEnrichmentFreshness(evaluated,stale);
    }
}
