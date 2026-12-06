package com.pinpop.placeresolution.application.port.in;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Stable application-level constants of {@code instagram-place-candidate-resolution.v2}. */
public final class PlaceResolutionContract {

	public static final String SCHEMA_VERSION = "instagram-place-candidate-resolution.v2";

	public static final String PROCESSING_POLICY =
			"PUBLIC_URL_TRANSIENT_KAKAO_RESOLUTION_WITH_SAVE_PROOF_V1";

	public static final String SOURCE_PREVIEW_PROFILE_VERSION =
			"apify-instagram-caption-source-preview-v2";

	public static final String INPUT_PLATFORM = "INSTAGRAM";

	public static final String ACCESS_POLICY_VERSION = "PUBLIC_URL_TRANSIENT_PREVIEW_V1";

	public static final String REGION_POLICY_VERSION = "korean-admin-region-v1";

	public static final String CONTEXT_PROFILE_VERSION = "gemini-place-collection-context-v1";

	public static final int MAX_PLACE_CONTEXTS = 10;

	public static final int MAX_CANDIDATES_PER_PLACE = 5;

	public static final int MAX_QUERY_BYTES = 512;

	public static final Duration OVERALL_DEADLINE = Duration.ofSeconds(120);

	public static final Duration CONTEXT_DEADLINE = Duration.ofSeconds(15);
	public static final Duration SOURCE_CONTEXT_DEADLINE = Duration.ofSeconds(45);

	public static final Duration LOOKUP_PHASE_DEADLINE = Duration.ofSeconds(25);

	public static final Duration LOOKUP_DISPATCH_RESERVE = Duration.ofSeconds(5);

	public static final Duration LOCAL_ORCHESTRATION_RESERVE = Duration.ofSeconds(10);

	public static final int LOOKUP_CONCURRENCY = 2;

	public static final int LOOKUP_CALL_LIMIT = 10;

	public static final int SOURCE_PREVIEW_URL_MAX_BYTES = 4_096;

	public static final int SAVE_PROOF_TOKEN_MAX_BYTES = 135_168;

	public static final int SAVE_PROOF_CIPHERTEXT_MAX_BYTES = 98_320;

	public static final Pattern REQUEST_ID_PATTERN = Pattern.compile("[\\x21-\\x7e]{1,64}");

	public static final Pattern PLACE_CONTEXT_ID_PATTERN = Pattern.compile("pc-(?:10|[1-9])");

	public static final Pattern PROVIDER_PLACE_ID_PATTERN = Pattern.compile("[0-9]{1,32}");

	public static final Pattern CANDIDATE_ID_PATTERN = Pattern.compile("kc-(?:10|[1-9])-[1-5]");

	public static final Pattern NUMERIC_BUILD_PATTERN = Pattern.compile("[0-9]+\\.[0-9]+\\.[0-9]+");

	private static final Pattern SAVE_PROOF_KID_PATTERN =
			Pattern.compile("[A-Za-z0-9_-]{1,32}");

	private static final Pattern BASE64_URL_PATTERN = Pattern.compile("[A-Za-z0-9_-]+");

	public static final Pattern COLLECTED_AT_PATTERN = Pattern.compile(
			"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}Z");

	private static final Pattern DIRECT_PATH = Pattern.compile(
			"/(p|reel|reels)/([A-Za-z0-9_-]{5,64})/");

	private static final Set<String> INSTAGRAM_HOSTS =
			Set.of("instagram.com", "www.instagram.com", "m.instagram.com");

	private PlaceResolutionContract() {
	}

