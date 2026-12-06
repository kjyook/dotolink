package com.pinpop.savedplacecard.application.port.in;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Authenticated owner plus the three client-controlled save inputs. */
public record SavePlaceCardBatchCommand(
		UUID ownerId,
		String saveProof,
		List<String> selectedCandidateIds,
		String idempotencyKey) {

	public SavePlaceCardBatchCommand {
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(saveProof, "saveProof");
		Objects.requireNonNull(selectedCandidateIds, "selectedCandidateIds");
		Objects.requireNonNull(idempotencyKey, "idempotencyKey");
		selectedCandidateIds = List.copyOf(selectedCandidateIds);
	}

	@Override
	public String toString() {
		return "SavePlaceCardBatchCommand[fields=<redacted>]";
	}
}
