package com.pinpop.savedplacecard.domain.query.libraryv2;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Conservative Kakao-only category policy. */
public final class SavedPlaceLibraryCategoryPolicy {

	public static final String POLICY = "saved-place-library-category.v1";

	private static final Set<String> EXHIBITION_SEGMENTS = Set.of(
			"전시관", "미술관", "박물관", "갤러리");
	private static final Set<String> CAFE_SEGMENTS = Set.of(
			"카페", "디저트카페", "테마카페");
	private static final Set<String> FOOD_SEGMENTS = Set.of(
			"음식점", "한식", "일식", "중식", "양식", "분식", "뷔페", "패스트푸드",
			"치킨", "피자", "술집", "주점", "호프", "요리주점", "이자카야", "와인바",
			"칵테일바", "포장마차");
	private static final Map<LibraryCategory, String> FALLBACK_LABELS = Map.of(
			LibraryCategory.POPUP, "팝업",
			LibraryCategory.EXHIBITION, "전시",
			LibraryCategory.CAFE, "카페",
			LibraryCategory.FOOD, "맛집",
			LibraryCategory.OTHER, "기타");

	private SavedPlaceLibraryCategoryPolicy() {
	}

	public static LibraryCategory resolve(String categoryName, String categoryGroupCode) {
		List<String> segments = segments(categoryName);
		if (segments.contains("팝업스토어")) {
			return LibraryCategory.POPUP;
		}
		if (segments.stream().anyMatch(EXHIBITION_SEGMENTS::contains)) {
			return LibraryCategory.EXHIBITION;
		}
		if ("CE7".equals(categoryGroupCode)
				|| segments.stream().anyMatch(CAFE_SEGMENTS::contains)) {
			return LibraryCategory.CAFE;
		}
		if ("FD6".equals(categoryGroupCode)
				|| segments.stream().anyMatch(FOOD_SEGMENTS::contains)) {
			return LibraryCategory.FOOD;
		}
		return LibraryCategory.OTHER;
	}

	public static String displayLabel(
			String categoryName, String categoryGroupName, LibraryCategory category) {
		Objects.requireNonNull(category, "category");
		String selected = null;
		for (String segment : segments(categoryName)) {
			if (!SavedPlaceLibrarySearchNormalizer.normalize(segment).isEmpty()) {
				selected = segment;
			}
		}
		if (selected == null && categoryGroupName != null
				&& !SavedPlaceLibrarySearchNormalizer.normalize(categoryGroupName).isEmpty()) {
			selected = categoryGroupName;
		}
		if (selected == null) {
			selected = FALLBACK_LABELS.get(category);
		}
		int bytes = SavedPlaceLibraryBounds.utf8Length(selected);
		if (bytes < 1 || bytes > 1_024) {
			throw new IllegalArgumentException("display category label is outside its bound");
		}
		return selected;
	}

	private static List<String> segments(String categoryName) {
		if (categoryName == null) {
			return List.of();
		}
		SavedPlaceLibraryBounds.requireScalarText(categoryName, "categoryName");
		return List.of(categoryName.split(" > ", -1));
	}

	public enum LibraryCategory {
		CAFE,
		FOOD,
		EXHIBITION,
		POPUP,
		OTHER
	}
}
