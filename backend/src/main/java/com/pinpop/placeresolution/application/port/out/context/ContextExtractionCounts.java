package com.pinpop.placeresolution.application.port.out.context;

/**
 * Sanitized counts describing what validation did to one model response.
 *
 * <p>They exist because two consumers need to know it without seeing the caption: telemetry,
 * which may carry counts but never content, and the response root, whose warnings are defined in
 * terms of how many raw items were named and how many survived. {@code PLACE_CONTEXT_LIMIT_REACHED}
 * follows from {@link #namedPlaceLimitReached()} and {@code SOME_PLACE_NAMES_MISSING} from
 * {@link #droppedPlaceItemCount()} together with a non-empty place list. Both warnings belong to
 * the root rather than to this stage, so this port carries the facts and composes neither.
 */
public record ContextExtractionCounts(
		int rawPlaceItemCount,
		int namedPlaceCount,
		int duplicatePlaceCount,
		int evidenceMismatchFieldCount) {

	private static final ContextExtractionCounts EMPTY = new ContextExtractionCounts(0, 0, 0, 0);

	public ContextExtractionCounts {
		requireNotNegative(rawPlaceItemCount, "rawPlaceItemCount");
		requireNotNegative(namedPlaceCount, "namedPlaceCount");
		requireNotNegative(duplicatePlaceCount, "duplicatePlaceCount");
		requireNotNegative(evidenceMismatchFieldCount, "evidenceMismatchFieldCount");
		if (rawPlaceItemCount > ContextContract.MAX_PLACE_CONTEXTS) {
			throw new IllegalArgumentException(
					"rawPlaceItemCount must not exceed " + ContextContract.MAX_PLACE_CONTEXTS);
		}
		if (namedPlaceCount > rawPlaceItemCount) {
			throw new IllegalArgumentException("namedPlaceCount must not exceed rawPlaceItemCount");
		}
		if (duplicatePlaceCount > namedPlaceCount) {
			throw new IllegalArgumentException("duplicatePlaceCount must not exceed namedPlaceCount");
		}
	}

	/** No model response was validated, so nothing was counted. */
	public static ContextExtractionCounts empty() {
		return EMPTY;
	}

	/** Raw items whose place name was absent or unsupported and were therefore dropped. */
	public int droppedPlaceItemCount() {
		return this.rawPlaceItemCount - this.namedPlaceCount;
	}

	/** True when the profile returned as many places as it is allowed to return. */
	public boolean namedPlaceLimitReached() {
		return this.namedPlaceCount == ContextContract.MAX_PLACE_CONTEXTS;
	}

	private static void requireNotNegative(int value, String field) {
		if (value < 0) {
			throw new IllegalArgumentException(field + " must not be negative");
		}
	}
}
