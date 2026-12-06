package com.pinpop.community.bootstrap;

import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.community.api.CommunityAuthenticationFilter;
import com.pinpop.community.api.CommunityController;
import com.pinpop.community.api.CommunityWire;
import com.pinpop.community.application.port.in.CommunityAccessUseCase;
import com.pinpop.community.application.port.in.CommunityPlaceImageUseCase;
import com.pinpop.community.application.port.in.CommunityPostUseCase;
import com.pinpop.community.application.service.CommunityAccessService;
import com.pinpop.community.application.service.CommunityPostService;
import com.pinpop.community.application.service.CommunitySocialService;
import com.pinpop.community.infrastructure.JdbcCommunitySocialStore;
import com.pinpop.community.api.CommunitySocialController;
import com.pinpop.community.api.CommunityOperatorController;
import com.pinpop.community.application.port.in.CommunityOperatorUseCase;
import com.pinpop.community.application.service.CommunityOperatorService;
import com.pinpop.community.application.service.CommunityMaintenanceService;
import com.pinpop.community.infrastructure.JdbcCommunityOperatorStore;
import com.pinpop.community.infrastructure.JdbcCommunityMaintenanceStore;
import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import com.pinpop.community.application.port.in.CommunitySocialUseCase;
import com.pinpop.community.infrastructure.JdbcCommunityStore;
import com.pinpop.myhome.application.port.in.author.CommunityAuthorUseCase;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.application.port.in.sharing.SharedPlaceUseCase;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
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

