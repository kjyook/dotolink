package com.pinpop.placeenrichment.domain.mapfirst;

import java.util.*;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.PhotoList;
import static org.assertj.core.api.Assertions.*;

class NaverMinimalPhotosTest {
    @Test void literalEscapesAndListOrderRecoverOnlyObservedPhotosWithoutDescriptionPromotion(){
        var now=NaverJointIntroductionTest.NOW;
        var raw=new NaverJointEvidence.RawDocument("naver-mobile","https://m.place.naver.com","a".repeat(64),now,
            "<script>var x={topPhotos:[{url:'https:\\/\\/images.example.org\\/first.jpg?x=1&amp;y=2'}, {url:'https://images.example.org/second.jpg'}], imageUrl:'https://images.example.org/fallback.jpg'};</script>");
        try(var evidence=new NaverJointEvidence(null,List.of(),List.of(NaverPlaceObservation.empty(NaverPlaceObservation.Failure.NOT_FOUND,now)),NaverPlaceObservation.Failure.NONE,NaverPlaceObservation.Failure.NONE,List.of(raw),Map.of())){
            var output=new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),List.of(),List.of(),List.of(
                new NaverMinimalModelOutput.Photo("naver-mobile",PhotoList.IMAGE_URL,0,"https://images.example.org/fallback.jpg",null),
                new NaverMinimalModelOutput.Photo("naver-mobile",PhotoList.TOP_PHOTOS,1,"https://images.example.org/second.jpg","설명 있는 사진"),
                new NaverMinimalModelOutput.Photo("naver-mobile",PhotoList.TOP_PHOTOS,0,"https://images.example.org/first.jpg?x=1&y=2",null),
                new NaverMinimalModelOutput.Photo("naver-mobile",PhotoList.TOP_PHOTOS,2,"https://images.example.org/invented.jpg",null)),Map.of());
            var errors=new ArrayList<NaverMinimalModelOutput.Event>();var recovered=NaverMinimalPhotos.recover(evidence,output,"서울 예시로 7",(event,count)->errors.add(event));
            try(var selected=NaverDirectImageCandidates.selectJoint(recovered,List.of(),List.of())){
                assertThat(selected.candidates()).extracting(c->c.url().getPath()).containsExactly("/first.jpg","/second.jpg");
                assertThat(errors).extracting(NaverMinimalModelOutput.Event::reason).containsExactly(NaverMinimalModelOutput.Reason.PHOTO_NOT_OBSERVED);
            }finally{recovered.forEach(NaverPlaceObservation::close);}
        }assertThat(raw.html()).isNull();
    }
    @Test void invalidOrExcludedArrayCandidatesPermitAnObservedImageUrlFallback(){
        var now=NaverJointIntroductionTest.NOW;var raw=new NaverJointEvidence.RawDocument("naver-search","https://search.naver.com","a".repeat(64),now,
            "<img src='https://images.example.org/sticker.png'><img src='https://images.example.org/place.jpg'>");
        try(var evidence=new NaverJointEvidence(null,List.of(),List.of(NaverPlaceObservation.empty(NaverPlaceObservation.Failure.NOT_FOUND,now)),NaverPlaceObservation.Failure.NONE,NaverPlaceObservation.Failure.NONE,List.of(raw),Map.of())){
            var output=new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),List.of(),List.of(),List.of(
                new NaverMinimalModelOutput.Photo("naver-search",PhotoList.TOP_PHOTOS,0,"https://images.example.org/sticker.png","메뉴판"),
                new NaverMinimalModelOutput.Photo("naver-search",PhotoList.IMAGE_URL,0,"https://images.example.org/place.jpg",null)),Map.of());
            var recovered=NaverMinimalPhotos.recover(evidence,output,"서울 예시로 7",(e,n)->{});
            try(var selected=NaverDirectImageCandidates.selectJoint(recovered,List.of(),List.of())){assertThat(selected.candidates()).extracting(c->c.url().getPath()).containsExactly("/place.jpg");}
            finally{recovered.forEach(NaverPlaceObservation::close);}
        }
    }
    static NaverPlaceObservation projected(String origin,String file){
        var fields=new EnumMap<MapFirstTypes.Field,NaverPlaceObservation.Evidence>(MapFirstTypes.Field.class);NaverPlaceObservation.FIELDS.forEach(f->fields.put(f,NaverPlaceObservation.Evidence.unknown()));
        return new NaverPlaceObservation(NaverPlaceObservation.Layout.DETAIL_ONLY,NaverPlaceObservation.ParseStatus.VALID,NaverPlaceObservation.Failure.NONE,List.of(),fields,NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),
            List.of(new NaverPlaceObservation.Photo(List.of(new NaverPlaceObservation.Variant(java.net.URI.create("https://images.example.org/"+file),false,null,null)),null,0)),List.of(),NaverJointIntroductionTest.NOW,"a".repeat(64),origin);
    }
    @Test void explicitSourceExclusionAlsoAppliesToProjectedOnlyPhotosAndCanRemoveAll(){
        for(boolean all:List.of(false,true)){
            var decisions=new ArrayList<NaverMinimalModelOutput.SourceDecision>();decisions.add(new NaverMinimalModelOutput.SourceDecision("naver-mobile",NaverJointModelOutput.Relation.UNRELATED,null,null));
            if(all)decisions.add(new NaverMinimalModelOutput.SourceDecision("naver-search",NaverJointModelOutput.Relation.SAME_BRAND_OTHER_BRANCH,null,null));
            try(var evidence=new NaverJointEvidence("101",List.of(new NaverJointEvidence.Document("naver-search","https://search.naver.com","a".repeat(64),NaverJointIntroductionTest.NOW,List.of())),List.of(projected("https://m.place.naver.com","mobile.jpg"),projected("https://search.naver.com","search.jpg")),NaverPlaceObservation.Failure.NONE,NaverPlaceObservation.Failure.NONE)){
                var output=new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),decisions,List.of(),List.of(),Map.of());
                var recovered=NaverMinimalPhotos.recover(evidence,output,"서울 예시로 7",(e,n)->{});
                try(var selected=NaverDirectImageCandidates.selectJoint(recovered,List.of(),List.of())){assertThat(selected.candidates()).extracting(c->c.url().getPath()).containsExactlyElementsOf(all?List.of():List.of("/search.jpg"));}
            }
        }
    }
    @Test void aUrlInsideAnotherUrlIsNotObservedAndProjectedArrayPrecedesRawFallback(){
        var raw=new NaverJointEvidence.RawDocument("naver-search","https://search.naver.com","a".repeat(64),NaverJointIntroductionTest.NOW,
            "<img src='https://proxy.example/?src=https://images.example.org/suffix.jpg'><img src='https://images.example.org/fallback.jpg'>");
        try(var evidence=new NaverJointEvidence(null,List.of(),List.of(projected("https://search.naver.com","original.jpg")),NaverPlaceObservation.Failure.NONE,NaverPlaceObservation.Failure.NONE,List.of(raw),Map.of())){
            var output=new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),List.of(),List.of(),List.of(
                new NaverMinimalModelOutput.Photo("naver-search",PhotoList.PHOTOS,0,"https://images.example.org/suffix.jpg",null),
                new NaverMinimalModelOutput.Photo("naver-search",PhotoList.IMAGE_URL,0,"https://images.example.org/fallback.jpg",null)),Map.of());
            var recovered=NaverMinimalPhotos.recover(evidence,output,"서울 예시로 7",(e,n)->{});
            try(var selected=NaverDirectImageCandidates.selectJoint(recovered,List.of(),List.of())){assertThat(selected.candidates()).extracting(c->c.url().getPath()).containsExactly("/original.jpg");}
            finally{recovered.forEach(NaverPlaceObservation::close);}
        }
    }

    @Test void sourceListsOverrideReversedModelMetadataAndEarlierUnrelatedUrlMentions(){
        var raw=new NaverJointEvidence.RawDocument("naver-mobile","https://m.place.naver.com","a".repeat(64),NaverJointIntroductionTest.NOW,
            "<p>https://images.example.org/second.jpg</p><script>var caption=\"topPhotos:[fake]\";var data={images:['https://images.example.org/image.jpg'],photos:['https://images.example.org/photo.jpg'],topPhotos:[{url:'https://images.example.org/first.jpg'},{url:'https://images.example.org/second.jpg'}],imageUrl:'https://images.example.org/fallback.jpg'};</script>");
        try(var evidence=new NaverJointEvidence(null,List.of(),List.of(projected("https://m.place.naver.com","second.jpg")),NaverPlaceObservation.Failure.NONE,NaverPlaceObservation.Failure.NONE,List.of(raw),Map.of())){
            var photos=List.of(new NaverMinimalModelOutput.Photo("naver-mobile",PhotoList.TOP_PHOTOS,0,"https://images.example.org/image.jpg",null),
                new NaverMinimalModelOutput.Photo("naver-mobile",PhotoList.IMAGE_URL,100,"https://images.example.org/first.jpg",null),
                new NaverMinimalModelOutput.Photo("naver-mobile",PhotoList.TOP_PHOTOS,0,"https://images.example.org/second.jpg","설명 있음"),
                new NaverMinimalModelOutput.Photo("naver-mobile",PhotoList.TOP_PHOTOS,0,"https://images.example.org/fallback.jpg",null),
                new NaverMinimalModelOutput.Photo("naver-mobile",PhotoList.IMAGES,200,"https://images.example.org/photo.jpg",null));
            var output=new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),List.of(),List.of(),photos,Map.of());
            var recovered=NaverMinimalPhotos.recover(evidence,output,"서울 예시로 7",(e,n)->{});
            assertThat(recovered.getFirst().photos()).extracting(p->p.variants().getFirst().url().getPath()).containsExactly("/first.jpg","/second.jpg","/second.jpg","/photo.jpg","/image.jpg");
            try(var selected=NaverDirectImageCandidates.selectJoint(recovered,List.of(),List.of())){
                assertThat(selected.candidates()).extracting(p->p.url().getPath()).containsExactly("/first.jpg","/second.jpg","/photo.jpg","/image.jpg");
            }finally{recovered.forEach(NaverPlaceObservation::close);}
        }
    }
    @Test void projectedImageUrlRemainsFallbackAndDynamicOrUnboundCandidatesDoNotChangeOtherPhotos(){
        var raw=new NaverJointEvidence.RawDocument("naver-mobile","https://m.place.naver.com","a".repeat(64),NaverJointIntroductionTest.NOW,
            "<script>var data={photos:['https://images.example.org/first.jpg'],images:['https://images.example.org/dynamic.jpg'].reverse(),imageUrl:'https://images.example.org/fallback.jpg',caption:'https://images.example.org/not-a-photo.jpg'};</script>");
        try(var evidence=new NaverJointEvidence(null,List.of(),List.of(projected("https://m.place.naver.com","fallback.jpg")),NaverPlaceObservation.Failure.NONE,NaverPlaceObservation.Failure.NONE,List.of(raw),Map.of())){
            var photos=List.of(new NaverMinimalModelOutput.Photo("naver-mobile",PhotoList.TOP_PHOTOS,0,"https://images.example.org/dynamic.jpg",null),
                new NaverMinimalModelOutput.Photo("naver-mobile",PhotoList.TOP_PHOTOS,0,"https://images.example.org/not-a-photo.jpg",null),
                new NaverMinimalModelOutput.Photo("naver-mobile",PhotoList.IMAGE_URL,100,"https://images.example.org/first.jpg",null));
            var output=new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),List.of(),List.of(),photos,Map.of());
            var recovered=NaverMinimalPhotos.recover(evidence,output,"서울 예시로 7",(e,n)->{});
            try(var selected=NaverDirectImageCandidates.selectJoint(recovered,List.of(),List.of())){
                assertThat(selected.candidates()).extracting(p->p.url().getPath()).containsExactly("/first.jpg");
            }finally{recovered.forEach(NaverPlaceObservation::close);}
        }
    }

    @Test void examplesInsideTemplateRegexAndEntityQuotedStringsCannotReorderTheActualList(){
        String first="https://images.example.org/first.jpg",second="https://images.example.org/second.jpg";
        String example="{topPhotos:['"+second+"','"+first+"'],x:0}";
        for(String statement:List.of("var example=`"+example+"`;",
                "var example=/"+example.replace("/","\\/")+"/;",
                "var example=\"&quot;,topPhotos:['"+second+"','"+first+"'],x:&quot;\";",
                "var example=`${`nested `}"+example+"`;",
                "if(ready) /"+example.replace("/","\\/")+"/.test(value);",
                "if(ready) {} /"+example.replace("/","\\/")+"/.test(value);",
                "var ratio=(left)/right;")){
            var raw=new NaverJointEvidence.RawDocument("naver-mobile","https://m.place.naver.com","a".repeat(64),NaverJointIntroductionTest.NOW,
                "<script>"+statement+"var data={topPhotos:['"+first+"','"+second+"']};</script>");
            try(var evidence=new NaverJointEvidence(null,List.of(),List.of(NaverPlaceObservation.empty(NaverPlaceObservation.Failure.NOT_FOUND,NaverJointIntroductionTest.NOW)),NaverPlaceObservation.Failure.NONE,NaverPlaceObservation.Failure.NONE,List.of(raw),Map.of())){
                var photos=List.of(new NaverMinimalModelOutput.Photo("naver-mobile",PhotoList.PHOTOS,100,first,null),
                    new NaverMinimalModelOutput.Photo("naver-mobile",PhotoList.TOP_PHOTOS,0,second,null));
                var output=new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),List.of(),List.of(),photos,Map.of());
                var recovered=NaverMinimalPhotos.recover(evidence,output,"서울 예시로 7",(e,n)->{});
                try(var selected=NaverDirectImageCandidates.selectJoint(recovered,List.of(),List.of())){
                    assertThat(selected.candidates()).as(statement).extracting(p->p.url().getPath()).containsExactly("/first.jpg","/second.jpg");
                }finally{recovered.forEach(NaverPlaceObservation::close);}
            }
        }
    }

}
