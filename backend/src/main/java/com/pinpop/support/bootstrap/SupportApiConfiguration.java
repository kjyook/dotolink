package com.pinpop.support.bootstrap;

import com.pinpop.support.api.SupportController;
import com.pinpop.support.api.SupportExceptionHandler;
import com.pinpop.support.api.SupportHttpContext;
import com.pinpop.support.application.port.in.SupportUseCases;
import com.pinpop.support.application.port.in.SupportDeliveryReadiness;
import com.pinpop.support.application.service.SupportService;
import com.pinpop.support.infrastructure.JdbcSupportStore;
import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.core.context.SecurityContextHolder;

@ApiRuntime
@Import({SupportConfiguration.class,SupportDatabaseConfiguration.class,SupportController.class,SupportExceptionHandler.class})
public class SupportApiConfiguration {
    @Bean SupportHttpContext supportHttpContext(SupportSettings settings) {
        return new SupportHttpContext() {
            public SupportUseCases.Actor actor() {
                var a=SecurityContextHolder.getContext().getAuthentication();
                if(a==null||!a.isAuthenticated()||!(a.getPrincipal() instanceof RequestPrincipal p)) throw new SupportUseCases.Failure(SupportUseCases.Code.OPERATOR_FORBIDDEN);
                return new SupportUseCases.Actor(p.userId());
            }
            public boolean enabled(boolean operator) { return operator?settings.ops():settings.enabled(); }
        };
    }
    @Bean @Conditional(Enabled.class) SupportUseCases supportUseCases(SupportSettings settings,JdbcClient jdbc,JdbcTransactionManager manager,OperatorAuthority authority,
        ObjectProvider<SupportDeliveryReadiness> delivery,ObjectProvider<MeterRegistry> metrics) {
        var service=new SupportService(new JdbcSupportStore(jdbc),authority,settings::enabled,settings::writes,settings::ops,settings::opsWrites,
            ()->settings.delivery()&&(delivery.getIfAvailable()!=null?delivery.getIfAvailable().ready():new com.pinpop.support.infrastructure.JdbcSupportDeliveryStore(jdbc).registered()));
        return new SupportTransactions(service,manager,jdbc,metrics.getIfAvailable());
    }
    public static final class Enabled implements Condition {
        public boolean matches(ConditionContext c,AnnotatedTypeMetadata m) { return SupportSettings.flag(c.getEnvironment(),"pinpop.support.enabled")||SupportSettings.flag(c.getEnvironment(),"pinpop.support.ops-enabled"); }
    }
}
