package com.pinpop.extraction.application.port.out;

/**
 * Result of successful input validation: the trailing-slash canonical URL with query and fragment
 * removed, the lowercased allowed host, the preserved route spelling as {@link InputRouteKind}
 * and the exact shortcode.
 */
public record NormalizedInstagramUrl(
		String normalizedUrl,
		String host,
		InputRouteKind inputRouteKind,
		String shortcode) {

	public NormalizedInstagramUrl {
		if (normalizedUrl == null || normalizedUrl.isEmpty()) {
			throw new IllegalArgumentException("normalizedUrl must be present");
		}
		if (host == null || !PreviewContract.ALLOWED_INSTAGRAM_HOSTS.contains(host)) {
			throw new IllegalArgumentException("host must be an allowed Instagram host");
		}
		if (inputRouteKind == null) {
			throw new IllegalArgumentException("inputRouteKind must be present");
		}
		if (shortcode == null || !PreviewContract.SHORTCODE_PATTERN.matcher(shortcode).matches()) {
			throw new IllegalArgumentException("shortcode must match [A-Za-z0-9_-]{5,64}");
		}
	}
}
