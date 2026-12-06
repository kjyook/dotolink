package com.pinpop.placeenrichment.domain.research;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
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

import com.pinpop.placeenrichment.domain.research.PlaceIdentityMatcher.Assessment;
import com.pinpop.placeenrichment.domain.research.PlaceIdentityMatcher.Strength;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Availability;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Citation;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Predicate;
import com.pinpop.placeenrichment.domain.research.ResearchFact.PriceBasis;
import com.pinpop.placeenrichment.domain.research.ResearchFact.PriceRange;
import com.pinpop.placeenrichment.domain.research.ResearchFact.RepresentativeMenu;
import com.pinpop.placeenrichment.domain.research.ResearchFact.SignatureFeature;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Value;

/** Bounded natural-Korean Search parser with field-local conflicts and stable caps. */
public final class GeneralResearchParser {

	private static final Set<String> MENU_LABELS = Set.of(
			"대표 메뉴", "시그니처 메뉴", "인기 메뉴", "베스트 메뉴");

	private static final Set<String> CATALOG_LABELS = Set.of(
			"메뉴", "전체메뉴", "전체 메뉴", "메뉴판", "메뉴 및 가격", "주문 메뉴", "대표 메뉴", "인기 메뉴", "시그니처 메뉴", "베스트 메뉴");

	private static final Pattern CATALOG_ITEM = Pattern.compile(
			"^([^:：|<>\\[\\]]{1,64}?)\\s+(?:[:：]\\s*)?([0-9][0-9,]*)(원)?"
					+ "(?:\\s*[-~–]\\s*([0-9][0-9,]*)(원)?)?$");

	private static final Pattern CATALOG_AMOUNT = Pattern.compile("^([0-9][0-9,]*)(원)?$");

	private static final Set<String> SIGNATURE_LABELS = Set.of(
			"대표 상품", "시그니처", "대표 특징", "특징", "체험", "클래스", "서비스");

	private static final Set<String> PRICE_LABELS = Set.of(
			"가격", "가격대", "1인 가격", "메뉴 가격");

