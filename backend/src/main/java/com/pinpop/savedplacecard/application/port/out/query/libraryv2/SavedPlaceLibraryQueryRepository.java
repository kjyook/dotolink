package com.pinpop.savedplacecard.application.port.out.query.libraryv2;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy.WeekWindow;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentGraph;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5SourceContext;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.CategoryFilter;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.ExecutionFilter;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.KeysetPosition;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy.Specification;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy.StorageState;

/** Two-statement owner-first read contract: count+anchor, then execution-filtered items. */
public interface SavedPlaceLibraryQueryRepository {

	CountSnapshot count(CountRequest request);

	List<ItemRecord> list(ItemRequest request);

	record SearchCriteria(Specification search, CategoryFilter category, boolean includeUserConfirmed, boolean includeMapSaved) {
        public SearchCriteria(Specification search, CategoryFilter category, boolean includeUserConfirmed) { this(search, category, includeUserConfirmed, false); }

        public SearchCriteria(Specification search, CategoryFilter category) { this(search, category, false); }

		public SearchCriteria {
			Objects.requireNonNull(search, "search");
			Objects.requireNonNull(category, "category");
		}
	}

	record CountRequest(SearchCriteria criteria, LocalDate continuationWeekStart) {
		public CountRequest {
			Objects.requireNonNull(criteria, "criteria");
		}
	}

	record CountSnapshot(WeekWindow week, Counts counts) {
		public CountSnapshot {
			Objects.requireNonNull(week, "week");
			Objects.requireNonNull(counts, "counts");
		}
	}

	record Counts(long total, long pending, long thisWeek, long visited) {
		private static final long JS_SAFE_MAX = 9_007_199_254_740_991L;

		public Counts {
			if (total < 0 || total > JS_SAFE_MAX || pending < 0 || pending > JS_SAFE_MAX
					|| thisWeek < 0 || thisWeek > JS_SAFE_MAX
					|| visited < 0 || visited > JS_SAFE_MAX) {
				throw new IllegalArgumentException("counts are outside JavaScript-safe range");
			}
			long sum;
			try {
				sum = Math.addExact(Math.addExact(pending, thisWeek), visited);
			}
			catch (ArithmeticException overflow) {
				throw new IllegalArgumentException("count sum overflows", overflow);
			}
			if (total != sum) {
				throw new IllegalArgumentException("total must equal execution counts");
			}
		}
	}

	record ItemRequest(
			SearchCriteria criteria,
			ExecutionFilter execution,
			WeekWindow week,
			KeysetPosition after,
			int maximumRows) {

		public ItemRequest {
			Objects.requireNonNull(criteria, "criteria");
			Objects.requireNonNull(execution, "execution");
			Objects.requireNonNull(week, "week");
			if (maximumRows < 2 || maximumRows > 51) {
				throw new IllegalArgumentException("maximumRows must be limit+1 in 2..51");
			}
		}
	}

	record ItemRecord(
			UUID ownerId,
			UUID cardId,
			UUID providerPlaceId,
			StorageState storageState,
			String placeName,
			SavedPlaceCardRegion region,
			String roadAddress,
			String lotAddress,
			String categoryName,
			String categoryGroupCode,
			String categoryGroupName,
			Instant lastSavedAt,
			String representativePreviewUrl,
			List<V5SourceContext> v5Contexts,
			EnrichmentGraph enrichment,
			long visitCount,
			Instant lastVisitedAt,
			LocalDate nextPlannedForDate, String privateAddress, List<String> selectedKeywords) {
        public ItemRecord(UUID ownerId,
			UUID cardId,
			UUID providerPlaceId,
			StorageState storageState,
			String placeName,
			SavedPlaceCardRegion region,
			String roadAddress,
			String lotAddress,
			String categoryName,
			String categoryGroupCode,
			String categoryGroupName,
			Instant lastSavedAt,
			String representativePreviewUrl,
			List<V5SourceContext> v5Contexts,
			EnrichmentGraph enrichment,
			long visitCount,
			Instant lastVisitedAt,
			LocalDate nextPlannedForDate) { this(ownerId, cardId, providerPlaceId, storageState, placeName, region, roadAddress, lotAddress, categoryName, categoryGroupCode, categoryGroupName, lastSavedAt, representativePreviewUrl, v5Contexts, enrichment, visitCount, lastVisitedAt, nextPlannedForDate, null, null); }


		public ItemRecord {
			Objects.requireNonNull(ownerId, "ownerId");
			Objects.requireNonNull(cardId, "cardId");
            if (selectedKeywords == null) Objects.requireNonNull(providerPlaceId, "providerPlaceId");
            else selectedKeywords = List.copyOf(selectedKeywords);
			Objects.requireNonNull(storageState, "storageState");
			Objects.requireNonNull(placeName, "placeName");
			Objects.requireNonNull(region, "region");
			Objects.requireNonNull(lastSavedAt, "lastSavedAt");
			v5Contexts = List.copyOf(v5Contexts);
			Objects.requireNonNull(enrichment, "enrichment");
		}

		public KeysetPosition position() {
			return new KeysetPosition(lastSavedAt, cardId);
		}
	}
}
