package com.pinpop.placeenrichment.application.port.out.persistence;
import java.time.Instant;
import java.util.*;
public interface SharedEnrichmentOutboxStore {
    record Message(UUID id,UUID jobId,Instant requestedAt,String originTraceparent){
        public Message(UUID id,UUID jobId,Instant requestedAt){this(id,jobId,requestedAt,null);}
        public Message { originTraceparent=com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext.normalize(originTraceparent); }
    }
    List<Message> claimMessages(UUID token);
    boolean messagePublished(UUID id,UUID token);
}
