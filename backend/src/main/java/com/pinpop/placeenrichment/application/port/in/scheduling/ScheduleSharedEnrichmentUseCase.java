package com.pinpop.placeenrichment.application.port.in.scheduling;
import java.time.Instant;
import java.util.*;
public interface ScheduleSharedEnrichmentUseCase {
    Receipt schedule(Request request);
    default Optional<Receipt> deferredReceipt(Request request){return Optional.empty();}
    default Receipt recordDeferredAcceptance(Request request){throw new IllegalStateException("deferred receipt unavailable");}
    default void removePrivateCardReceipts(UUID owner,UUID card) {}
    record Request(UUID owner,UUID epoch,UUID cardId,UUID publicPlaceId,UUID requestId,String bodyDigest,String kind,boolean deferredExecution) {
        public Request(UUID owner,UUID epoch,UUID cardId,UUID publicPlaceId,UUID requestId,String bodyDigest,String kind){this(owner,epoch,cardId,publicPlaceId,requestId,bodyDigest,kind,false);}
        public Request(UUID owner,UUID epoch,UUID cardId,UUID publicPlaceId,UUID requestId,String bodyDigest){this(owner,epoch,cardId,publicPlaceId,requestId,bodyDigest,"REFRESH");}
        public Request {
            Objects.requireNonNull(owner);Objects.requireNonNull(epoch);Objects.requireNonNull(cardId);Objects.requireNonNull(requestId);
            if(bodyDigest==null || !bodyDigest.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("invalid receipt digest");
            if(!Set.of("SAVE","REFRESH").contains(kind))throw new IllegalArgumentException("invalid receipt kind");
        }
        @Override public String toString(){return "SharedAdmissionRequest[redacted]";}
    }
    enum HttpResult { GOOD, BAD, EXCLUDED }
    /** Current-call observation only; the explicit stored/public receipt serializers omit it. */
    record Receipt(UUID dataEpoch,UUID cardId,UUID requestId,String decision,String reason,UUID publicPlaceId,
                   UUID incarnationId,String generation,String publicationRevision,Instant retryAfter,HttpResult httpResult) {
        public Receipt(UUID dataEpoch,UUID cardId,UUID requestId,String decision,String reason,UUID publicPlaceId,
                       UUID incarnationId,String generation,String publicationRevision,Instant retryAfter) {
            this(dataEpoch,cardId,requestId,decision,reason,publicPlaceId,incarnationId,generation,publicationRevision,retryAfter,
                switch(decision) {
                    case "SCHEDULED","JOINED","CACHE_HIT" -> HttpResult.GOOD;
                    case "COOLDOWN" -> HttpResult.EXCLUDED;
                    case "SKIPPED" -> Set.of("NOT_ELIGIBLE","NEEDS_PLACE_RECONFIRMATION").contains(Objects.toString(reason,""))
                        ? HttpResult.EXCLUDED : HttpResult.BAD;
                    default -> HttpResult.BAD;
                });
        }
        public Receipt { Objects.requireNonNull(httpResult); }
        public Receipt withHttpResult(HttpResult result) {
            return new Receipt(dataEpoch,cardId,requestId,decision,reason,publicPlaceId,incarnationId,generation,publicationRevision,retryAfter,result);
        }
    }
    static ScheduleSharedEnrichmentUseCase disabled(){return r->new Receipt(r.epoch(),r.cardId(),r.requestId(),"SKIPPED","CAPABILITY_UNAVAILABLE",r.publicPlaceId(),null,"0","0",null);}
    final class Conflict extends RuntimeException { public Conflict(){super("shared receipt conflict");} }
}
