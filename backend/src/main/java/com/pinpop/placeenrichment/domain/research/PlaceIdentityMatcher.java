package com.pinpop.placeenrichment.domain.research;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Document-scoped place identity gate shared by Tavily Search and Extract. */
public final class PlaceIdentityMatcher {

	private static final Pattern NUMBER = Pattern.compile("[0-9]{1,5}(?:-[0-9]{1,5})?");

	private static final Pattern BRANCH_TOKEN = Pattern.compile(
			"(?<![가-힣0-9])([가-힣0-9]{1,24}(?:본점|지점|점))(?![가-힣0-9])");

	private static final Map<String, String> REGION_ALIASES = aliases();

	private PlaceIdentityMatcher() {
	}

	public static Strength match(
			ResearchText.Document document, String name, String preferredAddress) {
		return assess(document, name, preferredAddress, null).strength();
	}

	public static Assessment assess(
			ResearchText.Document document,
			String name,
			String roadAddress,
			String lotAddress) {
		String normalizedDocument = normalizedDocument(document);
		String sourceDocument = sourceDocument(document);
		String normalizedName = name(name);
		if (normalizedName.isEmpty() || normalizedDocument.isEmpty()) {
			return Assessment.none();
		}

		String targetBranch = branchToken(normalizedName);
		String baseName = baseName(normalizedName, targetBranch);
		boolean fullNameMatched = containsCompact(normalizedDocument, normalizedName);
		boolean baseNameMatched = !baseName.isEmpty()
				&& containsCompact(normalizedDocument, baseName);
		boolean branchMatched = targetBranch != null
				&& baseNameMatched && containsCompact(normalizedDocument, targetBranch);
		boolean nameMatched = fullNameMatched || baseNameMatched;

		List<AddressAnchor> anchors = new ArrayList<>(2);
		AddressAnchor road = address(roadAddress);
		AddressAnchor lot = address(lotAddress);
		if (road != null) {
			anchors.add(road);
		}
		if (lot != null && !lot.equals(road)) {
			anchors.add(lot);
		}
		boolean addressMatched = anchors.stream()
				.anyMatch(anchor -> addressMatches(document, normalizedName, baseName, anchor));
		boolean branchConflict = nameMatched && targetBranch != null
				&& explicitOtherBranch(normalizedDocument, targetBranch);
		boolean addressConflict = nameMatched
				&& explicitOtherAddress(sourceDocument, anchors);
		boolean explicitConflict = branchConflict || addressConflict;

		Strength strength = !nameMatched ? Strength.NONE
				: branchMatched || addressMatched ? Strength.STRONG : Strength.WEAK;
		return new Assessment(strength, nameMatched, branchMatched, addressMatched, explicitConflict);
	}

	public enum Strength {
		NONE, WEAK, STRONG
	}

	public record Assessment(
			Strength strength,
			boolean nameMatched,
			boolean branchMatched,
			boolean addressMatched,
			boolean explicitConflict) {

		public Assessment {
			if (strength == null) {
				throw new IllegalArgumentException("identity strength is required");
			}
		}

		private static Assessment none() {
			return new Assessment(Strength.NONE, false, false, false, false);
		}
	}

	private static AddressAnchor address(String input) {
		List<String> tokens = sourceAddressTokens(input);
		String region = null;
		String district = null;
		for (int index = 0; index + 1 < tokens.size(); index++) {
			String token = tokens.get(index);
			if (REGION_ALIASES.containsKey(token)) {
				region = region(token);
				continue;
			}
			if (region == null) {
				continue;
			}
			if (isLocality(token)) {
				district = token;
			}
			String number = tokens.get(index + 1).replaceFirst("(?:번지|입니다|이다|에|의)[.]?$", "");
			if (token.matches("(?:[가-힣0-9]+(?:로|길|동[0-9]*가?|리|읍|면)|로|길)")
					&& NUMBER.matcher(number).matches()) {
				return new AddressAnchor(region, district, token, number);
			}
		}
		return null;
	}

	private static boolean addressMatches(ResearchText.Document document,
			String normalizedName, String baseName, AddressAnchor anchor) {
		List<ResearchText.Line> lines = document.lines();
		for (int nameLine = 0; nameLine < lines.size(); nameLine++) {
			String lineName = name(lines.get(nameLine).value());
			if (!containsCompact(lineName, normalizedName)
					&& !containsCompact(lineName, baseName)) {
				continue;
			}
			StringBuilder window = new StringBuilder();
			for (int index = Math.max(0, nameLine - 4);
					index <= Math.min(lines.size() - 1, nameLine + 4); index++) {
				if (!window.isEmpty()) window.append(' ');
				window.append(lines.get(index).value());
			}
			if (anchor.equals(address(window.toString()))) {
				return true;
			}
		}
		return false;
	}

	private static boolean explicitOtherAddress(
			String document, List<AddressAnchor> expectedAnchors) {
		for (String line : document.split("\\n")) {
			AddressAnchor observed = address(line);
			if (observed == null || expectedAnchors.contains(observed)
					|| expectedAnchors.stream().noneMatch(expected ->
							roadLocality(expected.locality()) == roadLocality(observed.locality()))) {
				continue;
			}
			return true;
		}
		return false;
	}

