package com.pinpop.placeenrichment.domain.mapfirst;

import java.util.*;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.*;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalCompletionTest.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.Source;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.assertj.core.api.Assertions.*;

class NaverPracticalDetailsCompletionTest {
    static void adopt(NaverJointPracticalCompletion state,NaverMinimalModelOutput output,boolean naver){state.minimal(output,stamps(naver?"naver":"web",naver),"서울 예시로 7",naver?"101":null,NaverJointIntroductionTest.profile(naver?Source.NAVER_PUBLIC_HTML:Source.TAVILY_WEB,true,true),NOW,true,naver,(e,n)->{});}
    static NaverMinimalModelOutput reply(List<Fact> facts,NaverPlaceObservation.MenuApplicability type){return new NaverMinimalModelOutput(type,facts,List.of(),List.of(),List.of(),Map.of(),Map.of());}
    @Test void fourthPriceAndIndependentMenuSurviveAndWebParkingCannotRewriteNaver(){
        var state=new NaverJointPracticalCompletion(true);var facts=new ArrayList<Fact>();
        facts.add(new Fact(Field.MENU,FieldStatus.PRESENT,"대표 메뉴",List.of("naver"),new Structure("대표 메뉴",null,null,null)));
        for(int i=0;i<4;i++)facts.add(new Fact(Field.PRICE,FieldStatus.PRESENT,"별도 메뉴"+i+" - 시가",List.of("naver"),new Structure("별도 메뉴"+i,"시가",null,null)));
        adopt(state,reply(facts,NaverPlaceObservation.MenuApplicability.FOOD),true);
        var original=state.finish(NOW,null);assertThat(original.practicalDetails().fields().get(Field.PRICE)).hasSize(4);
        adopt(state,reply(List.of(new Fact(Field.PRICE,FieldStatus.PRESENT,"다른 가격",List.of("web")),
            new Fact(Field.PARKING,FieldStatus.PARTIAL,"조건: 평일 식사 시 1시간 무료",List.of("web"),new Structure(null,null,"조건","평일 식사 시 1시간 무료"))),NaverPlaceObservation.MenuApplicability.FOOD),false);
        var result=state.finish(NOW,null);assertThat(result.practicalDetails().fields().get(Field.PRICE)).isEqualTo(original.practicalDetails().fields().get(Field.PRICE));
        assertThat(result.facts()).extracting(MapFirstSnapshot.Fact::value).doesNotContain("다른 가격").contains("별도 메뉴3 - 시가");
        assertThat(result.practicalDetails().fields().get(Field.PARKING)).singleElement().isInstanceOf(NeutralPracticalDetails.Line.class);
    }
    @Test void nonFoodAdmissionKeepsPriceWithoutMakingUpAMenuAndLegacyStillUsesItsOldPolicy(){
        var reply=reply(List.of(fact(Field.PRICE,"입장료 10,000","naver"),fact(Field.PARKING,"주차 불가","naver")),NaverPlaceObservation.MenuApplicability.NON_FOOD);
        var state=new NaverJointPracticalCompletion(true);adopt(state,reply,true);var result=state.finish(NOW,null);
        assertThat(result.fields().get(Field.MENU).status()).isEqualTo(FieldStatus.NOT_APPLICABLE);
        assertThat(result.facts()).anySatisfy(f->{assertThat(f.field()).isEqualTo(Field.PRICE);assertThat(f.value()).isEqualTo("입장료 10,000");});
        var legacy=new NaverJointPracticalCompletion(false);adopt(legacy,reply,true);assertThat(legacy.finish(NOW,null).fields().get(Field.PRICE).status()).isEqualTo(FieldStatus.NOT_APPLICABLE);
    }
    @Test void aWrongSnapshotBindingHidesOnlyTheOptionalRow(){
        var state=new NaverJointPracticalCompletion(true);adopt(state,reply(List.of(fact(Field.PRICE,"별도 메뉴 - 7.0","naver")),NaverPlaceObservation.MenuApplicability.FOOD),true);
        var graph=state.finish(NOW,null);var valid=graph.fields().get(Field.PRICE).factIds().getFirst();
        var details=new NeutralPracticalDetails(Map.of(Field.PRICE,List.of(new NeutralPracticalDetails.Price(UUID.randomUUID(),"잘못된 참조","시가"),new NeutralPracticalDetails.Price(valid,"별도 메뉴","7.0"))));
        var retained=graph.withPracticalDetails(details);assertThat(retained.practicalDetails().fields().get(Field.PRICE)).hasSize(1);assertThat(retained.facts()).isEqualTo(graph.facts());
    }
}
