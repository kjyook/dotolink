package com.pinpop.auth.bootstrap.login;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.PolicyDescriptor;
import com.pinpop.auth.application.service.login.LoginRuntimeConfiguration;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;

import org.springframework.core.env.Environment;

/** Fail-closed interactive-login identifiers, secrets and fixed endpoints. */
public final class AuthLoginSettings {

	public static final URI AUTHORIZE_ENDPOINT =
			URI.create("https://kauth.kakao.com/oauth/authorize");

	public static final URI TOKEN_ENDPOINT = URI.create("https://kauth.kakao.com/oauth/token");

	public static final URI PROFILE_ENDPOINT = URI.create("https://kapi.kakao.com/v2/user/me");

	public static final URI TERMS_ENDPOINT =
			URI.create("https://kapi.kakao.com/v2/user/service_terms");

	public static final URI TOKEN_INFO_ENDPOINT = URI.create("https://kapi.kakao.com/v1/user/access_token_info");

    private final URI tokenInfoEndpoint;

	private static final String NATIVE_CALLBACK_PATH = "/auth/kakao/native";

	private static final String LOCAL_NATIVE_CALLBACK_URI =
			"pinpop-dev://auth/kakao/callback";

	private final String restApiKey;

	private final String appId;

	private final String clientSecret;

	private final String redirectUri;

	private final String nativeProviderRedirectUri;

	private final String nativeCallbackUri;

	private final String nativeApiOrigin;

	private final boolean nativeEnabled;

	private final boolean syncEnabled;

	private final PolicyDescriptor policyDescriptor;

	private final URI authorizeEndpoint;

	private final URI tokenEndpoint;

	private final URI profileEndpoint;

	private final URI termsEndpoint;

	private AuthLoginSettings(String restApiKey, String appId, String clientSecret,
			String redirectUri, String nativeProviderRedirectUri,
			String nativeCallbackUri, String nativeApiOrigin,
			boolean nativeEnabled,
			boolean syncEnabled, PolicyDescriptor policyDescriptor, URI authorizeEndpoint,
			URI tokenEndpoint, URI profileEndpoint, URI termsEndpoint, URI tokenInfoEndpoint) {
		this.restApiKey = restApiKey;
		this.appId = appId;
		this.clientSecret = clientSecret;
		this.redirectUri = redirectUri;
		this.nativeProviderRedirectUri = nativeProviderRedirectUri;
		this.nativeCallbackUri = nativeCallbackUri;
		this.nativeApiOrigin = nativeApiOrigin;
		this.nativeEnabled = nativeEnabled;
		this.syncEnabled = syncEnabled;
		this.policyDescriptor = policyDescriptor;
		this.authorizeEndpoint = authorizeEndpoint;
		this.tokenEndpoint = tokenEndpoint;
		this.profileEndpoint = profileEndpoint;
		this.termsEndpoint = termsEndpoint;
        this.tokenInfoEndpoint = tokenInfoEndpoint;
	}

	public static AuthLoginSettings from(Environment environment,
			AuthRuntimeSettings runtime) {
		String restApiKey = requireAscii(environment.getProperty(
				"PINPOP_KAKAO_LOGIN_REST_API_KEY"), 128, "REST API key");
		String appId = canonicalPositiveDecimal(environment.getProperty(
				"PINPOP_KAKAO_LOGIN_APP_ID"), "app id");
		String clientSecret = requireAscii(environment.getProperty(
				"PINPOP_KAKAO_LOGIN_CLIENT_SECRET"), 256, "client secret");
		String redirect = runtime.webOrigin() + "/api/v1/auth/kakao/callback";
		boolean test = environment.matchesProfiles("test");
		String nativeCallback = runtime.nativeEnabled()
				? nativeCallbackUri(environment, test) : "";
		String nativeApiOrigin = runtime.nativeEnabled()
				? normalizeNativeOrigin(environment.getProperty(
						"PINPOP_NATIVE_API_PUBLIC_ORIGIN"), test, false) : "";
		String nativeProviderRedirect = nativeProviderRedirect(environment, runtime,
				redirect, nativeApiOrigin, nativeCallback);
		String termsTag = runtime.syncEnabled() ? requireTag(environment.getProperty(
				"PINPOP_KAKAO_SYNC_TERMS_TAG"), "terms tag") : null;
		String privacyTag = runtime.syncEnabled() ? requireTag(environment.getProperty(
				"PINPOP_KAKAO_SYNC_PRIVACY_TAG"), "privacy tag") : null;
		if (runtime.syncEnabled() && termsTag.equals(privacyTag)) {
			throw new IllegalArgumentException("Kakao Sync tags must be distinct");
		}
		PolicyDescriptor descriptor = runtime.syncEnabled()
				? new PolicyDescriptor(runtime.termsVersion(), runtime.privacyVersion(),
						termsTag, privacyTag)
				: new PolicyDescriptor(null, null, null, null);
		return new AuthLoginSettings(restApiKey, appId, clientSecret, redirect,
				nativeProviderRedirect, nativeCallback,
				nativeApiOrigin,
				runtime.nativeEnabled(), runtime.syncEnabled(), descriptor,
				endpoint(environment, test, "pinpop.auth.login.test-authorize-endpoint",
						AUTHORIZE_ENDPOINT, "/oauth/authorize"),
				endpoint(environment, test, "pinpop.auth.login.test-token-endpoint",
						TOKEN_ENDPOINT, "/oauth/token"),
				endpoint(environment, test, "pinpop.auth.login.test-profile-endpoint",
						PROFILE_ENDPOINT, "/v2/user/me"),
				endpoint(environment, test, "pinpop.auth.login.test-terms-endpoint",
						TERMS_ENDPOINT, "/v2/user/service_terms"),
                endpoint(environment, test, "pinpop.auth.login.test-token-info-endpoint",
                        TOKEN_INFO_ENDPOINT, "/v1/user/access_token_info"));
	}

