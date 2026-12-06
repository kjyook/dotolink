package com.pinpop.extraction.infrastructure.placeextraction;

import java.util.List;
import java.util.OptionalInt;

import com.pinpop.extraction.application.port.out.CandidateField;
import com.pinpop.extraction.application.port.out.Evidence;
import com.pinpop.extraction.application.port.out.EvidenceChannel;
import com.pinpop.extraction.application.port.out.EvidenceOffsets;
import com.pinpop.extraction.application.port.out.PreviewContract;

/** Validates one model field against exact caption evidence. */
final class EvidenceValidator {

	private EvidenceValidator() {
	}

	static ValidatedField validate(String value, String quote, String caption) {
		if (value == null && quote == null) {
			return new ValidatedField(new CandidateField(null, null, List.of()), false);
		}
		if (value == null
				|| quote == null
				|| value.isEmpty()
				|| quote.isEmpty()
				|| !isWellFormed(value)
				|| !isWellFormed(quote)) {
			return mismatchField();
		}
		OptionalInt start = EvidenceOffsets.lowestOccurrenceStart(caption, quote);
		if (start.isEmpty()
				|| !PreviewContract.trimContractWhitespace(quote).contains(value)) {
			return mismatchField();
		}
		int end = start.getAsInt() + EvidenceOffsets.codePointLength(quote);
		Evidence evidence =
				new Evidence(EvidenceChannel.CAPTION, quote, start.getAsInt(), end);
		return new ValidatedField(new CandidateField(value, evidence, List.of()), false);
	}

	static boolean isWellFormed(String value) {
		try {
			PreviewContract.requireWellFormedUnicode(value, "place extraction model field");
			return true;
		}
		catch (IllegalArgumentException exception) {
			return false;
		}
	}

	private static ValidatedField mismatchField() {
		return new ValidatedField(
				new CandidateField(
						null,
						null,
						List.of(PreviewContract.WARNING_EVIDENCE_MISMATCH)),
				true);
	}

	record ValidatedField(CandidateField field, boolean mismatch) {
	}
}
