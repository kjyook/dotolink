package com.pinpop.savedplacecard.application.port.in.query;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Address;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Category;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.DetailThumbnail;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Region;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Source;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.SourcePlatform;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Unavailable;

public record SavedPlaceCardDetail(
		String schemaVersion,
		Card card,
		Presentation presentation,
		Source representativeSource,
		Sources sources,
		Place place,
		ContentAvailability contentAvailability,
		Unavailable facts,
		Unavailable summary,
		Unavailable capabilities) {

	public SavedPlaceCardDetail {
		if (!"pinpop-saved-place-card-detail.v1".equals(schemaVersion)) {
			throw new IllegalArgumentException("invalid schemaVersion");
		}
		Objects.requireNonNull(card, "card");
		Objects.requireNonNull(presentation, "presentation");
		Objects.requireNonNull(representativeSource, "representativeSource");
		Objects.requireNonNull(sources, "sources");
		Objects.requireNonNull(place, "place");
		Objects.requireNonNull(contentAvailability, "contentAvailability");
		Objects.requireNonNull(facts, "facts");
		Objects.requireNonNull(summary, "summary");
		Objects.requireNonNull(capabilities, "capabilities");
	}

	public enum Relationship { OWNED }
	public enum StorageState { ACTIVE }
	public enum Provider { KAKAO }
	public enum RetentionState { NOT_RETAINED, NOT_COLLECTED }

	public record Card(
			UUID id, Relationship relationship, StorageState storageState,
			Instant savedAt, Instant lastSavedAt, Instant updatedAt, long revision) {
		public Card {
			Objects.requireNonNull(id, "id");
			Objects.requireNonNull(relationship, "relationship");
			Objects.requireNonNull(storageState, "storageState");
			Objects.requireNonNull(savedAt, "savedAt");
			Objects.requireNonNull(lastSavedAt, "lastSavedAt");
			Objects.requireNonNull(updatedAt, "updatedAt");
			if (revision < 1 || revision > 9_007_199_254_740_991L) {
				throw new IllegalArgumentException("revision is outside the JavaScript-safe range");
			}
		}
	}

	public record Presentation(
			String displayTitle, String shortDescription, SourcePlatform sourcePlatform,
			String categoryLabel, Region region, DetailThumbnail thumbnail) {
		public Presentation {
			Objects.requireNonNull(displayTitle, "displayTitle");
			if (shortDescription != null) {
				throw new IllegalArgumentException("v1 shortDescription must be absent");
			}
			Objects.requireNonNull(sourcePlatform, "sourcePlatform");
			Objects.requireNonNull(region, "region");
		}
	}

	public record Sources(List<Source> items, boolean truncated) {
		public Sources {
			items = List.copyOf(items);
			if (items.isEmpty() || items.size() > 20 || !items.getFirst().representative()) {
				throw new IllegalArgumentException("sources must be representative-first and bounded");
			}
		}
	}

	public record Location(String longitude, String latitude) {
		public Location {
			Objects.requireNonNull(longitude, "longitude");
			Objects.requireNonNull(latitude, "latitude");
		}
	}

	public record Freshness(String status, String reason) {
		public Freshness {
			if (!"NOT_AVAILABLE".equals(status) || !"NOT_STORED".equals(reason)) {
				throw new IllegalArgumentException("invalid freshness absence");
			}
		}
	}

	public record Provenance(Instant observedAt, int snapshotRevision, Freshness freshness) {
		public Provenance {
			Objects.requireNonNull(observedAt, "observedAt");
			if (snapshotRevision != 1) {
				throw new IllegalArgumentException("snapshotRevision must be 1");
			}
			Objects.requireNonNull(freshness, "freshness");
		}
	}

	public record Place(
			Provider provider, String name, Category category, String phone,
			Address address, Location location, String externalUrl, Provenance provenance) {
		public Place {
			Objects.requireNonNull(provider, "provider");
			Objects.requireNonNull(name, "name");
			Objects.requireNonNull(location, "location");
			Objects.requireNonNull(externalUrl, "externalUrl");
			Objects.requireNonNull(provenance, "provenance");
		}
	}

	public record ContentAvailability(
			RetentionState originalDescription,
			RetentionState caption,
			RetentionState businessHours,
			RetentionState priceRange,
			RetentionState eventDeadline) {
		public ContentAvailability {
			if (originalDescription != RetentionState.NOT_RETAINED
					|| caption != RetentionState.NOT_RETAINED
					|| businessHours != RetentionState.NOT_RETAINED
					|| priceRange != RetentionState.NOT_COLLECTED
					|| eventDeadline != RetentionState.NOT_COLLECTED) {
				throw new IllegalArgumentException("invalid v1 content availability");
			}
		}
	}
}
