package com.pinpop.placeenrichment.bootstrap.outbox;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.*;
class NaverDirectRuntimeFlagTest {
    @Test void sharedWorkerRetainsLegacyProviderReadinessWhileApiOwnsOnlyAdmissionAndQuery(){
        var worker=new MockEnvironment().withProperty("pinpop.place-enrichment.consumer-enabled","true").withProperty("pinpop.place-enrichment.naver-direct-worker-enabled","true");
        assertThatThrownBy(()->new PlaceEnrichmentWorkerFlagGuardConfiguration(worker)).isInstanceOf(IllegalStateException.class);
        worker.withProperty("pinpop.place-enrichment.tavily.enabled","true");
        assertThatCode(()->new PlaceEnrichmentWorkerFlagGuardConfiguration(worker)).doesNotThrowAnyException();
        assertThatThrownBy(()->new PlaceEnrichmentApiFlagGuardConfiguration(worker)).isInstanceOf(IllegalStateException.class);
        var api=new MockEnvironment().withProperty("pinpop.place-enrichment.scheduling-enabled","true").withProperty("pinpop.place-enrichment.naver-direct-admission-enabled","true").withProperty("pinpop.place-enrichment.naver-direct-query-enabled","true");
        assertThatCode(()->new PlaceEnrichmentApiFlagGuardConfiguration(api)).doesNotThrowAnyException();assertThatThrownBy(()->new PlaceEnrichmentWorkerFlagGuardConfiguration(api)).isInstanceOf(IllegalStateException.class);
        assertThat(PlaceEnrichmentFeatureFlags.from(new MockEnvironment()).naverDirectQuery()).isFalse();
    }
    @Test void directWorkerRequiresConsumerAndNewFlagsUseExactBooleanGrammar(){
        for(String value:java.util.List.of("TRUE","1"," true"))assertThatThrownBy(()->PlaceEnrichmentFeatureFlags.from(new MockEnvironment().withProperty("pinpop.place-enrichment.naver-direct-worker-enabled",value))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->new PlaceEnrichmentWorkerFlagGuardConfiguration(new MockEnvironment().withProperty("pinpop.place-enrichment.naver-direct-worker-enabled","true"))).isInstanceOf(IllegalStateException.class);
    }
}
