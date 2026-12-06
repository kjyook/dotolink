package com.pinpop.extraction.infrastructure.placeextraction;

import java.util.List;

import com.pinpop.extraction.application.port.out.ExtractionOutcome;
import com.pinpop.extraction.application.port.out.ExtractionStatus;
import com.pinpop.extraction.application.port.out.PlaceCandidate;

/** Central result mapping shared by the envelope parser and model-output validator. */
final class PlaceExtractionOutcomes {

	private PlaceExtractionOutcomes() {
	}

	static MappedPlaceExtraction safetyBlocked() {
		return result(new ExtractionOutcome(
				ExtractionStatus.SAFETY_BLOCKED,
				"GEMINI_SAFETY_BLOCKED",
				false,
				List.of()), List.of());
	}

	static MappedPlaceExtraction failedUnexpected() {
		return result(new ExtractionOutcome(
				ExtractionStatus.FAILED,
				"GEMINI_UNEXPECTED_RESPONSE",
				false,
				List.of()), List.of());
	}

	static MappedPlaceExtraction invalidOutput(String reasonCode) {
		return invalidOutput(reasonCode, List.of());
	}

	static MappedPlaceExtraction invalidOutput(
			String reasonCode,
			List<String> warningCodes) {
		return result(new ExtractionOutcome(
				ExtractionStatus.INVALID_OUTPUT,
				reasonCode,
				false,
				warningCodes), List.of());
	}

	static MappedPlaceExtraction noCandidate(List<String> warningCodes) {
		return result(new ExtractionOutcome(
				ExtractionStatus.NO_CANDIDATE,
				"NO_CANDIDATE_FOUND",
				false,
				warningCodes), List.of());
	}

	static MappedPlaceExtraction result(
			ExtractionOutcome outcome,
			List<PlaceCandidate> places) {
		return new MappedPlaceExtraction(outcome, places, 1);
	}
}