/**
 * Community composition. Requires {@code pinpop.community.enabled} and My Home; the gate re-checks V57 and the V56 author
 * readiness without ever failing startup or registering an auth schema requirement, so a missing V57 closes only the community.
 */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class CommunityConfiguration {
    static final String PREFIX = "/api/v1/community";

    // Registered whenever Native auth serves; with the flag off or the gate closed every route answers 503 COMMUNITY_UNAVAILABLE.
    @Bean
    @ConditionalOnProperty(name = {"pinpop.auth.enabled", "pinpop.auth.serving-enabled", "PINPOP_NATIVE_AUTH_ENABLED"}, havingValue = "true")
    CommunityController communityController(ObjectProvider<CommunityPostUseCase> posts, ObjectProvider<CommunityPlaceImageUseCase> images) {
        return new CommunityController(posts, images);
    }

    @Bean
    @ConditionalOnProperty(name = {"pinpop.auth.enabled", "pinpop.auth.serving-enabled", "PINPOP_NATIVE_AUTH_ENABLED"}, havingValue = "true")
    CommunitySocialController communitySocialController(ObjectProvider<CommunitySocialUseCase> social) { return new CommunitySocialController(social); }

    @Bean
    @ConditionalOnProperty(name = {"pinpop.auth.enabled", "pinpop.auth.serving-enabled"}, havingValue = "true")
    CommunityOperatorController communityOperatorController(ObjectProvider<CommunityOperatorUseCase> operators) {
        return new CommunityOperatorController(operators, () -> {
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            return authentication != null && authentication.isAuthenticated() && authentication.getPrincipal() instanceof RequestPrincipal principal
                ? principal.userId() : null;
        });
    }

    /** Retention runs on V57 readiness alone (not the serving flag), on at most one instance per tick. */
    @Bean CommunityMaintenanceScheduler communityMaintenanceScheduler(ObjectProvider<JdbcClient> clients, ObjectProvider<JdbcTransactionManager> managers,
            ObjectProvider<MeterRegistry> registries) {
        var jdbc = clients.getIfUnique();
        var manager = managers.getIfUnique();
        if (jdbc == null || manager == null) return new CommunityMaintenanceScheduler(() -> CommunityGate.State.CLOSED, () -> 0, new SimpleMeterRegistry());
        var readiness = new CommunityGate(true, jdbc, () -> true);
        return new CommunityMaintenanceScheduler(readiness::state, new CommunityMaintenanceService(new JdbcCommunityMaintenanceStore(jdbc),
            new CommunityJdbcTransactions(manager, 10), null), registries.getIfUnique(SimpleMeterRegistry::new));
    }

    @Bean CommunityAccessUseCase communityAccessUseCase(AuthRuntimeSettings auth, ObjectProvider<ResolveSessionUseCase> sessions) {
        return bearer -> {
            if (!auth.enabled()) throw new CommunityAccessUseCase.Denied(CommunityAccessUseCase.Code.AUTH_DISABLED);
            if (!auth.nativeEnabled()) throw new CommunityAccessUseCase.Denied(CommunityAccessUseCase.Code.AUTH_CHANNEL_DISABLED);
            try {
                var resolver = sessions.getIfUnique();
                if (resolver == null) throw new IllegalStateException();
                return new CommunityAccessService(resolver).resolve(bearer);
            } catch (CommunityAccessUseCase.Denied denied) { throw denied; }
            catch (RuntimeException unavailable) { throw new CommunityAccessUseCase.Denied(CommunityAccessUseCase.Code.AUTH_INTERNAL_RETRYABLE); }
        };
    }

    @Bean CommunityGate communityGate(Environment environment, ObjectProvider<JdbcClient> clients, ObjectProvider<CommunityAuthorUseCase> authors) {
        boolean home = CommunityGate.flag(environment.getProperty("pinpop.myhome.enabled", "false"), "My Home");
        boolean community = CommunityGate.flag(environment.getProperty("pinpop.community.enabled", "false"), "community");
        if (!home || !community) return CommunityGate.closed();
        return new CommunityGate(true, clients.getIfUnique(), new DeferredCommunityAuthors(authors)::ready);
    }

    @Bean SmartInitializingSingleton communityActivation(CommunityGate gate, ObjectProvider<JdbcClient> clients, ObjectProvider<JdbcTransactionManager> managers,
            ObjectProvider<MeterRegistry> registries, ObjectProvider<CommunityAuthorUseCase> authors, ObjectProvider<SharedPlaceUseCase> places,
            ObjectProvider<OperatorAuthority> operatorAuthorities, Environment environment, ConfigurableListableBeanFactory beans) {
        return () -> {
            var jdbc = clients.getIfUnique();
            var manager = managers.getIfUnique();
            var place = places.getIfAvailable();
            if (!gate.enabled() || jdbc == null || manager == null || place == null) return;
            var store = new JdbcCommunityStore(jdbc);
            var transactions = new CommunityJdbcTransactions(manager, 3);
            var deferredAuthors = new DeferredCommunityAuthors(authors);
            var registry = registries.getIfUnique(SimpleMeterRegistry::new);
            var degradation = new MicrometerCommunityDegradation(registry);
            var service = new CommunityPostService(store, transactions, deferredAuthors, place, CommunityWire::created, degradation);
            var social = new CommunitySocialService(store, new JdbcCommunitySocialStore(jdbc), transactions, deferredAuthors, place,
                CommunityWire::createdComment, System::nanoTime, degradation);
            // One bean serves both inbound ports so each ObjectProvider resolves a unique candidate.
            beans.registerSingleton("communityUseCase", new GatedCommunityUseCase(service, service, social, gate::state, registry));
            // R18: operator review opens only with the existing support operations setting and its OperatorAuthority.
            var authority = operatorAuthorities.getIfAvailable();
            if (authority != null && "true".equals(environment.getProperty("pinpop.support.ops-enabled", "false")))
                beans.registerSingleton("communityOperatorUseCase", new GatedCommunityOperatorUseCase(new CommunityOperatorService(store,
                    new JdbcCommunityOperatorStore(jdbc), transactions, authority, deferredAuthors), gate, registries.getIfUnique(SimpleMeterRegistry::new)));
            gate.state(); // Warm readiness outside request transactions; failure stays non-fatal.
        };
    }

    @Bean @Order(-6) SecurityFilterChain communitySecurityFilterChain(HttpSecurity http, CommunityAccessUseCase access) throws Exception {
        http.securityMatcher(request -> request.getRequestURI().equals(PREFIX) || request.getRequestURI().startsWith(PREFIX + "/"))
            .csrf(AbstractHttpConfigurer::disable).cors(AbstractHttpConfigurer::disable)
            .httpBasic(AbstractHttpConfigurer::disable).formLogin(AbstractHttpConfigurer::disable).logout(AbstractHttpConfigurer::disable)
            .requestCache(cache -> cache.disable()).sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(authorize -> authorize
                .requestMatchers(HttpMethod.GET, PREFIX + "/posts", PREFIX + "/posts/*", PREFIX + "/attachable-places",
                    PREFIX + "/posts/*/places/*/image", PREFIX + "/posts/*/comments", PREFIX + "/best", PREFIX + "/blocks").authenticated()
                .requestMatchers(HttpMethod.POST, PREFIX + "/posts", PREFIX + "/posts/*/places/*/save", PREFIX + "/posts/*/comments",
                    PREFIX + "/reports", PREFIX + "/blocks").authenticated()
                .requestMatchers(HttpMethod.PUT, PREFIX + "/posts/*", PREFIX + "/comments/*", PREFIX + "/posts/*/reactions/*").authenticated()
                .requestMatchers(HttpMethod.DELETE, PREFIX + "/posts/*", PREFIX + "/comments/*", PREFIX + "/posts/*/reactions/*",
                    PREFIX + "/blocks/*").authenticated()
                .anyRequest().denyAll())
            .exceptionHandling(errors -> errors
                .authenticationEntryPoint((request, response, error) -> CommunityAuthenticationFilter.problem(response, CommunityAccessUseCase.Code.AUTH_ACCESS_MISSING))
                .accessDeniedHandler((request, response, error) -> CommunityAuthenticationFilter.problem(response, CommunityAccessUseCase.Code.AUTH_FORBIDDEN)))
            .addFilterBefore(new CommunityAuthenticationFilter(access), AnonymousAuthenticationFilter.class);
        return http.build();
    }
}
