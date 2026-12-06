package com.pinpop.placeresolution.infrastructure.kakao;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/** Fixed Kakao Local wire values, destination allowlist and URI safety rules. */
public final class KakaoProtocol {

	public static final URI PRODUCTION_BASE_URI = URI.create("https://dapi.kakao.com");

	public static final String KEYWORD_PATH = "/v2/local/search/keyword.json";

	public static final int RESPONSE_BODY_CAP_BYTES = 128 * 1_024;

	private static final String PLACE_URL_HOST = "place.map.kakao.com";

	private static final Set<String> LOOPBACK_HOSTS =
			Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");

	private static final char[] HEX = "0123456789ABCDEF".toCharArray();

	private KakaoProtocol() {
	}

	/** Accepts the production origin or an explicit loopback-only test origin. */
	public static URI allowedBaseUri(URI candidate) {
		if (candidate == null
				|| candidate.getRawUserInfo() != null
				|| candidate.getRawQuery() != null
				|| candidate.getRawFragment() != null) {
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

	/** Builds the only allowed endpoint and exact four-parameter query string. */
	public static URI keywordEndpoint(URI allowedBaseUri, String query) {
		URI validatedBaseUri = allowedBaseUri(allowedBaseUri);
		if (validatedBaseUri == null || !validatedBaseUri.equals(allowedBaseUri)) {
			throw new IllegalArgumentException("base URI must be an allowed Kakao origin");
		}
		return URI.create(validatedBaseUri + KEYWORD_PATH
				+ "?query=" + percentEncode(query)
				+ "&page=1&size=5&sort=accuracy");
	}

    public static URI addressEndpoint(URI base, String query) { return addressEndpoint(base,query,false); }
    public static URI addressEndpoint(URI base,String query,boolean map) {
        URI validated = allowedBaseUri(base);
        if (validated == null || !validated.equals(base)) throw new IllegalArgumentException("Invalid Kakao origin");
        return URI.create(validated + "/v2/local/search/address.json?query=" + percentEncode(query)
                + (map ? "&page=1&size=3&analyze_type=similar" : "&page=1&size=5&analyze_type=exact"));
    }
	/** Kakao credentials are opaque visible-ASCII header values, never logged or serialized. */
	public static String requireCredential(String credential) {
		if (credential == null || credential.isEmpty() || credential.length() > 512) {
			throw new IllegalArgumentException("Kakao credential must be present and bounded");
		}
		for (int index = 0; index < credential.length(); index++) {
			char character = credential.charAt(index);
			if (character < 0x21 || character > 0x7e) {
				throw new IllegalArgumentException("Kakao credential must be visible ASCII");
			}
		}
		return credential;
	}

	/**
	 * Validates raw provider links and returns the canonical HTTPS form without ever forwarding
	 * provider-supplied authority or path bytes.
	 */
	public static URI canonicalPlaceUrl(String rawPlaceUrl, String providerPlaceId) {
		if (rawPlaceUrl == null
				|| providerPlaceId == null
				|| !providerPlaceId.matches("[0-9]{1,32}")) {
			return null;
		}
		try {
			URI raw = URI.create(rawPlaceUrl);
			String expectedPath = "/" + providerPlaceId;
			String host = raw.getHost();
			if (!raw.isAbsolute()
					|| !("http".equals(raw.getScheme()) || "https".equals(raw.getScheme()))
					|| host == null
					|| !PLACE_URL_HOST.equals(host.toLowerCase(Locale.ROOT))
					|| raw.getRawUserInfo() != null
					|| raw.getPort() != -1
					|| raw.getRawQuery() != null
					|| raw.getRawFragment() != null
					|| !expectedPath.equals(raw.getRawPath())
					|| !expectedPath.equals(raw.getPath())) {
				return null;
			}
			return URI.create("https://" + PLACE_URL_HOST + expectedPath);
		}
		catch (IllegalArgumentException exception) {
			return null;
		}
	}

	private static String percentEncode(String value) {
		byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
		StringBuilder encoded = new StringBuilder(bytes.length * 3);
		for (byte current : bytes) {
			int unsigned = current & 0xff;
			if (isUnreserved(unsigned)) {
				encoded.append((char) unsigned);
			}
			else {
				encoded.append('%')
					.append(HEX[unsigned >>> 4])
					.append(HEX[unsigned & 0x0f]);
			}
		}
		return encoded.toString();
	}

	private static boolean isUnreserved(int value) {
		return value >= 'A' && value <= 'Z'
				|| value >= 'a' && value <= 'z'
				|| value >= '0' && value <= '9'
				|| value == '-' || value == '.' || value == '_' || value == '~';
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
