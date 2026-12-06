package com.pinpop.auth.bootstrap.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

class AuthLoginSettingsTest {

	private static final String HTTPS_CALLBACK = "https://link.example.test/auth/kakao/native";

	private static final String LOCAL_CALLBACK = "pinpop-dev://auth/kakao/callback";

	private static final String PROVIDER_CALLBACK_FLAG =
			"PINPOP_NATIVE_KAKAO_PROVIDER_CALLBACK_ENABLED";

	@Test
	void localDeviceOptInOnlyChangesNativeProviderRedirect() {
		AuthLoginSettings settings = AuthLoginSettings.from(localDeviceEnvironment(), runtime());
		assertThat(settings.redirectUri())
				.isEqualTo("http://localhost:3000/api/v1/auth/kakao/callback");
		assertThat(settings.nativeProviderRedirectUri())
				.isEqualTo("https://api.example.test/api/v1/auth/kakao/callback");
		assertThat(settings.nativeCallbackUri()).isEqualTo(LOCAL_CALLBACK);
	}

	@Test
	void explicitFalsePreservesWebCallbackForBothChannels() {
		AuthLoginSettings settings = AuthLoginSettings.from(localDeviceEnvironment()
				.withProperty(PROVIDER_CALLBACK_FLAG, "false"), runtime());
		assertThat(settings.nativeProviderRedirectUri()).isEqualTo(settings.redirectUri());
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "TRUE", "False", "1", " true", "true " })
	void localDeviceFlagRejectsNonCanonicalBoolean(String value) {
		assertThatThrownBy(() -> AuthLoginSettings.from(localDeviceEnvironment()
				.withProperty(PROVIDER_CALLBACK_FLAG, value), runtime()))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void localDeviceOptInRejectsEveryOtherProfileCombination() {
		for (String[] profiles : List.of(new String[0], new String[] { "api" },
				new String[] { "local-compose" }, new String[] { "test" },
				new String[] { "worker", "local-compose" },
				new String[] { "api", "local-compose", "test" },
				new String[] { "api", "local-compose", "production" })) {
			MockEnvironment environment = localDeviceEnvironment();
			environment.setActiveProfiles(profiles);
			assertThatThrownBy(() -> AuthLoginSettings.from(environment, runtime()))
					.isInstanceOf(IllegalArgumentException.class);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "http://localhost:8080", "https://localhost:8443",
			"http://127.0.0.1:8080", "https://127.0.0.1", "https://[::1]:8443",
			"http://api.example.test", "https://api.example.test/path",
			"https://api.example.test?query=1", "https://api.example.test#fragment",
			"https://user@api.example.test" })
	void localDeviceOptInRequiresNonLoopbackHttpsOrigin(String origin) {
		assertThatThrownBy(() -> AuthLoginSettings.from(localDeviceEnvironment()
				.withProperty("PINPOP_NATIVE_API_PUBLIC_ORIGIN", origin), runtime()))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void localDeviceOptInRequiresNativeDevCallbackAndLoopbackWebWithoutUnlink() {
		assertThatThrownBy(() -> AuthLoginSettings.from(localDeviceEnvironment()
				.withProperty("PINPOP_NATIVE_CALLBACK_URI", HTTPS_CALLBACK), runtime()))
				.isInstanceOf(IllegalArgumentException.class);
		for (AuthRuntimeSettings incompatible : List.of(
				new AuthRuntimeSettings(true, true, true, false, false, false,
						"http://localhost:3000", "terms-v1", "privacy-v1", "42"),
				new AuthRuntimeSettings(true, true, true, false, true, true,
						"http://localhost:3000", "terms-v1", "privacy-v1", "42"),
				new AuthRuntimeSettings(true, true, true, false, true, true,
						"https://web.example.test", "terms-v1", "privacy-v1", "42"))) {
			assertThatThrownBy(() -> AuthLoginSettings.from(localDeviceEnvironment(), incompatible))
					.isInstanceOf(IllegalArgumentException.class);
		}
	}

	private static MockEnvironment localDeviceEnvironment() {
		MockEnvironment environment = environment("https://api.example.test")
				.withProperty(PROVIDER_CALLBACK_FLAG, "true")
				.withProperty("PINPOP_NATIVE_CALLBACK_URI", LOCAL_CALLBACK);
		environment.setActiveProfiles("api", "local-compose");
		return environment;
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"https://api.example.test", "https://api.example.test:8443",
			"http://localhost:8080", "http://127.0.0.1:8080", "http://[::1]:8080",
			"http://localhost", "http://127.0.0.1", "http://[::1]",
			"https://localhost:8443", "https://127.0.0.1:8443", "https://[::1]:8443"
	})
	void apiOriginSupportDoesNotDependOnProfiles(String origin) {
		for (String[] profiles : List.of(new String[0], new String[] { "api" },
				new String[] { "api", "local-compose" }, new String[] { "test" })) {
			MockEnvironment environment = environment()
					.withProperty("PINPOP_NATIVE_API_PUBLIC_ORIGIN", origin)
					.withProperty("PINPOP_NATIVE_CALLBACK_URI", LOCAL_CALLBACK);
			environment.setActiveProfiles(profiles);
			AuthLoginSettings settings = AuthLoginSettings.from(environment, runtime());
			assertThat(settings.nativeApiOrigin()).isEqualTo(origin);
			assertThat(settings.nativeCallbackUri()).isEqualTo(LOCAL_CALLBACK);
			assertThat(settings.redirectUri())
					.isEqualTo("http://localhost:3000/api/v1/auth/kakao/callback");
			assertThat(settings.nativeProviderRedirectUri()).isEqualTo(settings.redirectUri());
			assertThat(settings.authorizeEndpoint()).isEqualTo(AuthLoginSettings.AUTHORIZE_ENDPOINT);
			assertThat(settings.tokenEndpoint()).isEqualTo(AuthLoginSettings.TOKEN_ENDPOINT);
			assertThat(settings.profileEndpoint()).isEqualTo(AuthLoginSettings.PROFILE_ENDPOINT);
			assertThat(settings.termsEndpoint()).isEqualTo(AuthLoginSettings.TERMS_ENDPOINT);
		}
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {
			"http://api.example.test", "http://localhost.example.test:8080",
			"http://127.0.0.2:8080", "http://127.1:8080", "http://192.168.1.2:8080",
			"pinpop-dev://auth", "ftp://localhost", "HTTP://localhost:8080",
			"http://LOCALHOST:8080", "https://API.example.test",
			"http://user@localhost:8080", "http://localhost:8080/",
			"http://localhost:8080/path", "http://localhost:8080?key=value",
			"http://localhost:8080#fragment", "http://localhost:80", "https://localhost:443"
	})
	void apiRejectsRemoteHttpAndNonCanonicalOrigins(String origin) {
		MockEnvironment environment = environment(origin)
				.withProperty("PINPOP_NATIVE_CALLBACK_URI", LOCAL_CALLBACK);
		assertThatThrownBy(() -> AuthLoginSettings.from(environment, runtime()))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@ParameterizedTest
	@NullAndEmptySource
	void missingNewCallbackPreservesLegacyHttps(String configured) {
		MockEnvironment environment = environment()
				.withProperty("PINPOP_NATIVE_LINK_PUBLIC_ORIGIN", "https://link.example.test");
		if (configured != null) {
			environment.setProperty("PINPOP_NATIVE_CALLBACK_URI", configured);
		}
		assertThat(AuthLoginSettings.from(environment, runtime()).nativeCallbackUri())
				.isEqualTo(HTTPS_CALLBACK);
	}

	@Test
	void matchingNewAndLegacyCallbacksAreAccepted() {
		assertThat(AuthLoginSettings.from(environment()
				.withProperty("PINPOP_NATIVE_CALLBACK_URI", HTTPS_CALLBACK)
				.withProperty("PINPOP_NATIVE_LINK_PUBLIC_ORIGIN", "https://link.example.test"),
				runtime()).nativeCallbackUri()).isEqualTo(HTTPS_CALLBACK);
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://other.example.test", "malformed", "https://link.example.test/" })
	void configuredCallbackDoesNotHideConflictingOrInvalidLegacyInput(String legacy) {
		assertThatThrownBy(() -> AuthLoginSettings.from(environment()
				.withProperty("PINPOP_NATIVE_CALLBACK_URI", HTTPS_CALLBACK)
				.withProperty("PINPOP_NATIVE_LINK_PUBLIC_ORIGIN", legacy), runtime()))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void localCallbackConflictsWithLegacyHttps() {
		assertThatThrownBy(() -> AuthLoginSettings.from(environment()
				.withProperty("PINPOP_NATIVE_CALLBACK_URI", LOCAL_CALLBACK)
				.withProperty("PINPOP_NATIVE_LINK_PUBLIC_ORIGIN", "https://link.example.test"),
				runtime())).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Native callback settings conflict");
	}

	@ParameterizedTest
	@ValueSource(strings = { HTTPS_CALLBACK, LOCAL_CALLBACK })
	void fullCallbackCanBeConfiguredWithoutLegacyOrigin(String callback) {
		MockEnvironment environment = environment()
				.withProperty("PINPOP_NATIVE_CALLBACK_URI", callback);
		assertThat(AuthLoginSettings.from(environment, runtime()).nativeCallbackUri())
				.isEqualTo(callback);
		environment.setProperty("PINPOP_NATIVE_LINK_PUBLIC_ORIGIN", "");
		assertThat(AuthLoginSettings.from(environment, runtime()).nativeCallbackUri())
				.isEqualTo(callback);
	}

	@ParameterizedTest
	@ValueSource(strings = {
			" ", "malformed", "http://localhost:3000/auth/kakao/native",
			"https://link.example.test", "https://link.example.test/auth/kakao/native/",
			"https://link.example.test/auth/kakao/%6eative",
			"https://link.example.test/auth/kakao/native?", "https://link.example.test/auth/kakao/native#",
			"https://user@link.example.test/auth/kakao/native",
			"https://link.example.test:443/auth/kakao/native",
			"https://link.example.test:8443/auth/kakao/native",
			"https://LINK.example.test/auth/kakao/native", "https:/auth/kakao/native",
			"PINPOP-DEV://auth/kakao/callback", "pinpop-dev://other/kakao/callback",
			"pinpop-dev://auth/kakao/callback/", "pinpop-dev://auth/kakao/%63allback",
			"pinpop-dev://auth/kakao/callback?code=value", "pinpop-dev://auth/kakao/callback#ticket=value",
			"pinpop-dev://user@auth/kakao/callback", "pinpop-dev://auth:8080/kakao/callback",
			"pinpop-dev:/auth/kakao/callback", "other://auth/kakao/callback"
	})
	void invalidNewCallbackNeverFallsBackToValidLegacyInput(String callback) {
		MockEnvironment environment = environment()
				.withProperty("PINPOP_NATIVE_CALLBACK_URI", callback);
		assertThatThrownBy(() -> AuthLoginSettings.from(environment, runtime()))
				.isInstanceOf(IllegalArgumentException.class);
		environment.setProperty("PINPOP_NATIVE_LINK_PUBLIC_ORIGIN", "https://link.example.test");
		assertThatThrownBy(() -> AuthLoginSettings.from(environment, runtime()))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void nativeEnabledRequiresAConfiguredCallback() {
		assertThatThrownBy(() -> AuthLoginSettings.from(environment(), runtime()))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Native callback URI is required");
	}

	@Test
	void localCallbackDoesNotEnableProviderEndpointOverrides() {
		assertThatThrownBy(() -> AuthLoginSettings.from(environment()
				.withProperty("PINPOP_NATIVE_CALLBACK_URI", LOCAL_CALLBACK)
				.withProperty("pinpop.auth.login.test-token-endpoint", "http://localhost:8081/oauth/token"),
				runtime())).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Kakao endpoint override is test-only");
	}

	private static MockEnvironment environment() {
		return environment("http://127.0.0.1:8080");
	}

	private static MockEnvironment environment(String apiOrigin) {
		MockEnvironment environment = new MockEnvironment()
				.withProperty("PINPOP_KAKAO_LOGIN_REST_API_KEY", "rest-key")
				.withProperty("PINPOP_KAKAO_LOGIN_APP_ID", "42")
				.withProperty("PINPOP_KAKAO_LOGIN_CLIENT_SECRET", "client-secret");
		if (apiOrigin != null) {
			environment.setProperty("PINPOP_NATIVE_API_PUBLIC_ORIGIN", apiOrigin);
		}
		return environment;
	}

	private static AuthRuntimeSettings runtime() {
		return new AuthRuntimeSettings(true, true, true, false, true, false,
				"http://localhost:3000", "terms-v1", "privacy-v1", "42");
	}
}
