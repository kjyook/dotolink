package com.pinpop.modelinference.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class StructuredPromptProfileTest {
    @Test void separateAcceptanceIsExplicitAndBothSchemasAreRedacted() {
        var original=PortContractFixtures.profile();
        assertThat(original.acceptanceSchemaJson()).isEqualTo(original.responseSchemaJson());
        var split=new StructuredPromptProfile("profile","v4","model","prompt","{\"type\":\"object\"}",4096,"{\"description\":\"private acceptance\"}");
        assertThat(split.acceptanceSchemaJson()).contains("private acceptance");
        assertThat(split.toString()).contains("acceptanceSchemaJson=<redacted>").doesNotContain("private acceptance");
        assertThatThrownBy(()->new StructuredPromptProfile("profile","v4","model","prompt","{}",4096," ")).isInstanceOf(IllegalArgumentException.class);
    }


	@Test
	void acceptsCompleteProfileAndKeepsExactValues() {
		StructuredPromptProfile profile = PortContractFixtures.profile();

		assertThat(profile.profileId()).isEqualTo("gemini-place");
		assertThat(profile.maxOutputBytes()).isEqualTo(65536);
	}

	@Test
	void rejectsBlankTextFields() {
		for (String field : new String[] {
				"profileId", "profileVersion", "modelId", "systemInstruction", "responseSchemaJson"
		}) {
			assertThatThrownBy(() -> profileWithBlank(field))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining(field + " must not be blank");
		}
	}

	@Test
	void rejectsOutputCapOutsideApprovedRange() {
		assertThatThrownBy(() -> profileWithMaxOutputBytes(0))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("maxOutputBytes");
		assertThatThrownBy(() -> profileWithMaxOutputBytes(131073))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("maxOutputBytes");
		assertThat(profileWithMaxOutputBytes(131072).maxOutputBytes()).isEqualTo(131072);
	}

	@Test
	void redactsPromptAndSchemaFromDiagnostics() {
		String rendered = PortContractFixtures.profile().toString();

		assertThat(rendered)
			.doesNotContain("Extract structured data.")
			.doesNotContain("{\"type\":\"object\"}")
			.contains("systemInstruction=<redacted>")
			.contains("responseSchemaJson=<redacted>");
	}

	private static StructuredPromptProfile profileWithBlank(String field) {
		return new StructuredPromptProfile(
				field.equals("profileId") ? " " : "gemini-place",
				field.equals("profileVersion") ? " " : "gemini-place-v1",
				field.equals("modelId") ? " " : "gemini-2.5-flash",
				field.equals("systemInstruction") ? " " : "Extract structured data.\n",
				field.equals("responseSchemaJson") ? " " : "{\"type\":\"object\"}",
				65536);
	}

	private static StructuredPromptProfile profileWithMaxOutputBytes(int maxOutputBytes) {
		return new StructuredPromptProfile(
				"gemini-place",
				"gemini-place-v1",
				"gemini-2.5-flash",
				"Extract structured data.\n",
				"{\"type\":\"object\"}",
				maxOutputBytes);
	}
}
