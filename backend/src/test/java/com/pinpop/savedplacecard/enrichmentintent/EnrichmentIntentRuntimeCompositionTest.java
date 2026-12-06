package com.pinpop.savedplacecard.enrichmentintent;

import com.pinpop.savedplacecard.bootstrap.enrichmentintent.EnrichmentIntentConfiguration;
import com.pinpop.savedplacecard.application.service.enrichmentintent.EnrichmentIntentService;
import com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase;
import com.pinpop.savedplacecard.worker.enrichmentintent.EnrichmentIntentPollingTask;
import com.pinpop.placeresolution.bootstrap.NaverBookmarkImportBootstrapConfiguration;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.TryScheduleSharedEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentJobOutcomesUseCase;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class EnrichmentIntentRuntimeCompositionTest {
    @Test void defaultOffWorkerCreatesNeitherAuthorityNorIntentGraph(){
        try(var c=context("worker",false,false,false)){
            assertThat(c.getBeansOfType(EnrichmentIntentPollingTask.class)).isEmpty();assertThat(c.getBeansOfType(EnrichmentIntentService.class)).isEmpty();assertThat(c.getBeansOfType(NeutralPlaceAccessUseCase.class)).isEmpty();
        }
    }
    @Test void enrichmentOnlyWorkerComposesOneDbOnlyAuthorityAndPollerInEitherRegistrationOrder(){
        for(boolean reverse:new boolean[]{false,true})try(var c=context("worker",true,false,reverse)){
            assertThat(c.getBeansOfType(EnrichmentIntentPollingTask.class)).hasSize(1);assertThat(c.getBeansOfType(EnrichmentIntentService.class)).hasSize(1);
            assertThat(c.getBeansOfType(NeutralPlaceAccessUseCase.class)).hasSize(1);assertThat(c.getBean(NeutralPlaceAccessUseCase.class)).isInstanceOf(com.pinpop.placeresolution.application.service.NeutralPlaceAccessService.class);
            assertThat(c.getBeansOfType(com.pinpop.placeresolution.application.service.NaverDiscoveryDispatcher.class)).isEmpty();
            assertThat(c.getBeansOfType(com.pinpop.extraction.infrastructure.apify.ApifyHttpTransport.class)).isEmpty();
            verifyNoInteractions(c.getBean(TryScheduleSharedEnrichmentUseCase.class),c.getBean(ReadSharedEnrichmentJobOutcomesUseCase.class),c.getBean(DataSource.class));
        }
    }
    @Test void extractionEnabledWorkerReusesExistingAuthorityWithoutAddingAnotherBean(){
        try(var c=context("worker",true,true,false)){
            assertThat(c.getBeansOfType(NeutralPlaceAccessUseCase.class)).hasSize(1);assertThat(c.containsBean("bookmarkWorkerPlaceAccess")).isFalse();assertThat(c.getBeansOfType(EnrichmentIntentPollingTask.class)).hasSize(1);
        }
    }
    @Test void apiAndDefaultProfileNeverStartTheWorkerEvenWithItsFlagEnabled(){
        for(String profile:new String[]{"api",""})try(var c=context(profile,true,false,false)){
            assertThat(c.getBeansOfType(EnrichmentIntentService.class)).hasSize(1);assertThat(c.getBeansOfType(EnrichmentIntentPollingTask.class)).isEmpty();
        }
    }
    @Test void apiReadsBookmarkImportFlagsFromComposeEnvironment(){
        var properties = new SystemEnvironmentPropertySource("composeApi", Map.of(
                "PINPOP_NAVER_BOOKMARK_IMPORT_ENABLED", "true",
                "PINPOP_NAVER_BOOKMARK_IMPORT_POLICY_REVISION", "fixture.v1",
                "PINPOP_SAVED_PLACE_CARD_ENRICHMENT_INTENTS_QUERY_ENABLED", "true"));
        try (var c = context("api", false, false, false)) {
            var environment = c.getEnvironment();
            environment.getPropertySources().addFirst(properties);
            assertThat(environment.getProperty("pinpop.naver-bookmark-import.enabled", Boolean.class)).isTrue();
            assertThat(environment.getProperty("pinpop.naver-bookmark-import.policy-revision")).isEqualTo("fixture.v1");
            assertThat(environment.getProperty("pinpop.saved-place-card.enrichment-intents.query-enabled", Boolean.class)).isTrue();
            assertThat(c.getBeansOfType(EnrichmentIntentPollingTask.class)).isEmpty();
        }
    }
    private AnnotationConfigApplicationContext context(String profile,boolean enabled,boolean extraction,boolean reverse){
        var c=new AnnotationConfigApplicationContext();if(!profile.isEmpty())c.getEnvironment().setActiveProfiles(profile);
        c.registerBean(io.micrometer.core.instrument.MeterRegistry.class,io.micrometer.core.instrument.simple.SimpleMeterRegistry::new);
        c.getEnvironment().getPropertySources().addFirst(new SystemEnvironmentPropertySource("composeWorker", Map.of(
                "PINPOP_SAVED_PLACE_CARD_ENRICHMENT_INTENTS_DRAINER_ENABLED", Boolean.toString(enabled))));
        c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("synthetic",Map.of(
            "pinpop.extraction-jobs.enabled",extraction,"pinpop.extraction-jobs.worker-enabled",extraction)));
        DataSource source=mock(DataSource.class);c.registerBean(DataSource.class,()->source);
        c.registerBean(JdbcTransactionManager.class,()->new JdbcTransactionManager(source));c.registerBean(JdbcClient.class,()->JdbcClient.create(source));
        c.registerBean(TryScheduleSharedEnrichmentUseCase.class,()->mock(TryScheduleSharedEnrichmentUseCase.class));
        c.registerBean(ReadSharedEnrichmentJobOutcomesUseCase.class,()->mock(ReadSharedEnrichmentJobOutcomesUseCase.class));
        c.registerBean(SaveNaverMapPlaceUseCase.class,()->mock(SaveNaverMapPlaceUseCase.class));
        if(extraction||!profile.equals("worker"))c.registerBean(NeutralPlaceAccessUseCase.class,()->mock(NeutralPlaceAccessUseCase.class));
        if(reverse)c.register(NaverBookmarkImportBootstrapConfiguration.WorkerAuthority.class,EnrichmentIntentConfiguration.WorkerEntry.class,EnrichmentIntentConfiguration.ApiEntry.class);
        else c.register(EnrichmentIntentConfiguration.ApiEntry.class,EnrichmentIntentConfiguration.WorkerEntry.class,NaverBookmarkImportBootstrapConfiguration.WorkerAuthority.class);
        try{c.refresh();return c;}catch(RuntimeException|Error e){c.close();throw e;}
    }
}
