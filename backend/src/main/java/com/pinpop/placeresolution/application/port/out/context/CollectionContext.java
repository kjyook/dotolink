package com.pinpop.placeresolution.application.port.out.context;

import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Collection-level context read from one caption. Every field stays present even when all three
 * are empty, because "the model looked and found nothing" and "the model was never asked" are
 * different answers and only the second one drops the whole object.
 */
public record CollectionContext(
		ContextField regionText,
		DeclaredCount declaredPlaceCount,
		MultiPlaceIntent multiPlaceIntent) {

	public CollectionContext {
		Objects.requireNonNull(regionText, "regionText");
		Objects.requireNonNull(declaredPlaceCount, "declaredPlaceCount");
		Objects.requireNonNull(multiPlaceIntent, "multiPlaceIntent");
		if (!multiPlaceIntent.equals(MultiPlaceIntent.from(declaredPlaceCount))) {
			throw new IllegalArgumentException(
					"multiPlaceIntent must be derived from the validated declared count");
		}
	}

	/** Builds the collection context with the intent R5 derives from the validated count. */
	public static CollectionContext of(ContextField regionText, DeclaredCount declaredPlaceCount) {
		return new CollectionContext(
				regionText, declaredPlaceCount, MultiPlaceIntent.from(declaredPlaceCount));
	}

	/**
	 * A declared place count backed by caption evidence. The quote must carry exactly one
	 * supported count token and it must read as the same integer, so the published number is the
	 * caption's own rather than the model's summary of it.
	 */
	public record DeclaredCount(Integer value, Evidence evidence, List<String> warningCodes) {

		private static final Set<String> ALLOWED_WARNINGS =
				Set.of(ContextContract.WARNING_EVIDENCE_MISMATCH);

		private static final DeclaredCount ABSENT = new DeclaredCount(null, null, List.of());

		private static final DeclaredCount MISMATCHED =
				new DeclaredCount(null, null, List.of(ContextContract.WARNING_EVIDENCE_MISMATCH));

		public DeclaredCount {
			warningCodes = ContextContract.requireWarningCodes(
					warningCodes, "declared count warningCodes", ALLOWED_WARNINGS);
			if ((value == null) != (evidence == null)) {
				throw new IllegalArgumentException(
						"declared count value and evidence must be null together or present together");
			}
			if (value != null) {
				if (value < ContextContract.MIN_DECLARED_PLACE_COUNT
						|| value > ContextContract.MAX_DECLARED_PLACE_COUNT) {
					throw new IllegalArgumentException("declared count must be in ["
							+ ContextContract.MIN_DECLARED_PLACE_COUNT + ", "
							+ ContextContract.MAX_DECLARED_PLACE_COUNT + "]");
				}
				OptionalInt supported = ContextContract.parseDeclaredPlaceCount(evidence.quote());
				if (supported.isEmpty() || supported.getAsInt() != value) {
					throw new IllegalArgumentException(
							"declared count must equal the single count its quote supports");
				}
				if (warningCodes.contains(ContextContract.WARNING_EVIDENCE_MISMATCH)) {
					throw new IllegalArgumentException(
							"an EVIDENCE_MISMATCH declared count must carry a null value and evidence");
				}
			}
		}

		public static DeclaredCount absent() {
			return ABSENT;
		}

		public static DeclaredCount mismatched() {
			return MISMATCHED;
		}

		public boolean isPresent() {
			return this.value != null;
		}

		public boolean hasMismatch() {
			return this.warningCodes.contains(ContextContract.WARNING_EVIDENCE_MISMATCH);
		}
	}

	/**
	 * Whether the caption announces more than one place. This is Backend-derived rather than
	 * asked of the model: the count already carries the evidence, and a separate boolean would
	 * be a second opinion about the same quote with nothing to check it against.
	 */
	public record MultiPlaceIntent(Boolean value, Evidence evidence, List<String> warningCodes) {

		public MultiPlaceIntent {
			warningCodes = ContextContract.requireWarningCodes(
					warningCodes, "multi-place intent warningCodes", Set.of());
			if ((value == null) != (evidence == null)) {
				throw new IllegalArgumentException(
						"multi-place intent value and evidence must be null together or present together");
			}
		}

		/** Shares the count's evidence and nullability; a mismatched count leaves no intent. */
		public static MultiPlaceIntent from(DeclaredCount declaredPlaceCount) {
			if (!declaredPlaceCount.isPresent()) {
				return new MultiPlaceIntent(null, null, List.of());
			}
			return new MultiPlaceIntent(
					declaredPlaceCount.value() >= 2, declaredPlaceCount.evidence(), List.of());
		}
	}
}
