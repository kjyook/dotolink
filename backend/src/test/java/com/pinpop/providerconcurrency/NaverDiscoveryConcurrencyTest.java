package com.pinpop.providerconcurrency;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.service.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class NaverDiscoveryConcurrencyTest {
    @Test void sourceRequiresCompletedAcquisitionThenPermitsTwoDifferentDiscoveryStagesAndFortyCalls() {
        try (var coordinator = coordinator(); var request = request(coordinator,ProviderRoute.PLACE_RESOLUTION)) {
            assertThatThrownBy(()->coordinator.activateNaverDiscovery(request,NaverDiscoveryMode.SOURCE)).isInstanceOf(IllegalStateException.class);
            try (var apify=stage(coordinator,request,ProviderStage.APIFY)) {
                apify.recordDispatch(1); coordinator.recordCleanupTerminal(request,"SUCCEEDED","NONE");
            }
            coordinator.recordStageBypass(new StageBypassCommand(request,ProviderStage.GEMINI,StageBypassReason.VALIDATED_SOURCE_CONTEXT_CACHE));
            coordinator.activateNaverDiscovery(request,NaverDiscoveryMode.SOURCE);
            for (int entry=0;entry<10;entry++) {
                try (var local=stage(coordinator,request,ProviderStage.NAVER_LOCAL);
                     var serp=stage(coordinator,request,ProviderStage.NAVER_SERP_DISCOVERY)) {
                    assertThatThrownBy(()->stage(coordinator,request,ProviderStage.NAVER_SERP_DISCOVERY)).isInstanceOf(IllegalStateException.class);
                    local.recordDispatch(1); serp.recordDispatch(1);
                    assertThatThrownBy(()->local.recordDispatch(1)).isInstanceOf(IllegalStateException.class);
                }
                for(int child=0;child<2;child++)try(var local=stage(coordinator,request,ProviderStage.NAVER_LOCAL)){local.recordDispatch(1);}
                assertThatThrownBy(()->stage(coordinator,request,ProviderStage.NAVER_GEOCODE)).isInstanceOf(IllegalStateException.class);
            }
            assertThatThrownBy(()->stage(coordinator,request,ProviderStage.NAVER_LOCAL)).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(()->stage(coordinator,request,ProviderStage.NAVER_SERP_DISCOVERY)).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(()->stage(coordinator,request,ProviderStage.KAKAO)).isInstanceOf(IllegalStateException.class);
        }
    }
    @Test void processLimitsAreLocalFourGeocodeTwoAndSerpTwo() {
        for (ProviderStage kind : List.of(ProviderStage.NAVER_LOCAL,ProviderStage.NAVER_GEOCODE,ProviderStage.NAVER_SERP_DISCOVERY)) {
            try (var coordinator=coordinator()) {
                var requests=new ArrayList<AdmissionLease>(); var permits=new ArrayList<StageLease>();
                int cap=kind==ProviderStage.NAVER_LOCAL?4:2;
                try {
                    for (int i=0;i<cap+1;i++) {
                        var request=request(coordinator,kind==ProviderStage.NAVER_SERP_DISCOVERY?ProviderRoute.PLACE_RESOLUTION:ProviderRoute.MAP_PLACE_SEARCH);
                        requests.add(request);
                        if(kind==ProviderStage.NAVER_SERP_DISCOVERY) {
                            try(var apify=stage(coordinator,request,ProviderStage.APIFY)) { apify.recordDispatch(1); coordinator.recordCleanupTerminal(request,"SUCCEEDED","NONE"); }
                            coordinator.recordStageBypass(new StageBypassCommand(request,ProviderStage.GEMINI,StageBypassReason.VALIDATED_SOURCE_CONTEXT_CACHE));
                        }
                        coordinator.activateNaverDiscovery(request,kind==ProviderStage.NAVER_SERP_DISCOVERY?NaverDiscoveryMode.SOURCE:NaverDiscoveryMode.MAP);
                        var result=coordinator.tryAcquireStage(command(request,kind));
                        if(i<cap) permits.add(((StageAdmissionResult.Granted)result).lease());
                        else assertThat(result).isEqualTo(new StageAdmissionResult.Rejected(AdmissionOutcome.QUEUE_FULL));
                    }
                } finally { permits.forEach(StageLease::close); requests.forEach(AdmissionLease::close); }
            }
        }
    }
    @Test void mapManualAndFocusHaveClosedCallPlansAndCannotBeReactivated() {
        for(NaverDiscoveryMode mode:List.of(NaverDiscoveryMode.MAP,NaverDiscoveryMode.MANUAL,NaverDiscoveryMode.ADDRESS_FOCUS)) {
            try(var coordinator=coordinator();var request=request(coordinator,mode==NaverDiscoveryMode.MANUAL?ProviderRoute.MANUAL_PLACE_SEARCH:ProviderRoute.MAP_PLACE_SEARCH)) {
                coordinator.activateNaverDiscovery(request,mode);
                assertThatThrownBy(()->coordinator.activateNaverDiscovery(request,mode)).isInstanceOf(IllegalStateException.class);
                assertThatThrownBy(()->stage(coordinator,request,ProviderStage.NAVER_SERP_DISCOVERY)).isInstanceOf(IllegalStateException.class);
                ProviderStage first=mode==NaverDiscoveryMode.ADDRESS_FOCUS?ProviderStage.NAVER_GEOCODE:ProviderStage.NAVER_LOCAL;
                try(var permit=stage(coordinator,request,first)) { permit.recordDispatch(1); }
                assertThatThrownBy(()->stage(coordinator,request,first)).isInstanceOf(IllegalStateException.class);
                if(mode==NaverDiscoveryMode.MAP)try(var geo=stage(coordinator,request,ProviderStage.NAVER_GEOCODE)){geo.recordDispatch(1);}
                else assertThatThrownBy(()->stage(coordinator,request,first==ProviderStage.NAVER_LOCAL?ProviderStage.NAVER_GEOCODE:ProviderStage.NAVER_LOCAL)).isInstanceOf(IllegalStateException.class);
            }
        }
    }
    @Test void legacyRequestsAndForeignCoordinatorLeasesCannotAcquireNewCapabilities() {
        try(var first=coordinator();var second=coordinator();var request=request(first,ProviderRoute.MAP_PLACE_SEARCH)) {
            assertThatThrownBy(()->stage(first,request,ProviderStage.NAVER_LOCAL)).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(()->second.activateNaverDiscovery(request,NaverDiscoveryMode.MAP)).isInstanceOf(IllegalArgumentException.class);
            try(var legacy=stage(first,request,ProviderStage.KAKAO)) {legacy.recordDispatch(1);}
            assertThatThrownBy(()->first.activateNaverDiscovery(request,NaverDiscoveryMode.MAP)).isInstanceOf(IllegalStateException.class);
        }
    }
    static BoundedProviderConcurrencyCoordinator coordinator(){return new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{});}
    static AdmissionLease request(ProviderConcurrencyCoordinator c,ProviderRoute route){return ((AdmissionResult.Granted)c.acquireRequest(new RequestAdmissionCommand(route,System.nanoTime()+5_000_000_000L,()->false))).lease();}
    static StageAdmissionCommand command(AdmissionLease request,ProviderStage stage){return new StageAdmissionCommand(request,stage,System.nanoTime()+5_000_000_000L,()->false);}
    static StageLease stage(ProviderConcurrencyCoordinator c,AdmissionLease request,ProviderStage stage){return ((StageAdmissionResult.Granted)c.tryAcquireStage(command(request,stage))).lease();}
}
