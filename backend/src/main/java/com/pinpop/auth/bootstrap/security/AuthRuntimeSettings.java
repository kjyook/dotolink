package com.pinpop.auth.bootstrap.security;

import java.net.URI;
import java.util.Locale;

import com.pinpop.auth.domain.model.PolicyValueGrammar;

/** Validated non-secret feature and request-boundary settings. */
public final class AuthRuntimeSettings {

	private final boolean enabled;

	private final boolean nativeEnabled;

	private final boolean loginEnabled;

	private final boolean syncEnabled;

	private final boolean unlinkIngressEnabled;

	private final String webOrigin;

	private final String termsVersion;

	private final String privacyVersion;

	private final String kakaoAppId;

	public AuthRuntimeSettings(boolean authEnabled, boolean servingEnabled,
			boolean nativeEnabled, boolean unlinkIngressEnabled, boolean operationsEnabled,
			String webOrigin, String termsVersion, String privacyVersion, String kakaoAppId) {
		this(authEnabled, servingEnabled, false, false, nativeEnabled, unlinkIngressEnabled,
				webOrigin, termsVersion, privacyVersion, kakaoAppId);
	}

	public AuthRuntimeSettings(boolean authEnabled, boolean servingEnabled,
			boolean loginEnabled, boolean syncEnabled, boolean nativeEnabled,
			boolean unlinkIngressEnabled, String webOrigin,
			String termsVersion, String privacyVersion, String kakaoAppId) {
		if (syncEnabled && !(authEnabled && loginEnabled)) {
			throw new IllegalArgumentException(
					"Kakao Sync requires auth and Kakao login");
		}
		this.enabled = authEnabled && servingEnabled;
		this.loginEnabled = authEnabled && loginEnabled;
		this.syncEnabled = syncEnabled;
		this.nativeEnabled = this.enabled && nativeEnabled;
		this.unlinkIngressEnabled = authEnabled && unlinkIngressEnabled;
		this.webOrigin = normalizeOrigin(webOrigin, this.enabled);
		if (this.enabled && !loopbackOrigin(this.webOrigin)
				&& !this.unlinkIngressEnabled) {
			throw new IllegalArgumentException(
					"non-loopback Web serving requires unlink ingress");
		}
		this.termsVersion = requireVersion(termsVersion, this.enabled);
		this.privacyVersion = requireVersion(privacyVersion, this.enabled);
		this.kakaoAppId = requireAppId(kakaoAppId, this.unlinkIngressEnabled);
	}

	public boolean enabled() {
		return this.enabled;
	}

	public boolean nativeEnabled() {
		return this.nativeEnabled;
	}

	public boolean loginEnabled() {
		return this.loginEnabled;
	}

	public boolean syncEnabled() {
		return this.syncEnabled;
	}

	public boolean unlinkIngressEnabled() {
		return this.unlinkIngressEnabled;
	}

	public String webOrigin() {
		return this.webOrigin;
	}

	public String termsVersion() {
		return this.termsVersion;
	}

	public String privacyVersion() {
		return this.privacyVersion;
	}

	public String kakaoAppId() {
		return this.kakaoAppId;
	}

	private static String normalizeOrigin(String raw, boolean required) {
		if (!required) {
			return "";
		}
		try {
			URI origin = URI.create(raw);
			if (!("https".equals(origin.getScheme()) || "http".equals(origin.getScheme()))
					|| origin.getHost() == null || origin.getUserInfo() != null
					|| origin.getQuery() != null || origin.getFragment() != null
					|| !(origin.getPath().isEmpty() || "/".equals(origin.getPath()))) {
				throw new IllegalArgumentException("invalid Web public origin");
			}
			String host = origin.getHost();
			if (!host.equals(host.toLowerCase(Locale.ROOT))) {
				throw new IllegalArgumentException("Web public origin host is not lowercase");
			}
			boolean loopback = loopbackHost(host);
			if ("http".equals(origin.getScheme()) && !loopback
					|| "http".equals(origin.getScheme()) && origin.getPort() == 80
					|| "https".equals(origin.getScheme()) && origin.getPort() == 443) {
				throw new IllegalArgumentException("invalid Web public origin");
			}
			String normalized = origin.getScheme() + "://" + origin.getAuthority();
			if (!normalized.equals(raw)) {
				throw new IllegalArgumentException("Web public origin is not normalized");
			}
			return normalized;
		}
		catch (RuntimeException failure) {
			throw new IllegalArgumentException("invalid Web public origin", failure);
		}
	}

	private static boolean loopbackOrigin(String raw) {
		return !raw.isEmpty() && loopbackHost(URI.create(raw).getHost());
	}

	private static boolean loopbackHost(String host) {
		return "localhost".equals(host) || "127.0.0.1".equals(host)
				|| "::1".equals(host) || "[::1]".equals(host);
	}

	private static String requireVersion(String value, boolean required) {
		if (!required) {
			return "";
		}
		if (!PolicyValueGrammar.isVersion(value)) {
			throw new IllegalArgumentException("invalid current policy version");
		}
		return value;
	}

	private static String requireAppId(String value, boolean required) {
		if (!required) {
			return "";
		}
		try {
			long parsed = Long.parseLong(value);
			if (parsed <= 0 || !Long.toString(parsed).equals(value)) {
				throw new IllegalArgumentException("invalid Kakao app id");
			}
			return value;
		}
		catch (RuntimeException failure) {
			throw new IllegalArgumentException("invalid Kakao app id", failure);
		}
	}
}
