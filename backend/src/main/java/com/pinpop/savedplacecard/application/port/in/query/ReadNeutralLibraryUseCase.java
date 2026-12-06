package com.pinpop.savedplacecard.application.port.in.query;
import com.pinpop.savedplacecard.domain.neutral.ArchiveVenueFilter;
import java.util.*;
/** Header negotiation belongs to the HTTP shell; all returned projections use stored categories. */
public interface ReadNeutralLibraryUseCase {
    String VENUE_FILTER_VERSION = ArchiveVenueFilter.VERSION;

    static boolean isVenueFilter(String category) {
        return ArchiveVenueFilter.fromQuery(category) != null;
    }

    boolean hasNaver(UUID owner,boolean includeMapSaved,long deadlineNanos);
    Page read(Query query,long deadlineNanos);
    record Query(UUID owner,String reader,String q,String category,String execution,String sort,boolean favoriteOnly,int limit,String cursor,boolean includeUserConfirmed,boolean includeMapSaved,String regionCode,String placeContract,boolean sharedEnrichment, SavedPlaceSourceContract sourceContract) {
        public Query(UUID owner, String reader, String q, String category, String execution, String sort,
                boolean favorite, int limit, String cursor, boolean personal, boolean maps, String region,
                String contract, boolean shared, boolean tiktok) {
            this(owner, reader, q, category, execution, sort, favorite, limit, cursor, personal, maps,
                    region, contract, shared, SavedPlaceSourceContract.tiktok(tiktok));
        }
        public boolean tiktok() { return sourceContract.includesTikTok(); }
        public boolean youtube() { return sourceContract.includesYoutube(); }

        public Query(UUID owner,String reader,String q,String category,String execution,String sort,boolean favorite,int limit,String cursor,boolean personal,boolean maps,String region,String contract,boolean shared) {
            this(owner,reader,q,category,execution,sort,favorite,limit,cursor,personal,maps,region,contract,shared,false);
        }
        public Query(UUID owner,String reader,String q,String category,String execution,String sort,boolean favorite,int limit,String cursor,boolean personal,boolean maps,String region,String contract){this(owner,reader,q,category,execution,sort,favorite,limit,cursor,personal,maps,region,contract,false);}
        public Query(UUID owner,String reader,String q,String category,String execution,String sort,boolean favorite,int limit,String cursor,boolean personal,boolean maps,String region){this(owner,reader,q,category,execution,sort,favorite,limit,cursor,personal,maps,region,"neutral-v2");}
        public Query{if(!Set.of("neutral-v1","neutral-v2").contains(placeContract))throw new IllegalArgumentException("invalid place contract");}
    }
    record Page(String schemaVersion,UUID dataEpoch,QueryView query,Library library,Counts counts,List<Item> items,Pagination page){public Page{items=List.copyOf(items);}}
    record QueryView(String category,String execution,String sort,boolean favoriteOnly,String timeZone,String weekStart,String weekEndExclusive,String regionCode) { }
    record Library(long activeTotal) { }
    record Counts(long total,long pending,long thisWeek,long visited) { }
    record Pagination(int limit,String nextCursor) { }
    record Address(String kind,String displayLabel,String road,String lot) { }
    record Category(String displayLabel,String name,String groupCode,String groupName) { }
    record Region(String status,String code,String label,String reason) { }
    record Thumbnail(String kind,String url) { }
    record SourceSummary(String platform, String url) {
        public SourceSummary {
            if ("PINPOP_MAP".equals(platform) ? url != null
                    : "INSTAGRAM".equals(platform) ? url == null || !url.matches("https://(?:instagram[.]com|www[.]instagram[.]com|m[.]instagram[.]com)/(?:p|reel|reels)/[A-Za-z0-9_-]{5,64}/")
                    : "YOUTUBE".equals(platform) ? com.pinpop.extraction.application.port.in.YoutubeVideoUrl.parseCanonical(url).isEmpty()
                    : !"TIKTOK".equals(platform) || com.pinpop.extraction.application.port.in.TikTokPostUrl.parseCanonical(url).isEmpty())
                throw new IllegalArgumentException("invalid primary source");
        }
    }
    record Item(UUID cardId,String origin,String displayName,Region region,Address address,Category category,String lastSavedAt,Thumbnail thumbnail,String libraryCategory,String displayCategoryLabel,List<String> displayKeywords,String executionStatus,long visitCount,String lastVisitedAt,String nextPlannedForDate,boolean favorite,int keywordCount,boolean hasAdditionalKeywords,long revision,NeutralSavedPlaceCardView place,SourceSummary primarySource){public Item{displayKeywords=List.copyOf(displayKeywords);}}
    final class InvalidCursor extends RuntimeException { }
}
