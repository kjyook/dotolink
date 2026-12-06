package com.pinpop.placeresolution.domain.region;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Closed administrative-prefix comparison, not a geocoder or a street-address identity check. */
record AdministrativeAddressV1(String firstLevel, List<Part> parts, boolean roadLocator) {

	private static final Pattern ADMIN_TOKEN = Pattern.compile("[가-힣0-9]+[시군구읍면동리가]");
	private static final Pattern NUMBERED_GA = Pattern.compile("[가-힣]+[1-9][0-9]*가");
	private static final Pattern ROAD = Pattern.compile("[가-힣0-9]+(?:대로|로|길)");
	private static final Pattern ROAD_STEM = Pattern.compile("[가-힣0-9]+(?:대로|로)");
	private static final Pattern NUMBERED_BRANCH = Pattern.compile("[1-9][0-9]*(?:번)?길");
	private static final Pattern BUILDING_NUMBER = Pattern.compile("[0-9]+(?:-[0-9]+)?");

	AdministrativeAddressV1 {
		parts = List.copyOf(parts);
	}

	static Optional<AdministrativeAddressV1> fromConstraint(RegionConstraintV1 constraint) {
		return orderedParts(constraint.lowerLevelTokens()).map(parts ->
				new AdministrativeAddressV1(constraint.canonicalFirstLevel(), parts, false));
	}

	static Optional<AdministrativeAddressV1> parse(String address) {
		if (address == null || address.isBlank()) {
			return Optional.empty();
		}
		String[] tokens = RegionConstraintV1.normalizeCompact(address).split(" ");
		Optional<String> first = RegionConstraintV1.canonicalizeFirstLevel(tokens[0]);
		if (first.isEmpty()) {
			return Optional.empty();
		}
		List<String> prefix = new ArrayList<>();
		int index = 1;
		while (index < tokens.length && ADMIN_TOKEN.matcher(tokens[index]).matches()) {
			if (RegionConstraintV1.canonicalizeFirstLevel(tokens[index]).isPresent()) {
				return Optional.empty();
			}
			prefix.add(tokens[index++]);
		}
		boolean road = roadLocator(tokens, index);
		return orderedParts(prefix).map(parts ->
				new AdministrativeAddressV1(first.orElseThrow(), parts, road));
	}

	private static boolean roadLocator(String[] tokens, int index) {
		if (index + 1 < tokens.length && ROAD.matcher(tokens[index]).matches()
				&& BUILDING_NUMBER.matcher(tokens[index + 1]).matches()) {
			return true;
		}
		// Kakao can separate a numbered branch from its road stem, for example
		// "sample-daero 443-gil 39". Require the complete three-token locator so
		// an isolated numeric suffix cannot become locality evidence.
		return index + 2 < tokens.length && ROAD_STEM.matcher(tokens[index]).matches()
				&& NUMBERED_BRANCH.matcher(tokens[index + 1]).matches()
				&& BUILDING_NUMBER.matcher(tokens[index + 2]).matches();
	}

	/** A missing level is not a contradiction; only a road-locality omission can be corroborated. */
	Match match(AdministrativeAddressV1 expected, boolean roadField) {
		if (!this.firstLevel.equals(expected.firstLevel)) {
			return Match.MISMATCH;
		}
		boolean missing = false;
		boolean missingUpperLevel = false;
		for (Part required : expected.parts) {
			Part actual = atLevel(required.level);
			if (actual == null) {
				missing = true;
				missingUpperLevel |= required.level < 3;
			}
			else if (!covers(required.token, actual.token)) {
				return Match.MISMATCH;
			}
		}
		if (!missing) {
			return Match.MATCH;
		}
		return roadField && this.roadLocator && !missingUpperLevel
				? Match.COMPATIBLE_ROAD_OMISSION : Match.UNVERIFIABLE;
	}

	boolean conflictsWith(AdministrativeAddressV1 other) {
		if (!this.firstLevel.equals(other.firstLevel)) {
			return true;
		}
		for (Part part : this.parts) {
			Part otherPart = other.atLevel(part.level);
			if (otherPart != null && !covers(part.token, otherPart.token)
					&& !covers(otherPart.token, part.token)) {
				return true;
			}
		}
		return false;
	}

	boolean sameUpperHierarchy(AdministrativeAddressV1 other) {
		return this.firstLevel.equals(other.firstLevel)
				&& upperParts().equals(other.upperParts());
	}

	/** Address hints are veto-only evidence for city/county/district, never locality proof. */
	boolean upperConflictWith(AdministrativeAddressV1 hint) {
		if (!this.firstLevel.equals(hint.firstLevel)) {
			return true;
		}
		for (Part required : hint.upperParts()) {
			Part actual = atLevel(required.level);
			if (actual != null && !actual.token.equals(required.token)) {
				return true;
			}
		}
		return false;
	}

	private List<Part> upperParts() {
		return this.parts.stream().filter(part -> part.level < 3).toList();
	}

	private Part atLevel(int level) {
		return this.parts.stream().filter(part -> part.level == level).findFirst().orElse(null);
	}

	private static Optional<List<Part>> orderedParts(List<String> tokens) {
		List<Part> parts = new ArrayList<>();
		int previous = 0;
		for (String token : tokens) {
			int level = level(token);
			if (level <= previous) {
				return Optional.empty();
			}
			parts.add(new Part(level, token));
			previous = level;
		}
		return Optional.of(List.copyOf(parts));
	}

	private static int level(String token) {
		if (token.endsWith("시") || token.endsWith("군")) {
			return 1;
		}
		if (token.endsWith("구")) {
			return 2;
		}
		if (token.endsWith("읍") || token.endsWith("면") || token.endsWith("동")
				|| NUMBERED_GA.matcher(token).matches()) {
			return 3;
		}
		return token.endsWith("리") ? 4 : 0;
	}

	private static boolean covers(String required, String actual) {
		if (required.equals(actual)) {
			return true;
		}
		// A base dong may cover its numbered legal ga; no reverse or fuzzy/admin-dong aliases.
		return required.endsWith("동") && actual.startsWith(required)
				&& actual.substring(required.length()).matches("[1-9][0-9]*가");
	}

	@Override
	public String toString() {
		return "AdministrativeAddressV1[fields=<redacted>]";
	}

	enum Match {
		MATCH, MISMATCH, COMPATIBLE_ROAD_OMISSION, UNVERIFIABLE
	}

	record Part(int level, String token) {
		@Override
		public String toString() {
			return "Part[fields=<redacted>]";
		}
	}
}
