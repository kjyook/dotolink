package com.pinpop.myhome.bootstrap;

import com.pinpop.myhome.application.port.in.PlaygroundMaintenanceUseCase;
import com.pinpop.myhome.application.service.LeagueSettlementService;
import com.pinpop.myhome.infrastructure.JdbcMyHomeStore;
import com.pinpop.myhome.infrastructure.JdbcPlaygroundStore;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

/**
 * League Worker: needs only {@code pinpop.myhome.league-worker.enabled} and V56 readiness (production Workers
 * carry no My Home or playground API flag). One dedicated scheduler runs a pass every minute; a closed gate
 * makes the pass a no-op with zero playground access.
 */
@WorkerRuntime
@ConditionalOnProperty(name = "pinpop.myhome.league-worker.enabled", havingValue = "true")
public class MyHomePlaygroundWorkerConfiguration {
    static final long PERIOD_SECONDS = 60;

    @Bean PlaygroundGate myHomeLeagueWorkerGate(ObjectProvider<JdbcClient> clients) { return new PlaygroundGate(true, clients.getIfUnique()); }

    /**
     * Dedicated scheduler, looked up by name only: it is not an autowire candidate so existing Workers that inject a
     * single {@link ScheduledExecutorService} by type (place enrichment relay) stay unambiguous.
     */
    @Bean(destroyMethod = "shutdown", autowireCandidate = false)
    ScheduledExecutorService myHomeLeagueWorkerScheduler() {
        var scheduler = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().name("pinpop-myhome-league-").daemon(false).factory());
        scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        scheduler.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }

    @Bean(initMethod = "start")
    PlaygroundMaintenanceWorker myHomeLeagueWorker(PlaygroundGate myHomeLeagueWorkerGate, ObjectProvider<JdbcClient> clients,
            ObjectProvider<JdbcTransactionManager> managers, ObjectProvider<MeterRegistry> registries, BeanFactory beans) {
        var jdbc = clients.getIfUnique();
        var manager = managers.getIfUnique();
        PlaygroundMaintenanceUseCase maintenance = jdbc == null || manager == null ? null : new LeagueSettlementService(
            new JdbcMyHomeStore(jdbc, ignored -> { throw new IllegalStateException(); }, ignored -> { throw new IllegalStateException(); }, myHomeLeagueWorkerGate),
            new JdbcPlaygroundStore(jdbc), new PlaygroundTransactions(manager, 10));
        return new PlaygroundMaintenanceWorker(maintenance, myHomeLeagueWorkerGate, beans.getBean("myHomeLeagueWorkerScheduler", ScheduledExecutorService.class),
            registries.getIfUnique(SimpleMeterRegistry::new), PERIOD_SECONDS, TimeUnit.SECONDS);
    }
}
