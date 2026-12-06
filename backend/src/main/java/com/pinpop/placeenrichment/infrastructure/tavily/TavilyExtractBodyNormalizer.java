package com.pinpop.placeenrichment.infrastructure.tavily;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

/** Exact body-equivalence normalization used only to select one Extract result. */
final class TavilyExtractBodyNormalizer {

	private TavilyExtractBodyNormalizer() {
	}

	static String normalize(String input, int capBytes) {
		if (input == null || input.getBytes(StandardCharsets.UTF_8).length > capBytes) {
			throw new IllegalArgumentException("Extract source body is outside its bound");
		}
		if (!wellFormedUtf16(input)) {
			throw new IllegalArgumentException("Extract source body contains malformed Unicode");
		}
		String normalized = Normalizer.normalize(
				input.replace("\r\n", "\n").replace('\r', '\n'), Normalizer.Form.NFC);
		String[] source = normalized.split("\n", -1);
		List<String> lines = new ArrayList<>(source.length);
		for (String line : source) {
			int end = line.length();
			while (end > 0 && (line.charAt(end - 1) == ' ' || line.charAt(end - 1) == '\t')) {
				end--;
			}
			lines.add(line.substring(0, end));
		}
		int first = 0;
		while (first < lines.size() && lines.get(first).isEmpty()) {
			first++;
		}
		int last = lines.size();
		while (last > first && lines.get(last - 1).isEmpty()) {
			last--;
		}
		String result = String.join("\n", lines.subList(first, last));
		if (result.getBytes(StandardCharsets.UTF_8).length > capBytes) {
			throw new IllegalArgumentException("normalized Extract source body exceeds its bound");
		}
		return result;
	}

	private static boolean wellFormedUtf16(String value) {
		for (int index = 0; index < value.length(); index++) {
			char current = value.charAt(index);
			if (Character.isHighSurrogate(current)) {
				if (++index >= value.length() || !Character.isLowSurrogate(value.charAt(index))) {
					return false;
				}
			}
			else if (Character.isLowSurrogate(current)) {
				return false;
			}
		}
		return true;
	}
}
