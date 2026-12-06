package com.pinpop.placeenrichment.domain.research;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.pinpop.placeenrichment.domain.research.ResearchFact.BusinessHours;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Citation;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Day;
import com.pinpop.placeenrichment.domain.research.ResearchFact.DayHours;
import com.pinpop.placeenrichment.domain.research.ResearchFact.ExceptionHours;
import com.pinpop.placeenrichment.domain.research.ResearchFact.ExceptionKind;
import com.pinpop.placeenrichment.domain.research.ResearchFact.HoursStatus;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Interval;

/** Bounded natural-Korean, candidate-origin-preserving seven-day Kakao hours parser. */
public final class BusinessHoursParser {

	private static final Set<String> HOURS_LABELS = Set.of(
			"영업시간", "영업 시간", "상세 영업시간", "영업정보", "운영시간");

	private static final Pattern DATED_DAY_LABEL = Pattern.compile(
			"^([월화수목금토일])(?:요일)?\\s*\\(\\s*([0-9]{1,2})[./]([0-9]{1,2})\\s*\\)\\s*(.*)$");

	private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+)$");

	private static final Pattern TABLE = Pattern.compile("^\\|\\s*([^|]+?)\\s*\\|\\s*([^|]*?)\\s*\\|$");

	private static final Pattern KEY_VALUE = Pattern.compile(
			"^(?: {0,3}[-*+] )?([^:：]+?)\\s*[:：]\\s*(.*)$");

	private static final Pattern TIME = Pattern.compile(
			"(?<![0-9])([0-9]{1,2}):([0-9]{2})\\s*[-~–—]\\s*"
					+ "([0-9]{1,2}):([0-9]{2})(?![0-9])");

	private static final Pattern DAY_PREFIX = Pattern.compile(
			"^(?:매주\\s*)?((?:[월화수목금토일](?:요일)?\\s*[-~–—]\\s*"
					+ "[월화수목금토일](?:요일)?)|(?:"
					+ "[월화수목금토일](?:요일)?(?:\\s*[,\u00b7/]\\s*"
					+ "[월화수목금토일](?:요일)?)*"
					+ ")|평일|주중|주말|매일)"
					+ "\\s*(?::|：)?\\s*(.*)$");

	private static final Pattern NATURAL_DAY_SENTENCE = Pattern.compile(
			"^(?:매주\\s*)?((?:[월화수목금토일](?:요일)?(?:\\s*[-~–—]\\s*"
					+ "[월화수목금토일](?:요일)?)?)|평일|주중|주말|매일)"
					+ "(?:에는|에|은|는)?\\s+(.+?)[.!。]?$");

	private static final Pattern NTH_EXCEPTION = Pattern.compile(
			"^매월\\s+((?:첫째|둘째|셋째|넷째|다섯째|마지막)(?:\\s*[,\u00b7]\\s*"
					+ "(?:첫째|둘째|셋째|넷째|다섯째|마지막))*)\\s+"
					+ "([월화수목금토일])(?:요일)?\\s+(.+)$");

	private static final String ISO_DATE = "[0-9]{4}-[0-9]{2}-[0-9]{2}";

	private static final String MONTH_DAY = "[0-9]{1,2}월 [0-9]{1,2}일";

	private static final Pattern DATE_SUFFIX = Pattern.compile(
			"^(" + ISO_DATE + "|" + MONTH_DAY + ")"
					+ "(?:\\s*[-~–—]\\s*(" + ISO_DATE + "|" + MONTH_DAY + "))?$");

	private static final Pattern MONTH_DAY_VALUE = Pattern.compile(
			"^([0-9]{1,2})월 ([0-9]{1,2})일$");

	private BusinessHoursParser() {
	}

	public static ParseResult parse(String rawMarkdown, Citation citation) {
		Objects.requireNonNull(citation, "citation");
		KakaoPlacePageText.Selection selected = KakaoPlacePageText.select(rawMarkdown);
		ResearchText.LogicalDocument document = ResearchText.logicalDocument(selected.hoursText());
		Block block = block(document.lines());
		if (block == null) {
			return new ParseResult(Status.NOT_FOUND, null, Failure.NONE, false);
		}
		EnumMap<Day, Track> tracks = new EnumMap<>(Day.class);
		Map<String, ExceptionTrack> exceptions = new LinkedHashMap<>();
		boolean malformed = block.rejectedLine() || selected.truncated();
		boolean recognized = false;
		List<Day> previousDays = List.of();
		List<Day> pendingDays = List.of();
		for (BlockLine blockLine : block.lines()) {
			List<Day> immediatelyPreviousDays = previousDays;
			previousDays = List.of();
			List<Day> immediatelyPendingDays = pendingDays;
			pendingDays = List.of();
			if (!blockLine.eligible()) {
				malformed |= !immediatelyPendingDays.isEmpty();
				continue;
			}
			String line = blockLine.value();
			String candidate = naturalSchedule(providerDayLabel(stripBullet(line)));
			if (candidate.isEmpty()) {
				continue;
			}
			List<ExceptionParse> exception = parseExceptions(candidate);
			if (!exception.isEmpty()) {
				recognized = true;
				malformed |= !immediatelyPendingDays.isEmpty();
				for (ExceptionParse value : exception) {
					malformed |= !applyException(exceptions, value);
				}
				continue;
			}
			boolean breakLine = startsToken(candidate, "브레이크타임")
					|| startsToken(candidate, "브레이크 타임");
			String schedule = breakLine
					? candidate.replaceFirst("^브레이크\\s?타임\\s*(?::|：)?\\s*", "")
					: candidate;
			if (!immediatelyPendingDays.isEmpty() && !breakLine) {
				ParsedValue following = parseValue(schedule, false);
				if (following != null) {
					for (Day day : immediatelyPendingDays) {
						tracks.computeIfAbsent(day, ignored -> new Track()).add(following);
					}
					recognized = true;
					continue;
				}
				malformed = true;
			}
			else if (!immediatelyPendingDays.isEmpty()) {
				malformed = true;
			}
			Matcher dayMatcher = DAY_PREFIX.matcher(schedule);
			List<Day> days;
			String value;
			if (dayMatcher.matches()) {
				days = days(dayMatcher.group(1));
				value = dayMatcher.group(2).trim();
				previousDays = days;
			}
			else if (breakLine && !immediatelyPreviousDays.isEmpty()) {
				days = immediatelyPreviousDays;
				value = schedule;
			}
			else if (block.openerValue() != null && line.equals(block.openerValue())) {
				days = List.of(Day.values());
				value = line;
			}
			else {
				malformed |= looksLikeSchedule(candidate);
				continue;
			}
			recognized = true;
			if (value.isEmpty()) {
				pendingDays = days;
				continue;
			}
			ParsedValue parsed = parseValue(value, breakLine);
			if (parsed == null) {
				malformed = true;
				continue;
			}
			for (Day day : days) {
				Track track = tracks.computeIfAbsent(day, ignored -> new Track());
				track.add(parsed);
			}
		}
		malformed |= !pendingDays.isEmpty();
		if (!recognized) {
			return new ParseResult(Status.NOT_FOUND, null, Failure.NONE, false);
		}

		boolean conflict = false;
		boolean survivor = false;
		List<DayHours> dayValues = new ArrayList<>();
		for (Day day : Day.values()) {
			Track track = tracks.get(day);
			Resolved resolved;
			try {
				resolved = track == null ? Resolved.notStated() : track.resolve();
			}
			catch (UnsupportedShapeException exception) {
				resolved = Resolved.notStated();
				malformed = true;
			}
			malformed |= resolved.malformed();
			conflict |= resolved.conflict();
			if (resolved.conflict()) {
				resolved = Resolved.notStated();
			}
			survivor |= resolved.status() != HoursStatus.NOT_STATED;
			dayValues.add(new DayHours(day, resolved.status(), resolved.opens(), resolved.breaks()));
		}

		List<ExceptionHours> exceptionValues = new ArrayList<>();
		for (ExceptionTrack track : exceptions.values()) {
			Resolved resolved;
			try {
				resolved = track.track().resolve();
			}
			catch (UnsupportedShapeException exception) {
				malformed = true;
				continue;
			}
			malformed |= resolved.malformed();
			conflict |= resolved.conflict();
			if (resolved.conflict()) {
				continue;
			}
			survivor = true;
			exceptionValues.add(new ExceptionHours(track.kind(), track.label(), resolved.status(),
					resolved.opens(), resolved.breaks()));
		}
		if (exceptionValues.size() > 8) {
			exceptionValues = new ArrayList<>(exceptionValues.subList(0, 8));
			malformed = true;
		}
		if (!survivor) {
			if (conflict) {
				return new ParseResult(Status.CONFLICTED, null, Failure.NONE, malformed);
			}
			return new ParseResult(Status.NOT_FOUND, null, Failure.NONE, false);
		}
		BusinessHours value = new BusinessHours("Asia/Seoul", dayValues, exceptionValues);
		ResearchFact fact = new ResearchFact(value, List.of(citation));
		return new ParseResult(conflict ? Status.CONFLICTED : Status.AVAILABLE,
				fact, Failure.NONE, malformed);
	}

	public record ParseResult(
			Status status, ResearchFact fact, Failure failure, boolean validSubsetOnly) {
	}

	public enum Status {
		AVAILABLE, NOT_FOUND, CONFLICTED, FAILED
	}

	public enum Failure {
		NONE, PROVIDER_RESPONSE_INVALID, UNSUPPORTED_HOURS_SHAPE
	}

	private static Block block(List<ResearchText.LogicalLine> lines) {
		for (int index = 0; index < lines.size(); index++) {
			ResearchText.LogicalLine logicalLine = lines.get(index);
			if (!logicalLine.eligible()) {
				continue;
			}
			String value = logicalLine.value();
			Matcher heading = HEADING.matcher(value);
			if (heading.matches() && HOURS_LABELS.contains(heading.group(2).trim())) {
				int level = heading.group(1).length();
				List<BlockLine> block = new ArrayList<>();
				boolean rejected = false;
				int scanned = 0;
				for (int cursor = index + 1; cursor < lines.size() && scanned < 64; cursor++) {
					ResearchText.LogicalLine nextLine = lines.get(cursor);
					scanned++;
					if (nextLine.blank()) {
						continue;
					}
					if (nextLine.oversize()) {
						rejected |= looksLikeSchedule(nextLine.value());
						block.add(BlockLine.ineligible());
						continue;
					}
					Matcher next = HEADING.matcher(nextLine.value());
					if (next.matches() && next.group(1).length() <= level) {
						break;
					}
					block.add(BlockLine.eligible(nextLine.value()));
				}
				return new Block(List.copyOf(block), null, rejected);
			}
			LabeledValue opener = opener(value);
			if (opener != null) {
				List<BlockLine> block = new ArrayList<>();
				boolean rejected = false;
				int scanned = 0;
				if (!opener.value().isEmpty()) {
					block.add(BlockLine.eligible(opener.value()));
					scanned++;
				}
				for (int cursor = index + 1; cursor < lines.size() && scanned < 64; cursor++) {
					ResearchText.LogicalLine nextLine = lines.get(cursor);
					scanned++;
					if (nextLine.blank()) {
						continue;
					}
					String next = nextLine.value();
					if (nextLine.oversize()) {
						if (looksLikeSchedule(next)) {
							rejected = true;
							block.add(BlockLine.ineligible());
							continue;
						}
						break;
					}
					if (!looksLikeSchedule(next)) {
						break;
					}
					block.add(BlockLine.eligible(next));
				}
				return new Block(List.copyOf(block), opener.value().isEmpty() ? null : opener.value(),
						rejected);
			}
		}
		List<BlockLine> implicit = new ArrayList<>();
		boolean rejected = false;
		int scanned = 0;
		for (ResearchText.LogicalLine line : lines) {
			if (line.blank()) {
				continue;
			}
			if (scanned++ == 64) {
				break;
			}
			String candidate = naturalSchedule(stripBullet(line.value()));
			boolean explicitlyScoped = DAY_PREFIX.matcher(candidate).matches()
					|| candidate.startsWith("공휴일") || candidate.startsWith("설날")
					|| candidate.startsWith("추석") || candidate.startsWith("매월");
			if (implicit.isEmpty() && !explicitlyScoped) {
				continue;
			}
			if (!implicit.isEmpty() && !looksLikeSchedule(candidate)) {
				break;
			}
			if (line.oversize()) {
				rejected = true;
				implicit.add(BlockLine.ineligible());
			}
			else {
				implicit.add(BlockLine.eligible(line.value()));
			}
		}
		return implicit.isEmpty() ? null : new Block(List.copyOf(implicit), null, rejected);
	}

	private static LabeledValue opener(String line) {
		Matcher table = TABLE.matcher(line);
		if (table.matches() && HOURS_LABELS.contains(table.group(1).trim())) {
			return new LabeledValue(table.group(2).trim());
		}
		Matcher keyValue = KEY_VALUE.matcher(line);
		if (keyValue.matches() && HOURS_LABELS.contains(keyValue.group(1).trim())) {
			return new LabeledValue(keyValue.group(2).trim());
		}
		return null;
	}

	private static ParsedValue parseValue(String input, boolean breakValue) {
		String value = input.trim();
		if (!breakValue && Set.of("휴무", "정기휴무").contains(value)) {
			return new ParsedValue(Kind.CLOSED, List.of());
		}
		if (!breakValue && "24시간".equals(value)) {
			return new ParsedValue(Kind.LITERAL_24, List.of());
		}
		List<Interval> intervals = intervals(value);
		if (intervals.isEmpty()) {
			return null;
		}
		return new ParsedValue(breakValue ? Kind.BREAK : Kind.OPEN, intervals);
	}

	private static String providerDayLabel(String line) {
		Matcher matcher = DATED_DAY_LABEL.matcher(line);
		if (!matcher.matches()) {
			return line;
		}
		try {
			// The date decorates a weekday tab in the provider's observed weekly schedule.
			// Only use this within an already selected hours block, never as a date/event fact.
			LocalDate.of(2000, Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3)));
			return matcher.group(1) + " " + matcher.group(4);
		}
		catch (DateTimeException exception) {
			return line;
		}
	}

	private static List<Interval> intervals(String value) {
		List<Interval> intervals = new ArrayList<>();
		Matcher matcher = TIME.matcher(value);
		int end = 0;
		while (matcher.find()) {
			String between = value.substring(end, matcher.start()).trim();
			if (!between.isEmpty() && !between.matches("[,;]")) {
				return List.of();
			}
			int startHour = Integer.parseInt(matcher.group(1));
			int startMinute = Integer.parseInt(matcher.group(2));
			int endHour = Integer.parseInt(matcher.group(3));
			int endMinute = Integer.parseInt(matcher.group(4));
			if (startHour > 23 || startMinute > 59 || endHour > 24 || endMinute > 59
					|| endHour == 24 && endMinute != 0) {
				return List.of();
			}
			String start = "%02d:%02d".formatted(startHour, startMinute);
			String finish = "%02d:%02d".formatted(endHour, endMinute);
			if (start.equals(finish)) {
				return List.of();
			}
			boolean nextDay = endHour < startHour || endHour == startHour && endMinute < startMinute;
			intervals.add(new Interval(start, finish, nextDay));
			end = matcher.end();
		}
		return !intervals.isEmpty() && value.substring(end).trim().isEmpty()
				? List.copyOf(intervals) : List.of();
	}

	private static List<Day> days(String expression) {
		String value = expression.replaceFirst("^매주\\s*", "").replace("요일", "").trim();
		return switch (value) {
			case "평일", "주중" -> List.of(Day.MON, Day.TUE, Day.WED, Day.THU, Day.FRI);
			case "주말" -> List.of(Day.SAT, Day.SUN);
			case "매일" -> List.of(Day.values());
			default -> parseDays(value);
		};
	}

	private static List<Day> parseDays(String value) {
		if (value.matches("[월화수목금토일]\\s*[-~–—]\\s*[월화수목금토일]")) {
			Day start = day(value.substring(0, 1));
			Day end = day(value.substring(value.length() - 1));
			List<Day> output = new ArrayList<>();
			for (int offset = 0; offset < 7; offset++) {
				Day current = Day.values()[(start.ordinal() + offset) % 7];
				output.add(current);
				if (current == end) {
					return List.copyOf(output);
				}
			}
		}
		LinkedHashSet<Day> output = new LinkedHashSet<>();
		for (String token : value.split("\\s*[,\u00b7/]\\s*")) {
			output.add(day(token));
		}
		return List.copyOf(output);
	}

	private static Day day(String value) {
		return switch (value) {
			case "월" -> Day.MON;
			case "화" -> Day.TUE;
			case "수" -> Day.WED;
			case "목" -> Day.THU;
			case "금" -> Day.FRI;
			case "토" -> Day.SAT;
			case "일" -> Day.SUN;
			default -> throw new IllegalArgumentException("invalid day token");
		};
	}

	private static List<ExceptionParse> parseExceptions(String line) {
		Matcher nth = NTH_EXCEPTION.matcher(line);
		if (nth.matches()) {
			LabeledSchedule schedule = labeledSchedule(nth.group(3));
			if (schedule == null) {
				return List.of(new ExceptionParse(
						ExceptionKind.NTH_WEEKDAY, "매월 " + nth.group(1), null));
			}
			List<ExceptionParse> result = new ArrayList<>();
			for (String ordinal : nth.group(1).split("\\s*[,\u00b7]\\s*")) {
				String label = "매월 " + ordinal + " " + nth.group(2) + "요일"
						+ (schedule.extraLabel() == null ? "" : " " + schedule.extraLabel());
				result.add(new ExceptionParse(
						ExceptionKind.NTH_WEEKDAY, label, schedule.value()));
			}
			return List.copyOf(result);
		}
		ExceptionKind kind;
		String token;
		if (startsToken(line, "공휴일")) {
			kind = ExceptionKind.PUBLIC_HOLIDAY;
			token = "공휴일";
		}
		else if (startsToken(line, "설날")) {
			kind = ExceptionKind.LUNAR_NEW_YEAR;
			token = "설날";
		}
		else if (startsToken(line, "추석")) {
			kind = ExceptionKind.CHUSEOK;
			token = "추석";
		}
		else {
			return List.of();
		}
		String remainder = line.substring(token.length())
				.replaceFirst("^\\s*(?::|：)?\\s*", "");
		LabeledSchedule schedule = labeledSchedule(remainder);
		if (schedule == null) {
			return List.of(new ExceptionParse(kind, token, null));
		}
		String label = token + (schedule.extraLabel() == null
				? "" : " " + schedule.extraLabel());
		return List.of(new ExceptionParse(kind, label, schedule.value()));
	}

	private static boolean startsToken(String line, String token) {
		if (!line.startsWith(token)) {
			return false;
		}
		return line.length() == token.length()
				|| line.charAt(token.length()) == ' '
				|| line.charAt(token.length()) == ':'
				|| line.charAt(token.length()) == '：';
	}

	private static LabeledSchedule labeledSchedule(String remainder) {
		ParsedValue direct = parseValue(remainder, false);
		if (direct != null) {
			return new LabeledSchedule(null, direct);
		}
		for (int index = 0; index < remainder.length(); index++) {
			if (!Character.isWhitespace(remainder.charAt(index))) {
				continue;
			}
			String label = remainder.substring(0, index).trim();
			String value = remainder.substring(index).trim();
			ParsedValue parsed = parseValue(value, false);
			String canonicalLabel = canonicalDateSuffix(label);
			if (parsed != null && canonicalLabel != null) {
				return new LabeledSchedule(canonicalLabel, parsed);
			}
		}
		return null;
	}

	private static String canonicalDateSuffix(String input) {
		Matcher matcher = DATE_SUFFIX.matcher(input);
		if (!matcher.matches()) {
			return null;
		}
		DateValue start = dateValue(matcher.group(1));
		DateValue end = matcher.group(2) == null ? null : dateValue(matcher.group(2));
		if (start == null || end != null && (start.kind() != end.kind()
				|| start.orderingDate().isAfter(end.orderingDate()))) {
			return null;
		}
		return end == null ? start.canonical() : start.canonical() + "~" + end.canonical();
	}

	private static DateValue dateValue(String input) {
		try {
			if (input.matches(ISO_DATE)) {
				LocalDate date = LocalDate.parse(input);
				return new DateValue(DateKind.ISO, input, date);
			}
			Matcher monthDay = MONTH_DAY_VALUE.matcher(input);
			if (!monthDay.matches()) {
				return null;
			}
			int month = Integer.parseInt(monthDay.group(1));
			int day = Integer.parseInt(monthDay.group(2));
			LocalDate ordering = LocalDate.of(2000, month, day);
			return new DateValue(DateKind.MONTH_DAY, month + "월 " + day + "일", ordering);
		}
		catch (DateTimeException exception) {
			return null;
		}
	}

	private static boolean applyException(
			Map<String, ExceptionTrack> exceptions, ExceptionParse parsed) {
		if (parsed.value() == null) {
			return false;
		}
		String key = parsed.kind() + "\u0000" + parsed.label();
		ExceptionTrack track = exceptions.computeIfAbsent(key,
				ignored -> new ExceptionTrack(parsed.kind(), parsed.label(), new Track()));
		track.track().add(parsed.value());
		return true;
	}

	private static boolean looksLikeSchedule(String line) {
		String value = naturalSchedule(stripBullet(line));
		return DAY_PREFIX.matcher(value).matches() || value.startsWith("브레이크타임")
				|| value.startsWith("브레이크 타임") || value.startsWith("공휴일")
				|| value.startsWith("설날") || value.startsWith("추석")
				|| value.startsWith("매월")
				|| TIME.matcher(value).find() || value.contains("24시간")
				|| value.contains("휴무");
	}

	private static String stripBullet(String line) {
		return line.replaceFirst("^ {0,3}[-*+] ", "").trim();
	}

	private static String naturalSchedule(String line) {
		String value = line.replace("**", "").replace("__", "").trim();
		Matcher matcher = NATURAL_DAY_SENTENCE.matcher(value);
		if (!matcher.matches()) {
			return value;
		}
		String schedule = matcher.group(2).trim()
				.replaceFirst("\\s*(?:운영|영업)(?:한다|합니다|해요|입니다)$", "")
				.replaceFirst("^(휴무|정기휴무)(?:다|입니다|이에요|예요)$", "$1")
				.replaceFirst("^(24시간)(?:이다|입니다|이에요|예요)$", "$1")
				.replaceAll("([0-9]{1,2}:[0-9]{2})\\s*부터\\s*"
						+ "([0-9]{1,2}:[0-9]{2})\\s*까지", "$1-$2")
				.trim();
		return matcher.group(1) + " " + schedule;
	}

	private enum Kind {
		OPEN, BREAK, CLOSED, LITERAL_24
	}

	private static final class Track {

		private final List<Interval> opens = new ArrayList<>();
		private final List<Interval> breaks = new ArrayList<>();
		private boolean closed;
		private boolean literal24;

		private void add(ParsedValue value) {
			switch (value.kind()) {
				case OPEN -> this.opens.addAll(value.intervals());
				case BREAK -> this.breaks.addAll(value.intervals());
				case CLOSED -> this.closed = true;
				case LITERAL_24 -> this.literal24 = true;
			}
		}

		private Resolved resolve() throws UnsupportedShapeException {
			List<Interval> mergedOpens = merge(this.opens);
			BreakResolution breakResolution = mergeBreaks(this.breaks, mergedOpens);
			boolean malformed = breakResolution.malformed();
			List<Interval> mergedBreaks = breakResolution.intervals();
			if (mergedOpens.size() > 3 || mergedBreaks.size() > 3) {
				throw new UnsupportedShapeException();
			}
			boolean equivalent24 = mergedBreaks.isEmpty() && mergedOpens.size() == 1
					&& "00:00".equals(mergedOpens.get(0).start())
					&& "24:00".equals(mergedOpens.get(0).end())
					&& !mergedOpens.get(0).endsNextDay();
			boolean boundedOpen = !mergedOpens.isEmpty() && !equivalent24;
			boolean conflict = this.closed && (this.literal24 || !mergedOpens.isEmpty())
					|| this.literal24 && (boundedOpen || !mergedBreaks.isEmpty());
			if (conflict) {
				return new Resolved(HoursStatus.NOT_STATED, List.of(), List.of(), true, malformed);
			}
			if (this.closed) {
				return new Resolved(HoursStatus.CLOSED, List.of(), List.of(), false, malformed);
			}
			if (this.literal24 || equivalent24) {
				return new Resolved(HoursStatus.OPEN_24_HOURS, List.of(), List.of(), false, malformed);
			}
			if (!mergedOpens.isEmpty()) {
				return new Resolved(HoursStatus.OPEN, mergedOpens, mergedBreaks, false, malformed);
			}
			return new Resolved(HoursStatus.NOT_STATED, List.of(), List.of(), false, malformed);
		}
	}

	private static BreakResolution mergeBreaks(
			List<Interval> breaks, List<Interval> opens) {
		List<PositionedInterval> positioned = new ArrayList<>();
		boolean malformed = false;
		for (Interval value : breaks) {
			int openOrdinal = containingOpen(value, opens);
			if (openOrdinal < 0) {
				malformed = true;
				continue;
			}
			Interval open = opens.get(openOrdinal);
			int start = startMinute(value);
			int end = endMinute(value);
			if (open.endsNextDay() && !value.endsNextDay()
					&& start < startMinute(open)) {
				start += 24 * 60;
				end += 24 * 60;
			}
			positioned.add(new PositionedInterval(openOrdinal, start, end));
		}
		List<PositionedInterval> sorted = positioned.stream().distinct()
				.sorted(java.util.Comparator.comparingInt(PositionedInterval::openOrdinal)
						.thenComparingInt(PositionedInterval::start)
						.thenComparingInt(PositionedInterval::end))
				.toList();
		List<PositionedInterval> merged = new ArrayList<>();
		for (PositionedInterval value : sorted) {
			if (merged.isEmpty()) {
				merged.add(value);
				continue;
			}
			PositionedInterval previous = merged.get(merged.size() - 1);
			if (previous.openOrdinal() == value.openOrdinal()
					&& value.start() <= previous.end()) {
				merged.set(merged.size() - 1, new PositionedInterval(
						previous.openOrdinal(), previous.start(),
						Math.max(previous.end(), value.end())));
			}
			else {
				merged.add(value);
			}
		}
		List<Interval> canonical = merged.stream()
				.map(BusinessHoursParser::canonicalBreak)
				.sorted(java.util.Comparator.comparingInt(BusinessHoursParser::startMinute)
						.thenComparingInt(BusinessHoursParser::endMinute))
				.toList();
		return new BreakResolution(canonical, malformed);
	}

	private static int containingOpen(Interval value, List<Interval> opens) {
		int fallback = -1;
		for (int index = 0; index < opens.size(); index++) {
			Interval open = opens.get(index);
			if (!contains(open, value)) {
				continue;
			}
			if (open.endsNextDay() && !value.endsNextDay()
					&& startMinute(value) < startMinute(open)) {
				return index;
			}
			if (fallback < 0) {
				fallback = index;
			}
		}
		return fallback;
	}

	private static Interval canonicalBreak(PositionedInterval value) {
		int start = value.start();
		int end = value.end();
		if (start >= 24 * 60) {
			start -= 24 * 60;
			end -= 24 * 60;
		}
		return interval(start, end, end > 24 * 60);
	}

	private static List<Interval> merge(List<Interval> values) throws UnsupportedShapeException {
		List<Interval> sorted = values.stream().distinct()
				.sorted(java.util.Comparator.comparingInt(BusinessHoursParser::startMinute)
						.thenComparingInt(BusinessHoursParser::endMinute)).toList();
		List<Interval> output = new ArrayList<>();
		for (Interval value : sorted) {
			if (output.isEmpty()) {
				output.add(value);
				continue;
			}
			Interval previous = output.get(output.size() - 1);
			if (startMinute(value) <= endMinute(previous)) {
				int start = startMinute(previous);
				int end = Math.max(endMinute(previous), endMinute(value));
				if (end - start > 24 * 60
						|| end - start == 24 * 60 && (start != 0 || end != 24 * 60)) {
					throw new UnsupportedShapeException();
				}
				output.set(output.size() - 1, interval(start, end,
						end > 24 * 60));
			}
			else {
				output.add(value);
			}
		}
		return List.copyOf(output);
	}

	private static boolean contains(Interval open, Interval contained) {
		int openStart = startMinute(open);
		int openEnd = endMinute(open);
		int containedStart = startMinute(contained);
		int containedEnd = endMinute(contained);
		if (open.endsNextDay() && !contained.endsNextDay()
				&& containedStart < openStart) {
			containedStart += 24 * 60;
			containedEnd += 24 * 60;
		}
		return openStart <= containedStart && containedEnd <= openEnd;
	}

	private static int startMinute(Interval interval) {
		return minutes(interval.start());
	}

	private static int endMinute(Interval interval) {
		int value = minutes(interval.end());
		return interval.endsNextDay() ? value + 24 * 60 : value;
	}

	private static int minutes(String value) {
		String[] parts = value.split(":");
		return Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
	}

	private static Interval interval(int start, int end, boolean nextDay) {
		return new Interval(format(start), format(nextDay ? end - 24 * 60 : end), nextDay);
	}

	private static String format(int minutes) {
		return "%02d:%02d".formatted(minutes / 60, minutes % 60);
	}

	private record Block(List<BlockLine> lines, String openerValue, boolean rejectedLine) {
	}

	private record BlockLine(String value, boolean eligible) {

		private static BlockLine eligible(String value) {
			return new BlockLine(value, true);
		}

		private static BlockLine ineligible() {
			return new BlockLine("", false);
		}
	}

	private record LabeledValue(String value) {
	}

	private record ParsedValue(Kind kind, List<Interval> intervals) {
	}

	private record ExceptionParse(ExceptionKind kind, String label, ParsedValue value) {
	}

	private record LabeledSchedule(String extraLabel, ParsedValue value) {
	}

	private enum DateKind {
		ISO, MONTH_DAY
	}

	private record DateValue(DateKind kind, String canonical, LocalDate orderingDate) {
	}

	private record ExceptionTrack(ExceptionKind kind, String label, Track track) {
	}

	private record Resolved(
			HoursStatus status,
			List<Interval> opens,
			List<Interval> breaks,
			boolean conflict,
			boolean malformed) {

		private static Resolved notStated() {
			return new Resolved(HoursStatus.NOT_STATED, List.of(), List.of(), false, false);
		}
	}

	private record BreakResolution(List<Interval> intervals, boolean malformed) {
	}

	private record PositionedInterval(int openOrdinal, int start, int end) {
	}

	private static final class UnsupportedShapeException extends Exception {

		private static final long serialVersionUID = 1L;
	}
}
