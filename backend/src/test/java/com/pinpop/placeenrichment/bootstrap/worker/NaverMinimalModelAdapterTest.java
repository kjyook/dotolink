package com.pinpop.placeenrichment.bootstrap.worker;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class NaverMinimalModelAdapterTest {
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final Instant NOW=Instant.parse("2026-10-22T00:00:00Z");
    final RunStructuredPromptUseCase model=mock(RunStructuredPromptUseCase.class);
    final NeutralEnrichmentCallAccess access=mock(NeutralEnrichmentCallAccess.class);
    final AdmissionLease admission=mock(AdmissionLease.class);
    final NeutralEnrichmentCallAccess.Reservation reservation=mock(NeutralEnrichmentCallAccess.Reservation.class);
    final NeutralMinimalModelAdapter adapter=new NeutralMinimalModelAdapter(model,new ModelInferenceSession(){},admission,access);
    @BeforeEach void setup(){when(admission.isActive()).thenReturn(true);when(access.remaining(any())).thenAnswer(c->c.getArgument(0));when(access.observer()).thenReturn(NeutralEnrichmentObserver.noop());}
    static Map<String,Object> fact(String field,String value){return Map.of("field",field,"status","PRESENT","value",value,"sourceIds",List.of("invented","naver-search"));}
    NaverMinimalModelPort.NaverInput input(String raw){
        var doc=new NaverJointEvidence.Document("naver-search","https://search.naver.com","a".repeat(64),NOW,List.of(new NaverJointEvidence.Value("data","/menus","menus","[\"라떼6000\"]")));
        var evidence=new NaverJointEvidence("101",List.of(doc),List.of(NaverPlaceObservation.empty(NaverPlaceObservation.Failure.NOT_FOUND,NOW)),NaverPlaceObservation.Failure.NONE,NaverPlaceObservation.Failure.NONE,
            raw==null?List.of():List.of(new NaverJointEvidence.RawDocument("naver-mobile","https://m.place.naver.com","b".repeat(64),NOW,raw)),Map.of());
        return new NaverMinimalModelPort.NaverInput(new NaverJointModelPort.TargetInput("합성 카페","서울 예시로 7",null,null),evidence,NaverPlaceObservation.FIELDS,true,true);
    }
    @Test void permissiveFeatureSchemaLetsBadRowsReachTheNormalizerWithoutLosingGoodSiblings(){
        var rows=new ArrayList<Object>(List.of(7,Map.of("field","UNKNOWN_ENUM"),fact("FEATURE_REVIEW","가".repeat(30))));
        for(String name:List.of("라떼","케이크","차","커피"))rows.add(fact("MENU",name));
        rows.add(fact("PRICE","아이스 라떼 (L) 6.0 / 따뜻한 라떼 5.5"));rows.add(fact("BUSINESS_HOURS","평일 아침부터 저녁까지"));
        String reply=JSON.writeValueAsString(Map.of("facts",rows,"sources",List.of(Map.of("sourceId","unused","relation","BROKEN")),"extra",true));
        var validator=new com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator();
        String schema=MapFirstModelAdapter.resource(NaverMinimalModelPort.RESOURCE_ROOT+"output-schema-v2.json");
        assertThat(validator.validate(schema,reply).name()).isEqualTo("CONFORMS");
        when(model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success(reply));
        var result=adapter.prepareNaver(input(null)).invoke(reservation);
        assertThat(result.facts()).hasSize(6);assertThat(result.facts().stream().filter(f->f.field()==Field.MENU)).hasSize(4);
        assertThat(result.facts()).allSatisfy(f->assertThat(f.sourceIds()).containsExactly("naver-search"));
        verify(model,times(1)).run(any());verify(reservation).complete(argThat(o->o.outcome()==NeutralEnrichmentCall.Outcome.SUCCEEDED&&o.totalTokens()==30L));
    }
    @Test void projectedAndRawAreOneRequestAndOversizeRawPreservesProjection(){
        when(model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success("{\"facts\":[]}"));
        adapter.prepareNaver(input("<html>RAW_SENTINEL</html>")).invoke(reservation);
        var capture=ArgumentCaptor.forClass(RunStructuredPromptCommand.class);verify(model).run(capture.capture());
        assertThat(capture.getValue().input().text()).contains("PROJECTED","HTML_FALLBACK","RAW_SENTINEL");
        assertThat(capture.getValue().profile().profileVersion()).isEqualTo("naver-direct-joint.v2");
        clearInvocations(model,reservation);
        adapter.prepareNaver(input("x".repeat(MapFirstTypes.INPUT_BYTE_CAP))).invoke(reservation);
        verify(model).run(capture.capture());assertThat(capture.getValue().input().text()).contains("PROJECTED").doesNotContain("HTML_FALLBACK");
        verify(access,never()).reserve(any());
    }
    @Test void invalidEnvelopeSettlesOneCallAndDoesNotRepair(){
        when(model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success("{broken"));
        assertThatThrownBy(()->adapter.prepareNaver(input(null)).invoke(reservation)).isInstanceOf(MapFirstProviderFailure.class);
        verify(model,times(1)).run(any());verify(reservation).complete(argThat(o->o.outcome()==NeutralEnrichmentCall.Outcome.INVALID_OUTPUT));
    }
    @Test void validJsonWithWrongRootHasSchemaReasonWithoutRepairOrLosingUsage(){
        var observer=mock(NeutralEnrichmentObserver.class);when(access.observer()).thenReturn(observer);
        when(model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success("[]"));
        assertThatThrownBy(()->adapter.prepareNaver(input(null)).invoke(reservation)).isInstanceOf(MapFirstProviderFailure.class);
        verify(observer).minimalEvent(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.MODEL,NaverMinimalModelOutput.Reason.MODEL_SCHEMA_FAILURE,null),1);
        verify(model,times(1)).run(any());verify(reservation).complete(argThat(o->o.outcome()==NeutralEnrichmentCall.Outcome.INVALID_OUTPUT&&o.totalTokens()==30L));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"GEMINI_INVALID_JSON,MODEL_INVALID_JSON","GEMINI_SCHEMA_MISMATCH,MODEL_SCHEMA_FAILURE"})
    void actualGatewayFailureCodesKeepJsonAndSchemaReasonsSeparate(String code,String expected){
        var observer=mock(NeutralEnrichmentObserver.class);when(access.observer()).thenReturn(observer);
        var usage=new ModelInvocationObservation("fixture","v2","model","sha256:"+"a".repeat(64),"sha256:"+"b".repeat(64),1,ModelInvocationLatencyBucket.LT_1_S,ModelInvocationOutcome.INVALID_OUTPUT,code,20L,10L,30L,0L);
        when(model.run(any())).thenReturn(new RunStructuredPromptResult.Failed(ModelInferenceFailureReason.INVALID_OUTPUT,code,false,usage));
        assertThatThrownBy(()->adapter.prepareNaver(input(null)).invoke(reservation)).isInstanceOf(MapFirstProviderFailure.class);
        verify(observer).minimalEvent(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.MODEL,NaverMinimalModelOutput.Reason.valueOf(expected),null),1);
        verify(model,times(1)).run(any());verify(reservation).complete(argThat(o->o.outcome()==NeutralEnrichmentCall.Outcome.INVALID_OUTPUT&&o.actualCallCount()==1&&o.totalTokens()==30L));
    }
    @Test void rawMediaAndVariantMetadataReachTheExistingNegativeImageGrouping(){
        String html="<script>var data={photos:[{type:'VIDEO',url:'https://images.example.org/thumbnail.jpg',variants:[{url:'https://images.example.org/alias.jpg'}]}]};</script>";
        String reply=JSON.writeValueAsString(Map.of("photos",List.of(Map.of("sourceId","naver-mobile","listKind","PHOTOS","order",0,"url","https://images.example.org/thumbnail.jpg","type","VIDEO","variants",List.of(Map.of("url","https://images.example.org/alias.jpg"))))));
        when(model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success(reply));
        var input=input(html);var output=adapter.prepareNaver(input).invoke(reservation);
        assertThat(output.photos()).singleElement().satisfies(p->{assertThat(p.moving()).isTrue();assertThat(p.variants()).extracting(NaverMinimalModelOutput.PhotoVariant::url).contains("https://images.example.org/alias.jpg");});
        var recovered=NaverMinimalPhotos.recover(input.evidence(),output,"서울 예시로 7",(e,n)->{});
        try(var selected=NaverDirectImageCandidates.selectJoint(recovered,List.of(),List.of())){assertThat(selected.candidates()).isEmpty();}
        finally{recovered.forEach(NaverPlaceObservation::close);input.evidence().close();}
        verify(model,times(1)).run(any());
    }
    @Test void explicitRawTypeAndVariantsShapeKeepExistingCandidateOnlyExclusion(){
        for(var bad:List.of(Map.<String,Object>of("type","AD"),Map.<String,Object>of("variants",7))){
            var row=new LinkedHashMap<String,Object>(Map.of("sourceId","naver-mobile","listKind","PHOTOS","order",0,"url","https://images.example.org/a.jpg"));row.putAll(bad);
            var output=new NaverMinimalOutputNormalizer(Set.of("naver-mobile"),Set.of(),false,false).read(JSON.valueToTree(Map.of("photos",List.of(row))));
            assertThat(output.photos()).singleElement().satisfies(p->assertThat(p.structuralExclusion()).isTrue());
            try(var input=input("<img src='https://images.example.org/a.jpg'>").evidence()){
                var recovered=NaverMinimalPhotos.recover(input,output,"서울 예시로 7",(e,n)->{});
                try(var selected=NaverDirectImageCandidates.selectJoint(recovered,List.of(),List.of())){assertThat(selected.candidates()).isEmpty();}
                finally{recovered.forEach(NaverPlaceObservation::close);}
            }
        }
    }
    @Test void iterationCapDropsOnlyTheTail(){
        var rows=new ArrayList<Object>();rows.add(fact("PARKING","인근 공영주차장 이용"));for(int i=0;i<3000;i++)rows.add(Map.of("field","INVALID"));
        var result=new NaverMinimalOutputNormalizer(Set.of("naver-search"),NaverPlaceObservation.FIELDS,false,false).read(JSON.readTree(JSON.writeValueAsString(Map.of("facts",rows))));
        assertThat(result.facts()).hasSize(1);assertThat(result.diagnostics().values().stream().mapToInt(Integer::intValue).sum()).isLessThanOrEqualTo(2048);
    }
}
