package com.pinpop.placeresolution.domain.context;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Source-assigned Caption ownership and grounding policy, independent of adapter DTOs. */
public final class SourceCaptionOwnershipV2 {

	private static final Pattern DECLARED_PLACE_COUNT_TOKEN =
			Pattern.compile("(?<![0-9])([1-9][0-9]{0,2})\\s*(?:곳|군데)");

	private static final Pattern SUMMARY_STYLE = Pattern.compile(
			"^[^.!?\\r\\n]+요(?:[.!?](?: [^.!?\\r\\n]+요[.!?]?)?)?$");

	private static final Pattern TITLE_SUPERLATIVE = Pattern.compile(
			"(?:최고|최상|최강)(?:의|인)(?=$|[\\s\\p{P}])|(?<![\\p{L}\\p{N}])(?:최고|최상|최강|최고급|넘버원|베스트)(?=$|[\\s\\p{P}])");

	private static final Pattern FIRST_PERSON = Pattern.compile(
			"(?<![\\p{L}\\p{N}])(?:저희|저흘|저흰|우리|우린|우릴|저|전|제|절|나|난|내|날)"
					+ "(?:에게는|한테는|에게서|한테서|으로|에겐|한텐|"
					+ "끼리는|끼리|겐|게|은|는|이|가|의|를|을|에게|한테|께|도|만|"
					+ "부터|까지|랑|와|과|로)?(?=$|[\\s\\p{P}])");

	private static final String CLOCK_TOKEN = "(?:[01]?[0-9]|2[0-4]):[0-5][0-9]";
	private static final String KOREAN_CLOCK_TOKEN =
			"(?:[01]?[0-9]|2[0-4])\\s*시(?:\\s*[0-5]?[0-9]\\s*분)?";
	private static final String TIME_TOKEN = "(?:" + CLOCK_TOKEN + "|" + KOREAN_CLOCK_TOKEN + ")";

	private static final Pattern CLOCK_LINE_PREFIX = Pattern.compile(
			"^[\\t ]*" + CLOCK_TOKEN + "(?:[\\t ]*(?:[-~–—]|부터)[\\t ]*" + CLOCK_TOKEN + ")?");

	private static final Pattern BUSINESS_HOURS_EXPRESSION = Pattern.compile(
			"(?:" + TIME_TOKEN + "\\s*(?:[-~–—]|부터)\\s*" + TIME_TOKEN
					+ "(?:\\s*까지)?"
					+ "|(?:영업|운영|오픈|마감|라스트\\s*오더|브레이크\\s*타임|주문\\s*마감)"
					+ "[^\\r\\n]{0,32}" + TIME_TOKEN
					+ "|" + TIME_TOKEN + "[^\\r\\n]{0,32}"
					+ "(?:영업|운영|오픈|마감|라스트\\s*오더|브레이크\\s*타임|주문\\s*마감)"
					+ "|24\\s*시간\\s*(?:영업|운영)|연중무휴|휴무)");

	private static final Pattern STANDALONE_TIME_TOKEN = Pattern.compile(
			"^(?:" + TIME_TOKEN + "|24\\s*시간|휴무)$");

	private static final Pattern KOREAN_PLACE_COUNT_ONLY = Pattern.compile(
			"^(?:한|두|세|네|다섯|여섯|일곱|여덟|아홉|열)\\s*(?:곳|군데)$");

	private static final Pattern LOT_NUMBER = Pattern.compile("[0-9]+(?:-[0-9]+)?");

	private static final Pattern ADDRESS_SEPARATORS = Pattern.compile("[ ,/·]+");

	private static final Pattern CONTACT_OR_URL = Pattern.compile(
			"(?i)(?:https?://|www\\.|@[a-z0-9_.]+|(?:^|\\D)0\\d{1,2}[- ]?\\d{3,4}[- ]?\\d{4}(?:$|\\D))");
	private static final Pattern ACCOUNT_ONLY_COFFEE_LINE = Pattern.compile(
			"^☕️?[\\t ]*@[A-Za-z0-9_.]+(?:[\\t ]|$)");
	private static final Pattern KOREAN_KEYWORD_CLAUSE_ENDING = Pattern.compile(
			".*(?:아서|어서|여서|해서|라서|이라서|와서|워서|돼서|되어서|"
					+ "하시고|있고|없고|좋고|예쁘고|맛있고|들어오고|들어와서|"
					+ "하면서|되면서|하지만|되지만|하는데|되는데|있는데|없는데|"
					+ "하니까|되니까|하면|되면|하도록|하게|한다고|된다고|라고요|해요)$");
	private static final Pattern KOREAN_MULTIWORD_PREDICATE_ENDING = Pattern.compile(
			".*[\\t ]\\S+(?:고|며|면서|지만|는데|은데|니까|으니까|면|으면|"
					+ "아서|어서|여서|해서|도록|게|하는|되는|있는|없는|좋은|예쁜|맛있는|"
					+ "편한|넓은|조용한|음|함)$");
	private static final Pattern KOREAN_STANDALONE_PREDICATE_WORD = Pattern.compile(
			".*[\\t ](?:하는|되는|있는|없는|좋은|예쁜|맛있는|편한|넓은|조용한)$");

	private static final List<String> CTA_TOKENS = List.of(
			"저장", "클릭", "방문하세요", "가보세요", "가세요", "와보세요", "드세요", "도장깨기");

	private static final List<String> RECOMMENDATION_VISIT_TOKENS = List.of(
			"저장", "또간집", "다녀온", "직접 가본", "가본", "들른", "방문", "추천");

	private static final List<String> GENERIC_LABEL_TOKENS = List.of(
			"모음", "모음집", "리스트", "저장", "또간집", "다녀온", "직접 가본", "가본",
			"들른", "방문", "추천");

	private static final List<String> NON_OPERATING_DURATION_TOKENS = List.of(
			"숙성", "대기", "웨이팅", "소요", "이동", "촬영", "공연", "행사", "이벤트",
			"팝업", "전시", "상영", "체험");

	private static final List<String> OPERATING_CONTEXT_TOKENS = List.of(
			"영업", "운영", "오픈", "마감", "라스트 오더", "라스트오더", "브레이크 타임",
			"브레이크타임", "주문 마감", "주문마감", "휴무", "연중무휴");

	private static final Set<String> GENERIC_DESCRIPTIVE_TEXT = Set.of(
			"카페", "식당", "맛집", "바", "장소", "여행", "방문", "추천", "모음", "리스트");

	private static final String ADDRESS_NUMBER_SEPARATOR = "[\\p{Zs}\\t]*[\\p{Pd}\\u2212][\\p{Zs}\\t]*";
	private static final Pattern ADDRESS_NUMBER_SUFFIX = Pattern.compile(ADDRESS_NUMBER_SEPARATOR + "\\p{Nd}");
	private static final Pattern ADDRESS_SUBNUMBER_SEPARATOR =
			Pattern.compile("(?<=[0-9])" + ADDRESS_NUMBER_SEPARATOR + "(?=[0-9])");

