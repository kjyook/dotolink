package com.pinpop.placeenrichment.domain.mapfirst;

import java.net.URI;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverJointModelOutput.*;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverJointDescription.Sentence;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.assertj.core.api.Assertions.*;

class NaverJointIntroductionTest {
    static final Instant NOW=Instant.parse("2026-10-22T00:00:00Z");
    static final String VENUE="야외 좌석은 반려동물과 함께 이용할 수 있어요.",REVIEW="평일 방문 후기에는 조용해서 대화하기 좋았다고 적혀 있어요.";
    static EnrichmentSourceProfile profile(Source source,boolean intro,boolean combine){
        var caps=new ArrayList<>(Arrays.asList(Capability.values()));if(!combine)caps.remove(Capability.COMBINE_SOURCES);
        var fields=new ArrayList<>(List.of("name","address","category","menus","prices","parking","businessHours","keywords","photoCandidates"));if(intro)fields.add("introduction");
        return new EnrichmentSourceProfile(source,"test","test","test","fixture","a".repeat(64),NOW.minusSeconds(60),NOW.plusSeconds(3600),NOW.plusSeconds(3600),"delete",
            caps.stream().sorted(Comparator.comparing(Enum::name)).toList(),fields.stream().sorted().toList(),source==Source.NAVER_PUBLIC_HTML?List.of("address","name"):List.of("address","missingFields","name","selectedUrls"),List.of("description","keywords"));
    }
    static Ref ref(String source,String path,String quote){return new Ref(source,path,quote);}
    static Fact fact(String id,Field field,String value,String menu,String evidence,String quote){return new Fact(id,field,FieldStatus.PRESENT,value,menu,List.of(ref("naver-mobile",evidence,quote)));}
    static List<Fact> facts(){return List.of(fact("menu",Field.MENU,"합성 라떼",null,"menus","합성 라떼 6000"),
        fact("price",Field.PRICE,"합성 라떼: 6000","menu","menus","합성 라떼 6000"),fact("hours",Field.BUSINESS_HOURS,"매일 10:00-18:00",null,"hours","매일 10:00-18:00"),
        fact("parking",Field.PARKING,"주차 불가",null,"parking","주차 불가"));}
    static NaverJointEvidence.Value value(String ref,String field,String value){return new NaverJointEvidence.Value(ref,"/detail/"+field,field,"\""+value+"\"",List.of(value));}
    static NaverJointEvidence evidence(){
        var mobile=new NaverJointEvidence.Document("naver-mobile","https://m.place.naver.com","a".repeat(64),NOW,List.of(value("menus","menus","합성 라떼 6000"),
            value("hours","businessHours","매일 10:00-18:00"),value("parking","parking","주차 불가"),value("intro","introduction",VENUE)));
        var search=new NaverJointEvidence.Document("naver-search","https://search.naver.com","b".repeat(64),NOW,List.of(value("review","introduction",REVIEW)));
        return new NaverJointEvidence("123",List.of(mobile,search),NaverPlaceObservation.empty(NaverPlaceObservation.Failure.NOT_FOUND,NOW),NaverPlaceObservation.Failure.NONE,NaverPlaceObservation.Failure.NONE);
    }
    static IntroductionObservation observation(String id,String source,String ref,String value,ObservationKind kind){return new IntroductionObservation(id,kind,ObservationTopic.AMENITY,value,List.of(ref(source,ref,value)));}
    static NaverJointModelOutput reply(List<Fact> facts,List<IntroductionObservation> observations){return new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.FOOD,
        List.of(ref("naver-mobile","menus","합성 라떼 6000")),facts,List.of(),observations);}
    static NaverJointPracticalCompletion ready(){var state=new NaverJointPracticalCompletion();try(var evidence=evidence()){state.naver(reply(facts(),List.of()),evidence,profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);}return state;}
    @Test void actualProjectionQuotesAndConditionsSurviveWithoutBecomingPublicFacts(){
        var state=new NaverJointPracticalCompletion();try(var evidence=evidence()){
            state.naver(reply(facts(),List.of(observation("review","naver-search","review",REVIEW,ObservationKind.REVIEW_OBSERVATION),
                observation("venue","naver-mobile","intro",VENUE,ObservationKind.VENUE_FACT))),evidence,profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);
        }
        assertThat(state.introductionMaterials().stream().map(NaverJointIntroduction.Material::value)).containsExactly(VENUE,REVIEW);
        assertThat(state.finish(NOW,null).status()).isEqualTo(Status.READY);assertThat(state.finish(NOW,null).facts()).hasSize(4);
        assertThat(state.finish(NOW,null).citations()).hasSize(1); // Search quote is not stored until the prose actually uses it.
        var allowed=NaverJointDescription.select(state,Map.of(Source.NAVER_PUBLIC_HTML,profile(Source.NAVER_PUBLIC_HTML,true,true)),NOW);
        var review=allowed.items().values().stream().filter(m->m.kind()==ObservationKind.REVIEW_OBSERVATION).findFirst().orElseThrow();
        var prose=NaverJointDescription.renderWithFields(List.of(new Sentence(REVIEW,List.of(review.id()))),allowed);state.description(prose,allowed);
        assertThat(state.finish(NOW,null).citations()).hasSize(2);assertThat(state.finish(NOW,null).description().text()).isEqualTo(REVIEW);
        assertThat(allowed.practicalExclusions()).contains("합성 라떼","매일 10:00-18:00","주차 불가");
    }
    @Test void forgedPathOrQuoteAndMissingIntroductionGrantCannotDiscardPracticalData(){
        for(boolean grant:List.of(false,true)){
            var state=new NaverJointPracticalCompletion();var bad=new IntroductionObservation("bad",ObservationKind.VENUE_FACT,ObservationTopic.AMENITY,VENUE,List.of(ref("naver-mobile",grant?"invented":"intro",VENUE)));
            try(var evidence=evidence()){state.naver(reply(facts(),List.of(bad)),evidence,profile(Source.NAVER_PUBLIC_HTML,grant,true),NOW,false);}
            assertThat(state.introductionMaterials()).isEmpty();assertThat(state.finish(NOW,null).status()).isEqualTo(Status.READY);
        }
        var state=new NaverJointPracticalCompletion();try(var evidence=evidence()){
            state.naver(reply(facts(),List.of(observation("bad","naver-mobile","intro","없는 근거",ObservationKind.VENUE_FACT))),evidence,profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);
        }
        assertThat(state.introductionMaterials()).isEmpty();assertThat(state.finish(NOW,null).facts()).hasSize(4);
    }
    @Test void introductionOnlyIsNotReadyOrPartialAndSourceOrderDeduplicatesNormalizedCopies(){
        var state=new NaverJointPracticalCompletion();try(var evidence=evidence()){
            state.naver(reply(List.of(),List.of(observation("one","naver-mobile","intro",VENUE,ObservationKind.VENUE_FACT),
                observation("two","naver-mobile","intro",VENUE,ObservationKind.VENUE_FACT))),evidence,profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);
        }
        assertThat(state.introductionMaterials()).hasSize(1);assertThat(state.finish(NOW,null).status()).isEqualTo(Status.FAILED);
    }
    @Test void onlyTargetWebObservationsAreAcceptedAndAddressOmissionIsAllowed(){
        for(var relation:Relation.values()){
            var state=ready();var doc=new MapFirstTypes.SourceDocument("web-0",URI.create("https://blog.example.org/post"),"후기",REVIEW,null,0);
            var output=new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),List.of(),List.of(new SourceDecision("web-0",relation,null,null)),
                List.of(observation("review","web-0","body",REVIEW,ObservationKind.REVIEW_OBSERVATION)));
            state.web(output,Map.of("web-0",doc),Map.of("web-0",new NeutralWebProjection.SourceStamp(RetrievalMethod.TAVILY_EXTRACT,"https://blog.example.org","c".repeat(64),NOW,null)),"서울 성동구 예시로 7",profile(Source.TAVILY_WEB,true,true),NOW,false);
            assertThat(state.introductionMaterials()).hasSize(relation==Relation.TARGET?1:0);assertThat(state.finish(NOW,null).status()).isEqualTo(Status.READY);
        }
    }
    @Test void observationsAreBoundedAcrossStagesAndUnusedOrUnlicensedSourcesAreNotWritten(){
        var holder=new NaverJointIntroduction();var a=new Citation(UUID.randomUUID(),SourceKind.NAVER_PLACE_OBSERVATION,RetrievalMethod.NAVER_DIRECT_HTTP,"https://m.place.naver.com","a".repeat(64),NOW,null);
        var b=new Citation(UUID.randomUUID(),SourceKind.GENERAL_WEB_PAGE,RetrievalMethod.TAVILY_EXTRACT,"https://blog.example.org","b".repeat(64),NOW,null);
        for(int stage=0;stage<2;stage++){
            var observations=new ArrayList<IntroductionObservation>();String source=stage==0?"naver-mobile":"web-0";
            for(int i=0;i<8;i++)observations.add(observation("o"+i,source,"intro","조건을 보존한 장소 특징 "+stage+"/"+i,ObservationKind.VENUE_FACT));
            holder.accept(observations,Map.of(source,stage==0?a:b),profile(stage==0?Source.NAVER_PUBLIC_HTML:Source.TAVILY_WEB,true,true),NOW,proof->"introduction",List.of(source));
        }
        assertThat(holder.materials()).hasSize(12);assertThat(holder.materials().get(8).contributors()).containsExactly(b);
        assertThat(holder.materials().toString()).doesNotContain("조건을 보존", "https://");
        assertThatThrownBy(()->new IntroductionObservation("oversize",ObservationKind.VENUE_FACT,ObservationTopic.AMENITY,"가".repeat(171),List.of(ref("n","intro","원문")))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new IntroductionObservation("quote",ObservationKind.VENUE_FACT,ObservationTopic.AMENITY,"특징",List.of(ref("n","intro","가".repeat(342))))).isInstanceOf(IllegalArgumentException.class);
    }
}
