package com.pinpop.auth.bootstrap.login;

import java.net.http.HttpClient;
import java.time.Duration;

import com.pinpop.auth.api.login.AuthLoginController;
import com.pinpop.auth.api.login.AuthLoginController.HttpSettings;
import com.pinpop.auth.api.login.AuthLoginHandoffController;
import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthHandoffCookieProjector;
import com.pinpop.auth.api.security.AuthJsonRequestDecoder;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.CredentialRoutePrecheckFilter;
import com.pinpop.auth.application.port.in.login.CompleteLoginCallbackUseCase;
import com.pinpop.auth.application.port.in.login.ExchangeNativeTicketUseCase;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase;
import com.pinpop.auth.application.port.in.login.StartLoginUseCase;
import com.pinpop.auth.application.port.in.session.AuthAcceleratorReadinessContributor;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.in.session.SessionCookieProjectionUseCase;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.PolicyDescriptor;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.service.login.LoginAttemptService;
import com.pinpop.auth.application.service.login.LoginCallbackService;
import com.pinpop.auth.application.service.login.LoginRuntimeConfiguration;
import com.pinpop.auth.application.service.login.NativeTicketService;
import com.pinpop.auth.application.service.login.SignupContinuationService;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.auth.infrastructure.kakao.login.JdkKakaoLoginAdapter;
import com.pinpop.auth.infrastructure.kakao.login.JdkKakaoLoginAdapter.ProviderSettings;
import com.pinpop.runtime.bootstrap.ApiRuntime;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;

/** Composes the default-off interactive Kakao login capability on an auth-capable API. */
@ApiRuntime
@Conditional(AuthLoginEnabledCondition.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import(AuthHandoffBootstrapConfiguration.class)
public class AuthLoginBootstrapConfiguration {

	@Bean
	AuthLoginSettings authLoginSettings(Environment environment,
			AuthRuntimeSettings runtime) {
		return AuthLoginSettings.from(environment, runtime);
	}


	@Bean
	OAuthLoginProviderPort oauthLoginProviderPort(AuthLoginSettings settings) {
		HttpClient client = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(3))
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		return new JdkKakaoLoginAdapter(client, providerSettings(settings));
	}

	@Bean
	AuthLoginController authLoginController(StartLoginUseCase starts,
			CompleteLoginCallbackUseCase callbacks, AuthJsonRequestDecoder json,
			AuthRequestSecurity security, CredentialRoutePrecheckFilter precheck,
			AuthCookieWriter cookies, AuthHandoffCookieProjector handoffCookies,
			AuthLoginSettings settings) {
		return new AuthLoginController(starts, callbacks, json, security, precheck, cookies,
				handoffCookies, new HttpSettings(settings.nativeEnabled(),
						settings.nativeCallbackUri()));
	}

	@Bean
	StartLoginUseCase startLoginUseCase(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthCryptoPort crypto,
			OAuthLoginProviderPort provider, LoginRuntimeConfiguration configuration) {
		return new LoginAttemptService(transactions, persistence, crypto, provider,
				configuration);
	}

	@Bean
	CompleteLoginCallbackUseCase completeLoginCallbackUseCase(
			AuthTransactionPort transactions, AuthPersistencePort persistence,
			AuthCryptoPort crypto, OAuthLoginProviderPort provider,
			IssueSessionUseCase sessions, LoginRuntimeConfiguration configuration,
			ObjectProvider<AuthObservationPort> observations) {
		return new LoginCallbackService(transactions, persistence, crypto, provider,
				sessions, configuration, observation(observations));
	}



	@Bean
	@Conditional(AuthKakaoSyncEnabledCondition.class)
	AuthAcceleratorReadinessContributor kakaoSyncReadiness(
			AuthPersistencePort persistence, LoginRuntimeConfiguration configuration) {
		if (!configuration.syncEnabled()) {
			throw new IllegalStateException(
					"Kakao Sync contributor requires enabled runtime configuration");
		}
		if (!persistence.isKakaoPolicyMappingHistoricallyCompatible(
						new PolicyDescriptor(configuration.termsVersion(),
								configuration.privacyVersion(), configuration.termsTag(),
								configuration.privacyTag()))) {
			throw new IllegalStateException(
					"Kakao Sync policy mapping conflicts with persisted history");
		}
		return () -> AuthAcceleratorReadinessContributor.Status.READY;
	}

	private static AuthObservationPort observation(
			ObjectProvider<AuthObservationPort> observations) {
		return observations.getIfAvailable(() -> ignored -> { });
	}

	private static ProviderSettings providerSettings(AuthLoginSettings settings) {
		return new ProviderSettings(settings.restApiKey(), settings.clientSecret(),
				settings.redirectUri(), settings.nativeProviderRedirectUri(), settings.policyDescriptor(),
				settings.authorizeEndpoint(), settings.tokenEndpoint(),
				settings.profileEndpoint(), settings.termsEndpoint(), settings.appId(), settings.tokenInfoEndpoint());
	}
}
