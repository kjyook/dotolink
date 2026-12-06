package com.pinpop.modelinference.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;

/**
 * The schema validator is the first production dependency this repository takes outside the
 * Spring Boot BOM, and Spring registers server message converters by detecting what happens to
 * be on the classpath. A transitive payload format would therefore widen every endpoint in the
 * application without any endpoint code changing, which no fixture would notice.
 *
 * <p>This pins the wire formats the server actually accepts and produces, so a future dependency
 * bump that drags in another format fails here instead of silently altering the public contract.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
class ModelInferenceDependencyFootprintTest {

	@Autowired
	private RequestMappingHandlerAdapter handlerAdapter;

	/**
	 * The baseline this pins is what the framework's own defaults already produced before the
	 * schema validator was added; the XML entries come from Spring's JAXB converters, not from
	 * this feature. Any addition or removal is a change to what every endpoint will negotiate.
	 */
	private static final List<String> APPROVED_NEGOTIABLE_MEDIA_TYPES = List.of(
			"application/octet-stream",
			"*/*",
			"text/plain",
			"application/x-www-form-urlencoded",
			"multipart/form-data",
			"multipart/mixed",
			"multipart/related",
			"application/json",
			"application/*+json",
			"application/xml",
			"text/xml",
			"application/*+xml");

	@Test
	void theServerNegotiatesNoPayloadFormatBeyondTheApprovedOnes() {
		List<MediaType> negotiable = this.handlerAdapter.getMessageConverters().stream()
			.map(HttpMessageConverter::getSupportedMediaTypes)
			.flatMap(List::stream)
			.distinct()
			.toList();

		assertThat(negotiable)
			.describedAs("the set of payload formats every endpoint negotiates has changed")
			.containsExactlyInAnyOrderElementsOf(
					APPROVED_NEGOTIABLE_MEDIA_TYPES.stream().map(MediaType::parseMediaType).toList());
	}

	@Test
	void theSchemaValidatorContributesNoAlternativePayloadCodecToTheRuntime() {
		assertThat(canLoad("tools.jackson.dataformat.yaml.YAMLMapper"))
			.describedAs("jackson-dataformat-yaml is on the runtime classpath, which makes Spring"
					+ " register an application/yaml converter for every endpoint")
			.isFalse();
	}

	private static boolean canLoad(String className) {
		try {
			Class.forName(className, false, ModelInferenceDependencyFootprintTest.class.getClassLoader());
			return true;
		}
		catch (ClassNotFoundException exception) {
			return false;
		}
	}
}
