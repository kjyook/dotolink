package com.pinpop.placeenrichment.domain.persistence;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Exact R15 validation for a persisted BUSINESS_HOURS canonical value. */
public final class BusinessHoursValueValidator {

	private static final List<String> DAYS = List.of(
			"MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN");

	private static final Set<String> DAY_FIELDS = Set.of(
			"day", "status", "openIntervals", "breakIntervals");

	private static final Set<String> EXCEPTION_FIELDS = Set.of(
			"kind", "label", "status", "openIntervals", "breakIntervals");

	private static final Set<String> INTERVAL_FIELDS = Set.of(
			"start", "end", "endsNextDay");

	private static final Pattern TIME = Pattern.compile("(?:[01][0-9]|2[0-3]):[0-5][0-9]");

	private static final String ORDINAL = "첫째|둘째|셋째|넷째|다섯째|마지막";

	private static final Pattern LABEL = Pattern.compile(
			"^(공휴일|설날|추석|매월 (?:" + ORDINAL + ") [월화수목금토일]요일)"
					+ "(?: (.+))?$");

	private static final Pattern ISO_SUFFIX = Pattern.compile(
			"([0-9]{4}-[0-9]{2}-[0-9]{2})(?:~([0-9]{4}-[0-9]{2}-[0-9]{2}))?");

	private static final Pattern KOREAN_SUFFIX = Pattern.compile(
			"([1-9]|1[0-2])월 ([1-9]|[12][0-9]|3[01])일"
					+ "(?:~([1-9]|1[0-2])월 ([1-9]|[12][0-9]|3[01])일)?");

	private BusinessHoursValueValidator() {
	}

	/** The provider boundary uses the same shape rules before retaining a hours candidate. */
	public static void requireValid(String value) {
		validate(value);
	}

	static BusinessHoursShape validate(String value) {
		Map<String, Object> root = object(parse(value), "root");
		require(root.keySet().equals(Set.of("timeZone", "days", "exceptions")),
				"business-hours value must contain the exact root fields");
		require(text(root, "timeZone").equals("Asia/Seoul"),
				"business-hours timeZone must be Asia/Seoul");

		List<Object> days = array(root.get("days"), "days");
		require(days.size() == DAYS.size(),
				"business-hours days must contain MON through SUN");
		boolean survivor = false;
		for (int index = 0; index < DAYS.size(); index++) {
			Map<String, Object> day = object(days.get(index), "day");
			require(day.keySet().equals(DAY_FIELDS),
					"business-hours day has an invalid shape");
			require(text(day, "day").equals(DAYS.get(index)),
					"business-hours days must use canonical order");
			String status = text(day, "status");
			validateSchedule(status, day.get("openIntervals"), day.get("breakIntervals"), true);
			survivor |= !status.equals("NOT_STATED");
		}

		List<Object> exceptions = array(root.get("exceptions"), "exceptions");
		require(exceptions.size() <= 8,
				"business-hours exceptions exceed their cap");
		Set<String> exceptionKeys = new HashSet<>();
		for (int index = 0; index < exceptions.size(); index++) {
			Map<String, Object> exception = object(exceptions.get(index), "exception");
			require(exception.keySet().equals(EXCEPTION_FIELDS),
					"business-hours exception has an invalid shape");
			String kind = text(exception, "kind");
			String label = text(exception, "label");
			validateLabel(kind, label);
			require(exceptionKeys.add(kind + "\u0000" + label),
					"business-hours exception keys must be unique");
			validateSchedule(text(exception, "status"), exception.get("openIntervals"),
					exception.get("breakIntervals"), false);
			survivor = true;
		}
		return new BusinessHoursShape(survivor);
	}

	private static Object parse(String value) {
		return new JsonValueParser(value).parse();
	}

