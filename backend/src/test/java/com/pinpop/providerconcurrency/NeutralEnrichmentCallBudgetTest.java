package com.pinpop.providerconcurrency;
import java.time.Duration;
import java.util.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.service.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class NeutralEnrichmentCallBudgetTest {
    static final RequestAdmissionCommand.CallBudgetPolicy POLICY=RequestAdmissionCommand.CallBudgetPolicy.NAVER_DIRECT_ENRICHMENT_V1;
    @Test void naverOneTavilyFiveGeminiTenTotalSixteenAndModelMayFollowNaver(){
        try(var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{})){
            long deadline=System.nanoTime()+Duration.ofMinutes(1).toNanos();
            try(var request=((AdmissionResult.Granted)coordinator.acquireRequest(new RequestAdmissionCommand(ProviderRoute.PLACE_ENRICHMENT,deadline,()->false,POLICY))).lease()){
                dispatch(coordinator,request,ProviderStage.NAVER_DIRECT_HTTP,deadline);
                assertThatThrownBy(()->dispatch(coordinator,request,ProviderStage.NAVER_DIRECT_HTTP,deadline)).isInstanceOf(IllegalStateException.class);
                dispatch(coordinator,request,ProviderStage.GEMINI,deadline);
                for(int i=0;i<5;i++)dispatch(coordinator,request,ProviderStage.TAVILY,deadline);
                assertThatThrownBy(()->dispatch(coordinator,request,ProviderStage.TAVILY,deadline)).isInstanceOf(IllegalStateException.class);
                for(int i=0;i<9;i++)dispatch(coordinator,request,ProviderStage.GEMINI,deadline);
                assertThatThrownBy(()->dispatch(coordinator,request,ProviderStage.GEMINI,deadline)).isInstanceOf(IllegalStateException.class);
            }
        }
    }
    @Test void directStageHasOnlyTwoConcurrentSlots(){
        try(var c=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{})){
            long d=System.nanoTime()+Duration.ofMinutes(1).toNanos();var requests=new ArrayList<AdmissionLease>();var stages=new ArrayList<StageLease>();
            try{
                for(int i=0;i<3;i++)requests.add(((AdmissionResult.Granted)c.acquireRequest(new RequestAdmissionCommand(ProviderRoute.PLACE_ENRICHMENT,d,()->false,POLICY))).lease());
                for(int i=0;i<2;i++)stages.add(((StageAdmissionResult.Granted)c.tryAcquireStage(new StageAdmissionCommand(requests.get(i),ProviderStage.NAVER_DIRECT_HTTP,d,()->false))).lease());
                assertThat(c.tryAcquireStage(new StageAdmissionCommand(requests.get(2),ProviderStage.NAVER_DIRECT_HTTP,d,()->false))).isInstanceOf(StageAdmissionResult.Rejected.class);
            }finally{stages.forEach(StageLease::close);requests.forEach(AdmissionLease::close);}
        }
    }
    @Test void newPolicyCannotBeBorrowedByOtherRoutes(){
        for(var route:ProviderRoute.values())if(route!=ProviderRoute.PLACE_ENRICHMENT)
            assertThatThrownBy(()->new RequestAdmissionCommand(route,Long.MAX_VALUE,()->false,POLICY)).isInstanceOf(IllegalArgumentException.class);
    }
    static void dispatch(ProviderConcurrencyCoordinator c,AdmissionLease r,ProviderStage s,long d){
        try(var stage=((StageAdmissionResult.Granted)c.acquireStage(new StageAdmissionCommand(r,s,d,()->false))).lease()){
            stage.bindExecutionOwner();stage.recordDispatch(1);stage.complete("SUCCEEDED","NONE");
        }
    }
}
