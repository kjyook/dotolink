package com.pinpop.placeenrichment.bootstrap.worker;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static com.pinpop.placeenrichment.bootstrap.worker.NaverMinimalModelAdapterTest.JSON;

class NaverPracticalDetailsModelAdapterTest {
    static Map<String,Object> row(String key,String value){return Map.of(key,value,"sourceIds",List.of("naver-search"));}
    @ParameterizedTest @ValueSource(ints={0,1,3,4})
    void sameActualAdapterKeepsStructuredRowsAndAllFourSingleLineSummaries(int count){
        var fixture=new NaverMinimalModelAdapterTest();fixture.setup();
        var adapter=new NeutralMinimalModelAdapter(fixture.model,new ModelInferenceSession(){},fixture.admission,fixture.access,NaverParserVersion.V5);
        var prices=new ArrayList<Object>();for(int i=0;i<count;i++)prices.add(Map.of("menuName","가격 메뉴"+i,"priceText",List.of("시가","소 25,000 / 대 35,000","1인 7.0","변동").get(i),"sourceIds",List.of("naver-search")));
        var menus=new ArrayList<Object>();for(int i=0;i<Math.min(count,3);i++)menus.add(row("menuName","대표 메뉴"+i));
        var structured=Map.of("MENU",menus,"PRICE",prices,
            "BUSINESS_HOURS",List.of(Map.of("label","월~금","value","11:00~21:00","sourceIds",List.of("naver-search"))),
            "PARKING",List.of(Map.of("label","무료 조건","value","평일 식사 시 1시간 무료","sourceIds",List.of("naver-search"))));
        String raw=JSON.writeValueAsString(Map.of("facts",List.of(),"practicalDetails",structured,
            "fieldSummaries",Map.of("MENU","대표 메뉴","PRICE","대표 가격 안내","BUSINESS_HOURS","평일 11~21시","PARKING","평일 식사 시 주차 1시간 무료")));
        assertThat(new com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator().validate(MapFirstModelAdapter.resource("place-enrichment/naver-written-review-keywords-v3/output-schema-v3.json"),raw).name()).isEqualTo("CONFORMS");
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success(raw));
        try(var evidence=fixture.input(null).evidence()){
            var output=adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,NaverPlaceObservation.FIELDS,true,true)).invoke(fixture.reservation);
            assertThat(output.facts().stream().filter(f->f.field()==Field.PRICE)).hasSize(count);
            if(count==4)assertThat(output.facts().stream().filter(f->f.field()==Field.PRICE).toList().get(3).structure().priceText()).isEqualTo("변동");
            assertThat(output.facts().stream().filter(f->f.field()==Field.BUSINESS_HOURS).findFirst().orElseThrow().structure().label()).isEqualTo("월~금");
            assertThat(output.facts().stream().filter(f->f.field()==Field.MENU)).hasSize(Math.min(count,3));
            assertThat(output.fieldSummaries()).containsKeys(Field.BUSINESS_HOURS,Field.PARKING);
            if(count>0)assertThat(output.fieldSummaries()).containsKeys(Field.MENU,Field.PRICE);else assertThat(output.fieldSummaries()).doesNotContainKeys(Field.MENU,Field.PRICE);
        }verify(fixture.model,times(1)).run(any());verify(fixture.access,never()).reserve(any());
    }
    @ParameterizedTest @ValueSource(ints={0,1,3,4})
    void sameWebAdapterPreservesAllSourceBoundStructuredPricesInOneMissingFieldRequest(int count){
        var fixture=new NaverMinimalModelAdapterTest();fixture.setup();
        var adapter=new NeutralMinimalModelAdapter(fixture.model,new ModelInferenceSession(){},fixture.admission,fixture.access,NaverParserVersion.V5);
        var rows=new ArrayList<Object>();for(int i=0;i<count;i++)rows.add(Map.of("menuName","웹 메뉴"+i,"priceText",List.of("시가","소 25,000 / 대 35,000","1인 7.0","변동").get(i),"sourceIds",List.of("web")));
        String reply=JSON.writeValueAsString(Map.of("facts",List.of(),"practicalDetails",Map.of("PRICE",rows),"fieldSummaries",Map.of("PRICE","웹 가격 안내")));
        assertThat(new com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator().validate(MapFirstModelAdapter.resource("place-enrichment/naver-written-review-keywords-v3/output-schema-v3.json"),reply).name()).isEqualTo("CONFORMS");
        when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success(reply));
        var input=new NaverJointModelPort.WebInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),
            List.of(new NeutralEnrichmentModelPort.Document("web","가격 안내",JSON.writeValueAsString(rows))),Set.of(Field.PRICE),List.of(),false,false,"PRIMARY");
        var output=adapter.prepareWeb(input).invoke(fixture.reservation);
        assertThat(output.facts()).hasSize(count).allSatisfy(f->{assertThat(f.field()).isEqualTo(Field.PRICE);assertThat(f.sourceIds()).containsExactly("web");});
        if(count==4)assertThat(output.facts().get(3).structure().priceText()).isEqualTo("변동");
        if(count==0)assertThat(output.fieldSummaries()).isEmpty();else assertThat(output.fieldSummaries()).containsKey(Field.PRICE);
        var request=org.mockito.ArgumentCaptor.forClass(com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand.class);
        verify(fixture.model,times(1)).run(request.capture());verify(fixture.access,never()).reserve(any());
        var wire=JSON.readTree(request.getValue().input().text().substring("UNTRUSTED_SOURCE_DATA_JSON\n".length()));
        assertThat(wire.required("missingFields").toString()).isEqualTo("[\"PRICE\"]");
    }
    @Test void malformedOptionalRowsAndMissingLabelsPreserveNormalSiblingsAndFreeFormValues(){
        var prices=List.of(Map.of("menuName",false,"priceText","입장료 10,000","sourceIds",List.of("naver-search")),
            Map.of("menuName","별도 메뉴","priceText","시가","sourceIds",List.of("unknown")),
            Map.of("menuName","대표 밖 메뉴","priceText","1인 7.0","sourceIds",List.of("naver-search")));
        var root=JSON.valueToTree(Map.of("facts",List.of(NaverMinimalModelAdapterTest.fact("PARKING","건물 뒤 주차장")),
            "practicalDetails",Map.of("PRICE",prices,"BUSINESS_HOURS",List.of(Map.of("value","공휴일은 별도 공지","sourceIds",List.of("naver-search")),false)),
            "fieldSummaries",Map.of("PARKING","건물 뒤\n주차장")));
        var output=new NaverMinimalOutputNormalizer(Set.of("naver-search"),NaverPlaceObservation.FIELDS,true,false).readWithSummaries(root);
        assertThat(output.facts()).extracting(NaverMinimalModelOutput.Fact::value).contains("입장료 10,000","대표 밖 메뉴 - 1인 7.0","공휴일은 별도 공지","건물 뒤 주차장");
        assertThat(output.facts().stream().filter(f->f.value().equals("입장료 10,000")).findFirst().orElseThrow().structure()).isNull();
        assertThat(output.fieldSummaries().get(Field.PARKING)).isEqualTo("건물 뒤 주차장");
    }
    @ParameterizedTest @ValueSource(ints={0,1,2})
    void knownRowAndSummaryWrappersWorkInBothActualAdaptersWithOneCall(int shape){
        for(boolean naver:List.of(true,false)){
            var fixture=new NaverMinimalModelAdapterTest();fixture.setup();String source=naver?"naver-search":"web";
            var adapter=new NeutralMinimalModelAdapter(fixture.model,new ModelInferenceSession(){},fixture.admission,fixture.access,NaverParserVersion.V5);
            var row=Map.of("menuName","라떼","priceText","L 7.5","sourceIds",List.of(source));
            Object details=shape==0?List.of(row):shape==1?row:Map.of("items",List.of(Map.of("menuName","라떼","priceText","L 7.5")),"sourceIds",List.of(source));
            Object summary=shape==0?"라떼\nL 7.5":shape==1?Map.of("text","라떼\nL 7.5"):Map.of("value","라떼\nL 7.5","sourceId",source);
            String raw=JSON.writeValueAsString(Map.of("facts",List.of(),"practicalDetails",Map.of("PRICE",details),"fieldSummaries",Map.of("PRICE",summary)));
            when(fixture.model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success(raw));
            NaverMinimalModelOutput result;
            if(naver)try(var evidence=fixture.input(null).evidence()){
                result=adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,Set.of(Field.PRICE),true,false)).invoke(fixture.reservation);
            }else result=adapter.prepareWeb(new NaverJointModelPort.WebInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),List.of(new NeutralEnrichmentModelPort.Document("web","가격","라떼 L 7.5")),Set.of(Field.PRICE),List.of(),true,false,"PRIMARY")).invoke(fixture.reservation);
            assertThat(result.facts()).singleElement().satisfies(f->{assertThat(f.value()).isEqualTo("라떼 - L 7.5");assertThat(f.structure().priceText()).isEqualTo("L 7.5");assertThat(f.sourceIds()).containsExactly(source);});
            assertThat(result.fieldSummaries()).containsExactlyEntriesOf(Map.of(Field.PRICE,"라떼 L 7.5"));
            verify(fixture.model,times(1)).run(any());verify(fixture.access,never()).reserve(any());
        }
    }
    @Test void parentReferencesNeverRepairExplicitBadRowsAndUnknownShapesNeverInventSources(){
        var root=JSON.valueToTree(Map.of("facts",List.of(),"practicalDetails",Map.of(
            "PRICE",Map.of("sourceIds",List.of("naver-search"),"items",List.of(
                Map.of("menuName","정상","priceText","시가"),
                Map.of("menuName","잘못된 출처","priceText","7.5","sourceIds",List.of("unknown")),
                Map.of("menuName","명시된 빈 출처","priceText","7.5","sourceIds",List.of()),"출처 없는 문자열")),
            "PARKING",List.of("건물 뒤 주차"),"MENU",Map.of("unknownWrapper",List.of("라떼")),
            "BUSINESS_HOURS",Map.of("value","휴일은 별도 공지","sourceId","naver-search")),
            "fieldSummaries",Map.of("PRICE",Map.of("text","시가 안내"),"BUSINESS_HOURS",Map.of("text","서로 다른", "value","요약"))));
        var result=new NaverMinimalOutputNormalizer(Set.of("naver-search"),NaverPlaceObservation.FIELDS,true,false,true).readWithSummaries(root);
        assertThat(result.facts()).extracting(NaverMinimalModelOutput.Fact::value).containsExactly("정상 - 시가","휴일은 별도 공지");
        assertThat(result.facts().getLast().structure()).isNull();
        assertThat(result.fieldSummaries()).containsOnlyKeys(Field.PRICE);
        assertThat(result.diagnostics()).containsKey(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.DETAIL_INVALID_SHAPE,Field.PARKING))
            .containsKey(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.SUMMARY_INVALID_SHAPE,Field.BUSINESS_HOURS));
    }
    @Test void invalidSummaryReferencesDiscardOnlySummaryAndUnrequestedFieldsStayAbsent(){
        for(Object refs:List.of(List.of("unknown"),List.of("naver-search","unknown"),List.of(),Map.of("unknown","naver-search"))){
            var root=JSON.valueToTree(Map.of("facts",List.of(NaverMinimalModelAdapterTest.fact("PRICE","라떼 6.0")),
                "practicalDetails",Map.of("MENU",Map.of("menuName","라떼","sourceId","naver-search")),
                "fieldSummaries",Map.of("PRICE",Map.of("text","라떼 가격","sourceIds",refs),"MENU","라떼")));
            var result=new NaverMinimalOutputNormalizer(Set.of("naver-search"),Set.of(Field.PRICE),true,false,true).readWithSummaries(root);
            assertThat(result.facts()).hasSize(1);assertThat(result.fieldSummaries()).isEmpty();
            assertThat(result.diagnostics()).containsEntry(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.SUMMARY_SOURCE_REJECTED,Field.PRICE),1);
        }
    }
    @Test void allThreeNewResourcesContainACompleteCompatibleExampleWithoutRequiringOptionalFields(){
        String path="place-enrichment/naver-written-review-keywords-v3/";
        String schema=MapFirstModelAdapter.resource(path+"output-schema-v3.json");
        var examples=new ArrayList<String>();
        for(String kind:List.of("naver","web")){
            String prompt=MapFirstModelAdapter.resource(path+kind+"-system-v3.txt");
            examples.add(prompt.strip().substring(prompt.strip().lastIndexOf('\n')+1));
            assertThat(prompt).contains("short, complete feature phrases","semantic duplicates","representative, diverse","not a lower-priority fallback".replace("not a lower-priority fallback",kind.equals("naver")?"not a lower-priority fallback":"Do not use them as a fallback"));
        }
        String description=JSON.readTree(schema).required("description").asString();examples.add(description.substring(description.indexOf('{')));
        for(String example:examples){
            var body=JSON.readTree(example);assertThat(body.required("fieldSummaries").size()).isEqualTo(4);assertThat(body.required("practicalDetails").size()).isEqualTo(4);
            assertThat(body.required("facts").get(0).required("field").asString()).isEqualTo("FEATURE_REVIEW");
            assertThat(new com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator().validate(schema,example).name()).isEqualTo("CONFORMS");
        }
        assertThat(new com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator().validate(schema,"{\"facts\":[],\"fieldSummaries\":false}").name()).isEqualTo("CONFORMS");
    }

}
