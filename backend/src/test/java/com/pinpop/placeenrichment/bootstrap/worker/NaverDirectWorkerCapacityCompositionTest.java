package com.pinpop.placeenrichment.bootstrap.worker;

import com.pinpop.placeenrichment.application.port.out.DirectPlaceEvidencePort;
import com.pinpop.placeenrichment.application.port.out.DirectPlaceObservationPort;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.bootstrap.neutral.NaverDirectEnrichmentWorkerConfiguration;
import com.pinpop.placeenrichment.infrastructure.naver.NaverPublicHttpTransport;
import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

class NaverDirectWorkerCapacityCompositionTest {
    @Test void bothProductionAdaptersShareTheSelectedPhysicalTransportAndBoundedExecutor() throws Exception {
        for (String profile : List.of("standard", "balanced", "dev-balanced")) {
            int limit = profile.equals("standard") ? 2 : profile.equals("dev-balanced") ? 8 : 4;
            try (var context = new AnnotationConfigApplicationContext()) {
                context.getEnvironment().setActiveProfiles("worker");
                TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,
                        "pinpop.place-enrichment.naver-direct-worker-enabled=true",
                        "pinpop.enrichment-worker.capacity-profile=" + profile);
                context.registerBean(NeutralEnrichmentConfigurationPort.class, () -> mock(NeutralEnrichmentConfigurationPort.class));
                context.registerBean(NeutralEnrichmentJobPort.class, () -> mock(NeutralEnrichmentJobPort.class));
                context.registerBean(NeutralEnrichmentResultPort.class, () -> mock(NeutralEnrichmentResultPort.class));
                context.registerBean(NeutralEnrichmentTransactions.class, () -> mock(NeutralEnrichmentTransactions.class));
                context.register(NaverDirectEnrichmentWorkerConfiguration.Composition.class);
                context.refresh();
                var transport = context.getBean(NaverPublicHttpTransport.class);
                assertThat(context.getBeansOfType(NaverPublicHttpTransport.class)).hasSize(1);
                assertThat(ReflectionTestUtils.getField(context.getBean(DirectPlaceObservationPort.class), "transport")).isSameAs(transport);
                assertThat(ReflectionTestUtils.getField(context.getBean(DirectPlaceEvidencePort.class), "transport")).isSameAs(transport);
                assertThat(((Semaphore) ReflectionTestUtils.getField(transport, "inflight")).availablePermits()).isEqualTo(limit);
                var executor = (ThreadPoolExecutor) context.getBean("naverDirectHttpExecutor");
                assertThat(executor.getCorePoolSize()).isEqualTo(limit);
                assertThat(executor.getMaximumPoolSize()).isEqualTo(limit);
                assertThat(executor.getQueue().remainingCapacity()).isEqualTo(limit);
                var entered = new CountDownLatch(limit); var release = new CountDownLatch(1);
                try {
                    for (int i=0;i<limit;i++) executor.execute(() -> {
                        entered.countDown();
                        try { release.await(); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
                    });
                    assertThat(entered.await(2,TimeUnit.SECONDS)).isTrue();
                    for (int i=0;i<limit;i++) executor.execute(() -> {});
                    assertThatThrownBy(() -> executor.execute(() -> {})).isInstanceOf(RejectedExecutionException.class);
                } finally { release.countDown(); }
            }
        }
    }
}
