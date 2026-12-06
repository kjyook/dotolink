package com.pinpop.placeenrichment.bootstrap.worker;
import java.time.*;
import java.util.*;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class NeutralEnrichmentModelAdapterTest {
    final RunStructuredPromptUseCase model=mock(RunStructuredPromptUseCase.class);final NeutralEnrichmentCallAccess access=mock(NeutralEnrichmentCallAccess.class);final AdmissionLease admission=mock(AdmissionLease.class);final NeutralEnrichmentCallAccess.Reservation reservation=mock(NeutralEnrichmentCallAccess.Reservation.class);
    final NeutralEnrichmentModelAdapter adapter=new NeutralEnrichmentModelAdapter(model,new ModelInferenceSession(){},admission,access);
    @org.junit.jupiter.api.BeforeEach void active(){when(admission.isActive()).thenReturn(true);}
    static final TargetProfile TARGET=new TargetProfile(new Target("PRIVATE_NAME_SENTINEL","PRIVATE_ADDRESS_SENTINEL",null,"PRIVATE_CATEGORY_SENTINEL",Instant.parse("2026-10-17T00:00:00Z")),null);
    NeutralEnrichmentModelPort.Generation input(String text){return new NeutralEnrichmentModelPort.Generation(Operation.MODEL_WEB,TARGET,Set.of(Field.PARKING),Set.of(Field.PARKING),List.of(new NeutralEnrichmentModelPort.Document("web-0","허용된 블로그",text)),false,"PRIMARY");}
    static RunStructuredPromptResult success(String json){return new RunStructuredPromptResult.Succeeded(json,new ModelInvocationObservation("fixture","v1","model","sha256:"+"a".repeat(64),"sha256:"+"b".repeat(64),1,ModelInvocationLatencyBucket.LT_1_S,ModelInvocationOutcome.SUCCEEDED,null,20L,10L,30L,0L));}
    @Test void preparedDocumentOnlyRequestNeverLeaksOriginalInputOrUsesGeminiStageTwice(){
        when(access.remaining(any())).thenAnswer(call->call.getArgument(0));when(model.run(any())).thenReturn(success("{\"facts\":[],\"conflicts\":[]}"));
        var prepared=adapter.prepare(input("주차 불가"));assertThat(prepared.requestBytes()).isPositive();verifyNoInteractions(model,reservation,admission);
        prepared.invoke(reservation);var capture=ArgumentCaptor.forClass(RunStructuredPromptCommand.class);verify(model).run(capture.capture());var command=capture.getValue();
        assertThat(command.input().text()).contains("주차 불가","documents").doesNotContain("PRIVATE_NAME_SENTINEL","PRIVATE_ADDRESS_SENTINEL","PRIVATE_CATEGORY_SENTINEL","target");
        assertThat(command.admissionLease()).isSameAs(admission);verify(reservation).beforeDispatch();verify(reservation).complete(argThat(o->o.totalTokens()==30L&&o.actualCallCount()==1));verify(access,never()).reserve(any());
    }
    @Test void oversizePreparedInputStopsWithoutReservationOrDispatch(){
        assertThatThrownBy(()->adapter.prepare(input("x".repeat(MapFirstTypes.INPUT_BYTE_CAP-30)))).isInstanceOf(MapFirstProviderFailure.class);verifyNoInteractions(model,reservation,admission,access);
    }
    @Test void zeroDescriptionSentencesAreOptionalAbsence(){
        when(access.remaining(any())).thenAnswer(call->call.getArgument(0));when(model.run(any())).thenReturn(success("{\"sentences\":[]}"));
        UUID id=UUID.randomUUID();var material=new MapFirstDescription.Material("PARKING","주차 불가",List.of(UUID.randomUUID()));
        assertThat(adapter.prepare(new NeutralEnrichmentModelPort.Description(Map.of(id,material))).invoke(reservation)).isEmpty();verify(model).run(any());
    }
    void invalidSettlement(Runnable invoke){
        assertThatThrownBy(invoke::run).isInstanceOf(MapFirstProviderFailure.class);
        var capture=ArgumentCaptor.forClass(NeutralEnrichmentCallAccess.Observation.class);verify(reservation).complete(capture.capture());
        var observation=capture.getValue();assertThat(observation.outcome()).isEqualTo(com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Outcome.INVALID_OUTPUT);
        assertThat(observation.actualCallCount()).isEqualTo(1);assertThat(observation.totalTokens()).isEqualTo(30L);
        var order=inOrder(reservation,access);order.verify(reservation).complete(any());order.verify(access).check();
    }
    @Test void invalidDomainFactPreservesUsageAndSettlesInvalidOutput(){
        when(access.remaining(any())).thenAnswer(call->call.getArgument(0));when(model.run(any())).thenReturn(success("{\"facts\":[{\"field\":\"NOT_A_FIELD\"}],\"conflicts\":[]}"));
        invalidSettlement(()->adapter.prepare(input("주차 불가")).invoke(reservation));
    }
    @Test void invalidDescriptionReferencePreservesUsageAndSettlesInvalidOutput(){
        when(access.remaining(any())).thenAnswer(call->call.getArgument(0));
        when(model.run(any())).thenReturn(success("{\"sentences\":[{\"text\":\"주차 불가\",\"itemRefs\":[\""+UUID.randomUUID()+"\"]}]}"));
        var material=new MapFirstDescription.Material("PARKING","주차 불가",List.of(UUID.randomUUID()));
        invalidSettlement(()->adapter.prepare(new NeutralEnrichmentModelPort.Description(Map.of(UUID.randomUUID(),material))).invoke(reservation));
    }
    NeutralEnrichmentModelPort.Selection selection(){
        var document=new NeutralEnrichmentModelPort.Document("web-0","합성 식당","합성 식당 주차 불가");
        var source=new SearchSource(new SourceDocument("web-0",java.net.URI.create("https://fixture.test/PRIVATE_URL_SENTINEL"),document.title(),document.text(),null,0),PageKind.DETAIL,SourceTier.OTHER,SourceCoverage.FULL,null);
        return new NeutralEnrichmentModelPort.Selection(TARGET,List.of(document),List.of(source));
    }
    static String selected(String reference,String quote){
        return "{\"evaluations\":[{\"sourceId\":\"web-0\",\"identityStatus\":\"MATCHED\",\"pageKind\":\"SINGLE_STORE\",\"usableForExtract\":true,\"sourceName\":\"합성 식당\",\"branchName\":null,\"evidence\":[{\"sourceId\":\""+reference+"\",\"quote\":\""+quote+"\"}],\"reason\":\"일치\"}],\"selectedSourceIds\":[\"web-0\"],\"selectionReason\":\"일치\"}";
    }
    @Test void unknownSelectionReferenceIsInvalidBeforeSettlement(){
        when(access.remaining(any())).thenAnswer(call->call.getArgument(0));when(model.run(any())).thenReturn(success(selected("unknown","합성 식당")));
        invalidSettlement(()->adapter.prepare(selection()).invoke(reservation));
        var capture=ArgumentCaptor.forClass(RunStructuredPromptCommand.class);verify(model).run(capture.capture());
        assertThat(capture.getValue().input().text()).doesNotContain("PRIVATE_URL_SENTINEL","https://");
    }
    @Test void absentSelectionQuoteIsInvalidBeforeSettlement(){
        when(access.remaining(any())).thenAnswer(call->call.getArgument(0));when(model.run(any())).thenReturn(success(selected("web-0","본문에 없는 문구")));
        invalidSettlement(()->adapter.prepare(selection()).invoke(reservation));
    }
    @Test void lateInputLossCannotDiscardKnownSuccessfulUsage(){
        when(access.remaining(any())).thenAnswer(call->call.getArgument(0));when(model.run(any())).thenReturn(success("{\"facts\":[],\"conflicts\":[]}"));
        doThrow(new NeutralEnrichmentCallAccess.Stopped(com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.Reason.OWNER_INACTIVE,true)).when(access).check();
        assertThatThrownBy(()->adapter.prepare(input("주차 불가")).invoke(reservation)).isInstanceOf(NeutralEnrichmentCallAccess.Stopped.class);
        var order=inOrder(reservation,access);order.verify(reservation).complete(argThat(o->o.totalTokens()==30L&&o.outcome()==com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Outcome.SUCCEEDED));order.verify(access).check();
    }
}
