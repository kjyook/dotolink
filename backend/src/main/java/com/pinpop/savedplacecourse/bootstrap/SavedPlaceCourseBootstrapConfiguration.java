package com.pinpop.savedplacecourse.bootstrap;

import java.time.Clock;
import java.time.Duration;
import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.application.port.in.courseprojection.CoursePlaceProjectionUseCase;
import com.pinpop.savedplacecourse.api.SavedPlaceCourseController;
import com.pinpop.savedplacecourse.api.SavedPlaceCourseObservationSink;
import com.pinpop.savedplacecourse.api.SavedPlaceCourseOwnerFenceHttpWriter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

@ApiRuntime
@ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
@Import(SavedPlaceCourseController.class)
public class SavedPlaceCourseBootstrapConfiguration {
    @Bean SavedPlaceCourseSettings savedPlaceCourseSettings(Environment environment) { return SavedPlaceCourseSettings.from(environment); }
    @Bean SavedPlaceCourseRuntimeState savedPlaceCourseRuntimeState(SavedPlaceCourseSettings settings,AuthRuntimeSettings auth) { return new SavedPlaceCourseRuntimeState(settings,auth); }
    @Bean SavedPlaceCourseOwnerFenceHttpWriter savedPlaceCourseOwnerFenceHttpWriter(AuthCookieWriter cookies,AuthProblemWriter problems) { return new SavedPlaceCourseAuthHttpBridge(cookies,problems); }
    @Bean SavedPlaceCourseObservationSink savedPlaceCourseObservationSink(ObjectProvider<MeterRegistry> registries) {
        return (operation,reason,nanos) -> {
            MeterRegistry registry=registries.getIfAvailable();
            if (registry!=null) registry.timer("pinpop.saved_place_courses.duration","operation",operation.name(),
                    "outcome",reason.equals("NONE") ? "SUCCESS" : "FAILURE","reason",reason).record(Duration.ofNanos(nanos));
        };
    }
    @Bean SavedPlaceCourseGraphActivator savedPlaceCourseGraphActivator(SavedPlaceCourseSettings settings,AuthRuntimeSettings auth,
            ObjectProvider<ResolveSessionUseCase> sessions,ObjectProvider<JdbcClient> clients,ObjectProvider<JdbcTransactionManager> managers,
            @Qualifier("postgresqlAuthHealthIndicator") ObjectProvider<HealthIndicator> health,ObjectProvider<CoursePlaceProjectionUseCase> projections,
            ObjectProvider<Clock> clocks,SavedPlaceCourseRuntimeState state,ConfigurableListableBeanFactory beans) {
        return new SavedPlaceCourseGraphActivator(settings,auth,sessions,clients,managers,health,projections,clocks,state,beans);
    }
    @Bean @Order(0)
    SecurityFilterChain savedPlaceCourseSecurityFilterChain(HttpSecurity http,AuthRuntimeSettings settings,ObjectProvider<ResolveSessionUseCase> sessions,
            AuthSecurityCookies cookies,AuthRequestSecurity security,AuthProblemWriter problems,AuthCookieWriter writer) throws Exception {
        var filter=new SavedPlaceCourseAuthenticationFilter(settings,sessions,cookies,security,problems,writer);
        http.securityMatcher(request -> SavedPlaceCourseAuthenticationFilter.ROUTES.matcher(request.getRequestURI()).matches())
            .csrf(AbstractHttpConfigurer::disable).cors(AbstractHttpConfigurer::disable).httpBasic(AbstractHttpConfigurer::disable)
            .formLogin(AbstractHttpConfigurer::disable).logout(AbstractHttpConfigurer::disable).requestCache(cache -> cache.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
            .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint((request,response,failure) -> problems.write(request, response,Code.AUTH_ACCESS_MISSING))
                    .accessDeniedHandler((request,response,failure) -> problems.write(request, response,Code.AUTH_FORBIDDEN)))
            .addFilterBefore(filter,AnonymousAuthenticationFilter.class).anonymous(Customizer.withDefaults());
        return http.build();
    }
}