	public static String requireNonblank(String value, String field) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(field + " must be nonblank");
		}
		requireWellFormedUnicode(value, field);
		return value;
	}

	public static String requireDiagnosticCode(String value, String field) {
		if (value == null || !value.matches("[A-Z][A-Z0-9_]{0,63}")) {
			throw new IllegalArgumentException(field + " must be an uppercase diagnostic code");
		}
		return value;
	}

	/** Validates the exact trailing-slash direct Instagram URL form and returns its path facts. */
	public static NormalizedInput requireNormalizedInstagramUrl(String value) {
		try {
			URI uri = new URI(value);
			String host = uri.getHost() == null ? null : uri.getHost().toLowerCase(Locale.ROOT);
			var matcher = DIRECT_PATH.matcher(uri.getRawPath() == null ? "" : uri.getRawPath());
			if (!uri.isAbsolute() || uri.isOpaque() || !"https".equals(uri.getScheme())
					|| !INSTAGRAM_HOSTS.contains(host)
					|| uri.getRawUserInfo() != null || uri.getPort() != -1
					|| uri.getRawQuery() != null || uri.getRawFragment() != null
					|| !matcher.matches()) {
				throw new IllegalArgumentException("normalizedUrl must be a canonical direct Instagram URL");
			}
			return new NormalizedInput(matcher.group(1), matcher.group(2));
		}
		catch (URISyntaxException | NullPointerException exception) {
			throw new IllegalArgumentException(
					"normalizedUrl must be a canonical direct Instagram URL", exception);
		}
	}

	/** Validates a Meta CDN preview URL without normalizing its provider-returned bytes. */
	public static String requireSourcePreviewUrl(String value) {
		requireWellFormedUnicode(value, "previewImageUrl");
		if (value.isBlank()
				|| value.getBytes(StandardCharsets.UTF_8).length > SOURCE_PREVIEW_URL_MAX_BYTES) {
			throw new IllegalArgumentException(
					"previewImageUrl must be nonblank and at most 4096 UTF-8 bytes");
		}
		try {
			URI uri = new URI(value);
			String host = uri.getHost();
			String rawPath = uri.getRawPath();
			String rawAuthority = uri.getRawAuthority();
			if (!uri.isAbsolute() || uri.isOpaque()
					|| !"https".equalsIgnoreCase(uri.getScheme())
					|| uri.getRawUserInfo() != null || uri.getRawFragment() != null
					|| (uri.getPort() != -1 && uri.getPort() != 443)
					|| host == null || host.endsWith(".") || !isAscii(host)
					|| rawAuthority == null || rawAuthority.indexOf('%') >= 0
					|| !hasAllowedRawPort(rawAuthority, host)
					|| rawPath == null || rawPath.isEmpty() || rawPath.charAt(0) != '/') {
				throw new IllegalArgumentException(
						"previewImageUrl is outside the source preview URL perimeter");
			}
			String normalizedHost = host.toLowerCase(Locale.ROOT);
			if ("localhost".equals(normalizedHost) || isIpLiteral(normalizedHost)
					|| (!hostMatches(normalizedHost, "cdninstagram.com")
							&& !hostMatches(normalizedHost, "fbcdn.net"))) {
				throw new IllegalArgumentException(
						"previewImageUrl is outside the source preview host allowlist");
			}
		}
		catch (IllegalArgumentException exception) {
			throw exception;
		}
		catch (Exception exception) {
			throw new IllegalArgumentException(
					"previewImageUrl must be an absolute HTTPS URI", exception);
		}
		return value;
	}

	/** Validates only the public opaque proof envelope; claims remain Backend-verifier-owned. */
	public static String requireSaveProof(String value) {
		if (value == null || !isAscii(value)
				|| value.getBytes(StandardCharsets.US_ASCII).length > SAVE_PROOF_TOKEN_MAX_BYTES) {
			throw new IllegalArgumentException("saveProof is outside the bounded ASCII envelope");
		}
		String[] segments = value.split("\\.", -1);
		if (segments.length != 4 || !"ppsp1".equals(segments[0])
				|| !SAVE_PROOF_KID_PATTERN.matcher(segments[1]).matches()
				|| segments[2].length() != 16
				|| !BASE64_URL_PATTERN.matcher(segments[2]).matches()
				|| !BASE64_URL_PATTERN.matcher(segments[3]).matches()) {
			throw new IllegalArgumentException("saveProof has an invalid outer grammar");
		}
		byte[] nonce = decodeCanonicalBase64Url(segments[2], "saveProof nonce");
		byte[] ciphertext = decodeCanonicalBase64Url(segments[3], "saveProof ciphertext");
		if (nonce.length != 12 || ciphertext.length < 17
				|| ciphertext.length > SAVE_PROOF_CIPHERTEXT_MAX_BYTES) {
			throw new IllegalArgumentException("saveProof has an invalid decoded length");
		}
		return value;
	}

	private static byte[] decodeCanonicalBase64Url(String value, String field) {
		try {
			byte[] decoded = Base64.getUrlDecoder().decode(value);
			if (!Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(value)) {
				throw new IllegalArgumentException(field + " must be canonical base64url");
			}
			return decoded;
		}
		catch (IllegalArgumentException exception) {
			throw new IllegalArgumentException(field + " must be canonical base64url", exception);
		}
	}

	private static boolean hostMatches(String candidate, String allowed) {
		return candidate.equals(allowed) || candidate.endsWith("." + allowed);
	}

	private static boolean hasAllowedRawPort(String rawAuthority, String host) {
		return rawAuthority.equalsIgnoreCase(host)
				|| rawAuthority.equalsIgnoreCase(host + ":443");
	}

	private static boolean isAscii(String value) {
		return value.chars().allMatch(character -> character <= 0x7f);
	}

	private static boolean isIpLiteral(String host) {
		return host.indexOf(':') >= 0 || host.chars().allMatch(character ->
				(character >= '0' && character <= '9') || character == '.');
	}

	public static <T> List<T> requireOrderedUnique(List<T> values, String field) {
		if (values == null) {
			throw new IllegalArgumentException(field + " must be present");
		}
		List<T> copied = List.copyOf(values);
		if (copied.stream().distinct().count() != copied.size()) {
			throw new IllegalArgumentException(field + " must not contain duplicates");
		}
		return copied;
	}

	/** Rejects lone surrogates so UTF-8 byte and code-point rules remain deterministic. */
	public static String requireWellFormedUnicode(String value, String field) {
		if (value == null) {
			throw new IllegalArgumentException(field + " must be present");
		}
		for (int index = 0; index < value.length(); ) {
			char current = value.charAt(index);
			if (Character.isHighSurrogate(current)) {
				if (index + 1 >= value.length()
						|| !Character.isLowSurrogate(value.charAt(index + 1))) {
					throw new IllegalArgumentException(field + " must be well-formed Unicode");
				}
				index += 2;
			}
			else if (Character.isLowSurrogate(current)) {
				throw new IllegalArgumentException(field + " must be well-formed Unicode");
			}
			else {
				index++;
			}
		}
		return value;
	}

	public record NormalizedInput(String routeSegment, String shortcode) {
	}
}
