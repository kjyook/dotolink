package com.pinpop.extraction.api;

/**
 * Exact request body {@code {"url": string}}. The value is intentionally unvalidated here:
 * {@link InstagramUrlValidation} owns rejection mapping, including {@code URL_REQUIRED} for a
 * missing or empty value, so transport code can bind with {@link PreviewJson#requestReader()}
 * first and validate second.
 */
public record ExtractionPreviewRequest(String url) {
}
