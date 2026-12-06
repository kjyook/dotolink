package com.pinpop.extraction.application.port.out;

import java.util.List;

import com.pinpop.extraction.application.port.out.ExtractionOutcome;
import com.pinpop.extraction.application.port.out.ExtractionStatus;
import com.pinpop.extraction.application.port.out.PlaceCandidate;

/** Provider-neutral structured extraction result consumed by the preview use case. */
public record PlaceExtractionResult(
		ExtractionOutcome extraction,
		List<PlaceCandidate> places) {

	public PlaceExtractionResult {
		if (extraction == null || places == null) {
			throw new IllegalArgumentException("extraction outcome and places must be present");
		}
		places = List.copyOf(places);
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
		return "PlaceExtractionResult[extraction=" + this.extraction
				+ ", places=" + (this.places.isEmpty() ? "<empty>" : "<redacted-present>")
				+ "]";
	}
}
