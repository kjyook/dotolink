package com.pinpop.myhome.bootstrap;

import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.myhome.api.*;
import com.pinpop.myhome.application.port.in.*;
import com.pinpop.myhome.application.service.*;
import com.pinpop.myhome.infrastructure.JdbcMyHomeStore;
import com.pinpop.myhome.infrastructure.JdbcMyHomeActivityStore;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class MyHomeBootstrapConfiguration {
    // Keep Native-only MVC out of the capability-off graph. The security boundary below
    // remains present and returns the established auth errors before MVC in that state.
    @Bean
    @ConditionalOnProperty(name = {"pinpop.auth.enabled", "pinpop.auth.serving-enabled", "PINPOP_NATIVE_AUTH_ENABLED"}, havingValue = "true")
    MyHomeController myHomeController(ObjectProvider<MyHomeStorageUseCase> storage, ObjectProvider<MyHomeEconomyUseCase> economy) { return new MyHomeController(storage, economy); }

    @Bean
    @ConditionalOnProperty(name = "pinpop.myhome.enabled", havingValue = "true")
    MyHomeSchemaRequirement myHomeSchemaRequirement() { return new MyHomeSchemaRequirement(); }

    @Bean
    @ConditionalOnProperty(name = "pinpop.myhome.enabled", havingValue = "true")
    HealthIndicator myHomeHealthIndicator(ObjectProvider<JdbcClient> clients,
            @Qualifier("postgresqlAuthHealthIndicator") ObjectProvider<HealthIndicator> readiness) {
        return () -> {
            try {
                var jdbc = clients.getIfUnique(); var base = readiness.getIfUnique();
                return jdbc != null && base != null && Status.UP.equals(base.health().getStatus())
                    && new MyHomeCatalogReadiness(jdbc).isReady() ? Health.up().build() : Health.down().build();
            } catch (RuntimeException unavailable) { return Health.down().build(); }
        };
    }

    @Bean MyHomeAccessUseCase myHomeAccessUseCase(AuthRuntimeSettings auth, ObjectProvider<ResolveSessionUseCase> sessions) {
        return bearer -> {
            if (!auth.enabled()) throw new MyHomeAccessUseCase.Denied(MyHomeAccessUseCase.Code.AUTH_DISABLED);
            if (!auth.nativeEnabled()) throw new MyHomeAccessUseCase.Denied(MyHomeAccessUseCase.Code.AUTH_CHANNEL_DISABLED);
            try {
                var resolver = sessions.getIfUnique();
                if (resolver == null) throw new IllegalStateException();
                return new MyHomeAccessService(resolver).resolve(bearer);
            } catch (MyHomeAccessUseCase.Denied denied) { throw denied; }
            catch (RuntimeException unavailable) { throw new MyHomeAccessUseCase.Denied(MyHomeAccessUseCase.Code.AUTH_INTERNAL_RETRYABLE); }
        };
    }

    @Bean SmartInitializingSingleton myHomeActivation(Environment environment, AuthRuntimeSettings auth,
            ObjectProvider<ResolveSessionUseCase> sessions, ObjectProvider<JdbcClient> clients,
            ObjectProvider<JdbcTransactionManager> managers,
            @Qualifier("postgresqlAuthHealthIndicator") ObjectProvider<HealthIndicator> readiness,
            ObjectProvider<PlaygroundGate> playground, ConfigurableListableBeanFactory beans) {
        String enabled = environment.getProperty("pinpop.myhome.enabled", "false");
        if (!enabled.equals("true") && !enabled.equals("false")) throw new IllegalStateException("Invalid My Home capability flag");
        return () -> {
            if (!enabled.equals("true")) return;
            try {
                var jdbc = clients.getIfUnique(); var manager = managers.getIfUnique(); var health = readiness.getIfUnique();
                if (!auth.nativeEnabled() || sessions.getIfUnique() == null || jdbc == null || manager == null || health == null
                        || !Status.UP.equals(health.health().getStatus()) || !new MyHomeCatalogReadiness(jdbc).isReady())
                    throw new IllegalStateException();
                var store = new JdbcMyHomeStore(jdbc, terminal -> MyHomeWire.terminal(MyHomeMapping.decision(terminal)),
                    terminal -> MyHomeWire.monetary(MyHomeMapping.monetary(terminal)), playground.getIfUnique(PlaygroundGate::closed));
                beans.registerSingleton("myHomeStorageUseCase", new MyHomeTransactions(new MyHomeStorageService(store), manager));
                beans.registerSingleton("myHomeEconomyUseCase", new MyHomeEconomyService(store, new MyHomeEconomicTransactions(manager)));
                beans.registerSingleton("recordMyHomeActivityUseCase", new RecordMyHomeActivityService(new JdbcMyHomeActivityStore(jdbc)));
            } catch (RuntimeException unavailable) { throw new IllegalStateException("My Home readiness failed"); }
        };
    }

    @Bean @Order(-5) SecurityFilterChain myHomeSecurityFilterChain(HttpSecurity http, MyHomeAccessUseCase access) throws Exception {
        http.securityMatcher(request -> request.getRequestURI().equals("/api/v1/me/home") || request.getRequestURI().startsWith("/api/v1/me/home/"))
            .csrf(AbstractHttpConfigurer::disable).cors(AbstractHttpConfigurer::disable)
            .httpBasic(AbstractHttpConfigurer::disable).formLogin(AbstractHttpConfigurer::disable).logout(AbstractHttpConfigurer::disable)
            .requestCache(cache -> cache.disable()).sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(authorize -> authorize
                .requestMatchers(HttpMethod.GET, "/api/v1/me/home", "/api/v1/me/home/catalog",
                    "/api/v1/me/home/playground", "/api/v1/me/home/playground/rankings").authenticated()
                .requestMatchers(HttpMethod.PUT, "/api/v1/me/home/customization", "/api/v1/me/home/playground/settings").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/me/home/attendance", "/api/v1/me/home/purchases", "/api/v1/me/home/quest-claims",
                    "/api/v1/me/home/playground/scratch-tickets/open", "/api/v1/me/home/playground/scratch-tickets/*/reveal",
                    "/api/v1/me/home/playground/acorn-ten/plays", "/api/v1/me/home/playground/acorn-ten/plays/*/finish",
                    "/api/v1/me/home/playground/odd-even/rounds", "/api/v1/me/home/playground/odd-even/chains/*/collect",
                    "/api/v1/me/home/playground/league/celebrations/*/ack").authenticated().anyRequest().denyAll())
            .exceptionHandling(errors -> errors
                .authenticationEntryPoint((request, response, error) -> MyHomeAuthenticationFilter.problem(request, response, MyHomeAccessUseCase.Code.AUTH_ACCESS_MISSING))
                .accessDeniedHandler((request, response, error) -> MyHomeAuthenticationFilter.problem(request, response, MyHomeAccessUseCase.Code.AUTH_FORBIDDEN)))
            .addFilterBefore(new MyHomeAuthenticationFilter(access), AnonymousAuthenticationFilter.class);
        return http.build();
    }
}
