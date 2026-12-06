package com.pinpop.extraction.application.port.out;

import java.util.List;

/**
 * Read-only unverified place draft. {@code candidateId} is request-local ({@code p-1}..{@code p-10});
 * array order in the response is authoritative and clients never parse or sort the ID.
 * A candidate with all four values null would have been removed, so at least one value is present.
 */
public record PlaceCandidate(
		String candidateId,
		CandidateField placeName,
		CandidateField address,
		CandidateField businessHours,
		CandidateField description) {

	public PlaceCandidate {
		if (candidateId == null || !PreviewContract.CANDIDATE_ID_PATTERN.matcher(candidateId).matches()) {
			throw new IllegalArgumentException("candidateId must match p-1..p-10");
		}
		if (placeName == null || address == null || businessHours == null || description == null) {
			throw new IllegalArgumentException("all four candidate fields must be present");
		}
		if (placeName.value() == null && address.value() == null
				&& businessHours.value() == null && description.value() == null) {
			throw new IllegalArgumentException("a candidate must keep at least one non-null field value");
		}
	}

	public List<CandidateField> fields() {
		return List.of(placeName, address, businessHours, description);
	}
}
