package com.pinpop.support.bootstrap;

import com.pinpop.support.application.port.in.SupportDeliveryReadiness;
import com.pinpop.support.application.port.in.SupportDeliveryUseCase;
import com.pinpop.support.application.port.out.SupportNotificationPort;
import com.pinpop.support.application.service.SupportDeliveryService;
import com.pinpop.support.infrastructure.DiscordSupportNotification;
import com.pinpop.support.worker.SupportDeliveryRunner;
import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Explicit Worker-only lite composition; API cannot create a client or timer. */
@Conditional(SupportDeliveryConfiguration.Enabled.class)
public class SupportDeliveryConfiguration {
    @Bean(destroyMethod="close") @ConditionalOnMissingBean(SupportNotificationPort.class)
    DiscordSupportNotification supportNotificationPort(Environment env) {
        try { return new DiscordSupportNotification(env.getProperty("PINPOP_SUPPORT_DISCORD_WEBHOOK_ID"),env.getProperty("PINPOP_SUPPORT_DISCORD_WEBHOOK_TOKEN"),env.getProperty("PINPOP_SUPPORT_OPS_ORIGIN")); }
        catch(RuntimeException invalid) { throw new IllegalStateException("support delivery binding is not ready"); }
    }
    @Bean SupportDeliveryReadiness supportDeliveryRegistration(SupportNotificationPort port) { return ()->true; }
    @Bean SupportDeliveryUseCase supportDeliveryUseCase(JdbcClient jdbc,JdbcTransactionManager manager,SupportDatabaseReadiness readiness,SupportNotificationPort port,
        org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry> metrics) {
        return new SupportDeliveryService(new SupportDeliveryTransactions(jdbc,manager),new SupportDeliveryMetrics(port,metrics.getIfAvailable()));
    }
    @Bean SupportDeliveryRunner supportDeliveryRunner(SupportDeliveryUseCase useCase) { return new SupportDeliveryRunner(useCase); }
    @Bean(initMethod="initialize",destroyMethod="shutdown") ThreadPoolTaskScheduler supportDeliveryScheduler() {
        var scheduler=new ThreadPoolTaskScheduler();scheduler.setPoolSize(1);scheduler.setThreadNamePrefix("support-delivery-");scheduler.setWaitForTasksToCompleteOnShutdown(true);scheduler.setAwaitTerminationSeconds(6);return scheduler;
    }
    @Bean DeliveryLifecycle supportDeliveryLifecycle(SupportDeliveryRunner runner,@org.springframework.beans.factory.annotation.Qualifier("supportDeliveryScheduler") ThreadPoolTaskScheduler scheduler) { return new DeliveryLifecycle(runner,scheduler); }
    @Bean HealthIndicator supportDeliveryHealthIndicator(SupportDeliveryRunner runner,DeliveryLifecycle lifecycle) { return ()->runner.ready()&&lifecycle.isRunning()?Health.up().build():Health.down().build(); }
    public static final class DeliveryLifecycle implements SmartLifecycle {
        private final SupportDeliveryRunner runner;private final ThreadPoolTaskScheduler scheduler;private ScheduledFuture<?> task;
        DeliveryLifecycle(SupportDeliveryRunner runner,ThreadPoolTaskScheduler scheduler) { this.runner=runner;this.scheduler=scheduler; }
        public int getPhase() { return 100; }
        public void start() { runner.start();task=scheduler.scheduleWithFixedDelay(runner,java.time.Instant.now().plusSeconds(15),Duration.ofSeconds(15)); }
        public void stop() { runner.stop();if(task!=null) task.cancel(false); }
        public boolean isRunning() { return task!=null&&!task.isCancelled()&&!task.isDone(); }
    }
    public static final class Enabled implements Condition {
        public boolean matches(ConditionContext c,AnnotatedTypeMetadata m) { return c.getEnvironment().matchesProfiles("worker")&&SupportSettings.flag(c.getEnvironment(),"pinpop.support.delivery-enabled"); }
    }
}
