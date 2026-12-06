package com.pinpop.runtime.isolation;

import com.pinpop.extractionocr.application.port.out.CpuImageOcr;
import com.pinpop.extractionocr.bootstrap.ExtractionOcrConfiguration;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase;
import com.pinpop.placeimage.bootstrap.worker.PlaceImageWorkerConfiguration;
import com.pinpop.placeimage.bootstrap.worker.PlaceImageWorkerRuntime;
import com.pinpop.placeimage.bootstrap.worker.SharedImageWorkerConfiguration;
import com.pinpop.providerconcurrency.application.port.in.EnrichmentWorkerCapacity;
import com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.bootstrap.WorkerResourceBootstrapConfiguration;
import com.pinpop.providerconcurrency.bootstrap.ApiEnrichmentCapacityConfiguration;
import com.pinpop.runtime.bootstrap.RuntimeRoleEnvironmentPostProcessor;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

class WorkerImageCapacityCompositionTest {
    @TempDir Path images;

    @Test void allProductionCodecAndOcrBindingsShareOneGovernorWithoutAProviderPipeline() throws Exception {
        try (var context = worker()) {
            context.register(PlaceImageWorkerConfiguration.class, SharedImageWorkerConfiguration.class, ExtractionOcrConfiguration.class);
            context.registerBean(JdbcClient.class, () -> mock(JdbcClient.class));
            context.registerBean(JdbcTransactionManager.class, () -> mock(JdbcTransactionManager.class));
            context.refresh();
            var capacity = context.getBean(ImageResourceCapacity.class);
            assertThat(context.getBeansOfType(ImageResourceCapacity.class)).hasSize(1);
            assertThat(context.getBeansOfType(ProviderConcurrencyCoordinator.class)).isEmpty();
            assertThat(context.getBean(EnrichmentWorkerCapacity.class)).isEqualTo(EnrichmentWorkerCapacity.BALANCED);
            for (Object runtime : List.of(context.getBean(PlaceImageWorkerRuntime.class), context.getBean(SharedPlaceImageWorkerUseCase.class))) {
                Object codec = ReflectionTestUtils.getField(runtime, "codec");
                assertThat(codec).isNotNull();
                Object bridge = ReflectionTestUtils.getField(codec, "processCapacity");
                assertThat(ReflectionTestUtils.getField(bridge, "capacity")).isSameAs(capacity);
            }
            Object ocrBridge = ReflectionTestUtils.getField(context.getBean(CpuImageOcr.class), "capacity");
            assertThat(ReflectionTestUtils.getField(ocrBridge, "capacity")).isSameAs(capacity);
        }
    }

    @Test void imageOnlyAndOcrOnlyWorkersHaveTheSameResourceCapability() throws Exception {
        for (Class<?> configuration : List.of(SharedImageWorkerConfiguration.class, ExtractionOcrConfiguration.class)) {
            try (var context = worker()) {
                context.register(configuration);
                context.refresh();
                assertThat(context.getBeansOfType(ImageResourceCapacity.class)).hasSize(1);
                if (configuration == ExtractionOcrConfiguration.class) assertThat(context.getBean(CpuImageOcr.class)).isNotNull();
                else assertThat(context.getBean(SharedPlaceImageWorkerUseCase.class).ready()).isTrue();
            }
        }
    }

    @Test void invalidOrNonWorkerBalancedProfileFailsEvenWhenAllProviderGraphsAreAbsent() throws Exception {
        for (String profile : List.of("api", "local", "")) {
            try (var context = new AnnotationConfigApplicationContext()) {
                if (!profile.isEmpty()) context.getEnvironment().setActiveProfiles(profile);
                TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context, "pinpop.enrichment-worker.capacity-profile=balanced");
                context.register(WorkerResourceBootstrapConfiguration.class, ApiEnrichmentCapacityConfiguration.class);
                assertThatThrownBy(context::refresh).hasMessageContaining("isolated Worker");
            }
        }
        for (String value : List.of("BALANCED", "", "fast", "balanced ")) {
            try (var context = worker()) {
                TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context, "pinpop.enrichment-worker.capacity-profile=" + value);
                assertThatThrownBy(context::refresh).hasMessageContaining("capacity profile");
            }
        }
    }

    @Test void apiPreflightDoesNotCreateWorkerCapacityAndRejectsUnknownProfiles() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("api");
            context.register(WorkerResourceBootstrapConfiguration.class, ApiEnrichmentCapacityConfiguration.class);
            context.refresh();
            assertThat(context.getBeansOfType(ImageResourceCapacity.class)).isEmpty();
            assertThat(context.getBeansOfType(ProviderConcurrencyCoordinator.class)).isEmpty();
        }
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("api");
            TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,"pinpop.enrichment-worker.capacity-profile=unexpected");
            context.register(ApiEnrichmentCapacityConfiguration.class);
            assertThatThrownBy(context::refresh).hasMessageContaining("unknown enrichment Worker capacity profile");
        }
        var environment = new org.springframework.core.env.StandardEnvironment();
        environment.setActiveProfiles("api","worker");
        assertThatThrownBy(() -> new RuntimeRoleEnvironmentPostProcessor().postProcessEnvironment(environment,new org.springframework.boot.SpringApplication()))
                .hasMessageContaining("exactly one runtime role");
    }

    private AnnotationConfigApplicationContext worker() throws java.io.IOException {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles("worker", "local-compose");
        TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,
                "pinpop.enrichment-worker.capacity-profile=balanced", "pinpop.place-images.collection-enabled=true",
                "pinpop.place-images.bucket=fixture-images", "pinpop.place-images.region=ap-northeast-2",
                "PINPOP_SHARED_IMAGE_STORAGE_MODE=LOCAL_VOLUME", "PINPOP_SHARED_LOCAL_DEVELOPER_ENABLED=true",
                "PINPOP_SHARED_LOCAL_IMAGE_DIRECTORY=" + images.toRealPath());
        context.register(WorkerResourceBootstrapConfiguration.class);
        return context;
    }
}
