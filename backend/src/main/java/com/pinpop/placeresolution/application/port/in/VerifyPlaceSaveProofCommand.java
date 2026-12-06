package com.pinpop.placeresolution.application.port.in;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** The opaque proof and the only client-controlled save choice. */
public record VerifyPlaceSaveProofCommand(
		String saveProof,
		List<String> selectedCandidateIds,
		UUID authenticatedOwnerId, boolean requireComposedSelection) {

    public VerifyPlaceSaveProofCommand(String saveProof, List<String> selectedCandidateIds, UUID owner) {
        this(saveProof, selectedCandidateIds, owner, false);
    }
	public VerifyPlaceSaveProofCommand(String saveProof, List<String> selectedCandidateIds) {
		this(saveProof, selectedCandidateIds, null);
	}

	public VerifyPlaceSaveProofCommand {
		if (selectedCandidateIds == null) {
			selectedCandidateIds = List.of();
		}
		else {
			int boundedSize = Math.min(selectedCandidateIds.size(), 11);
			selectedCandidateIds = Collections.unmodifiableList(
					new ArrayList<>(selectedCandidateIds.subList(0, boundedSize)));
		}
	}

	@Override
	public String toString() {
		return "VerifyPlaceSaveProofCommand[saveProof=<redacted>, selectedCandidateIds=<redacted>, authenticatedOwnerId=<redacted>]";
	}
}
