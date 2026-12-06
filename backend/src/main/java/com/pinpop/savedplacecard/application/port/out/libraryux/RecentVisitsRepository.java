package com.pinpop.savedplacecard.application.port.out.libraryux;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One business statement; count includes REMOVED cards, rows include only ACTIVE cards. */
public interface RecentVisitsRepository {
    Snapshot read(UUID ownerId);
    default Snapshot read(UUID owner,boolean neutral){return read(owner);}
    record Visit(UUID ownerId, UUID visitId, UUID cardId, String displayName, Instant visitedAt,UUID placeId,String identityScheme) { public Visit(UUID owner,UUID visit,UUID card,String name,Instant at){this(owner,visit,card,name,at,null,null);} }
    record Snapshot(long totalVisitCount, List<Visit> visits,UUID dataEpoch,boolean hasNaver,boolean expiredEpoch,boolean missingProjection,java.util.List<com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right> rights,boolean hasPublic) {
        public Snapshot(long count,List<Visit> visits,UUID epoch,boolean naver,boolean expired,boolean missing,java.util.List<com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right> rights){this(count,visits,epoch,naver,expired,missing,rights,false);}
        public Snapshot(long count,List<Visit> visits){this(count,visits,null,false,false,false,java.util.List.of());}
        public Snapshot { visits = List.copyOf(visits);rights=List.copyOf(rights); }
    }
}
