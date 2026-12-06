package com.pinpop.savedplacecard.domain.libraryux;

import java.time.Instant;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Immutable library-v3 query, cursor and response values. */
public final class SavedPlaceLibraryModels {

	public static final long JS_SAFE_MAX = 9_007_199_254_740_991L;
	public static final String TIME_ZONE = "Asia/Seoul";

	private SavedPlaceLibraryModels() {
	}

	public record Query(
			UUID ownerId,
			String normalizedQuery,
			String escapedQuery,
			Category category,
			boolean favoriteOnly,
			Execution execution,
			Sort sort,
			int limit,
			String cursor, boolean includeUserConfirmed, boolean includeMapSaved,com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext neutral) {
        public Query(UUID ownerId,String normalizedQuery,String escapedQuery,Category category,boolean favoriteOnly,Execution execution,Sort sort,int limit,String cursor,boolean includeUserConfirmed,boolean includeMapSaved){this(ownerId,normalizedQuery,escapedQuery,category,favoriteOnly,execution,sort,limit,cursor,includeUserConfirmed,includeMapSaved,null);}
        public Query(
			UUID ownerId,
			String normalizedQuery,
			String escapedQuery,
			Category category,
			boolean favoriteOnly,
			Execution execution,
			Sort sort,
			int limit,
			String cursor, boolean includeUserConfirmed) { this(ownerId, normalizedQuery, escapedQuery, category, favoriteOnly, execution, sort, limit, cursor, includeUserConfirmed, false); }


        public Query(UUID ownerId, String normalizedQuery, String escapedQuery, Category category, boolean favoriteOnly,
                Execution execution, Sort sort, int limit, String cursor) {
            this(ownerId, normalizedQuery, escapedQuery, category, favoriteOnly, execution, sort, limit, cursor, false);
        }

		public Query {
			Objects.requireNonNull(ownerId, "ownerId");
			Objects.requireNonNull(category, "category");
			Objects.requireNonNull(execution, "execution");
			Objects.requireNonNull(sort, "sort");
			if ((normalizedQuery == null) != (escapedQuery == null)
					|| limit < 1 || limit > 50
					|| cursor != null && cursor.isEmpty()) {
				throw new IllegalArgumentException("invalid library query");
			}
		}
	}

	public record Week(LocalDate start, LocalDate endExclusive) {
		public Week {
			Objects.requireNonNull(start, "start");
			Objects.requireNonNull(endExclusive, "endExclusive");
			if (start.getDayOfWeek() != DayOfWeek.MONDAY
					|| start.isBefore(LocalDate.of(1970, 1, 1))
					|| endExclusive.isAfter(LocalDate.of(9999, 12, 31))
					|| !endExclusive.equals(start.plusDays(7))) {
				throw new IllegalArgumentException("invalid library week");
			}
		}
	}

	public record CursorPosition(
			Instant lastSavedAt, UUID cardId, UUID providerSnapshotId) {
		public CursorPosition {
			Objects.requireNonNull(lastSavedAt, "lastSavedAt");
			Objects.requireNonNull(cardId, "cardId");
			Objects.requireNonNull(providerSnapshotId, "providerSnapshotId");
			if (lastSavedAt.isBefore(Instant.parse("1970-01-01T00:00:00Z"))
					|| lastSavedAt.isAfter(Instant.parse("9999-12-31T23:59:59.999999Z"))
					|| lastSavedAt.getNano() % 1_000 != 0) {
				throw new IllegalArgumentException("cursor timestamp must be microsecond aligned");
			}
		}
	}

	public record Counts(long total, long pending, long thisWeek, long visited) {
		public Counts {
			requireCount(total);
			requireCount(pending);
			requireCount(thisWeek);
			requireCount(visited);
			if (total != Math.addExact(Math.addExact(pending, thisWeek), visited)) {
				throw new IllegalArgumentException("execution counts do not sum to total");
			}
		}
	}

	public record CountSnapshot(
			Week week, long activeTotal, Counts counts, AnchorName anchorName) {
		public CountSnapshot {
			Objects.requireNonNull(week, "week");
			requireCount(activeTotal);
			Objects.requireNonNull(counts, "counts");
			if (activeTotal < counts.total()) {
				throw new IllegalArgumentException("filtered count exceeds active library");
			}
		}
	}

	public record AnchorName(String normalized, String display) {
		public AnchorName {
			Objects.requireNonNull(normalized, "normalized");
			Objects.requireNonNull(display, "display");
		}
	}

