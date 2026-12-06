package com.pinpop.placeresolution.application.port.in;

import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.Matcher;

import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CollectionContext;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Evidence;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.NullableStringField;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceContextResolution;

/** Caption ownership for the fields actually present on the public v3 wire. */
final class SourceOwnedEvidenceV3 {

	private SourceOwnedEvidenceV3() {
	}

	static void validate(String caption, CollectionContext collection,
			List<PlaceContextResolution> places) {
		int captionEnd = caption.codePointCount(0, caption.length());
		List<NameRange> names = places.stream()
				.map(place -> nameRange(caption, place.placeName(), captionEnd)).toList();
		for (int index = 1; index < names.size(); index++) {
			if (names.get(index - 1).start() >= names.get(index).start()
					|| names.get(index - 1).end() > names.get(index).start()) {
				throw new IllegalArgumentException("assigned name ranges must be ordered and non-overlapping");
			}
		}
		var ownership = layout(caption, names.stream().map(name -> new Range(name.start(), name.end())).toList());
		int headerEnd = names.isEmpty() ? captionEnd : names.getFirst().start();
		validateCopied(caption, collection.regionText(), new Bounds(0, headerEnd));
		validateEvidence(caption, collection.declaredPlaceCount().evidence(), 0, headerEnd);
		validateEvidence(caption, collection.multiPlaceIntent().evidence(), 0, headerEnd);
		for (int index = 0; index < places.size(); index++) {
			var place = places.get(index);
			validateCopied(caption, place.placeName(), ownership.nameWindow(index));
			validateCopied(caption, place.regionHint(), ownership.identityWindow(index, HintKind.REGION));
			validateCopied(caption, place.branchHint(), ownership.identityWindow(index, HintKind.BRANCH));
			validateCopied(caption, place.addressHint(), ownership.identityWindow(index, HintKind.ADDRESS));
			validateCopied(caption, place.contextHint(), ownership.identityWindow(index, HintKind.CONTEXT));
			if (place.branchHint().evidence() != null && !validBranch(caption, place.branchHint().value(),
					new Range(place.branchHint().evidence().startCodePoint(), place.branchHint().evidence().endCodePoint()),
					new Range(names.get(index).start(), names.get(index).end())))
				throw new IllegalArgumentException("road name alone cannot establish branch");

		}
	}

	private static NameRange nameRange(String caption, NullableStringField name, int captionEnd) {
		Evidence evidence = name.evidence();
		if (name.value() == null || evidence == null) {
			throw new IllegalArgumentException("assigned place name requires value and evidence");
		}
		validateEvidence(caption, evidence, 0, captionEnd);
		if (!evidence.quote().equals(name.value()))
			throw new IllegalArgumentException("assigned name requires minimal value evidence");
		int relative = evidence.quote().indexOf(name.value());
		if (relative < 0) {
			throw new IllegalArgumentException("assigned name must occur in its evidence");
		}
		int start = evidence.startCodePoint() + evidence.quote().codePointCount(0, relative);
		return new NameRange(start, start + name.value().codePointCount(0, name.value().length()));
	}

	private static void validateCopied(String caption, NullableStringField field, Bounds owner) {
		validateEvidence(caption, field.evidence(), owner.start(), owner.end());
		if (field.evidence() != null && !field.evidence().quote().equals(field.value()))
			throw new IllegalArgumentException("v3 copied evidence must be the exact value span");
		if (field.evidence() != null) {
			String window = codePointSlice(caption, owner.start(), owner.end());
			int first = window.indexOf(field.value());
			if (first < 0 || owner.start() + window.codePointCount(0, first) != field.evidence().startCodePoint())
				throw new IllegalArgumentException("v3 copied field must use earliest owned value");
		}
	}

	private static void validateEvidence(String caption, Evidence evidence,
			int windowStart, int windowEnd) {
		if (evidence == null) {
			return;
		}
		if (evidence.startCodePoint() < windowStart || evidence.endCodePoint() > windowEnd
				|| evidence.endCodePoint() > caption.codePointCount(0, caption.length())) {
			throw new IllegalArgumentException("v3 evidence crosses its Caption window");
		}
		int start = caption.offsetByCodePoints(0, evidence.startCodePoint());
		int end = caption.offsetByCodePoints(0, evidence.endCodePoint());
		if (!caption.substring(start, end).equals(evidence.quote())) {
			throw new IllegalArgumentException("v3 evidence must retain its exact assigned slice");
		}
	}

