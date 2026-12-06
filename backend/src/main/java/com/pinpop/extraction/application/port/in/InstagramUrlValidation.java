package com.pinpop.extraction.application.port.in;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure input-URL validation and normalization. Runs entirely before any external call and maps
 * every rejection to its fixed problem code:
 * missing/empty {@code URL_REQUIRED}; not an absolute HTTPS URI {@code INVALID_URL};
 * over 2048 UTF-8 bytes after trim {@code URL_TOO_LONG}; host/port/userinfo/lookalike/encoded
 * path octet {@code UNSUPPORTED_HOST}; any other path or shortcode {@code UNSUPPORTED_URL_FORMAT}.
 * An optional username prefix, query and fragment are always stripped; {@code /reel} vs {@code /reels} spelling is preserved.
 */
public final class InstagramUrlValidation {

	private static final Pattern DIRECT_PATH_PATTERN =
			Pattern.compile("/(?:([A-Za-z0-9._]{1,30})/)?(p|reel|reels)/([A-Za-z0-9_-]{5,64})/?");

	public sealed interface Result permits Valid, Invalid {
	}

	public record Valid(NormalizedInstagramUrl url) implements Result {
	}

	public record Invalid(PreviewInputFailure failure) implements Result {
	}

	private InstagramUrlValidation() {
	}

	public static Result validate(String rawUrl) {
		if (rawUrl == null) {
			return new Invalid(PreviewInputFailure.URL_REQUIRED);
		}
		String trimmed = PreviewContract.trimContractWhitespace(rawUrl);
		if (trimmed.isEmpty()) {
			return new Invalid(PreviewInputFailure.URL_REQUIRED);
		}
		if (EvidenceOffsets.utf8ByteLength(trimmed) > PreviewContract.URL_MAX_BYTES) {
			return new Invalid(PreviewInputFailure.URL_TOO_LONG);
		}
		URI uri;
		try {
			uri = new URI(trimmed);
		}
		catch (URISyntaxException exception) {
			return new Invalid(PreviewInputFailure.INVALID_URL);
		}
		if (!uri.isAbsolute() || uri.isOpaque() || !"https".equalsIgnoreCase(uri.getScheme())) {
			return new Invalid(PreviewInputFailure.INVALID_URL);
		}
		String rawAuthority = uri.getRawAuthority();
		if (rawAuthority == null || rawAuthority.isEmpty()) {
			return new Invalid(PreviewInputFailure.INVALID_URL);
		}
		if (uri.getRawUserInfo() != null) {
			return new Invalid(PreviewInputFailure.UNSUPPORTED_HOST);
		}
		String host = uri.getHost();
		if (host == null || host.isEmpty()) {
			return new Invalid(PreviewInputFailure.UNSUPPORTED_HOST);
		}
		String lowerHost = host.toLowerCase(Locale.ROOT);
		if (!PreviewContract.ALLOWED_INSTAGRAM_HOSTS.contains(lowerHost)) {
			return new Invalid(PreviewInputFailure.UNSUPPORTED_HOST);
		}
		int port = uri.getPort();
		if (port != -1 && port != 443) {
			return new Invalid(PreviewInputFailure.UNSUPPORTED_HOST);
		}
		String rawPath = uri.getRawPath();
		if (rawPath == null || rawPath.isEmpty()) {
			return new Invalid(PreviewInputFailure.UNSUPPORTED_URL_FORMAT);
		}
		if (rawPath.indexOf('%') >= 0) {
			return new Invalid(PreviewInputFailure.UNSUPPORTED_HOST);
		}
		Matcher matcher = DIRECT_PATH_PATTERN.matcher(rawPath);
		if (!matcher.matches() || ".".equals(matcher.group(1)) || "..".equals(matcher.group(1))
				|| "share".equalsIgnoreCase(matcher.group(1))) {
			return new Invalid(PreviewInputFailure.UNSUPPORTED_URL_FORMAT);
		}
		String routeSegment = matcher.group(2);
		String shortcode = matcher.group(3);
		InputRouteKind routeKind = switch (routeSegment) {
			case "p" -> InputRouteKind.POST;
			case "reel" -> InputRouteKind.REEL;
			case "reels" -> InputRouteKind.REELS;
			default -> throw new IllegalStateException("unreachable route segment: " + routeSegment);
		};
		String normalizedUrl = "https://" + lowerHost + "/" + routeSegment + "/" + shortcode + "/";
		return new Valid(new NormalizedInstagramUrl(normalizedUrl, lowerHost, routeKind, shortcode));
	}

	/** True only for a string already in the exact trailing-slash canonical form. */
	public static boolean isCanonicalNormalizedUrl(String candidate) {
		if (candidate == null) {
			return false;
		}
		return validate(candidate) instanceof Valid valid && valid.url().normalizedUrl().equals(candidate);
	}
}
