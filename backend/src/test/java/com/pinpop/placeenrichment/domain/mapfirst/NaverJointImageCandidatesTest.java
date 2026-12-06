package com.pinpop.placeenrichment.domain.mapfirst;

import java.net.URI;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates.Layer;
import static org.assertj.core.api.Assertions.*;

class NaverJointImageCandidatesTest {
    private static final Instant NOW=Instant.parse("2026-10-22T00:00:00Z");
    private static final URI PAGE=URI.create("https://blog.example.org/target");
    private static final TargetProfile TARGET=new TargetProfile(new Target("합성카페", "서울 성동구 예시로 7", null, "CAFE", NOW), null);
    private static Variant variant(String name){return new Variant(URI.create("https://images.example.org/"+name),false,null,null);}
    private static Photo photo(String name,String description,int order){return new Photo(List.of(variant(name)),description,order);}
    private static NaverPlaceObservation observed(boolean mobile,List<Photo> photos,List<ObservedVariantGroup> groups){
        var fields=new EnumMap<Field,Evidence>(Field.class);NaverPlaceObservation.FIELDS.forEach(f->fields.put(f,Evidence.unknown()));
        return new NaverPlaceObservation(mobile?Layout.DETAIL_ONLY:Layout.LIST_ONLY,ParseStatus.VALID,Failure.NONE,List.of(),fields,
            MenuApplicability.UNKNOWN,List.of(),photos,groups,NOW,(mobile?"a":"b").repeat(64),mobile?"https://m.place.naver.com":"https://search.naver.com");
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void descriptionPresenceNeverReordersEitherInputDirection(boolean describedFirst){
        var input=describedFirst?List.of(photo("known.jpg","실내",0),photo("unknown.jpg",null,1))
            :List.of(photo("unknown.jpg",null,0),photo("known.jpg","실내",1));
        try(var mobile=observed(true,input,List.of());var result=NaverDirectImageCandidates.selectJoint(List.of(mobile),List.of(),List.of())){
            assertThat(result.candidates().stream().map(NaverDirectImageCandidates.Candidate::url)).containsExactlyElementsOf(input.stream().map(p->p.variants().getFirst().url()).toList());
            assertThat(result.policyVersion()).isEqualTo("naver-direct-images.v2");
        }
    }
    @Test void mobileUnknownPrecedesSearchKnownThenWebBodyUnknownPrecedesWebArrayKnown(){
        try(var mobile=observed(true,List.of(photo("mobile.jpg",null,0)),List.of());
            var search=observed(false,List.of(photo("search.jpg","실내",0)),List.of());
            var page=NaverDirectImageCandidates.capture(PAGE,Layer.EXTRACT,"![](https://images.example.org/body.jpg)",
                List.of(new ImageInput(List.of(variant("array.jpg")),"실내",false)),TARGET,true);
            var result=NaverDirectImageCandidates.selectJoint(List.of(search,mobile),List.of(new AcceptedPage(PAGE,0)),List.of(page))){
            assertThat(result.candidates().stream().map(c->c.url().getPath())).containsExactly("/mobile.jpg","/search.jpg","/body.jpg","/array.jpg");
            assertThat(result.candidates().getFirst().origin()).isEqualTo("https://m.place.naver.com");
            assertThat(result.candidates().get(1).origin()).isEqualTo("https://search.naver.com");
            assertThat(result.candidates().get(1).pageDigest()).isEqualTo("b".repeat(64));
        }
    }
    @Test void allSourceAliasesAreJoinedBeforeFilteringAndFreezing(){
        var a=variant("denied.jpg");var b=variant("bridge.jpg");var c=variant("alias.jpg");
        try(var mobile=observed(true,List.of(new Photo(List.of(b,c),null,0),photo("normal.jpg",null,1)),List.of());
            var search=observed(false,List.of(),List.of(new ObservedVariantGroup(List.of(a,b),true)));
            var page=NaverDirectImageCandidates.capture(PAGE,Layer.EXTRACT,"",List.of(new ImageInput(List.of(c),"실내",false),
                new ImageInput(List.of(variant("next.jpg")),null,false)),TARGET,true);
            var result=NaverDirectImageCandidates.selectJoint(List.of(mobile,search),List.of(new AcceptedPage(PAGE,0)),List.of(page))){
            assertThat(result.candidates().stream().map(v->v.url().getPath())).containsExactly("/normal.jpg","/next.jpg");
            assertThat(result.metadataExcludedCount()).isEqualTo(1);
        }
    }
    @Test void duplicatesChooseObservedOriginalButDoNotMoveTheFirstCandidate(){
        var small=new Variant(variant("small.jpg").url(),false,320,320);
        var large=new Variant(variant("original.jpg").url(),true,1280,1280);
        try(var mobile=observed(true,List.of(new Photo(List.of(small),null,0),photo("second.jpg",null,1)),List.of());
            var search=observed(false,List.of(new Photo(List.of(small,large),"실내",0)),List.of());
            var result=NaverDirectImageCandidates.selectJoint(List.of(mobile,search),List.of(),List.of())){
            assertThat(result.candidates().stream().map(v->v.url().getPath())).containsExactly("/original.jpg","/second.jpg");
        }
    }
    @Test void filteringPrecedesSingleEightCandidateFreezeAndV1RetainsItsOrdering(){
        var input=new ArrayList<Photo>();input.add(photo("menu-board.jpg",null,0));
        for(int i=0;i<10;i++)input.add(photo("p"+i+".jpg",i==9?"실내":null,i+1));
        try(var mobile=observed(true,input,List.of());var v2=NaverDirectImageCandidates.selectJoint(List.of(mobile),List.of(),List.of());
            var v1=NaverDirectImageCandidates.select(mobile,List.of(),List.of())){
            assertThat(v2.candidates().stream().map(c->c.url().getPath())).containsExactly("/p0.jpg","/p1.jpg","/p2.jpg","/p3.jpg","/p4.jpg","/p5.jpg","/p6.jpg","/p7.jpg");
            assertThat(v1.candidates().getFirst().url().getPath()).isEqualTo("/p9.jpg");
            assertThat(v1.policyVersion()).isEqualTo("naver-direct-images.v1");
        }
    }
}
