package com.pinpop.support.bootstrap;

import com.pinpop.support.application.port.in.SupportMaintenanceUseCase;
import com.pinpop.support.application.port.in.SupportDeliveryReadiness;
import com.pinpop.support.infrastructure.JdbcSupportStore;
import com.pinpop.support.worker.SupportMaintenanceRunner;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ScheduledFuture;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.support.TransactionTemplate;

@WorkerRuntime
@Import({SupportConfiguration.class,SupportDatabaseConfiguration.class,SupportDeliveryConfiguration.class})
public class SupportWorkerConfiguration {
    @Bean SmartInitializingSingleton supportDeliveryBindingGuard(SupportSettings s,ObjectProvider<SupportDeliveryReadiness> delivery) {
        return ()->{ if(s.delivery()&&(delivery.getIfAvailable()==null||!delivery.getIfAvailable().ready())) throw new IllegalStateException("support delivery binding is not ready"); };
    }
    @Bean @Conditional(Maintenance.class) SupportMaintenanceUseCase supportMaintenanceUseCase(JdbcClient jdbc,JdbcTransactionManager manager,SupportDatabaseReadiness readiness) {
        var tx=new TransactionTemplate(manager);tx.setTimeout(3);var store=new JdbcSupportStore(jdbc);
        return ()->{
            try { return tx.execute(ignored->{SupportTransactionBudget.install(manager,jdbc);var s=store.sweep();return new SupportMaintenanceUseCase.Sweep(s.tickets(),s.receipts(),s.announcementAudits(),s.capabilityAudits(),s.completedAt());}); }
            catch(RuntimeException f) { throw new IllegalStateException("support maintenance unavailable"); }
        };
    }
    @Bean(initMethod="initialize",destroyMethod="shutdown") @Conditional(Maintenance.class) ThreadPoolTaskScheduler supportMaintenanceScheduler() {
        var scheduler=new ThreadPoolTaskScheduler();scheduler.setPoolSize(1);scheduler.setThreadNamePrefix("support-maintenance-");scheduler.setWaitForTasksToCompleteOnShutdown(true);scheduler.setAwaitTerminationSeconds(5);return scheduler;
    }
    @Bean @Conditional(Maintenance.class) SupportMaintenanceRunner supportMaintenanceRunner(SupportMaintenanceUseCase useCase) { return new SupportMaintenanceRunner(useCase); }
    @Bean @Conditional(Maintenance.class) MaintenanceLifecycle supportMaintenanceLifecycle(SupportMaintenanceRunner runner,@org.springframework.beans.factory.annotation.Qualifier("supportMaintenanceScheduler") ThreadPoolTaskScheduler supportMaintenanceScheduler) { return new MaintenanceLifecycle(runner,supportMaintenanceScheduler); }
    @Bean @Conditional(Maintenance.class) HealthIndicator supportMaintenanceHealthIndicator(SupportMaintenanceRunner runner,MaintenanceLifecycle lifecycle) { return ()->runner.ready()&&lifecycle.isRunning()?Health.up().build():Health.down().build(); }
    public static final class MaintenanceLifecycle implements SmartLifecycle {
        private final SupportMaintenanceRunner runner;private final ThreadPoolTaskScheduler scheduler;private ScheduledFuture<?> task;
        MaintenanceLifecycle(SupportMaintenanceRunner runner,ThreadPoolTaskScheduler scheduler) { this.runner=runner;this.scheduler=scheduler; }
        public int getPhase() { return 0; }
        public void start() { runner.initialSweep();task=scheduler.scheduleWithFixedDelay(runner,Instant.now().plusSeconds(60),Duration.ofSeconds(60)); }
        public void stop() { if(task!=null) task.cancel(false); }
        public boolean isRunning() { return task!=null&&!task.isCancelled()&&!task.isDone(); }
    }
    public static final class Maintenance implements Condition {
        public boolean matches(ConditionContext c,AnnotatedTypeMetadata m) { return SupportSettings.flag(c.getEnvironment(),"pinpop.support.maintenance-enabled"); }
    }
}
