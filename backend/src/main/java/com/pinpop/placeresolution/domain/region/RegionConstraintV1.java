package com.pinpop.placeresolution.domain.region;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Canonical Korean administrative prefix parsed from source evidence.
 *
 * <p>The parser is deliberately closed and conservative. It only recognizes the approved
 * first-level aliases, consumes an exact administrative-token prefix, and stops at the first
 * non-administrative token. A second first-level alias anywhere after the first token makes the
 * entire value non-canonical because it represents parallel or alternative regions.
 */
public record RegionConstraintV1(
		String canonicalFirstLevel,
		List<String> lowerLevelTokens) {

	public static final String POLICY_VERSION = "korean-admin-region-v1";

	private static final Pattern WHITESPACE = Pattern.compile(
			"\\s+", Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern SOURCE_SEPARATORS = Pattern.compile(
			"[\\s,/·]+", Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern ADMINISTRATIVE_TOKEN = Pattern.compile(
			"[가-힣0-9]+[시군구읍면동리가]");

	private static final Map<String, String> FIRST_LEVEL_ALIASES = aliases();
	private static final Set<String> CANONICAL_FIRST_LEVELS = Set.copyOf(
			new LinkedHashSet<>(FIRST_LEVEL_ALIASES.values()));

	public RegionConstraintV1 {
		if (!CANONICAL_FIRST_LEVELS.contains(canonicalFirstLevel)) {
			throw new IllegalArgumentException("canonicalFirstLevel is not approved by v1");
		}
		lowerLevelTokens = List.copyOf(
				Objects.requireNonNull(lowerLevelTokens, "lowerLevelTokens"));
		for (String token : lowerLevelTokens) {
			if (token == null || !ADMINISTRATIVE_TOKEN.matcher(token).matches()) {
				throw new IllegalArgumentException(
						"lowerLevelTokens must contain exact administrative tokens");
			}
			if (FIRST_LEVEL_ALIASES.containsKey(token)) {
				throw new IllegalArgumentException(
						"lowerLevelTokens must not contain another first-level alias");
			}
		}
	}

	/** Returns a canonical constraint only when the complete v1 source-prefix rule succeeds. */
	public static Optional<RegionConstraintV1> parse(String sourceText) {
		if (sourceText == null || sourceText.isBlank()) {
			return Optional.empty();
		}
		List<String> tokens = sourceTokens(sourceText);
		if (tokens.isEmpty()) {
			return Optional.empty();
		}
		Optional<String> canonicalFirstLevel = canonicalizeFirstLevel(tokens.getFirst());
		if (canonicalFirstLevel.isEmpty()) {
			return Optional.empty();
		}

		// This scan intentionally continues beyond the greedy administrative prefix.
		// Any later first-level alias makes the source text a parallel-region expression.
		for (int index = 1; index < tokens.size(); index++) {
			if (FIRST_LEVEL_ALIASES.containsKey(tokens.get(index))) {
				return Optional.empty();
			}
		}

		List<String> lowerLevelTokens = new ArrayList<>();
		for (int index = 1; index < tokens.size(); index++) {
			String token = tokens.get(index);
			if (!ADMINISTRATIVE_TOKEN.matcher(token).matches()) {
				break;
			}
			lowerLevelTokens.add(token);
		}
		return Optional.of(new RegionConstraintV1(
				canonicalFirstLevel.orElseThrow(), lowerLevelTokens));
	}

	/** Region values are derived from caption evidence and are forbidden from ordinary logs. */
	@Override
	public String toString() {
		return "RegionConstraintV1[fields=<redacted>]";
	}

    public static List<String> aliasesForFirstLevel(String canonical) {
        return FIRST_LEVEL_ALIASES.entrySet().stream().filter(entry -> entry.getValue().equals(canonical)).map(Map.Entry::getKey).sorted().toList();
    }

	static Optional<String> canonicalizeFirstLevel(String token) {
		if (token == null) {
			return Optional.empty();
		}
		return Optional.ofNullable(FIRST_LEVEL_ALIASES.get(normalizeCompact(token)));
	}

	static String normalizeCompact(String text) {
		Objects.requireNonNull(text, "text");
		String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).strip();
		return WHITESPACE.matcher(normalized).replaceAll(" ");
	}

	private static List<String> sourceTokens(String sourceText) {
		String normalized = Normalizer.normalize(sourceText, Normalizer.Form.NFKC).strip();
		if (normalized.isEmpty()) {
			return List.of();
		}
		List<String> tokens = new ArrayList<>();
		for (String token : SOURCE_SEPARATORS.split(normalized)) {
			if (!token.isEmpty()) {
				tokens.add(token);
			}
		}
		return List.copyOf(tokens);
	}

	private static Map<String, String> aliases() {
		Map<String, String> aliases = new LinkedHashMap<>();
		add(aliases, "서울특별시", "서울", "서울시", "서울특별시");
		add(aliases, "부산광역시", "부산", "부산시", "부산광역시");
		add(aliases, "대구광역시", "대구", "대구시", "대구광역시");
		add(aliases, "인천광역시", "인천", "인천시", "인천광역시");
		add(aliases, "대전광역시", "대전", "대전시", "대전광역시");
		add(aliases, "울산광역시", "울산", "울산시", "울산광역시");
		add(aliases, "세종특별자치시", "세종", "세종시", "세종특별자치시");
		add(aliases, "경기도", "경기", "경기도");
		add(aliases, "강원특별자치도", "강원", "강원도", "강원특별자치도");
		add(aliases, "충청북도", "충북", "충청북도");
		add(aliases, "충청남도", "충남", "충청남도");
		add(aliases, "전북특별자치도", "전북", "전라북도", "전북특별자치도");
		add(aliases, "전라남도", "전남", "전라남도");
		add(aliases, "경상북도", "경북", "경상북도");
		add(aliases, "경상남도", "경남", "경상남도");
		add(aliases, "제주특별자치도", "제주", "제주도", "제주특별자치도");
		add(aliases, "광주광역시", "광주광역시");
		return Map.copyOf(aliases);
	}

	private static void add(
			Map<String, String> aliases,
			String canonical,
			String... acceptedAliases) {
		for (String alias : acceptedAliases) {
			String previous = aliases.put(alias, canonical);
			if (previous != null) {
				throw new IllegalStateException("duplicate first-level alias: " + alias);
			}
		}
	}
}
