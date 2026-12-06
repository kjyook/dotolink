package com.pinpop.savedplacecard.domain.query.libraryv2;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryCategoryPolicy.LibraryCategory;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy.ExecutionStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer.SearchValue;

/** Closed query, filter, cursor-context and keyset policy for list v2. */
public final class SavedPlaceLibraryQueryPolicy {

	public static final int DEFAULT_LIMIT = 20;
	public static final int MAXIMUM_LIMIT = 50;
	public static final String SORT = "lastSavedAt.desc,cardId.desc";

	private SavedPlaceLibraryQueryPolicy() {
	}

	public static boolean includes(CategoryFilter filter, LibraryCategory category) {
		Objects.requireNonNull(filter, "filter");
		Objects.requireNonNull(category, "category");
		return filter == CategoryFilter.ALL || filter.name().equals(category.name());
	}

	public static boolean includes(ExecutionFilter filter, ExecutionStatus status) {
		Objects.requireNonNull(filter, "filter");
		Objects.requireNonNull(status, "status");
		return filter == ExecutionFilter.ALL || filter.name().equals(status.name());
	}

	public static int compare(KeysetPosition left, KeysetPosition right) {
		int time = right.lastSavedAt().compareTo(left.lastSavedAt());
		return time != 0 ? time : right.cardId().toString().compareTo(left.cardId().toString());
	}

	public static boolean follows(KeysetPosition cursor, KeysetPosition candidate) {
		return compare(cursor, candidate) < 0;
	}

	public record EffectiveQuery(
			UUID ownerId,
			SearchValue search,
			CategoryFilter category,
			ExecutionFilter execution,
			int limit, boolean includeUserConfirmed, boolean includeMapSaved,com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext neutral) {
        public EffectiveQuery(UUID ownerId,SearchValue search,CategoryFilter category,ExecutionFilter execution,int limit,boolean includeUserConfirmed,boolean includeMapSaved){this(ownerId,search,category,execution,limit,includeUserConfirmed,includeMapSaved,null);}
        public EffectiveQuery(
			UUID ownerId,
			SearchValue search,
			CategoryFilter category,
			ExecutionFilter execution,
			int limit, boolean includeUserConfirmed) { this(ownerId, search, category, execution, limit, includeUserConfirmed, false); }

        public EffectiveQuery(UUID ownerId,
			SearchValue search,
			CategoryFilter category,
			ExecutionFilter execution,
			int limit) { this(ownerId, search, category, execution, limit, false); }


		public EffectiveQuery {
			Objects.requireNonNull(ownerId, "ownerId");
			Objects.requireNonNull(category, "category");
			Objects.requireNonNull(execution, "execution");
			if (limit < 1 || limit > MAXIMUM_LIMIT) {
				throw new IllegalArgumentException("limit must be between 1 and 50");
			}
		}

		public CursorContext cursorContext() {
			return new CursorContext(ownerId,
					search == null ? QueryState.ABSENT : QueryState.PRESENT,
					search == null ? null : search.normalized(), category, execution,
					SavedPlaceLibraryExecutionPolicy.TIME_ZONE,
					SavedPlaceLibrarySearchNormalizer.POLICY,
					(neutral==null?SavedPlaceLibraryCategoryPolicy.POLICY:com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext.CATEGORY_POLICY),
					SavedPlaceLibraryExecutionPolicy.POLICY, limit, SORT, includeUserConfirmed, includeMapSaved,neutral);
		}
	}

	public record CursorContext(
			UUID ownerId,
			QueryState queryState,
			String normalizedQuery,
			CategoryFilter category,
			ExecutionFilter execution,
			String timeZone,
			String normalizationPolicy,
			String categoryPolicy,
			String executionPolicy,
			int limit,
			String sort, boolean includeUserConfirmed, boolean includeMapSaved,com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext neutral) {
        public CursorContext(UUID ownerId,QueryState queryState,String normalizedQuery,CategoryFilter category,ExecutionFilter execution,String timeZone,String normalizationPolicy,String categoryPolicy,String executionPolicy,int limit,String sort,boolean includeUserConfirmed,boolean includeMapSaved){this(ownerId,queryState,normalizedQuery,category,execution,timeZone,normalizationPolicy,categoryPolicy,executionPolicy,limit,sort,includeUserConfirmed,includeMapSaved,null);}
        public CursorContext(
			UUID ownerId,
			QueryState queryState,
			String normalizedQuery,
			CategoryFilter category,
			ExecutionFilter execution,
			String timeZone,
			String normalizationPolicy,
			String categoryPolicy,
			String executionPolicy,
			int limit,
			String sort, boolean includeUserConfirmed) { this(ownerId, queryState, normalizedQuery, category, execution, timeZone, normalizationPolicy, categoryPolicy, executionPolicy, limit, sort, includeUserConfirmed, false); }

        public CursorContext(UUID ownerId,
			QueryState queryState,
			String normalizedQuery,
			CategoryFilter category,
			ExecutionFilter execution,
			String timeZone,
			String normalizationPolicy,
			String categoryPolicy,
			String executionPolicy,
			int limit,
			String sort) { this(ownerId, queryState, normalizedQuery, category, execution, timeZone, normalizationPolicy, categoryPolicy, executionPolicy, limit, sort, false); }


		public CursorContext {
			Objects.requireNonNull(ownerId, "ownerId");
			Objects.requireNonNull(queryState, "queryState");
			Objects.requireNonNull(category, "category");
			Objects.requireNonNull(execution, "execution");
			if ((queryState == QueryState.ABSENT) != (normalizedQuery == null)) {
				throw new IllegalArgumentException("query state and value are inconsistent");
			}
			if (normalizedQuery != null) {
				String canonical = SavedPlaceLibrarySearchNormalizer
						.query(normalizedQuery).normalized();
				if (!canonical.equals(normalizedQuery)) {
					throw new IllegalArgumentException("cursor query is not normalized");
				}
			}
			if (!SavedPlaceLibraryExecutionPolicy.TIME_ZONE.equals(timeZone)
					|| !SavedPlaceLibrarySearchNormalizer.POLICY.equals(normalizationPolicy)
					|| !(neutral==null?SavedPlaceLibraryCategoryPolicy.POLICY:com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext.CATEGORY_POLICY).equals(categoryPolicy)
					|| !SavedPlaceLibraryExecutionPolicy.POLICY.equals(executionPolicy)
					|| limit < 1 || limit > MAXIMUM_LIMIT || !SORT.equals(sort)
                    || category==CategoryFilter.OTHER&&neutral==null) {
				throw new IllegalArgumentException("cursor context is outside the policy");
			}
		}
	}

	public record KeysetPosition(Instant lastSavedAt, UUID cardId) {

		public KeysetPosition {
			SavedPlaceLibraryBounds.requireMicrosecondInstant(lastSavedAt, "lastSavedAt");
			Objects.requireNonNull(cardId, "cardId");
		}
	}

	public enum QueryState {
		ABSENT,
		PRESENT
	}

	public enum CategoryFilter {
		ALL,
		CAFE,
		FOOD,
		EXHIBITION,
		POPUP,
        OTHER
	}

	public enum ExecutionFilter {
		ALL,
		PENDING,
		THIS_WEEK,
		VISITED
	}
}
