package com.pinpop.placeresolution.application.port.out.context;

import java.util.Objects;

/** Result of the dormant Gemini source-context v2 extraction seam. */
public record SourceContextExtractionResult(
		ContextExtractionOutcome outcome,
		ContextExtractionCounts counts,
		SourceContextSnapshot snapshot,
		SourceContextDigests digests) {

	public SourceContextExtractionResult {
		Objects.requireNonNull(outcome, "outcome");
		Objects.requireNonNull(counts, "counts");
		if ((snapshot == null) != (digests == null)) {
			throw new IllegalArgumentException("snapshot and digests must be absent or present together");
		}
		if ((snapshot != null) != outcome.carriesContext()) {
			throw new IllegalArgumentException(
					"validated source snapshot exists exactly for context-carrying outcomes");
		}
		if (snapshot != null) {
			SourceContextSnapshot.ContextExtraction context = snapshot.contextExtraction();
			if (context.status() != outcome.status()
					|| !Objects.equals(context.reasonCode(), outcome.reasonCode())
					|| context.retryable() != outcome.retryable()
					|| !context.warningCodes().equals(outcome.warningCodes())
					|| !context.counts().equals(counts)) {
				throw new IllegalArgumentException(
						"snapshot context extraction must match the result outcome and counts");
			}
		}
	}

	public static SourceContextExtractionResult failed(ContextExtractionFailure failure) {
		return new SourceContextExtractionResult(
				failure.toOutcome(), ContextExtractionCounts.empty(), null, null);
	}

	@Override
	public String toString() {
		return "SourceContextExtractionResult[outcome=" + this.outcome
				+ ", counts=" + this.counts
				+ ", snapshot=" + (this.snapshot == null ? "null" : "<redacted>")
				+ ", digests=" + (this.digests == null ? "null" : "<redacted>") + "]";
	}
}
