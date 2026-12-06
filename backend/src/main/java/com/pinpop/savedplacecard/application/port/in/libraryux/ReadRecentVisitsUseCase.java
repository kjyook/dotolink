package com.pinpop.savedplacecard.application.port.in.libraryux;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Owner-private retained count and ACTIVE latest visits, from one read snapshot. */
public interface ReadRecentVisitsUseCase {
    Result read(UUID ownerId);
    default Result read(UUID owner,boolean neutral){return read(owner);}

    default Result read(UUID owner,String contract){return read(owner,contract!=null);}

    record Visit(UUID visitId, UUID cardId, String displayName, Instant visitedAt,UUID placeId,String identityScheme) { public Visit(UUID visit,UUID card,String name,Instant at){this(visit,card,name,at,null,null);} }
    sealed interface Result {
        record Success(long totalVisitCount, List<Visit> visits,UUID dataEpoch,String placeContract) implements Result {
            public Success(long count,List<Visit> visits,UUID epoch){this(count,visits,epoch,epoch==null?null:"neutral-v1");}
            public Success(long count,List<Visit> visits){this(count,visits,null);}
            public Success { visits = List.copyOf(visits); }
        }
        record Failure(Reason reason) implements Result { }
    }
    enum Reason { TEMPORARILY_UNAVAILABLE, INTERNAL_ERROR,PLACE_CONTRACT_REQUIRED,PLACE_DATA_EPOCH_EXPIRED,PLACE_CAPABILITY_UNAVAILABLE }
}
