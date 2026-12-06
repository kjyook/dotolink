package com.pinpop.placeresolution.application.port.out.lookup;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** Provider-independent limits and lexical rules shared by lookup port values. */
public final class PlaceLookupContract {

	public static final int MAX_QUERY_BYTES = 512;

	public static final int MAX_DOCUMENTS = 5;

	public static final String CANDIDATE_LIMIT_REACHED = "CANDIDATE_LIMIT_REACHED";

	private static final Pattern PROVIDER_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");

	private static final Pattern PROVIDER_PLACE_ID = Pattern.compile("[0-9]{1,32}");

	private PlaceLookupContract() {
	}

	public static int utf8Length(String value) {
		return value.getBytes(StandardCharsets.UTF_8).length;
	}

	public static String requireWellFormedUnicode(String value, String field) {
		if (value == null) {
			throw new IllegalArgumentException(field + " must be present");
		}
		for (int index = 0; index < value.length(); ) {
			char current = value.charAt(index);
			if (Character.isHighSurrogate(current)) {
				if (index + 1 >= value.length()
						|| !Character.isLowSurrogate(value.charAt(index + 1))) {
					throw new IllegalArgumentException(field + " must be well-formed Unicode");
				}
				index += 2;
				continue;
			}
			if (Character.isLowSurrogate(current)) {
				throw new IllegalArgumentException(field + " must be well-formed Unicode");
			}
			index += 1;
		}
		return value;
	}

	public static boolean isWellFormedUnicode(String value) {
		try {
			requireWellFormedUnicode(value, "value");
			return true;
		}
		catch (IllegalArgumentException exception) {
			return false;
		}
	}

	public static String requireProviderCode(String providerCode) {
		if (providerCode == null || !PROVIDER_CODE.matcher(providerCode).matches()) {
			throw new IllegalArgumentException(
					"providerCode must be an uppercase ASCII identifier of 1..32 chars");
		}
		return providerCode;
	}

	public static String requireProviderPlaceId(String providerPlaceId) {
		if (providerPlaceId == null || !PROVIDER_PLACE_ID.matcher(providerPlaceId).matches()) {
			throw new IllegalArgumentException(
					"providerPlaceId must contain 1..32 ASCII digits");
		}
		return providerPlaceId;
	}

	static boolean isNonblank(String value) {
		return value != null && !value.isBlank();
	}
}
