package com.pinpop.placeenrichment.domain.research;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** Bounded, source-linked provider observation; not an independent factual attestation. */
public record ResearchFact(Value value, List<Citation> citations) {

	public ResearchFact {
		Objects.requireNonNull(value, "value");
		citations = List.copyOf(Objects.requireNonNull(citations, "citations"));
		require(!citations.isEmpty() && citations.size() <= 3,
				"a research fact requires one to three citations");
		require(citations.stream().noneMatch(Objects::isNull),
				"citations must not contain null");
	}

	public sealed interface Value permits SignatureFeature, RepresentativeMenu, Parking,
			PriceRange, BusinessHours {
	}

	public record SignatureFeature(String label, Predicate predicate) implements Value {

		public SignatureFeature {
			label = text(label, "label");
			Objects.requireNonNull(predicate, "predicate");
		}
	}

	public record RepresentativeMenu(String name) implements Value {

		public RepresentativeMenu {
			name = text(name, "name");
		}
	}

	public record Parking(Availability availability) implements Value {

		public Parking {
			Objects.requireNonNull(availability, "availability");
		}
	}

	public record PriceRange(
			String currency,
			Long minimumKrw,
			Long maximumKrw,
			PriceBasis basis,
			String subject) implements Value {

		public PriceRange {
			require("KRW".equals(currency), "price currency must be KRW");
			Objects.requireNonNull(basis, "basis");
			require(minimumKrw != null || maximumKrw != null,
					"one price bound must be present");
			if (minimumKrw != null) {
				require(minimumKrw >= 0 && minimumKrw <= 100_000_000,
						"minimum price is outside its bound");
			}
			if (maximumKrw != null) {
				require(maximumKrw >= 0 && maximumKrw <= 100_000_000,
						"maximum price is outside its bound");
			}
			require(minimumKrw == null || maximumKrw == null || minimumKrw <= maximumKrw,
					"minimum price exceeds maximum price");
			subject = subject == null ? null : text(subject, "subject");
		}
	}

	public record BusinessHours(
			String timeZone, List<DayHours> days, List<ExceptionHours> exceptions)
			implements Value {

		public BusinessHours {
			require("Asia/Seoul".equals(timeZone), "business-hours timezone must be Asia/Seoul");
			days = List.copyOf(Objects.requireNonNull(days, "days"));
			exceptions = List.copyOf(Objects.requireNonNull(exceptions, "exceptions"));
			require(days.size() == 7, "business hours require seven ordered days");
			for (int index = 0; index < days.size(); index++) {
				require(days.get(index).day().ordinal() == index,
						"business-hour days must be ordered MON through SUN");
			}
			require(exceptions.size() <= 8, "business-hour exception cap exceeded");
			require(exceptions.stream().map(value -> value.kind() + "\u0000" + value.label())
					.distinct().count() == exceptions.size(),
					"business-hour exception keys must be unique");
		}
	}

	public record DayHours(
			Day day, HoursStatus status, List<Interval> openIntervals,
			List<Interval> breakIntervals) {

		public DayHours {
			Objects.requireNonNull(day, "day");
			openIntervals = List.copyOf(Objects.requireNonNull(openIntervals, "openIntervals"));
			breakIntervals = List.copyOf(Objects.requireNonNull(breakIntervals, "breakIntervals"));
			validateHours(status, openIntervals, breakIntervals);
		}
	}

	public record ExceptionHours(
			ExceptionKind kind,
			String label,
			HoursStatus status,
			List<Interval> openIntervals,
			List<Interval> breakIntervals) {

		public ExceptionHours {
			Objects.requireNonNull(kind, "kind");
			label = text(label, "exception label");
			require(status != HoursStatus.NOT_STATED,
					"exceptions cannot be NOT_STATED");
			openIntervals = List.copyOf(Objects.requireNonNull(openIntervals, "openIntervals"));
			breakIntervals = List.copyOf(Objects.requireNonNull(breakIntervals, "breakIntervals"));
			validateHours(status, openIntervals, breakIntervals);
		}
	}

	public record Interval(String start, String end, boolean endsNextDay) {

		public Interval {
			require(time(start, false) && time(end, true), "interval contains an invalid time");
			require(!start.equals(end), "interval endpoints must differ");
			boolean canonicalNextDay = !"24:00".equals(end)
					&& minute(end) < minute(start);
			require(endsNextDay == canonicalNextDay,
					"endsNextDay must match the canonical interval endpoints");
		}
	}

