package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;

import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Narrow road/building corroboration, not geocoding or a mandatory address gate. */
public final class StoreAddressEvidence {
	private static final Pattern ROAD = Pattern.compile("(?<![가-힣0-9])([가-힣0-9]+(?:대로|로|길))\\s+(\\d+(?:-\\d+)?)(?![0-9])");
	private StoreAddressEvidence() { }
	public enum Comparison { SAME, DIFFERENT, UNCOMPARABLE }

	public static Comparison compare(TargetProfile target, String observed) {
		String expected = roadKey(target.target().roadAddress());
		String actual = roadKey(observed);
		return expected == null || actual == null ? Comparison.UNCOMPARABLE
				: expected.equals(actual) ? Comparison.SAME : Comparison.DIFFERENT;
	}

	/** Ignore review parking destinations and ambiguous multi-address text. */
	public static String observed(TargetProfile target, String sourceName, String title, String body) {
		return observed(target, sourceName, title, body, PageKind.UNKNOWN);
	}
	public static String observed(TargetProfile target, String sourceName, String title, String body, PageKind kind) {
		boolean titleOwnsStore = kind == PageKind.DETAIL && (containsBaseName(title, target.baseName())
				|| (sourceName != null && containsBaseName(title, sourceName)));
		Map<String, String> addresses = new LinkedHashMap<>();
		String[] lines = Normalizer.normalize(body, Normalizer.Form.NFC).split("\\r?\\n");
		String previous = "";
		int ignoredSection = 0;
		for (String line : lines) {
			String visible = EvidenceQuoteMatcher.displayText(line);
			String stripped = line.strip();
			int heading = 0;
			while (heading < stripped.length() && stripped.charAt(heading) == '#') heading++;
			if (heading > 6 || heading == stripped.length() || !Character.isWhitespace(stripped.charAt(heading))) heading = 0;
			boolean parkingOrTransit = visible.contains("주차") || visible.contains("대중교통");
			if (heading > 0) {
				if (ignoredSection > 0 && heading <= ignoredSection) ignoredSection = 0;
				if (parkingOrTransit && ignoredSection == 0) ignoredSection = heading;
				previous = "";
			}
			if (ignoredSection > 0 || parkingOrTransit) {
				previous = ""; continue;
			}
			boolean storeDetailHeading = visible.matches("#+\\s*(?:오시는\\s*길|매장\\s*안내)\\s*");
			if (line.strip().startsWith("#") && !storeDetailHeading
					&& !visible.matches(".*(?:주소|위치|기본정보|메뉴|영업시간|주차).*"))
				titleOwnsStore = containsBaseName(line, target.baseName())
						|| (sourceName != null && containsBaseName(line, sourceName));
			boolean owner = titleOwnsStore || containsBaseName(line, target.baseName())
					|| containsBaseName(previous, target.baseName())
					|| (sourceName != null && (containsBaseName(line, sourceName)
							|| containsBaseName(previous, sourceName)));
			boolean addressLine = visible.contains("주소") || visible.contains("위치")
					|| visible.length() <= 80;
			if (owner && addressLine) {
				var matcher = ROAD.matcher(visible);
				while (matcher.find()) addresses.putIfAbsent(matcher.group(1) + ":" + matcher.group(2), line.strip());
			}
			previous = line;
		}
		return addresses.size() == 1 ? addresses.values().iterator().next() : null;
	}

	private static String roadKey(String text) {
		if (text == null) return null;
		var matcher = ROAD.matcher(EvidenceQuoteMatcher.displayText(text));
		if (!matcher.find()) return null;
		String key = matcher.group(1) + ":" + matcher.group(2);
		return matcher.find() ? null : key;
	}
}
