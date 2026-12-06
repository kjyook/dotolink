package com.pinpop.extraction.application.port.out;

import java.util.List;
import java.util.Set;

/**
 * One always-present candidate field. A non-null value requires evidence and must be an exact
 * substring of the trimmed quote; a null value requires null evidence. A field carrying the
 * {@code EVIDENCE_MISMATCH} warning has been nulled by validation.
 */
public record CandidateField(String value, Evidence evidence, List<String> warningCodes) {

	private static final Set<String> ALLOWED_KNOWN_WARNINGS =
			Set.of(PreviewContract.WARNING_EVIDENCE_MISMATCH);

	public CandidateField {
		warningCodes = PreviewContract.requireWarningCodes(
				warningCodes, "field warningCodes", ALLOWED_KNOWN_WARNINGS);
		if ((value == null) != (evidence == null)) {
			throw new IllegalArgumentException("field value and evidence must be null together or present together");
		}
		if (value != null) {
			PreviewContract.requireWellFormedUnicode(value, "field value");
			if (value.isEmpty()) {
				throw new IllegalArgumentException("non-null field value must be non-empty");
			}
			if (!PreviewContract.trimContractWhitespace(evidence.quote()).contains(value)) {
				throw new IllegalArgumentException("field value must be an exact substring of the trimmed quote");
			}
			if (warningCodes.contains(PreviewContract.WARNING_EVIDENCE_MISMATCH)) {
				throw new IllegalArgumentException("EVIDENCE_MISMATCH fields must carry null value and evidence");
			}
		}
	}
}