	private static boolean roadLocality(String locality) {
		return locality.endsWith("로") || locality.endsWith("길");
	}

	private static boolean explicitOtherBranch(String document, String targetBranch) {
		Matcher matcher = BRANCH_TOKEN.matcher(document);
		while (matcher.find()) {
			String observed = matcher.group(1);
			if (!observed.equals(targetBranch) && !isGenericPlaceWord(observed)) {
				return true;
			}
		}
		return false;
	}

	private static boolean isGenericPlaceWord(String value) {
		return value.equals("음식점") || value.equals("커피점") || value.equals("판매점")
				|| value.equals("편의점") || value.equals("백화점") || value.equals("면세점")
				|| value.equals("전문점") || value.equals("대리점");
	}

	private static String branchToken(String normalizedName) {
		String[] tokens = normalizedName.split(" ");
		if (tokens.length < 2) {
			return null;
		}
		String candidate = tokens[tokens.length - 1];
		return candidate.endsWith("본점") || candidate.endsWith("지점") || candidate.endsWith("점")
				? candidate : null;
	}

	private static String baseName(String normalizedName, String branch) {
		if (branch == null) {
			return normalizedName;
		}
		return normalizedName.substring(0, normalizedName.length() - branch.length()).trim();
	}

	private static boolean isLocality(String token) {
		return token.endsWith("구") || token.endsWith("군") || token.endsWith("시")
				|| token.endsWith("읍") || token.endsWith("면");
	}

	private static boolean containsCompact(String document, String target) {
		return compact(document).contains(compact(target));
	}

	private static String compact(String value) {
		return value.replace(" ", "");
	}

	private static String normalizedDocument(ResearchText.Document document) {
		StringBuilder output = new StringBuilder();
		for (ResearchText.Line line : document.lines()) {
			if (!output.isEmpty()) {
				output.append('\n');
			}
			output.append(name(line.value()));
		}
		return output.toString();
	}

	private static String sourceDocument(ResearchText.Document document) {
		StringBuilder output = new StringBuilder();
		for (ResearchText.Line line : document.lines()) {
			if (!output.isEmpty()) {
				output.append('\n');
			}
			output.append(line.value());
		}
		return output.toString();
	}

	private static String name(String value) {
		if (value == null) {
			return "";
		}
		String normalized = asciiLower(Normalizer.normalize(value, Normalizer.Form.NFC))
				.replaceAll("[·・_:：-]", " ");
		return normalized.replaceAll("[\\p{Zs}\\t]+", " ").trim();
	}

	private static List<String> sourceAddressTokens(String value) {
		if (value == null) {
			return List.of();
		}
		String normalized = asciiLower(Normalizer.normalize(value, Normalizer.Form.NFC))
				.replaceAll("[\\#*_\\|\\[\\]\\(\\)<>:;,\"'`/·：]", " ")
				.replaceAll("[\\p{Zs}\\t\\r\\n]+", " ").trim();
		return normalized.isEmpty() ? List.of() : List.of(normalized.split(" "));
	}

	private static String region(String value) {
		return REGION_ALIASES.getOrDefault(value, value);
	}

	private static String asciiLower(String value) {
		StringBuilder output = new StringBuilder(value.length());
		for (int index = 0; index < value.length(); index++) {
			char character = value.charAt(index);
			output.append(character >= 'A' && character <= 'Z'
					? (char) (character + ('a' - 'A')) : character);
		}
		return output.toString();
	}

	private static Map<String, String> aliases() {
		Map<String, String> aliases = new HashMap<>();
		put(aliases, "서울", "서울특별시", "서울");
		put(aliases, "부산", "부산광역시", "부산");
		put(aliases, "대구", "대구광역시", "대구");
		put(aliases, "인천", "인천광역시", "인천");
		put(aliases, "광주", "광주광역시", "광주");
		put(aliases, "대전", "대전광역시", "대전");
		put(aliases, "울산", "울산광역시", "울산");
		put(aliases, "세종", "세종특별자치시", "세종");
		put(aliases, "경기", "경기도", "경기");
		put(aliases, "강원", "강원특별자치도", "강원도", "강원");
		put(aliases, "충북", "충청북도", "충북");
		put(aliases, "충남", "충청남도", "충남");
		put(aliases, "전북", "전북특별자치도", "전라북도", "전북");
		put(aliases, "전남", "전라남도", "전남");
		put(aliases, "경북", "경상북도", "경북");
		put(aliases, "경남", "경상남도", "경남");
		put(aliases, "제주", "제주특별자치도", "제주도", "제주");
		return Map.copyOf(aliases);
	}

	private static void put(Map<String, String> aliases, String result, String... values) {
		for (String value : values) {
			aliases.put(value, result);
		}
	}

	private record AddressAnchor(String region, String district, String locality, String number) {
	}
}
