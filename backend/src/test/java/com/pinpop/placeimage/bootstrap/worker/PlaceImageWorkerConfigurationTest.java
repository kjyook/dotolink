package com.pinpop.placeimage.bootstrap.worker;

import com.pinpop.placeimage.application.port.in.*;
import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.bootstrap.query.PlaceImageQueryConfiguration;
import com.pinpop.providerconcurrency.bootstrap.WorkerResourceBootstrapConfiguration;
import java.net.URI;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlaceImageWorkerConfigurationTest {
    ApplicationContextRunner context(String profile) {
        return new ApplicationContextRunner().withInitializer(c->c.getEnvironment().setActiveProfiles(profile))
            .withUserConfiguration(WorkerResourceBootstrapConfiguration.class,PlaceImageWorkerConfiguration.class,PlaceImageQueryConfiguration.class);
    }
    @Test void defaultOffHasNoImageBeansOrDatabaseWorkInEitherRole() {
        for(String role:List.of("worker","api")) {
            var jdbc=mock(JdbcClient.class);
            context(role).withBean(JdbcClient.class,()->jdbc).run(c->{
                assertThat(c).hasNotFailed().doesNotHaveBean(PlaceImageCollectionUseCase.class)
                    .doesNotHaveBean(PlaceImageQueryUseCase.class).doesNotHaveBean(PlaceImageReadiness.class);
                verifyNoInteractions(jdbc);
            });
        }
    }
    @Test void incompleteImageConfigurationDisablesOnlyTheOptionalWorkerCapability() {
        var jdbc=mock(JdbcClient.class);
        context("worker").withPropertyValues("pinpop.place-images.collection-enabled=true")
            .withBean(JdbcClient.class,()->jdbc).run(c->{
                assertThat(c).hasNotFailed().hasSingleBean(PlaceImageCollectionUseCase.class).doesNotHaveBean(PlaceImageQueryUseCase.class);
                assertThat(c.getBean(PlaceImageReadiness.class).isReady()).isFalse();verifyNoInteractions(jdbc);
            });
    }
    @Test void queryRoleDoesNotConstructCollectionResourcesAndMissingDatabaseIsOptional() {
        context("api").withPropertyValues("pinpop.place-images.collection-enabled=true","pinpop.place-images.query-enabled=true").run(c->{
            assertThat(c).hasNotFailed().doesNotHaveBean(PlaceImageCollectionUseCase.class).hasSingleBean(PlaceImageQueryUseCase.class);
            assertThat(c.getBean(PlaceImageReadiness.class).isReady()).isFalse();
            assertThatThrownBy(()->c.getBean(PlaceImageQueryUseCase.class).current(List.of(UUID.randomUUID()))).isInstanceOf(ImageFailure.class);
        });
        context("worker").withPropertyValues("pinpop.place-images.query-enabled=true").run(c->{
            assertThat(c).hasNotFailed().doesNotHaveBean(PlaceImageQueryUseCase.class).doesNotHaveBean(PlaceImageCollectionUseCase.class);
        });
    }
    @Test void validWorkerCompositionDoesNotResolveCloudCredentialsOrProbeDatabaseUntilAsked() {
        var jdbc=mock(JdbcClient.class);var tx=mock(JdbcTransactionManager.class);
        when(tx.getTransaction(any())).thenAnswer(call->new org.springframework.transaction.support.SimpleTransactionStatus());
        context("worker").withPropertyValues("pinpop.place-images.collection-enabled=true",
            "pinpop.place-images.bucket=pinpop-synthetic-images","pinpop.place-images.region=ap-northeast-2")
            .withBean(JdbcClient.class,()->jdbc).withBean(JdbcTransactionManager.class,()->tx).run(c->{
                assertThat(c).hasNotFailed().hasSingleBean(PlaceImageWorkerRuntime.class);
                verifyNoInteractions(jdbc);verify(tx,never()).getTransaction(any());verify(tx,never()).commit(any());verify(tx,never()).rollback(any());
                assertThat(c.getBean(PlaceImageReadiness.class).isReady()).isFalse();
                verify(jdbc).sql(anyString());
            });
    }
    @Test void onePreRegisteredTestRuntimeSuppressesOnlyTheProductionS3Binding() {
        var supplied=PlaceImageWorkerRuntime.disabled(); var jdbc=mock(JdbcClient.class);
        context("worker").withPropertyValues("pinpop.place-images.collection-enabled=true",
            "pinpop.place-images.bucket=pinpop-synthetic-images","pinpop.place-images.region=ap-northeast-2")
            .withBean(PlaceImageWorkerRuntime.class,()->supplied).withBean(JdbcClient.class,()->jdbc).run(c->{
                assertThat(c).hasNotFailed().hasSingleBean(PlaceImageWorkerRuntime.class);
                assertThat(c.getBean(PlaceImageWorkerRuntime.class)).isSameAs(supplied);
                verifyNoInteractions(jdbc);
            });
        assertThat(supplied.isReady()).isFalse();
    }
    @Test void shutdownAndCollectionFailureAlwaysReleaseCandidatesAndResources() {
        var closed=new AtomicInteger();
        PlaceImageCollectionUseCase failing=(p,d,c)->{throw new IllegalStateException("private-fixture-value");};
        var runtime=new PlaceImageWorkerRuntime(failing,()->true,closed::incrementAndGet,closed::incrementAndGet);
        var candidate=new PlaceImages.Candidate(URI.create("https://images.example.org/photo?secret=fixture"),URI.create("https://source.example.org/page"),PlaceImages.Path.BODY,1);
        assertThatThrownBy(()->runtime.collect(UUID.randomUUID(),UUID.randomUUID(),List.of(candidate))).isInstanceOf(IllegalStateException.class);
        assertThat(candidate.image()).isNull();assertThat(candidate.sourcePage()).isNull();
        runtime.close();assertThat(closed).hasValue(2);assertThat(runtime.isReady()).isFalse();
        assertThat(runtime.collect(UUID.randomUUID(),UUID.randomUUID(),List.of()).status()).isEqualTo(PlaceImages.Status.SKIPPED);
    }
    @Test void metricTagsAreClosedAndMeasurementsDoNotClaimUnknownTransferVolume() {
        var registry=new SimpleMeterRegistry();
        try {
            var event=new ImageCollectionObserver.Event(ImageCollectionObserver.Basis.PAGE_IMAGES,ImageCollectionObserver.Outcome.FAILED,
                ImageCollectionObserver.Reason.PERSISTENCE,8,2,3,0,100,1,50,1,Duration.ofMillis(250),
                Map.of(ImageCollectionObserver.Reason.METADATA_EXCLUDED,2,ImageCollectionObserver.Reason.PERSISTENCE,1));
            new PlaceImageMetrics(registry).record(event);
            assertThat(registry.get("pinpop.place.images.download.measured.bytes").counter().count()).isEqualTo(100);
            assertThat(registry.get("pinpop.place.images.download.unmeasured.attempts").counter().count()).isEqualTo(1);
            assertThat(registry.get("pinpop.place.images.upload.confirmed.bytes").counter().count()).isEqualTo(50);
            assertThat(registry.get("pinpop.place.images.upload.unconfirmed.attempts").counter().count()).isEqualTo(1);
            assertThat(registry.getMeters()).allSatisfy(m->assertThat(m.getId().getTags()).allSatisfy(t->
                assertThat(t.getKey()).isIn("policy","basis","outcome","reason")));
        } finally { registry.close(); }
    }
}
