package com.pinpop.announcements.bootstrap;

import com.pinpop.announcements.api.AnnouncementController;
import com.pinpop.announcements.api.AnnouncementExceptionHandler;
import com.pinpop.announcements.api.AnnouncementHttpContext;
import com.pinpop.announcements.application.port.in.AnnouncementUseCases;
import com.pinpop.announcements.application.service.AnnouncementService;
import com.pinpop.announcements.infrastructure.JdbcAnnouncementStore;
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
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.core.context.SecurityContextHolder;

@ApiRuntime
@Import({AnnouncementController.class,AnnouncementExceptionHandler.class})
public class AnnouncementApiConfiguration {
    @Bean AnnouncementHttpContext announcementHttpContext(Environment e) {
        boolean serving=flag(e,"pinpop.announcements.enabled"),ops=flag(e,"pinpop.support.ops-enabled");
        return new AnnouncementHttpContext() {
            public AnnouncementUseCases.Actor actor() {
                var a=SecurityContextHolder.getContext().getAuthentication();
                if(a==null||!a.isAuthenticated()||!(a.getPrincipal() instanceof RequestPrincipal p)) throw new AnnouncementUseCases.Failure(AnnouncementUseCases.Code.OPERATOR_FORBIDDEN);
                return new AnnouncementUseCases.Actor(p.userId());
            }
            public boolean enabled(boolean operator) { return operator?ops:serving; }
        };
    }
    @Bean @Conditional(Enabled.class) AnnouncementUseCases announcementUseCases(Environment e,JdbcClient jdbc,JdbcTransactionManager manager,OperatorAuthority authority,ObjectProvider<MeterRegistry> metrics) {
        boolean serving=flag(e,"pinpop.announcements.enabled"),ops=flag(e,"pinpop.support.ops-enabled"),writes=flag(e,"pinpop.support.ops-writes-enabled");
        return new AnnouncementTransactions(new AnnouncementService(new JdbcAnnouncementStore(jdbc),authority,()->serving,()->ops,()->writes),manager,jdbc,metrics.getIfAvailable());
    }
    private static boolean flag(Environment e,String key) { String v=e.getProperty(key,"false");if(!v.equals("true")&&!v.equals("false")) throw new IllegalArgumentException("invalid feature flag");return v.equals("true"); }
    public static final class Enabled implements Condition {
        public boolean matches(ConditionContext c,AnnotatedTypeMetadata m) { return flag(c.getEnvironment(),"pinpop.announcements.enabled")||flag(c.getEnvironment(),"pinpop.support.ops-enabled"); }
    }
}
