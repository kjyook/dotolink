package com.pinpop.myhome.bootstrap;

import com.pinpop.myhome.application.service.author.CommunityAuthorService;
import com.pinpop.myhome.infrastructure.JdbcCommunityAuthorStore;
import com.pinpop.myhome.infrastructure.JdbcMyHomeStore;
import com.pinpop.myhome.infrastructure.SecurePlaygroundRandom;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

/**
 * Community author pseudonyms for the community module. Registered only with My Home and the community flag;
 * readiness is the existing non-fatal V56 playground readiness, so a missing V56 closes only the community.
 */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class MyHomeCommunityAuthorConfiguration {
    @Bean SmartInitializingSingleton myHomeCommunityAuthorActivation(Environment environment, ObjectProvider<JdbcClient> clients,
            ObjectProvider<JdbcTransactionManager> managers, ConfigurableListableBeanFactory beans) {
        return () -> {
            boolean home = PlaygroundGate.flag(environment.getProperty("pinpop.myhome.enabled", "false"), "My Home");
            boolean community = PlaygroundGate.flag(environment.getProperty("pinpop.community.enabled", "false"), "community");
            var jdbc = clients.getIfUnique();
            var manager = managers.getIfUnique();
            if (!home || !community || jdbc == null || manager == null) return;
            var readiness = new PlaygroundGate(true, jdbc);
            var store = new JdbcMyHomeStore(jdbc, ignored -> { throw new IllegalStateException(); },
                ignored -> { throw new IllegalStateException(); }, readiness);
            beans.registerSingleton("communityAuthorUseCase", new CommunityAuthorService(readiness, store, new JdbcCommunityAuthorStore(jdbc),
                new PlaygroundTransactions(manager, 3), new SecurePlaygroundRandom()));
        };
    }
}