	public void validate(String caption, CaptionContext snapshot) {
		validate(caption, snapshot, false, Map.of());
	}

	public void validate(String caption, CaptionContext snapshot, boolean requireCompleteAddressNumbers,
			Map<String, List<Bounds>> incidentalNameScopes) {
		if (caption == null || caption.isEmpty() || snapshot == null) {
			throw new IllegalArgumentException("Caption and snapshot must be present");
		}
		requireWellFormedUnicode(caption, "Caption");
		int captionEnd = codePointLength(caption);
		List<NameRange> names = snapshot.placeContexts().stream()
				.map(place -> nameRange(caption, place.identityContext().placeName().isPresent()
						? place.identityContext().placeName() : place.identityContext().addressHint()))
				.toList();
		for (int index = 1; index < names.size(); index++) {
			if (names.get(index - 1).start() >= names.get(index).start()
					|| names.get(index - 1).end() > names.get(index).start()) {
				throw new IllegalArgumentException("assigned place-name ranges must be ordered, non-overlapping and unreused");
			}
		}
		Layout ownership = layout(caption, names.stream().map(name -> new Range(name.start(), name.end())).toList(),
				snapshot.rawPlaceItemCount(), snapshot.namedPlaceCount(), snapshot.duplicatePlaceCount());
		int headerEnd = names.isEmpty() ? captionEnd : names.getFirst().start();
		validateCollection(caption, snapshot.collectionContext(), headerEnd);
		validatePresentation(caption, snapshot.sourcePresentation(), snapshot.collectionContext(),
				headerEnd);
		validateSharedClaims(caption, snapshot, headerEnd);
		for (int index = 0; index < snapshot.placeContexts().size(); index++) {
			validatePlace(caption, snapshot.placeContexts().get(index), names.get(index),
					ownership, index, snapshot.placeContexts(), requireCompleteAddressNumbers, incidentalNameScopes);
		}
	}

	private static void validateCollection(String caption, Collection value,
			int headerEnd) {
		validateField(caption, value.regionText(), 0, headerEnd, Integer.MAX_VALUE);
		validateOptionalRef(caption, value.declaredPlaceCount().evidenceRef(), 0, headerEnd);
		validateOptionalRef(caption, value.multiPlaceIntentEvidence(), 0, headerEnd);
		if (value.declaredPlaceCount().value() != null) {
			String quote = slice(caption, value.declaredPlaceCount().evidenceRef(), 0, headerEnd);
			if (parseDeclaredPlaceCount(quote).orElse(-1)
					!= value.declaredPlaceCount().value()) {
				throw new IllegalArgumentException("declared count no longer matches Caption evidence");
			}
		}
	}

	private static void validatePresentation(String caption,
			Presentation presentation,
			Collection collection, int headerEnd) {
		Title title = presentation.title();
		if (title.value() != null) {
			if (!validPresentationText(title.value(), 240)
					|| containsAny(title.value(), CTA_TOKENS)
					|| containsAny(title.value(), RECOMMENDATION_VISIT_TOKENS)
					|| genericOnlyTitle(title.value())
					|| FIRST_PERSON.matcher(title.value()).find()) {
				throw new IllegalArgumentException("cached title no longer satisfies presentation rules");
			}
			validateRefs(caption, title.evidenceRefs(), 0, codePointLength(caption));
			if (!titleContentSupported(title.value(), title.evidenceRefs().stream()
					.map(ref -> codePointSlice(caption, ref.startCodePoint(), ref.endCodePoint())).toList()))
				throw new IllegalArgumentException("cached title evidence violates content rules");
		}
		validateOrderedDistinct(presentation.tags(),
				item -> item.evidenceRef().startCodePoint(),
				item -> item.kind() + "\u0000" + duplicateKeyPart(item.text()));
		for (TypedText tag : presentation.tags()) {
			requireCanonicalCopied(caption, tag.evidenceRef(), tag.text(), 0, "REGION".equals(tag.kind()) ? headerEnd : codePointLength(caption));
			if (containsAny(tag.text(), GENERIC_LABEL_TOKENS)) {
				throw new IllegalArgumentException("cached tag is generic control text");
			}
			if ("REGION".equals(tag.kind())
					&& (!collection.regionText().isPresent()
							|| !tag.text().equals(collection.regionText().value())
							|| !tag.evidenceRef().equals(collection.regionText().evidenceRef()))) {
				throw new IllegalArgumentException("cached region tag diverges from collection region");
			}
		}
	}

	private static void validateSharedClaims(String caption, CaptionContext snapshot,
			int headerEnd) {
		if (!snapshot.sharedPlaceClaims().isEmpty()
				&& (snapshot.collectionContext().declaredPlaceCount().value() == null
						|| snapshot.collectionContext().declaredPlaceCount().value() < 2
						|| snapshot.collectionContext().declaredPlaceCount().value()
								!= snapshot.placeContexts().size())) {
			throw new IllegalArgumentException("shared claims require a matching multi-place count");
		}
		validateOrderedDistinct(snapshot.sharedPlaceClaims(),
				item -> item.evidenceRef().startCodePoint(),
				item -> item.kind() + "\u0000"
						+ duplicateKeyPart(item.text()));
		for (TypedText claim : snapshot.sharedPlaceClaims()) {
			requireCanonicalCopied(caption, claim.evidenceRef(), claim.text(), 0, headerEnd);
			if (isStructuralSharedClaim(
					claim.text(), snapshot.collectionContext().regionText())
					|| isGenericDescriptiveText(claim.text())
					|| containsAny(claim.text(), GENERIC_LABEL_TOKENS)
					|| containsAny(claim.text(), CTA_TOKENS)) {
				throw new IllegalArgumentException("cached shared claim violates field rules");
			}
		}
	}

