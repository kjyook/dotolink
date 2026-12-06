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

class NaverReviewSummaryCompletionTest {
    static NaverMinimalModelOutput reply(List<Fact> facts,Map<Field,String> summaries){return new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.FOOD,facts,List.of(),List.of(),List.of(),Map.of(),summaries);}
    static void adopt(NaverJointPracticalCompletion state,NaverMinimalModelOutput output,boolean naver){state.minimal(output,stamps(naver?"naver":"web",naver),"서울 예시로 7",naver?"101":null,NaverJointIntroductionTest.profile(naver?Source.NAVER_PUBLIC_HTML:Source.TAVILY_WEB,true,true),NOW,true,naver,(e,n)->{});}
    @Test void summaryBindsTheEntireAdoptedFieldAndWebCannotOverwriteNaver(){
        var state=new NaverJointPracticalCompletion(true);
        adopt(state,reply(List.of(fact(Field.BUSINESS_HOURS,"평일 10–20시","naver"),fact(Field.BUSINESS_HOURS,"주말 11–18시","naver"),fact(Field.FEATURE_REVIEW,"조용한 평일","naver")),Map.of(Field.BUSINESS_HOURS,"평일 10–20시 · 주말 11–18시")),true);
        var first=state.finish(NOW,null);assertThat(first.fieldSummaries().get(Field.BUSINESS_HOURS).factIds()).hasSize(2).containsExactlyElementsOf(first.fields().get(Field.BUSINESS_HOURS).factIds());
        adopt(state,reply(List.of(fact(Field.BUSINESS_HOURS,"매일 24시간","web"),fact(Field.PARKING,"구매 시 1시간 무료 · 이후 유료","web"),fact(Field.FEATURE_REVIEW,"야외좌석","web")),Map.of(Field.BUSINESS_HOURS,"24시간",Field.PARKING,"1시간 무료 · 이후 유료")),false);
        var finalResult=state.finish(NOW,null);
        assertThat(finalResult.fieldSummaries().get(Field.BUSINESS_HOURS)).isEqualTo(first.fieldSummaries().get(Field.BUSINESS_HOURS));
        assertThat(finalResult.fieldSummaries().get(Field.PARKING).text()).isEqualTo("1시간 무료 · 이후 유료");
        assertThat(finalResult.keywords()).extracting(MapFirstSnapshot.Keyword::text).containsExactly("조용한 평일","야외좌석");
    }
    @Test void practicalFactsPrecedeOptionalKeywordsAndSummaryBindsActualCappedFacts(){
        var rows=new ArrayList<Fact>();for(int i=0;i<16;i++)rows.add(fact(Field.FEATURE_REVIEW,"특징"+i,"naver"));
        for(int i=0;i<48;i++)rows.add(fact(Field.PRICE,"옵션 "+i+" 가격 "+(i+1),"naver"));
        var state=new NaverJointPracticalCompletion(true);adopt(state,reply(rows,Map.of(Field.PRICE,"다양한 옵션 가격")),true);
        var result=state.finish(NOW,null);assertThat(result.facts()).hasSize(48);assertThat(result.keywords()).isEmpty();
        assertThat(result.fieldSummaries().get(Field.PRICE).factIds()).hasSize(48);
        var capped=new NaverJointPracticalCompletion(true);var menus=new ArrayList<Fact>();for(int i=0;i<4;i++)menus.add(fact(Field.MENU,"메뉴 "+i,"naver"));
        adopt(capped,reply(menus,Map.of(Field.MENU,"메뉴 네 개")),true);
        assertThat(capped.finish(NOW,null).facts()).hasSize(3);assertThat(capped.finish(NOW,null).fieldSummaries().get(Field.MENU).factIds()).containsExactlyElementsOf(capped.finish(NOW,null).fields().get(Field.MENU).factIds());
    }
    @Test void finalKeywordCountsAndExactDuplicatesNeverDiscardNormalDetails(){
        for(int count:List.of(0,1,3,4,16,20)){
            var rows=new ArrayList<Fact>();rows.add(fact(Field.PRICE,"라떼 6.0","naver"));
            for(int i=0;i<count;i++){rows.add(fact(Field.FEATURE_REVIEW,"특징"+i,"naver"));rows.add(fact(Field.FEATURE_REVIEW,"특징"+i,"naver"));}
            var state=new NaverJointPracticalCompletion(true);adopt(state,reply(rows,Map.of()),true);
            var result=state.finish(NOW,null);assertThat(result.facts()).hasSize(1);assertThat(result.keywords()).hasSize(Math.min(count,16));
            if(count>=16)assertThat(result.keywords().get(15).text()).isEqualTo("특징15");
        }
    }
    @Test void absentSummariesAndMismatchedSidecarIdsLeaveTheGraphUsable(){
        var state=new NaverJointPracticalCompletion(true);adopt(state,reply(List.of(fact(Field.PARKING,"주차 불가","naver")),Map.of()),true);
        var graph=state.finish(NOW,null);var bad=new NeutralFieldSummary("주차 가능",List.of(UUID.randomUUID()));
        var retained=graph.withFieldSummaries(Map.of(Field.PARKING,bad));assertThat(retained.fieldSummaries()).isEmpty();assertThat(retained.facts()).isEqualTo(graph.facts());
    }
    @Test void keywordAdoptionExplainsSourceRightsDuplicatesAndCapacityWithoutChangingResults(){
        var counts=new LinkedHashMap<Event,Integer>();java.util.function.BiConsumer<Event,Integer> record=(event,count)->counts.merge(event,count,Integer::sum);
        var state=new NaverJointPracticalCompletion(true);
        var row=fact(Field.FEATURE_REVIEW,"조용한 평일","naver");
        state.minimal(reply(List.of(row,row,fact(Field.PARKING,"주차 불가","naver")),Map.of()),stamps("naver",true),"서울 예시로 7","101",NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,true,true,record);
        assertThat(state.finish(NOW,null).keywords()).hasSize(1);
        assertThat(counts).containsEntry(new Event(Stage.ROW,NaverMinimalModelOutput.Reason.KEYWORD_ADOPTED_COUNT,Field.FEATURE_REVIEW),1)
            .containsEntry(new Event(Stage.ROW,NaverMinimalModelOutput.Reason.KEYWORD_DUPLICATE,Field.FEATURE_REVIEW),1);
        var denied=new NaverJointPracticalCompletion(true);
        denied.minimal(reply(List.of(row),Map.of()),stamps("naver",true),"서울 예시로 7","101",null,NOW,true,true,record);
        assertThat(counts).containsEntry(new Event(Stage.ROW,NaverMinimalModelOutput.Reason.KEYWORD_RIGHTS_DENIED,Field.FEATURE_REVIEW),1);
        var blocked=new NaverJointPracticalCompletion(true);
        var unrelated=new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(row),List.of(new SourceDecision("naver",NaverJointModelOutput.Relation.UNRELATED,null,null)),List.of(),List.of(),Map.of());
        blocked.minimal(unrelated,stamps("naver",true),"서울 예시로 7","101",NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,true,true,record);
        assertThat(counts).containsEntry(new Event(Stage.ROW,NaverMinimalModelOutput.Reason.KEYWORD_SOURCE_REJECTED,Field.FEATURE_REVIEW),1);
        var full=new NaverJointPracticalCompletion(true);var rows=new ArrayList<Fact>();
        for(int i=0;i<47;i++)rows.add(fact(Field.PRICE,"옵션 "+i,"naver"));rows.add(row);adopt(full,reply(rows,Map.of()),true);
        full.minimal(reply(List.of(fact(Field.PARKING,"주차 불가","web")),Map.of()),stamps("web",false),"서울 예시로 7",null,NaverJointIntroductionTest.profile(Source.TAVILY_WEB,true,true),NOW,true,false,record);
        assertThat(full.finish(NOW,null).facts()).hasSize(48);assertThat(full.finish(NOW,null).keywords()).isEmpty();
        assertThat(counts).containsEntry(new Event(Stage.ROW,NaverMinimalModelOutput.Reason.KEYWORD_DISPLACED,Field.FEATURE_REVIEW),1);
    }

    @Test void duplicatesAndCapsPreserveSummaryButExplicitReferencesStillNeedAnAdoptedFactOfThatField(){
        var duplicate=fact(Field.PRICE,"라떼 6.0","naver");
        var state=new NaverJointPracticalCompletion(true);
        adopt(state,reply(List.of(duplicate,duplicate,fact(Field.PRICE,"시가","missing")),Map.of(Field.PRICE,"라떼 가격 안내")),true);
        var saved=state.finish(NOW,null);
        assertThat(saved.facts()).hasSize(1);
        assertThat(saved.fieldSummaries().get(Field.PRICE).factIds()).containsExactly(saved.facts().getFirst().id());
        for(String explicit:List.of("missing","other")){
            var current=new NaverJointPracticalCompletion(true);var counts=new LinkedHashMap<Event,Integer>();
            var output=new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.FOOD,
                List.of(duplicate,fact(Field.PARKING,"주차 안내","other")),List.of(),List.of(),List.of(),Map.of(),
                Map.of(Field.PRICE,"가격 안내",Field.PARKING,"주차 안내"),Map.of(Field.PRICE,List.of(explicit)));
            var sources=new LinkedHashMap<>(stamps("naver",true));sources.putAll(stamps("other",true));
            current.minimal(output,sources,"서울 예시로 7","101",NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,true,true,(e,n)->counts.merge(e,n,Integer::sum));
            assertThat(current.finish(NOW,null).facts()).hasSize(2);
            assertThat(current.finish(NOW,null).fieldSummaries()).containsOnlyKeys(Field.PARKING);
            assertThat(counts).containsEntry(new Event(Stage.ROW,NaverMinimalModelOutput.Reason.SUMMARY_SOURCE_REJECTED,Field.PRICE),1);
        }
    }
    @Test void sourceOrRightsRejectionCannotProduceAnOrphanSummary(){
        for(boolean blocked:List.of(true,false)){
            var state=new NaverJointPracticalCompletion(true);var counts=new LinkedHashMap<Event,Integer>();
            var output=new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.FOOD,List.of(fact(Field.PRICE,"라떼 6.0","naver")),
                blocked?List.of(new SourceDecision("naver",NaverJointModelOutput.Relation.UNRELATED,null,null)):List.of(),List.of(),List.of(),Map.of(),Map.of(Field.PRICE,"라떼 가격"));
            state.minimal(output,stamps("naver",true),"서울 예시로 7","101",blocked?NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true):null,NOW,true,true,(e,n)->counts.merge(e,n,Integer::sum));
            assertThat(state.finish(NOW,null).fieldSummaries()).isEmpty();
            assertThat(state.facts()).isEmpty();
            assertThat(counts).containsEntry(new Event(Stage.ROW,NaverMinimalModelOutput.Reason.SUMMARY_NO_ADOPTED_FACT,Field.PRICE),1)
                .containsEntry(new Event(Stage.ROW,NaverMinimalModelOutput.Reason.DETAIL_ADOPTED_COUNT,Field.PRICE),0);
        }
    }

    @Test void independentlySourcedSummaryBecomesPartialWithoutInventingDetailsOrAnotherSearch() {
        var state=new NaverJointPracticalCompletion(true);var counts=new LinkedHashMap<Event,Integer>();
        var output=new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.FOOD,List.of(),List.of(),List.of(),List.of(),Map.of(),
            Map.of(Field.PRICE,"메뉴 가격 6.0"),Map.of(Field.PRICE,List.of("naver")));
        state.minimal(output,stamps("naver",true),"서울 예시로 7","101",NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,true,true,(e,n)->counts.merge(e,n,Integer::sum));
        var result=state.finish(NOW,null);
        assertThat(result.facts()).singleElement().satisfies(f->assertThat(f.value()).isEqualTo("메뉴 가격 6.0"));
        assertThat(result.fields().get(Field.PRICE).status()).isEqualTo(FieldStatus.PARTIAL);
        assertThat(result.fieldSummaries().get(Field.PRICE).factIds()).containsExactly(result.facts().getFirst().id());
        assertThat(result.practicalDetails().fields()).isEmpty();assertThat(state.missing()).doesNotContain(Field.PRICE);
        assertThat(counts).containsEntry(new Event(Stage.ROW,NaverMinimalModelOutput.Reason.SUMMARY_FALLBACK_ADOPTED,Field.PRICE),1)
            .containsEntry(new Event(Stage.ROW,NaverMinimalModelOutput.Reason.DETAIL_ADOPTED_COUNT,Field.PRICE),0);
        adopt(state,reply(List.of(fact(Field.PRICE,"잘못된 웹 덮어쓰기","web")),Map.of(Field.PRICE,"웹 가격")),false);
        assertThat(state.finish(NOW,null).facts()).isEqualTo(result.facts());
    }
    @Test void summaryFallbackStillRequiresEveryExplicitSourceAndRightsAndNeverDuplicatesGoodDetails() {
        for(int variant=0;variant<4;variant++) {
            var state=new NaverJointPracticalCompletion(true);
            var refs=variant==0?List.of("naver","missing"):List.of("naver");
            var decisions=variant==1?List.of(new SourceDecision("naver",NaverJointModelOutput.Relation.UNRELATED,null,null)):List.<SourceDecision>of();
            var output=new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.FOOD,
                variant==3?List.of(fact(Field.PRICE,"정상 가격","naver")):List.of(),decisions,List.of(),List.of(),Map.of(),Map.of(Field.PRICE,"가격 요약"),Map.of(Field.PRICE,refs));
            state.minimal(output,stamps("naver",true),"서울 예시로 7","101",variant==2?null:NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,true,true,(e,n)->{});
            assertThat(state.facts()).hasSize(variant==3?1:0);
            if(variant==3)assertThat(state.facts().getFirst().value()).isEqualTo("정상 가격");
            else assertThat(state.finish(NOW,null).fieldSummaries()).isEmpty();
        }
    }

}
