package com.pinpop.myhome.bootstrap;

import com.pinpop.myhome.api.PlaygroundController;
import com.pinpop.myhome.api.PlaygroundWire;
import com.pinpop.myhome.application.port.in.PlaygroundRankingUseCase;
import com.pinpop.myhome.application.port.in.PlaygroundUseCase;
import com.pinpop.myhome.application.service.PlaygroundRankingService;
import com.pinpop.myhome.application.service.PlaygroundService;
import com.pinpop.myhome.infrastructure.JdbcMyHomeStore;
import com.pinpop.myhome.infrastructure.JdbcPlaygroundRankingStore;
import com.pinpop.myhome.infrastructure.JdbcPlaygroundStore;
import com.pinpop.myhome.infrastructure.SecurePlaygroundRandom;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

/**
 * API playground composition. Requires My Home and {@code pinpop.myhome.playground.enabled}; readiness is
 * non-fatal and re-checked by {@link PlaygroundGate}, so a missing V56 only closes the playground.
 */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class MyHomePlaygroundConfiguration {
    @Bean
    @ConditionalOnProperty(name = {"pinpop.auth.enabled", "pinpop.auth.serving-enabled", "PINPOP_NATIVE_AUTH_ENABLED"}, havingValue = "true")
    PlaygroundController playgroundController(ObjectProvider<PlaygroundUseCase> games, ObjectProvider<PlaygroundRankingUseCase> rankings) {
        return new PlaygroundController(games, rankings);
    }

    @Bean PlaygroundGate myHomePlaygroundGate(Environment environment, ObjectProvider<JdbcClient> clients) {
        boolean home = PlaygroundGate.flag(environment.getProperty("pinpop.myhome.enabled", "false"), "My Home");
        boolean playground = PlaygroundGate.flag(environment.getProperty("pinpop.myhome.playground.enabled", "false"), "playground");
        return home && playground ? new PlaygroundGate(true, clients.getIfUnique()) : PlaygroundGate.closed();
    }

    @Bean SmartInitializingSingleton myHomePlaygroundActivation(PlaygroundGate gate, ObjectProvider<JdbcClient> clients,
            ObjectProvider<JdbcTransactionManager> managers, ObjectProvider<MeterRegistry> registries, ConfigurableListableBeanFactory beans) {
        return () -> {
            var jdbc = clients.getIfUnique();
            var manager = managers.getIfUnique();
            if (!gate.enabled() || jdbc == null || manager == null) return;
            var registry = registries.getIfUnique(SimpleMeterRegistry::new);
            var home = new JdbcMyHomeStore(jdbc, ignored -> { throw new IllegalStateException(); }, ignored -> { throw new IllegalStateException(); }, gate);
            var store = new JdbcPlaygroundStore(jdbc);
            var transactions = new PlaygroundTransactions(manager, 3);
            var games = new PlaygroundService(home, store, new SecurePlaygroundRandom(), transactions, PlaygroundWire::terminal);
            var rankings = new PlaygroundRankingService(new JdbcPlaygroundRankingStore(jdbc), store, transactions, System::nanoTime);
            var gated = new GatedPlaygroundUseCase(games, rankings, gate, registry);
            // One bean serves both inbound ports so each ObjectProvider resolves a unique candidate.
            beans.registerSingleton("playgroundUseCase", gated);
            gate.getAsBoolean(); // Warm readiness outside request transactions; failure stays non-fatal.
        };
    }
}
