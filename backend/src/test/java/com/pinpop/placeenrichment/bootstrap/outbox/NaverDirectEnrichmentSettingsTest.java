package com.pinpop.placeenrichment.bootstrap.outbox;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.jupiter.api.Assertions.*;

class NaverDirectEnrichmentSettingsTest {
    @Test void defaultsAndMalformedOptionalMetadataCloseOnlyAdditionalCapability() {
        var defaults=new NaverDirectEnrichmentSettings(new MockEnvironment());
        assertFalse(defaults.admissionEnabled());assertFalse(defaults.workerEnabled());assertFalse(defaults.queryEnabled());assertTrue(defaults.profiles().isEmpty());assertTrue(defaults.budget().isEmpty());
        var invalid=new NaverDirectEnrichmentSettings(new MockEnvironment().withProperty("pinpop.place-enrichment.naver-direct-source-profiles","{}").withProperty("pinpop.place-enrichment.naver-direct-budget"," ".repeat(8193)));
        assertTrue(invalid.profiles().isEmpty());assertTrue(invalid.budget().isEmpty());
    }
    @Test void workerKeepsSharedQueueProviderReadinessAndRoleBoundariesStayClosed() {
        var env=new MockEnvironment().withProperty("pinpop.place-enrichment.consumer-enabled","true").withProperty("pinpop.place-enrichment.tavily.enabled","true").withProperty("pinpop.place-enrichment.naver-direct-worker-enabled","true");
        assertDoesNotThrow(()->new PlaceEnrichmentWorkerFlagGuardConfiguration(env));assertTrue(new NaverDirectEnrichmentSettings(env).workerEnabled());
        assertThrows(IllegalStateException.class,()->new PlaceEnrichmentApiFlagGuardConfiguration(env));
        env.withProperty("pinpop.place-enrichment.naver-direct-query-enabled","true");assertThrows(IllegalStateException.class,()->new PlaceEnrichmentWorkerFlagGuardConfiguration(env));
    }
    @Test void legacyWorkerStillRequiresItsProviderAndNewBooleansAreClosed() {
        var env=new MockEnvironment().withProperty("pinpop.place-enrichment.consumer-enabled","true");
        assertThrows(IllegalStateException.class,()->new PlaceEnrichmentWorkerFlagGuardConfiguration(env));
        for(var value:java.util.List.of("1","yes","TRUE"," false "))assertThrows(IllegalStateException.class,()->new NaverDirectEnrichmentSettings(new MockEnvironment().withProperty("pinpop.place-enrichment.naver-direct-query-enabled",value)));
    }
}
