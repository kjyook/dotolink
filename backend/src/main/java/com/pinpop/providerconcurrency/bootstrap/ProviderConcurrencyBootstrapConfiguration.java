package com.pinpop.providerconcurrency.bootstrap;

import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservationPort;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import com.pinpop.providerconcurrency.infrastructure.observability.MicrometerProviderConcurrencyObservationAdapter;
import com.pinpop.runtime.bootstrap.ProviderPipelineRuntimeCondition;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.core.env.Environment;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@Conditional(ProviderPipelineRuntimeCondition.class)
public class ProviderConcurrencyBootstrapConfiguration {

	@Bean
	static BeanFactoryPostProcessor providerConcurrencyModePreflight(Environment environment) {
		return beanFactory -> {
            ProviderConcurrencyMode.parse(environment.getProperty("pinpop.provider-concurrency.mode"));
            if (sharedExtractionWorker(environment) && !environment.getProperty("pinpop.apify-capacity.max-runs", "1").matches("[1-4]"))
                throw new IllegalArgumentException("shared Apify cap must be 1..4");
        };
	}

    private static boolean sharedExtractionWorker(Environment environment) {
        return environment.matchesProfiles("worker")
                && "true".equals(environment.getProperty("pinpop.extraction-jobs.enabled", "false"))
                && "true".equals(environment.getProperty("pinpop.extraction-jobs.worker-enabled", "false"))
                && "true".equals(environment.getProperty("pinpop.apify-capacity.enabled", "false"));
    }

	@Bean
	@ConfigurationProperties("pinpop.provider-concurrency")
	ProviderConcurrencyProperties providerConcurrencyProperties() {
		return new ProviderConcurrencyProperties();
	}

	@Bean
	ProviderConcurrencyMode providerConcurrencyMode(ProviderConcurrencyProperties properties) {
		return ProviderConcurrencyMode.parse(properties.getMode());
	}

	@Bean
	@ConditionalOnMissingBean(ProviderConcurrencyObservationPort.class)
	ProviderConcurrencyObservationPort providerConcurrencyObservationPort(MeterRegistry registry) {
		return new MicrometerProviderConcurrencyObservationAdapter(registry);
	}

	@Bean(destroyMethod = "close")
	@ConditionalOnMissingBean(ProviderConcurrencyCoordinator.class)
	ProviderConcurrencyCoordinator providerConcurrencyCoordinator(
			ProviderConcurrencyMode mode,
			ProviderConcurrencyObservationPort observations, Environment environment,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.apifycapacity.application.port.in.SharedRunCapacity> capacities) {
        var workerCapacity = com.pinpop.providerconcurrency.application.port.in.EnrichmentWorkerCapacity
                .parse(environment.getProperty("pinpop.enrichment-worker.capacity-profile"))
                .requireRole(environment.matchesProfiles("worker"), environment.matchesProfiles("api"));
        if (sharedExtractionWorker(environment)) {
            String wire = environment.getProperty("pinpop.apify-capacity.max-runs", "1");
            if (!wire.matches("[1-4]")) throw new IllegalArgumentException("shared Apify cap must be 1..4");
            var capacity = capacities.getIfAvailable();
            var sharedMode = capacity == null ? null : capacity.mode();
            if (sharedMode != com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.Mode.SHARED
                    && sharedMode != com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.Mode.STOPPED)
                throw new IllegalStateException("Worker local override requires validated shared capacity");
            return new BoundedProviderConcurrencyCoordinator(mode, observations, Integer.parseInt(wire), workerCapacity);
        }
        return new BoundedProviderConcurrencyCoordinator(mode, observations, workerCapacity);
	}
}
