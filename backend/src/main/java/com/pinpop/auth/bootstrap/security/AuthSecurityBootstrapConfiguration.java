package com.pinpop.auth.bootstrap.security;

import com.pinpop.auth.api.account.KakaoUnlinkWebhookController;
import com.pinpop.auth.api.security.AccessAuthenticationFilter;
import com.pinpop.auth.api.security.AuthApiExceptionHandler;
import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthJsonRequestDecoder;
import com.pinpop.auth.api.security.AuthHandoffCookieProjector;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.api.security.CredentialRoutePrecheckFilter;
import com.pinpop.auth.api.session.AuthBootstrapController;
import com.pinpop.auth.api.session.AuthSessionController;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.auth.application.service.operator.OperatorAuthorityService;
import com.pinpop.auth.infrastructure.operator.JdbcOperatorAuthorityStore;
import com.pinpop.auth.application.port.in.session.AuthAcceleratorReadinessContributor;
import com.pinpop.auth.application.service.session.AuthAcceleratorReadiness;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.runtime.bootstrap.WorkerRuntime;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.http.HttpMethod;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/** Explicit stateless API chain installed in the same commit as Spring Security. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import({
		AuthApiExceptionHandler.class,
		AuthBootstrapController.class,
		AuthSessionController.class,
		KakaoUnlinkWebhookController.class,
        AuthSecurityBootstrapConfiguration.PhotoOnlyAuthorityConfiguration.class
})
public class AuthSecurityBootstrapConfiguration {

    @ApiRuntime
    @Conditional(PhotoOnlyAuthority.class)
    public static class PhotoOnlyAuthorityConfiguration {
        @Bean
        OperatorAuthority photoOnlyOperatorAuthority(JdbcClient jdbc) {
            return new OperatorAuthorityService(new JdbcOperatorAuthorityStore(jdbc));
        }
    }

    static final class PhotoOnlyAuthority implements Condition {
        @Override public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Environment env = context.getEnvironment();
            return enabled(env, "pinpop.auth.enabled") && enabled(env, "pinpop.auth.serving-enabled")
                    && (enabled(env, "pinpop.place-photo-repair-ops.enabled")
                        || enabled(env, "pinpop.place-enrichment-ops.enabled"))
                    && !enabled(env, "pinpop.announcements.enabled") && !enabled(env, "pinpop.support.enabled")
                    && !enabled(env, "pinpop.support.ops-enabled");
        }

        private static boolean enabled(Environment env, String key) {
            return Boolean.TRUE.equals(env.getProperty(key, Boolean.class, false));
        }
    }

	private static final Set<String> AUTHENTICATED_ASYNC_POST_ROUTES = Set.of(
			"/api/v1/extraction-previews",
			"/api/v1/place-candidate-resolutions",
			"/api/v2/place-candidate-resolutions", "/api/v3/place-candidate-resolutions",
			"/api/v2/place-candidate-resolutions/quality",
			"/api/v2/place-searches", "/api/v3/place-searches",
            "/api/v2/map-place-searches", "/api/v3/map-place-searches",
            "/api/v2/saved-place-cards/from-map", "/api/v3/saved-place-cards/from-map",
			"/api/v2/place-address-searches", "/api/v3/place-address-searches",
			"/api/v2/place-selection-proofs", "/api/v3/place-selection-proofs",
			"/api/v2/saved-place-cards/source-information-comparisons", "/api/v3/saved-place-cards/source-information-comparisons",
			"/api/v2/saved-place-cards/batch", "/api/v3/saved-place-cards/batch",
			"/api/v2/saved-place-walking-routes");

	static boolean authenticatedAsyncPostDispatch(HttpServletRequest request) {
		return request.getDispatcherType() == DispatcherType.ASYNC
				&& "POST".equals(request.getMethod())
				&& AUTHENTICATED_ASYNC_POST_ROUTES.contains(request.getRequestURI());
	}

	@Bean
	AuthRuntimeSettings authRuntimeSettings(Environment environment) {
		return new AuthRuntimeSettings(
				flag(environment, "pinpop.auth.enabled"),
				flag(environment, "pinpop.auth.serving-enabled"),
				flag(environment, "PINPOP_KAKAO_LOGIN_ENABLED"),
				flag(environment, "PINPOP_KAKAO_SYNC_ENABLED"),
				flag(environment, "PINPOP_NATIVE_AUTH_ENABLED"),
				flag(environment, "pinpop.auth.kakao.unlink-ingress-enabled"),
				environment.getProperty("PINPOP_WEB_PUBLIC_ORIGIN", ""),
				environment.getProperty("PINPOP_AUTH_TERMS_VERSION", ""),
				environment.getProperty("PINPOP_AUTH_PRIVACY_VERSION", ""),
				environment.getProperty("PINPOP_KAKAO_LOGIN_APP_ID", ""));
	}

	@Bean
	AuthAcceleratorReadiness authAcceleratorReadiness(AuthRuntimeSettings settings,
			ObjectProvider<AuthAcceleratorReadinessContributor> contributors) {
		return new AuthAcceleratorReadiness(settings.syncEnabled(),
				() -> contributors.orderedStream().toList());
	}

	@Bean
	AuthSecurityCookies authSecurityCookies() {
		return new AuthSecurityCookies();
	}

	@Bean
	AuthCookieWriter authCookieWriter() {
		return new AuthCookieWriter();
	}

	@Bean
	AuthHandoffCookieProjector authHandoffCookieProjector(AuthCookieWriter cookies) {
		return new AuthHandoffCookieProjector(cookies);
	}

	@Bean
	AuthProblemWriter authProblemWriter() {
		return new AuthProblemWriter();
	}

	@Bean
	AuthJsonRequestDecoder authJsonRequestDecoder() {
		return new AuthJsonRequestDecoder();
	}

	@Bean
	AuthRequestSecurity authRequestSecurity(AuthRuntimeSettings settings,
			AuthSecurityCookies cookies) {
		return new AuthRequestSecurity(settings, cookies);
	}

	@Bean
	AccessAuthenticationFilter accessAuthenticationFilter(AuthRuntimeSettings settings,
			ObjectProvider<ResolveSessionUseCase> resolver, AuthSecurityCookies cookies,
			AuthRequestSecurity requestSecurity, AuthProblemWriter problems,
			AuthCookieWriter cookieWriter, AuthJsonRequestDecoder json) {
		return new AccessAuthenticationFilter(settings, resolver, cookies, requestSecurity,
				problems, cookieWriter, json);
	}

	@Bean
	CredentialRoutePrecheckFilter credentialRoutePrecheckFilter(AuthSecurityCookies cookies,
			AuthRuntimeSettings settings, AuthRequestSecurity requestSecurity,
			AuthProblemWriter problems) {
		return new CredentialRoutePrecheckFilter(settings, cookies, requestSecurity, problems);
	}

	static final String PET_COMPANION_PREFIX = "/api/v1/pet";

	/**
	 * Dedicated pet companion chain: only the two exact Native Bearer routes authenticate; anything else under the
	 * prefix is denied before the feature. The gate inside the feature answers 503 while it is closed.
	 */
	@Bean
	@Order(-7)
	SecurityFilterChain petCompanionSecurityFilterChain(HttpSecurity http,
			AccessAuthenticationFilter authenticationFilter,
			AuthProblemWriter problems) throws Exception {
		http.securityMatcher(request -> PET_COMPANION_PREFIX.equals(request.getRequestURI())
						|| request.getRequestURI().startsWith(PET_COMPANION_PREFIX + "/"))
				.csrf(AbstractHttpConfigurer::disable)
				.cors(AbstractHttpConfigurer::disable)
				.httpBasic(AbstractHttpConfigurer::disable)
				.formLogin(AbstractHttpConfigurer::disable)
				.logout(AbstractHttpConfigurer::disable)
				.requestCache(cache -> cache.disable())
				.sessionManagement(session -> session
						.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(authorize -> authorize
						.requestMatchers(AccessAuthenticationFilter::petCompanionRoute).authenticated()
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
				.addFilterBefore(authenticationFilter, AnonymousAuthenticationFilter.class)
				.anonymous(Customizer.withDefaults());
		return http.build();
	}

	@Bean
	SecurityFilterChain authSecurityFilterChain(HttpSecurity http,
			CredentialRoutePrecheckFilter credentialPrecheck,
			AccessAuthenticationFilter authenticationFilter,
			AuthProblemWriter problems) throws Exception {
		http.csrf(AbstractHttpConfigurer::disable)
				.cors(AbstractHttpConfigurer::disable)
				.httpBasic(AbstractHttpConfigurer::disable)
				.formLogin(AbstractHttpConfigurer::disable)
				.logout(AbstractHttpConfigurer::disable)
				.requestCache(cache -> cache.disable())
				.sessionManagement(session -> session
						.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(authorize -> authorize
                        .requestMatchers("/api/v1/client-release-policy/ios").permitAll()
						.requestMatchers(AccessAuthenticationFilter::naverBookmarkImportRoute).authenticated()
						.requestMatchers(AccessAuthenticationFilter::announcementPublicRoute).permitAll()
                        .requestMatchers(AccessAuthenticationFilter::announcementSupportPrivateRoute).authenticated()
                        .requestMatchers(AccessAuthenticationFilter::extractionHistoryRoute).authenticated()
                        .requestMatchers(AuthSecurityBootstrapConfiguration::authenticatedAsyncPostDispatch)
								.permitAll()
						.requestMatchers(HttpMethod.GET, "/api/v3/extraction-source-capabilities").permitAll()
						.requestMatchers(HttpMethod.GET, "/api/v1/health", "/actuator/health",
								"/actuator/health/liveness", "/actuator/health/readiness",
								"/actuator/prometheus")
								.permitAll()
						.requestMatchers(HttpMethod.HEAD, "/actuator/health",
								"/actuator/health/liveness", "/actuator/health/readiness").permitAll()
						.requestMatchers("/actuator", "/actuator/**").denyAll()
						.requestMatchers(HttpMethod.POST, "/api/v1/extraction-previews",
								"/api/v1/place-candidate-resolutions",
								"/api/v2/place-candidate-resolutions", "/api/v3/place-candidate-resolutions",
								"/api/v2/place-candidate-resolutions/quality",
								"/api/v2/place-searches", "/api/v3/place-searches",
            "/api/v2/map-place-searches", "/api/v3/map-place-searches",
            "/api/v2/saved-place-cards/from-map", "/api/v3/saved-place-cards/from-map",
								"/api/v2/place-address-searches", "/api/v3/place-address-searches",
								"/api/v2/place-selection-proofs", "/api/v3/place-selection-proofs",
								"/api/v2/saved-place-walking-routes").authenticated()
						.requestMatchers(HttpMethod.GET,
								"/api/v1/auth/bootstrap",
                                "/api/v1/auth/apple/bootstrap",
                                "/api/v1/auth/kakao/native-capabilities",
								"/api/v1/auth/kakao/callback",
								"/api/v1/auth/signup-continuations/current").permitAll()
						.requestMatchers(HttpMethod.POST,
								"/api/v1/auth/csrf",
								"/api/v1/auth/kakao/login-attempts",
                                "/api/v1/auth/apple/login-attempts",
                                "/api/v1/auth/apple/login-attempts/complete",
                                "/api/v1/auth/kakao/native-login-attempts",
                                "/api/v1/auth/kakao/native-login-attempts/complete",
								"/api/v1/auth/signup-continuations/complete",
								"/api/v1/auth/signup-continuations/cancel",
								"/api/v1/auth/native-tickets/exchange",
								"/api/v1/auth/session/refresh",
								"/api/v1/auth/providers/kakao/unlink-events").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/recommendation-preferences").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/recommendation-preferences").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/recommendations/my-places", "/api/v1/recommendations/places").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v2/recommendations").authenticated()
						.requestMatchers(HttpMethod.GET, "/api/v1/auth/me").authenticated()
						.requestMatchers(HttpMethod.POST,
								"/api/v1/auth/native-sessions/confirm",
								"/api/v1/auth/policy-acceptances").authenticated()
						.requestMatchers(HttpMethod.POST,
								"/api/v1/saved-place-cards/batch",
                                "/api/v2/saved-place-cards/batch", "/api/v3/saved-place-cards/batch",
                                "/api/v2/saved-place-cards/source-information-comparisons", "/api/v3/saved-place-cards/source-information-comparisons",
								"/api/v1/extraction-jobs", "/api/v2/extraction-jobs", "/api/v3/extraction-jobs",
								"/api/v1/extraction-jobs/*/retries", "/api/v2/extraction-jobs/*/retries", "/api/v3/extraction-jobs/*/retries",
								"/api/v1/native-notifications/resolutions", "/api/v3/native-notifications/resolutions").authenticated()
						.requestMatchers(HttpMethod.GET,
								"/api/v1/saved-place-cards",
								"/api/v1/saved-place-cards/*",
                                "/api/v2/saved-place-card-details/**",
								"/api/v2/saved-place-map-pins",
								"/api/v1/extraction-jobs", "/api/v2/extraction-jobs", "/api/v3/extraction-jobs",
								"/api/v1/extraction-jobs/*", "/api/v3/extraction-jobs/*",
								"/api/v1/extraction-jobs/*/result", "/api/v2/extraction-jobs/*/result", "/api/v3/extraction-jobs/*/result",
								"/api/v1/native-notifications/extractions", "/api/v3/native-notifications/extractions",
								"/api/v1/native-notifications/extractions/summary", "/api/v3/native-notifications/extractions/summary").authenticated()
						.requestMatchers(HttpMethod.PUT,
								"/api/v1/extraction-jobs/*/dismissal", "/api/v3/extraction-jobs/*/dismissal",
								"/api/v1/native-share-ingestion/grants/*",
								"/api/v1/native-notifications/devices/*",
								"/api/v1/native-notifications/extractions/*/read", "/api/v3/native-notifications/extractions/*/read").authenticated()
						.requestMatchers(HttpMethod.DELETE,
								"/api/v1/auth/sessions/current",
								"/api/v1/auth/sessions",
								"/api/v1/auth/account",
								"/api/v1/native-share-ingestion/grants/*",
								"/api/v1/native-notifications/devices/*").authenticated()
						.requestMatchers("/api/**").denyAll()
						.anyRequest().permitAll())
				.exceptionHandling(exceptions -> exceptions
						.authenticationEntryPoint((request, response, failure) ->
								problems.write(request, response,
										com.pinpop.auth.application.port.in.session
												.AuthSessionException.Code.AUTH_ACCESS_MISSING))
						.accessDeniedHandler((request, response, failure) ->
								problems.write(request, response,
										com.pinpop.auth.application.port.in.session
												.AuthSessionException.Code.AUTH_FORBIDDEN)))
				.addFilterBefore(credentialPrecheck, UsernamePasswordAuthenticationFilter.class)
				.addFilterBefore(authenticationFilter, AnonymousAuthenticationFilter.class)
				.anonymous(Customizer.withDefaults());
		return http.build();
	}

	private static boolean flag(Environment environment, String key) {
		String value = environment.getProperty(key, "false");
		if (!("true".equals(value) || "false".equals(value))) {
			throw new IllegalArgumentException(key + " must be exact lowercase true or false");
		}
		return Boolean.parseBoolean(value);
	}
}

/** Worker admission needs current operator authority without enabling HTTP auth or sessions. */
@WorkerRuntime
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="pinpop.place-enrichment-ops.enabled",havingValue="true")
class OperatorEnrichmentWorkerAuthorityConfiguration {
    @Bean OperatorAuthority enrichmentOperatorAuthority(JdbcClient jdbc,org.springframework.jdbc.support.JdbcTransactionManager manager) {
        var service=new OperatorAuthorityService(new JdbcOperatorAuthorityStore(jdbc));
        var required=new org.springframework.transaction.support.TransactionTemplate(manager);
        required.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_MANDATORY);
        return new OperatorAuthority() {
            @Override public java.util.Map<java.util.UUID,AccountState> lockAccounts(java.util.List<java.util.UUID> subjects) {
                return required.execute(status->service.lockAccounts(subjects));
            }
            @Override public Set<Capability> capabilities(java.util.UUID actor) {
                return required.execute(status->service.capabilities(actor));
            }
        };
    }
}
