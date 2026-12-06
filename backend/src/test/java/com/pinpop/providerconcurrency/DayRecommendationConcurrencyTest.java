package com.pinpop.providerconcurrency;

import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.service.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class DayRecommendationConcurrencyTest {
    @Test void oneLeaseAllowsOnlyThreeGeminiExchangesAndThreeLocalSearchesWithNoOtherProvider(){
        try(var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{})){
            var acquired=coordinator.acquireRequest(new RequestAdmissionCommand(ProviderRoute.DAY_RECOMMENDATION,System.nanoTime()+75_000_000_000L,()->false));
            try(var request=((AdmissionResult.Granted)acquired).lease()){
                exchange(coordinator,request,ProviderStage.GEMINI);
                exchange(coordinator,request,ProviderStage.GEMINI);
                for(int i=0;i<3;i++)exchange(coordinator,request,ProviderStage.NAVER_LOCAL);
                exchange(coordinator,request,ProviderStage.GEMINI);
                for(var stage:new ProviderStage[]{ProviderStage.GEMINI,ProviderStage.NAVER_LOCAL,ProviderStage.NAVER_GEOCODE,ProviderStage.NAVER_SERP_DISCOVERY,ProviderStage.TAVILY,ProviderStage.KAKAO})
                    assertThatThrownBy(()->coordinator.acquireStage(new StageAdmissionCommand(request,stage,request.deadlineNanos(),()->false))).isInstanceOf(IllegalStateException.class);
            }
        }
    }
    private static void exchange(ProviderConcurrencyCoordinator coordinator,AdmissionLease request,ProviderStage stage){
        var admitted=coordinator.acquireStage(new StageAdmissionCommand(request,stage,request.deadlineNanos(),()->false));
        try(var permit=((StageAdmissionResult.Granted)admitted).lease()){permit.bindExecutionOwner();permit.recordDispatch(1);permit.complete("SUCCEEDED","PROVIDER_TERMINAL");}
    }
}
