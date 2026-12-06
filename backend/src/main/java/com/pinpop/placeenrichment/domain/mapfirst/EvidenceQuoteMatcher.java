package com.pinpop.placeenrichment.domain.mapfirst;

import java.text.Normalizer;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Display formatting only; never paraphrases, joins sources, or changes quantities. */
public final class EvidenceQuoteMatcher {

	public enum Mode { RAW_EXACT, DISPLAY_NORMALIZED, NOT_FOUND }
	private static final Pattern LINK = Pattern.compile("(?<!!)\\[([^\\]\\r\\n]+)\\]\\(");
	private static final Pattern STRONG = Pattern.compile("(\\*\\*)(?=\\S)(.+?)(?<=\\S)\\1");
	private static final Pattern UNDERSCORE_STRONG = Pattern.compile("(?<![\\p{L}\\p{N}_])(__)(?=\\S)(.+?)(?<=\\S)\\1(?![\\p{L}\\p{N}_])");
	private static final Pattern EMPHASIS = Pattern.compile("(?<![\\p{L}\\p{N}*_])([*_])(?=\\S)([^*_\\r\\n]+?)(?<=\\S)\\1(?![\\p{L}\\p{N}*_])");
	private static final Pattern ENTITY = Pattern.compile("&(#(?:[xX][0-9a-fA-F]+|[0-9]+)|[A-Za-z][A-Za-z0-9]*);");
	private static final Map<String, String> NAMED_ENTITIES = namedEntities();
	private EvidenceQuoteMatcher() { }

	public static boolean contains(String source, String quote) {
		return match(source, quote) != Mode.NOT_FOUND;
	}

	public static Mode match(String source, String quote) {
		if (source == null || quote == null || quote.isBlank()) return Mode.NOT_FOUND;
		if (find(source, quote)) return Mode.RAW_EXACT;
		String normalizedQuote = displayText(quote);
		return !normalizedQuote.isBlank() && find(displayText(source), normalizedQuote)
				? Mode.DISPLAY_NORMALIZED : Mode.NOT_FOUND;
	}

	/** A quote must not silently remove the meaning of a Markdown deletion. */
	private static boolean find(String source, String quote) {
		int at = source.indexOf(quote);
		while (at >= 0) {
			boolean completeDeletion = true;
			int open = source.indexOf("~~");
			while (open >= 0) {
				int close = source.indexOf("~~", open + 2);
				if (close < 0) break;
				int end = at + quote.length();
				boolean overlaps = at < close + 2 && end > open;
				if (overlaps && !(at <= open && end >= close + 2)) {
					completeDeletion = false;
					break;
				}
				open = source.indexOf("~~", close + 2);
			}
			if (completeDeletion) return true;
			at = source.indexOf(quote, at + 1);
		}
		return false;
	}

