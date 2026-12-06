package com.pinpop.providerconcurrency.bootstrap;

import com.pinpop.providerconcurrency.application.port.in.EnrichmentWorkerCapacity;
import com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity;
import com.pinpop.providerconcurrency.application.port.out.ImageResourceObservationPort;
import com.pinpop.providerconcurrency.application.service.WeightedImageResourceCapacity;
import com.pinpop.providerconcurrency.infrastructure.observability.MicrometerImageResourceObservationAdapter;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/** Independent of provider-pipeline readiness: image-only and OCR-only Workers share this bean. */
@WorkerRuntime
public class WorkerResourceBootstrapConfiguration {
    @Bean static BeanFactoryPostProcessor enrichmentCapacityPreflight(Environment environment) {
        return ignored -> selected(environment);
    }
    static EnrichmentWorkerCapacity selected(Environment environment) {
        var selected = EnrichmentWorkerCapacity.parse(environment.getProperty("pinpop.enrichment-worker.capacity-profile"));
        return selected.requireRole(environment.matchesProfiles("worker"), environment.matchesProfiles("api"));
    }
    @Bean EnrichmentWorkerCapacity enrichmentWorkerCapacity(Environment environment) { return selected(environment); }
    @Bean ImageResourceObservationPort imageResourceObservation(ObjectProvider<MeterRegistry> registries) {
        var registry = registries.getIfAvailable();
        return registry == null ? ImageResourceObservationPort.noop() : new MicrometerImageResourceObservationAdapter(registry);
    }
    @Bean(destroyMethod = "close") ImageResourceCapacity imageResourceCapacity(ImageResourceObservationPort observation) {
        return new WeightedImageResourceCapacity(observation);
    }
}