	public record Item(
			UUID ownerId,
			UUID cardId,
			StorageState storageState,
			UUID providerSnapshotId,
			String displayName,
			Region region,
			DisplayAddress address,
			DisplayCategory category,
			Instant lastSavedAt,
			ListThumbnail thumbnail,
			Category libraryCategory,
			String displayCategoryLabel,
			List<String> displayKeywords,
			Execution executionStatus,
			long visitCount,
			Instant lastVisitedAt,
			LocalDate nextPlannedForDate,
			boolean favorite,
			int keywordCount,
			boolean hasAdditionalKeywords,
			long revision) {

		public Item {
			Objects.requireNonNull(ownerId, "ownerId");
			Objects.requireNonNull(cardId, "cardId");
			Objects.requireNonNull(storageState, "storageState");
			Objects.requireNonNull(providerSnapshotId, "providerSnapshotId");
			requireScalar(displayName, "displayName");
			Objects.requireNonNull(region, "region");
			Objects.requireNonNull(address, "address");
			Objects.requireNonNull(category, "category");
			Objects.requireNonNull(lastSavedAt, "lastSavedAt");
			Objects.requireNonNull(libraryCategory, "libraryCategory");
			requireScalar(displayCategoryLabel, "displayCategoryLabel");
			displayKeywords = List.copyOf(displayKeywords);
			Objects.requireNonNull(executionStatus, "executionStatus");
			requireCount(visitCount);
			requireRevision(revision);
			if (lastSavedAt.getNano() % 1_000 != 0
					|| utf8(displayCategoryLabel) < 1 || utf8(displayCategoryLabel) > 1_024
					|| displayKeywords.size() > 3 || keywordCount < displayKeywords.size()
					|| keywordCount > 50
					|| hasAdditionalKeywords != (keywordCount > displayKeywords.size())
					|| (visitCount == 0) != (lastVisitedAt == null)
					|| lastVisitedAt != null && lastVisitedAt.getNano() % 1_000 != 0
					|| executionStatus == Execution.PENDING && visitCount != 0
					|| executionStatus == Execution.VISITED && visitCount == 0
					|| executionStatus == Execution.THIS_WEEK && nextPlannedForDate == null) {
				throw new IllegalArgumentException("invalid keyword projection");
			}
			for (String keyword : displayKeywords) {
				requireScalar(keyword, "displayKeyword");
				if (utf8(keyword) < 1 || utf8(keyword) > 64 || contractBlank(keyword)) {
					throw new IllegalArgumentException("display keyword is outside its bounds");
				}
			}
		}

		public CursorPosition cursorPosition() {
			return new CursorPosition(lastSavedAt, cardId, providerSnapshotId);
		}
	}

	public record Page(
			Category category,
			boolean favoriteOnly,
			Execution execution,
			Sort sort,
			Week week,
			long activeTotal,
			Counts counts,
			List<Item> items,
			int limit,
			String nextCursor) {

		public Page {
			Objects.requireNonNull(category, "category");
			Objects.requireNonNull(execution, "execution");
			Objects.requireNonNull(sort, "sort");
			Objects.requireNonNull(week, "week");
			requireCount(activeTotal);
			Objects.requireNonNull(counts, "counts");
			items = List.copyOf(items);
			if (activeTotal < counts.total() || limit < 1 || limit > 50 || items.size() > limit
					|| items.size() > counts.total()
					|| nextCursor != null && items.size() != limit) {
				throw new IllegalArgumentException("invalid page");
			}
			HashSet<UUID> cardIds = new HashSet<>();
			for (Item item : items) {
				boolean plannedThisWeek = item.nextPlannedForDate() != null
						&& !item.nextPlannedForDate().isBefore(week.start())
						&& item.nextPlannedForDate().isBefore(week.endExclusive());
				if (!cardIds.add(item.cardId()) || item.storageState() != StorageState.ACTIVE
						|| category != Category.ALL && item.libraryCategory() != category
						|| favoriteOnly && !item.favorite()
						|| execution != Execution.ALL && item.executionStatus() != execution
						|| (item.executionStatus() == Execution.THIS_WEEK) != plannedThisWeek) {
					throw new IllegalArgumentException("item does not satisfy the library view");
				}
			}
		}
	}

