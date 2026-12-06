package com.pinpop.recommendation.bootstrap;

import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.paidadmission.application.port.in.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.service.*;
import com.pinpop.recommendation.application.port.in.RecommendationUseCase;
import com.pinpop.recommendation.application.port.out.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.pinpop.recommendation.application.port.out.DayRecommendationCalls.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class PaidDayRecommendationCallsTest {
    private static final UUID OWNER=UUID.randomUUID(),EPOCH=UUID.randomUUID();
    private static final String INTERPRETATION="""
        {"kind":"PLACE","region":"서울 중구","startTime":null,"endTime":null,"requiredPlaces":[],"roles":[]}
        """;
    private static final class Fixture implements AutoCloseable {
        final SyncExtractionAdmission admission=mock(SyncExtractionAdmission.class);
        final SyncExtractionAdmission.Lease paid=mock(SyncExtractionAdmission.Lease.class);
        final SyncExtractionAdmission.ProviderBoundary boundary=mock(SyncExtractionAdmission.ProviderBoundary.class);
        final PaidProviderBudgetReservation budgets=mock(PaidProviderBudgetReservation.class);
        final BoundedProviderConcurrencyCoordinator coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{});
        final RunStructuredPromptUseCase generation=mock(RunStructuredPromptUseCase.class);
        final EmbeddingPort embedding=mock(EmbeddingPort.class);
        final NaverRecommendationSearchUseCase search=mock(NaverRecommendationSearchUseCase.class);
        final CheckModelInferenceReadinessUseCase readiness=()->new ModelInferenceReadiness.Ready(new ModelInferenceSession(){});
        final List<RunStructuredPromptCommand> prompts=new ArrayList<>();
        final PaidDayRecommendationCalls calls;
        Fixture(){
            when(admission.admit(eq(OWNER),eq(PaidExtractionOperation.DAY_RECOMMENDATION),any())).thenReturn(paid);
            when(paid.enterProviderBoundary()).thenReturn(boundary);
            when(budgets.reserve(PaidExtractionOperation.DAY_RECOMMENDATION_SEARCH)).thenReturn(new PaidProviderBudgetReservation.Reservation(true,0));
            when(generation.run(any())).thenAnswer(invocation->{
                RunStructuredPromptCommand command=invocation.getArgument(0);prompts.add(command);
                var admitted=(StageAdmissionResult.Granted)coordinator.acquireStage(new StageAdmissionCommand(command.admissionLease(),ProviderStage.GEMINI,System.nanoTime()+command.remainingBudget().toNanos(),()->false));
                try(var permit=admitted.lease()){permit.bindExecutionOwner();permit.recordDispatch(1);permit.complete("SUCCEEDED","NONE");}
                var succeeded=mock(RunStructuredPromptResult.Succeeded.class);when(succeeded.json()).thenReturn(prompts.size()==1?INTERPRETATION:"{\"selections\":[{\"candidateId\":\"p1\",\"reason\":\"조용한 카페\",\"arrivalTime\":null,\"stayMinutes\":null}]}");return succeeded;
            });
            when(embedding.embed(anyList(),any())).thenReturn(new EmbeddingPort.Result(List.of(),null));
            when(search.searchAdmitted(any())).thenAnswer(invocation->{
                NaverRecommendationSearchUseCase.Command c=invocation.getArgument(0);
                var lease=coordinator.requireDayRecommendation(c.admissionId());
                assertThat(lease.route()).isEqualTo(ProviderRoute.DAY_RECOMMENDATION);
                assertThat(c.deadlineNanos()-System.nanoTime()).isBetween(1L,Duration.ofSeconds(8).toNanos());
                var admitted=(StageAdmissionResult.Granted)coordinator.acquireStage(new StageAdmissionCommand(lease,ProviderStage.NAVER_LOCAL,c.deadlineNanos(),()->false));
                try(var permit=admitted.lease()){permit.bindExecutionOwner();permit.recordDispatch(1);permit.complete("SUCCEEDED","NONE");}
                return new NaverRecommendationSearchUseCase.Snapshot(new NaverMapPlaceSearchUseCase.Response("map-search.v3","NAVER_V1",EPOCH,UUID.randomUUID(),"NO_RESULTS",List.of(),null,null),List.of());
            });
            var interpretation=new StructuredPromptProfile("day-recommendation-interpretation","day-itinerary-input-v1","gemini-3.5-flash-lite","interpret","{}",32768);
            var selection=new StructuredPromptProfile("day-recommendation-selection","day-itinerary-input-v1","gemini-3.5-flash-lite","select","{}",32768);
            calls=new PaidDayRecommendationCalls(admission,budgets,coordinator,()->true,readiness,generation,embedding,search,interpretation,selection);
        }
        public void close(){coordinator.close();}
    }
    @Test void oneAdmissionAndOneRequestCoverTwoPromptsOneEmbeddingBatchAndThreeSequentialLocalCalls(){
        try(var f=new Fixture()){
            AdmissionLease lease;
            try(var session=f.calls.open(OWNER,EPOCH,System.nanoTime()+Duration.ofSeconds(30).toNanos())){
                session.interpret("서울 중구 카페","조용한 곳");lease=f.prompts.getFirst().admissionLease();
                session.embed(List.of("query: 카페","query: 조용한 곳"));
                for(int i=0;i<3;i++)session.search("서울 중구 카페");
                assertThatThrownBy(()->session.search("네 번째 검색")).isInstanceOf(RecommendationUseCase.Unavailable.class);
                session.generate(new Generation("카페","조용한 곳","PLACE","서울 중구","10:00","18:00",List.of(new ModelCandidate("p1","실제 카페","서울 중구","CAFE","조용한 카페")),List.of(),Map.of(),Map.of(),List.of()));
                assertThat(f.prompts).hasSize(2).allSatisfy(c->{assertThat(c.admissionLease()).isSameAs(lease);assertThat(c.remainingBudget()).isLessThanOrEqualTo(Duration.ofSeconds(15));
                    assertThat(c.input().text()).doesNotContain(OWNER.toString(),EPOCH.toString(),"selectionProof","website","https://","coordinate");});
            }
            assertThat(lease.isActive()).isFalse();
            assertThatThrownBy(()->f.coordinator.requireDayRecommendation(lease.admissionId())).isInstanceOf(IllegalStateException.class);
            verify(f.admission,times(1)).admit(eq(OWNER),eq(PaidExtractionOperation.DAY_RECOMMENDATION),any());
            verify(f.budgets,times(1)).reserve(PaidExtractionOperation.DAY_RECOMMENDATION_SEARCH);
            verify(f.embedding,times(1)).embed(anyList(),any());verify(f.search,times(3)).searchAdmitted(any());
            verify(f.boundary).close();verify(f.paid).close();
        }
    }
    @Test void noSearchMakesNoLocalReservationAndRemainingDeadlineBoundsEveryPrompt(){
        try(var f=new Fixture();var session=f.calls.open(OWNER,EPOCH,System.nanoTime()+Duration.ofSeconds(2).toNanos())){
            session.interpret("카페","");assertThat(f.prompts.getFirst().remainingBudget()).isLessThanOrEqualTo(Duration.ofSeconds(2));
            verifyNoInteractions(f.budgets,f.search,f.embedding);
        }
    }
    @Test void quotaAndLocalBudgetRejectionAre429WithoutHiddenDispatchOrRetry(){
        try(var f=new Fixture()){
            when(f.admission.admit(any(),any(),any())).thenThrow(new SyncExtractionAdmissionException(SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_USER_QUOTA_EXCEEDED,60));
            assertThatThrownBy(()->f.calls.open(OWNER,EPOCH,Long.MAX_VALUE)).isInstanceOfSatisfying(RecommendationUseCase.Rejected.class,e->assertThat(e.retryAfter()).isEqualTo(60));
            verifyNoInteractions(f.generation,f.embedding,f.search,f.budgets);
        }
        try(var f=new Fixture();var session=f.calls.open(OWNER,EPOCH,System.nanoTime()+Duration.ofSeconds(5).toNanos())){
            when(f.budgets.reserve(any())).thenReturn(new PaidProviderBudgetReservation.Reservation(false,30));
            assertThatThrownBy(()->session.search("서울 카페")).isInstanceOf(RecommendationUseCase.Rejected.class);
            verifyNoInteractions(f.search);verify(f.budgets,times(1)).reserve(any());
        }
    }
    @Test void expiredDeadlineAndMissingInputPolicyCannotReachProviders(){
        try(var f=new Fixture();var session=f.calls.open(OWNER,EPOCH,System.nanoTime()-1)){
            assertThatThrownBy(()->session.interpret("카페","")).isInstanceOf(RecommendationUseCase.Unavailable.class);
            verifyNoInteractions(f.generation,f.embedding,f.search,f.budgets);
        }catch(RecommendationUseCase.Unavailable expected){ /* coordinator may reject before returning a session */ }
        var admission=mock(SyncExtractionAdmission.class);
        var calls=new PaidDayRecommendationCalls(admission,null,null,()->false,null,null,null,null,null,null);
        assertThatThrownBy(()->calls.open(OWNER,EPOCH,Long.MAX_VALUE)).isInstanceOf(RecommendationUseCase.Unavailable.class);
        verifyNoInteractions(admission);
    }
}
