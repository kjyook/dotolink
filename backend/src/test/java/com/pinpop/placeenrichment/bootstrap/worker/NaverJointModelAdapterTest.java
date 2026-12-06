package com.pinpop.placeenrichment.bootstrap.worker;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.Source;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class NaverJointModelAdapterTest {
    static final Instant NOW=Instant.parse("2026-10-22T00:00:00Z");
    final RunStructuredPromptUseCase model=mock(RunStructuredPromptUseCase.class);
    final NeutralEnrichmentCallAccess access=mock(NeutralEnrichmentCallAccess.class);
    final AdmissionLease admission=mock(AdmissionLease.class);
    final NeutralEnrichmentCallAccess.Reservation reservation=mock(NeutralEnrichmentCallAccess.Reservation.class);
    final NeutralEnrichmentModelAdapter adapter=new NeutralEnrichmentModelAdapter(model,new ModelInferenceSession(){},admission,access);
    @BeforeEach void active(){when(admission.isActive()).thenReturn(true);when(access.remaining(any())).thenAnswer(c->c.getArgument(0));}
    static NaverJointModelPort.NaverInput input(boolean introductions){
        var value=new NaverJointEvidence.Value("intro","/detail/introduction","introduction","\"야외석이 있어요.\"",List.of("야외석이 있어요."));
        var doc=new NaverJointEvidence.Document("naver-mobile","https://m.place.naver.com","a".repeat(64),NOW,List.of(value));
        return new NaverJointModelPort.NaverInput(new NaverJointModelPort.TargetInput("공개 매장","서울 성동구 예시로 7",null,null),List.of(doc),Set.of(MapFirstTypes.Field.PARKING),false,introductions);
    }
    static String reply(String kind,String quote){
        return JsonMapper.builder().build().writeValueAsString(Map.of("identityVerified",true,"applicability","UNKNOWN","applicabilityEvidence",List.of(),"facts",List.of(),
            "introductionObservations",List.of(Map.of("id","i1","kind",kind,"topic","SEATING","value","야외석이 있어요.","evidence",List.of(Map.of("sourceId","naver-mobile","ref","intro","quote",quote))))));
    }
    @Test void existingNaverRequestReturnsTypedObservationsWithOneCallAndAccountedUsage(){
        when(model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success(reply("VENUE_FACT","야외석이 있어요.")));
        var prepared=adapter.prepareNaver(input(true));verifyNoInteractions(model,reservation,admission);
        var result=prepared.invoke(reservation);assertThat(result.introductionObservations()).hasSize(1);
        var command=ArgumentCaptor.forClass(RunStructuredPromptCommand.class);verify(model,times(1)).run(command.capture());
        assertThat(command.getValue().profile().profileVersion()).isEqualTo("naver-direct-joint.v1");
        assertThat(command.getValue().input().text()).contains("introductionAllowed\":true","/detail/introduction","naver-mobile").doesNotContain("https://","privateNote","sourceInformation");
        verify(reservation).complete(argThat(o->o.actualCallCount()==1&&o.totalTokens()==30));verify(access,never()).reserve(any());
    }
    @ParameterizedTest @ValueSource(strings={"DISALLOWED","QUOTE_CAP","UNKNOWN_KIND","MALFORMED"})
    void invalidJointOutputIsSettledOnceWithoutRepair(String mutation){
        String json=mutation.equals("MALFORMED")?"{bad":reply(mutation.equals("UNKNOWN_KIND")?"MADE_UP":"VENUE_FACT",mutation.equals("QUOTE_CAP")?"가".repeat(342):"야외석이 있어요.");
        when(model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success(json));
        assertThatThrownBy(()->adapter.prepareNaver(input(!mutation.equals("DISALLOWED"))).invoke(reservation)).isInstanceOf(MapFirstProviderFailure.class);
        verify(model,times(1)).run(any());verify(reservation).complete(argThat(o->o.outcome()==NeutralEnrichmentCall.Outcome.INVALID_OUTPUT&&o.totalTokens()==30));
    }
    @Test void descriptionV2UsesExistingOneCallWithPracticalExclusionContextAndActualReferences(){
        UUID ref=UUID.randomUUID(),citationId=UUID.randomUUID();
        var citation=new Citation(citationId,SourceKind.NAVER_PLACE_OBSERVATION,RetrievalMethod.NAVER_DIRECT_HTTP,"https://m.place.naver.com","a".repeat(64),NOW,null);
        var material=new NaverJointIntroduction.Material(ref,NaverJointModelOutput.ObservationKind.REVIEW_OBSERVATION,NaverJointModelOutput.ObservationTopic.ATMOSPHERE,"조용했다는 후기",List.of(citation),Map.of(Source.NAVER_PUBLIC_HTML,Set.of("introduction")));
        var input=new NaverJointDescription.Allowed(Map.of(ref,material),material.fields(),List.of("매일 10:00-18:00"));
        String text="후기에는 조용하다는 평가가 있어요.";
        when(model.run(any())).thenReturn(NeutralEnrichmentModelAdapterTest.success(JsonMapper.builder().build().writeValueAsString(Map.of("sentences",List.of(Map.of("text",text,"itemRefs",List.of(ref.toString())))))));
        var result=adapter.prepareDescription(input).invoke(reservation);assertThat(NaverJointDescription.render(result,input).text()).isEqualTo(text);
        var command=ArgumentCaptor.forClass(RunStructuredPromptCommand.class);verify(model,times(1)).run(command.capture());
        assertThat(command.getValue().profile().profileVersion()).isEqualTo("naver-direct-description.v2");
        assertThat(command.getValue().input().text()).contains("REVIEW_OBSERVATION","practicalExclusions","매일 10:00-18:00",ref.toString()).doesNotContain("https://","quote","privateNote");
        verify(access,never()).reserve(any());
    }
}
