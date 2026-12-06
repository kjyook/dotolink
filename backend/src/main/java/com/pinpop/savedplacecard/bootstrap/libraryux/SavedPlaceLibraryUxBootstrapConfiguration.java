package com.pinpop.savedplacecard.bootstrap.libraryux;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryController;
import com.pinpop.savedplacecard.api.libraryux.RecentVisitsController;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryObservationSink;
import com.pinpop.savedplacecard.bootstrap.database.libraryux.SavedPlaceLibraryV9CatalogReadiness;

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

/** Always-present exact route shell plus default-off PP-195 graph. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import({SavedPlaceLibraryController.class, RecentVisitsController.class})
public class SavedPlaceLibraryUxBootstrapConfiguration {
	static final String COLLECTION = "/api/v2/saved-place-library";
	static final String CARD_PREFIX = COLLECTION + "/cards/";
	static final String RECENT_VISITS = COLLECTION + "/recent-visits";

	@Bean
	SavedPlaceLibraryUxSettings savedPlaceLibraryUxSettings(Environment environment) {
		return SavedPlaceLibraryUxSettings.from(environment);
	}

	@Bean
	SavedPlaceLibraryUxRuntimeState savedPlaceLibraryUxRuntimeState(
			SavedPlaceLibraryUxSettings settings, AuthRuntimeSettings auth) {
		return new SavedPlaceLibraryUxRuntimeState(settings, auth);
	}

	@Bean
	SavedPlaceLibraryObservationSink savedPlaceLibraryUxObservationSink(
			ObjectProvider<MeterRegistry> registries) {
		return new SavedPlaceLibraryUxObservationBridge(registries.getIfAvailable());
	}

	@Bean
	SavedPlaceLibraryUxGraphActivator savedPlaceLibraryUxGraphActivator(
			SavedPlaceLibraryUxSettings settings, AuthRuntimeSettings auth,
			Environment environment, ObjectProvider<ResolveSessionUseCase> sessions,
			ObjectProvider<JdbcClient> jdbc, ObjectProvider<JdbcTransactionManager> managers,
			@Qualifier("postgresqlAuthHealthIndicator") ObjectProvider<HealthIndicator> database,
			ObjectProvider<SavedPlaceLibraryV9CatalogReadiness> catalog,
			SavedPlaceLibraryUxRuntimeState state,
			ConfigurableListableBeanFactory beans) {
		return new SavedPlaceLibraryUxGraphActivator(settings, auth, environment, sessions,
				jdbc, managers, database, catalog, state, beans);
	}

	@Bean
	@Order(0)
	SecurityFilterChain savedPlaceLibraryUxSecurityFilterChain(
			HttpSecurity http, AuthRuntimeSettings auth,
			ObjectProvider<ResolveSessionUseCase> sessions, AuthSecurityCookies cookies,
			AuthRequestSecurity requestSecurity, AuthProblemWriter problems,
			AuthCookieWriter cookieWriter) throws Exception {
		RequestMatcher routes = request -> request.getRequestURI().equals(COLLECTION)
				|| request.getRequestURI().equals(RECENT_VISITS)
				|| request.getRequestURI().startsWith(CARD_PREFIX);
		SavedPlaceLibraryUxAuthenticationFilter authentication =
				new SavedPlaceLibraryUxAuthenticationFilter(auth, sessions, cookies,
						requestSecurity, problems, cookieWriter);
		http.securityMatcher(routes)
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
						.requestMatchers(HttpMethod.GET, RECENT_VISITS).authenticated()
						.requestMatchers(HttpMethod.GET, CARD_PREFIX + "*/keywords").authenticated()
						.requestMatchers(HttpMethod.GET, CARD_PREFIX + "*/favorite").authenticated()
						.requestMatchers(HttpMethod.PUT, CARD_PREFIX + "*/favorite").authenticated()
						.requestMatchers(HttpMethod.DELETE, CARD_PREFIX + "*").authenticated()
						.anyRequest().denyAll())
				.exceptionHandling(exceptions -> exceptions
						.authenticationEntryPoint((request, response, failure) -> problems.write(
								request, response, com.pinpop.auth.application.port.in.session
										.AuthSessionException.Code.AUTH_ACCESS_MISSING))
						.accessDeniedHandler((request, response, failure) -> problems.write(
								request, response, com.pinpop.auth.application.port.in.session
										.AuthSessionException.Code.AUTH_FORBIDDEN)))
				.addFilterBefore(authentication, AnonymousAuthenticationFilter.class);
		return http.build();
	}
}
