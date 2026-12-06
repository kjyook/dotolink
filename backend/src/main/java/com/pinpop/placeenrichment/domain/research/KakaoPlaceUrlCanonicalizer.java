package com.pinpop.placeenrichment.domain.research;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Exact URL identity for a Tavily result bound to one requested Kakao place. */
public final class KakaoPlaceUrlCanonicalizer {

	private static final String HOST = "place.map.kakao.com";

	private KakaoPlaceUrlCanonicalizer() {
	}

	public static String canonicalize(String input, String providerPlaceId) {
		require(providerPlaceId != null && providerPlaceId.matches("[0-9]{1,32}"),
				"Kakao provider place ID is invalid");
		require(input != null && !input.isEmpty()
				&& input.getBytes(StandardCharsets.UTF_8).length <= 2_048,
				"Kakao place URL is outside its bound");
		require(input.codePoints().noneMatch(codePoint -> codePoint <= 0x20 || codePoint == 0x7f),
				"Kakao place URL contains whitespace or control");
		require(input.indexOf('\\') < 0, "Kakao place URL contains a backslash");
		URI uri;
		try {
			uri = new URI(input);
		}
		catch (URISyntaxException exception) {
			throw new IllegalArgumentException("Kakao place URL is not an RFC 3986 URI", exception);
		}
		require(uri.isAbsolute() && uri.getRawAuthority() != null,
				"Kakao place URL must be absolute");
		require("https".equals(uri.getScheme().toLowerCase(Locale.ROOT)),
				"Kakao place URL must use HTTPS");
		require(uri.getRawUserInfo() == null, "Kakao place URL must not contain userinfo");
		require(uri.getHost() != null && HOST.equals(uri.getHost().toLowerCase(Locale.ROOT)),
				"Kakao place URL host does not match");
		require(uri.getPort() == -1 || uri.getPort() == 443,
				"Kakao place URL port does not match");
		require(uri.getRawQuery() == null, "Kakao place URL must not contain a query");
		String expectedPath = "/" + providerPlaceId;
		String rawPath = uri.getRawPath();
		require(expectedPath.equals(rawPath) || (expectedPath + "/").equals(rawPath),
				"Kakao place URL path does not match the requested ID");
		return "https://" + HOST + expectedPath;
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new IllegalArgumentException(message);
		}
	}
}
