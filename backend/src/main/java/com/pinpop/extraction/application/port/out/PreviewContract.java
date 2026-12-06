package com.pinpop.extraction.application.port.out;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Provider-neutral format rules shared by extraction outbound-port values. */
public final class PreviewContract {

	public static final String ACCESS_POLICY_VERSION = "PUBLIC_URL_TRANSIENT_PREVIEW_V1";
	public static final String ACQUISITION_PROFILE_VERSION = "apify-instagram-caption-v1";
	public static final String SOURCE_PREVIEW_ACQUISITION_PROFILE_VERSION =
			"apify-instagram-caption-source-preview-v2";
	public static final String PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION =
			"apify-instagram-caption-public-derived-cache-v1";

	public static final int MAX_PLACE_CANDIDATES = 10;
	public static final int CAPTION_MAX_BYTES = 16_384;
	public static final int URL_MAX_BYTES = 2_048;
	public static final int SOURCE_PREVIEW_URL_MAX_BYTES = 4_096;

	public static final Set<String> ALLOWED_INSTAGRAM_HOSTS =
			Set.of("instagram.com", "www.instagram.com", "m.instagram.com");

	public static final Pattern SHORTCODE_PATTERN = Pattern.compile("[A-Za-z0-9_-]{5,64}");
	public static final Pattern DIAGNOSTIC_CODE_PATTERN = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
	public static final Pattern REQUEST_ID_PATTERN = Pattern.compile("[\\x21-\\x7e]{1,64}");
	public static final Pattern NUMERIC_BUILD_PATTERN = Pattern.compile("\\d+\\.\\d+\\.\\d+");
	public static final Pattern COLLECTED_AT_PATTERN =
			Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z");
	public static final Pattern CANDIDATE_ID_PATTERN = Pattern.compile("p-(?:10|[1-9])");

	public static final String WARNING_EVIDENCE_MISMATCH = "EVIDENCE_MISMATCH";
	public static final String WARNING_RESOLVED_TYPE_CONFLICT = "RESOLVED_TYPE_CONFLICT";
	public static final String WARNING_CANDIDATE_LIMIT_REACHED = "CANDIDATE_LIMIT_REACHED";

	/** Initial warning registry with fixed levels: field, acquisition stage, extraction stage. */
	public static final Set<String> KNOWN_WARNING_CODES = Set.of(
			WARNING_EVIDENCE_MISMATCH, WARNING_RESOLVED_TYPE_CONFLICT, WARNING_CANDIDATE_LIMIT_REACHED);

	private PreviewContract() {
	}

	public static boolean isCanonicalDiagnosticCode(String code) {
		return code != null && DIAGNOSTIC_CODE_PATTERN.matcher(code).matches();
	}

	public static String requireDiagnosticCode(String code, String field) {
		if (!isCanonicalDiagnosticCode(code)) {
			throw new IllegalArgumentException(field + " must be an ASCII uppercase snake-case code of 1..64 chars");
		}
		return code;
	}

	/**
	 * Trims exactly the WhiteSpace and LineTerminator code points removed by ECMAScript
	 * {@code String.prototype.trim}. Java {@code String.strip} uses a different Unicode set
	 * (notably for NBSP), so contract strings use this helper to keep Java and TypeScript parity.
	 */
	public static String trimContractWhitespace(String value) {
		int start = 0;
		int end = value.length();
		while (start < end) {
			int codePoint = value.codePointAt(start);
			if (!isContractWhitespace(codePoint)) {
				break;
			}
			start += Character.charCount(codePoint);
		}
		while (end > start) {
			int codePoint = value.codePointBefore(end);
			if (!isContractWhitespace(codePoint)) {
				break;
			}
			end -= Character.charCount(codePoint);
		}
		return value.substring(start, end);
	}

	private static boolean isContractWhitespace(int codePoint) {
		return switch (codePoint) {
			case 0x0009, 0x000A, 0x000B, 0x000C, 0x000D, 0x0020,
					0x00A0, 0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF -> true;
			default -> codePoint >= 0x2000 && codePoint <= 0x200A;
		};
	}