	private enum HintKind { BRANCH, REGION, ADDRESS, CONTEXT }

	private record Bounds(int start, int end) {
		public Bounds {
			if (start < 0 || end < start) throw new IllegalArgumentException("invalid ownership window");
		}
		public boolean contains(Range range) {
			return range.startCodePoint() >= start && range.endCodePoint() <= end;
		}
	}

	/** Immutable, Caption-derived entry windows for the actual core wire fields. */
	private record Layout(List<Range> names, List<Bounds> entries, List<Integer> fences, int captionEnd) {
		public Layout {
			names = List.copyOf(names);
			entries = List.copyOf(entries);
			fences = List.copyOf(fences);
		}
		public Bounds entry(int index) {
			Range name = names.get(index);
			return entries.stream().filter(value -> value.contains(name)).findFirst().orElse(null);
		}
		public Bounds nameWindow(int index) {
			Bounds entry = entry(index);
			Range name = names.get(index);
			if (entry == null) return new Bounds(name.startCodePoint(), name.endCodePoint());
			int previous = index == 0 ? 0 : names.get(index - 1).endCodePoint();
			return new Bounds(Math.max(entry.start(), previous), entry.end());
		}
		private int nextFence(int start, int fallback) {
			return fences.stream().filter(fence -> fence > start).findFirst().map(fence -> Math.min(fence, fallback)).orElse(fallback);
		}
		private int previousFence(int start, int fallback) {
			return Math.max(fallback, fences.stream().filter(fence -> fence <= start).mapToInt(Integer::intValue).max().orElse(0));
		}
		public Bounds identityWindow(int index, HintKind kind) {
			Bounds entry = entry(index);
			if (entry != null) return entry;
			Range name = names.get(index);
			int previous = previousFence(name.startCodePoint(), index == 0 ? 0 : names.get(index - 1).endCodePoint());
			int next = nextFence(name.startCodePoint(), index + 1 == names.size() ? captionEnd : names.get(index + 1).startCodePoint());
			return new Bounds(Math.min(kind == HintKind.REGION ? previous : name.startCodePoint(), next), next);
		}
	}

	private static final Pattern NUMBER_HEADER = Pattern.compile(
			"^[\\t ]*(?:([➊➋➌➍➎➏➐➑➒➓❶❷❸❹❺❻❼❽❾❿])|([1-9][0-9]?)[.)、:])[\\t ]*([^\\r\\n\\u0085\\u2028\\u2029]+)\\z");
	private static final Pattern PLACE_HEADER = Pattern.compile(
			"^[\\t ]*(?:📍[\\t\\x0B\\f \\u00A0\\u1680\\u2000-\\u200A\\u202F\\u205F\\u3000\\uFEFF]*|(?:상호|상호명|장소|매장명|가게)[\\t ]*[:：][\\t\\x0B\\f \\u00A0\\u1680\\u2000-\\u200A\\u202F\\u205F\\u3000\\uFEFF]*)([^\\r\\n\\u0085\\u2028\\u2029]+)\\z");
	private static final Pattern LOCATION_CONTEXT = Pattern.compile(
			"(?:[가-힣]+(?:역|구|군|읍|면|동)(?:[\\t\\n\\x0B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF/·,]|\\z)|[가-힣]+(?:로|길)[\\t ]*[0-9]|(?:위치|주소|지역)[\\t ]*[:：])");
	private static boolean addressLine(String text) {
		return text.matches("^(?:서울|부산|대구|인천|광주|대전|울산|세종|경기|강원|충북|충남|전북|전남|경북|경남|제주|[가-힣0-9]+[시도군구읍면동리]|[가-힣]+[동로][0-9]+가)[\\t\\x0B\\f \\u00A0\\u1680\\u2000-\\u200A\\u202F\\u205F\\u3000\\uFEFF,/·]+.*")
				&& Pattern.compile("(?:[가-힣0-9]+(?:로|길)[\\t\\x0B\\f \\u00A0\\u1680\\u2000-\\u200A\\u202F\\u205F\\u3000\\uFEFF,/·]*[0-9]+(?:-[0-9]+)?(?=[\\t\\x0B\\f \\u00A0\\u1680\\u2000-\\u200A\\u202F\\u205F\\u3000\\uFEFF,/·]|[.!?;:。！？](?=[\\t\\x0B\\f \\u00A0\\u1680\\u2000-\\u200A\\u202F\\u205F\\u3000\\uFEFF]|$)|$)|[가-힣0-9]+(?:동|리|[0-9]+가)[\\t\\x0B\\f \\u00A0\\u1680\\u2000-\\u200A\\u202F\\u205F\\u3000\\uFEFF,/·]+[0-9]+(?:-[0-9]+)?(?=[\\t\\x0B\\f \\u00A0\\u1680\\u2000-\\u200A\\u202F\\u205F\\u3000\\uFEFF,/·]|[.!?;:。！？](?=[\\t\\x0B\\f \\u00A0\\u1680\\u2000-\\u200A\\u202F\\u205F\\u3000\\uFEFF]|$)|$))").matcher(text).find();
	}

