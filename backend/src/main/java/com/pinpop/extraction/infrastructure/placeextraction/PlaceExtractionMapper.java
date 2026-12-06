package com.pinpop.extraction.infrastructure.placeextraction;

import static com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionOutcomes.invalidOutput;
import static com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionOutcomes.noCandidate;
import static com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionOutcomes.result;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.pinpop.extraction.application.port.out.CandidateField;
import com.pinpop.extraction.application.port.out.ExtractionOutcome;
import com.pinpop.extraction.application.port.out.ExtractionStatus;
import com.pinpop.extraction.application.port.out.PlaceCandidate;
import com.pinpop.extraction.application.port.out.PreviewContract;
import com.pinpop.extraction.infrastructure.placeextraction.EvidenceValidator.ValidatedField;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Validates strict structured model JSON, evidence and authoritative candidate ordering. */
public final class PlaceExtractionMapper {

	private final ObjectMapper modelMapper;

	public PlaceExtractionMapper(ObjectMapper modelMapper) {
		this.modelMapper = modelMapper;
	}

	public ModelParse validate(String modelJson, String caption) {
		if (!EvidenceValidator.isWellFormed(modelJson)) {
			return modelParsed(invalidOutput("GEMINI_INVALID_JSON"));
		}

		JsonNode modelTree;
		try {
			modelTree = JsonDocuments.parseSingle(
					this.modelMapper, modelJson.getBytes(StandardCharsets.UTF_8));
		}
		catch (RuntimeException exception) {
			return modelParsed(invalidOutput("GEMINI_INVALID_JSON"));
		}

		ModelOutput output;
		try {
			output = this.modelMapper.treeToValue(modelTree, ModelOutput.class);
		}
		catch (RuntimeException exception) {
			return modelParsed(invalidOutput("GEMINI_SCHEMA_MISMATCH"));
		}
		if (output == null
				|| output.places() == null
				|| output.places().size() > PreviewContract.MAX_PLACE_CANDIDATES) {
			return modelParsed(invalidOutput("GEMINI_SCHEMA_MISMATCH"));
		}

		int candidateLimitReachedCount =
				output.places().size() == PreviewContract.MAX_PLACE_CANDIDATES ? 1 : 0;
		List<String> extractionWarnings = candidateLimitReachedCount == 1
				? List.of(PreviewContract.WARNING_CANDIDATE_LIMIT_REACHED)
				: List.of();
		if (output.places().isEmpty()) {
			return modelParsed(
					noCandidate(extractionWarnings),
					new SanitizedCounts(0, 0, candidateLimitReachedCount));
		}

		List<ValidatedCandidate> validated = new ArrayList<>();
		int evidenceMismatchFieldCount = 0;
		for (ModelPlace raw : output.places()) {
			if (raw == null
					|| raw.placeName() == null
					|| raw.address() == null
					|| raw.businessHours() == null
					|| raw.description() == null) {
				return modelParsed(invalidOutput("GEMINI_SCHEMA_MISMATCH"));
			}

			ValidatedField placeName = validateField(raw.placeName(), caption);
			ValidatedField address = validateField(raw.address(), caption);
			ValidatedField businessHours = validateField(raw.businessHours(), caption);
			ValidatedField description = validateField(raw.description(), caption);
			evidenceMismatchFieldCount +=
					mismatchCount(placeName, address, businessHours, description);

			boolean allNull = placeName.field().value() == null
					&& address.field().value() == null
					&& businessHours.field().value() == null
					&& description.field().value() == null;
			if (!allNull) {
				validated.add(new ValidatedCandidate(
						placeName.field(),
						address.field(),
						businessHours.field(),
						description.field()));
			}
		}

		boolean anyMismatch = evidenceMismatchFieldCount > 0;
		SanitizedCounts counts = new SanitizedCounts(
				validated.size(), evidenceMismatchFieldCount, candidateLimitReachedCount);
		if (validated.isEmpty()) {
			return modelParsed(
					anyMismatch
							? invalidOutput("EVIDENCE_MISMATCH", extractionWarnings)
							: noCandidate(extractionWarnings),
					counts);
		}

		validated.sort(Comparator.comparingInt(ValidatedCandidate::firstEvidenceStart));
		List<PlaceCandidate> places = new ArrayList<>();
		for (int index = 0; index < validated.size(); index++) {
			ValidatedCandidate candidate = validated.get(index);
			places.add(new PlaceCandidate(
					"p-" + (index + 1),
					candidate.placeName(),
					candidate.address(),
					candidate.businessHours(),
					candidate.description()));
		}

		ExtractionStatus status =
				anyMismatch ? ExtractionStatus.PARTIAL : ExtractionStatus.SUCCEEDED;
		return modelParsed(
				result(new ExtractionOutcome(status, null, false, extractionWarnings), places),
				new SanitizedCounts(
						places.size(), evidenceMismatchFieldCount, candidateLimitReachedCount));
	}

	private static ValidatedField validateField(ModelField raw, String caption) {
		return EvidenceValidator.validate(raw.value(), raw.evidenceQuote(), caption);
	}

	private static int mismatchCount(ValidatedField... fields) {
		int count = 0;
		for (ValidatedField field : fields) {
			if (field.mismatch()) {
				count++;
			}
		}
		return count;
	}

	private static ModelParse modelParsed(MappedPlaceExtraction result) {
		return modelParsed(result, SanitizedCounts.empty());
	}

	private static ModelParse modelParsed(
			MappedPlaceExtraction result,
			SanitizedCounts counts) {
		return new ModelParse(result, counts);
	}

	private record ModelOutput(List<ModelPlace> places) {
	}

	private record ModelPlace(
			ModelField placeName,
			ModelField address,
			ModelField businessHours,
			ModelField description) {
	}

	private record ModelField(String value, String evidenceQuote) {
	}

	private record ValidatedCandidate(
			CandidateField placeName,
			CandidateField address,
			CandidateField businessHours,
			CandidateField description) {

		private int firstEvidenceStart() {
			return List.of(placeName, address, businessHours, description).stream()
				.filter(field -> field.evidence() != null)
				.mapToInt(field -> field.evidence().startCodePoint())
				.min()
				.orElseThrow();
		}
	}

	public record ModelParse(MappedPlaceExtraction result, SanitizedCounts counts) {
	}
}