	private static void validatePlace(String caption, Place place,
			NameRange name, Layout ownership, int index, List<? extends Place> allPlaces,
			boolean requireCompleteAddressNumbers, Map<String, List<Bounds>> incidentalNameScopes) {
		Identity identity = place.identityContext();
		if (!validText(identity.placeName().isPresent() ? identity.placeName().value() : identity.addressHint().value(), 512))
			throw new IllegalArgumentException("invalid identity value");
		Bounds nameOwner = ownership.nameWindow(index);
		Field anchor = identity.placeName().isPresent() ? identity.placeName() : identity.addressHint();
		if (requireCompleteAddressNumbers && !identity.placeName().isPresent()) {
			requireCanonicalAddress(caption, anchor, nameOwner);
		} else {
			requireCanonicalCopied(caption, anchor.evidenceRef(), anchor.value(), nameOwner,
					incidentalNameScopes.getOrDefault(anchor.value(), List.of()));
		}
		validateOwnedField(caption, identity.regionHint(), ownership.identityWindow(index, HintKind.REGION));
		validateOwnedField(caption, identity.branchHint(), ownership.identityWindow(index, HintKind.BRANCH));
		Bounds addressOwner = ownership.identityWindow(index, HintKind.ADDRESS);
		if (requireCompleteAddressNumbers && identity.addressHint().isPresent()) {
			requireCanonicalAddress(caption, identity.addressHint(), addressOwner);
		} else {
			validateOwnedField(caption, identity.addressHint(), addressOwner);
		}
		validateOwnedField(caption, identity.contextHint(), ownership.identityWindow(index, HintKind.CONTEXT));
		if (identity.branchHint().isPresent() && !validBranch(caption, identity.branchHint().value(),
				identity.branchHint().evidenceRef(), new Range(name.start(), name.end())))
			throw new IllegalArgumentException("road name alone cannot establish branch");
		if (identity.addressHint().isPresent() && !addressShape(identity.addressHint().value()))
			throw new IllegalArgumentException("address must preserve address shape");
		Bounds description = ownership.descriptionWindow(index);
		List<String> allPlaceNames = allPlaces.stream()
				.map(candidate -> candidate.identityContext().placeName())
				.filter(Field::isPresent).map(Field::value).toList();

		Details details = place.placeContext();
		if (details.summary() != null) {
			if (!validSummaryText(details.summary().text())) {
				throw new IllegalArgumentException("cached summary no longer satisfies style rules");
			}
			validateRefs(caption, details.summary().evidenceRefs(), 0, codePointLength(caption));
			for (Range ref : details.summary().evidenceRefs()) {
				Range range = new Range(ref.startCodePoint(), ref.endCodePoint());
				String quote = codePointSlice(caption, range.startCodePoint(), range.endCodePoint());
				if (!description.contains(range) && !selfIdentifiesOnly(
						quote,
						identity.placeName().isPresent() ? identity.placeName().value() : null,
						allPlaces.stream().map(candidate -> candidate.identityContext().placeName())
								.filter(Field::isPresent).map(Field::value).toList())) {
					throw new IllegalArgumentException("cached summary evidence belongs to another entry");
				}
			}
			if (details.summary().evidenceRefs().stream().noneMatch(ref ->
						descriptiveText(codePointSlice(caption, ref.startCodePoint(), ref.endCodePoint()), identity)
							&& !identityOnlyRange(caption, ref, identity))) {
				throw new IllegalArgumentException("cached summary evidence violates field rules");
			}
		}
		validateOrderedDistinct(details.keywords(),
				item -> item.evidenceRef().startCodePoint(),
				item -> duplicateKeyPart(item.text()));
		for (TextEvidence keyword : details.keywords()) {
			validateDescriptiveText(keyword.text(), identity);
			if (!keywordPhrase(keyword.text())) {
				throw new IllegalArgumentException("cached keyword must be a noun-like phrase");
			}
			validateDescriptiveRange(caption, keyword.text(), keyword.evidenceRef(), identity,
					description, allPlaceNames);
		}
		validateOrderedDistinct(details.mentionedItems(),
				item -> item.evidenceRef().startCodePoint(),
				item -> item.kind() + "\u0000" + duplicateKeyPart(item.text()));
		for (TypedText item : details.mentionedItems()) {
			if (!mentionedItemEvidence(item.text(), identityValues(identity))) {
				throw new IllegalArgumentException("cached mentioned item violates field rules");
			}
			validateDescriptiveRange(caption, item.text(), item.evidenceRef(), identity,
					description, allPlaceNames);
		}
		validateOrderedDistinct(details.businessHours(),
				item -> item.evidenceRef().startCodePoint(),
				item -> duplicateKeyPart(item.text()));
		for (TextEvidence hour : details.businessHours()) {
			String quote = requireContained(
					caption, hour.evidenceRef(), hour.text(), description.start(), description.end());
			if (!isBusinessHoursExpression(hour.text(), quote)) {
				throw new IllegalArgumentException("cached business hour is not an hours expression");
			}
		}
	}

	private static NameRange nameRange(String caption, Field placeName) {
		String quote = slice(caption, placeName.evidenceRef(), 0,
				codePointLength(caption));
		int relative = lowestOccurrenceStart(quote, placeName.value())
				.orElseThrow(() -> new IllegalArgumentException("place name is absent from locator"));
		int start = placeName.evidenceRef().startCodePoint() + relative;
		return new NameRange(start, start + codePointLength(placeName.value()));
	}

	private static void validateField(String caption, Field field,
			int windowStart, int windowEnd, int maximumBytes) {
		if (!field.isPresent()) {
			return;
		}
		if (field.value().getBytes(StandardCharsets.UTF_8).length > maximumBytes) {
			throw new IllegalArgumentException("cached field exceeds its byte bound");
		}
		requireCanonicalCopied(caption, field.evidenceRef(), field.value(), windowStart, windowEnd);
	}

	private static void validateOwnedField(String caption, Field field, Bounds owner) {
		validateField(caption, field, owner.start(), owner.end(), 512);
	}

	private static String requireCopied(String caption, Range ref, String value, int start, int end) {
		String quote = requireContained(caption, ref, value, start, end);
		if (!quote.equals(value)) throw new IllegalArgumentException("copied locator must be minimal exact value span");
		return quote;
	}

	private static void requireCanonicalCopied(String caption, Range ref, String value, int start, int end) {
		requireCanonicalCopied(caption, ref, value, new Bounds(start, end), List.of());
	}

	private static void requireCanonicalCopied(String caption, Range ref, String value, Bounds owner,
			List<Bounds> incidentalScopes) {
		requireCopied(caption, ref, value, owner.start(), owner.end());
		Range first = copiedNameCandidates(caption, value, value, incidentalScopes).stream()
				.filter(owner::contains).findFirst().orElse(null);
		if (!ref.equals(first)) throw new IllegalArgumentException("copied locator must use earliest value in its owner");
	}

	private static void requireCanonicalAddress(String caption, Field field, Bounds owner) {
		Range ref = field.evidenceRef();
		String value = field.value();
		requireCopied(caption, ref, value, owner.start(), owner.end());
		Range first = copiedAddressCandidates(caption, value, value).stream()
				.filter(owner::contains).findFirst().orElse(null);
		if (!ref.equals(first)) throw new IllegalArgumentException("copied address must use the earliest complete number in its owner");
	}

	private static void validateOptionalRef(String caption, Range ref,
			int windowStart, int windowEnd) {
		if (ref != null) {
			slice(caption, ref, windowStart, windowEnd);
		}
	}

