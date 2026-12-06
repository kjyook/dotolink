package com.pinpop.savedplacecard.application.port.in.visit;
import java.time.Instant;
import java.util.UUID;
/** Current saved observation and original receipt rights; no provider dispatch or raw fix persistence. */
public interface NeutralVisitAccessUseCase {
    Access access(UUID owner,UUID card,boolean negotiated);
    default Access access(UUID owner,UUID card,String contract){var value=access(owner,card,contract!=null);return new Access(value.epoch(),value.placeId(),value.rewardGroupId(),value.latitude(),value.longitude(),value.eligible(),contract);}
    UUID retain(UUID owner,UUID card,UUID epoch,Instant now);
    void requireRetained(UUID owner,UUID epoch,UUID rights);
    record Access(UUID epoch,UUID placeId,UUID rewardGroupId,Double latitude,Double longitude,boolean eligible,String placeContract) { public Access(UUID epoch,UUID place,UUID reward,Double lat,Double lng,boolean eligible){this(epoch,place,reward,lat,lng,eligible,"neutral-v1");} }
    final class Failure extends RuntimeException {
        private final SavedPlaceVisitMutationResult.Reason reason;
        public Failure(SavedPlaceVisitMutationResult.Reason reason){super("neutral visit access unavailable");this.reason=reason;}
        public SavedPlaceVisitMutationResult.Reason reason(){return reason;}
    }
}
