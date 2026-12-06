package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.pinpop.auth.bootstrap.operator.OperatorAuthorityConfiguration;
import com.pinpop.extractionjob.api.RetentionNotificationController;
import com.pinpop.extractionjob.application.port.in.RetentionNotificationUseCases;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.worker.push.ApnsTransport;
import com.pinpop.extractionjob.worker.retention.RetentionNotificationTurn;
import com.pinpop.savedplacecard.bootstrap.query.RetentionSavedPlaceConfiguration;
import com.zaxxer.hikari.HikariDataSource;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

class RetentionNotificationRuntimeTest {
    private final ApplicationContextRunner base = new ApplicationContextRunner()
        .withUserConfiguration(RetentionNotificationConfiguration.class, RetentionNotificationConfiguration.Dispatch.class,
            RetentionSavedPlaceConfiguration.class, RetentionSavedPlaceConfiguration.Dispatch.class,
            OperatorAuthorityConfiguration.class,
            OperatorAuthorityConfiguration.RetentionWorker.class)
        .withBean(JdbcClient.class, () -> mock(JdbcClient.class))
        .withBean(JdbcTransactionManager.class, () -> mock(JdbcTransactionManager.class))
        .withBean(HikariDataSource.class, () -> mock(HikariDataSource.class))
        .withBean(ApnsTransport.class, () -> mock(ApnsTransport.class))
        .withBean(ExtractionDataCipher.class, () -> mock(ExtractionDataCipher.class))
        .withBean("extractionJobMaintenanceScheduler", ScheduledExecutorService.class,
            () -> mock(ScheduledExecutorService.class))
        .withPropertyValues("pinpop.auth.enabled=true",
            "APNS_ENVIRONMENT=SANDBOX", "APNS_BUNDLE_ID=com.fixture.retention",
            "PINPOP_AUTH_TERMS_VERSION=fixture-terms", "PINPOP_AUTH_PRIVACY_VERSION=fixture-privacy");

    @Test
    void defaultsExposeNeitherTheApiControllerNorWorkerTurn() {
        this.base.run(context -> {
            assertThat(context).doesNotHaveBean(RetentionNotificationController.class);
            assertThat(context).doesNotHaveBean(RetentionNotificationUseCases.class);
            assertThat(context).doesNotHaveBean(RetentionNotificationTurn.class);
        });
    }

    @Test
    void apiInDefaultProfileDoesNotScheduleDispatchEvenIfTheWorkerFlagIsPresent() {
        this.base.withPropertyValues("pinpop.retention-notifications.api-enabled=true",
            "pinpop.retention-notifications.dispatch-enabled=true").run(context -> {
                assertThat(context).hasSingleBean(RetentionNotificationUseCases.class);
                assertThat(context).hasSingleBean(RetentionNotificationController.class);
                assertThat(context).doesNotHaveBean(RetentionNotificationTurn.class);
            });
    }

    @Test
    void workerUsesTheExistingSchedulerAndRequiresTheDispatchFlagAndUtcStart() {
        var worker = this.base
            .withInitializer(context -> context.getEnvironment().setActiveProfiles("worker"))
            .withPropertyValues("pinpop.extraction-jobs.enabled=true", "pinpop.extraction-jobs.push-enabled=true");
        worker.run(context -> assertThat(context).doesNotHaveBean(RetentionNotificationTurn.class));
        worker.withPropertyValues("pinpop.retention-notifications.dispatch-enabled=true",
            "pinpop.retention-notifications.start-at=2026-11-20T06:00:00Z").run(context -> {
                assertThat(context).hasSingleBean(RetentionNotificationTurn.class);
                assertThat(context).hasSingleBean(ScheduledExecutorService.class);
                assertThat(context).hasSingleBean(ApnsTransport.class);
                assertThat(context).hasSingleBean(HikariDataSource.class);
                assertThat(context).doesNotHaveBean(RetentionNotificationController.class);
        });
    }
}