	/**
	 * Validates a diagnostic warning list: canonical code format, no duplicates, and no known
	 * warning outside its registered level. Unknown codes are allowed anywhere by format.
	 */
	public static List<String> requireWarningCodes(List<String> warningCodes, String field, Set<String> allowedKnownCodes) {
		if (warningCodes == null) {
			throw new IllegalArgumentException(field + " must be present");
		}
		List<String> copied = List.copyOf(warningCodes);
		for (String code : copied) {
			requireDiagnosticCode(code, field + " entry");
			if (KNOWN_WARNING_CODES.contains(code) && !allowedKnownCodes.contains(code)) {
				throw new IllegalArgumentException(field + " must not carry registered warning " + code + " at this level");
			}
		}
		if (copied.stream().distinct().count() != copied.size()) {
			throw new IllegalArgumentException(field + " must not contain duplicates");
		}
		return copied;
	}

	/** Rejects strings containing lone surrogates so UTF-8 byte math stays identical across languages. */
	public static String requireWellFormedUnicode(String value, String field) {
		if (value == null) {
			throw new IllegalArgumentException(field + " must be present");
		}
		for (int i = 0; i < value.length(); ) {
			char c = value.charAt(i);
			if (Character.isHighSurrogate(c)) {
				if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(i + 1))) {
					throw new IllegalArgumentException(field + " must be well-formed Unicode");
				}
				i += 2;
				continue;
			}
			if (Character.isLowSurrogate(c)) {
				throw new IllegalArgumentException(field + " must be well-formed Unicode");
			}
			i += 1;
		}
		return value;
	}

	/** Validates the exact nullable-preview CDN perimeter without normalizing the raw URL. */
	public static String requireSourcePreviewUrl(String value, String field) {
		requireWellFormedUnicode(value, field);
		if (trimContractWhitespace(value).isEmpty()
				|| value.getBytes(StandardCharsets.UTF_8).length > SOURCE_PREVIEW_URL_MAX_BYTES) {
			throw new IllegalArgumentException(field + " must be nonblank and at most 4096 UTF-8 bytes");
		}
		try {
			URI uri = new URI(value);
			String host = uri.getHost();
			String rawPath = uri.getRawPath();
			if (!uri.isAbsolute() || uri.isOpaque() || !"https".equalsIgnoreCase(uri.getScheme())
					|| uri.getRawUserInfo() != null || uri.getRawFragment() != null
					|| (uri.getPort() != -1 && uri.getPort() != 443)
					|| host == null || host.endsWith(".") || !isAscii(host)
					|| uri.getRawAuthority() == null || uri.getRawAuthority().indexOf('%') >= 0
					|| rawPath == null || rawPath.isEmpty() || rawPath.charAt(0) != '/') {
				throw new IllegalArgumentException(field + " is outside the source preview URL perimeter");
			}
			String normalizedHost = host.toLowerCase(Locale.ROOT);
			if ("localhost".equals(normalizedHost) || isIpLiteral(normalizedHost)
					|| (!hostMatches(normalizedHost, "cdninstagram.com")
							&& !hostMatches(normalizedHost, "fbcdn.net"))) {
				throw new IllegalArgumentException(field + " is outside the source preview host allowlist");
			}
		}
		catch (IllegalArgumentException exception) {
			throw exception;
		}
		catch (Exception exception) {
			throw new IllegalArgumentException(field + " must be an absolute HTTPS URI");
		}
		return value;
	}

	private static boolean hostMatches(String candidate, String allowed) {
		return candidate.equals(allowed) || candidate.endsWith("." + allowed);
	}

	private static boolean isAscii(String value) {
		return value.chars().allMatch(character -> character <= 0x7f);
	}

	private static boolean isIpLiteral(String host) {
		return host.indexOf(':') >= 0 || host.chars().allMatch(character ->
				(character >= '0' && character <= '9') || character == '.');
	}
}
