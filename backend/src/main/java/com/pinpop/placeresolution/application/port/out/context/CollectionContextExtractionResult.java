package com.pinpop.placeresolution.application.port.out.context;

import java.util.List;
import java.util.Objects;

/**
 * Provider-neutral result of one collection-context extraction.
 *
 * <p>The two nullability rules are the contract, not conveniences: a collection context survives
 * wherever the model's output reached field validation, so an empty one still says the caption
 * was read, and places exist only where at least one of them was supported.
 */
public record CollectionContextExtractionResult(
		ContextExtractionOutcome outcome,
		CollectionContext collectionContext,
		List<PlaceContext> places,
		ContextExtractionCounts counts) {

	public CollectionContextExtractionResult {
		Objects.requireNonNull(outcome, "outcome");
		Objects.requireNonNull(counts, "counts");
		places = List.copyOf(Objects.requireNonNull(places, "places"));
		if ((collectionContext != null) != outcome.carriesContext()) {
			throw new IllegalArgumentException(
					"a collection context exists exactly for SUCCEEDED, PARTIAL and NO_CANDIDATE");
		}
		if (!places.isEmpty() != outcome.carriesPlaces()) {
			throw new IllegalArgumentException(
					"places exist exactly for SUCCEEDED and PARTIAL");
		}
		if (places.size() > ContextContract.MAX_PLACE_CONTEXTS) {
			throw new IllegalArgumentException(
					"places must not exceed " + ContextContract.MAX_PLACE_CONTEXTS);
		}
		for (int index = 0; index < places.size(); index++) {
			String expectedId = "pc-" + (index + 1);
			if (!expectedId.equals(places.get(index).placeContextId())) {
				throw new IllegalArgumentException(
						"place context ids must run pc-1 upwards in validated source order");
			}
		}
	}

	/** No provider output was validated, so the stage carries only its failure. */
	public static CollectionContextExtractionResult failed(ContextExtractionFailure failure) {
		return new CollectionContextExtractionResult(
				failure.toOutcome(), null, List.of(), ContextExtractionCounts.empty());
	}

	/** Caption content lives in the context and places, which R17 keeps out of every log. */
	@Override
	public String toString() {
		return "CollectionContextExtractionResult[outcome=" + this.outcome
				+ ", collectionContext=" + (this.collectionContext == null ? "null" : "<redacted>")
				+ ", places=" + (this.places.isEmpty() ? "<empty>" : "<redacted-present>")
				+ ", counts=" + this.counts + "]";
	}
}
