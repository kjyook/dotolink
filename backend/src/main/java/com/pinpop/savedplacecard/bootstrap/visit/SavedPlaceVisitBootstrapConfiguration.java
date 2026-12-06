package com.pinpop.savedplacecard.bootstrap.visit;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.api.visit.SavedPlaceVisitController;
import com.pinpop.savedplacecard.api.visit.SavedPlaceVisitObservationSink;
import com.pinpop.savedplacecard.bootstrap.database.visitv1.SavedPlaceVisitSchemaRequirement;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.WebSecurityCustomizer;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.util.matcher.RequestMatcher;

/** Always-present route shell plus default-off API-only visit runtime composition. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import({SavedPlaceVisitController.class, com.pinpop.savedplacecard.api.visit.LocationVisitController.class})
public class SavedPlaceVisitBootstrapConfiguration {

	@Bean
	SavedPlaceVisitSettings savedPlaceVisitSettings(Environment environment) {
		return SavedPlaceVisitSettings.from(environment);
	}

	@Bean
	SavedPlaceVisitRuntimeState savedPlaceVisitRuntimeState(
			SavedPlaceVisitSettings settings, AuthRuntimeSettings auth) {
		return new SavedPlaceVisitRuntimeState(settings, auth);
	}

	@Bean
	SavedPlaceVisitObservationSink savedPlaceVisitObservationSink(
			ObjectProvider<MeterRegistry> registries) {
		MeterRegistry registry = registries.getIfAvailable();
		return registry == null ? (operation, outcome, reason, duration) -> { }
				: new MicrometerSavedPlaceVisitObservationSink(registry);
	}

	@Bean
	@ConditionalOnProperty(
			name = "pinpop.saved-place-visit.enabled", havingValue = "true")
	SavedPlaceVisitSchemaRequirement savedPlaceVisitSchemaRequirement() {
		return new SavedPlaceVisitSchemaRequirement();
	}

	@Bean
	SavedPlaceVisitGraphActivator savedPlaceVisitGraphActivator(
			SavedPlaceVisitSettings settings,
			AuthRuntimeSettings auth,
			ObjectProvider<ResolveSessionUseCase> sessions,
			ObjectProvider<JdbcClient> jdbcClients,
			ObjectProvider<JdbcTransactionManager> transactionManagers,
			@Qualifier("postgresqlAuthHealthIndicator")
			ObjectProvider<HealthIndicator> databaseReadiness,
			SavedPlaceVisitRuntimeState runtimeState,
			ConfigurableListableBeanFactory beanFactory, Environment environment) {
		return new SavedPlaceVisitGraphActivator(settings, auth, sessions, jdbcClients,
				transactionManagers, databaseReadiness, runtimeState, beanFactory, environment);
	}

	@Bean
	WebSecurityCustomizer savedPlaceVisitWebSecurityCustomizer() {
		SavedPlaceVisitHttpFirewall firewall = new SavedPlaceVisitHttpFirewall();
		return web -> web.httpFirewall(firewall);
	}

	@Bean
	@Order(0)
	SecurityFilterChain savedPlaceVisitSecurityFilterChain(
			HttpSecurity http,
			AuthRuntimeSettings settings,
			ObjectProvider<ResolveSessionUseCase> resolver,
			AuthSecurityCookies cookies,
			AuthRequestSecurity requestSecurity,
			AuthProblemWriter problems,
			AuthCookieWriter cookieWriter) throws Exception {
		RequestMatcher visitRoutes = request -> SavedPlaceVisitAuthenticationFilter
				.VISIT_ROUTE.matcher(request.getRequestURI()).matches();
		SavedPlaceVisitAuthenticationFilter authentication =
				new SavedPlaceVisitAuthenticationFilter(settings, resolver, cookies,
						requestSecurity, problems, cookieWriter);
		http.securityMatcher(visitRoutes)
				.csrf(AbstractHttpConfigurer::disable)
				.cors(AbstractHttpConfigurer::disable)
				.httpBasic(AbstractHttpConfigurer::disable)
				.formLogin(AbstractHttpConfigurer::disable)
				.logout(AbstractHttpConfigurer::disable)
				.requestCache(cache -> cache.disable())
				.sessionManagement(session -> session
						.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(authorize -> authorize
						.requestMatchers(HttpMethod.PUT,
								"/api/v1/saved-place-cards/*/visit-plan").authenticated()
						.requestMatchers(HttpMethod.DELETE,
								"/api/v1/saved-place-cards/*/visit-plan").authenticated()
						.requestMatchers(HttpMethod.POST,
								"/api/v1/saved-place-cards/*/visits", "/api/v2/saved-place-cards/*/visits").authenticated()
						.requestMatchers(HttpMethod.GET,
								"/api/v1/saved-place-cards/*/visit-state", "/api/v2/saved-place-cards/*/visit-state").authenticated()
						.anyRequest().denyAll())
				.exceptionHandling(exceptions -> exceptions
						.authenticationEntryPoint((request, response, failure) ->
								problems.write(request, response,
										com.pinpop.auth.application.port.in.session
												.AuthSessionException.Code.AUTH_ACCESS_MISSING))
						.accessDeniedHandler((request, response, failure) ->
								problems.write(request, response,
										com.pinpop.auth.application.port.in.session
												.AuthSessionException.Code.AUTH_FORBIDDEN)))
				.addFilterBefore(authentication, AnonymousAuthenticationFilter.class)
				.anonymous(Customizer.withDefaults());
		return http.build();
	}
}