	private static void validateRefs(String caption, List<Range> refs,
			int windowStart, int windowEnd) {
		int previous = -1;
		Set<Range> distinct = new HashSet<>();
		for (Range ref : refs) {
			if (ref.startCodePoint() < previous || !distinct.add(ref)) {
				throw new IllegalArgumentException("cached evidence refs must be ordered and distinct");
			}
			slice(caption, ref, windowStart, windowEnd);
			previous = ref.startCodePoint();
		}
	}

	private static String requireContained(String caption, Range ref, String value,
			int windowStart, int windowEnd) {
		String quote = slice(caption, ref, windowStart, windowEnd);
		if (!trimContractWhitespace(quote).contains(value)) {
			throw new IllegalArgumentException("cached value is absent from its Caption locator");
		}
		return quote;
	}

	private static String slice(String caption, Range ref,
			int windowStart, int windowEnd) {
		if (ref.startCodePoint() < windowStart || ref.endCodePoint() > windowEnd) {
			throw new IllegalArgumentException("cached locator crosses its approved Caption window");
		}
		return codePointSlice(caption,
				ref.startCodePoint(), ref.endCodePoint());
	}

	private static <T> void validateOrderedDistinct(List<T> values,
			Function<T, Integer> offset, Function<T, String> duplicateKey) {
		int previous = -1;
		Set<String> distinct = new HashSet<>();
		for (T value : values) {
			int current = offset.apply(value);
			if (current < previous || !distinct.add(duplicateKey.apply(value))) {
				throw new IllegalArgumentException("cached array order or duplicate key is invalid");
			}
			previous = current;
		}
	}

	private static void validateDescriptiveText(String text,
			Identity identity) {
		if (!descriptiveText(text, identity)) {
			throw new IllegalArgumentException("cached descriptive value violates field rules");
		}
	}

	private static void validateDescriptiveRange(String caption, String value, Range ref, Identity identity,
			Bounds owner, List<String> allPlaceNames) {
		requireCopied(caption, ref, value, 0, codePointLength(caption));
		String placeName = identity.placeName().isPresent() ? identity.placeName().value() : null;
		java.util.function.Predicate<Range> allowed = candidate -> (owner.contains(candidate)
				|| selfIdentifyingScope(caption, candidate, placeName, allPlaceNames))
				&& List.of(identity.placeName(), identity.branchHint(), identity.regionHint(), identity.addressHint()).stream()
						.filter(Field::isPresent).noneMatch(field -> candidate.startCodePoint() >= field.evidenceRef().startCodePoint()
								&& candidate.endCodePoint() <= field.evidenceRef().endCodePoint());
		Range first = copiedCandidates(caption, value, value).stream().filter(allowed).findFirst().orElse(null);
		if (!ref.equals(first)) throw new IllegalArgumentException("descriptive item must use its earliest non-identity value span");
	}

	public static boolean isAddressText(String text) { return addressLine(text); }

	private static boolean descriptiveText(String text, Identity identity) {
		return descriptiveEvidence(text, identityValues(identity));
	}

	private static List<String> identityValues(Identity identity) {
		return List.of(identity.placeName(), identity.branchHint(), identity.regionHint(), identity.addressHint())
				.stream().filter(Field::isPresent).map(Field::value).toList();
	}

	public static boolean descriptiveEvidence(String text, List<String> identityValues) {
		return groundedInformation(text, identityValues, true)
				&& Pattern.compile("[가-힣A-Za-z]{2,}").matcher(text).find();
	}

	/** A menu/product/amenity may be a valid one-code-point noun such as `티`. */
	public static boolean mentionedItemEvidence(String text, List<String> identityValues) {
		return groundedInformation(text, identityValues, false)
				&& Pattern.compile("[가-힣A-Za-z0-9]").matcher(text).find();
	}

	private static boolean groundedInformation(
			String text, List<String> identityValues, boolean rejectGenericText) {
		if (text == null || text.isBlank()) return false;
		String descriptive = text;
		for (String identity : identityValues) descriptive = descriptive.replace(identity, " ");
		descriptive = CONTACT_OR_URL.matcher(descriptive).replaceAll(" ").replace("📍", " ").strip();
		String normalized = normalizeCompact(descriptive);
		return !normalized.isEmpty()
				&& (!rejectGenericText || !GENERIC_DESCRIPTIVE_TEXT.contains(normalized.toLowerCase(Locale.ROOT)))
				&& !containsAny(descriptive, CTA_TOKENS) && !addressLine(descriptive)
				&& !isBusinessHoursExpression(descriptive, descriptive) && !STANDALONE_TIME_TOKEN.matcher(normalized).matches();
	}

	/** Reject only obvious predicate fragments; model-owned descriptions remain in the summary. */
	public static boolean keywordPhrase(String text) {
		if (text == null || text.isBlank()) return false;
		String normalized = trimContractWhitespace(text);
		return !KOREAN_KEYWORD_CLAUSE_ENDING.matcher(normalized).matches()
				&& !KOREAN_MULTIWORD_PREDICATE_ENDING.matcher(normalized).matches()
				&& !KOREAN_STANDALONE_PREDICATE_WORD.matcher(normalized).matches();
	}

	private static boolean isBusinessHoursExpression(String text, String evidenceQuote) {
		if (!BUSINESS_HOURS_EXPRESSION.matcher(text).find()) {
			return false;
		}
		String evidence = normalizeCompact(evidenceQuote);
		return containsAny(evidence, OPERATING_CONTEXT_TOKENS)
				|| !containsAny(evidence, NON_OPERATING_DURATION_TOKENS);
	}

	public static boolean titleContentSupported(String title, List<String> evidenceQuotes) {
		return !TITLE_SUPERLATIVE.matcher(title).find() && providerPredicatesSupported(title, evidenceQuotes);
	}

	private static boolean identityOnlyRange(String caption, Range ref, Identity identity) {
		return List.of(identity.placeName(), identity.branchHint(), identity.regionHint(), identity.addressHint())
				.stream().filter(Field::isPresent).anyMatch(field ->
						identityOnlySummaryRange(caption, ref, field.evidenceRef()));
	}

	/** A known identity occurrence plus only a copula is not descriptive summary support. */
	public static boolean identityOnlySummaryRange(String caption, Range quote, Range identity) {
		if (quote.startCodePoint() >= identity.startCodePoint()
				&& quote.endCodePoint() <= identity.endCodePoint()) return true;
		if (quote.startCodePoint() > identity.startCodePoint()
				|| quote.endCodePoint() < identity.endCodePoint()) return false;
		String prefix = trimContractWhitespace(codePointSlice(caption, quote.startCodePoint(), identity.startCodePoint()));
		String suffix = trimContractWhitespace(codePointSlice(caption, identity.endCodePoint(), quote.endCodePoint()));
		return (prefix.isEmpty() || prefix.matches("(?:📍|(?:상호|상호명|장소|매장명|가게)[\\t ]*[:：])"))
				&& suffix.matches("(?:이에요|예요|입니다|이네요|네요|이죠|죠|이랍니다|랍니다)[.!?。！？~]*");
	}

