package com.pinpop.extraction.application.port.out;

/**
 * Exact-target-bound source document. {@code sourceUrl} always equals the normalized input URL
 * (never a provider-returned URL) and the coverage caption channel must mirror the caption.
 * Author and profile identifiers are excluded from the projection by contract.
 */
public record SourceDocument(
		String sourceUrl,
		String shortcode,
		ResolvedContentType resolvedContentType,
		Caption caption,
		Coverage coverage,
		Provenance provenance) {

	public SourceDocument {
		if (!InstagramUrlValidation.isCanonicalNormalizedUrl(sourceUrl)) {
			throw new IllegalArgumentException("sourceUrl must be a canonical normalized Instagram URL");
		}
		if (shortcode == null || !PreviewContract.SHORTCODE_PATTERN.matcher(shortcode).matches()) {
			throw new IllegalArgumentException("shortcode must match [A-Za-z0-9_-]{5,64}");
		}
		if (resolvedContentType == null) {
			throw new IllegalArgumentException("resolvedContentType must be present");
		}
		if (caption == null || coverage == null || provenance == null) {
			throw new IllegalArgumentException("caption, coverage and provenance must be present");
		}
		CoverageChannel captionChannel = coverage.channels().caption();
		if (captionChannel.status() != caption.status()
				|| captionChannel.omittedReason() != caption.omittedReason()) {
			throw new IllegalArgumentException("coverage caption channel must mirror the caption state");
		}
	}
}
