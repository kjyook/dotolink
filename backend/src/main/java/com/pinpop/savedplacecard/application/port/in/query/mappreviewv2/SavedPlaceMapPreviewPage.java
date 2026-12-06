package com.pinpop.savedplacecard.application.port.in.query.mappreviewv2;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Closed application result that mirrors the shared map-preview wire. */
public record SavedPlaceMapPreviewPage(
		String schemaVersion,
		List<Item> items,
		Page page) {

	public static final String SCHEMA_VERSION = "pinpop-saved-place-map-preview.v1";
	public static final String ADDRESS_SCHEMA_VERSION = "pinpop-saved-place-map-preview.v2";

	public SavedPlaceMapPreviewPage {
		if (!SCHEMA_VERSION.equals(schemaVersion) && !ADDRESS_SCHEMA_VERSION.equals(schemaVersion)) {
			throw new IllegalArgumentException("invalid schemaVersion");
		}
		items = List.copyOf(items);
		Objects.requireNonNull(page, "page");
		if (items.size() > page.limit()
				|| page.nextCursor() != null && items.size() != page.limit()) {
			throw new IllegalArgumentException("invalid map-preview page termination");
		}
		Set<UUID> ids = new HashSet<>();
		for (Item item : items) {
			if (SCHEMA_VERSION.equals(schemaVersion) && item.displayAddress() != null) {
				throw new IllegalArgumentException("v1 does not carry addresses");
			}
			if (!ids.add(item.cardId())) {
				throw new IllegalArgumentException("duplicate map-preview cardId");
			}
		}
	}

	public record Item(
			UUID cardId,
			String displayName,
			String longitude,
			String latitude,
			LibraryCategory libraryCategory,
			String displayCategoryLabel,
			List<String> displayKeywords,
			String displayAddress) {

		public Item(UUID cardId, String displayName, String longitude, String latitude,
				LibraryCategory libraryCategory, String displayCategoryLabel, List<String> displayKeywords) {
			this(cardId, displayName, longitude, latitude, libraryCategory, displayCategoryLabel, displayKeywords, null);
		}

		public Item {
			Objects.requireNonNull(cardId, "cardId");
			if (displayAddress != null) requireText(displayAddress, "displayAddress", 1_024, true);
			requireText(displayName, "displayName", 1_024, false);
			requireCoordinate(longitude, "longitude", -180, 180);
			requireCoordinate(latitude, "latitude", -90, 90);
			Objects.requireNonNull(libraryCategory, "libraryCategory");
			requireText(displayCategoryLabel, "displayCategoryLabel", 1_024, false);
			displayKeywords = List.copyOf(displayKeywords);
			if (displayKeywords.size() > 3) {
				throw new IllegalArgumentException("displayKeywords exceeds three values");
			}
			for (String keyword : displayKeywords) {
				requireText(keyword, "displayKeyword", 64, true);
			}
		}
	}

	public record Page(int limit, String nextCursor) {

		public Page {
			if (limit != 100 || nextCursor != null && (nextCursor.isEmpty()
					|| nextCursor.length() > 512 || !ascii(nextCursor))) {
				throw new IllegalArgumentException("invalid map-preview page");
			}
		}
	}

	public enum LibraryCategory {
		POPUP,
		EXHIBITION,
		CAFE,
		FOOD,
		OTHER
	}

	private static void requireText(
			String value, String name, int maximumBytes, boolean rejectBlank) {
		Objects.requireNonNull(value, name);
		if (!unicodeScalars(value) || value.indexOf('\0') >= 0) {
			throw new IllegalArgumentException(name + " must contain Unicode scalars");
		}
		int bytes = value.getBytes(StandardCharsets.UTF_8).length;
		if (bytes < 1 || bytes > maximumBytes || rejectBlank && contractBlank(value)) {
			throw new IllegalArgumentException(name + " is outside its bounds");
		}
	}

	private static void requireCoordinate(
			String value, String name, int minimum, int maximum) {
		Objects.requireNonNull(value, name);
		if (!Pattern.matches("(?:0|-?(?:[1-9][0-9]*))\\.[0-9]{15}", value)) {
			throw new IllegalArgumentException(name + " is not an exact scale-15 decimal");
		}
		BigDecimal decimal = new BigDecimal(value);
		if (decimal.compareTo(BigDecimal.valueOf(minimum)) < 0
				|| decimal.compareTo(BigDecimal.valueOf(maximum)) > 0
				|| decimal.signum() == 0 && value.startsWith("-")) {
			throw new IllegalArgumentException(name + " is outside persisted bounds");
		}
	}

	private static boolean unicodeScalars(String value) {
		for (int index = 0; index < value.length();) {
			char current = value.charAt(index);
			if (Character.isHighSurrogate(current)) {
				if (index + 1 >= value.length()
						|| !Character.isLowSurrogate(value.charAt(index + 1))) {
					return false;
				}
				index += 2;
			}
			else if (Character.isLowSurrogate(current)) {
				return false;
			}
			else {
				index++;
			}
		}
		return true;
	}

	private static boolean contractBlank(String value) {
		String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
		for (int offset = 0; offset < normalized.length();) {
			int codePoint = normalized.codePointAt(offset);
			offset += Character.charCount(codePoint);
			if (!(codePoint >= 0x0009 && codePoint <= 0x000d
					|| codePoint >= 0x001c && codePoint <= 0x0020
					|| codePoint == 0x0085 || codePoint == 0x00a0
					|| codePoint == 0x1680
					|| codePoint >= 0x2000 && codePoint <= 0x200a
					|| codePoint == 0x2028 || codePoint == 0x2029
					|| codePoint == 0x202f || codePoint == 0x205f
					|| codePoint == 0x3000 || codePoint == 0xfeff)) {
				return false;
			}
		}
		return true;
	}

	private static boolean ascii(String value) {
		return value.chars().allMatch(character -> character <= 0x7f);
	}
}
