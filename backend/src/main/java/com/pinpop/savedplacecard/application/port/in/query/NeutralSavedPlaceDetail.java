package com.pinpop.savedplacecard.application.port.in.query;
import java.util.*;
/** Basic detail family retains the card/source/owner-description wrapper with an independent neutral place branch. */
public record NeutralSavedPlaceDetail(String schemaVersion,String origin,Content detail,Information sourceInformation){
    public record Card(UUID id,String relationship,String storageState,String savedAt,String lastSavedAt,String updatedAt,long revision) { }
    public record Information(String sourceUrl,String summary,List<String> displayTexts){public Information{displayTexts=List.copyOf(displayTexts);}}
    public record Comparison(String sourceEntryId,String regionMatch,FloorUnit floorUnitMatch) {public Comparison{match(regionMatch);Objects.requireNonNull(floorUnitMatch);if(sourceEntryId!=null&&!sourceEntryId.matches("pc-(?:[1-9]|10)"))throw invalid();}}
    public record FloorUnit(String floor,String unit) {public FloorUnit{match(floor);match(unit);}}
    public sealed interface SourceItem permits Source, TikTokSource, YoutubeSource {
        UUID id();
        String platform();
        String url();
        Comparison comparison();
    }
    public record Source(UUID id,String platform,String url,Comparison comparison) implements SourceItem {public Source{Objects.requireNonNull(id);if("PINPOP_MAP".equals(platform)){if(url!=null||comparison!=null&&comparison.sourceEntryId()!=null)throw invalid();}else if(!"INSTAGRAM".equals(platform)||url==null||!url.matches("https://(?:instagram[.]com|www[.]instagram[.]com|m[.]instagram[.]com)/(?:p|reel|reels)/[A-Za-z0-9_-]{5,64}/")||comparison!=null&&comparison.sourceEntryId()==null)throw invalid();}}
    public record TikTokSource(UUID id, String platform, String url, Comparison comparison,
            String contentType, String previewUrl) implements SourceItem {
        public TikTokSource {
            Objects.requireNonNull(id);
            var post = com.pinpop.extraction.application.port.in.TikTokPostUrl.parseCanonical(url);
            if (!"TIKTOK".equals(platform) || post.isEmpty()
                    || !List.of("PHOTO", "VIDEO").contains(contentType)
                    || ("VIDEO".equals(contentType) && post.orElseThrow().route()
                        != com.pinpop.extraction.application.port.in.TikTokPostUrl.Route.VIDEO)
                    || (previewUrl != null && !com.pinpop.placeresolution.application.port.in.TikTokSelectionSource.validPreview(previewUrl))) {
                throw invalid();
            }
        }
    }
    public record YoutubeSource(UUID id, String platform, String url, Comparison comparison,
            String contentType, String previewUrl) implements SourceItem {
        public YoutubeSource {
            Objects.requireNonNull(id);
            var video = com.pinpop.extraction.application.port.in.YoutubeVideoUrl.parseCanonical(url).orElseThrow(NeutralSavedPlaceDetail::invalid);
            if (!"YOUTUBE".equals(platform) || !"VIDEO".equals(contentType)
                    || previewUrl != null && !video.matchesPreview(previewUrl)) throw invalid();
        }
        @Override public String toString() { return "YoutubeSource[redacted]"; }
    }
    public record Sources(long count,boolean hasMore,List<? extends SourceItem> items){public Sources{items=List.copyOf(items);if(count<1||count>9007199254740991L||items.isEmpty()||items.size()>20||items.size()>count||hasMore!=(count>items.size())||items.stream().map(SourceItem::id).distinct().count()!=items.size())throw invalid();}}
    public record Unavailable(String status,String reason) { }
    public record Content(Card card,NeutralSavedPlaceCardView place,Sources sources,Unavailable enrichment,Void placeEnrichment,Void mapFirstEnrichment) { }
    private static void match(String value){if(!List.of("MATCHED","CONFLICTED","UNVERIFIABLE","NOT_CONSTRAINED").contains(value))throw invalid();}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("invalid neutral detail");}
}
