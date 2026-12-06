package com.pinpop.myhome.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class PlaygroundWorkerWiringTest {
    /** Stands in for an existing Worker that injects its single scheduler by type (place enrichment relay). */
    @Configuration(proxyBeanMethods = false)
    static class ExistingTypedScheduler {
        @Bean(destroyMethod = "shutdown") ScheduledExecutorService placeEnrichmentRelayScheduler() {
            return Executors.newSingleThreadScheduledExecutor();
        }
        @Bean Object relayConsumer(ScheduledExecutorService scheduler) { return scheduler; }
    }

    @Test void leagueSchedulerKeepsExistingTypedSchedulerInjectionUnambiguous() {
        new ApplicationContextRunner()
            .withPropertyValues("pinpop.myhome.league-worker.enabled=true", "spring.profiles.active=worker")
            .withUserConfiguration(ExistingTypedScheduler.class, MyHomePlaygroundWorkerConfiguration.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean("relayConsumer")).isSameAs(context.getBean("placeEnrichmentRelayScheduler"));
                // The league scheduler stays reachable by name for production Worker shutdown.
                assertThat(context.getBean("myHomeLeagueWorkerScheduler")).isInstanceOf(ScheduledExecutorService.class)
                    .isNotSameAs(context.getBean("placeEnrichmentRelayScheduler"));
                assertThat(context).hasSingleBean(PlaygroundMaintenanceWorker.class);
            });
    }
}
