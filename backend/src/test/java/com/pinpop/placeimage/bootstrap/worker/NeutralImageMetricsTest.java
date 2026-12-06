package com.pinpop.placeimage.bootstrap.worker;

import com.pinpop.placeimage.application.port.out.NeutralImageObserver;
import com.pinpop.opsobservability.bootstrap.ProductionMetricsTestRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class NeutralImageMetricsTest {
    @Test void productionFilterExportsTransfersAndCollectionsWithoutPrivateLabels() {
        var registry = ProductionMetricsTestRegistry.filtered(new SimpleMeterRegistry());
        try {
            var metrics = new NeutralImageMetrics(registry);
            metrics.transfer(NeutralImageObserver.Transfer.DOWNLOAD_ENCODE, true, Duration.ofMillis(12), 2048L);
            metrics.transfer(NeutralImageObserver.Transfer.UPLOAD, false, Duration.ofMillis(8), null);
            metrics.collection(NeutralImageObserver.Outcome.READY, NeutralImageObserver.Reason.COLLECTED,
                6, 4, 3, 1, 1, Duration.ofMillis(20));
            assertThat(registry.get("pinpop.neutral.images.transfer.bytes").counter().count()).isEqualTo(2048);
            assertThat(registry.get("pinpop.neutral.images.transfer.bytes.unknown").counter().count()).isEqualTo(1);
            assertThat(registry.get("pinpop.neutral.images.stored").counter().count()).isEqualTo(3);
            assertThat(registry.get("pinpop.neutral.images.collection.duration").timer().count()).isEqualTo(1);
            assertThat(registry.getMeters().stream().flatMap(m -> m.getId().getTags().stream()).map(t -> t.getKey()).distinct())
                .containsOnly("policy", "operation", "outcome", "reason");
        } finally { registry.close(); }
    }
    @Test void savedClaimSelectsPolicyAndPreclaimSkipsNeverPretendToBeLegacy() {
        var registry=ProductionMetricsTestRegistry.filtered(new SimpleMeterRegistry());
        try {
            var policy=new java.util.concurrent.atomic.AtomicReference<String>();
            var metrics=new NeutralImageMetrics(registry).forRequest(policy::get);
            metrics.collection(NeutralImageObserver.Outcome.SKIPPED,NeutralImageObserver.Reason.CAPACITY,3,0,0,0,0,Duration.ZERO);
            for(String pin:java.util.List.of("naver-direct-images.v1","naver-direct-images.v2")){
                policy.set(pin);metrics.transfer(NeutralImageObserver.Transfer.DOWNLOAD_ENCODE,true,Duration.ofMillis(1),20L);
                assertThat(registry.get("pinpop.neutral.images.transfer.bytes").tag("policy",pin).counter().count()).isEqualTo(20);
            }
            assertThat(registry.get("pinpop.neutral.images.collections").tag("policy","unclaimed").counter().count()).isEqualTo(1);
        } finally {registry.close();}
    }

}
