package com.pinpop.apifycapacity.bootstrap;

import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

@WorkerRuntime
@ConditionalOnProperty(name="pinpop.extraction-jobs.worker-enabled", havingValue="true")
public class CapacityWorkerBootstrapConfiguration {
    @Bean SharedRunCapacity sharedRunCapacity(Environment environment, ObjectProvider<JdbcClient> jdbc,
            ObjectProvider<JdbcTransactionManager> managers) {
        return CapacityComposition.compose(CapacityProperties.from(environment),jdbc.getIfAvailable(),managers.getIfAvailable());
    }
    @Bean HealthIndicator apifyCapacityHealthIndicator(SharedRunCapacity capacity, Environment environment,
            ObjectProvider<JdbcClient> jdbc) {
        return () -> {
            boolean enabled=CapacityProperties.from(environment).enabled();
            if (!enabled && jdbc.getIfAvailable()==null) return Health.up().build();
            return capacity.mode()==SharedRunCapacity.Mode.CLOSED ? Health.down().build() : Health.up().build();
        };
    }
}