	private static boolean containsLocationName(String text, String value) {
		String separators = "\t /·,";
		for (int start = text.indexOf(value); start >= 0; start = text.indexOf(value, start + 1)) {
			int end = start + value.length();
			if ((start == 0 || separators.indexOf(text.charAt(start - 1)) >= 0)
					&& (end == text.length() || separators.indexOf(text.charAt(end)) >= 0)) return true;
		}
		return false;
	}

	private static final Pattern LOCATION_ONLY = Pattern.compile(
			"^(?:[가-힣0-9]+(?:역|시|도|구|군|읍|면|동|리)|서울|부산|대구|인천|광주|대전|울산|세종|경기|강원|충북|충남|전북|전남|경북|경남|제주)"
					+ "(?:[\\t /·,]+(?:[가-힣0-9]+(?:역|시|도|구|군|읍|면|동|리)|[0-9]+번?[\\t ]*출구))*[\\t ]*$");

	private static final Pattern NON_PLACE_HEADER = Pattern.compile(
			"(?:https?://|www\\.|@|[0-9][\\t ,]*원|[0-9]:[0-9]|^(?:메뉴|가격|영업|운영|시간|주소|위치)[\\t ]*[:：])");

	/** Only the approved numbered and explicit place-header grammar creates source entries. */
	private static Layout layout(String caption, List<Range> names) {
		List<Header> headers = new java.util.ArrayList<>();
		int offset = 0;
		boolean nonPlaceList = false;
		int menuGroup = -1;
		for (String sourceLine : caption.split("\\n", -1)) {
			String line = sourceLine.endsWith("\r") ? sourceLine.substring(0, sourceLine.length() - 1) : sourceLine;
			if (line.matches("^[\\t ]*(?:메뉴|가격|운영시간|시간|계정)[\\t ]*[:：]?[\\t ]*$")) { nonPlaceList = true; menuGroup = offset; }
			Matcher numbered = NUMBER_HEADER.matcher(line);
			Matcher explicit = PLACE_HEADER.matcher(line);
			if (numbered.matches()) {
				String token = numbered.group(1);
				int ordinal = token == null ? Integer.parseInt(numbered.group(2))
						: "➊➋➌➍➎➏➐➑➒➓".indexOf(token) + 1;
				if (ordinal == 0) ordinal = "❶❷❸❹❺❻❼❽❾❿".indexOf(token) + 1;
				headers.add(new Header(offset, offset + codePointLength(line), numbered.group(3), ordinal,
						token == null ? line.substring(numbered.end(2), numbered.end(2) + 1)
								: ("➊➋➌➍➎➏➐➑➒➓".contains(token) ? "➊" : "❶"), nonPlaceList, nonPlaceList ? menuGroup : -1));
			}
			else if (explicit.matches() && !addressLine(explicit.group(1))) {
				boolean nestedNumbered = !headers.isEmpty() && headers.getLast().ordinal() > 0;
				int pinStart = offset;
				int pinEnd = offset + codePointLength(line);
				boolean groundedPin = names.stream().anyMatch(name -> {
					String value = codePointSlice(caption, name.startCodePoint(), name.endCodePoint());
					return name.startCodePoint() >= pinStart && name.endCodePoint() <= pinEnd
							&& containsLocationName(explicit.group(1), value)
							&& (!nestedNumbered || !headers.getLast().text().contains(value));
				});
				boolean locationPin = line.matches("^[\\t ]*📍.*") && LOCATION_ONLY.matcher(explicit.group(1)).matches();
				if (!(nestedNumbered && locationPin && !groundedPin)) {
					nonPlaceList = false;
					headers.add(new Header(offset, offset + codePointLength(line), explicit.group(1), 0, "", false, -1));
				}
			}
			offset += codePointLength(sourceLine) + 1;
		}
		int end = codePointLength(caption);
		int outerOrdinal = 0;
		String outerMarker = "";
		int activeMenu = -1;
		String nestedMarker = "";
		boolean resumedOuter = false;
		for (int index = 0; index < headers.size(); index++) {
			Header header = headers.get(index);
			boolean grounded = names.stream().anyMatch(name -> name.startCodePoint() >= header.start()
					&& name.endCodePoint() <= header.end());
			if (header.nonPlaceList()) {
				if (header.menuGroup() != activeMenu) {
					activeMenu = header.menuGroup();
					nestedMarker = header.marker();
					resumedOuter = false;
				}
				boolean explicitOuterReturn = outerOrdinal > 0 && header.ordinal() == outerOrdinal + 1
						&& header.marker().equals(outerMarker) && !header.marker().equals(nestedMarker);
				if (header.ordinal() > 0 && (resumedOuter || grounded || explicitOuterReturn)
						&& !NON_PLACE_HEADER.matcher(header.text()).find() && !addressLine(header.text())) {
					resumedOuter = true;
					headers.set(index, new Header(header.start(), header.end(), header.text(), header.ordinal(), header.marker(), false, -1));
				}
			}
			if (!headers.get(index).nonPlaceList()) {
				outerOrdinal = header.ordinal();
				outerMarker = header.marker();
			}
		}
		List<Header> numbers = headers.stream().filter(header -> header.ordinal() > 0 && !header.nonPlaceList()).toList();
		boolean consecutive = true;
		for (int index = 0; index < numbers.size(); index++)
			if (numbers.get(index).ordinal() != index + 1) consecutive = false;
		boolean groundedNumberedList = numbers.stream().anyMatch(header -> names.stream().anyMatch(name ->
				name.startCodePoint() >= header.start() && name.endCodePoint() <= header.end()));
		List<Header> accepted = new java.util.ArrayList<>();
		List<Integer> fences = new java.util.ArrayList<>();
		for (int index = 0; index < headers.size(); index++) {
			Header header = headers.get(index);
			if (header.nonPlaceList() || NON_PLACE_HEADER.matcher(header.text()).find() || addressLine(header.text())) continue;
			int next = index + 1 == headers.size() ? end : headers.get(index + 1).start();
			boolean groundedHeading = names.stream().anyMatch(name ->
					(name.startCodePoint() >= header.start() && name.endCodePoint() <= header.end())
							|| header.text().contains(codePointSlice(caption, name.startCodePoint(), name.endCodePoint())));
			boolean location = LOCATION_CONTEXT.matcher(codePointSlice(caption, header.start(), next)).find();
			boolean unresolvedSequential = header.ordinal() > 0 && consecutive
					&& (groundedNumberedList || (!names.isEmpty() && header.start() > names.getFirst().startCodePoint()));
			if (header.ordinal() == 0 || location || unresolvedSequential) fences.add(header.start());
			// Ambiguous numbering fences ownership but does not synthesize a place entry.
			if ((header.ordinal() == 0 && (groundedHeading || location))
					|| (header.ordinal() > 0 && consecutive && location)) accepted.add(header);
		}
		List<Bounds> entries = new java.util.ArrayList<>();
		for (Header header : accepted) {
			int next = fences.stream().filter(fence -> fence > header.start()).findFirst().orElse(end);
			entries.add(new Bounds(header.start(), next));
		}
		return new Layout(names, entries, fences, end);
	}

	private record Header(int start, int end, String text, int ordinal, String marker, boolean nonPlaceList, int menuGroup) {
		@Override public String toString() { return "Header[content=<redacted>]"; }
	}

	private static boolean validBranch(String caption, String value, Range ref, Range name) {
		if (ref.startCodePoint() >= name.startCodePoint() && ref.endCodePoint() <= name.endCodePoint())
			return true;
		// A road-name prefix alone is not an explicitly written branch.
		String suffix = codePointSlice(caption, ref.endCodePoint(), codePointLength(caption));
		return !suffix.startsWith("로") && !suffix.startsWith("길");
	}

	private record Range(int startCodePoint, int endCodePoint) {}
	private static int codePointLength(String value) { return value.codePointCount(0, value.length()); }
	private static String codePointSlice(String value, int start, int end) {
		return value.substring(value.offsetByCodePoints(0, start), value.offsetByCodePoints(0, end));
	}

	private record NameRange(int start, int end) {
	}
}
