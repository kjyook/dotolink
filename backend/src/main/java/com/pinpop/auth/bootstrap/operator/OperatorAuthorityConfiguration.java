package com.pinpop.auth.bootstrap.operator;

import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.auth.application.service.operator.OperatorAuthorityService;
import com.pinpop.auth.infrastructure.operator.JdbcOperatorAuthorityStore;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@ApiRuntime
@Conditional(OperatorAuthorityConfiguration.Needed.class)
public class OperatorAuthorityConfiguration {
    @Bean OperatorAuthority operatorAuthority(JdbcClient jdbc, JdbcTransactionManager manager) {
        return createAuthority(jdbc, manager);
    }

    @WorkerRuntime
    @ConditionalOnProperty(name = "pinpop.retention-notifications.dispatch-enabled", havingValue = "true")
    public static class RetentionWorker {
        @Bean OperatorAuthority retentionWorkerOperatorAuthority(ObjectProvider<JdbcClient> provider,
                ObjectProvider<JdbcTransactionManager> managers) {
            JdbcClient jdbc = provider.getIfAvailable();
            JdbcTransactionManager manager = managers.getIfAvailable();
            return jdbc == null || manager == null ? null : createAuthority(jdbc, manager);
        }
    }

    private static OperatorAuthority createAuthority(JdbcClient jdbc, JdbcTransactionManager manager) {
        var service = new OperatorAuthorityService(new JdbcOperatorAuthorityStore(jdbc));
        var required = new TransactionTemplate(manager);
        required.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
        return new OperatorAuthority() {
            private <T> T within(Supplier<T> call) { return required.execute(ignored -> call.get()); }
            @Override public Map<UUID, AccountState> lockAccounts(List<UUID> subjects) { return within(() -> service.lockAccounts(subjects)); }
            @Override public Set<Capability> capabilities(UUID actor) { return within(() -> service.capabilities(actor)); }
        };
    }
    public static final class Needed implements Condition {
        @Override public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Environment env = context.getEnvironment();
            return flag(env, "pinpop.auth.enabled") && (flag(env, "pinpop.announcements.enabled")
                || flag(env, "pinpop.support.enabled") || flag(env, "pinpop.support.ops-enabled")
                || flag(env, "pinpop.retention-notifications.api-enabled"));
        }
        private static boolean flag(Environment env, String name) { return Boolean.TRUE.equals(env.getProperty(name, Boolean.class, false)); }
    }
}