	public record Citation(
			SourceKind sourceKind,
			RetrievalMethod retrievalMethod,
			String sourceUrl,
			String sourceTitle,
			Instant publishedAt,
			Instant observedAt) {

		public Citation {
			Objects.requireNonNull(sourceKind, "sourceKind");
			Objects.requireNonNull(retrievalMethod, "retrievalMethod");
			Objects.requireNonNull(observedAt, "observedAt");
			require(sourceUrl != null && sourceUrl.getBytes(StandardCharsets.UTF_8).length <= 2_048,
					"sourceUrl is outside its bound");
			require(CitationUrlCanonicalizer.canonicalize(sourceUrl).value().equals(sourceUrl),
					"sourceUrl must already be canonical");
			if (sourceTitle != null) {
				require(sourceTitle.getBytes(StandardCharsets.UTF_8).length <= 256,
						"sourceTitle is outside its bound");
				require(sourceTitle.equals(ResearchText.sourceTitle(sourceTitle)),
						"sourceTitle must already be canonical");
			}
			require((sourceKind == SourceKind.GENERAL_WEB_PAGE
					&& (retrievalMethod == RetrievalMethod.TAVILY_SEARCH
							|| retrievalMethod == RetrievalMethod.TAVILY_RESEARCH))
					|| (sourceKind == SourceKind.KAKAO_MAP_PLACE_PAGE
							&& retrievalMethod == RetrievalMethod.TAVILY_EXTRACT
							&& sourceTitle == null),
					"citation kind and retrieval method do not match");
			require(publishedAt == null || retrievalMethod == RetrievalMethod.TAVILY_RESEARCH
					&& !publishedAt.isBefore(Instant.EPOCH) && !publishedAt.isAfter(observedAt)
					&& publishedAt.equals(publishedAt.truncatedTo(java.time.temporal.ChronoUnit.SECONDS)),
					"only Research may carry an explicit publication date");
			require(observedAt.equals(observedAt.truncatedTo(
					java.time.temporal.ChronoUnit.SECONDS)),
					"observedAt must be UTC-second normalized");
			require(observedAt.toString().matches(
					"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z"),
					"observedAt must have the canonical UTC-second representation");
		}
	}

	public enum Predicate {
		SELLS, OFFERS, HAS
	}

	public enum Availability {
		AVAILABLE, UNAVAILABLE
	}

	public enum PriceBasis {
		ITEM, PERSON, UNKNOWN
	}

	public enum HoursStatus {
		OPEN, CLOSED, OPEN_24_HOURS, NOT_STATED
	}

	public enum Day {
		MON, TUE, WED, THU, FRI, SAT, SUN
	}

	public enum ExceptionKind {
		PUBLIC_HOLIDAY, LUNAR_NEW_YEAR, CHUSEOK, NTH_WEEKDAY
	}

	public enum SourceKind {
		GENERAL_WEB_PAGE, KAKAO_MAP_PLACE_PAGE
	}

	public enum RetrievalMethod {
		TAVILY_SEARCH, TAVILY_EXTRACT, TAVILY_RESEARCH
	}

	private static void validateHours(
			HoursStatus status, List<Interval> opens, List<Interval> breaks) {
		Objects.requireNonNull(status, "status");
		require(opens.stream().noneMatch(Objects::isNull)
				&& breaks.stream().noneMatch(Objects::isNull),
				"intervals must not contain null");
		require(opens.size() <= 3 && breaks.size() <= 3, "interval cap exceeded");
		if (status == HoursStatus.OPEN) {
			require(!opens.isEmpty(), "OPEN requires at least one interval");
			require(canonicalIntervals(opens),
					"OPEN intervals must be sorted, disjoint and fully unioned");
			require(canonicalIntervals(breaks),
					"break intervals must be sorted, disjoint and fully unioned");
			require(breaks.stream().allMatch(value -> opens.stream()
					.anyMatch(open -> contains(open, value))),
					"break intervals must be contained in an OPEN interval");
		}
		else {
			require(opens.isEmpty() && breaks.isEmpty(),
					"non-OPEN hours cannot contain intervals");
		}
	}

	private static boolean canonicalIntervals(List<Interval> values) {
		int previousEnd = -1;
		for (Interval value : values) {
			int start = minute(value.start());
			int end = minute(value.end()) + (value.endsNextDay() ? 24 * 60 : 0);
			if (start <= previousEnd) {
				return false;
			}
			previousEnd = end;
		}
		return true;
	}

	private static boolean contains(Interval open, Interval value) {
		int openStart = minute(open.start());
		int openEnd = minute(open.end()) + (open.endsNextDay() ? 24 * 60 : 0);
		int valueStart = minute(value.start());
		int valueEnd = minute(value.end()) + (value.endsNextDay() ? 24 * 60 : 0);
		if (open.endsNextDay() && !value.endsNextDay() && valueStart < openStart) {
			valueStart += 24 * 60;
			valueEnd += 24 * 60;
		}
		return openStart <= valueStart && valueEnd <= openEnd;
	}

	private static int minute(String value) {
		if ("24:00".equals(value)) {
			return 24 * 60;
		}
		return Integer.parseInt(value.substring(0, 2)) * 60
				+ Integer.parseInt(value.substring(3));
	}

	private static boolean time(String value, boolean allowTwentyFour) {
		if (value == null || !value.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"
				+ (allowTwentyFour ? "|24:00" : ""))) {
			return false;
		}
		return true;
	}

	private static String text(String value, String name) {
		require(value != null, name + " must be present");
		String normalized = Normalizer.normalize(value.trim(), Normalizer.Form.NFC);
		require(!normalized.isEmpty()
				&& normalized.getBytes(StandardCharsets.UTF_8).length <= 128
				&& normalized.indexOf('\n') < 0 && normalized.indexOf('\r') < 0
				&& normalized.codePoints().noneMatch(codePoint -> {
					int type = Character.getType(codePoint);
					return type == Character.CONTROL || type == Character.FORMAT;
				}), name + " is outside its bound");
		return normalized;
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new IllegalArgumentException(message);
		}
	}
}
