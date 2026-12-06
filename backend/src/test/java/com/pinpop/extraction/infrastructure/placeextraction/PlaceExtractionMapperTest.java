package com.pinpop.extraction.infrastructure.placeextraction;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.pinpop.extraction.application.port.out.ExtractionStatus;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionJson;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class PlaceExtractionMapperTest {

	private static final ObjectMapper MAPPER = PlaceExtractionJson.canonicalMapper();
	private static final PlaceExtractionMapper VALIDATOR =
			new PlaceExtractionMapper(MAPPER);

	@Test
	void validatesEvidenceAndRestoresCaptionOrderWithoutHttp() {
		String caption = "첫 장소 다음 둘째 장소";
		String modelJson = modelJson(List.of(
				place("둘째 장소", "둘째 장소"),
				place("첫 장소", "첫 장소")));

		var parsed = VALIDATOR.validate(modelJson, caption);

		assertThat(parsed.result().extraction().status()).isEqualTo(ExtractionStatus.SUCCEEDED);
		assertThat(parsed.result().places())
			.extracting(candidate -> candidate.placeName().value())
			.containsExactly("첫 장소", "둘째 장소");
		assertThat(parsed.result().places())
			.extracting(candidate -> candidate.candidateId())
			.containsExactly("p-1", "p-2");
		assertThat(parsed.counts().evidenceMismatchFieldCount()).isZero();
	}

	@Test
	void isolatesEvidenceMismatchFromSchemaAndTransportConcerns() {
		String modelJson = modelJson(List.of(place("없는 장소", "없는 장소")));

		var parsed = VALIDATOR.validate(modelJson, "caption에는 근거가 없습니다");

		assertThat(parsed.result().extraction().status()).isEqualTo(ExtractionStatus.INVALID_OUTPUT);
		assertThat(parsed.result().extraction().reasonCode()).isEqualTo("EVIDENCE_MISMATCH");
		assertThat(parsed.result().places()).isEmpty();
		assertThat(parsed.counts().evidenceMismatchFieldCount()).isEqualTo(1);
	}

	@Test
	void rejectsTrailingModelDocumentBeforeSchemaValidation() {
		var parsed = VALIDATOR.validate(
				modelJson(List.of()) + " {}",
				"caption");

		assertThat(parsed.result().extraction().status()).isEqualTo(ExtractionStatus.INVALID_OUTPUT);
		assertThat(parsed.result().extraction().reasonCode()).isEqualTo("GEMINI_INVALID_JSON");
	}

	private static String modelJson(List<Map<String, Object>> places) {
		return MAPPER.writeValueAsString(Map.of("places", places));
	}

	private static Map<String, Object> place(String value, String evidenceQuote) {
		Map<String, Object> place = new LinkedHashMap<>();
		place.put("placeName", field(value, evidenceQuote));
		place.put("address", field(null, null));
		place.put("businessHours", field(null, null));
		place.put("description", field(null, null));
		return place;
	}

	private static Map<String, Object> field(String value, String evidenceQuote) {
		Map<String, Object> field = new LinkedHashMap<>();
		field.put("value", value);
		field.put("evidenceQuote", evidenceQuote);
		return field;
	}
}
