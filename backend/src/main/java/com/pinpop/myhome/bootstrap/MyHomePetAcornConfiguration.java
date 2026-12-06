package com.pinpop.myhome.bootstrap;

import com.pinpop.myhome.application.service.PetAcornService;
import com.pinpop.myhome.infrastructure.JdbcMyHomeStore;
import com.pinpop.myhome.infrastructure.JdbcPetAcornStore;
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
 * API pet ledger composition: registers the {@code PetAcornUseCase} bean only when {@code pinpop.myhome.enabled} and
 * {@code pinpop.pet.interpretation.enabled} are exactly {@code true}. Registration touches no database; V59 readiness
 * is lazy and non-fatal, so a database without V59 starts normally and keeps only the pet gate closed.
 */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class MyHomePetAcornConfiguration {
    @Bean SmartInitializingSingleton myHomePetAcornActivation(Environment environment, ObjectProvider<JdbcClient> clients,
            ObjectProvider<JdbcTransactionManager> managers, ObjectProvider<PlaygroundGate> playground,
            ConfigurableListableBeanFactory beans) {
        return () -> {
            boolean home = "true".equals(environment.getProperty("pinpop.myhome.enabled", "false"));
            boolean pet = "true".equals(environment.getProperty("pinpop.pet.interpretation.enabled", "false"));
            var jdbc = clients.getIfUnique();
            var manager = managers.getIfUnique();
            if (!home || !pet || jdbc == null || manager == null) return;
            // Journal sync records playground earnings exactly like the other API My Home paths.
            var store = new JdbcMyHomeStore(jdbc, ignored -> { throw new IllegalStateException(); },
                ignored -> { throw new IllegalStateException(); }, playground.getIfUnique(PlaygroundGate::closed));
            beans.registerSingleton("petAcornUseCase", new PetAcornService(store, new JdbcPetAcornStore(jdbc),
                new PetAcornTransactions(manager, jdbc), new PetAcornSchemaReadiness(jdbc)));
        };
    }
}
