package com.pinpop.savedplacecard.application.port.in.query;
import com.pinpop.savedplacecard.application.port.in.NeutralSavedPlaceProjection;
import java.util.*;
/** Existing map wrapper and 100-row paging, with the neutral/private place union. */
public interface ReadNeutralMapUseCase {
    boolean hasNaver(UUID owner,boolean includeMapSaved,long deadlineNanos);
    Page read(Query query,long deadlineNanos);
    record Query(UUID owner,String cursor,boolean includeUserConfirmed,boolean includeAddress,boolean includeMapSaved,String placeContract) {
        public Query(UUID owner,String cursor,boolean personal,boolean address,boolean maps){this(owner,cursor,personal,address,maps,"neutral-v2");}
        public Query{if(!Set.of("neutral-v1","neutral-v2").contains(placeContract))throw new IllegalArgumentException("invalid place contract");}
    }
    record Page(String schemaVersion,UUID dataEpoch,List<Item> items,Pagination page){public Page{items=List.copyOf(items);}}
    record Pagination(int limit,String nextCursor) { }
    record Item(UUID cardId,String origin,String displayName,String longitude,String latitude,String libraryCategory,String displayCategoryLabel,List<String> displayKeywords,String displayAddress,String providerCategoryRaw,NeutralSavedPlaceProjection.Category category,NeutralSavedPlaceCardView place){public Item{displayKeywords=List.copyOf(displayKeywords);}}
    final class InvalidCursor extends RuntimeException { }
}
