package com.pinpop.placeenrichment.application.port.out.persistence;
import java.time.Instant;
import java.util.*;
public interface SharedEnrichmentJobOutcomeStore {
    List<Outcome> outcomes(List<Link> links);
    Optional<Link> receiptJob(ReceiptLookup request);
    record ReceiptLookup(UUID owner,UUID epoch,UUID cardId,UUID publicPlaceId,UUID requestId,String bodyDigest) { }
    record Link(UUID epoch,UUID publicPlaceId,UUID jobId,UUID incarnation,long generation) { }
    record Outcome(Link link,boolean found,String textStatus,String imageStatus,Instant terminalAt,String terminalReason,Instant retryAfter,boolean unresolvedProviderCall, Instant admittedAt, Instant executionStartedAt, Instant executionDeadline, Instant imagePublishedAt){
        public Outcome(Link link,boolean found,String textStatus,String imageStatus,Instant terminalAt,String terminalReason,
                Instant retryAfter,boolean unresolvedProviderCall,Instant admittedAt,Instant executionStartedAt,Instant executionDeadline){
            this(link,found,textStatus,imageStatus,terminalAt,terminalReason,retryAfter,unresolvedProviderCall,
                admittedAt,executionStartedAt,executionDeadline,null);
        }
        public Outcome(Link link,boolean found,String textStatus,String imageStatus,Instant terminalAt,String terminalReason,Instant retryAfter,boolean unresolvedProviderCall){
            this(link,found,textStatus,imageStatus,terminalAt,terminalReason,retryAfter,unresolvedProviderCall,null,null,null);
        }
        public static Outcome missing(Link link){return new Outcome(link,false,null,null,null,null,null,true);}
    }
}
