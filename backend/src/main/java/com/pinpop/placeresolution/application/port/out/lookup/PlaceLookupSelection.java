package com.pinpop.placeresolution.application.port.out.lookup;

import java.util.List;
import java.util.Objects;

/** Final ordered observations and exclusive rejection counts after a retention policy runs. */
public record PlaceLookupSelection(
		List<PlaceObservation> retained,
		int observedCount,
		RejectionReasonCounts rejectionReasonCounts) {

	public PlaceLookupSelection {
		retained = List.copyOf(Objects.requireNonNull(retained, "retained"));
		Objects.requireNonNull(rejectionReasonCounts, "rejectionReasonCounts");
		if (observedCount < 0 || observedCount > PlaceLookupContract.MAX_DOCUMENTS) {
			throw new IllegalArgumentException("observedCount must be in [0, 5]");
		}
		if (retained.size() + rejectionReasonCounts.total() != observedCount) {
			throw new IllegalArgumentException(
					"retained and exclusive rejection counts must equal observedCount");
		}
	}

	public int retainedCount() {
		return this.retained.size();
	}

	public int rejectedCount() {
		return this.rejectionReasonCounts.total();
	}

	/** The six exact rejection buckets in the public lookup contract. */
	public record RejectionReasonCounts(
			int regionAddressConflict,
			int regionMismatch,
			int regionUnverifiable,
			int malformedDocument,
			int duplicateProviderId,
			int invalidPlaceUrl) {

		public RejectionReasonCounts {
			requireCount(regionAddressConflict, "regionAddressConflict");
			requireCount(regionMismatch, "regionMismatch");
			requireCount(regionUnverifiable, "regionUnverifiable");
			requireCount(malformedDocument, "malformedDocument");
			requireCount(duplicateProviderId, "duplicateProviderId");
			requireCount(invalidPlaceUrl, "invalidPlaceUrl");
			if (total() > PlaceLookupContract.MAX_DOCUMENTS) {
				throw new IllegalArgumentException("rejection counts must total at most 5");
			}
		}

		public int total() {
			return this.regionAddressConflict
					+ this.regionMismatch
					+ this.regionUnverifiable
					+ this.malformedDocument
					+ this.duplicateProviderId
					+ this.invalidPlaceUrl;
		}

		private static void requireCount(int count, String field) {
			if (count < 0 || count > PlaceLookupContract.MAX_DOCUMENTS) {
				throw new IllegalArgumentException(field + " must be in [0, 5]");
			}
		}
	}
}
