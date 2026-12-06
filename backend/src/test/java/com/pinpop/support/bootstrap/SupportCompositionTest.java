package com.pinpop.support.bootstrap;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.announcements.bootstrap.AnnouncementApiConfiguration;
import com.pinpop.announcements.application.port.in.AnnouncementUseCases;
import com.pinpop.auth.bootstrap.operator.OperatorAuthorityConfiguration;
import com.pinpop.support.application.port.in.SupportUseCases;
import com.pinpop.support.application.port.in.SupportDeliveryReadiness;
import com.pinpop.support.worker.SupportMaintenanceRunner;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

class SupportCompositionTest {
    private ApplicationContextRunner runner(String role) throws Exception {
        return new ApplicationContextRunner().withInitializer(c->c.getEnvironment().setActiveProfiles(role))
            .withUserConfiguration(SupportApiConfiguration.class,AnnouncementApiConfiguration.class,
                SupportWorkerConfiguration.class,OperatorAuthorityConfiguration.class,Class.forName("com.pinpop.auth.bootstrap.database.AuthDatabaseBootstrapConfiguration"));
    }
    @Test void defaultOffCreatesNoPoolPortSchedulerOrOutboundBindingInEitherRole() throws Exception {
        for(String role:new String[]{"api","worker"}) runner(role).withPropertyValues("pinpop.auth.db.jdbc-url=jdbc:postgresql://unresolvable.invalid/pinpop")
            .run(c->{assertThat(c).hasNotFailed().hasSingleBean(SupportSettings.class).hasSingleBean(SupportConfiguration.class);
                if(role.equals("worker")) assertThat(c).doesNotHaveBean(com.pinpop.support.api.SupportHttpContext.class).doesNotHaveBean(com.pinpop.announcements.api.AnnouncementHttpContext.class);
                else assertThat(c).hasSingleBean(com.pinpop.support.api.SupportHttpContext.class).hasSingleBean(com.pinpop.announcements.api.AnnouncementHttpContext.class);
                assertThat(c).doesNotHaveBean(DataSource.class).doesNotHaveBean(JdbcClient.class).doesNotHaveBean(JdbcTransactionManager.class)
                .doesNotHaveBean(SupportUseCases.class).doesNotHaveBean(AnnouncementUseCases.class).doesNotHaveBean(SupportDatabaseReadiness.class)
                .doesNotHaveBean(SupportMaintenanceRunner.class).doesNotHaveBean(ThreadPoolTaskScheduler.class).doesNotHaveBean(SupportDeliveryReadiness.class);});
    }
    @Test void invalidChildOrMissingAuthAndPolicyFailBeforeServing() {
        for(String key:new String[]{"pinpop.support.writes-enabled","pinpop.support.ops-writes-enabled"}) assertThatThrownBy(()->SupportSettings.from(new MockEnvironment().withProperty(key,"true"))).hasMessage("support write flag requires its read flag");
        for(String key:new String[]{"pinpop.announcements.enabled","pinpop.support.enabled","pinpop.support.ops-enabled","pinpop.support.delivery-enabled","pinpop.support.maintenance-enabled"})
            assertThatThrownBy(()->SupportSettings.from(new MockEnvironment().withProperty(key,"true"))).hasMessage("announcement/support requires Auth and its single database binding");
        assertThatThrownBy(()->SupportSettings.from(new MockEnvironment().withProperty("pinpop.support.enabled","true").withProperty("pinpop.auth.enabled","true"))).hasMessage("private support requires Auth serving and current policy readiness");
        assertThatThrownBy(()->SupportSettings.from(new MockEnvironment().withProperty("pinpop.support.enabled","TRUE"))).hasMessage("feature flag must be exact true or false");
    }
    @Test void publicNoticesDoNotRequireLoginProviderButStillRequireDatabaseReadiness() throws Exception {
        var s=SupportSettings.from(new MockEnvironment().withProperty("pinpop.announcements.enabled","true").withProperty("pinpop.auth.enabled","true"));assertThat(s.announcements()).isTrue();assertThat(s.ops()).isFalse();
        runner("api").withPropertyValues("pinpop.announcements.enabled=true","pinpop.auth.enabled=true").run(c->assertThat(c).hasFailed());
    }
    @Test void apiIgnoresWorkerOnlyFlagsAndNeverCreatesDeliveryOrMaintenance() throws Exception {
        runner("api").withPropertyValues("pinpop.auth.enabled=true","pinpop.support.delivery-enabled=true","pinpop.support.maintenance-enabled=true")
            .run(c->{assertThat(c).hasNotFailed();assertThat(c).doesNotHaveBean(DataSource.class).doesNotHaveBean(SupportMaintenanceRunner.class).doesNotHaveBean(ThreadPoolTaskScheduler.class).doesNotHaveBean(SupportDeliveryReadiness.class);});
    }
    @Test void workerCannotActivateDeliveryWithoutItsSharedDatabase() {
        new ApplicationContextRunner().withInitializer(c->c.getEnvironment().setActiveProfiles("worker"))
            .withUserConfiguration(SupportWorkerConfiguration.class).withPropertyValues("pinpop.auth.enabled=true","pinpop.support.delivery-enabled=true")
            .run(c->assertThat(c).hasFailed());
    }
}
