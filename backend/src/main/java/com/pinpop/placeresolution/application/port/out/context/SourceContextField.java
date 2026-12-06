package com.pinpop.placeresolution.application.port.out.context;

import java.util.List;
import java.util.Set;

/** A nullable source-derived string with a quote-free Caption locator. */
public record SourceContextField(
		String value,
		CaptionEvidenceRef evidenceRef,
		List<String> warningCodes) {

	private static final Set<String> ALLOWED_WARNINGS =
			Set.of(ContextContract.WARNING_EVIDENCE_MISMATCH);

	private static final SourceContextField ABSENT =
			new SourceContextField(null, null, List.of());

	private static final SourceContextField MISMATCHED =
			new SourceContextField(
					null, null, List.of(ContextContract.WARNING_EVIDENCE_MISMATCH));

	public SourceContextField {
		warningCodes = ContextContract.requireWarningCodes(
				warningCodes, "source context field warningCodes", ALLOWED_WARNINGS);
		if ((value == null) != (evidenceRef == null)) {
			throw new IllegalArgumentException(
					"source context value and evidenceRef must be null or present together");
		}
		if (value != null) {
			ContextContract.requireWellFormedUnicode(value, "source context value");
			if (value.indexOf('\u0000') >= 0) {
				throw new IllegalArgumentException("source context value must not contain U+0000");
			}
			if (ContextContract.trimContractWhitespace(value).isEmpty()) {
				throw new IllegalArgumentException("source context value must be nonblank");
			}
			if (!warningCodes.isEmpty()) {
				throw new IllegalArgumentException(
						"a present source context value cannot carry a mismatch warning");
			}
		}
	}

	public static SourceContextField absent() {
		return ABSENT;
	}

	public static SourceContextField mismatched() {
		return MISMATCHED;
	}

	public static SourceContextField from(ContextField field) {
		if (field.isPresent()) {
			return new SourceContextField(
					field.value(), CaptionEvidenceRef.from(field.evidence()), field.warningCodes());
		}
		return field.hasMismatch() ? mismatched() : absent();
	}

	public boolean isPresent() {
		return this.value != null;
	}

	public boolean hasMismatch() {
		return this.warningCodes.contains(ContextContract.WARNING_EVIDENCE_MISMATCH);
	}

	@Override
	public String toString() {
		return "SourceContextField[value=" + (this.value == null ? "null" : "<redacted>")
				+ ", evidenceRef=" + this.evidenceRef
				+ ", warningCodes=" + this.warningCodes + "]";
	}
}
