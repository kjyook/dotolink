package com.pinpop.auth.bootstrap.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.net.URI;

import com.pinpop.auth.api.login.AuthLoginController;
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
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthAcceleratorReadinessContributor;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.KeyedDigest;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort;
import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.PolicyDescriptor;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.auth.domain.login.LoginProtocol;
import com.pinpop.auth.domain.model.AuthChannel;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

class AuthLoginCompositionTest {

	@Test
	void localComposeOptInWiresDistinctProviderCallbacks() {
		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, false, true))
				.withPropertyValues(enabledProperties())
				.withPropertyValues(
						"spring.profiles.active=api,local-compose",
						"PINPOP_NATIVE_KAKAO_PROVIDER_CALLBACK_ENABLED=true",
						"PINPOP_NATIVE_API_PUBLIC_ORIGIN=https://api.example.test",
						"PINPOP_NATIVE_CALLBACK_URI=pinpop-dev://auth/kakao/callback")
				.run(result -> {
					assertThat(result).hasNotFailed();
					var provider = result.getBean(OAuthLoginProviderPort.class);
					var request = new OAuthLoginProviderPort.AuthorizationRequest(
							LoginProtocol.opaque32(new byte[32]), LoginProtocol.opaque32(new byte[32]),
							new OAuthLoginProviderPort.PolicyDescriptor(null, null, null, null));
					assertThat(URI.create(provider.authorizationUrl(AuthChannel.NATIVE, request)).getQuery())
							.contains("redirect_uri=https://api.example.test/api/v1/auth/kakao/callback&");
					assertThat(URI.create(provider.authorizationUrl(AuthChannel.WEB, request)).getQuery())
							.contains("redirect_uri=http://127.0.0.1:18080/api/v1/auth/kakao/callback&");
				});
	}

	@Test
	void localProviderCallbackCannotBeEnabledInApiOnlyProfile() {
		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, false, true))
				.withPropertyValues(enabledProperties())
				.withPropertyValues(
						"spring.profiles.active=api",
						"PINPOP_NATIVE_KAKAO_PROVIDER_CALLBACK_ENABLED=true",
						"PINPOP_NATIVE_API_PUBLIC_ORIGIN=https://api.example.test",
						"PINPOP_NATIVE_CALLBACK_URI=pinpop-dev://auth/kakao/callback")
				.run(result -> assertThat(result).hasFailed());
	}

	@Test
	void workerDoesNotComposeAnyLoginProviderEvenWithLocalOptIn() {
		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, false, true))
				.withPropertyValues(enabledProperties())
				.withPropertyValues(
						"spring.profiles.active=worker,local-compose",
						"PINPOP_NATIVE_KAKAO_PROVIDER_CALLBACK_ENABLED=true")
				.run(result -> {
					assertThat(result).hasNotFailed();
					assertThat(result).doesNotHaveBean(AuthLoginSettings.class);
					assertThat(result).doesNotHaveBean(OAuthLoginProviderPort.class);
				});
	}

	private final AuthPersistencePort persistence = mock(AuthPersistencePort.class);

	private final AuthHandoffPersistencePort handoffs =
			mock(AuthHandoffPersistencePort.class);

	private final AuthCryptoPort crypto = mock(AuthCryptoPort.class);

	private final WebApplicationContextRunner context = new WebApplicationContextRunner()
			.withUserConfiguration(AuthLoginBootstrapConfiguration.class)
			.withBean(AuthPersistencePort.class, () -> this.persistence)
			.withBean(AuthHandoffPersistencePort.class, () -> this.handoffs)
			.withBean(AuthTransactionPort.class, () -> mock(AuthTransactionPort.class))
			.withBean(AuthCryptoPort.class, () -> this.crypto)
			.withBean(IssueSessionUseCase.class, () -> mock(IssueSessionUseCase.class))
			.withBean(AuthJsonRequestDecoder.class, AuthJsonRequestDecoder::new)
			.withBean(AuthCookieWriter.class, AuthCookieWriter::new)
			.withBean(AuthRequestSecurity.class, () -> mock(AuthRequestSecurity.class))
			.withBean(CredentialRoutePrecheckFilter.class,
					() -> mock(CredentialRoutePrecheckFilter.class))
			.withBean(AuthHandoffCookieProjector.class,
					() -> mock(AuthHandoffCookieProjector.class));

	@Test
	void flagOffResolvesNoLoginSecretProviderControllerOrDatabaseRead() {
		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(false, false))
				.withPropertyValues(
						"pinpop.auth.enabled=true",
						"pinpop.auth.serving-enabled=true",
						"PINPOP_KAKAO_LOGIN_ENABLED=false")
				.run(result -> {
					assertThat(result).doesNotHaveBean(AuthLoginSettings.class);
					assertThat(result).doesNotHaveBean(OAuthLoginProviderPort.class);
					assertThat(result).doesNotHaveBean(AuthLoginController.class);
					assertThat(result).doesNotHaveBean(AuthLoginHandoffController.class);
					assertThat(result)
							.doesNotHaveBean(AuthAcceleratorReadinessContributor.class);
					verify(this.persistence, never())
							.isKakaoPolicyMappingHistoricallyCompatible(any());
				});
	}

	@Test
	void flagOnRequiresExactSecretsAndComposesEveryLoginBoundary() {
		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, false))
				.withPropertyValues(enabledProperties())
				.withPropertyValues(
						"PINPOP_NATIVE_API_PUBLIC_ORIGIN=malformed",
						"PINPOP_NATIVE_LINK_PUBLIC_ORIGIN=malformed",
						"PINPOP_NATIVE_CALLBACK_URI=malformed")
				.run(result -> {
					assertThat(result).hasNotFailed();
					assertThat(result).hasSingleBean(AuthLoginSettings.class);
					assertThat(result).hasSingleBean(OAuthLoginProviderPort.class);
					assertThat(result).hasSingleBean(StartLoginUseCase.class);
					assertThat(result).hasSingleBean(CompleteLoginCallbackUseCase.class);
					assertThat(result).hasSingleBean(SignupContinuationUseCase.class);
					assertThat(result).hasSingleBean(ExchangeNativeTicketUseCase.class);
					assertThat(result).hasSingleBean(AuthLoginController.class);
					assertThat(result).hasSingleBean(AuthLoginHandoffController.class);
				});

		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, false))
				.withPropertyValues(
						"pinpop.auth.enabled=true",
						"pinpop.auth.serving-enabled=true",
						"PINPOP_KAKAO_LOGIN_ENABLED=true")
				.run(result -> assertThat(result).hasFailed());
	}

	@Test
	void nativeEnablePreservesLegacyLinkValidationAndTestLoopbackFallback() {
		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, false, true))
				.withPropertyValues(enabledProperties())
				.withPropertyValues(
						"PINPOP_NATIVE_API_PUBLIC_ORIGIN=https://api.example.test:8443",
						"PINPOP_NATIVE_LINK_PUBLIC_ORIGIN=https://link.example.test")
				.run(result -> {
					assertThat(result).hasNotFailed();
					AuthLoginSettings settings = result.getBean(AuthLoginSettings.class);
					assertThat(settings.nativeApiOrigin())
							.isEqualTo("https://api.example.test:8443");
					assertThat(settings.nativeCallbackUri())
							.isEqualTo("https://link.example.test/auth/kakao/native");
				});

		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, false, true))
				.withPropertyValues(enabledProperties())
				.withPropertyValues(
						"PINPOP_NATIVE_API_PUBLIC_ORIGIN=https://api.example.test",
						"PINPOP_NATIVE_LINK_PUBLIC_ORIGIN=http://127.0.0.1:19000")
				.run(result -> assertThat(result).hasFailed());

		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, false, true))
				.withPropertyValues(enabledProperties())
				.withPropertyValues(
						"spring.profiles.active=test",
						"PINPOP_NATIVE_API_PUBLIC_ORIGIN=http://[::1]:18080",
						"PINPOP_NATIVE_LINK_PUBLIC_ORIGIN=http://127.0.0.1:19000")
				.run(result -> assertThat(result).hasNotFailed());

		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, false, true))
				.withPropertyValues(enabledProperties())
				.withPropertyValues(
						"PINPOP_NATIVE_LINK_PUBLIC_ORIGIN=https://link.example.test")
				.run(result -> assertThat(result).hasFailed());
	}

	@Test
	void localCallbackAndApiComposeWithoutTestOrLocalComposeProfile() {
		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, false, true))
				.withPropertyValues(enabledProperties())
				.withPropertyValues(
						"PINPOP_NATIVE_API_PUBLIC_ORIGIN=http://127.0.0.1:8080",
						"PINPOP_NATIVE_CALLBACK_URI=pinpop-dev://auth/kakao/callback")
				.run(result -> {
					assertThat(result).hasNotFailed();
					assertThat(result).hasSingleBean(AuthLoginController.class);
					AuthLoginSettings settings = result.getBean(AuthLoginSettings.class);
					assertThat(settings.nativeCallbackUri())
							.isEqualTo("pinpop-dev://auth/kakao/callback");
					assertThat(settings.nativeApiOrigin()).isEqualTo("http://127.0.0.1:8080");
					assertThat(settings.authorizeEndpoint())
							.isEqualTo(AuthLoginSettings.AUTHORIZE_ENDPOINT);
				});
	}

	@Test
	void booleanAliasesAndHistoricalSyncMappingFailBeforeReadiness() {
		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, false))
				.withPropertyValues(
						"pinpop.auth.enabled=true",
						"pinpop.auth.serving-enabled=true",
						"PINPOP_KAKAO_LOGIN_ENABLED=TRUE")
				.run(result -> assertThat(result).hasFailed());

		when(this.persistence.isKakaoPolicyMappingHistoricallyCompatible(any()))
				.thenReturn(false);
		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, true))
				.withPropertyValues(enabledProperties())
				.withPropertyValues(
						"PINPOP_KAKAO_SYNC_ENABLED=true",
						"PINPOP_KAKAO_SYNC_TERMS_TAG=terms_tag",
						"PINPOP_KAKAO_SYNC_PRIVACY_TAG=privacy_tag")
				.run(result -> assertThat(result).hasFailed());
	}

	@Test
	void syncOffResolvesNoContributorOrHistoricalMapping() {
		clearInvocations(this.persistence);
		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, false))
				.withPropertyValues(enabledProperties())
				.withPropertyValues("PINPOP_KAKAO_SYNC_ENABLED=false")
				.run(result -> {
					assertThat(result).hasNotFailed();
					assertThat(result)
							.doesNotHaveBean(AuthAcceleratorReadinessContributor.class);
					verify(this.persistence, never())
							.isKakaoPolicyMappingHistoricallyCompatible(any());
				});
	}

	@Test
	void compatibleSyncCreatesExactlyOneReadyContributor() {
		clearInvocations(this.persistence);
		when(this.persistence.isKakaoPolicyMappingHistoricallyCompatible(any()))
				.thenReturn(true);
		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, true))
				.withPropertyValues(enabledProperties())
				.withPropertyValues(
						"PINPOP_KAKAO_SYNC_ENABLED=true",
						"PINPOP_KAKAO_SYNC_TERMS_TAG=terms_tag",
						"PINPOP_KAKAO_SYNC_PRIVACY_TAG=privacy_tag")
				.run(result -> {
					assertThat(result).hasNotFailed();
					assertThat(result)
							.hasSingleBean(AuthAcceleratorReadinessContributor.class);
					assertThat(result.getBean(AuthAcceleratorReadinessContributor.class).status())
							.isEqualTo(AuthAcceleratorReadinessContributor.Status.READY);
					ArgumentCaptor<PolicyDescriptor> descriptor =
							ArgumentCaptor.forClass(PolicyDescriptor.class);
					verify(this.persistence)
							.isKakaoPolicyMappingHistoricallyCompatible(descriptor.capture());
					assertThat(descriptor.getValue()).isEqualTo(new PolicyDescriptor(
							"terms-v1", "privacy-v1", "terms_tag", "privacy_tag"));
				});
	}

	@Test
	void optionalObservationBeanReceivesLoginServiceSemanticOutcome() {
		List<AuthObservation> observations = new ArrayList<>();
		KeyedDigest digest = new KeyedDigest("credential", new byte[32]);
		when(this.crypto.credentialCandidates(any(), any())).thenReturn(List.of(digest));
		when(this.handoffs.findNativeTicket(any())).thenReturn(Optional.empty());

		this.context.withBean(AuthRuntimeSettings.class, () -> runtime(true, false, true))
				.withBean(AuthObservationPort.class, () -> observations::add)
				.withPropertyValues(enabledProperties())
				.withPropertyValues(
						"spring.profiles.active=test",
						"PINPOP_NATIVE_API_PUBLIC_ORIGIN=http://127.0.0.1:18080",
						"PINPOP_NATIVE_LINK_PUBLIC_ORIGIN=http://127.0.0.1:19000")
				.run(result -> {
					assertThat(result).hasNotFailed();
					ExchangeNativeTicketUseCase tickets =
							result.getBean(ExchangeNativeTicketUseCase.class);
					assertThatThrownBy(() -> tickets.exchange("ticket", "verifier"))
							.isInstanceOfSatisfying(AuthSessionException.class,
									failure -> assertThat(failure.code()).isEqualTo(
											AuthSessionException.Code.AUTH_TICKET_INVALID));
				});

		assertThat(observations).singleElement().satisfies(observation -> {
			assertThat(observation.channel()).isEqualTo(AuthObservation.Channel.NATIVE);
			assertThat(observation.stage()).isEqualTo(
					AuthObservation.Stage.TICKET_EXCHANGE);
			assertThat(observation.outcome()).isEqualTo(AuthObservation.Outcome.REJECTED);
			assertThat(observation.reason()).isEqualTo(AuthObservation.Reason.TICKET_INVALID);
		});
	}

	private static AuthRuntimeSettings runtime(boolean login, boolean sync) {
		return runtime(login, sync, false);
	}

	private static AuthRuntimeSettings runtime(boolean login, boolean sync, boolean nativeAuth) {
		return new AuthRuntimeSettings(true, true, login, sync, nativeAuth, false,
				"http://127.0.0.1:18080", "terms-v1", "privacy-v1", "42");
	}

	private static String[] enabledProperties() {
		return new String[] {
				"pinpop.auth.enabled=true",
				"pinpop.auth.serving-enabled=true",
				"PINPOP_KAKAO_LOGIN_ENABLED=true",
				"PINPOP_KAKAO_LOGIN_REST_API_KEY=rest-key",
				"PINPOP_KAKAO_LOGIN_APP_ID=42",
				"PINPOP_KAKAO_LOGIN_CLIENT_SECRET=client-secret"
		};
	}
}
