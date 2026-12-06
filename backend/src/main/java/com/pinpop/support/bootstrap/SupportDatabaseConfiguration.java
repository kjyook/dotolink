package com.pinpop.support.bootstrap;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
/** Shared lite database contribution; it is not independently component-scanned. */
@Conditional(SupportDatabaseConfiguration.Active.class)
public class SupportDatabaseConfiguration {
    @Bean SupportDatabaseReadiness announcementSupportDatabaseReadiness(JdbcClient jdbc,JdbcTransactionManager manager,SupportSettings settings) { return new SupportDatabaseReadiness(jdbc,manager); }
    @Bean SupportOperationalMetrics supportOperationalMetrics(JdbcClient jdbc,JdbcTransactionManager manager,SupportDatabaseReadiness readiness,
        org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry> metrics) { return new SupportOperationalMetrics(jdbc,manager,metrics.getIfAvailable()); }
    public static final class Active implements Condition {
        public boolean matches(ConditionContext c,AnnotatedTypeMetadata m) {
            var e=c.getEnvironment();boolean api=e.matchesProfiles("api"),worker=e.matchesProfiles("worker");
            if(api==worker) return false;
            return api?(SupportSettings.flag(e,"pinpop.announcements.enabled")||SupportSettings.flag(e,"pinpop.support.enabled")||SupportSettings.flag(e,"pinpop.support.ops-enabled")):
                (SupportSettings.flag(e,"pinpop.support.delivery-enabled")||SupportSettings.flag(e,"pinpop.support.maintenance-enabled"));
        }
    }
}