	private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+)$");

	private static final Pattern TABLE = Pattern.compile("^\\|\\s*([^|]+?)\\s*\\|\\s*([^|]+?)\\s*\\|$");

	private static final Pattern KEY_VALUE = Pattern.compile(
			"^(?: {0,3}[-*+] )?([^:：]+?)\\s*[:：]\\s*(.+)$");

	private static final Pattern COPULAR = Pattern.compile(
			"^(?: {0,3}[-*+] )?(.+?)(?:은|는)\\s+(.+?)(?:입니다|이에요|예요|이다)$");

	private static final Pattern BULLET = Pattern.compile("^ {0,3}[-*+] (.+)$");

	private static final Pattern INDENTED_CODE_BULLET = Pattern.compile("^ {4,}[-*+] .+$");

	private static final Pattern PRICE = Pattern.compile(
			"^(?:(.+?)\\s*[:：]\\s*|(.+?)\\s+)?"
					+ "((?:[0-9][0-9,]*만?)원(?:대|부터| 이하)?|"
					+ "(?:[0-9][0-9,]*만?)원\\s*[~\\-]\\s*(?:[0-9][0-9,]*만?)원)$");

	private static final Pattern NATURAL_MENU = Pattern.compile(
			"^(?:[-*+]\\s*)?(.{1,64}?)(?:이|가|은|는)\\s*"
					+ "(?:가장\\s+)?(?:인기(?:다|있다|입니다|예요)|대표\\s*메뉴(?:다|입니다)|"
					+ "시그니처\\s*메뉴(?:다|입니다)?)[.!。]?$");

	private static final Pattern INTRODUCED_MENU = Pattern.compile(
			"^(?:(?:대표|인기|시그니처)\\s*)?메뉴(?:는|로는)\\s+(.+?)(?:입니다|이에요|예요|이다|다)[.!。]?$");

	private static final Pattern SPECIALTY_MENU = Pattern.compile(
			"^(.+?)\\s+전문점(?:입니다|이에요|이다)[.!。]?$");

	private static final Pattern NATURAL_FEATURE = Pattern.compile(
			"^(?:[-*+]\\s*)?(.{1,96}?)(?:을|를)\\s*"
					+ "(제공|판매|운영)(?:한다|합니다|하고\\s*있다|하고\\s*있습니다|해요)[.!。]?$");

	private static final Pattern NATURAL_PRICE = Pattern.compile(
			"^(?:[-*+]\\s*)?(.{1,64}?)(?:은|는|이|가)\\s*"
					+ "((?:[0-9][0-9,]*만?)원(?:대|부터|\\s*이하)?|"
					+ "(?:[0-9][0-9,]*만?)원\\s*[~\\-]\\s*(?:[0-9][0-9,]*만?)원)"
					+ "(?:이다|입니다|이에요|예요)[.!。]?$");

	private GeneralResearchParser() {
	}

	public static ParseResult parse(
			List<SearchSource> sources, String name, String preferredAddress) {
		return parse(sources, name, preferredAddress, null);
	}

	public static ParseResult parse(
			List<SearchSource> sources,
			String name,
			String roadAddress,
			String lotAddress) {
		Objects.requireNonNull(sources, "sources");
		List<Candidate> candidates = new ArrayList<>();
		boolean rejected = false;
		boolean truncated = false;
		boolean identityInsufficient = false;
		int rejectedCandidates = 0;
		int rejectedSources = 0;
		for (SearchSource source : sources) {
			SearchSourceText.Prepared prepared = SearchSourceText.prepare(
					source.rawMarkdown(), source.citation().sourceUrl(), name, source.citation().sourceTitle());
			String visibleText = prepared.text();
			String identityDocument = source.citation().sourceTitle() == null
					? visibleText
					: source.citation().sourceTitle() + "\n" + visibleText;
			ResearchText.Document document = ResearchText.document(identityDocument);
			rejected |= document.rejectedLine() || prepared.rejected();
			truncated |= document.truncatedLines() || prepared.truncated();
			Assessment identity = PlaceIdentityMatcher.assess(
					document, name, roadAddress, lotAddress);
			ParseAccumulator accumulator = parseSource(source, document, identity, name,
					roadAddress, lotAddress);
			candidates.addAll(accumulator.candidates());
			rejectedCandidates += accumulator.rejectedCandidateCount();
			if (document.rejectedLine() || prepared.rejected()
					|| accumulator.rejected()) {
				rejectedSources++;
			}
			rejected |= accumulator.rejected();
			identityInsufficient |= identity.strength() == Strength.NONE;
		}

		List<Candidate> deduped = dedupe(candidates);
		ConflictResult conflictResult = removeConflicts(deduped);
		CapResult capped = cap(conflictResult.candidates());
		List<ResearchFact> facts = capped.candidates().stream()
				.map(candidate -> new ResearchFact(candidate.value(), candidate.citations()))
				.toList();
		return new ParseResult(
				conflictResult.conflicted() ? Status.CONFLICTED
						: facts.isEmpty() ? Status.NOT_FOUND : Status.AVAILABLE,
				facts, !facts.isEmpty() && rejected, capped.dropped(), rejected, truncated,
				candidates.size() + rejectedCandidates, facts.size(), rejectedCandidates,
				identityInsufficient, candidates.size() - deduped.size(),
				deduped.size() - conflictResult.candidates().size(),
				conflictResult.candidates().size() - capped.candidates().size(), rejectedSources);
	}

	public record SearchSource(Citation citation, String rawMarkdown, int resultOrdinal) {

		public SearchSource {
			Objects.requireNonNull(citation, "citation");
			Objects.requireNonNull(rawMarkdown, "rawMarkdown");
			if (resultOrdinal < 0 || resultOrdinal > 4) {
				throw new IllegalArgumentException("resultOrdinal is outside its bound");
			}
		}
	}

	public record ParseResult(
			Status status,
			List<ResearchFact> facts,
			boolean validSubsetOnly,
			boolean capDropped,
			boolean localRejection,
			boolean boundedInputTruncated,
			int candidateCount,
			int acceptedCandidateCount,
			int rejectedCandidateCount,
			boolean identityInsufficient,
			int deduplicatedCandidateCount,
			int conflictRemovedCandidateCount,
			int capDroppedCandidateCount,
			int rejectedSourceCount) {

		public ParseResult {
			facts = List.copyOf(facts);
			if (candidateCount < 0 || acceptedCandidateCount < 0 || rejectedCandidateCount < 0) {
				throw new IllegalArgumentException("candidate counts must be nonnegative");
			}
		}
	}

	public enum Status {
		AVAILABLE, NOT_FOUND, CONFLICTED
	}

	private static ParseAccumulator parseSource(
			SearchSource source,
			ResearchText.Document document,
			Assessment identity,
			String targetName,
			String roadAddress,
			String lotAddress) {
		Strength strength = identity.strength();
		if (strength == Strength.NONE) {
			return new ParseAccumulator(List.of(), identity.explicitConflict());
		}
		if (targetName.matches(".*\\s+[^ ]+(?:본점|지점|점)$")
				&& !identity.branchMatched() && !identity.addressMatched()) {
			return new ParseAccumulator(List.of(), true);
		}
		List<Candidate> candidates = new ArrayList<>();
		boolean rejected = identity.explicitConflict();
		List<ResearchText.Line> lines = identity.explicitConflict()
				? targetScopedLines(document.lines(), targetName) : document.lines();
		if (lines.isEmpty()) {
			return new ParseAccumulator(List.of(), true);
		}
		if (identity.explicitConflict()) {
			Assessment scoped = PlaceIdentityMatcher.assess(
					new ResearchText.Document(lines, false, false), targetName, roadAddress, lotAddress);
			if (scoped.explicitConflict() || scoped.strength() == Strength.NONE) {
				return new ParseAccumulator(List.of(), true);
			}
			strength = scoped.strength();
		}
		int rejectedCandidates = addCatalog(candidates, source, lines, strength);
		rejected |= rejectedCandidates > 0;
		for (int index = 0; index < lines.size(); index++) {
			ResearchText.Line line = lines.get(index);
			String value = line.value();
			Matcher heading = HEADING.matcher(value);
			if (heading.matches()) {
				String label = heading.group(2).trim();
				if (knownLabel(label) && index + 1 < lines.size()) {
					int cursor = index + 1;
					boolean anyBullet = BULLET.matcher(lines.get(cursor).value()).matches();
					while (cursor < lines.size()) {
						String following = lines.get(cursor).value();
						Matcher bullet = BULLET.matcher(following);
						if (anyBullet && !bullet.matches()) {
							break;
						}
						if (!anyBullet && (HEADING.matcher(following).matches()
								|| bullet.matches()
								|| INDENTED_CODE_BULLET.matcher(following).matches())) {
							break;
						}
						String item = anyBullet ? bullet.group(1) : following;
						TokenResult result = addTokens(
								candidates, source, label, item, lines.get(cursor).ordinal(),
								strength);
						rejected |= result.rejected();
						rejectedCandidates += result.rejectedCount();
						boolean parkingRejected = addParking(candidates, source, following,
								lines.get(cursor).ordinal(), strength);
						rejected |= parkingRejected;
						rejectedCandidates += parkingRejected ? 1 : 0;
						cursor++;
						if (!anyBullet) {
							break;
						}
					}
					index = cursor - 1;
				}
			}
			else {
				LabeledValue labeled = labeled(value);
				if (labeled != null && knownLabel(labeled.label())) {
					TokenResult result = addTokens(candidates, source, labeled.label(),
							labeled.value(), line.ordinal(), strength);
					rejected |= result.rejected();
					rejectedCandidates += result.rejectedCount();
				}
			}
			boolean parkingRejected = addParking(candidates, source, value, line.ordinal(), strength);
			rejected |= parkingRejected;
			rejectedCandidates += parkingRejected ? 1 : 0;
			for (String sentence : SearchSourceText.SENTENCE_BREAK.split(value)) {
				int beforeNatural = candidates.size();
				NaturalResult natural = addNatural(
						candidates, source, sentence, line.ordinal(), strength, targetName);
				rejected |= natural.rejected();
				rejectedCandidates += natural.rejectedCount();
				if (candidates.size() == beforeNatural) {
					for (SignatureFeature observation : SourceObservation.fromLine(sentence, targetName)) {
						candidates.add(candidate(source, observation, line.ordinal(), 2));
					}
				}
			}
		}
		return new ParseAccumulator(List.copyOf(candidates), rejected, rejectedCandidates);
	}

	private static int addCatalog(List<Candidate> candidates, SearchSource source,
			List<ResearchText.Line> lines, Strength strength) {
		int rejected = 0;
		int remaining = 0;
		for (int index = 0; index < lines.size(); index++) {
			ResearchText.Line line = lines.get(index);
			String plain = catalogText(line.value());
			if (CATALOG_LABELS.contains(plain)) {
				remaining = 48;
				continue;
			}
			boolean quoted = line.value().stripLeading().startsWith(">");
			Matcher item = CATALOG_ITEM.matcher(plain);
			String subject;
			String amount;
			String maximum = null;
			boolean currency;
			boolean catalogItem = remaining > 0;
			if ((catalogItem || quoted) && item.matches()) {
				subject = item.group(1).trim();
				amount = item.group(2);
				maximum = item.group(4);
				currency = item.group(3) != null || item.group(5) != null;
			}
			else if (catalogItem && menuSubject(plain) && index + 1 < lines.size()
					&& CATALOG_AMOUNT.matcher(catalogText(lines.get(index + 1).value())).matches()) {
				Matcher next = CATALOG_AMOUNT.matcher(catalogText(lines.get(++index).value()));
				next.matches();
				subject = plain;
				amount = next.group(1);
				currency = next.group(2) != null;
			}
			else {
				remaining = 0;
				continue;
			}
			if (catalogItem) {
				remaining--;
			}
			if (!menuSubject(subject)) {
				continue;
			}
			try {
				// A menu catalogue identifies the item even when its currency is unstated.
				// An isolated quoted amount without an explicit currency is not price evidence.
				if (catalogItem || currency) {
					candidates.add(candidate(source, new RepresentativeMenu(subject), line.ordinal(), 0));
				}
				if (currency && strength == Strength.STRONG) {
					candidates.add(candidate(source, price("메뉴 가격", subject + ": "
							+ amount + "원" + (maximum == null ? "" : "~" + maximum + "원")), line.ordinal(), 1));
				}
			}
			catch (IllegalArgumentException exception) {
				rejected++;
			}
		}
		return rejected;
	}

	private static String catalogText(String value) {
		return stripMarkdown(value).replaceFirst("^[-*+]\\s+", "")
				.replaceFirst("^[0-9]+[.)]\\s*", "").trim();
	}

	private static boolean menuSubject(String value) {
		return !value.isBlank() && value.getBytes(StandardCharsets.UTF_8).length <= 128
				&& !excludedNaturalLine(value)
				&& !containsAny(value, "주차", "배송", "배달", "할인", "쿠폰", "택시", "합계", "총액", "결제",
						"입장", "요금", "비용", "대여", "수업", "합산", "주문금액", "주문 금액", "금액", "메뉴 이미지", "콜키지")
				&& !value.matches("^(?:총|총합|합|계|소계|합계)(?:\\s.*)?$")
				&& !value.matches(".*(?:[xX×*]\\s*[0-9]|[0-9]\\s*(?:개|잔|인분)|[.!?。]|[<>\\[\\]|]).*");
	}

	private static NaturalResult addNatural(
			List<Candidate> candidates,
			SearchSource source,
			String rawLine,
			int lineOrdinal,
			Strength strength,
			String targetName) {
		int rejected = 0;
		for (String segment : naturalSegments(rawLine)) {
			try {
				rejected += addNaturalSegment(
						candidates, source, segment, lineOrdinal, strength, targetName).rejectedCount();
			}
			catch (IllegalArgumentException unsupported) {
				// A typed-value bound rejects this candidate, not every result in the stage.
				rejected++;
			}
		}
		return new NaturalResult(rejected);
	}

	private static NaturalResult addNaturalSegment(
			List<Candidate> candidates,
			SearchSource source,
			String rawSegment,
			int lineOrdinal,
			Strength strength,
			String targetName) {
		String original = stripMarkdown(rawSegment);
		// Inspect the introduction too: removing a target subject must not erase a condition/history.
		if (excludedNaturalLine(original)) {
			return new NaturalResult(false);
		}
		String line = targetSentence(original, targetName);
		NaturalResult introduced = addIntroducedMenus(candidates, source, original,
				lineOrdinal, targetName);
		if (introduced != null) {
			return introduced;
		}
		Matcher menu = NATURAL_MENU.matcher(line);
		if (menu.matches()) {
			return addNaturalCandidate(candidates, source,
					new RepresentativeMenu(menu.group(1).trim()), lineOrdinal);
		}
		Matcher feature = NATURAL_FEATURE.matcher(line);
		if (feature.matches()) {
			Predicate predicate = "판매".equals(feature.group(2))
					? Predicate.SELLS : Predicate.OFFERS;
			return addNaturalCandidate(candidates, source,
					new SignatureFeature(feature.group(1).trim(), predicate), lineOrdinal);
		}
		Matcher price = NATURAL_PRICE.matcher(line);
		if (price.matches()) {
			if (strength != Strength.STRONG) {
				return new NaturalResult(true);
			}
			try {
				return addNaturalCandidate(candidates, source,
						price("메뉴 가격", price.group(1).trim() + ": " + price.group(2)),
						lineOrdinal);
			}
			catch (IllegalArgumentException exception) {
				return new NaturalResult(true);
			}
		}
		return new NaturalResult(false);
	}

	private static NaturalResult addIntroducedMenus(List<Candidate> candidates,
			SearchSource source, String original, int ordinal, String targetName) {
		int rejected = 0;
		boolean matched = false;
		for (String sentence : SearchSourceText.SENTENCE_BREAK.split(original)) {
			// Unlike a quoted review, a typed menu must not lose negation or another business subject.
			if (excludedNaturalLine(sentence) || sentence.matches(
					".*(?:않|아니|없|못|만약|과거|예전|이었|였|였던|비교|(?:두|첫)\\s*번째\\s*(?:공간|카페)|다른|옆|맞은편|본다면|라면|다면|…|\\.{2,}).*")) {
				continue;
			}
			String line = sentence.strip();
			if (line.startsWith(targetName + "의 메뉴")) {
				line = line.substring(targetName.length() + 1).strip();
			}
			// Strip only the explicit target subject, not arbitrary text preceding its mention.
			boolean targetSubject = line.startsWith(targetName + "는 ")
					|| line.startsWith(targetName + "은 ");
			if (targetSubject) {
				line = line.substring(targetName.length() + 1).strip();
			}
			Matcher menu = INTRODUCED_MENU.matcher(line);
			Matcher specialty = SPECIALTY_MENU.matcher(line);
			String items;
			if (menu.matches()) {
				items = menu.group(1);
			}
			else if (targetSubject && specialty.matches()) {
				items = specialty.group(1);
				// A leading location/brand clause can be dropped only before an explicit location phrase.
				Matcher location = Pattern.compile("^(?:[^,]+,\\s*)?[^,]+에\\s*(?:위치한|자리한|있는)\\s+(.+)$")
						.matcher(items);
				if (location.matches()) {
					items = location.group(1);
				}
			}
			else {
				continue;
			}
			matched = true;
			List<String> names = menuNames(items);
			if (names.isEmpty()) {
				rejected++;
				continue;
			}
			for (String rawName : names) {
				String name = rawName.strip();
				if (!menuSubject(name) || name.matches(
						".*(?:브랜드|공간|위치|상호|전문점|카페|제공|선보|번째|[은는을를]\\s|의\\s|입니다|이에요).*")) {
					rejected++;
					continue;
				}
				try {
					candidates.add(candidate(source, new RepresentativeMenu(name), ordinal, 0));
				}
				catch (IllegalArgumentException invalid) {
					rejected++;
				}
			}
		}
		return matched ? new NaturalResult(rejected) : null;
	}

	private static List<String> menuNames(String items) {
		List<String> names = new ArrayList<>();
		int depth = 0;
		int start = 0;
		for (int index = 0; index < items.length(); index++) {
			char character = items.charAt(index);
			if (character == '(') {
				if (++depth > 2) {
					return List.of();
				}
			}
			else if (character == ')') {
				if (--depth < 0) {
					return List.of();
				}
			}
			else if (depth == 0 && (character == ',' || character == '·' || character == '/'
					|| (character == '와' || character == '과' || character == '및')
							&& index + 1 < items.length() && Character.isWhitespace(items.charAt(index + 1)))) {
				names.add(items.substring(start, index));
				start = index + 1;
				if (names.size() >= 48) {
					return List.of();
				}
			}
		}
		if (depth != 0) {
			return List.of();
		}
		names.add(items.substring(start));
		return List.copyOf(names);
	}

	private static List<String> naturalSegments(String rawLine) {
		String value = rawLine.trim();
		if (value.length() < 2 || value.matches("[\\s|:—-]*")) {
			return List.of();
		}
		if (!value.startsWith("|") || !value.endsWith("|")) {
			return List.of(value);
		}
		return java.util.Arrays.stream(value.substring(1, value.length() - 1).split("\\|"))
				.map(String::trim)
				.filter(segment -> !segment.isEmpty()
						&& !segment.matches(":?-{3,}:?"))
				.toList();
	}

	private static List<ResearchText.Line> targetScopedLines(
			List<ResearchText.Line> lines, String targetName) {
		String target = identityText(targetName);
		if (target.isEmpty()) {
			return List.of();
		}
		LinkedHashSet<ResearchText.Line> selected = new LinkedHashSet<>();
		for (int index = 0; index < lines.size(); index++) {
			ResearchText.Line anchor = lines.get(index);
			if (!identityText(anchor.value()).contains(target)) {
				continue;
			}
			selected.add(anchor);
			boolean headingAnchor = HEADING.matcher(anchor.value()).matches();
			int previousOrdinal = anchor.ordinal();
			for (int cursor = index + 1; cursor < lines.size(); cursor++) {
				ResearchText.Line candidate = lines.get(cursor);
				if (!headingAnchor && candidate.ordinal() > previousOrdinal + 1) {
					break;
				}
				String heading = stripMarkdown(candidate.value());
				if (HEADING.matcher(candidate.value()).matches()
						&& !knownLabel(heading)) {
					break;
				}
				selected.add(candidate);
				previousOrdinal = candidate.ordinal();
			}
		}
		return List.copyOf(selected);
	}

	private static String targetSentence(String line, String targetName) {
		int index = line.indexOf(targetName);
		if (index < 0) {
			return line;
		}
		String suffix = line.substring(index + targetName.length())
				.replaceFirst("^(?:에서는|에는|에서|은|는)?\\s*(?::|：|-)?\\s*", "");
		return suffix.isEmpty() ? line : suffix;
	}

	private static String identityText(String value) {
		return value == null ? "" : value.replaceAll("[\\s#*_\\-·・_:：]", "");
	}

	private static NaturalResult addNaturalCandidate(
			List<Candidate> candidates,
			SearchSource source,
			Value value,
			int lineOrdinal) {
		try {
			candidates.add(candidate(source, value, lineOrdinal, 0));
			return new NaturalResult(false);
		}
		catch (IllegalArgumentException exception) {
			return new NaturalResult(true);
		}
	}

	private static String stripMarkdown(String value) {
		return value.replaceFirst("^\\s*(?:>\\s*)+", "")
				.replaceFirst("^#{1,6}\\s*", "")
				.replace("**", "").replace("__", "").trim();
	}

	private static boolean excludedNaturalLine(String value) {
		return value.endsWith("?") || containsAny(value,
				"여부", "문의", "확인 필요", "정보 없음", "미확인", "변동",
				"과거", "예전", "이전에는", "했었다", "였었다", "였지만",
				"것 같다", "듯하다", "아마", "예정", "경우", "라면", "다면",
				"가능하면", "할 경우", "까요", "인가요",
				"옆 가게", "옆가게", "다른 가게", "다른 지점", "맞은편", "인근 매장");
	}

	private static boolean addParking(
			List<Candidate> candidates,
			SearchSource source,
			String line,
			int lineOrdinal,
			Strength strength) {
		ParkingResult parking = parking(line, strength);
		if (parking.value() != null) {
			candidates.add(candidate(source, parking.value(), lineOrdinal, 0));
		}
		return parking.rejected();
	}

	private static TokenResult addTokens(
			List<Candidate> candidates,
			SearchSource source,
			String label,
			String rawValue,
			int lineOrdinal,
			Strength strength) {
		int rejected = 0;
		int tokenOrdinal = 0;
		for (String token : split(rawValue)) {
			try {
				Value value = value(label, token, strength);
				if (value != null) {
					candidates.add(candidate(source, value, lineOrdinal, tokenOrdinal));
				}
				else if (PRICE_LABELS.contains(label)) {
					rejected++;
				}
			}
			catch (IllegalArgumentException exception) {
				rejected++;
			}
			tokenOrdinal++;
		}
		return new TokenResult(rejected);
	}

	private static Value value(String label, String token, Strength strength) {
		String value = token.trim();
		if (value.isEmpty()) {
			return null;
		}
		if (MENU_LABELS.contains(label)) {
			return menuSubject(value) ? new RepresentativeMenu(value) : null;
		}
		if (SIGNATURE_LABELS.contains(label)) {
			Matcher natural = NATURAL_FEATURE.matcher(value);
			if (natural.matches()) {
				Predicate naturalPredicate = "판매".equals(natural.group(2))
						? Predicate.SELLS : Predicate.OFFERS;
				return new SignatureFeature(natural.group(1).trim(), naturalPredicate);
			}
			Predicate predicate = "대표 상품".equals(label) ? Predicate.SELLS
					: Set.of("체험", "클래스", "서비스").contains(label) ? Predicate.OFFERS
							: predicate(value);
			return new SignatureFeature(value, predicate);
		}
		if (PRICE_LABELS.contains(label) && strength == Strength.STRONG) {
			return price(label, value);
		}
		return null;
	}

	private static Predicate predicate(String value) {
		boolean sells = value.contains("판매");
		boolean offers = value.contains("제공");
		if (sells == offers) {
			return Predicate.HAS;
		}
		return sells ? Predicate.SELLS : Predicate.OFFERS;
	}

	private static PriceRange price(String label, String value) {
		Matcher matcher = PRICE.matcher(value);
		if (!matcher.matches()) {
			throw new IllegalArgumentException("price does not match the approved grammar");
		}
		String subject = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
		if (subject != null && !menuSubject(subject)) {
			throw new IllegalArgumentException("price subject is not an individual menu");
		}
		String price = matcher.group(3).replace(" ", "");
		PriceBasis basis = "1인 가격".equals(label) ? PriceBasis.PERSON
				: "메뉴 가격".equals(label) ? PriceBasis.ITEM : PriceBasis.UNKNOWN;
		if (price.matches(".+원[~-].+원")) {
			String[] bounds = price.split("원[~-]", -1);
			long minimum = amount(bounds[0]);
			long maximum = amount(bounds[1].substring(0, bounds[1].length() - 1));
			return new PriceRange("KRW", minimum, maximum, basis, subject);
		}
		String number = price.substring(0, price.indexOf("원"));
		long amount = amount(number);
		if (price.endsWith("원부터")) {
			return new PriceRange("KRW", amount, null, basis, subject);
		}
		if (price.endsWith("원이하")) {
			return new PriceRange("KRW", null, amount, basis, subject);
		}
		if (price.endsWith("원대")) {
			if (amount <= 0) {
				throw new IllegalArgumentException("zero price bucket is invalid");
			}
			long width = 1;
			for (long current = amount; current % 10 == 0; current /= 10) {
				width *= 10;
			}
			return new PriceRange("KRW", amount, Math.addExact(amount, width - 1), basis, subject);
		}
		return new PriceRange("KRW", amount, amount, basis, subject);
	}

	private static long amount(String input) {
		boolean man = input.endsWith("만");
		String decimal = man ? input.substring(0, input.length() - 1) : input;
		if (!decimal.matches("0|[1-9][0-9]*|[1-9][0-9]{0,2}(?:,[0-9]{3})+")) {
			throw new IllegalArgumentException("price amount is noncanonical");
		}
		long value = Long.parseLong(decimal.replace(",", ""));
		value = man ? Math.multiplyExact(value, 10_000) : value;
		if (value > 100_000_000) {
			throw new IllegalArgumentException("price exceeds the approved bound");
		}
		return value;
	}

	private static ParkingResult parking(String line, Strength strength) {
		String compact = stripMarkdown(line).replaceAll("\\s+", "");
		boolean positive = containsAny(line, "주차 가능", "주차장 있음", "무료 주차", "유료 주차",
				"주차할 수 있다", "주차할 수 있습니다")
				|| containsAny(compact, "주차가능", "주차장있음", "무료주차", "유료주차");
		boolean negative = containsAny(line, "주차 불가", "주차장 없음", "주차 공간 없음",
				"주차할 수 없다", "주차할 수 없습니다")
					|| containsAny(compact, "주차불가", "주차장없음", "주차공간없음");
		boolean uncertain = containsAny(line, "여부", "문의", "확인 필요", "정보 없음", "미확인", "변동");
		boolean excluded = excludedNaturalLine(stripMarkdown(line))
				|| containsAny(compact, "공영주차", "인근", "근처", "주변", "이용시", "이용하면", "가능하지", "불가아님", "불가하지", "아니", "안됨", "안돼", "않", "못");
		if (!positive && !negative) {
			return new ParkingResult(null, false);
		}
		if (strength != Strength.STRONG || positive == negative || uncertain || excluded) {
			return new ParkingResult(null, true);
		}
		return new ParkingResult(new ResearchFact.Parking(
				positive ? Availability.AVAILABLE : Availability.UNAVAILABLE), false);
	}

	private static LabeledValue labeled(String line) {
		Matcher table = TABLE.matcher(line);
		if (table.matches()) {
			return new LabeledValue(table.group(1).trim(), table.group(2).trim());
		}
		Matcher keyValue = KEY_VALUE.matcher(line);
		if (keyValue.matches()) {
			return new LabeledValue(keyValue.group(1).trim(), keyValue.group(2).trim());
		}
		Matcher copular = COPULAR.matcher(line);
		if (copular.matches()) {
			return new LabeledValue(copular.group(1).trim(), copular.group(2).trim());
		}
		return null;
	}

	private static List<String> split(String value) {
		List<String> tokens = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		for (int index = 0; index < value.length(); index++) {
			char character = value.charAt(index);
			boolean numericComma = character == ',' && index > 0 && index + 1 < value.length()
					&& Character.isDigit(value.charAt(index - 1))
					&& Character.isDigit(value.charAt(index + 1));
			if (!numericComma && (character == ',' || character == ';' || character == '·')) {
				if (!current.toString().trim().isEmpty()) {
					tokens.add(current.toString().trim());
				}
				current.setLength(0);
			}
			else {
				current.append(character);
			}
		}
		if (!current.toString().trim().isEmpty()) {
			tokens.add(current.toString().trim());
		}
		return tokens;
	}

	private static List<Candidate> dedupe(List<Candidate> candidates) {
		Map<Value, Candidate> byValue = new LinkedHashMap<>();
		for (Candidate candidate : candidates) {
			Candidate existing = byValue.get(candidate.value());
			if (existing == null) {
				byValue.put(candidate.value(), candidate);
				continue;
			}
			List<Citation> citations = mergeCitations(
					existing.citations(), candidate.citations().get(0));
			byValue.put(candidate.value(), existing.withCitations(citations));
		}
		return List.copyOf(byValue.values());
	}

	private static List<Citation> mergeCitations(
			List<Citation> existing, Citation addition) {
		LinkedHashSet<Citation> exact = new LinkedHashSet<>(existing);
		exact.add(addition);
		Map<String, List<Citation>> byHost = new LinkedHashMap<>();
		for (Citation citation : exact) {
			byHost.computeIfAbsent(citationHost(citation), ignored -> new ArrayList<>())
				.add(citation);
		}
		byHost.values().forEach(values -> values.sort(
				java.util.Comparator.comparing(GeneralResearchParser::citationDigest)));
		List<Citation> selected = new ArrayList<>();
		for (List<Citation> hostValues : byHost.values()) {
			selected.add(hostValues.get(0));
			if (selected.size() == 3) {
				return List.copyOf(selected);
			}
		}
		List<Citation> remaining = byHost.values().stream()
				.flatMap(List::stream)
				.filter(citation -> !selected.contains(citation))
				.sorted(java.util.Comparator.comparing(GeneralResearchParser::citationDigest))
				.toList();
		for (Citation citation : remaining) {
			selected.add(citation);
			if (selected.size() == 3) {
				break;
			}
		}
		return List.copyOf(selected);
	}

	private static String citationHost(Citation citation) {
		return CitationUrlCanonicalizer.canonicalize(citation.sourceUrl()).host();
	}

	static String citationDigest(Citation citation) {
		String canonical = "{\"observedAt\":" + jsonString(citation.observedAt().toString())
				+ ",\"publishedAt\":null"
				+ ",\"retrievalMethod\":" + jsonString(citation.retrievalMethod().name())
				+ ",\"sourceKind\":" + jsonString(citation.sourceKind().name())
				+ ",\"sourceTitle\":" + (citation.sourceTitle() == null
						? "null" : jsonString(citation.sourceTitle()))
				+ ",\"sourceUrl\":" + jsonString(citation.sourceUrl()) + "}";
		try {
			return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(canonical.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 must be available", exception);
		}
	}

	private static String jsonString(String value) {
		StringBuilder output = new StringBuilder("\"");
		for (int index = 0; index < value.length();) {
			int codePoint = value.codePointAt(index);
			if (codePoint == '"' || codePoint == '\\') {
				output.append('\\').appendCodePoint(codePoint);
			}
			else if (codePoint <= 0x1f) {
				output.append("\\u00")
						.append("0123456789abcdef".charAt(codePoint >>> 4))
						.append("0123456789abcdef".charAt(codePoint & 0xf));
			}
			else {
				output.appendCodePoint(codePoint);
			}
			index += Character.charCount(codePoint);
		}
		return output.append('"').toString();
	}

	private static ConflictResult removeConflicts(List<Candidate> candidates) {
		Set<Candidate> removed = new LinkedHashSet<>();
		List<Candidate> parking = candidates.stream()
				.filter(candidate -> candidate.value() instanceof ResearchFact.Parking).toList();
		if (parking.stream().map(candidate -> candidate.value()).distinct().count() > 1) {
			removed.addAll(parking);
		}
		Map<String, List<Candidate>> priceGroups = new LinkedHashMap<>();
		for (Candidate candidate : candidates) {
			if (candidate.value() instanceof PriceRange price) {
				String key = price.basis() + "\u0000" + Objects.toString(price.subject(), "GENERAL");
				priceGroups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(candidate);
			}
		}
		for (List<Candidate> group : priceGroups.values()) {
			for (int left = 0; left < group.size(); left++) {
				for (int right = left + 1; right < group.size(); right++) {
					if (!overlap((PriceRange) group.get(left).value(),
							(PriceRange) group.get(right).value())) {
						removed.addAll(group);
					}
				}
			}
		}
		return new ConflictResult(candidates.stream().filter(candidate -> !removed.contains(candidate))
				.toList(), !removed.isEmpty());
	}

	private static boolean overlap(PriceRange left, PriceRange right) {
		long leftMinimum = left.minimumKrw() == null ? 0 : left.minimumKrw();
		long leftMaximum = left.maximumKrw() == null ? 100_000_000 : left.maximumKrw();
		long rightMinimum = right.minimumKrw() == null ? 0 : right.minimumKrw();
		long rightMaximum = right.maximumKrw() == null ? 100_000_000 : right.maximumKrw();
		return leftMinimum <= rightMaximum && rightMinimum <= leftMaximum;
	}

	private static CapResult cap(List<Candidate> candidates) {
		Map<Type, List<Candidate>> byType = new EnumMap<>(Type.class);
		for (Candidate candidate : candidates) {
			byType.computeIfAbsent(type(candidate.value()), ignored -> new ArrayList<>()).add(candidate);
		}
		List<Candidate> output = new ArrayList<>();
		boolean dropped = false;
		for (Type type : Type.values()) {
			List<Candidate> values = byType.getOrDefault(type, List.of());
			List<Candidate> selected = roundRobin(values, type.cap());
			output.addAll(selected);
			dropped |= selected.size() < values.size();
		}
		return new CapResult(List.copyOf(output), dropped);
	}

	private static List<Candidate> roundRobin(List<Candidate> candidates, int cap) {
		Map<String, ArrayDeque<Candidate>> byHost = new LinkedHashMap<>();
		candidates.stream().sorted(Candidate.ORDER).forEach(candidate -> {
			String bucket = candidate.value() instanceof SignatureFeature feature
					&& SourceObservation.isObservation(feature)
							? candidate.host() + "\u0000" + candidate.resultOrdinal() : candidate.host();
			byHost.computeIfAbsent(bucket, ignored -> new ArrayDeque<>()).add(candidate);
		});
		List<Candidate> output = new ArrayList<>();
		while (output.size() < cap) {
			boolean added = false;
			for (ArrayDeque<Candidate> bucket : byHost.values()) {
				Candidate candidate = bucket.poll();
				if (candidate != null) {
					output.add(candidate);
					added = true;
					if (output.size() == cap) {
						break;
					}
				}
			}
			if (!added) {
				break;
			}
		}
		return output;
	}

	private static Candidate candidate(
			SearchSource source, Value value, int lineOrdinal, int tokenOrdinal) {
		return new Candidate(value, List.of(source.citation()), source.resultOrdinal(),
				lineOrdinal, tokenOrdinal);
	}

	private static Type type(Value value) {
		if (value instanceof SignatureFeature) {
			return Type.SIGNATURE;
		}
		if (value instanceof RepresentativeMenu) {
			return Type.MENU;
		}
		if (value instanceof ResearchFact.Parking) {
			return Type.PARKING;
		}
		return Type.PRICE;
	}

	private static boolean knownLabel(String label) {
		return MENU_LABELS.contains(label) || SIGNATURE_LABELS.contains(label)
				|| PRICE_LABELS.contains(label);
	}

	private static boolean containsAny(String value, String... needles) {
		for (String needle : needles) {
			if (value.contains(needle)) {
				return true;
			}
		}
		return false;
	}

	private enum Type {
		SIGNATURE(8), MENU(8), PARKING(1), PRICE(3);

		private final int cap;

		Type(int cap) {
			this.cap = cap;
		}

		private int cap() {
			return this.cap;
		}
	}

	private record Candidate(
			Value value,
			List<Citation> citations,
			int resultOrdinal,
			int lineOrdinal,
			int tokenOrdinal) {

		private static final java.util.Comparator<Candidate> ORDER = java.util.Comparator
				.comparingInt(Candidate::resultOrdinal)
				.thenComparingInt(Candidate::lineOrdinal)
				.thenComparingInt(Candidate::tokenOrdinal)
				.thenComparing(candidate -> candidate.value().toString());

		private String host() {
			return citationHost(this.citations.get(0));
		}

		private Candidate withCitations(List<Citation> values) {
			return new Candidate(this.value, List.copyOf(values), this.resultOrdinal,
					this.lineOrdinal, this.tokenOrdinal);
		}
	}

	private record ParseAccumulator(List<Candidate> candidates, boolean rejected, int rejectedCandidateCount) {
		private ParseAccumulator(List<Candidate> candidates, boolean rejected) {
			this(candidates, rejected, 0);
		}
	}

	private record TokenResult(int rejectedCount) {
		private boolean rejected() {
			return this.rejectedCount > 0;
		}
	}

	private record ParkingResult(Value value, boolean rejected) {
	}

	private record NaturalResult(int rejectedCount) {
		private NaturalResult(boolean rejected) {
			this(rejected ? 1 : 0);
		}

		private boolean rejected() {
			return this.rejectedCount > 0;
		}
	}

	private record LabeledValue(String label, String value) {
	}

	private record ConflictResult(List<Candidate> candidates, boolean conflicted) {
	}

	private record CapResult(List<Candidate> candidates, boolean dropped) {
	}
}