	private static boolean providerPredicatesSupported(
			String summary, List<String> evidenceQuotes) {
		String evidence = String.join(" ", evidenceQuotes);
		return predicateSupported(summary, evidence, "판매", "판매")
				&& predicateSupported(summary, evidence, "제공", "제공")
				&& predicateSupported(summary, evidence, "선보", "선보")
				&& predicateSupported(summary, evidence, "운영", "운영")
				&& predicateSupported(summary, evidence, "유명", "유명")
				&& predicateSupported(summary, evidence, "추천", "추천");
	}

	private static boolean predicateSupported(
			String summary, String evidence, String summaryToken, String evidenceToken) {
		return !summary.contains(summaryToken) || evidence.contains(evidenceToken);
	}

	private static boolean genericOnlyTitle(String value) {
		String normalized = normalizeCompact(value)
				.toLowerCase(Locale.ROOT)
				.replace("모음집", "")
				.replace("모음", "")
				.replace("리스트", "")
				.strip();
		return normalized.isEmpty() || GENERIC_DESCRIPTIVE_TEXT.contains(normalized);
	}

	private static boolean isGenericDescriptiveText(String text) {
		return GENERIC_DESCRIPTIVE_TEXT.contains(
				normalizeCompact(text).toLowerCase(Locale.ROOT));
	}

	private static boolean isStructuralSharedClaim(
			String text, Field collectionRegion) {
		String normalized = normalizeCompact(text);
		if (parseDeclaredPlaceCount(normalized).isPresent()
				|| KOREAN_PLACE_COUNT_ONLY.matcher(normalized).matches()) {
			return true;
		}
		if (!collectionRegion.isPresent()) {
			return false;
		}
		String region = normalizeCompact(collectionRegion.value());
		return normalized.equals(region)
				|| normalized.matches(Pattern.quote(region)
						+ "(?:은|는|이|가|을|를|에|에서|의|와|과|로|으로|도|만|"
						+ "에는|에선|에서는|엔|지역|일대)");
	}

	public static boolean addressShape(String text) {
		return text != null && Pattern.compile("(?:^|[ ,/·])(?:[가-힣0-9]+(?:대로|로|길|동|리)|[가-힣]+[0-9]+가)\\s+[0-9]+(?:-[0-9]+)?(?:$|[ ,/·])")
				.matcher(normalizeCompact(text)).find();
	}

	private static boolean endsWithAnyOf(String token, String suffixes) {
		return suffixes.indexOf(token.charAt(token.length() - 1)) >= 0;
	}

	private static boolean validSummaryText(String value) {
		return validText(value, 600)
				&& value.equals(trimContractWhitespace(value))
				&& SUMMARY_STYLE.matcher(value).matches()
				&& !containsForbiddenPresentationCodePoint(value)
				&& !FIRST_PERSON.matcher(value).find();
	}

	private static boolean validPresentationText(String value, int maximumBytes) {
		return validText(value, maximumBytes)
				&& value.equals(trimContractWhitespace(value))
				&& !value.contains("\n") && !value.contains("\r")
				&& !containsForbiddenPresentationCodePoint(value);
	}

	private static boolean validText(String value, int maximumBytes) {
		try {
			requireWellFormedUnicode(value, "cached value");
			return value.indexOf('\u0000') < 0
					&& !trimContractWhitespace(value).isEmpty()
					&& value.getBytes(StandardCharsets.UTF_8).length <= maximumBytes;
		}
		catch (IllegalArgumentException exception) {
			return false;
		}
	}

	private static boolean containsForbiddenPresentationCodePoint(String value) {
		if (value.indexOf('#') >= 0) {
			return true;
		}
		for (int index = 0; index < value.length(); ) {
			int codePoint = value.codePointAt(index);
			index += Character.charCount(codePoint);
			int type = Character.getType(codePoint);
			if (type == Character.CONTROL || type == Character.FORMAT
					|| type == Character.OTHER_SYMBOL) {
				return true;
			}
		}
		return false;
	}

	private static boolean containsAny(String value, List<String> tokens) {
		return tokens.stream().anyMatch(value::contains);
	}

	/** All exact value spans proved by a submitted exact quote; no normalization or fuzzy lookup. */
	public static List<Range> copiedCandidates(String caption, String value, String quote) {
		if (!validText(value, 512) || !value.equals(trimContractWhitespace(value)) || !validText(quote, 1_024)
				|| !trimContractWhitespace(quote).contains(value)) {
			return List.of();
		}
		List<Range> result = new java.util.ArrayList<>();
		int nextQuote = caption.indexOf(quote);
		int latestQuote = -1;
		int previousUtf16 = 0;
		int startCodePoint = 0;
		for (int valueStart = caption.indexOf(value); valueStart >= 0;
				valueStart = caption.indexOf(value, valueStart + 1)) {
			while (nextQuote >= 0 && nextQuote <= valueStart) {
				latestQuote = nextQuote;
				nextQuote = caption.indexOf(quote, nextQuote + 1);
			}
			startCodePoint += caption.codePointCount(previousUtf16, valueStart);
			previousUtf16 = valueStart;
			if (latestQuote >= 0 && valueStart + value.length() <= latestQuote + quote.length())
				result.add(new Range(startCodePoint, startCodePoint + codePointLength(value)));
		}
		return List.copyOf(result);
	}

	/** Exact named spans outside occurrences already grounded as incidental mentions. */
	public static List<Range> copiedNameCandidates(String caption, String value, String quote, List<Bounds> incidentalScopes) {
		return copiedCandidates(caption, value, quote).stream()
				.filter(range -> incidentalScopes.stream().noneMatch(scope -> scope.contains(range))).toList();
	}

	/** Exact address spans that do not quote only part of a building number. */
	public static List<Range> copiedAddressCandidates(String caption, String value, String quote) {
		return copiedCandidates(caption, value, quote).stream()
				.filter(range -> completeAddressNumbers(caption, value, range)).toList();
	}

	public static Range copiedAddressWithin(String caption, String value, String quote, Bounds owner) {
		if (copiedAddressCandidates(caption, value, quote).stream().noneMatch(owner::contains)) return null;
		return copiedAddressCandidates(caption, value, value).stream().filter(owner::contains).findFirst().orElse(null);
	}

