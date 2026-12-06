package com.pinpop.placeresolution.infrastructure.context;

import java.math.BigInteger;
import java.util.List;
import java.util.OptionalInt;

import com.pinpop.placeresolution.application.port.out.context.CollectionContext;
import com.pinpop.placeresolution.application.port.out.context.ContextContract;
import com.pinpop.placeresolution.application.port.out.context.ContextField;
import com.pinpop.placeresolution.application.port.out.context.Evidence;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.context.EvidenceOffsets;

/**
 * Binds one model field to exact caption evidence.
 *
 * <p>Three rules do the work. A field is absent only when the model declared nothing; anything
 * the caption does not support is nulled with a mismatch warning rather than published; and a
 * repeated quote binds to the first occurrence inside whatever range the field is allowed to be
 * read from, so the same model output always yields the same offsets.
 */
final class ContextEvidenceValidator {

	private ContextEvidenceValidator() {
	}

	/** Validates a field whose quote may come from anywhere in the caption. */
	static ContextField validate(String value, String quote, String caption) {
		if (value == null && quote == null) {
			return ContextField.absent();
		}
		return field(value, quote, caption, 0);
	}

	/** Validates a hint whose quote must lie inside its place-local window. */
	static ContextField validateWithin(
			String value, String quote, String caption, CaptionWindow window) {
		if (value == null && quote == null) {
			return ContextField.absent();
		}
		if (window.isEmpty()) {
			return ContextField.mismatched();
		}
		return field(value, quote, window.textOf(caption), window.start());
	}

	/**
	 * Validates the declared place count. Unlike a text field the value is not read out of the
	 * quote character by character; the quote has to carry exactly one supported count token and
	 * that token has to read as the number the model returned.
	 */
	static CollectionContext.DeclaredCount validateCount(
			BigInteger value, String quote, String caption) {
		if (value == null && quote == null) {
			return CollectionContext.DeclaredCount.absent();
		}
		if (value == null || !isWellFormed(quote) || quote.isEmpty()) {
			return CollectionContext.DeclaredCount.mismatched();
		}
		OptionalInt supported = ContextContract.parseDeclaredPlaceCount(quote);
		if (supported.isEmpty()
				|| !BigInteger.valueOf(supported.getAsInt()).equals(value)) {
			return CollectionContext.DeclaredCount.mismatched();
		}
		Evidence evidence = locate(quote, caption, 0);
		return evidence == null
					? CollectionContext.DeclaredCount.mismatched()
					: new CollectionContext.DeclaredCount(supported.getAsInt(), evidence, List.of());
	}

	static boolean isWellFormed(String value) {
		if (value == null) {
			return false;
		}
		try {
			ContextContract.requireWellFormedUnicode(value, "model field");
			return true;
		}
		catch (IllegalArgumentException exception) {
			return false;
		}
	}

	/** V2 source-context strings additionally reject U+0000 at every model boundary. */
	static boolean isV2WellFormed(String value) {
		return isWellFormed(value) && value.indexOf('\u0000') < 0;
	}

	private static ContextField field(String value, String quote, String haystack, int haystackStart) {
		if (!isWellFormed(value)
					|| !isWellFormed(quote)
					|| ContextContract.trimContractWhitespace(value).isEmpty()
					|| !ContextContract.trimContractWhitespace(quote).contains(value)) {
			return ContextField.mismatched();
		}
		Evidence evidence = locate(quote, haystack, haystackStart);
		return evidence == null
				? ContextField.mismatched()
				: new ContextField(value, evidence, List.of());
	}

	/** Offsets stay caption-relative even when the search ran over a window of it. */
	private static Evidence locate(String quote, String haystack, int haystackStart) {
		OptionalInt occurrence = EvidenceOffsets.lowestOccurrenceStart(haystack, quote);
		if (occurrence.isEmpty()) {
			return null;
		}
		int start = haystackStart + occurrence.getAsInt();
		return new Evidence(
				EvidenceChannel.CAPTION, quote, start, start + EvidenceOffsets.codePointLength(quote));
	}
}
