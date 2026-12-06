package com.pinpop.placeenrichment.domain.persistence;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.Citation;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.Fact;

/** JDK-only RFC 8785 subset for the closed, integer-only PP-173 digest inputs. */
public final class CanonicalJson {

	private CanonicalJson() {
	}

	static void requireDigest(Fact fact) {
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("factType", fact.type().name());
		root.put("factValue", parse(fact.canonicalValueJson()));
		require(Arrays.equals(fact.digest(), digest(write(root))),
				"fact digest must match its RFC 8785 canonical value");
	}

	static void requireDigest(Citation citation) {
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("sourceKind", citation.sourceKind().name());
		root.put("retrievalMethod", citation.retrievalMethod().name());
		root.put("sourceUrl", citation.sourceUrl());
		root.put("sourceTitle", nullable(citation.sourceTitle()));
		root.put("publishedAt", citation.publishedAt() == null ? NullValue.INSTANCE
				: DateTimeFormatter.ISO_INSTANT.format(citation.publishedAt()));
		root.put("observedAt", DateTimeFormatter.ISO_INSTANT.format(citation.observedAt()));
		require(Arrays.equals(citation.digest(), digest(write(root))),
				"citation digest must match its RFC 8785 canonical value");
	}

	public static byte[] factDigest(PlaceEnrichmentPersistenceTypes.FactType type, String value) {
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("factType", type.name());
		root.put("factValue", parse(value));
		return digest(write(root));
	}

	public static byte[] citationDigest(
			PlaceEnrichmentPersistenceTypes.SourceKind sourceKind,
			PlaceEnrichmentPersistenceTypes.RetrievalMethod retrievalMethod,
			String sourceUrl,
			String sourceTitle,
			java.time.Instant observedAt) {
		return citationDigest(sourceKind, retrievalMethod, sourceUrl, sourceTitle, null, observedAt);
	}

	public static byte[] citationDigest(
			PlaceEnrichmentPersistenceTypes.SourceKind sourceKind,
			PlaceEnrichmentPersistenceTypes.RetrievalMethod retrievalMethod,
			String sourceUrl, String sourceTitle, java.time.Instant publishedAt,
			java.time.Instant observedAt) {
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("sourceKind", sourceKind.name());
		root.put("retrievalMethod", retrievalMethod.name());
		root.put("sourceUrl", sourceUrl);
		root.put("sourceTitle", nullable(sourceTitle));
		root.put("publishedAt", publishedAt == null ? NullValue.INSTANCE
				: DateTimeFormatter.ISO_INSTANT.format(publishedAt));
		root.put("observedAt", DateTimeFormatter.ISO_INSTANT.format(observedAt));
		return digest(write(root));
	}

	private static Object nullable(Object value) {
		return value == null ? NullValue.INSTANCE : value;
	}

	private static Object parse(String source) {
		return new Parser(source).parse();
	}

	private static String write(Object value) {
		StringBuilder result = new StringBuilder();
		append(value, result);
		return result.toString();
	}

	private static void append(Object value, StringBuilder target) {
		if (value == NullValue.INSTANCE) {
			target.append("null");
		}
		else if (value instanceof String string) {
			appendString(string, target);
		}
		else if (value instanceof Boolean bool) {
			target.append(bool);
		}
		else if (value instanceof BigInteger integer) {
			target.append(integer);
		}
		else if (value instanceof List<?> list) {
			target.append('[');
			for (int index = 0; index < list.size(); index++) {
				if (index > 0) {
					target.append(',');
				}
				append(list.get(index), target);
			}
			target.append(']');
		}
		else if (value instanceof Map<?, ?> map) {
			target.append('{');
			List<Map.Entry<?, ?>> entries = new ArrayList<>(map.entrySet());
			entries.sort(Comparator.comparing(entry -> (String) entry.getKey()));
			for (int index = 0; index < entries.size(); index++) {
				if (index > 0) {
					target.append(',');
				}
				Map.Entry<?, ?> entry = entries.get(index);
				appendString((String) entry.getKey(), target);
				target.append(':');
				append(entry.getValue(), target);
			}
			target.append('}');
		}
		else {
			throw new IllegalArgumentException("canonical JSON contains an unsupported value");
		}
	}

	private static void appendString(String value, StringBuilder target) {
		target.append('"');
		for (int index = 0; index < value.length(); index++) {
			char current = value.charAt(index);
			switch (current) {
				case '"' -> target.append("\\\"");
				case '\\' -> target.append("\\\\");
				case '\b' -> target.append("\\b");
				case '\t' -> target.append("\\t");
				case '\n' -> target.append("\\n");
				case '\f' -> target.append("\\f");
				case '\r' -> target.append("\\r");
				default -> {
					if (current < 0x20) {
					target.append("\\u%04x".formatted((int) current));
					}
					else if (Character.isHighSurrogate(current)) {
						require(index + 1 < value.length()
								&& Character.isLowSurrogate(value.charAt(index + 1)),
								"canonical JSON contains an unpaired surrogate");
						target.append(current).append(value.charAt(++index));
					}
					else {
						require(!Character.isLowSurrogate(current),
								"canonical JSON contains an unpaired surrogate");
						target.append(current);
					}
				}
			}
		}
		target.append('"');
	}

