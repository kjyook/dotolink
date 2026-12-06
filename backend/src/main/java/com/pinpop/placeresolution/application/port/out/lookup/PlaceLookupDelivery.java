package com.pinpop.placeresolution.application.port.out.lookup;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import com.pinpop.placeresolution.application.port.out.lookup.ObservationRetentionPolicy.Decision;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupSelection.RejectionReasonCounts;

/**
 * Ordered result of one successful provider response before region matching.
 *
 * <p>Documents retain enough staged validation state to enforce the approved exclusive order:
 * malformed, duplicate retained provider ID, invalid URL, then region decision. In particular,
 * an invalid-URL document still carries its validated ID so a duplicate of an earlier retained
 * document is counted as duplicate first, while its unsafe URL is never exposed.
 */
public record PlaceLookupDelivery(List<Document> documents, boolean candidateLimitReached) {

	public PlaceLookupDelivery {
		documents = List.copyOf(Objects.requireNonNull(documents, "documents"));
		if (documents.size() > PlaceLookupContract.MAX_DOCUMENTS) {
			throw new IllegalArgumentException("documents must contain at most 5 entries");
		}
		for (int index = 0; index < documents.size(); index++) {
			Document document = Objects.requireNonNull(documents.get(index), "document");
			if (document.providerRank() != index + 1) {
				throw new IllegalArgumentException(
						"provider ranks must preserve the exact 1-based response order");
			}
		}
	}

	/** Applies the final region decision without losing the duplicate/reservation invariant. */
	public PlaceLookupSelection select(ObservationRetentionPolicy retentionPolicy) {
		Objects.requireNonNull(retentionPolicy, "retentionPolicy");
		List<PlaceObservation> retained = new ArrayList<>(this.documents.size());
		Set<String> retainedIds = new HashSet<>();
		MutableRejections rejections = new MutableRejections();
		for (Document document : this.documents) {
			if (document instanceof MalformedDocument) {
				rejections.malformedDocument++;
				continue;
			}
			IdentifiedDocument identified = (IdentifiedDocument) document;
			if (retainedIds.contains(identified.providerPlaceId())) {
				rejections.duplicateProviderId++;
				continue;
			}
			if (identified instanceof InvalidPlaceUrlDocument) {
				rejections.invalidPlaceUrl++;
				continue;
			}
			PlaceObservation observation = ((ReadyDocument) identified).observation();
			Decision decision = Objects.requireNonNull(
					retentionPolicy.decide(observation), "retention decision");
			switch (decision) {
				case RETAIN -> {
					retained.add(observation);
					retainedIds.add(observation.providerPlaceId());
				}
				case REGION_ADDRESS_CONFLICT -> rejections.regionAddressConflict++;
				case REGION_MISMATCH -> rejections.regionMismatch++;
				case REGION_UNVERIFIABLE -> rejections.regionUnverifiable++;
			}
		}
		return new PlaceLookupSelection(
				retained, this.documents.size(), rejections.toImmutable());
	}

	public sealed interface Document permits MalformedDocument, IdentifiedDocument {

		int providerRank();
	}

	public sealed interface IdentifiedDocument extends Document
			permits InvalidPlaceUrlDocument, ReadyDocument {

		String providerPlaceId();
	}

	/** A document rejected before any provider ID can be trusted. */
	public record MalformedDocument(int providerRank) implements Document {

		public MalformedDocument {
			requireRank(providerRank);
		}
	}

	/** A structurally valid document whose raw link failed the host/path/ID binding. */
	public record InvalidPlaceUrlDocument(
			int providerRank, String providerPlaceId) implements IdentifiedDocument {

		public InvalidPlaceUrlDocument {
			requireRank(providerRank);
			PlaceLookupContract.requireProviderPlaceId(providerPlaceId);
		}

		@Override
		public String toString() {
			return "InvalidPlaceUrlDocument[providerRank=" + this.providerRank
					+ ", providerPlaceId=<redacted>]";
		}
	}

	/** A document safe to expose to the downstream region policy. */
	public record ReadyDocument(PlaceObservation observation) implements IdentifiedDocument {

		public ReadyDocument {
			Objects.requireNonNull(observation, "observation");
		}

		@Override
		public int providerRank() {
			return this.observation.providerRank();
		}

		@Override
		public String providerPlaceId() {
			return this.observation.providerPlaceId();
		}
	}

	private static void requireRank(int providerRank) {
		if (providerRank < 1 || providerRank > PlaceLookupContract.MAX_DOCUMENTS) {
			throw new IllegalArgumentException("providerRank must be in [1, 5]");
		}
	}

	private static final class MutableRejections {

		private int regionAddressConflict;
		private int regionMismatch;
		private int regionUnverifiable;
		private int malformedDocument;
		private int duplicateProviderId;
		private int invalidPlaceUrl;

		private RejectionReasonCounts toImmutable() {
			return new RejectionReasonCounts(
					this.regionAddressConflict,
					this.regionMismatch,
					this.regionUnverifiable,
					this.malformedDocument,
					this.duplicateProviderId,
					this.invalidPlaceUrl);
		}
	}
}
