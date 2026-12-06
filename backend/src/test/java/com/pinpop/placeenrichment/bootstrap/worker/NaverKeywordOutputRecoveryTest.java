package com.pinpop.placeenrichment.bootstrap.worker;

import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.node.ObjectNode;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.infrastructure.persistence.NeutralEnrichmentJsonCodec;
import static com.pinpop.placeenrichment.bootstrap.worker.NaverMinimalModelAdapterTest.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Constructed wire variants, never claims about real model output quality. */
class NaverKeywordOutputRecoveryTest {
    static ObjectNode baseline(){
        var root=JSON.createObjectNode();var rows=root.putArray("facts");rows.add(JSON.valueToTree(fact("PARKING","주차 불가")));
        for(String value:List.of("조용한 평일","넓은 테이블","주말 대기 있음"))rows.add(JSON.valueToTree(fact("FEATURE_REVIEW",value)));
        return root;
    }
    static void keywords(ObjectNode root,Consumer<ObjectNode> change){for(var row:root.required("facts"))if(row.path("field").asString().equals("FEATURE_REVIEW"))change.accept((ObjectNode)row);}
    static Arguments variant(String name,Consumer<ObjectNode> edit,int retained,Reason reason){var root=baseline();edit.accept(root);return Arguments.of(name,JSON.writeValueAsString(root),retained,reason);}
    static Stream<Arguments> variants(){return Stream.of(
        variant("canonical",r->{},3,null),
        variant("omitted status",r->keywords(r,k->k.remove("status")),3,null),
        variant("null status",r->keywords(r,k->k.putNull("status")),3,null),
        variant("blank status",r->keywords(r,k->k.put("status","  ")),3,null),
        variant("lowercase status",r->keywords(r,k->k.put("status"," present ")),3,null),
        variant("partial status",r->keywords(r,k->k.put("status","partial")),3,null),
        variant("unsupported status",r->keywords(r,k->k.put("status","SUPPORTED")),0,Reason.INVALID_STATUS),
        variant("explicit unknown",r->keywords(r,k->k.put("status","UNKNOWN")),0,Reason.INVALID_STATUS),
        variant("not applicable",r->keywords(r,k->k.put("status","NOT_APPLICABLE")),0,Reason.INVALID_STATUS),
        variant("scalar refs",r->keywords(r,k->k.put("sourceIds","naver-search")),3,null),
        variant("scalar padded refs",r->keywords(r,k->k.put("sourceIds"," naver-search ")),3,null),
        variant("array padded refs",r->keywords(r,k->k.putArray("sourceIds").add(" naver-search ")),3,null),
        variant("singular padded ref",r->keywords(r,k->{k.remove("sourceIds");k.put("sourceId"," naver-search ");}),3,null),
        variant("legacy evidence ref",r->keywords(r,k->{k.remove("sourceIds");k.putArray("evidence").addObject().put("sourceId"," naver-search ");}),3,null),
        variant("review id is not document id",r->keywords(r,k->k.put("sourceIds","review-1")),0,Reason.MISSING_SOURCE),
        variant("source missing",r->keywords(r,k->k.remove("sourceIds")),0,Reason.MISSING_SOURCE),
        variant("mixed unknown and valid",r->keywords(r,k->k.putArray("sourceIds").add("review-1").add(" naver-search ")),3,Reason.UNKNOWN_SOURCE),
        variant("over 64 bytes",r->keywords(r,k->k.put("value","가".repeat(22))),0,Reason.INVALID_VALUE),
        variant("one bad sibling",r->((ObjectNode)r.required("facts").get(1)).put("status","SUPPORTED"),2,Reason.INVALID_STATUS),
        variant("malformed optional metadata",r->{r.put("photos",7);r.put("fieldSummaries",false);},3,null)
    );}
    @ParameterizedTest(name="{0}") @MethodSource("variants")
    void actualV5AdapterRecoversOnlyEquivalentFormsAndKeepsCodecGraph(String name,String raw,int expected,Reason reason){
        var f=new NaverMinimalModelAdapterTest();f.setup();
        when(f.model.run(any())).thenAnswer(call->{
            var command=(RunStructuredPromptCommand)call.getArgument(0);
            assertThat(command.profile().profileVersion()).isEqualTo("naver-written-review-keywords.v4");
            assertThat(command.profile().systemInstruction()).contains("64 UTF-8 bytes","FEATURE_REVIEW is independently allowed","Never use visitor-selected labels");
            assertThat(new NetworkntModelOutputSchemaValidator().validate(command.profile().acceptanceSchemaJson(),raw).name()).isEqualTo("CONFORMS");
            return NeutralEnrichmentModelAdapterTest.success(raw);
        });
        var adapter=new NeutralMinimalModelAdapter(f.model,new ModelInferenceSession(){},f.admission,f.access,NaverParserVersion.V5);
        var input=f.input(null);
        try(var evidence=input.evidence()){
            var output=adapter.prepareNaver(input).invoke(f.reservation);
            assertThat(output.facts().stream().filter(v->v.field()==Field.FEATURE_REVIEW)).hasSize(expected);
            assertThat(output.diagnostics()).containsEntry(new Event(Stage.ROW,Reason.KEYWORD_RAW_COUNT,Field.FEATURE_REVIEW),3)
                .containsEntry(new Event(Stage.ROW,Reason.KEYWORD_NORMALIZED_COUNT,Field.FEATURE_REVIEW),expected);
            if(reason!=null)assertThat(output.diagnostics().keySet()).anyMatch(e->e.reason()==reason&&e.field()==Field.FEATURE_REVIEW);
            var grant=new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED,true,null,new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.NONE,null,null));
            var authority=new SharedMinimalSourceAuthority(new SharedEnrichmentSourceProfile(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML,grant,grant));
            var state=new NaverJointPracticalCompletion(true);
            state.minimal(output,Map.of("naver-search",new NeutralWebProjection.SourceStamp(NeutralEnrichmentResult.RetrievalMethod.NAVER_DIRECT_HTTP,"https://search.naver.com","a".repeat(64),NOW,null)),"서울 예시로 7","101",authority,NOW,true,true,(e,n)->{});
            var codec=new NeutralEnrichmentJsonCodec();var saved=codec.readResult(codec.writeResult(state.finish(NOW,null)));
            assertThat(saved.facts()).hasSize(1);assertThat(saved.keywords()).hasSize(expected);
        }
        verify(f.model,times(1)).run(any());verify(f.access,never()).reserve(any());
    }
    @Test void missingNullAndWrongFactsHaveDifferentReasonsAndKeepStructuredPracticalRows(){
        // Explicit roots avoid treating an absent array as a successful empty model reply.
        for(int i=0;i<3;i++){
            var root=JSON.createObjectNode();if(i==1)root.putNull("facts");if(i==2)root.putObject("facts");
            root.putObject("practicalDetails").putArray("PARKING").addObject().put("value","주차 불가").put("sourceIds"," naver-search ");
            var output=new NaverMinimalOutputNormalizer(Set.of("naver-search"),NaverPlaceObservation.FIELDS,true,false,true).readWithSummaries(root);
            assertThat(output.facts()).singleElement().satisfies(f->assertThat(f.value()).isEqualTo("주차 불가"));
            assertThat(output.diagnostics()).containsEntry(new Event(Stage.ROW,List.of(Reason.FACTS_MISSING,Reason.FACTS_NULL,Reason.FACTS_INVALID_SHAPE).get(i),null),1)
                .containsEntry(new Event(Stage.ROW,Reason.KEYWORD_NORMALIZED_COUNT,Field.FEATURE_REVIEW),0);
        }
    }
    @Test void legacyModeKeepsItsOriginalNullStatusAndScalarReferenceBehavior(){
        var root=baseline();keywords(root,k->{k.putNull("status");k.put("sourceIds"," naver-search ");});
        var legacy=new NaverMinimalOutputNormalizer(Set.of("naver-search"),NaverPlaceObservation.FIELDS,true,false).read(root);
        assertThat(legacy.facts()).singleElement().satisfies(f->assertThat(f.field()).isEqualTo(Field.PARKING));
        assertThat(legacy.diagnostics().keySet()).noneMatch(e->e.reason()==Reason.KEYWORD_RAW_COUNT);
    }
    @Test void utf8LimitAndBoundedCountsArePreserved(){
        var root=baseline();int index=0;for(var row:root.required("facts"))if(row.path("field").asString().equals("FEATURE_REVIEW"))((ObjectNode)row).put("value","가".repeat(21)+(index++));
        var normal=new NaverMinimalOutputNormalizer(Set.of("naver-search"),NaverPlaceObservation.FIELDS,true,false,true).read(root);
        assertThat(normal.facts()).hasSize(4);
        var oversized=JSON.createObjectNode();var rows=oversized.putArray("facts");for(int i=0;i<3000;i++)rows.add(JSON.valueToTree(fact("FEATURE_REVIEW","특징"+i)));
        var limited=new NaverMinimalOutputNormalizer(Set.of("naver-search"),NaverPlaceObservation.FIELDS,true,false,true).read(oversized);
        assertThat(limited.diagnostics().values()).allMatch(n->n>=0&&n<=2048);
        assertThat(limited.diagnostics().keySet()).anyMatch(e->e.reason()==Reason.ITEM_LIMIT);
    }
}
