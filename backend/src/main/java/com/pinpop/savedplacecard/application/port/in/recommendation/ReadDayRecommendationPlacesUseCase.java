package com.pinpop.savedplacecard.application.port.in.recommendation;

import java.util.*;
import java.time.Instant;

/** Basic permitted place data only. Personal notes, sources and visits are not projected. */
public interface ReadDayRecommendationPlacesUseCase {
    Snapshot freeze(UUID owner,boolean includePublic,long deadlineNanos);
    Access accessible(UUID owner,Snapshot frozen,List<String> selected,long deadlineNanos);
    record Access(boolean epochMatches,Set<String> places){public Access{places=Set.copyOf(places);}}
    record Coordinate(double lat,double lng,String kind) { }
    record Right(String source,String profileId,String revision,List<String> fields,Instant validUntil,Instant retentionDeadline) {
        public Right{fields=List.copyOf(fields);}
    }
    record Place(UUID cardId,UUID publicPlaceId,String name,String address,String category,String providerCategoryRaw,Coordinate coordinate,List<Right> rights) {
        public Place{rights=List.copyOf(rights);}
        public String key(){return cardId==null?"public:"+publicPlaceId:"card:"+cardId;}
        @Override public String toString(){return "PermittedDayPlace[redacted]";}
    }
    record Snapshot(UUID dataEpoch,List<Place> places){public Snapshot{places=List.copyOf(places);}}
}
