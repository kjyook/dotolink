package com.pinpop.modelinference.infrastructure.gemini;

import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Fixed wire and safety limits of the Gemini transport. */
public final class GeminiProtocol {

	public static final URI PRODUCTION_BASE_URI =
			URI.create("https://generativelanguage.googleapis.com");
	/** Deadline applied when a deployment does not configure its own; not a hard ceiling. */
	public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(15);
	public static final int RESPONSE_BODY_CAP_BYTES = 128 * 1_024;
	/**
	 * Generation ceiling placed on every request. It is a provider-side token budget, unrelated
	 * to the byte cap a profile declares for the response this adapter is willing to read.
	 */
	public static final int MAX_OUTPUT_TOKENS = 8_192;

	/**
	 * Model identifiers reach the endpoint path, so the charset is restricted to what the
	 * provider names actually use. This keeps a caller-supplied identifier from injecting path
	 * segments, traversal or a query into the resolved URI.
	 */
	private static final Pattern MODEL_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

	private static final Set<String> LOOPBACK_HOSTS =
			Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");

	private GeminiProtocol() {
	}

	public static boolean isModelId(String candidate) {
		return candidate != null && MODEL_ID.matcher(candidate).matches();
	}

	public static String endpointPath(String modelId) {
		if (!isModelId(modelId)) {
			throw new IllegalArgumentException("modelId must be a bare provider model identifier");
		}
		return "/v1beta/models/" + modelId + ":generateContent";
	}

	/**
	 * Accepts the production origin or an explicit loopback test endpoint and rejects every
	 * other destination, so a misconfigured base URI cannot send a credential elsewhere.
	 * Returns the candidate without its trailing slash, or {@code null} when the candidate is
	 * not allowed. Scheme and host case are compared the way {@link URI} itself compares them
	 * for the production origin, and the loopback form additionally requires a literal
	 * lowercase {@code http} scheme.
	 */
	public static URI allowedBaseUri(URI candidate) {
		if (candidate == null || candidate.getRawUserInfo() != null
				|| candidate.getRawQuery() != null || candidate.getRawFragment() != null) {
			return null;
		}
		String value = candidate.toString();
		URI normalized = value.endsWith("/")
				? URI.create(value.substring(0, value.length() - 1))
				: candidate;
		if (PRODUCTION_BASE_URI.equals(normalized)) {
			return normalized;
		}
		if (!"http".equals(normalized.getScheme())
				|| !isLoopback(normalized.getHost())
				|| normalized.getPort() < 1
				|| (normalized.getPath() != null && !normalized.getPath().isEmpty())) {
			return null;
		}
		return normalized;
	}

	private static boolean isLoopback(String host) {
		if (host == null) {
			return false;
		}
		String bare = host.length() > 1 && host.charAt(0) == '['
				&& host.charAt(host.length() - 1) == ']'
						? host.substring(1, host.length() - 1)
						: host;
		return LOOPBACK_HOSTS.contains(bare.toLowerCase(Locale.ROOT));
	}
}
