package com.pinpop.placeenrichment.domain.mapfirst;

import java.net.URI;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation.*;
import static org.assertj.core.api.Assertions.*;

class NaverImageExclusionsTest {
    static Variant variant(String url){return new Variant(URI.create(url),false,null,null);}
    static NaverPlaceObservation observation(List<Photo> photos,List<ObservedVariantGroup> groups){
        var fields=new EnumMap<MapFirstTypes.Field,Evidence>(MapFirstTypes.Field.class);
        for(var field:NaverPlaceObservation.FIELDS)fields.put(field,Evidence.unknown());
        return new NaverPlaceObservation(Layout.LIST_ONLY,ParseStatus.VALID,Failure.NONE,List.of(),fields,MenuApplicability.FOOD,
            List.of(),photos,groups,Instant.EPOCH,"ab".repeat(32));
    }
    @Test void actualReasonsBelongToGroupsAndDoNotChangeKnownThenUnknownOrder(){
        var sticker=variant("https://storep-phinf.pstatic.net/ogq_fixture/original_1.png");
        var alias=variant("https://images.example.org/alias.jpg");
        var unknown=variant("https://images.example.org/normal-unknown.jpg");
        var known=variant("https://images.example.org/normal-known.jpg");
        try(var observed=observation(List.of(new Photo(List.of(unknown),null,0),new Photo(List.of(sticker,alias),"메뉴판",1),
                new Photo(List.of(alias),"음식",2),new Photo(List.of(known),"실내",3)),List.of());
            var selected=NaverDirectImageCandidates.select(observed,List.of(),List.of())){
            assertThat(selected.candidates().stream().map(c->c.url().toString())).containsExactly(known.url().toString(),unknown.url().toString());
            assertThat(selected.metadataExcludedCount()).isEqualTo(1);
            assertThat(selected.exclusions()).singleElement().satisfies(value->assertThat(value.reasons()).containsExactlyInAnyOrder(ImageExclusionReason.DESCRIPTION,ImageExclusionReason.STICKER_URL));
            assertThat(selected.exclusionCounts()).containsEntry(ImageExclusionReason.DESCRIPTION,1).containsEntry(ImageExclusionReason.STICKER_URL,1);
            assertThat(selected.exclusions().toString()).doesNotContain("https", "메뉴판", "alias.jpg", "ogq_fixture");
            assertThatThrownBy(()->selected.exclusions().clear()).isInstanceOf(UnsupportedOperationException.class);
        }
    }
    @Test void observedMovingMediaCannotBeRevivedThroughANormalAlias(){
        var clip=variant("https://clip-service-phinf.pstatic.net/a.jpg");var alias=variant("https://images.example.org/a.jpg");
        try(var observed=observation(List.of(new Photo(List.of(alias),null,0)),
                List.of(new ObservedVariantGroup(List.of(clip,alias),true,Set.of(ImageExclusionReason.MOVING_MEDIA,ImageExclusionReason.CLIP_URL))));
            var selected=NaverDirectImageCandidates.select(observed,List.of(),List.of())){
            assertThat(selected.candidates()).isEmpty();assertThat(selected.metadataExcludedCount()).isEqualTo(1);
            assertThat(selected.exclusionCounts()).containsEntry(ImageExclusionReason.MOVING_MEDIA,1).containsEntry(ImageExclusionReason.CLIP_URL,1);
        }
    }
    @Test void candidateCapAndDuplicatesAreNotReportedAsBadPhotos(){
        var photos=new ArrayList<Photo>();for(int i=0;i<10;i++)photos.add(new Photo(List.of(variant("https://images.example.org/"+i+".jpg")),"음식",i));
        photos.add(new Photo(List.of(variant("https://images.example.org/0.jpg")),"실내",10));
        try(var observed=observation(photos,List.of());var selected=NaverDirectImageCandidates.select(observed,List.of(),List.of())){
            assertThat(selected.candidates()).hasSize(8);assertThat(selected.metadataExcludedCount()).isZero();assertThat(selected.exclusions()).isEmpty();
            assertThat(selected.candidates().getFirst().url()).hasToString("https://images.example.org/0.jpg");
        }
    }
    @Test void filenameExclusionKeepsItsSpecificReason(){
        try(var observed=observation(List.of(new Photo(List.of(variant("https://images.example.org/menu-board.jpg")),null,0)),List.of());
            var selected=NaverDirectImageCandidates.select(observed,List.of(),List.of())){
            assertThat(selected.metadataExcludedCount()).isEqualTo(1);
            assertThat(selected.exclusionCounts()).containsExactlyEntriesOf(Map.of(ImageExclusionReason.FILENAME,1));
        }
    }
}