	public record KeywordSet(UUID cardId, List<String> keywords) {
		public KeywordSet {
			Objects.requireNonNull(cardId, "cardId");
			keywords = List.copyOf(keywords);
			if (keywords.size() > 50) {
				throw new IllegalArgumentException("too many keywords");
			}
			for (String keyword : keywords) {
				requireScalar(keyword, "keyword");
				if (utf8(keyword) < 1 || utf8(keyword) > 64 || contractBlank(keyword)) {
					throw new IllegalArgumentException("keyword is outside its bounds");
				}
			}
		}
	}

	public record Region(
			RegionStatus status, RegionCode code, String label, RegionReason reason) {
		public Region {
			Objects.requireNonNull(status, "status");
			if (status == RegionStatus.AVAILABLE
					? code == null || label == null || reason != null
					: code != null || label != null || reason == null) {
				throw new IllegalArgumentException("invalid region projection");
			}
		}
	}

    public record DisplayAddress(String displayLabel, String road, String lot, String kind) {
        public DisplayAddress(String displayLabel, String road, String lot) { this(displayLabel, road, lot, "KAKAO"); }
        public DisplayAddress {
            if (!List.of("KAKAO", "NAVER", "USER_CONFIRMED").contains(kind) || kind.equals("USER_CONFIRMED") && (road != null || lot != null))
                throw new IllegalArgumentException("Invalid collection address origin");
            if (kind.equals("USER_CONFIRMED")) com.pinpop.savedplacecard.domain.UserConfirmedPlace.text(displayLabel, 1024, false);
        }
    }

	public record DisplayCategory(
			String displayLabel, String name, String groupCode, String groupName) { }

	public record ListThumbnail(ThumbnailKind kind, String url) {
		public ListThumbnail {
			Objects.requireNonNull(kind, "kind");
			Objects.requireNonNull(url, "url");
		}
	}

	public enum Category { ALL, CAFE, FOOD, EXHIBITION, POPUP, OTHER }
	public enum Execution { ALL, PENDING, THIS_WEEK, VISITED }
	public enum Sort { RECENT, NAME }
	public enum StorageState { ACTIVE, REMOVED }
	public enum RegionStatus { AVAILABLE, NOT_AVAILABLE }
	public enum RegionCode { SEOUL, BUSAN, DAEGU, INCHEON, GWANGJU, DAEJEON, ULSAN, SEJONG, GYEONGGI, GANGWON, CHUNGBUK, CHUNGNAM, JEONBUK, JEONNAM, GYEONGBUK, GYEONGNAM, JEJU }
	public enum RegionReason { ADDRESS_REGION_UNRECOGNIZED, ADDRESS_REGION_CONFLICT }
	public enum ThumbnailKind { SOURCE_PREVIEW }

	public static void requireRevision(long revision) {
		if (revision < 1 || revision > JS_SAFE_MAX) {
			throw new IllegalArgumentException("revision is outside JavaScript-safe range");
		}
	}

	private static void requireCount(long value) {
		if (value < 0 || value > JS_SAFE_MAX) {
			throw new IllegalArgumentException("count is outside JavaScript-safe range");
		}
	}

	private static int utf8(String value) {
		return value.getBytes(StandardCharsets.UTF_8).length;
	}

	private static boolean contractBlank(String value) {
		String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
		for (int offset = 0; offset < normalized.length();) {
			int codePoint = normalized.codePointAt(offset);
			offset += Character.charCount(codePoint);
			if (!(codePoint >= 0x0009 && codePoint <= 0x000d
					|| codePoint >= 0x001c && codePoint <= 0x0020
					|| codePoint == 0x0085 || codePoint == 0x00a0 || codePoint == 0x1680
					|| codePoint >= 0x2000 && codePoint <= 0x200a
					|| codePoint == 0x2028 || codePoint == 0x2029 || codePoint == 0x202f
					|| codePoint == 0x205f || codePoint == 0x3000 || codePoint == 0xfeff)) {
				return false;
			}
		}
		return true;
	}

	private static void requireScalar(String value, String label) {
		Objects.requireNonNull(value, label);
		for (int index = 0; index < value.length();) {
			char current = value.charAt(index);
			if (Character.isHighSurrogate(current)) {
				if (index + 1 >= value.length()
						|| !Character.isLowSurrogate(value.charAt(index + 1))) {
					throw new IllegalArgumentException(label + " must contain Unicode scalars");
				}
				index += 2;
			}
			else if (Character.isLowSurrogate(current)) {
				throw new IllegalArgumentException(label + " must contain Unicode scalars");
			}
			else index++;
		}
	}
}
