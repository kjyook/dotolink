package com.pinpop.placeenrichment.infrastructure.naver;

import java.net.URI;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Target;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import static org.assertj.core.api.Assertions.*;

/** Reduced static APOLLO envelope, synthetic values; not a live-provider quality claim. */
class NaverJointPhotoDecoderTest {
    private static final Instant NOW=Instant.parse("2026-10-22T00:00:00Z");
    private static final TargetProfile TARGET=new TargetProfile(new Target("합성카페", "서울 성동구 예시로 7",null,"CAFE",NOW),null);
    private static Map<String,Object> photo(String name,String caption){
        return caption==null?Map.of("url","https://images.example.org/"+name):Map.of("url","https://images.example.org/"+name,"description",caption);
    }
    private static String html(Map<String,Object> arrays){
        var base=new LinkedHashMap<String,Object>(Map.of("id","123","name","합성 카페 본점","roadAddress","서울특별시 성동구 예시로 7 2층","imageUrl","https://images.example.org/fallback.jpg"));
        var detail=new LinkedHashMap<String,Object>(arrays);detail.put("base",base);
        String json=JsonMapper.builder().build().writeValueAsString(Map.of("ROOT_QUERY",Map.of("placeDetail({\"input\":{\"id\":\"123\"}})",detail)));
        return "<script>var naver = typeof naver === 'object' ? naver : {};naver.place = naver.place || {};window.__APOLLO_STATE__="+json+";</script>";
    }
    private static NaverJointPlaceDecoder.Capture decode(Map<String,Object> arrays){
        return NaverJointPlaceDecoder.read(html(arrays),TARGET,true,"123",Set.of("name","address","photoCandidates"),NOW,URI.create("https://m.place.naver.com/restaurant/123/home"));
    }
    @Test void allThreeArraysContributeInOrderWithoutDescriptionPromotionOrImageUrl(){
        try(var capture=decode(Map.of("topPhotos",List.of(photo("top.jpg",null)),"photos",List.of(photo("photo.jpg","실내")),"images",List.of(photo("image.jpg",null))));
            var selected=NaverDirectImageCandidates.selectJoint(List.of(capture.photos()),List.of(),List.of())){
            assertThat(selected.candidates().stream().map(c->c.url().getPath())).containsExactly("/top.jpg","/photo.jpg","/image.jpg");
            assertThat(capture.photos().photos().stream().map(NaverPlaceObservation.Photo::order)).containsExactly(0,1,2);
        }
    }
    @Test void emptyOrExcludedArraysPermitPrimaryFallbackButAValidUnknownPhotoDoesNot(){
        for(var arrays:List.of(Map.<String,Object>of(),Map.<String,Object>of("topPhotos",List.of(photo("board.jpg","메뉴판"))))){
            try(var capture=decode(arrays);var selected=NaverDirectImageCandidates.selectJoint(List.of(capture.photos()),List.of(),List.of())){
                assertThat(selected.candidates().stream().map(c->c.url().getPath())).containsExactly("/fallback.jpg");
            }
        }
        try(var capture=decode(Map.of("topPhotos",List.of(photo("unknown.jpg",null))));
            var selected=NaverDirectImageCandidates.selectJoint(List.of(capture.photos()),List.of(),List.of())){
            assertThat(selected.candidates().stream().map(c->c.url().getPath())).containsExactly("/unknown.jpg");
        }
    }
    @Test void lowerListNegativeAliasExcludesAnEarlierPositiveAndStillReplenishes(){
        var clip=Map.of("url","https://images.example.org/top.jpg","originalUrl","https://clip-service-phinf.pstatic.net/clip.jpg");
        try(var capture=decode(Map.of("topPhotos",List.of(photo("top.jpg",null)),"photos",List.of(clip,photo("normal.jpg",null)),"images",List.of(photo("last.jpg",null))));
            var selected=NaverDirectImageCandidates.selectJoint(List.of(capture.photos()),List.of(),List.of())){
            assertThat(selected.candidates().stream().map(c->c.url().getPath())).containsExactly("/normal.jpg","/last.jpg");
        }
    }
}
