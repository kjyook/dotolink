package com.pinpop.placeenrichment.bootstrap.neutral;

import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.bootstrap.outbox.*;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.infrastructure.persistence.SharedEnrichmentJsonCodec;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeferredEnrichmentCompositionTest {
    @Test void actualDevComposeStageProjectionPreservesWorkerGuardAndDurableAdmission() throws Exception {
        // host-runtime-tests.py independently renders real Compose and compares every stage
        // against this fixture; it is the boundary between Python deployment and Java flags.
        var environments = devWorkerEnvironments();
        assertThat(environments).hasSize(7);
        for (var entry : environments.entrySet()) {
            var environment = devEnvironment(entry.getValue());
            assertThatCode(() -> new PlaceEnrichmentWorkerFlagGuardConfiguration(environment))
                    .as(entry.getKey()).doesNotThrowAnyException();
            var settings = new SharedEnrichmentSettings(environment);
            assertThat(settings.admissionEnabled()).as(entry.getKey()).isFalse();
            assertThat(settings.deferredAdmissionEnabled()).as(entry.getKey())
                    .isEqualTo(entry.getKey().equals("active"));
        }
        var active = devEnvironment(environments.get("active"));
        for (boolean produceV2 : new boolean[] {true, false}) {
            active.withProperty("pinpop.shared-place-enrichment.deferred-v2-enabled", Boolean.toString(produceV2));
            assertThatCode(() -> new PlaceEnrichmentWorkerFlagGuardConfiguration(active)).doesNotThrowAnyException();
            assertThat(new SharedEnrichmentSettings(active).deferredAdmissionEnabled()).isTrue();
        }
        active.withProperty("pinpop.shared-place-enrichment.policy", "{}");
        assertThat(new SharedEnrichmentSettings(active).deferredAdmissionEnabled()).isFalse();
    }

    @Test void devDrainerNeverAuthorizesApiAdmissionFlagsOnWorker() throws Exception {
        for (String flag : List.of("PINPOP_PLACE_ENRICHMENT_SCHEDULING_ENABLED",
                "PINPOP_PLACE_ENRICHMENT_NAVER_DIRECT_ADMISSION_ENABLED")) {
            var flags = new HashMap<>(devWorkerEnvironments().get("active"));
            flags.put(flag, "true");
            assertThatThrownBy(() -> new PlaceEnrichmentWorkerFlagGuardConfiguration(devEnvironment(flags)))
                    .as(flag).isInstanceOf(IllegalStateException.class);
        }
    }

    private Map<String, Map<String, Object>> devWorkerEnvironments() throws Exception {
        var result = new HashMap<String, Map<String, Object>>();
        try (var stream = getClass().getResourceAsStream("/enrichment-intent-capacity/dev-worker-environment.json")) {
            var root = tools.jackson.databind.json.JsonMapper.builder().build().readTree(stream);
            for (var stage : root.properties()) {
                var values = new HashMap<String, Object>();
                stage.getValue().properties().forEach(value -> values.put(value.getKey(), value.getValue().asString()));
                result.put(stage.getKey(), values);
            }
        }
        return result;
    }

    private MockEnvironment devEnvironment(Map<String, Object> values) {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("worker");
        environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource("devComposeWorker", values));
        var retention = new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.NONE, null, null);
        var input = new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED, false, null, retention);
        var collect = new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED, true, null, retention);
        var policy = new SharedUsePolicy(input, List.of(
                new SharedEnrichmentSourceProfile(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML, collect, collect),
                new SharedEnrichmentSourceProfile(EnrichmentSourceProfile.Source.TAVILY_WEB, collect, collect)));
        return environment.withProperty("pinpop.shared-place-enrichment.policy", new SharedEnrichmentJsonCodec().writePolicy(policy));
    }

    @Test void actualApiFactoryForwardsDurableAcceptanceAndReplayWithoutSchedulingAJob(){
        var store=mock(SharedEnrichmentStore.class);var config=mock(SharedEnrichmentConfiguration.class);
        var root=mock(SharedEnrichmentStore.Root.class);var quota=mock(NeutralEnrichmentAdmissionPort.class);
        var beans=new DefaultListableBeanFactory();var request=new ScheduleSharedEnrichmentUseCase.Request(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),"a".repeat(64));
        when(root.incarnation()).thenReturn(UUID.randomUUID());
        when(store.root(request.epoch(),request.publicPlaceId(),true)).thenReturn(Optional.of(root));
        when(store.receipt(request)).thenReturn(Optional.empty());
        var api=new NeutralEnrichmentPersistenceConfiguration.Composition(){}.scheduleSharedEnrichment(
            store,config,beans.getBeanProvider(ReadSharedPlaceInputUseCase.class),quota,SharedEnrichmentTelemetry.noop());
        var acceptance=api.recordDeferredAcceptance(request);
        assertThat(acceptance.decision()).isEqualTo("SCHEDULED");assertThat(acceptance.cardId()).isEqualTo(request.cardId());
        verify(store).recordReceipt(request,acceptance,null,false);verifyNoInteractions(config,quota);
        api.deferredReceipt(request);verify(store,times(2)).receipt(request);
        verify(store,never()).scheduleDeferred(any(),anyList(),any(),anyBoolean());
    }
    @Test void deferredProducerRequiresRoleCapabilitiesButPausedWorkerIsAllowed(){
        var empty=new MockEnvironment();
        assertThatCode(()->new PlaceEnrichmentApiFlagGuardConfiguration(empty)).doesNotThrowAnyException();
        assertThatCode(()->new PlaceEnrichmentWorkerFlagGuardConfiguration(empty)).doesNotThrowAnyException();
        var api=new MockEnvironment().withProperty("pinpop.shared-place-enrichment.deferred-v2-enabled","true");
        assertThatThrownBy(()->new PlaceEnrichmentApiFlagGuardConfiguration(api)).isInstanceOf(IllegalStateException.class);
        api.withProperty("pinpop.shared-place-enrichment.enabled","true");
        assertThatThrownBy(()->new PlaceEnrichmentApiFlagGuardConfiguration(api)).isInstanceOf(IllegalStateException.class);
        api.withProperty("pinpop.saved-place-card.enrichment-intents.query-enabled","true");
        assertThatCode(()->new PlaceEnrichmentApiFlagGuardConfiguration(api)).doesNotThrowAnyException();
        var worker=new MockEnvironment().withProperty("pinpop.shared-place-enrichment.deferred-v2-enabled","true")
            .withProperty("pinpop.shared-place-enrichment.enabled","true");
        assertThatCode(()->new PlaceEnrichmentWorkerFlagGuardConfiguration(worker)).doesNotThrowAnyException();
        worker.withProperty("pinpop.place-enrichment.consumer-enabled","true").withProperty("pinpop.place-enrichment.tavily.enabled","true");
        assertThatThrownBy(()->new PlaceEnrichmentWorkerFlagGuardConfiguration(worker)).isInstanceOf(IllegalStateException.class);
        worker.withProperty("pinpop.saved-place-card.enrichment-intents.drainer-enabled","true");
        assertThatCode(()->new PlaceEnrichmentWorkerFlagGuardConfiguration(worker)).doesNotThrowAnyException();
    }
}
