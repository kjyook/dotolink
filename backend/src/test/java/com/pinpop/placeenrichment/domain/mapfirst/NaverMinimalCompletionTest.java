package com.pinpop.placeenrichment.domain.mapfirst;

import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.MapFirstSnapshot;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.Source;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.assertj.core.api.Assertions.*;

class NaverMinimalCompletionTest {
    static final java.time.Instant NOW=NaverJointIntroductionTest.NOW;
    static NaverMinimalModelOutput output(List<Fact> facts,List<SourceDecision> decisions){return new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.UNKNOWN,facts,decisions,List.of(),List.of(),Map.of());}
    static Fact fact(Field field,String value,String source){return new Fact(field,FieldStatus.PRESENT,value,List.of(source));}
    static Map<String,NeutralWebProjection.SourceStamp> stamps(String id,boolean naver){return Map.of(id,new NeutralWebProjection.SourceStamp(naver?RetrievalMethod.NAVER_DIRECT_HTTP:RetrievalMethod.TAVILY_EXTRACT,naver?"https://search.naver.com":"https://blog.naver.com","a".repeat(64),NOW,null));}
    @Test void pricesWithoutExactMenuOrQuoteMetadataArePreservedAndNaverValuesStayLocked(){
        var state=new NaverJointPracticalCompletion();var profile=NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true);
        state.minimal(output(List.of(fact(Field.MENU,"라떼", "naver"),fact(Field.PRICE,"아이스 라떼 (L) 6.0", "naver"),fact(Field.BUSINESS_HOURS,"평일 9시부터 저녁까지","naver")),List.of()),stamps("naver",true),"서울 예시로 7","101",profile,NOW,false,true,(e,n)->{});
        assertThat(state.missing()).containsExactly(Field.PARKING);
        var web=NaverJointIntroductionTest.profile(Source.TAVILY_WEB,true,true);
        state.minimal(output(List.of(fact(Field.PRICE,"다른 가격","web"),fact(Field.PARKING,"건물 뒤 공영주차장 이용","web")),List.of()),stamps("web",false),"서울 예시로 7",null,web,NOW,false,false,(e,n)->{});
        assertThat(state.facts()).extracting(MapFirstSnapshot.Fact::value).contains("아이스 라떼 (L) 6.0","건물 뒤 공영주차장 이용").doesNotContain("다른 가격");
        assertThat(state.fields().get(Field.PARKING).status()).isEqualTo(FieldStatus.PARTIAL);assertThat(state.finish(NOW,null).facts()).hasSize(4);
    }
    @Test void priceOnlyNaverStateSurvivesLaterMenuApplicabilityAndParkingSupplement(){
        for(var status:List.of(FieldStatus.PRESENT,FieldStatus.PARTIAL))for(var applicability:NaverPlaceObservation.MenuApplicability.values()){
            var state=new NaverJointPracticalCompletion();
            var price=new Fact(Field.PRICE,status,"라떼 (L) 6.0",List.of("naver"));
            state.minimal(output(List.of(price),List.of()),stamps("naver",true),"서울 예시로 7","101",
                NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false,true,(e,n)->{});
            var retained=state.fields().get(Field.PRICE);
            var web=new NaverMinimalModelOutput(applicability,List.of(fact(Field.PARKING,"인근 공영주차장 이용","web")),List.of(),List.of(),List.of(),Map.of());
            state.minimal(web,stamps("web",false),"서울 예시로 7",null,NaverJointIntroductionTest.profile(Source.TAVILY_WEB,true,true),NOW,false,false,(e,n)->{});
            assertThat(state.fields().get(Field.PRICE)).isEqualTo(retained);
            assertThat(state.missing()).doesNotContain(Field.PRICE);
            assertThat(state.finish(NOW,null).facts()).extracting(MapFirstSnapshot.Fact::value).containsExactly("라떼 (L) 6.0","인근 공영주차장 이용");
        }
    }
    @Test void onlyAnExplicitDifferentSourceIsRejectedWhileUnknownMetadataRetainsPartialInformation(){
        var state=new NaverJointPracticalCompletion();var stamps=new LinkedHashMap<>(stamps("wrong",false));stamps.putAll(stamps("useful",false));
        var reply=output(List.of(fact(Field.PARKING,"다른 매장 주차","wrong"),fact(Field.BUSINESS_HOURS,"매일 10:00-18:00","useful")),List.of(new SourceDecision("wrong",NaverJointModelOutput.Relation.UNRELATED,null,null)));
        state.minimal(reply,stamps,"서울 예시로 7",null,NaverJointIntroductionTest.profile(Source.TAVILY_WEB,true,true),NOW,false,false,(e,n)->{});
        assertThat(state.finish(NOW,null).facts()).extracting(MapFirstSnapshot.Fact::value).containsExactly("매일 10:00-18:00");
        assertThat(state.fields().get(Field.BUSINESS_HOURS).status()).isEqualTo(FieldStatus.PARTIAL);
    }
    @Test void sourceExclusionPrecedesMenuObservationCapsAndDedup(){
        var rows=new ArrayList<Fact>();for(int i=0;i<3;i++)rows.add(fact(Field.MENU,"메뉴"+i,"wrong"));
        for(int i=0;i<4;i++)rows.add(fact(Field.MENU,"메뉴"+i,"useful"));
        var observations=new ArrayList<Observation>();for(int i=0;i<12;i++)observations.add(new Observation(NaverJointModelOutput.ObservationKind.VENUE_FACT,NaverJointModelOutput.ObservationTopic.SEATING,"다른 매장 자리"+i,List.of("wrong")));
        observations.add(new Observation(NaverJointModelOutput.ObservationKind.VENUE_FACT,NaverJointModelOutput.ObservationTopic.SEATING,"야외 좌석이 있어요",List.of("useful")));
        var stamps=new LinkedHashMap<>(stamps("wrong",true));stamps.putAll(stamps("useful",true));
        var reply=new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.FOOD,rows,List.of(new SourceDecision("wrong",NaverJointModelOutput.Relation.UNRELATED,null,null)),observations,List.of(),Map.of());
        var state=new NaverJointPracticalCompletion();state.minimal(reply,stamps,"서울 예시로 7","101",NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false,true,(e,n)->{});
        assertThat(state.facts()).extracting(MapFirstSnapshot.Fact::value).containsExactly("메뉴0","메뉴1","메뉴2");
        assertThat(state.introductionMaterials()).extracting(NaverJointIntroduction.Material::value).containsExactly("야외 좌석이 있어요");
    }
    @Test void optionalDescriptionDropsOnlyInvalidSentencesAndNormalizesNfd(){
        UUID ref=UUID.randomUUID(),citation=UUID.randomUUID();
        var stamp=new Citation(citation,SourceKind.NAVER_PLACE_OBSERVATION,RetrievalMethod.NAVER_DIRECT_HTTP,"https://m.place.naver.com","a".repeat(64),NOW,null);
        var item=new NaverJointIntroduction.Material(ref,NaverJointModelOutput.ObservationKind.VENUE_FACT,NaverJointModelOutput.ObservationTopic.SEATING,"야외석",List.of(stamp),Map.of(Source.NAVER_PUBLIC_HTML,Set.of("introduction")));
        var allowed=new NaverJointDescription.Allowed(Map.of(ref,item),item.fields(),List.of("매일 10시"));var rows=new ArrayList<NaverJointDescription.Sentence>();
        rows.add(new NaverJointDescription.Sentence("매일 10시",List.of(ref)));rows.add(new NaverJointDescription.Sentence("URL https://invalid.test",List.of(ref)));
        for(int i=0;i<6;i++)rows.add(new NaverJointDescription.Sentence(java.text.Normalizer.normalize("야외 좌석 특징 "+i+"예요.",java.text.Normalizer.Form.NFD),List.of(ref,ref,UUID.randomUUID())));
        var result=NaverMinimalDescription.render(rows,allowed);assertThat(result.description().text()).contains("특징 0","특징 4").doesNotContain("특징 5","https://","매일 10시");
        assertThat(result.description().citationIds()).containsExactly(citation);assertThat(result.fields()).containsExactlyEntriesOf(item.fields());
    }
    @Test void parkingOrAmenityWithFooterRemainsEligibleButALoginOnlyPageDoesNot(){
        assertThat(NaverMinimalSourceSelection.candidate("합성 카페","건물 뒤편의 공영주차장을 이용하세요. 로그인 이용약관 cookies")).isTrue();
        assertThat(NaverMinimalSourceSelection.candidate("로그인","로그인 해주세요. 이용약관 cookies")).isFalse();
        assertThat(NaverMinimalSourceSelection.candidate("로그인","로그인이 필요합니다.")).isFalse();
        assertThat(NaverMinimalSourceSelection.candidate("Login","Please sign in to continue.")).isFalse();
    }
    @Test void gateOnlyReferenceAndNavigationCannotReviveAnAccessPage(){
        for(String body:List.of("Access Denied\nReference #18.abc123", "<h1>Access Denied</h1><p>Reference #18</p>",
                "Forbidden\nRequest ID: abc", "<html><head><title>Place</title></head><body><h1>Access Denied</h1><p>Reference #18.abc123</p></body></html>", "로그인이 필요합니다.\n아이디/비밀번호 찾기 회원가입 홈으로", "Please sign in to continue. Forgot your password?"))
            assertThat(NaverMinimalSourceSelection.candidate("접근 안내",body)).as(body).isFalse();
        assertThat(NaverMinimalSourceSelection.candidate("Access Denied","Reference #18.abc123")).isFalse();
        assertThat(NaverMinimalSourceSelection.candidate("Forbidden","Request ID: abc")).isFalse();
        assertThat(NaverMinimalSourceSelection.candidate("Access Denied","건물 뒤 공영주차장 이용\nReference #18.abc123")).isTrue();
        for(String body:List.of("건물 뒤 공영주차장을 이용하세요.\n로그인 아이디/비밀번호 찾기 회원가입 홈으로", "야외석 이용 가능\nPlease sign in to continue. Forgot your password?", "월요일 휴무\nAccess Denied\nReference #18"))
            assertThat(NaverMinimalSourceSelection.candidate("장소 후기",body)).as(body).isTrue();
    }

}
