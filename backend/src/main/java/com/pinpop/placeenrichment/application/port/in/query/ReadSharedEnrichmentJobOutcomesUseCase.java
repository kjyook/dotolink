package com.pinpop.placeenrichment.application.port.in.query;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Exact execution identity, independent of the latest public-place projection. */
public interface ReadSharedEnrichmentJobOutcomesUseCase {
    List<Outcome> read(List<Link> links);
    record Link(UUID epoch, UUID publicPlaceId, UUID jobId, UUID incarnation, long generation) {
        public Link { Objects.requireNonNull(epoch); Objects.requireNonNull(publicPlaceId); Objects.requireNonNull(jobId); Objects.requireNonNull(incarnation); if (generation < 1) throw new IllegalArgumentException("invalid job link"); }
    }
    record Outcome(Link link, boolean found, String textStatus, String imageStatus, Instant terminalAt,
            String terminalReason, Instant retryAfter, boolean unresolvedProviderCall, Instant admittedAt, Instant executionStartedAt, Instant executionDeadline, Instant imagePublishedAt) {
        public Outcome(Link link,boolean found,String textStatus,String imageStatus,Instant terminalAt,String terminalReason,
                Instant retryAfter,boolean unresolvedProviderCall,Instant admittedAt,Instant executionStartedAt,Instant executionDeadline){
            this(link,found,textStatus,imageStatus,terminalAt,terminalReason,retryAfter,unresolvedProviderCall,
                admittedAt,executionStartedAt,executionDeadline,null);
        }
        public Outcome(Link link,boolean found,String textStatus,String imageStatus,Instant terminalAt,String terminalReason,Instant retryAfter,boolean unresolvedProviderCall){
            this(link,found,textStatus,imageStatus,terminalAt,terminalReason,retryAfter,unresolvedProviderCall,null,null,null);
        }
        public static Outcome missing(Link link) { return new Outcome(link, false, null, null, null, null, null, true); }
    }
}
