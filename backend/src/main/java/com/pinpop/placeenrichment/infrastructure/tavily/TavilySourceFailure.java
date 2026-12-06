package com.pinpop.placeenrichment.infrastructure.tavily;

import java.util.Locale;
import java.nio.charset.StandardCharsets;

import tools.jackson.databind.JsonNode;

import com.pinpop.placeenrichment.infrastructure.tavily.TavilyTelemetry.Diagnostic;

/** Provider-reported hints only: never transport truth, retry authority or retained text. */
final class TavilySourceFailure {

	private TavilySourceFailure() {
	}

	static Diagnostic classify(JsonNode error) {
		if (error == null || !error.isString()
				|| error.stringValue().getBytes(StandardCharsets.UTF_8).length > 2_048) {
			return Diagnostic.SOURCE_UNAVAILABLE;
		}
		String value = error.stringValue().toLowerCase(Locale.ROOT)
				.replaceAll("https?://\\S+", "");
		if (value.matches("(?s).*\\b(?:401|403|forbidden|unauthorized|captcha|robots|blocked)\\b.*")
				|| value.contains("access denied") || value.contains("login required")) {
			return Diagnostic.SOURCE_REPORTED_ACCESS_RESTRICTED;
		}
		if (value.matches("(?s).*\\b(?:404|410)\\b.*") || value.contains("page not found")) {
			return Diagnostic.SOURCE_REPORTED_NOT_FOUND;
		}
		if (value.contains("timeout") || value.contains("timed out")) {
			return Diagnostic.SOURCE_REPORTED_TIMEOUT;
		}
		if (value.matches("(?s).*\\b(?:dns|tls|ssl)\\b.*")
				|| value.contains("connection refused") || value.contains("connection reset")
				|| value.contains("network error") || value.contains("name resolution")) {
			return Diagnostic.SOURCE_REPORTED_NETWORK_ERROR;
		}
		if (value.contains("failed to extract") || value.contains("extraction failed")
				|| value.contains("no content")) {
			return Diagnostic.SOURCE_REPORTED_EXTRACTION_ERROR;
		}
		return Diagnostic.SOURCE_UNAVAILABLE;
	}

	static Diagnostic combine(Diagnostic previous, Diagnostic next) {
		return previous == null || previous == next ? next : Diagnostic.SOURCE_REPORTED_MULTIPLE_FAILURES;
	}
}
