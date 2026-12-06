package com.pinpop.savedplacecard.domain.neutral;
import com.pinpop.extraction.application.port.in.SocialSourceContract;
import java.util.Objects;
import java.util.UUID;
/** Private reader cursor authority. Epoch, reader and frozen category policy are never inferred from a cursor. */
public record NeutralPlaceReadContext(UUID dataEpoch,Reader reader,String regionCode,String placeContract,java.util.List<String> sharedRevisions, SocialSourceContract sourceContract, ArchiveVenueFilter venueFilter) {
    public NeutralPlaceReadContext(UUID epoch, Reader reader, String region, String contract,
            java.util.List<String> shared, boolean tiktok, ArchiveVenueFilter venue) {
        this(epoch, reader, region, contract, shared, SocialSourceContract.tiktok(tiktok), venue);
    }
    public boolean tiktok() { return sourceContract.includesTikTok(); }
    public boolean youtube() { return sourceContract.includesYoutube(); }
    public NeutralPlaceReadContext(UUID epoch,Reader reader,String region,String contract,java.util.List<String> shared,boolean tiktok){this(epoch,reader,region,contract,shared,tiktok,null);}
    public NeutralPlaceReadContext(UUID epoch,Reader reader,String region,String contract,java.util.List<String> shared){this(epoch,reader,region,contract,shared,false);}
    public NeutralPlaceReadContext(UUID epoch,Reader reader,String region,String contract){this(epoch,reader,region,contract,null);}
    public String enrichmentBinding(){return sharedRevisions==null?"":"shared-place-v1:source-first-keywords-v1:"+String.join(",",sharedRevisions);}
    public static final String CATEGORY_POLICY="saved-place-library-category.v2";
    public enum Reader { CARD_LIST_V1,CARD_LIST_V2,LIBRARY_UX,MAP_PREVIEW }
    public NeutralPlaceReadContext(UUID epoch,Reader reader,String region){this(epoch,reader,region,"neutral-v1");}
    public NeutralPlaceReadContext(UUID epoch,Reader reader){this(epoch,reader,null);}
    public NeutralPlaceReadContext{
        if (venueFilter != null && (reader != Reader.LIBRARY_UX || !"neutral-v2".equals(placeContract))) {
            throw new IllegalArgumentException("venue filter requires neutral-v2 Archive");
        }
        if(sourceContract.wire()!=null&&(!"neutral-v2".equals(placeContract)||reader==Reader.MAP_PREVIEW))throw new IllegalArgumentException("invalid TikTok reader");if(sharedRevisions!=null)sharedRevisions=java.util.List.copyOf(sharedRevisions);if(!java.util.Set.of("neutral-v1","neutral-v2").contains(placeContract))throw new IllegalArgumentException("invalid reader contract");if(regionCode!=null)com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion.Code.valueOf(regionCode);Objects.requireNonNull(dataEpoch);Objects.requireNonNull(reader);}
}
