package com.pinpop.placeresolution.application.port.out.context;

import java.util.Objects;

/**
 * One explicitly named place read from the caption, with the hints that describe it.
 *
 * <p>The place name is the only field that has to be there: an item without a supported name is
 * dropped rather than published, so every place context here can be looked up. The identifier is
 * assigned by Backend after validation and reordering, never taken from the model.
 */
public record PlaceContext(
		String placeContextId,
		ContextField placeName,
		ContextField branchHint,
		ContextField regionHint,
		ContextField addressHint,
		ContextField contextHint) {

	public PlaceContext {
		if (placeContextId == null
				|| !ContextContract.PLACE_CONTEXT_ID_PATTERN.matcher(placeContextId).matches()) {
			throw new IllegalArgumentException("placeContextId must be pc-1..pc-10");
		}
		Objects.requireNonNull(placeName, "placeName");
		Objects.requireNonNull(branchHint, "branchHint");
		Objects.requireNonNull(regionHint, "regionHint");
		Objects.requireNonNull(addressHint, "addressHint");
		Objects.requireNonNull(contextHint, "contextHint");
		if ((!placeName.isPresent() && !addressHint.isPresent()) || !placeName.warningCodes().isEmpty()) {
			throw new IllegalArgumentException(
					"a published place context requires an evidence-backed place name");
		}
	}
}
