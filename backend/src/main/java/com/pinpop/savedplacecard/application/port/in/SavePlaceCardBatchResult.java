package com.pinpop.savedplacecard.application.port.in;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Closed application result; HTTP mapping belongs to the later API work item. */
public sealed interface SavePlaceCardBatchResult
		permits SavePlaceCardBatchResult.Saved, SavePlaceCardBatchResult.Failed {

	record Saved(List<Item> items) implements SavePlaceCardBatchResult {

		public Saved {
			Objects.requireNonNull(items, "items");
			items = List.copyOf(items);
			if (items.isEmpty() || items.size() > 10) {
				throw new IllegalArgumentException("items must contain between one and ten values");
			}
		}

		@Override
		public String toString() {
			return "Saved[items=<redacted>]";
		}
	}

	record Failed(Reason reason) implements SavePlaceCardBatchResult {

		public Failed {
			Objects.requireNonNull(reason, "reason");
		}
	}

	record Item(int selectionIndex, UUID cardId, Outcome outcome, long revision) {

		public Item {
			Objects.requireNonNull(cardId, "cardId");
			Objects.requireNonNull(outcome, "outcome");
			if (selectionIndex < 0 || selectionIndex > 9) {
				throw new IllegalArgumentException("selectionIndex is outside the batch bound");
			}
			if (revision < 1 || revision > 9_007_199_254_740_991L) {
				throw new IllegalArgumentException("revision is outside the safe integer bound");
			}
		}

		@Override
		public String toString() {
			return "Item[selectionIndex=" + this.selectionIndex + ", outcome="
					+ this.outcome + ", revision=" + this.revision + ", fields=<redacted>]";
		}
	}

	enum Outcome {
		CREATED,
		SOURCE_ATTACHED,
		ALREADY_SAVED
	}

	enum Reason {
		REQUEST_INVALID,
		PROOF_INVALID,
		DUPLICATE_PROVIDER_SELECTION,
		IDEMPOTENCY_CONFLICT,
        DRAFT_CONFLICT,
        SOURCE_INFORMATION_STALE,
        RATE_LIMITED,
		UNAVAILABLE,
		INTERNAL_RETRYABLE
	}
}
