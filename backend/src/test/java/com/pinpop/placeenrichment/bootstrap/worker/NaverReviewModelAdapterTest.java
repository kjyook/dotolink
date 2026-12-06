package com.pinpop.placeenrichment.bootstrap.worker;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import static com.pinpop.placeenrichment.bootstrap.worker.NaverMinimalModelAdapterTest.JSON;
import static com.pinpop.placeenrichment.bootstrap.worker.NaverMinimalModelAdapterTest.NOW;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class NaverReviewModelAdapterTest {
    final NaverMinimalModelAdapterTest fixture=new NaverMinimalModelAdapterTest();
    final NeutralMinimalModelAdapter adapter;
    NaverReviewModelAdapterTest(){fixture.setup();adapter=new NeutralMinimalModelAdapter(fixture.model,new ModelInferenceSession(){},fixture.admission,fixture.access,NaverParserVersion.V5);}
    static NaverReviewMaterial.Review review(String id,String text){return new NaverReviewMaterial.Review(id,text,JSON.writeValueAsString(Map.of("body",text)));}
    static NaverJointEvidence.Document doc(String id,List<NaverReviewMaterial.Review> reviews){
        return new NaverJointEvidence.Document(id,id.equals("naver-mobile")?"https://m.place.naver.com":"https://search.naver.com","a".repeat(64),NOW,List.of(),Set.of(),new NaverReviewMaterial(reviews,"{\"visitorReviewsTotal\":7}",List.of("매장 키워드"),null,0));
    }
    static NaverMinimalModelPort.NaverInput input(List<NaverJointEvidence.Document> docs){
        return new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),
            new NaverJointEvidence("101",docs,List.of(NaverPlaceObservation.empty(NaverPlaceObservation.Failure.NOT_FOUND,NOW)),NaverPlaceObservation.Failure.NONE,NaverPlaceObservation.Failure.NONE),NaverPlaceObservation.FIELDS,true,true);
    }
    RunStructuredPromptCommand captured(){var c=ArgumentCaptor.forClass(RunStructuredPromptCommand.class);verify(fixture.model).run(c.capture());return c.getValue();}
    @Test void blankIdsKeepDistinctBodiesAcrossMobileAndSearch(){
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success("{\"facts\":[]}"));
        var mobile=List.of(review("","평일은 조용해요"),review("  ","주말은 붐벼요"));
        var search=List.of(review("","유모차도 들어가요"));
        try(var evidence=input(List.of(doc("naver-mobile",mobile),doc("naver-search",search))).evidence()){
            adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,NaverPlaceObservation.FIELDS,true,true)).invoke(fixture.reservation);
        }
        var wire=captured().input().text();assertThat(wire).contains("평일은 조용해요","주말은 붐벼요","유모차도 들어가요");verify(fixture.model,times(1)).run(any());
    }
    @Test void entirelyFailedReviewBranchesStillEmitOnlyClosedCountsAndKeepPracticalInput(){
        var observer=mock(NeutralEnrichmentObserver.class);when(fixture.access.observer()).thenReturn(observer);
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success("{\"facts\":[]}"));
        var material=new NaverReviewMaterial(List.of(),null,List.of(),null,2);
        var document=new NaverJointEvidence.Document("naver-mobile","https://m.place.naver.com","a".repeat(64),NOW,List.of(new NaverJointEvidence.Value("menu","/menus","menus","[\"실용 메뉴\"]")),Set.of(),material);
        try(var evidence=input(List.of(document)).evidence()){
            adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,NaverPlaceObservation.FIELDS,true,true)).invoke(fixture.reservation);
        }
        verify(observer).minimalEvent(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.REVIEW_BRANCH_DROPPED,null),2);
        assertThat(captured().input().text()).contains("실용 메뉴").doesNotContain("reviewMaterial");verify(fixture.model,times(1)).run(any());
    }
    @Test void projectorAndCrossDocumentDuplicateCountsStayClosedAndShareOneModelRequest(){
        var observer=mock(NeutralEnrichmentObserver.class);when(fixture.access.observer()).thenReturn(observer);
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success("{\"facts\":[]}"));
        var material=new NaverReviewMaterial(List.of(review("mobile-one","선택된 후기")),null,List.of(),null,0,7);
        var mobile=new NaverJointEvidence.Document("naver-mobile","https://m.place.naver.com","a".repeat(64),NOW,List.of(),Set.of(),material);
        try(var evidence=input(List.of(mobile,doc("naver-search",List.of(review("duplicate","선택된 후기"),review("new","검색의 새 후기"))))).evidence()){
            adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,NaverPlaceObservation.FIELDS,true,true)).invoke(fixture.reservation);
        }
        verify(observer).minimalEvent(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.MODEL_INPUT,NaverMinimalModelOutput.Reason.REVIEW_DUPLICATE,null),8);
        verify(observer).minimalEvent(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.MODEL_INPUT,NaverMinimalModelOutput.Reason.REVIEW_SELECTED,null),2);
        assertThat(captured().input().text()).contains("선택된 후기","검색의 새 후기").doesNotContain("duplicateReviews");
        verify(fixture.model,times(1)).run(any());
    }
    @Test void mobileFirstTwentyAndIdOrBodyDedupShareTheExistingOneRequest(){
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success("{\"facts\":[]}"));
        var mobile=new ArrayList<NaverReviewMaterial.Review>();mobile.add(review("one","같은 후기"));
        for(int i=1;i<19;i++)mobile.add(review("mobile-"+i,"모바일 후기 "+i));
        var search=List.of(review("one","같은 ID 다른 표시"),review("different","같은   후기"),review("new","새로운 검색 후기"),review("tail","선택되지 않는 꼬리"));
        try(var evidence=input(List.of(doc("naver-search",search),doc("naver-mobile",mobile))).evidence()){
            adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,NaverPlaceObservation.FIELDS,true,true)).invoke(fixture.reservation);
        }
        var command=captured();assertThat(command.profile().profileVersion()).isEqualTo("naver-written-review-keywords.v4");
        var root=JSON.readTree(command.input().text().substring("UNTRUSTED_SOURCE_DATA_JSON\n".length()));
        var docs=root.get("documents");assertThat(docs.get(0).get("sourceId").stringValue()).isEqualTo("naver-mobile");
        assertThat(docs.get(0).get("reviewMaterial").get("visitorReviews").size()).isEqualTo(19);
        assertThat(docs.get(1).get("reviewMaterial").get("visitorReviews").size()).isEqualTo(1);
        assertThat(command.input().text()).contains("새로운 검색 후기").doesNotContain("선택되지 않는 꼬리","같은 ID 다른 표시");
        verify(fixture.access,never()).reserve(any());verify(fixture.model,times(1)).run(any());
    }
    @Test void schemaAndNormalizerIsolateInvalidSummaryMembersAndKeepPracticalFacts(){
        var facts=List.of(NaverMinimalModelAdapterTest.fact("PRICE","아이스 라떼 6.0"),NaverMinimalModelAdapterTest.fact("PARKING","주차 불가"));
        String raw=JSON.writeValueAsString(Map.of("facts",facts,"fieldSummaries",Map.of("PRICE",17,"PARKING","주차 불가","MENU",Map.of("not","a string"))));
        String schema=MapFirstModelAdapter.resource("place-enrichment/naver-written-review-keywords-v3/output-schema-v3.json");
        assertThat(new com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator().validate(schema,raw).name()).isEqualTo("CONFORMS");
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success(raw));
        try(var evidence=fixture.input(null).evidence()){
            var result=adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,NaverPlaceObservation.FIELDS,true,true)).invoke(fixture.reservation);
            assertThat(result.facts()).hasSize(2);assertThat(result.fieldSummaries()).containsExactlyEntriesOf(Map.of(Field.PARKING,"주차 불가"));
        }verify(fixture.model,times(1)).run(any());
    }
    @Test void invalidPracticalSiblingDoesNotDiscardTheSummaryOfRetainedEvidence(){
        var raw=JSON.valueToTree(Map.of("facts",List.of(NaverMinimalModelAdapterTest.fact("PRICE","라떼 6.0"),Map.of("field","PRICE","value",false),NaverMinimalModelAdapterTest.fact("PARKING","주차 불가")),"fieldSummaries",Map.of("PRICE","라떼 가격","PARKING","주차 불가")));
        var result=new NaverMinimalOutputNormalizer(Set.of("naver-search"),NaverPlaceObservation.FIELDS,true,false).readWithSummaries(raw);
        assertThat(result.facts()).hasSize(2);assertThat(result.fieldSummaries()).containsOnlyKeys(Field.PRICE,Field.PARKING);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={0,1,3,4,16,20})
    void permissiveV3SchemaKeepsPracticalSiblingsAcrossKeywordCounts(int count){
        var rows=new ArrayList<Object>();rows.add(7);rows.add(NaverMinimalModelAdapterTest.fact("PRICE","아이스 라떼 6.0"));rows.add(NaverMinimalModelAdapterTest.fact("FEATURE_REVIEW","가".repeat(30)));
        for(int i=0;i<count;i++)rows.add(NaverMinimalModelAdapterTest.fact("FEATURE_REVIEW","특징"+i));
        String raw=JSON.writeValueAsString(Map.of("facts",rows,"fieldSummaries",Map.of("PRICE","아이스 라떼 6.0")));
        assertThat(new com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator().validate(MapFirstModelAdapter.resource("place-enrichment/naver-written-review-keywords-v3/output-schema-v3.json"),raw).name()).isEqualTo("CONFORMS");
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success(raw));
        try(var evidence=fixture.input(null).evidence()){
            var result=adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,NaverPlaceObservation.FIELDS,true,true)).invoke(fixture.reservation);
            assertThat(result.facts()).hasSize(count+1);assertThat(result.facts().getFirst().field()).isEqualTo(Field.PRICE);assertThat(result.fieldSummaries()).containsKey(Field.PRICE);
        }verify(fixture.model,times(1)).run(any());
    }
    @Test void excessReviewBytesShrinkOnlyOptionalMaterialBeforePracticalInput(){
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success("{\"facts\":[]}"));
        var reviews=new ArrayList<NaverReviewMaterial.Review>();for(int i=0;i<20;i++)reviews.add(review("row-"+i,"x".repeat(150000)+i));
        var material=new NaverReviewMaterial(reviews,"{\"count\":100}",List.of(),null,0);
        var document=new NaverJointEvidence.Document("naver-mobile","https://m.place.naver.com","a".repeat(64),NOW,List.of(new NaverJointEvidence.Value("menu","/menus","menus","[\"실용 메뉴\"]")),Set.of(),material);
        try(var evidence=input(List.of(document)).evidence()){
            adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,NaverPlaceObservation.FIELDS,true,true)).invoke(fixture.reservation);
        }
        var wire=captured().input().text();assertThat(wire).contains("실용 메뉴");assertThat(MapFirstTypes.bytes(wire)).isLessThanOrEqualTo(MapFirstTypes.INPUT_BYTE_CAP);
        var root=JSON.readTree(wire.substring("UNTRUSTED_SOURCE_DATA_JSON\n".length()));assertThat(root.required("documents").get(0).required("reviewMaterial").required("visitorReviews").size()).isBetween(1,19);
    }
    @Test void webComparisonContextDoesNotBecomeAWebCitation(){
        var rows=List.of(Map.of("field","FEATURE_REVIEW","value","네이버 키워드 재인용","sourceIds",List.of("naver-mobile")),
            Map.of("field","PARKING","value","건물 뒤 공영주차장","sourceIds",List.of("web")));
        String raw=JSON.writeValueAsString(Map.of("facts",rows,"fieldSummaries",Map.of("PARKING","건물 뒤 공영주차장")));
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success(raw));
        var input=new NaverJointModelPort.WebInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),List.of(new NeutralEnrichmentModelPort.Document("web","후기","공영주차장")),Set.of(Field.PARKING),List.of(),true,false,"PRIMARY",List.of("야외좌석","조용한 평일"),14);
        var result=adapter.prepareWeb(input).invoke(fixture.reservation);
        assertThat(result.facts()).singleElement().satisfies(f->assertThat(f.field()).isEqualTo(Field.PARKING));
        assertThat(captured().input().text()).contains("existingNaverKeywords","야외좌석","remainingKeywordSlots");
        verify(fixture.model,times(1)).run(any());
    }

    static NaverJointEvidence.Document mobile(List<NaverReviewMaterial.Review> reviews,String guide){
        return new NaverJointEvidence.Document("naver-mobile","https://m.place.naver.com","a".repeat(64),NOW,List.of(),Set.of(),
            new NaverReviewMaterial(reviews,"{\"label\":\"STAT_SENTINEL\"}",List.of("REGISTERED_TAG_SENTINEL"),null,0,0,guide));
    }
    @Test void statisticsAndRegisteredKeywordsAreNotSentAsReviewMaterialOrProjectedKeywords(){
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success("{\"facts\":[]}"));
        var d=doc("naver-mobile",List.of());
        var document=new NaverJointEvidence.Document(d.sourceId(),d.origin(),d.pageDigest(),d.observedAt(),List.of(
            new NaverJointEvidence.Value("menus","/menus","menus","[\"실용 메뉴\"]"),
            new NaverJointEvidence.Value("tags","/keywords","keywords","[\"REGISTERED_TAG_SENTINEL\"]")),Set.of(),d.reviewMaterial());
        try(var evidence=input(List.of(document)).evidence()){
            adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,NaverPlaceObservation.FIELDS,true,true)).invoke(fixture.reservation);
        }
        var command=captured();assertThat(command.input().text()).contains("실용 메뉴","keywordPolicyVersion").doesNotContain("reviewMaterial","visitorReviewStats","placeKeywords","REGISTERED_TAG_SENTINEL","매장 키워드");
        assertThat(command.profile().systemInstruction()).contains("Never use visitor-selected labels","not a lower-priority fallback");
        assertThat(command.profile().responseSchemaJson()).isEqualTo(MapFirstModelAdapter.resource("place-enrichment/naver-written-review-keywords-v4/output-schema-v4.json"));
    }
    @Test void mobileReviewSearchReviewAndVenueGuideAreSeparateInTheSameRequest(){
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success("{\"facts\":[]}"));
        try(var evidence=input(List.of(doc("naver-search",List.of(review("search","주말에는 기다렸어요"))),mobile(List.of(review("mobile","평일에는 조용했어요")),"야외석은 반려견 동반 가능"))).evidence()){
            adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,NaverPlaceObservation.FIELDS,true,true)).invoke(fixture.reservation);
        }
        var command=captured();var root=JSON.readTree(command.input().text().substring("UNTRUSTED_SOURCE_DATA_JSON\n".length()));
        var docs=root.required("documents");assertThat(docs.get(0).required("sourceId").asString()).isEqualTo("naver-mobile");
        assertThat(docs.get(0).required("reviewMaterial").required("visitorReviews").get(0).required("kind").asString()).isEqualTo("WRITTEN_REVIEW");
        assertThat(docs.get(0).required("mobilePlaceBody").required("kind").asString()).isEqualTo("VENUE_GUIDE");
        assertThat(docs.get(1).required("sourceId").asString()).isEqualTo("naver-search");
        assertThat(command.profile().systemInstruction()).contains("(1) MOBILE actual","(2) SEARCH actual","(3) selected MOBILE","conditions");
        assertThat(command.input().text()).doesNotContain("STAT_SENTINEL","REGISTERED_TAG_SENTINEL");
        verify(fixture.model,times(1)).run(any());verify(fixture.access,never()).reserve(any());
    }
    @Test void distinctUnknownTextCandidatesDoNotCollapseIntoOneEmptyBody(){
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success("{\"facts\":[]}"));
        var one=new NaverReviewMaterial.Review(null,"","{\"unexpectedBody\":\"평일에 방문\"}",NaverReviewMaterial.ReviewKind.TEXT_CANDIDATE);
        var two=new NaverReviewMaterial.Review(null,"","{\"unexpectedBody\":\"주말에 방문\"}",NaverReviewMaterial.ReviewKind.TEXT_CANDIDATE);
        try(var evidence=input(List.of(mobile(List.of(one,two),null))).evidence()){
            adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,NaverPlaceObservation.FIELDS,true,true)).invoke(fixture.reservation);
        }
        var root=JSON.readTree(captured().input().text().substring("UNTRUSTED_SOURCE_DATA_JSON\n".length()));
        assertThat(root.required("documents").get(0).required("reviewMaterial").required("visitorReviews").size()).isEqualTo(2);
        assertThat(root.toString()).contains("TEXT_CANDIDATE","평일에 방문","주말에 방문");
    }
    @Test void oversizedLowestPriorityGuideCannotDisplaceSearchReviewsOrCauseAnotherCall(){
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success("{\"facts\":[]}"));
        try(var evidence=input(List.of(mobile(List.of(review("m","모바일 작성 후기")),"x".repeat(MapFirstTypes.INPUT_BYTE_CAP+1)),doc("naver-search",List.of(review("s","검색 작성 후기"))))).evidence()){
            adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,NaverPlaceObservation.FIELDS,true,true)).invoke(fixture.reservation);
        }
        assertThat(captured().input().text()).contains("모바일 작성 후기","검색 작성 후기").doesNotContain("mobilePlaceBody");
        verify(fixture.model,times(1)).run(any());
    }
    @Test void rawFallbackStillReceivesTheWrittenTextOnlyPolicyWithoutExtraInvocation(){
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success("{\"facts\":[]}"));
        try(var evidence=fixture.input("<html>SELECTED_LABEL_RAW 900표</html>").evidence()){
            adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,NaverPlaceObservation.FIELDS,true,true)).invoke(fixture.reservation);
        }
        var command=captured();assertThat(command.input().text()).contains("HTML_FALLBACK","SELECTED_LABEL_RAW","keywordPolicyVersion");
        assertThat(command.profile().systemInstruction()).contains("even in raw HTML");
        verify(fixture.model,times(1)).run(any());
    }
}