	public static String displayText(String source) {
		String value = Normalizer.normalize(htmlUnescape(source), Normalizer.Form.NFC);
		value = visibleLinks(value);
		value = replace(STRONG, value, 2);
		value = replace(UNDERSCORE_STRONG, value, 2);
		value = replace(EMPHASIS, value, 2);
		StringBuilder compact = new StringBuilder();
		boolean space = false;
		for (int codePoint : value.codePoints().toArray()) {
			if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) space = true;
			else {
				if (space && !compact.isEmpty()) compact.append(' ');
				compact.appendCodePoint(codePoint); space = false;
			}
		}
		return compact.toString();
	}

	/** Only remove a complete inline link wrapper; leave malformed destinations untouched. */
	private static String visibleLinks(String value) {
		Matcher matcher = LINK.matcher(value);
		StringBuilder result = new StringBuilder();
		int copied = 0;
		while (matcher.find()) {
			int end = linkEnd(value, matcher.end());
			if (end < 0) continue;
			result.append(value, copied, matcher.start()).append(matcher.group(1));
			copied = end;
			matcher.region(end, value.length());
		}
		return result.append(value, copied, value.length()).toString();
	}

	private static int linkEnd(String value, int at) {
		while (at < value.length() && (value.charAt(at) == ' ' || value.charAt(at) == '\t')) at++;
		if (at == value.length()) return -1;
		if (value.charAt(at) == '<') {
			int close = value.indexOf('>', at + 1);
			if (close < 0 || value.substring(at + 1, close).matches(".*[<>\\r\\n].*")) return -1;
			at = close + 1;
		}
		else {
			int depth = 0;
			while (at < value.length()) {
				char current = value.charAt(at);
				if (current == '\\' && at + 1 < value.length()) { at += 2; continue; }
				if (current == '(') depth++;
				else if (current == ')') { if (depth == 0) break; depth--; }
				else if (Character.isWhitespace(current)) break;
				at++;
			}
			if (depth != 0) return -1;
		}
		int destinationEnd = at;
		while (at < value.length() && (value.charAt(at) == ' ' || value.charAt(at) == '\t')) at++;
		if (at < value.length() && value.charAt(at) == ')') return at + 1;
		if (at == destinationEnd || at == value.length()) return -1;
		char delimiter = value.charAt(at);
		if (delimiter != '"' && delimiter != '\'' && delimiter != '(') return -1;
		char close = delimiter == '(' ? ')' : delimiter;
		boolean closed = false;
		while (++at < value.length()) {
			char current = value.charAt(at);
			if (current == '\\' && at + 1 < value.length()) { at++; continue; }
			if (current == '\r' || current == '\n' || (delimiter == '(' && current == '(')) return -1;
			if (current == close) { closed = true; at++; break; }
		}
		if (!closed) return -1;
		while (at < value.length() && (value.charAt(at) == ' ' || value.charAt(at) == '\t')) at++;
		return at < value.length() && value.charAt(at) == ')' ? at + 1 : -1;
	}


	/** Decode display entities only; unknown names are retained rather than guessed. */
	private static String htmlUnescape(String text) {
		var matcher = ENTITY.matcher(text);
		StringBuilder result = new StringBuilder();
		while (matcher.find()) {
			String entity = matcher.group(1), decoded = matcher.group();
			try {
				if (entity.startsWith("#")) {
					int point = entity.length() > 2 && (entity.charAt(1) == 'x' || entity.charAt(1) == 'X')
							? Integer.parseInt(entity.substring(2), 16) : Integer.parseInt(entity.substring(1));
					if (Character.isValidCodePoint(point) && !(point >= 0xD800 && point <= 0xDFFF))
						decoded = new String(Character.toChars(point));
				}
				else decoded = NAMED_ENTITIES.getOrDefault(entity, decoded);
			} catch (NumberFormatException invalid) { /* Retain malformed entities. */ }
			matcher.appendReplacement(result, Matcher.quoteReplacement(decoded));
		}
		matcher.appendTail(result);
		return result.toString();
	}

	private static Map<String, String> namedEntities() {
		try (var stream = EvidenceQuoteMatcher.class.getResourceAsStream(
				"/place-enrichment/map-first-completion-v1/display-entities-v1.properties")) {
			if (stream == null) throw new IllegalStateException("missing display entity reference");
			Properties properties = new Properties(); properties.load(stream);
			Map<String, String> result = new HashMap<>();
			properties.forEach((code, name) -> result.put((String) name,
					new String(Character.toChars(Integer.parseInt((String) code)))));
			result.put("apos", "'");
			return Map.copyOf(result);
		} catch (IOException invalid) {
			throw new IllegalStateException("unreadable display entity reference", invalid);
		}
	}

	private static String replace(Pattern pattern, String text, int group) {
		Matcher matcher = pattern.matcher(text);
		StringBuilder result = new StringBuilder();
		while (matcher.find()) matcher.appendReplacement(result, Matcher.quoteReplacement(matcher.group(group)));
		matcher.appendTail(result);
		return result.toString();
	}
}