	public String restApiKey() { return this.restApiKey; }

	public String appId() { return this.appId; }

	public String clientSecret() { return this.clientSecret; }

	public String redirectUri() { return this.redirectUri; }

	public String nativeProviderRedirectUri() { return this.nativeProviderRedirectUri; }

	public String nativeCallbackUri() { return this.nativeCallbackUri; }

	public String nativeApiOrigin() { return this.nativeApiOrigin; }

	public boolean nativeEnabled() { return this.nativeEnabled; }

	public boolean syncEnabled() { return this.syncEnabled; }

	public PolicyDescriptor policyDescriptor() { return this.policyDescriptor; }

	public LoginRuntimeConfiguration runtimeConfiguration(AuthRuntimeSettings runtime) {
		return new LoginRuntimeConfiguration(this.nativeEnabled, this.syncEnabled,
				runtime.termsVersion(), runtime.privacyVersion(),
				this.policyDescriptor.termsTag(), this.policyDescriptor.privacyTag());
	}

	public URI authorizeEndpoint() { return this.authorizeEndpoint; }

	public URI tokenEndpoint() { return this.tokenEndpoint; }

	public URI profileEndpoint() { return this.profileEndpoint; }

	public URI tokenInfoEndpoint() { return this.tokenInfoEndpoint; }

	public URI termsEndpoint() { return this.termsEndpoint; }

	private static String nativeProviderRedirect(Environment environment,
			AuthRuntimeSettings runtime, String webRedirect, String apiOrigin,
			String callback) {
		String enabled = environment.getProperty(
				"PINPOP_NATIVE_KAKAO_PROVIDER_CALLBACK_ENABLED", "false");
		if ("false".equals(enabled)) {
			return webRedirect;
		}
		if (!"true".equals(enabled)) {
			throw new IllegalArgumentException("Native provider callback flag must be true or false");
		}
		// This opt-in is only for a physical device talking to the local Compose API.
		// It must not relax the Web/unlink serving gate or accept a client redirect URI.
		if (!Set.of(environment.getActiveProfiles()).equals(Set.of("api", "local-compose"))
				|| !runtime.nativeEnabled() || runtime.unlinkIngressEnabled()
				|| !loopbackHost(URI.create(runtime.webOrigin()).getHost())
				|| !LOCAL_NATIVE_CALLBACK_URI.equals(callback)
				|| !"https".equals(URI.create(apiOrigin).getScheme())
				|| loopbackHost(URI.create(apiOrigin).getHost())) {
			throw new IllegalArgumentException("Native provider callback requires local device configuration");
		}
		return apiOrigin + "/api/v1/auth/kakao/callback";
	}

	private static String requireAscii(String value, int maximum, String label) {
		if (value == null || value.isEmpty() || value.length() > maximum
				|| !value.chars().allMatch(character -> character >= 0x21
						&& character <= 0x7e)) {
			throw new IllegalArgumentException("invalid Kakao Login " + label);
		}
		return value;
	}

