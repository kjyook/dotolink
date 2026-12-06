package com.pinpop.providerconcurrency;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.service.*;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class RecommendationConcurrencyTest {
    AdmissionLease request(BoundedProviderConcurrencyCoordinator c,ProviderRoute route){return ((AdmissionResult.Granted)c.acquireRequest(new RequestAdmissionCommand(route,System.nanoTime()+Duration.ofSeconds(5).toNanos(),()->false))).lease();}
    StageAdmissionResult stage(BoundedProviderConcurrencyCoordinator c,AdmissionLease lease,ProviderStage stage){return c.tryAcquireStage(new StageAdmissionCommand(lease,stage,lease.deadlineNanos(),()->false));}
    @Test void geminiFirstOnlyTwoSequentialCallsAndTwoCombinedConcurrentPermits(){
        try(var c=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,observation->{});
            var a=request(c,ProviderRoute.RECOMMENDATION);var b=request(c,ProviderRoute.RECOMMENDATION_EMBEDDING);var d=request(c,ProviderRoute.RECOMMENDATION)){
            assertThatThrownBy(()->stage(c,a,ProviderStage.APIFY)).isInstanceOf(IllegalStateException.class);
            try(var x=((StageAdmissionResult.Granted)stage(c,a,ProviderStage.GEMINI)).lease();var y=((StageAdmissionResult.Granted)stage(c,b,ProviderStage.GEMINI)).lease()){
                x.recordDispatch(1);y.recordDispatch(1);assertThat(stage(c,d,ProviderStage.GEMINI)).isInstanceOf(StageAdmissionResult.Rejected.class);
            }
            try(var generation=((StageAdmissionResult.Granted)stage(c,a,ProviderStage.GEMINI)).lease()){generation.recordDispatch(1);}
            assertThatThrownBy(()->stage(c,a,ProviderStage.GEMINI)).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(()->stage(c,b,ProviderStage.GEMINI)).isInstanceOf(IllegalStateException.class);
            try(var legacy=request(c,ProviderRoute.PREVIEW)){assertThatThrownBy(()->stage(c,legacy,ProviderStage.GEMINI)).isInstanceOf(IllegalStateException.class);}
        }
    }
}