	private static boolean completeAddressNumbers(String caption, String value, Range range) {
		int start = caption.offsetByCodePoints(0, range.startCodePoint());
		if (Character.isDigit(value.codePointAt(0)) && start > 0 && Character.isDigit(caption.codePointBefore(start))) {
			return false;
		}
		if (!Character.isDigit(value.codePointBefore(value.length()))) return true;
		int end = caption.offsetByCodePoints(start, range.endCodePoint() - range.startCodePoint());
		return end == caption.length() || (!Character.isDigit(caption.codePointAt(end))
				&& !ADDRESS_NUMBER_SUFFIX.matcher(caption).region(end, caption.length()).lookingAt());
	}

	/** Maps number formatting for collision checks while keeping exact Caption evidence intact. */
	public static String normalizeObservedAddressNumbers(String address) {
		if (address == null) return null;
		StringBuilder numbers = new StringBuilder(address.length());
		address.codePoints().forEach(cp -> {
			if (Character.isDigit(cp)) numbers.append(Character.forDigit(Character.digit(cp, 10), 10));
			else numbers.appendCodePoint(cp);
		});
		return ADDRESS_SUBNUMBER_SEPARATOR.matcher(numbers).replaceAll("-");
	}

	/** First proved value within this owner. Raw quote edges are deliberately not the owner edges. */
	public static Range copiedWithin(String caption, String value, String quote, Bounds owner) {
		if (copiedCandidates(caption, value, quote).stream().noneMatch(owner::contains)) return null;
		return copiedCandidates(caption, value, value).stream().filter(owner::contains).findFirst().orElse(null);
	}

	public enum NameAnchorRole { EXPLICIT_NAME_HEADER, LOCATION_PIN_TOKEN, OTHER }

	/** Distinguish an explicit name header from an incidental token in a nested location pin. */
	public static NameAnchorRole nameAnchorRole(String caption, Range name) {
		int start = caption.offsetByCodePoints(0, name.startCodePoint());
		int finish = caption.offsetByCodePoints(0, name.endCodePoint());
		int lineStart = Math.max(caption.lastIndexOf('\n', start - 1), caption.lastIndexOf('\u2800', start - 1)) + 1;
		int lineEnd = caption.indexOf('\n', start);
		if (lineEnd < 0) lineEnd = caption.length();
		if (finish > lineEnd) return NameAnchorRole.OTHER;
		String line = caption.substring(lineStart, lineEnd);
		if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
		String value = caption.substring(start, finish);
		if (line.stripLeading().startsWith("☕") && caption.substring(lineStart, start).strip().matches("☕️?"))
			return NameAnchorRole.EXPLICIT_NAME_HEADER;
		Matcher numbered = NUMBER_HEADER.matcher(line);
		if (numbered.matches()
				&& !addressLine(numbered.group(3))) return NameAnchorRole.EXPLICIT_NAME_HEADER;
		Matcher explicit = PLACE_HEADER.matcher(line);
		if (!explicit.matches() || addressLine(explicit.group(1))) return NameAnchorRole.OTHER;
		if (line.matches("^[\\t ]*📍.*") && LOCATION_ONLY.matcher(explicit.group(1)).matches()) {
			return trimContractWhitespace(explicit.group(1)).equals(value)
					? NameAnchorRole.EXPLICIT_NAME_HEADER : NameAnchorRole.LOCATION_PIN_TOKEN;
		}
		return NameAnchorRole.EXPLICIT_NAME_HEADER;
	}

	public enum HintKind { BRANCH, REGION, ADDRESS, CONTEXT }

	public record Bounds(int start, int end) {
		public Bounds {
			if (start < 0 || end < start) throw new IllegalArgumentException("invalid ownership window");
		}
		public boolean contains(Range range) {
			return range.startCodePoint() >= start && range.endCodePoint() <= end;
		}
	}

	/** Immutable, Caption-derived entry windows plus the persisted-count single-place gate. */
	public record Layout(List<Range> names, List<Bounds> entries, List<Integer> fences, List<Integer> nextStarts, int captionEnd, boolean single) {
		public Layout {
			names = List.copyOf(names);
			entries = List.copyOf(entries);
			fences = List.copyOf(fences);
			nextStarts = List.copyOf(nextStarts);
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
			if (single) return new Bounds(0, captionEnd);
			Bounds entry = entry(index);
			if (entry != null) return entry;
			Range name = names.get(index);
			int previous = previousFence(name.startCodePoint(), index == 0 ? 0 : names.get(index - 1).endCodePoint());
			int next = nextFence(names.get(index).startCodePoint(), nextStarts.get(index));
			return new Bounds(Math.min(kind == HintKind.REGION ? previous : name.startCodePoint(), next), next);
		}
		public Bounds descriptionWindow(int index) {
			if (single) return new Bounds(0, captionEnd);
			Bounds entry = entry(index);
			if (entry != null) return entry;
			int next = nextFence(names.get(index).startCodePoint(), nextStarts.get(index));
			return new Bounds(names.get(index).startCodePoint(), names.get(index).startCodePoint());
		}
	}

	private static final Pattern NUMBER_HEADER = Pattern.compile(
			"^[\\t ]*(?:([①②③④⑤⑥⑦⑧⑨⑩➊➋➌➍➎➏➐➑➒➓❶❷❸❹❺❻❼❽❾❿])|([1-9][0-9]?)[.)、:])[\\t ]*([^\\r\\n\\u0085\\u2028\\u2029]+)\\z");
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

	/** Successor entry segmentation. Offsets always refer to the unchanged source. */
	public static Layout layout(String caption, List<Range> names,
			int rawPlaceItemCount, int namedPlaceCount, int duplicatePlaceCount) {
		return layout(caption, names, rawPlaceItemCount, namedPlaceCount, duplicatePlaceCount,
                block -> names.stream().filter(block::contains).count());
    }

