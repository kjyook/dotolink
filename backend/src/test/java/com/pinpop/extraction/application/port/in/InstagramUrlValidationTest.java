package com.pinpop.extraction.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.Stream;

import com.pinpop.extraction.api.PreviewJson;
import com.pinpop.extraction.api.ProblemCode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class InstagramUrlValidationTest {

	private static final ObjectMapper MAPPER = PreviewJson.canonicalMapper();

	private static JsonNode urlCases() {
		return MAPPER.readTree(ContractFixtures.read(ContractFixtures.FIXTURE_DIR.resolve("url-cases.json")));
	}

	@TestFactory
	Stream<DynamicTest> acceptedUrlsNormalizeToTheCanonicalTable() {
		return stream(urlCases().get("accept")).map(entry -> DynamicTest.dynamicTest(
				entry.get("note").asString(),
				() -> {
					InstagramUrlValidation.Result result =
							InstagramUrlValidation.validate(entry.get("url").asString());
					assertThat(result).isInstanceOf(InstagramUrlValidation.Valid.class);
					NormalizedInstagramUrl url = ((InstagramUrlValidation.Valid) result).url();
					assertThat(url.normalizedUrl()).isEqualTo(entry.get("normalizedUrl").asString());
					assertThat(url.inputRouteKind().name()).isEqualTo(entry.get("inputRouteKind").asString());
					assertThat(url.shortcode()).isEqualTo(entry.get("shortcode").asString());
					assertThat(url.normalizedUrl()).endsWith("/" + url.shortcode() + "/");
					var outbound = com.pinpop.extraction.application.port.out.InstagramUrlValidation
							.validate(entry.get("url").asString());
					assertThat(outbound).isInstanceOf(
							com.pinpop.extraction.application.port.out.InstagramUrlValidation.Valid.class);
					assertThat(((com.pinpop.extraction.application.port.out.InstagramUrlValidation.Valid)
							outbound).url().normalizedUrl()).isEqualTo(url.normalizedUrl());
					if (!entry.get("url").asString().equals(url.normalizedUrl())) {
						assertThat(InstagramUrlValidation.isCanonicalNormalizedUrl(entry.get("url").asString()))
								.isFalse();
						assertThat(com.pinpop.extraction.application.port.out.InstagramUrlValidation
								.isCanonicalNormalizedUrl(entry.get("url").asString())).isFalse();
					}
				}));
	}

	@TestFactory
	Stream<DynamicTest> rejectedUrlsMapToTheirFixedProblemCode() {
		return stream(urlCases().get("reject")).map(entry -> DynamicTest.dynamicTest(
				entry.get("note").asString(),
				() -> {
					InstagramUrlValidation.Result result =
							InstagramUrlValidation.validate(entry.get("url").asString());
					assertThat(result).isInstanceOf(InstagramUrlValidation.Invalid.class);
					assertThat(((InstagramUrlValidation.Invalid) result).failure().name())
							.isEqualTo(entry.get("problemCode").asString());
					var outbound = com.pinpop.extraction.application.port.out.InstagramUrlValidation
							.validate(entry.get("url").asString());
					assertThat(outbound).isInstanceOf(
							com.pinpop.extraction.application.port.out.InstagramUrlValidation.Invalid.class);
					assertThat(((com.pinpop.extraction.application.port.out.InstagramUrlValidation.Invalid)
							outbound).failure().name()).isEqualTo(entry.get("problemCode").asString());
				}));
	}

	@Test
	void nullUrlIsRequired() {
		InstagramUrlValidation.Result result = InstagramUrlValidation.validate(null);
		assertThat(result).isInstanceOf(InstagramUrlValidation.Invalid.class);
		assertThat(((InstagramUrlValidation.Invalid) result).failure())
			.isEqualTo(PreviewInputFailure.URL_REQUIRED);
	}

	@Test
	void ecmaScriptWhitespaceAroundTheUrlIsTrimmed() {
		InstagramUrlValidation.Result result = InstagramUrlValidation.validate(
				"\u00a0https://www.instagram.com/p/DLxk2AbcDe/\ufeff");
		assertThat(result).isInstanceOf(InstagramUrlValidation.Valid.class);
		assertThat(((InstagramUrlValidation.Valid) result).url().normalizedUrl())
				.isEqualTo("https://www.instagram.com/p/DLxk2AbcDe/");
	}

	@Test
	void normalizationIsIdempotentAndCanonicalFormIsDetected() {
		for (JsonNode entry : urlCases().get("accept")) {
			String normalized = entry.get("normalizedUrl").asString();
			InstagramUrlValidation.Result revalidated = InstagramUrlValidation.validate(normalized);
			assertThat(revalidated).isInstanceOf(InstagramUrlValidation.Valid.class);
			assertThat(((InstagramUrlValidation.Valid) revalidated).url().normalizedUrl()).isEqualTo(normalized);
			assertThat(InstagramUrlValidation.isCanonicalNormalizedUrl(normalized)).isTrue();
		}
		assertThat(InstagramUrlValidation.isCanonicalNormalizedUrl("https://www.instagram.com/p/DLxk2AbcDe")).isFalse();
		assertThat(InstagramUrlValidation.isCanonicalNormalizedUrl("https://www.instagram.com/p/DLxk2AbcDe/?x=1")).isFalse();
		assertThat(InstagramUrlValidation.isCanonicalNormalizedUrl(null)).isFalse();
	}

	@Test
	void problemCodesKeepTheirFixedHttpStatuses() {
		assertThat(ProblemCode.URL_REQUIRED.httpStatus()).isEqualTo(400);
		assertThat(ProblemCode.INVALID_URL.httpStatus()).isEqualTo(400);
		assertThat(ProblemCode.URL_TOO_LONG.httpStatus()).isEqualTo(400);
		assertThat(ProblemCode.UNSUPPORTED_HOST.httpStatus()).isEqualTo(400);
		assertThat(ProblemCode.UNSUPPORTED_URL_FORMAT.httpStatus()).isEqualTo(400);
		assertThat(ProblemCode.INVALID_REQUEST.httpStatus()).isEqualTo(400);
		assertThat(ProblemCode.REQUEST_TOO_LARGE.httpStatus()).isEqualTo(413);
		assertThat(ProblemCode.UNSUPPORTED_REQUEST_MEDIA_TYPE.httpStatus()).isEqualTo(415);
		assertThat(ProblemCode.INTERNAL_ERROR.httpStatus()).isEqualTo(500);
	}

	private static Stream<JsonNode> stream(JsonNode arrayNode) {
		return List.copyOf(arrayNode.values()).stream();
	}
}
