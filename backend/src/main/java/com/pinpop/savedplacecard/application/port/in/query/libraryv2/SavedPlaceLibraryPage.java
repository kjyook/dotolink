package com.pinpop.savedplacecard.application.port.in.query.libraryv2;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.time.DayOfWeek;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.DisplayAddress;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.DisplayCategory;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.ListThumbnail;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Region;

/** Immutable application result for the additive list-v2 wire. */
public record SavedPlaceLibraryPage(
		String schemaVersion,
		Query query,
		Counts counts,
		List<Item> items,
		Page page) {

	private static final long JS_SAFE_MAX = 9_007_199_254_740_991L;

	public SavedPlaceLibraryPage {
		if (!List.of("pinpop-saved-place-card-list.v2", "pinpop-saved-place-card-list.v3", "pinpop-saved-place-card-list.v4").contains(schemaVersion)) {
			throw new IllegalArgumentException("invalid schemaVersion");
		}
		Objects.requireNonNull(query, "query");
		Objects.requireNonNull(counts, "counts");
		items = List.copyOf(items);
		Objects.requireNonNull(page, "page");
		if (items.size() > page.limit()
				|| page.nextCursor() != null && items.size() != page.limit()) {
			throw new IllegalArgumentException("page item/cursor invariant is invalid");
		}
		Set<UUID> cardIds = new HashSet<>();
		Item previous = null;
		for (Item item : items) {
			if (!cardIds.add(item.cardId())) {
				throw new IllegalArgumentException("page contains a duplicate card");
			}
			if (!query.category().includes(item.libraryCategory())
					|| !query.execution().includes(item.executionStatus())) {
				throw new IllegalArgumentException("item does not satisfy effective filters");
			}
			boolean plannedThisWeek = item.nextPlannedForDate() != null
					&& !item.nextPlannedForDate().isBefore(query.weekStart())
					&& item.nextPlannedForDate().isBefore(query.weekEndExclusive());
			if ((item.executionStatus() == ExecutionStatus.THIS_WEEK) != plannedThisWeek) {
				throw new IllegalArgumentException("item does not satisfy the frozen week");
			}
			if (previous != null && compare(previous, item) >= 0) {
				throw new IllegalArgumentException("items are not strictly keyset ordered");
			}
			previous = item;
		}
	}

	private static int compare(Item left, Item right) {
		int time = right.lastSavedAt().compareTo(left.lastSavedAt());
		return time != 0 ? time
				: right.cardId().toString().compareTo(left.cardId().toString());
	}

	public record Query(
			Category category,
			Execution execution,
			String timeZone,
			LocalDate weekStart,
			LocalDate weekEndExclusive) {

		public Query {
			Objects.requireNonNull(category, "category");
			Objects.requireNonNull(execution, "execution");
			LocalDate expectedEnd;
			try {
				expectedEnd = weekStart == null ? null : weekStart.plusDays(7);
			}
			catch (DateTimeException overflow) {
				throw new IllegalArgumentException("response week is outside range", overflow);
			}
			if (!"Asia/Seoul".equals(timeZone)
					|| weekStart == null || weekEndExclusive == null
					|| weekStart.getDayOfWeek() != DayOfWeek.MONDAY
					|| weekStart.isBefore(LocalDate.of(1970, 1, 1))
					|| weekEndExclusive.isAfter(LocalDate.of(9999, 12, 31))
					|| !weekEndExclusive.equals(expectedEnd)) {
				throw new IllegalArgumentException("invalid response query context");
			}
		}
	}

	public record Counts(long total, long pending, long thisWeek, long visited) {

		public Counts {
			requireSafe(total);
			requireSafe(pending);
			requireSafe(thisWeek);
			requireSafe(visited);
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

		private static void requireSafe(long value) {
			if (value < 0 || value > JS_SAFE_MAX) {
				throw new IllegalArgumentException("count is outside JavaScript-safe range");
			}
		}
	}

	public record Item(
			UUID cardId,
			String displayName,
			Region region,
			DisplayAddress address,
			DisplayCategory category,
			Instant lastSavedAt,
			ListThumbnail thumbnail,
			LibraryCategory libraryCategory,
			String displayCategoryLabel,
			List<String> displayKeywords,
			ExecutionStatus executionStatus,
			long visitCount,
			Instant lastVisitedAt,
			LocalDate nextPlannedForDate) {

		public Item {
			Objects.requireNonNull(cardId, "cardId");
			requireScalar(displayName, "displayName");
			Objects.requireNonNull(region, "region");
			Objects.requireNonNull(address, "address");
			Objects.requireNonNull(category, "category");
			Objects.requireNonNull(lastSavedAt, "lastSavedAt");
			Objects.requireNonNull(libraryCategory, "libraryCategory");
			requireScalar(displayCategoryLabel, "displayCategoryLabel");
			displayKeywords = List.copyOf(displayKeywords);
			Objects.requireNonNull(executionStatus, "executionStatus");
			if (lastSavedAt.getNano() % 1_000 != 0 || displayKeywords.size() > 3
					|| utf8(displayCategoryLabel) < 1 || utf8(displayCategoryLabel) > 1_024) {
				throw new IllegalArgumentException("item presentation is outside its bounds");
			}
			for (String keyword : displayKeywords) {
				requireScalar(keyword, "displayKeyword");
				if (utf8(keyword) < 1 || utf8(keyword) > 64 || contractBlank(keyword)) {
					throw new IllegalArgumentException("display keyword is outside its bounds");
				}
			}
			Counts.requireSafe(visitCount);
			if ((visitCount == 0) != (lastVisitedAt == null)
					|| lastVisitedAt != null && lastVisitedAt.getNano() % 1_000 != 0
					|| executionStatus == ExecutionStatus.PENDING && visitCount != 0
					|| executionStatus == ExecutionStatus.VISITED && visitCount == 0
					|| executionStatus == ExecutionStatus.THIS_WEEK
							&& nextPlannedForDate == null) {
				throw new IllegalArgumentException("item execution projection is inconsistent");
			}
		}
	}

	public record Page(int limit, String nextCursor) {

		public Page {
			if (limit < 1 || limit > 50 || nextCursor != null && nextCursor.isEmpty()) {
				throw new IllegalArgumentException("invalid page");
			}
		}
	}

	private static boolean contractBlank(String value) {
		String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
		for (int offset = 0; offset < normalized.length();) {
			int codePoint = normalized.codePointAt(offset);
			offset += Character.charCount(codePoint);
			if (!(codePoint >= 0x0009 && codePoint <= 0x000D
					|| codePoint >= 0x001C && codePoint <= 0x0020
					|| codePoint == 0x0085 || codePoint == 0x00A0
					|| codePoint == 0x1680
					|| codePoint >= 0x2000 && codePoint <= 0x200A
					|| codePoint == 0x2028 || codePoint == 0x2029
					|| codePoint == 0x202F || codePoint == 0x205F
					|| codePoint == 0x3000 || codePoint == 0xFEFF)) {
				return false;
			}
		}
		return true;
	}

	private static int utf8(String value) {
		return value.getBytes(StandardCharsets.UTF_8).length;
	}

	private static void requireScalar(String value, String name) {
		Objects.requireNonNull(value, name);
		for (int index = 0; index < value.length();) {
			char current = value.charAt(index);
			if (Character.isHighSurrogate(current)) {
				if (index + 1 >= value.length()
						|| !Character.isLowSurrogate(value.charAt(index + 1))) {
					throw new IllegalArgumentException(name + " must contain Unicode scalars");
				}
				index += 2;
			}
			else if (Character.isLowSurrogate(current)) {
				throw new IllegalArgumentException(name + " must contain Unicode scalars");
			}
			else {
				index++;
			}
		}
	}

	public enum Category {
		ALL,
		CAFE,
		FOOD,
		EXHIBITION,
		POPUP;

		boolean includes(LibraryCategory category) {
			return this == ALL || name().equals(category.name());
		}
	}

	public enum Execution {
		ALL,
		PENDING,
		THIS_WEEK,
		VISITED;

		boolean includes(ExecutionStatus status) {
			return this == ALL || name().equals(status.name());
		}
	}

	public enum LibraryCategory {
		CAFE,
		FOOD,
		EXHIBITION,
		POPUP,
		OTHER
	}

	public enum ExecutionStatus {
		PENDING,
		THIS_WEEK,
		VISITED
	}
}