    /** Provisional assignment can count source claims without treating repeated mentions as extra places. */
	public static Layout layout(String caption, List<Range> names, int rawPlaceItemCount,
            int namedPlaceCount, int duplicatePlaceCount, java.util.function.ToLongFunction<Bounds> identityCount) {
        int end = codePointLength(caption);
		List<Header> headings = new java.util.ArrayList<>();
		Matcher lines = Pattern.compile("(?:^|(?<=\\n)|(?<=\\u2800))[^\\n\\u2800]*").matcher(caption);
		while (lines.find()) {
			String line = lines.group().strip();
			int start = caption.codePointCount(0, lines.start());
			int finish = caption.codePointCount(0, lines.end());
			Matcher numbered = NUMBER_HEADER.matcher(line);
			Matcher explicit = PLACE_HEADER.matcher(line);
			if (numbered.matches() && !CLOCK_LINE_PREFIX.matcher(line).find()) {
				String token = numbered.group(1);
				int ordinal = token == null ? Integer.parseInt(numbered.group(2)) : circledOrdinal(token);
				headings.add(new Header(start, finish, numbered.group(3), ordinal, "number", false, -1));
			}
			else if (line.startsWith("☕")) {
				boolean groundedName = names.stream().anyMatch(name -> name.startCodePoint() >= start
						&& name.endCodePoint() <= finish);
				if (groundedName || !ACCOUNT_ONLY_COFFEE_LINE.matcher(line).find()) {
					headings.add(new Header(start, finish, line, 0, "coffee", false, -1));
				}
			}
			else if (explicit.matches() && !addressLine(explicit.group(1)))
				headings.add(new Header(start, finish, explicit.group(1), 0, "label", false, -1));
		}
		List<Header> numbers = headings.stream().filter(h -> h.ordinal() > 0).toList();
		boolean consecutive = true;
		for (int index = 0; index < numbers.size(); index++)
			if (numbers.get(index).ordinal() != index + 1) consecutive = false;
		List<Bounds> entries = new java.util.ArrayList<>();
		List<Integer> fences = new java.util.ArrayList<>();
		boolean unresolved = false;
		for (int index = 0; index < headings.size(); index++) {
			Header heading = headings.get(index);
			int next = index + 1 < headings.size() ? headings.get(index + 1).start() : end;
			String block = codePointSlice(caption, heading.start(), next);
			boolean grounded = names.stream().anyMatch(n -> n.startCodePoint() >= heading.start()
					&& n.endCodePoint() <= heading.end());
			boolean location = LOCATION_CONTEXT.matcher(block).find() || block.contains("📍");
			long identities = identityCount.applyAsLong(new Bounds(heading.start(), next));
			boolean accepted = grounded && identities == 1 && location && (heading.ordinal() == 0 || consecutive);
			fences.add(heading.start());
			if (accepted) entries.add(new Bounds(heading.start(), next));
			else unresolved = true;
		}
		// A blank paragraph can prove before-name ownership only when it has one identity.
		Matcher breaks = Pattern.compile("\\r?\\n[\\t \\r]*\\n|\\u2800").matcher(caption);
        List<int[]> paragraphs = new java.util.ArrayList<>();
        int paragraphStart = 0;
        while (breaks.find()) { paragraphs.add(new int[]{paragraphStart, breaks.start()}); paragraphStart = breaks.end(); }
        paragraphs.add(new int[]{paragraphStart, caption.length()});
        for (int[] paragraph : paragraphs) {
            if (paragraph[0] == paragraph[1]) continue;
            Bounds block = new Bounds(caption.codePointCount(0, paragraph[0]), caption.codePointCount(0, paragraph[1]));
            long identities = identityCount.applyAsLong(block);
            String text = caption.substring(paragraph[0], paragraph[1]);
            if (identities == 1 && entries.stream().noneMatch(e -> e.start() < block.end() && e.end() > block.start())
                    && (text.contains("📍") || text.matches("(?s).*@[A-Za-z0-9_.]+.*"))) entries.add(block);
        }
		entries.sort(java.util.Comparator.comparingInt(Bounds::start));
		boolean single = !unresolved && names.size() == 1 && rawPlaceItemCount == namedPlaceCount
				&& namedPlaceCount - duplicatePlaceCount == 1;
		Matcher counts = DECLARED_PLACE_COUNT_TOKEN.matcher(caption);
		while (counts.find()) if (Integer.parseInt(counts.group(1)) >= 2) single = false;
		return new Layout(names, entries, fences, localEnds(caption, names), end, single);
	}

	/** Allows an out-of-entry summary only when its exact quote names one unique accepted place. */
	public static boolean selfIdentifiesOnly(
			String quote, String placeName, List<String> allPlaceNames) {
		if (quote == null || placeName == null || allPlaceNames == null
				|| !quote.contains(placeName)) return false;
		String current = duplicateKeyPart(placeName);
		long sameIdentityCount = allPlaceNames.stream()
				.filter(Objects::nonNull)
				.map(SourceCaptionOwnershipV2::duplicateKeyPart)
				.filter(current::equals)
				.count();
		if (sameIdentityCount != 1 || !descriptiveEvidence(quote, List.of(placeName))) return false;
		return allPlaceNames.stream()
				.filter(Objects::nonNull)
				.filter(other -> !duplicateKeyPart(other).equals(current))
				.noneMatch(quote::contains);
	}

	/**
	 * Allows a detail outside a numbered block only when its own source line names exactly one
	 * accepted place. A line that mentions both A and B remains ineligible for either entry.
	 */
	public static boolean selfIdentifyingScope(
			String caption, Range detail, String placeName, List<String> allPlaceNames) {
		if (caption == null || detail == null || detail.startCodePoint() < 0
				|| detail.endCodePoint() > codePointLength(caption)
				|| detail.startCodePoint() >= detail.endCodePoint()) return false;
		int startChar = caption.offsetByCodePoints(0, detail.startCodePoint());
		int endChar = caption.offsetByCodePoints(0, detail.endCodePoint());
		int lineStart = caption.lastIndexOf('\n', Math.max(0, startChar - 1)) + 1;
		int lineEnd = caption.indexOf('\n', endChar);
		if (lineEnd < 0) lineEnd = caption.length();
		return selfIdentifiesOnly(caption.substring(lineStart, lineEnd), placeName, allPlaceNames);
	}

	private static int circledOrdinal(String token) {
		for (String alphabet : List.of("①②③④⑤⑥⑦⑧⑨⑩", "➊➋➌➍➎➏➐➑➒➓", "❶❷❸❹❺❻❼❽❾❿")) {
			int index = alphabet.indexOf(token);
			if (index >= 0) return index + 1;
		}
		return 0;
	}

	private static List<Integer> localEnds(String caption, List<Range> names) {
		List<Integer> ends = new java.util.ArrayList<>();
		for (int index = 0; index < names.size(); index++) {
			int end = index + 1 == names.size() ? codePointLength(caption) : names.get(index + 1).startCodePoint();
			ends.add(end);
		}
		return List.copyOf(ends);
	}

	private record Header(int start, int end, String text, int ordinal, String marker, boolean nonPlaceList, int menuGroup) {
		@Override public String toString() { return "Header[content=<redacted>]"; }
	}

	public static boolean validBranch(String caption, String value, Range ref, Range name) {
		if (ref.startCodePoint() >= name.startCodePoint() && ref.endCodePoint() <= name.endCodePoint())
			return true;
		// A road-name prefix alone is not an explicitly written branch.
		String suffix = codePointSlice(caption, ref.endCodePoint(), codePointLength(caption));
		return !suffix.startsWith("로") && !suffix.startsWith("길");
	}

	private record NameRange(int start, int end) {
	}

	private static OptionalInt parseDeclaredPlaceCount(String quote) {
		Matcher matcher = DECLARED_PLACE_COUNT_TOKEN.matcher(quote);
		if (!matcher.find()) {
			return OptionalInt.empty();
		}
		int count = Integer.parseInt(matcher.group(1));
		return matcher.find() ? OptionalInt.empty() : OptionalInt.of(count);
	}

