package com.pinpop.savedplacecard.application.port.out.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;

public interface SavedPlaceCardQueryRepository {

	    default Optional<DetailRecord> findDetail(UUID ownerId, UUID cardId, int maximumSources, boolean includeMapSaved) {
        if (includeMapSaved) throw new UnsupportedOperationException("Map detail reader not configured");
        return findDetail(ownerId, cardId, maximumSources);
    }

Optional<DetailRecord> findDetail(UUID ownerId, UUID cardId, int maximumSources);

	List<ListRecord> list(ListRequest request);

	record DetailRecord(
			UUID cardId,
			Instant savedAt,
			Instant lastSavedAt,
			Instant updatedAt,
			long cardRevision,
			String placeName,
			String categoryName,
			String categoryGroupCode,
			String categoryGroupName,
			String phone,
			String lotAddress,
			String roadAddress,
			BigDecimal longitude,
			BigDecimal latitude,
			String placeUrl,
			Instant providerObservedAt,
			int providerSnapshotRevision,
			UUID representativeSourceId,
			List<SourceRecord> sources,
			boolean sourcesTruncated) {
		public DetailRecord {
			Objects.requireNonNull(cardId, "cardId");
			Objects.requireNonNull(savedAt, "savedAt");
			Objects.requireNonNull(lastSavedAt, "lastSavedAt");
			Objects.requireNonNull(updatedAt, "updatedAt");
			Objects.requireNonNull(placeName, "placeName");
			Objects.requireNonNull(longitude, "longitude");
			Objects.requireNonNull(latitude, "latitude");
			Objects.requireNonNull(placeUrl, "placeUrl");
			Objects.requireNonNull(providerObservedAt, "providerObservedAt");
			Objects.requireNonNull(representativeSourceId, "representativeSourceId");
			sources = List.copyOf(sources);
			if (sources.isEmpty() || sources.size() > 20
					|| !sources.getFirst().sourceId().equals(representativeSourceId)) {
				throw new IllegalArgumentException("detail sources are not representative-first/bounded");
			}
		}
	}

	record SourceRecord(
			UUID sourceId,
			String platform,
			String resolvedContentType,
			String normalizedUrl,
			String previewUrl,
			Instant previewObservedAt,
			String retentionClass,
			Instant linkedAt,
			boolean representative) {
		public SourceRecord {
			Objects.requireNonNull(sourceId, "sourceId");
			Objects.requireNonNull(platform, "platform");
			Objects.requireNonNull(resolvedContentType, "resolvedContentType");
			Objects.requireNonNull(normalizedUrl, "normalizedUrl");
			Objects.requireNonNull(linkedAt, "linkedAt");
			int previewMembers = (previewUrl == null ? 0 : 1)
					+ (previewObservedAt == null ? 0 : 1)
					+ (retentionClass == null ? 0 : 1);
			if (previewMembers != 0 && previewMembers != 3) {
				throw new IllegalArgumentException("partial preview is invalid");
			}
		}
	}

	record CursorPosition(Instant lastSavedAt, UUID cardId) {
		public CursorPosition {
			Objects.requireNonNull(lastSavedAt, "lastSavedAt");
			Objects.requireNonNull(cardId, "cardId");
		}
	}

	record ListRequest(
			UUID ownerId,
			String categoryGroupCode,
			SavedPlaceCardRegion.Code regionCode,
			CursorPosition after,
			int maximumRows) {
		public ListRequest {
			Objects.requireNonNull(ownerId, "ownerId");
			if (maximumRows < 2 || maximumRows > 51) {
				throw new IllegalArgumentException("maximumRows must be limit+1 in 2..51");
			}
		}
	}

	record ListRecord(
			UUID cardId,
			String placeName,
			SavedPlaceCardRegion region,
			String roadAddress,
			String lotAddress,
			String categoryName,
			String categoryGroupCode,
			String categoryGroupName,
			Instant lastSavedAt,
			String representativePreviewUrl) {
		public ListRecord {
			Objects.requireNonNull(cardId, "cardId");
			Objects.requireNonNull(placeName, "placeName");
			Objects.requireNonNull(region, "region");
			Objects.requireNonNull(lastSavedAt, "lastSavedAt");
		}
	}
}
