package com.pinpop.extraction.infrastructure.placeextraction;

import java.util.List;

import com.pinpop.extraction.application.port.out.ExtractionOutcome;
import com.pinpop.extraction.application.port.out.ExtractionStatus;
import com.pinpop.extraction.application.port.out.PlaceCandidate;

/** Mapped place extraction result; model content is redacted from its textual representation. */
public record MappedPlaceExtraction(
		ExtractionOutcome extraction,
		List<PlaceCandidate> places,
		int providerCallCount) {

	public MappedPlaceExtraction {
		if (extraction == null || places == null) {
			throw new IllegalArgumentException("mapped outcome and places must be present");
		}
		places = List.copyOf(places);
		if (providerCallCount != 1) {
			throw new IllegalArgumentException("a mapped result must represent exactly one provider call");
		}
		boolean hasPlaces = !places.isEmpty();
		boolean successful = extraction.status() == ExtractionStatus.SUCCEEDED
				|| extraction.status() == ExtractionStatus.PARTIAL;
		if (hasPlaces != successful) {
			throw new IllegalArgumentException(
					"places must be present exactly for SUCCEEDED or PARTIAL");
		}
	}

	@Override
	public String toString() {
		return "MappedPlaceExtraction[extraction=" + this.extraction
				+ ", places=" + (this.places.isEmpty() ? "<empty>" : "<redacted-present>")
				+ ", providerCallCount=" + this.providerCallCount + "]";
	}
}