	private static String requireWellFormedUnicode(String value, String field) {
		if (value == null) {
			throw new IllegalArgumentException(field + " must be present");
		}
		for (int index = 0; index < value.length(); ) {
			char current = value.charAt(index);
			if (Character.isHighSurrogate(current)) {
				if (index + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(index + 1))) {
					throw new IllegalArgumentException(field + " must be well-formed Unicode");
				}
				index += 2;
				continue;
			}
			if (Character.isLowSurrogate(current)) {
				throw new IllegalArgumentException(field + " must be well-formed Unicode");
			}
			index += 1;
		}
		return value;
	}

	private static String trimContractWhitespace(String value) {
		int start = 0;
		int end = value.length();
		while (start < end) {
			int codePoint = value.codePointAt(start);
			if (!isContractWhitespace(codePoint)) {
				break;
			}
			start += Character.charCount(codePoint);
		}
		while (end > start) {
			int codePoint = value.codePointBefore(end);
			if (!isContractWhitespace(codePoint)) {
				break;
			}
			end -= Character.charCount(codePoint);
		}
		return value.substring(start, end);
	}

	private static String normalizeCompact(String value) {
		String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
		StringBuilder compacted = new StringBuilder(normalized.length());
		boolean pendingSeparator = false;
		for (int index = 0; index < normalized.length(); ) {
			int codePoint = normalized.codePointAt(index);
			index += Character.charCount(codePoint);
			if (isContractWhitespace(codePoint)) {
				pendingSeparator = !compacted.isEmpty();
				continue;
			}
			if (pendingSeparator) {
				compacted.append(' ');
				pendingSeparator = false;
			}
			compacted.appendCodePoint(codePoint);
		}
		return compacted.toString();
	}

	private static String duplicateKeyPart(String value) {
		return normalizeCompact(value).toLowerCase(Locale.ROOT);
	}

	private static boolean isContractWhitespace(int codePoint) {
		return switch (codePoint) {
			case 0x0009, 0x000A, 0x000B, 0x000C, 0x000D, 0x0020,
					0x00A0, 0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF -> true;
			default -> codePoint >= 0x2000 && codePoint <= 0x200A;
		};
	}

	private static int codePointLength(String value) {
		return value.codePointCount(0, value.length());
	}

	private static String codePointSlice(String value, int startCodePoint, int endCodePoint) {
		if (startCodePoint < 0 || endCodePoint < startCodePoint) {
			throw new IllegalArgumentException("code point range must satisfy 0 <= start <= end");
		}
		if (endCodePoint > codePointLength(value)) {
			throw new IllegalArgumentException("code point range exceeds value length");
		}
		int startIndex = value.offsetByCodePoints(0, startCodePoint);
		int endIndex = value.offsetByCodePoints(startIndex, endCodePoint - startCodePoint);
		return value.substring(startIndex, endIndex);
	}

	private static OptionalInt lowestOccurrenceStart(String text, String quote) {
		if (quote.isEmpty()) {
			return OptionalInt.empty();
		}
		int utf16Index = text.indexOf(quote);
		if (utf16Index < 0) {
			return OptionalInt.empty();
		}
		return OptionalInt.of(text.codePointCount(0, utf16Index));
	}

	public record Range(int startCodePoint, int endCodePoint) {
		public Range {
			if (startCodePoint < 0 || endCodePoint <= startCodePoint) {
				throw new IllegalArgumentException("Caption range must be nonempty and nonnegative");
			}
		}
	}

	public record Field(String value, Range evidenceRef) {
		public Field {
			if ((value == null) != (evidenceRef == null)) {
				throw new IllegalArgumentException("value and range must be present together");
			}
		}

		public boolean isPresent() {
			return this.value != null;
		}

		@Override
		public String toString() {
			return "Field[content=<redacted>]";
		}
	}

	public record Count(Integer value, Range evidenceRef) {
	}

	public record Collection(Field regionText, Count declaredPlaceCount,
			Range multiPlaceIntentEvidence) {
		public Collection {
			Objects.requireNonNull(regionText, "regionText");
			Objects.requireNonNull(declaredPlaceCount, "declaredPlaceCount");
		}
	}

	public record Title(String value, List<Range> evidenceRefs) {
		public Title {
			evidenceRefs = List.copyOf(evidenceRefs);
		}

		@Override
		public String toString() {
			return "Title[content=<redacted>]";
		}
	}

	public record TypedText(String kind, String text, Range evidenceRef) {
		@Override
		public String toString() {
			return "TypedText[content=<redacted>]";
		}
	}

	public record TextEvidence(String text, Range evidenceRef) {
		@Override
		public String toString() {
			return "TextEvidence[content=<redacted>]";
		}
	}

	public record Presentation(Title title, List<TypedText> tags) {
		public Presentation {
			Objects.requireNonNull(title, "title");
			tags = List.copyOf(tags);
		}
	}

	public record Identity(Field placeName, Field branchHint, Field regionHint,
			Field addressHint, Field contextHint) {
		public Identity {
			Objects.requireNonNull(placeName, "placeName");
			Objects.requireNonNull(branchHint, "branchHint");
			Objects.requireNonNull(regionHint, "regionHint");
			Objects.requireNonNull(addressHint, "addressHint");
			Objects.requireNonNull(contextHint, "contextHint");
		}
	}

	public record Summary(String text, List<Range> evidenceRefs) {
		public Summary {
			evidenceRefs = List.copyOf(evidenceRefs);
		}

		@Override
		public String toString() {
			return "Summary[content=<redacted>]";
		}
	}

	public record Details(Summary summary, List<TextEvidence> keywords,
			List<TypedText> mentionedItems, List<TextEvidence> businessHours) {
		public Details {
			keywords = List.copyOf(keywords);
			mentionedItems = List.copyOf(mentionedItems);
			businessHours = List.copyOf(businessHours);
		}
	}

	public record Place(Identity identityContext, Details placeContext) {
		public Place {
			Objects.requireNonNull(identityContext, "identityContext");
			Objects.requireNonNull(placeContext, "placeContext");
		}
	}

	public record CaptionContext(Collection collectionContext, Presentation sourcePresentation,
			List<TypedText> sharedPlaceClaims, List<Place> placeContexts,
			int rawPlaceItemCount, int namedPlaceCount, int duplicatePlaceCount) {
		public CaptionContext {
			Objects.requireNonNull(collectionContext, "collectionContext");
			Objects.requireNonNull(sourcePresentation, "sourcePresentation");
			sharedPlaceClaims = List.copyOf(sharedPlaceClaims);
			placeContexts = List.copyOf(placeContexts);
		}
	}
}
