package com.pinpop.providerconcurrency.bootstrap;

import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/** Rejects invalid Worker capacity settings in the API without constructing Worker resources. */
@ApiRuntime
public class ApiEnrichmentCapacityConfiguration {
    @Bean static BeanFactoryPostProcessor apiEnrichmentCapacityPreflight(Environment environment) {
        return ignored -> WorkerResourceBootstrapConfiguration.selected(environment);
    }
}