	private static void validateSchedule(
			String status, Object openNode, Object breakNode, boolean allowNotStated) {
		Set<String> statuses = allowNotStated
				? Set.of("OPEN", "CLOSED", "OPEN_24_HOURS", "NOT_STATED")
				: Set.of("OPEN", "CLOSED", "OPEN_24_HOURS");
		require(statuses.contains(status), "business-hours status is invalid");
		List<Interval> opens = intervals(openNode, "open");
		List<Interval> breaks = intervals(breakNode, "break");
		if (!status.equals("OPEN")) {
			require(opens.isEmpty() && breaks.isEmpty(),
					"non-OPEN business-hours status must have empty intervals");
			return;
		}
		require(!opens.isEmpty(), "OPEN business-hours status requires an open interval");
		validateCanonicalOrder(opens, "open");
		validateCanonicalOrder(breaks, "break");
		for (Interval candidate : breaks) {
			require(opens.stream().anyMatch(open -> open.contains(candidate)),
					"business-hours break must be contained by its open union");
		}
	}

	private static List<Interval> intervals(Object node, String name) {
		List<Object> values = array(node, name + " intervals");
		require(values.size() <= 3,
				"business-hours " + name + " intervals exceed their cap");
		List<Interval> intervals = new ArrayList<>();
		for (Object value : values) {
			Map<String, Object> interval = object(value, "interval");
			require(interval.keySet().equals(INTERVAL_FIELDS),
					"business-hours interval has an invalid shape");
			String start = text(interval, "start");
			String end = text(interval, "end");
			Object endsNextDay = interval.get("endsNextDay");
			require(TIME.matcher(start).matches()
					&& (TIME.matcher(end).matches() || end.equals("24:00"))
					&& endsNextDay instanceof Boolean,
					"business-hours interval fields are invalid");
			int startMinute = minute(start);
			int endMinute = end.equals("24:00") ? 1_440 : minute(end);
			require(startMinute != endMinute, "business-hours interval endpoints must differ");
			boolean expectedNextDay = endMinute < startMinute;
			require(((Boolean) endsNextDay) == expectedNextDay,
					"business-hours endsNextDay does not match its endpoints");
			intervals.add(new Interval(startMinute,
					expectedNextDay ? endMinute + 1_440 : endMinute));
		}
		return List.copyOf(intervals);
	}

	private static void validateCanonicalOrder(List<Interval> intervals, String name) {
		for (int index = 1; index < intervals.size(); index++) {
			Interval previous = intervals.get(index - 1);
			Interval current = intervals.get(index);
			require(previous.start() < current.start() && previous.end() < current.start(),
					"business-hours " + name + " intervals must be sorted, disjoint and merged");
		}
	}

	private static void validateLabel(String kind, String label) {
		require(label.equals(label.trim()) && label.equals(Normalizer.normalize(label, Normalizer.Form.NFC))
				&& label.getBytes(StandardCharsets.UTF_8).length >= 1
				&& label.getBytes(StandardCharsets.UTF_8).length <= 128
				&& label.codePoints().noneMatch(BusinessHoursValueValidator::isControlOrFormat),
				"business-hours exception label is not canonical");
		Matcher matcher = LABEL.matcher(label);
		require(matcher.matches(), "business-hours exception label is invalid");
		String base = matcher.group(1);
		require((kind.equals("PUBLIC_HOLIDAY") && base.equals("공휴일"))
				|| (kind.equals("LUNAR_NEW_YEAR") && base.equals("설날"))
				|| (kind.equals("CHUSEOK") && base.equals("추석"))
				|| (kind.equals("NTH_WEEKDAY") && base.startsWith("매월 ")),
				"business-hours exception kind and label do not match");
		String suffix = matcher.group(2);
		if (suffix != null) {
			validateDateSuffix(suffix);
		}
	}

	private static void validateDateSuffix(String suffix) {
		Matcher iso = ISO_SUFFIX.matcher(suffix);
		if (iso.matches()) {
			LocalDate start = isoDate(iso.group(1));
			LocalDate end = iso.group(2) == null ? start : isoDate(iso.group(2));
			require(!start.isAfter(end), "business-hours exception date range is reversed");
			return;
		}
		Matcher korean = KOREAN_SUFFIX.matcher(suffix);
		require(korean.matches(), "business-hours exception date suffix is invalid");
		int start = koreanDate(korean.group(1), korean.group(2));
		int end = korean.group(3) == null
				? start : koreanDate(korean.group(3), korean.group(4));
		require(start <= end, "business-hours exception date range is reversed");
	}

