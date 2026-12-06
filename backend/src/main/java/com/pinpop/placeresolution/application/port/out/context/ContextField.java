package com.pinpop.placeresolution.application.port.out.context;

import java.util.List;
import java.util.Set;

/**
 * One nullable evidence-backed string field. A non-null value requires evidence and must be an
 * exact substring of the trimmed quote; a null value requires null evidence. A field carrying
 * {@code EVIDENCE_MISMATCH} was nulled by validation, so the pair is always absent there.
 */
public record ContextField(String value, Evidence evidence, List<String> warningCodes) {

	private static final Set<String> ALLOWED_WARNINGS =
			Set.of(ContextContract.WARNING_EVIDENCE_MISMATCH);

	private static final ContextField ABSENT = new ContextField(null, null, List.of());

	private static final ContextField MISMATCHED =
			new ContextField(null, null, List.of(ContextContract.WARNING_EVIDENCE_MISMATCH));

	public ContextField {
		warningCodes = ContextContract.requireWarningCodes(
				warningCodes, "field warningCodes", ALLOWED_WARNINGS);
		if ((value == null) != (evidence == null)) {
			throw new IllegalArgumentException(
					"field value and evidence must be null together or present together");
		}
		if (value != null) {
			ContextContract.requireWellFormedUnicode(value, "field value");
			if (ContextContract.trimContractWhitespace(value).isEmpty()) {
				throw new IllegalArgumentException("a non-null field value must be nonblank");
			}
			/*
			 * The trimmed quote rather than the raw one: a value that survives only in the quote's
			 * padding is whitespace, not evidence. This matches the sibling preview contract.
			 */
			if (!ContextContract.trimContractWhitespace(evidence.quote()).contains(value)) {
				throw new IllegalArgumentException(
						"field value must be an exact substring of the trimmed quote");
			}
			if (warningCodes.contains(ContextContract.WARNING_EVIDENCE_MISMATCH)) {
				throw new IllegalArgumentException(
						"an EVIDENCE_MISMATCH field must carry a null value and evidence");
			}
		}
	}

	/** The model declared nothing for this field. */
	public static ContextField absent() {
		return ABSENT;
	}

	/** The model declared something this caption does not support. */
	public static ContextField mismatched() {
		return MISMATCHED;
	}

	public boolean isPresent() {
		return this.value != null;
	}

	public boolean hasMismatch() {
		return this.warningCodes.contains(ContextContract.WARNING_EVIDENCE_MISMATCH);
	}

	/** The value is caption text, which R17 keeps out of logs. */
	@Override
	public String toString() {
		return "ContextField[value=" + (this.value == null ? "null" : "<redacted>")
				+ ", evidence=" + this.evidence
				+ ", warningCodes=" + this.warningCodes + "]";
	}
}
