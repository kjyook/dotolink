package com.pinpop.placeresolution.infrastructure.context;

import java.util.regex.Pattern;

import com.pinpop.placeresolution.application.port.out.context.ContextContract;

/**
 * Whether a piece of caption text is shaped like a Korean street or lot address.
 *
 * <p>This is a pure form predicate: it reads suffixes and digits and answers yes or no. It never
 * canonicalizes a place name, never decides whether two regions are the same, and deliberately
 * shares nothing with the region policy — no alias table, no canonical parse, no effective region.
 * Two things follow from that independence. Widening the alias table cannot change which
 * addresses are captured, and an address that omits the province, such as {@code 마포구 백범로 12},
 * is still recognised even though no first-level alias appears in it.
 *
 * <p>Both halves are required, which is the whole point. Requiring only an administrative token
 * would accept {@code 서울 마포구}, which is a region rather than an address and belongs in the
 * region hint; requiring only a street or lot token would accept a bare number.
 */
final class AddressShapeV1 {

	/** Administrative unit suffixes, from province level down to the block level. */
	private static final String ADMINISTRATIVE_SUFFIXES = "시군구읍면동리가";

	/** Street-name suffixes: the wide {@code 로} and the narrow {@code 길}. */
	private static final String STREET_SUFFIXES = "로길";

	/** A lot number, optionally with its sub-lot: {@code 227}, {@code 227-15}. */
	private static final Pattern LOT_NUMBER = Pattern.compile("[0-9]+(?:-[0-9]+)?");

	/** The only separators the approved predicate splits on; whitespace is already collapsed. */
	private static final Pattern SEPARATORS = Pattern.compile("[ ,/·]+");

	private AddressShapeV1() {
	}

	static boolean matches(String text) {
		if (text == null) {
			return false;
		}
		boolean administrative = false;
		boolean street = false;
		for (String token : SEPARATORS.split(ContextContract.normalizeCompact(text))) {
			if (token.isEmpty()) {
				continue;
			}
			administrative = administrative || endsWithAnyOf(token, ADMINISTRATIVE_SUFFIXES);
			street = street
					|| endsWithAnyOf(token, STREET_SUFFIXES)
					|| LOT_NUMBER.matcher(token).matches();
		}
		return administrative && street;
	}

	private static boolean endsWithAnyOf(String token, String suffixes) {
		return suffixes.indexOf(token.charAt(token.length() - 1)) >= 0;
	}
}