	private static byte[] digest(String value) {
		try {
			return MessageDigest.getInstance("SHA-256")
					.digest(value.getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new IllegalArgumentException(message);
		}
	}

	private enum NullValue {
		INSTANCE
	}

	private static final class Parser {

		private final String source;

		private int index;

		private Parser(String source) {
			this.source = source;
		}

		private Object parse() {
			skipWhitespace();
			Object value = value();
			skipWhitespace();
			require(this.index == this.source.length(), "canonical JSON must contain one value");
			return value;
		}

		private Object value() {
			require(this.index < this.source.length(), "canonical JSON is incomplete");
			char current = this.source.charAt(this.index);
			return switch (current) {
				case '{' -> object();
				case '[' -> array();
				case '"' -> string();
				case 't' -> literal("true", Boolean.TRUE);
				case 'f' -> literal("false", Boolean.FALSE);
				case 'n' -> literal("null", NullValue.INSTANCE);
				default -> number();
			};
		}

		private Map<String, Object> object() {
			this.index++;
			skipWhitespace();
			Map<String, Object> result = new LinkedHashMap<>();
			if (consume('}')) {
				return result;
			}
			while (true) {
				require(peek('"'), "canonical JSON object key must be a string");
				String key = string();
				require(!result.containsKey(key), "canonical JSON object key must be unique");
				skipWhitespace();
				require(consume(':'), "canonical JSON object key requires a value");
				skipWhitespace();
				result.put(key, value());
				skipWhitespace();
				if (consume('}')) {
					return result;
				}
				require(consume(','), "canonical JSON object must use comma separators");
				skipWhitespace();
			}
		}

		private List<Object> array() {
			this.index++;
			skipWhitespace();
			List<Object> result = new ArrayList<>();
			if (consume(']')) {
				return result;
			}
			while (true) {
				result.add(value());
				skipWhitespace();
				if (consume(']')) {
					return result;
				}
				require(consume(','), "canonical JSON array must use comma separators");
				skipWhitespace();
			}
		}

		private String string() {
			require(consume('"'), "canonical JSON string must begin with a quote");
			StringBuilder result = new StringBuilder();
			while (this.index < this.source.length()) {
				char current = this.source.charAt(this.index++);
				if (current == '"') {
					return result.toString();
				}
				if (current == '\\') {
					result.append(escape());
				}
				else {
					require(current >= 0x20, "canonical JSON string contains a control character");
					result.append(current);
				}
			}
			throw new IllegalArgumentException("canonical JSON string is unterminated");
		}

		private char escape() {
			require(this.index < this.source.length(), "canonical JSON escape is incomplete");
			return switch (this.source.charAt(this.index++)) {
				case '"' -> '"';
				case '\\' -> '\\';
				case '/' -> '/';
				case 'b' -> '\b';
				case 'f' -> '\f';
				case 'n' -> '\n';
				case 'r' -> '\r';
				case 't' -> '\t';
				case 'u' -> unicode();
				default -> throw new IllegalArgumentException("canonical JSON escape is invalid");
			};
		}

		private char unicode() {
			require(this.index + 4 <= this.source.length(),
					"canonical JSON unicode escape is incomplete");
			int value = 0;
			for (int offset = 0; offset < 4; offset++) {
				int digit = Character.digit(this.source.charAt(this.index++), 16);
				require(digit >= 0, "canonical JSON unicode escape is invalid");
				value = value * 16 + digit;
			}
			return (char) value;
		}

		private Object number() {
			int start = this.index;
			if (consume('-')) {
				require(this.index < this.source.length(), "canonical JSON number is incomplete");
			}
			if (consume('0')) {
				require(this.index == this.source.length()
						|| !Character.isDigit(this.source.charAt(this.index)),
						"canonical JSON number has a leading zero");
			}
			else {
				require(this.index < this.source.length()
						&& this.source.charAt(this.index) >= '1'
						&& this.source.charAt(this.index) <= '9',
						"canonical JSON number is invalid");
				while (this.index < this.source.length()
						&& Character.isDigit(this.source.charAt(this.index))) {
					this.index++;
				}
			}
			require(this.index == this.source.length()
					|| ",]} \t\r\n".indexOf(this.source.charAt(this.index)) >= 0,
					"canonical JSON floating-point values are not allowed");
			return new BigInteger(this.source.substring(start, this.index));
		}

		private Object literal(String expected, Object value) {
			require(this.source.startsWith(expected, this.index), "canonical JSON literal is invalid");
			this.index += expected.length();
			return value;
		}

		private void skipWhitespace() {
			while (this.index < this.source.length()) {
				char current = this.source.charAt(this.index);
				if (current != ' ' && current != '\t' && current != '\r' && current != '\n') {
					return;
				}
				this.index++;
			}
		}

		private boolean consume(char expected) {
			if (!peek(expected)) {
				return false;
			}
			this.index++;
			return true;
		}

		private boolean peek(char expected) {
			return this.index < this.source.length()
					&& this.source.charAt(this.index) == expected;
		}
	}
}