	private static LocalDate isoDate(String value) {
		try {
			return LocalDate.parse(value, DateTimeFormatter.ISO_LOCAL_DATE);
		}
		catch (DateTimeParseException exception) {
			throw invalid("business-hours exception date is invalid", exception);
		}
	}

	private static int koreanDate(String monthValue, String dayValue) {
		int month = Integer.parseInt(monthValue);
		int day = Integer.parseInt(dayValue);
		try {
			YearMonth.of(2000, month).atDay(day);
		}
		catch (DateTimeException exception) {
			throw invalid("business-hours exception date is invalid", exception);
		}
		return month * 32 + day;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> object(Object value, String name) {
		require(value instanceof Map<?, ?>, "business-hours " + name + " must be an object");
		return (Map<String, Object>) value;
	}

	@SuppressWarnings("unchecked")
	private static List<Object> array(Object value, String name) {
		require(value instanceof List<?>, "business-hours " + name + " must be an array");
		return (List<Object>) value;
	}

	private static String text(Map<String, Object> node, String field) {
		Object value = node.get(field);
		require(value instanceof String,
				"business-hours " + field + " must be a string");
		return (String) value;
	}

	private static int minute(String value) {
		return Integer.parseInt(value.substring(0, 2)) * 60
				+ Integer.parseInt(value.substring(3));
	}

	private static boolean isControlOrFormat(int codePoint) {
		int type = Character.getType(codePoint);
		return type == Character.CONTROL || type == Character.FORMAT
				|| codePoint == 0x2028 || codePoint == 0x2029;
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw invalid(message, null);
		}
	}

	private static IllegalArgumentException invalid(String message, Exception cause) {
		return cause == null ? new IllegalArgumentException(message)
				: new IllegalArgumentException(message, cause);
	}

	record BusinessHoursShape(boolean hasSurvivor) {
	}

	private record Interval(int start, int end) {

		boolean contains(Interval candidate) {
			if (this.start <= candidate.start && candidate.end <= this.end) {
				return true;
			}
			return this.end > 1_440 && candidate.end <= this.end - 1_440
					&& this.start <= candidate.start + 1_440;
		}
	}

	private static final class JsonValueParser {

		private final String source;

		private int index;

		private JsonValueParser(String source) {
			this.source = source;
		}

		private Object parse() {
			skipWhitespace();
			Object value = value();
			skipWhitespace();
			require(this.index == this.source.length(),
					"business-hours value must contain one JSON value");
			return value;
		}

		private Object value() {
			require(this.index < this.source.length(),
					"business-hours value must be valid JSON");
			return switch (this.source.charAt(this.index)) {
				case '{' -> object();
				case '[' -> array();
				case '"' -> string();
				case 't' -> literal("true", Boolean.TRUE);
				case 'f' -> literal("false", Boolean.FALSE);
				default -> throw invalid("business-hours value must use its closed JSON types", null);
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
				require(peek('"'), "business-hours object key must be a string");
				String key = string();
				require(!result.containsKey(key), "business-hours object key must be unique");
				skipWhitespace();
				require(consume(':'), "business-hours object key requires a value");
				skipWhitespace();
				result.put(key, value());
				skipWhitespace();
				if (consume('}')) {
					return result;
				}
				require(consume(','), "business-hours object must use comma separators");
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
				require(consume(','), "business-hours array must use comma separators");
				skipWhitespace();
			}
		}

		private String string() {
			require(consume('"'), "business-hours string must begin with a quote");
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
					require(current >= 0x20, "business-hours string contains a control character");
					result.append(current);
				}
			}
			throw invalid("business-hours string is unterminated", null);
		}

		private char escape() {
			require(this.index < this.source.length(), "business-hours escape is incomplete");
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
				default -> throw invalid("business-hours escape is invalid", null);
			};
		}

		private char unicode() {
			require(this.index + 4 <= this.source.length(),
					"business-hours unicode escape is incomplete");
			int value = 0;
			for (int offset = 0; offset < 4; offset++) {
				int digit = Character.digit(this.source.charAt(this.index++), 16);
				require(digit >= 0, "business-hours unicode escape is invalid");
				value = value * 16 + digit;
			}
			return (char) value;
		}

		private Object literal(String expected, Object value) {
			require(this.source.startsWith(expected, this.index),
					"business-hours literal is invalid");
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