	private static String canonicalPositiveDecimal(String value, String label) {
		try {
			long parsed = Long.parseLong(value);
			if (parsed <= 0 || !Long.toString(parsed).equals(value)) {
				throw new IllegalArgumentException("invalid " + label);
			}
			return value;
		}
		catch (RuntimeException failure) {
			throw new IllegalArgumentException("invalid Kakao Login " + label, failure);
		}
	}

	private static String requireTag(String value, String label) {
		if (value == null || !value.matches("^[A-Za-z0-9_-]{1,64}$")) {
			throw new IllegalArgumentException("invalid Kakao Sync " + label);
		}
		return value;
	}

	private static String nativeCallbackUri(Environment environment, boolean test) {
		String legacy = environment.getProperty("PINPOP_NATIVE_LINK_PUBLIC_ORIGIN");
		String configured = environment.getProperty("PINPOP_NATIVE_CALLBACK_URI");
		String legacyCallback = legacy == null || legacy.isEmpty() ? null
				: normalizeNativeOrigin(legacy, test, true) + NATIVE_CALLBACK_PATH;
		if (configured == null || configured.isEmpty()) {
			if (legacyCallback == null) {
				throw new IllegalArgumentException("Native callback URI is required");
			}
			return legacyCallback;
		}
		String callback = normalizeNativeCallbackUri(configured, test);
		if (legacyCallback != null && !legacyCallback.equals(callback)) {
			throw new IllegalArgumentException("Native callback settings conflict");
		}
		return callback;
	}

	private static String normalizeNativeCallbackUri(String raw, boolean test) {
		if (LOCAL_NATIVE_CALLBACK_URI.equals(raw)) {
			return raw;
		}
		try {
			URI callback = URI.create(raw);
			if (!"https".equals(callback.getScheme())
					|| !NATIVE_CALLBACK_PATH.equals(callback.getRawPath())
					|| callback.getRawQuery() != null || callback.getRawFragment() != null) {
				throw new IllegalArgumentException("invalid Native callback URI");
			}
			String origin = raw.substring(0, raw.length() - NATIVE_CALLBACK_PATH.length());
			return normalizeNativeOrigin(origin, test, true) + NATIVE_CALLBACK_PATH;
		}
		catch (RuntimeException failure) {
			throw new IllegalArgumentException("invalid Native callback URI");
		}
	}

	private static String normalizeNativeOrigin(String raw, boolean test,
			boolean linkOrigin) {
		try {
			URI origin = URI.create(raw);
			String host = origin.getHost();
			boolean loopback = loopbackHost(host);
			if (host == null || !host.equals(host.toLowerCase(Locale.ROOT))
					|| origin.getUserInfo() != null || origin.getQuery() != null
					|| origin.getFragment() != null
					|| !(origin.getPath().isEmpty() || "/".equals(origin.getPath()))
					|| linkOrigin && loopback && !test
					|| loopback && !("http".equals(origin.getScheme())
							|| "https".equals(origin.getScheme()))
					|| !loopback && !"https".equals(origin.getScheme())
					|| linkOrigin && !loopback && origin.getPort() != -1
					|| "http".equals(origin.getScheme()) && origin.getPort() == 80
					|| "https".equals(origin.getScheme()) && origin.getPort() == 443) {
				throw new IllegalArgumentException("invalid Native public origin");
			}
			String normalized = origin.getScheme() + "://" + origin.getAuthority();
			if (!normalized.equals(raw)) {
				throw new IllegalArgumentException("Native public origin is not normalized");
			}
			return normalized;
		}
		catch (RuntimeException failure) {
			throw new IllegalArgumentException("invalid Native public origin", failure);
		}
	}

	private static URI endpoint(Environment environment, boolean test, String key,
			URI production, String path) {
		String configured = environment.getProperty(key);
		if (configured == null || configured.isEmpty()) {
			return production;
		}
		if (!test) {
			throw new IllegalArgumentException("Kakao endpoint override is test-only");
		}
		URI candidate = URI.create(configured);
		String host = candidate.getHost();
		if (!"http".equals(candidate.getScheme()) || !loopbackHost(host)
				|| !path.equals(candidate.getPath()) || candidate.getQuery() != null
				|| candidate.getFragment() != null || candidate.getUserInfo() != null) {
			throw new IllegalArgumentException("invalid test Kakao endpoint");
		}
		return candidate;
	}

	private static boolean loopbackHost(String host) {
		return "localhost".equals(host) || "127.0.0.1".equals(host)
				|| "::1".equals(host) || "[::1]".equals(host);
	}
}
