package com.pinpop.modelinference.infrastructure.gemini;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;

import org.junit.jupiter.api.Test;

class GeminiProtocolTest {

	@Test
	void buildsTheGenerateContentPathForABareModelIdentifier() {
		assertThat(GeminiProtocol.endpointPath("gemini-3.5-flash-lite"))
			.isEqualTo("/v1beta/models/gemini-3.5-flash-lite:generateContent");
	}

	@Test
	void rejectsAModelIdentifierThatCouldReshapeTheEndpoint() {
		for (String modelId : new String[] {
				"../../v1beta/models/other",
				"model:generateContent?key=leak",
				"model/child",
				"model id",
				""
		}) {
			assertThatThrownBy(() -> GeminiProtocol.endpointPath(modelId))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("bare provider model identifier");
		}
		assertThatThrownBy(() -> GeminiProtocol.endpointPath(null))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void acceptsTheProductionOriginWithOrWithoutATrailingSlash() {
		assertThat(GeminiProtocol.allowedBaseUri(GeminiProtocol.PRODUCTION_BASE_URI))
			.isEqualTo(GeminiProtocol.PRODUCTION_BASE_URI);
		assertThat(GeminiProtocol.allowedBaseUri(
				URI.create("https://generativelanguage.googleapis.com/")))
			.isEqualTo(GeminiProtocol.PRODUCTION_BASE_URI);
	}

	@Test
	void acceptsAnExplicitLoopbackTestEndpoint() {
		assertThat(GeminiProtocol.allowedBaseUri(URI.create("http://127.0.0.1:8081")))
			.isEqualTo(URI.create("http://127.0.0.1:8081"));
		assertThat(GeminiProtocol.allowedBaseUri(URI.create("http://[::1]:8081")))
			.isEqualTo(URI.create("http://[::1]:8081"));
	}

	@Test
	void rejectsEveryOtherDestination() {
		for (String candidate : new String[] {
				"https://example.invalid",
				"https://generativelanguage.googleapis.com.example.invalid",
				"https://generativelanguage.googleapis.com/v1beta",
				"https://user:secret@generativelanguage.googleapis.com",
				"https://generativelanguage.googleapis.com?key=leak",
				"http://127.0.0.1",
				"http://localhost:8081",
				"https://127.0.0.1:8081"
		}) {
			assertThat(GeminiProtocol.allowedBaseUri(URI.create(candidate)))
				.as(candidate)
				.isNull();
		}
		assertThat(GeminiProtocol.allowedBaseUri(null)).isNull();
	}

	@Test
	void modelIdentifierPredicateMatchesThePathBuilder() {
		assertThat(GeminiProtocol.isModelId("gemini-3.5-flash-lite")).isTrue();
		assertThat(GeminiProtocol.isModelId("a".repeat(64))).isTrue();
		assertThat(GeminiProtocol.isModelId("a".repeat(65))).isFalse();
		assertThat(GeminiProtocol.isModelId("model/child")).isFalse();
		assertThat(GeminiProtocol.isModelId(null)).isFalse();
	}
}
