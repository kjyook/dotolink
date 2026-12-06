package com.pinpop.savedplacecard.application.port.out.query.mappreviewv2;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentGraph;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5SourceContext;
import com.pinpop.savedplacecard.domain.query.mappreviewv2.SavedPlaceMapPreviewQueryPolicy.KeysetPosition;

/** One SELECT-only, owner-first limit+1 read contract. */
public interface SavedPlaceMapPreviewQueryRepository {

	List<ItemRecord> list(ListRequest request);

	record ListRequest(UUID ownerId, KeysetPosition after, int maximumRows, boolean includeUserConfirmed, boolean includeAddress, boolean includeMapSaved) {
        public ListRequest(UUID ownerId, KeysetPosition after, int maximumRows, boolean includeUserConfirmed, boolean includeAddress) { this(ownerId, after, maximumRows, includeUserConfirmed, includeAddress, false); }

        public ListRequest(UUID ownerId, KeysetPosition after, int maximumRows) { this(ownerId, after, maximumRows, false, false); }


		public ListRequest(UUID ownerId, KeysetPosition after, int maximumRows, boolean inclusive) {
            this(ownerId, after, maximumRows, inclusive, false);
        }

		public ListRequest {
			Objects.requireNonNull(ownerId, "ownerId");
			if (maximumRows != 101) {
				throw new IllegalArgumentException("map preview always reads 101 rows");
			}
		}
	}

	record ItemRecord(
			UUID ownerId,
			UUID cardId,
			UUID providerPlaceId,
			String storageState,
			Instant lastSavedAt,
			boolean currentSnapshotValid,
			String displayName,
			String longitude,
			String latitude,
			String categoryName,
			String categoryGroupCode,
			String categoryGroupName,
			List<V5SourceContext> v5Contexts,
			EnrichmentGraph enrichment, List<String> selectedKeywords,
            String roadAddressName, String addressName, String userConfirmedAddress) {
        public ItemRecord(UUID ownerId, UUID cardId, UUID providerPlaceId, String storageState,
                Instant lastSavedAt, boolean currentSnapshotValid, String displayName, String longitude,
                String latitude, String categoryName, String categoryGroupCode, String categoryGroupName,
                List<V5SourceContext> v5Contexts, EnrichmentGraph enrichment, List<String> selectedKeywords) {
            this(ownerId, cardId, providerPlaceId, storageState, lastSavedAt, currentSnapshotValid, displayName,
                longitude, latitude, categoryName, categoryGroupCode, categoryGroupName, v5Contexts, enrichment,
                selectedKeywords, null, null, null);
        }
        public ItemRecord(UUID ownerId,
			UUID cardId,
			UUID providerPlaceId,
			String storageState,
			Instant lastSavedAt,
			boolean currentSnapshotValid,
			String displayName,
			String longitude,
			String latitude,
			String categoryName,
			String categoryGroupCode,
			String categoryGroupName,
			List<V5SourceContext> v5Contexts,
			EnrichmentGraph enrichment) { this(ownerId, cardId, providerPlaceId, storageState, lastSavedAt, currentSnapshotValid, displayName, longitude, latitude, categoryName, categoryGroupCode, categoryGroupName, v5Contexts, enrichment, null); }


		public ItemRecord {
			Objects.requireNonNull(ownerId, "ownerId");
			Objects.requireNonNull(cardId, "cardId");
			if (selectedKeywords == null) Objects.requireNonNull(providerPlaceId, "providerPlaceId");
            else selectedKeywords = List.copyOf(selectedKeywords);
			Objects.requireNonNull(storageState, "storageState");
			Objects.requireNonNull(lastSavedAt, "lastSavedAt");
			v5Contexts = List.copyOf(v5Contexts);
			Objects.requireNonNull(enrichment, "enrichment");
		}

		public KeysetPosition position() {
			return new KeysetPosition(this.lastSavedAt, this.cardId);
		}
	}
}
