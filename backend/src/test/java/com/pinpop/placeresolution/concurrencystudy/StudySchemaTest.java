package com.pinpop.placeresolution.concurrencystudy;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class StudySchemaTest {

	@Test
	void generatedReportSchemaIsEnforceableDraft202012() {
		String schema = new ObjectMapper().writeValueAsString(StudyArtifacts.schema());

		assertThat(new NetworkntModelOutputSchemaValidator().isEnforceable(schema)).isTrue();
	}
}
