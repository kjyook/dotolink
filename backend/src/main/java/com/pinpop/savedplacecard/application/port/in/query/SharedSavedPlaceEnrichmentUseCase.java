package com.pinpop.savedplacecard.application.port.in.query;
import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase;
import java.time.Instant;
import java.util.*;
public interface SharedSavedPlaceEnrichmentUseCase {
    Batch query(UUID owner,List<UUID> cardIds);
    ScheduleSharedEnrichmentUseCase.Receipt refresh(UUID owner,UUID cardId,UUID requestId);
    ImageGrant image(UUID owner,UUID cardId,UUID imageId);
    record ImageGrant(UUID dataEpoch,String version,Instant evaluatedAt,Instant displayUntil){}
    record Row(UUID cardId,ReadSharedEnrichmentUseCase.Content content){}
    record Batch(UUID dataEpoch,Instant evaluatedAt,List<Row> items){public Batch{items=List.copyOf(items);}}
    enum Code { NOT_FOUND,CONTRACT_RETIRED,DATA_EPOCH_CHANGED,FORBIDDEN,RATE_LIMITED,UNAVAILABLE,REQUEST_CONFLICT }
    final class Rejected extends RuntimeException {private final Code code;public Rejected(Code code){super("shared request rejected");this.code=code;}public Code code(){return code;}}
}
