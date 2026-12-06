package com.pinpop.savedplacecard.bootstrap.query.libraryv2;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryController;
import com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryHttpObservationSink;
import com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2CatalogReadiness;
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
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.util.matcher.RequestMatcher;

/** Always-present exact route shell plus default-off library query graph. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import(SavedPlaceLibraryController.class)
public class SavedPlaceLibraryBootstrapConfiguration {

	static final String COLLECTION = "/api/v2/saved-place-cards";

	@Bean
	SavedPlaceLibrarySettings savedPlaceLibrarySettings(Environment environment) {
		return SavedPlaceLibrarySettings.from(environment);
	}

	@Bean
	SavedPlaceLibraryRuntimeState savedPlaceLibraryRuntimeState(
			SavedPlaceLibrarySettings settings, AuthRuntimeSettings auth) {
		return new SavedPlaceLibraryRuntimeState(settings, auth);
	}

	@Bean
	SavedPlaceLibraryHttpObservationSink savedPlaceLibraryHttpObservationSink(
			ObjectProvider<MeterRegistry> registries) {
		return new SavedPlaceLibraryObservationBridge(registries.getIfAvailable());
	}

	@Bean
	SavedPlaceLibraryGraphActivator savedPlaceLibraryGraphActivator(
			SavedPlaceLibrarySettings settings,
			AuthRuntimeSettings auth,
			Environment environment,
			ObjectProvider<ResolveSessionUseCase> sessions,
			ObjectProvider<JdbcClient> jdbcClients,
			ObjectProvider<JdbcTransactionManager> transactionManagers,
			@Qualifier("postgresqlAuthHealthIndicator")
			ObjectProvider<HealthIndicator> databaseReadiness,
			ObjectProvider<SavedPlaceLibraryV2CatalogReadiness> catalogReadiness,
			SavedPlaceLibraryRuntimeState runtimeState,
			ConfigurableListableBeanFactory beanFactory) {
		return new SavedPlaceLibraryGraphActivator(
				settings, auth, environment, sessions, jdbcClients, transactionManagers,
				databaseReadiness, catalogReadiness, runtimeState, beanFactory);
	}

	@Bean
	@Order(0)
	SecurityFilterChain savedPlaceLibrarySecurityFilterChain(
			HttpSecurity http,
			AuthRuntimeSettings settings,
			ObjectProvider<ResolveSessionUseCase> resolvers,
			AuthSecurityCookies cookies,
			AuthRequestSecurity requestSecurity,
			AuthProblemWriter problems,
			AuthCookieWriter cookieWriter) throws Exception {
		RequestMatcher collection = request -> COLLECTION.equals(request.getRequestURI());
		SavedPlaceLibraryAuthenticationFilter authentication =
				new SavedPlaceLibraryAuthenticationFilter(
						settings, resolvers, cookies, requestSecurity, problems, cookieWriter);
		http.securityMatcher(collection)
				.csrf(AbstractHttpConfigurer::disable)
				.cors(AbstractHttpConfigurer::disable)
				.httpBasic(AbstractHttpConfigurer::disable)
				.formLogin(AbstractHttpConfigurer::disable)
				.logout(AbstractHttpConfigurer::disable)
				.requestCache(cache -> cache.disable())
				.sessionManagement(session -> session
						.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(authorize -> authorize
						.requestMatchers(HttpMethod.GET, COLLECTION).authenticated()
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
				.addFilterBefore(authentication, AnonymousAuthenticationFilter.class);
		return http.build();
	}
}
