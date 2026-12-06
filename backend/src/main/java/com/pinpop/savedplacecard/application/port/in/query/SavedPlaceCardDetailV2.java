package com.pinpop.savedplacecard.application.port.in.query;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

/** Strict public v2 projection. It preserves the v1 detail as an immutable inherited prefix. */
public record SavedPlaceCardDetailV2(
		SavedPlaceCardDetail inherited,
		List<SourceContext> sourceContexts,
		List<SharedPlaceClaim> sharedPlaceClaims,
		PlaceEnrichment placeEnrichment,
		MapFirstSavedEnrichment mapFirstEnrichment) {

	public SavedPlaceCardDetailV2(SavedPlaceCardDetail inherited, List<SourceContext> contexts, List<SharedPlaceClaim> claims, PlaceEnrichment enrichment) {
		this(inherited, contexts, claims, enrichment, null);
	}

	private static final Set<String> CONTEXT_STATUSES = Set.of(
			"AVAILABLE", "NOT_STATED_FOR_PLACE", "AMBIGUOUS_ATTRIBUTION");
	private static final Set<String> MENTION_TYPES = Set.of(
			"MENU_ITEM", "PRODUCT", "SERVICE", "AMENITY", "OTHER");
	private static final Set<String> CLAIM_TYPES = Set.of(
			"MENU_ITEM_QUALITY", "USE_CASE", "ATMOSPHERE", "AMENITY");
	private static final Set<String> FACT_TYPES = Set.of(
			"SIGNATURE_FEATURE", "REPRESENTATIVE_MENU", "PARKING", "PRICE_RANGE");
	private static final Set<String> TOPICS = Set.of("SIGNATURE", "MENU", "PARKING", "PRICE");
	private static final Set<String> ENRICHMENT_STATUSES = Set.of(
			"PREPARING", "READY", "PARTIAL", "FAILED");
	private static final Set<String> HOURS_STATUSES = Set.of(
			"NOT_READY", "AVAILABLE", "NOT_FOUND", "CONFLICTED", "FAILED");

	public SavedPlaceCardDetailV2 {
		Objects.requireNonNull(inherited, "inherited");
		sourceContexts = copy(sourceContexts, "sourceContexts", 20);
		sharedPlaceClaims = copy(sharedPlaceClaims, "sharedPlaceClaims", 60);
		validateContexts(inherited, sourceContexts, sharedPlaceClaims);
		if (placeEnrichment != null) {
			validateEnrichment(inherited, placeEnrichment);
		}
	}

	private static void validateContexts(SavedPlaceCardDetail inherited,
			List<SourceContext> contexts, List<SharedPlaceClaim> claims) {
		List<UUID> exposed = inherited.sources().items().stream()
				.map(SavedPlaceCardQueryTypes.Source::id).toList();
		int previous = -1;
		Set<String> pairs = new HashSet<>();
		Set<UUID> contextSources = new HashSet<>();
		for (SourceContext context : contexts) {
			int position = exposed.indexOf(context.sourceId());
			if (position <= previous || !pairs.add(context.sourceId() + ":" + context.sourceContextId())
					|| !contextSources.add(context.sourceId())) {
				fail("source contexts are not a unique source-ordered subset");
			}
			previous = position;
		}
		int claimSourcePosition = -1;
		java.util.Map<UUID, Integer> claimCounts = new java.util.HashMap<>();
		for (SharedPlaceClaim claim : claims) {
			int position = contexts.stream().map(SourceContext::sourceId).toList()
					.indexOf(claim.sourceId());
			if (position < 0 || position < claimSourcePosition
					|| claimCounts.merge(claim.sourceId(), 1, Integer::sum) > 3) {
				fail("shared claims do not preserve context grouping");
			}
			claimSourcePosition = position;
		}
	}

	private static void validateEnrichment(
			SavedPlaceCardDetail inherited, PlaceEnrichment enrichment) {
		if (!ENRICHMENT_STATUSES.contains(enrichment.status())) {
			fail("invalid enrichment status");
		}
		if ("PREPARING".equals(enrichment.status()) || "FAILED".equals(enrichment.status())) {
			String expectedHours = "PREPARING".equals(enrichment.status())
					? "NOT_READY" : "FAILED";
			if (enrichment.researchedAt() != null || !enrichment.facts().isEmpty()
					|| !enrichment.citations().isEmpty() || !enrichment.summaryItems().isEmpty()
					|| !enrichment.keywords().isEmpty()
					|| !expectedHours.equals(enrichment.businessHours().status())) {
				fail("non-snapshot enrichment exposes terminal data");
			}
			return;
		}
		second(enrichment.researchedAt(), "researchedAt");
		Set<UUID> factIds = unique(enrichment.facts().stream().map(Fact::id).toList(), "fact");
		Set<UUID> citationIds = unique(
				enrichment.citations().stream().map(Citation::id).toList(), "citation");
		Set<UUID> referenced = new HashSet<>();
		for (Fact fact : enrichment.facts()) {
			if (!FACT_TYPES.contains(fact.type()) || fact.citationIds().isEmpty()
					|| fact.citationIds().size() > 3
					|| new HashSet<>(fact.citationIds()).size() != fact.citationIds().size()
					|| !citationIds.containsAll(fact.citationIds())) {
				fail("fact has an invalid type or citation graph");
			}
			referenced.addAll(fact.citationIds());
			validateFactValue(fact);
		}
		for (Citation citation : enrichment.citations()) {
			if (!citation.observedAt().equals(enrichment.researchedAt())) {
				fail("citation observedAt differs from researchedAt");
			}
		}
		Set<UUID> summarized = new HashSet<>();
		if ("READY".equals(enrichment.status()) && !enrichment.facts().isEmpty()
				&& enrichment.summaryItems().isEmpty()) {
			fail("ready facts require deterministic summary items");
		}
		for (SummaryItem item : enrichment.summaryItems()) {
			if (!TOPICS.contains(item.topic()) || item.factIds().isEmpty()
					|| item.factIds().size() > 3 || item.citationIds().isEmpty()
					|| item.citationIds().size() > 9 || !factIds.containsAll(item.factIds())
					|| !citationIds.containsAll(item.citationIds())
					|| new HashSet<>(item.factIds()).size() != item.factIds().size()
					|| new HashSet<>(item.citationIds()).size() != item.citationIds().size()) {
				fail("summary item has an invalid reference graph");
			}
			List<UUID> expectedCitations = new ArrayList<>();
			for (UUID factId : item.factIds()) {
				Fact fact = enrichment.facts().stream()
						.filter(value -> value.id().equals(factId)).findFirst().orElseThrow();
				String expectedTopic = switch (fact.type()) {
					case "SIGNATURE_FEATURE" -> "SIGNATURE";
					case "REPRESENTATIVE_MENU" -> "MENU";
					case "PARKING" -> "PARKING";
					case "PRICE_RANGE" -> "PRICE";
					default -> throw new IllegalArgumentException("invalid summary fact type");
				};
				if (!expectedTopic.equals(item.topic()) || !summarized.add(factId)) {
					fail("summary fact is duplicated or has the wrong topic");
				}
				for (UUID citationId : fact.citationIds()) {
					if (!expectedCitations.contains(citationId)) {
						expectedCitations.add(citationId);
					}
				}
			}
			expectedCitations.sort((left, right) -> Integer.compare(
					enrichment.citations().stream().map(Citation::id).toList().indexOf(left),
					enrichment.citations().stream().map(Citation::id).toList().indexOf(right)));
			if (!expectedCitations.equals(item.citationIds())) {
				fail("summary citations are not the stable fact citation union");
			}
		}
		if (!enrichment.summaryItems().isEmpty() && !summarized.equals(factIds)) {
			fail("summary omits or duplicates an eligible fact");
		}
		validateKeywords(enrichment);
		BusinessHours hours = enrichment.businessHours();
		if ("READY".equals(enrichment.status())
				&& List.of("CONFLICTED", "FAILED").contains(hours.status())) {
			fail("ready enrichment has conflicted or failed hours");
		}
		if ("AVAILABLE".equals(hours.status())) {
			if (hours.value() == null || hours.observedAt() == null || hours.citationIds().isEmpty()
					|| !citationIds.containsAll(hours.citationIds())
					|| new HashSet<>(hours.citationIds()).size() != hours.citationIds().size()
					|| hours.citationIds().size() != 1) {
				fail("available hours are incomplete");
			}
			second(hours.observedAt(), "businessHours.observedAt");
			requireValidBusinessHoursValue(hours.value());
			Citation origin = enrichment.citations().stream()
					.filter(value -> value.id().equals(hours.citationIds().getFirst())).findFirst().orElseThrow();
			for (UUID citationId : hours.citationIds()) {
				Citation citation = enrichment.citations().stream()
						.filter(value -> value.id().equals(citationId)).findFirst().orElseThrow();
				boolean kakao = "KAKAO_MAP_PLACE_PAGE".equals(citation.sourceKind())
						&& "TAVILY_EXTRACT".equals(citation.retrievalMethod())
						&& inherited.place().externalUrl().equals(citation.sourceUrl());
				boolean web = "GENERAL_WEB_PAGE".equals(citation.sourceKind())
						&& "TAVILY_RESEARCH".equals(citation.retrievalMethod());
				if ((!kakao && !web) || !origin.sourceKind().equals(citation.sourceKind())
						|| !Objects.equals(origin.publishedAt(), citation.publishedAt())) {
					fail("business hours citation has invalid provenance");
				}
			}
			referenced.addAll(hours.citationIds());
		}
		else if (hours.value() != null || hours.observedAt() != null
				|| !hours.citationIds().isEmpty() || "NOT_READY".equals(hours.status())) {
			fail("non-available terminal hours expose forbidden members");
		}
		if (!referenced.equals(citationIds)) {
			fail("citation graph contains an orphan or missing reference");
		}
	}

	private static void validateKeywords(PlaceEnrichment enrichment) {
		LinkedHashSet<String> expected = new LinkedHashSet<>();
		for (SummaryItem item : enrichment.summaryItems()) {
			expected.addAll(item.keywordValues());
		}
		if (!new ArrayList<>(expected).equals(enrichment.keywords())) {
			fail("keywords are not the stable summary-item flattening");
		}
	}

	private static void validateFactValue(Fact fact) {
		JsonNode value = object(fact.value(), "fact.value");
		switch (fact.type()) {
			case "SIGNATURE_FEATURE" -> {
				exact(value, Set.of("label", "predicate"));
				text(value.get("label"), "label", 128);
				if (!Set.of("SELLS", "OFFERS", "HAS").contains(requiredText(value, "predicate"))) {
					fail("invalid signature predicate");
				}
			}
			case "REPRESENTATIVE_MENU" -> {
				exact(value, Set.of("name"));
				text(value.get("name"), "name", 128);
			}
			case "PARKING" -> {
				exact(value, Set.of("availability"));
				if (!Set.of("AVAILABLE", "UNAVAILABLE")
						.contains(requiredText(value, "availability"))) {
					fail("invalid parking availability");
				}
			}
			case "PRICE_RANGE" -> validatePrice(value);
			default -> fail("invalid fact type");
		}
	}

	private static void validatePrice(JsonNode value) {
		exact(value, Set.of("currency", "minimumKrw", "maximumKrw", "basis", "subject"));
		if (!"KRW".equals(requiredText(value, "currency"))
				|| !Set.of("ITEM", "PERSON", "UNKNOWN").contains(requiredText(value, "basis"))) {
			fail("invalid price vocabulary");
		}
		Long minimum = nullableKrw(value.get("minimumKrw"));
		Long maximum = nullableKrw(value.get("maximumKrw"));
		if (minimum == null && maximum == null || minimum != null && maximum != null
				&& minimum > maximum) {
			fail("invalid price bounds");
		}
		if (!value.get("subject").isNull()) {
			text(value.get("subject"), "subject", 128);
		}
	}

	private static Long nullableKrw(JsonNode value) {
		if (value == null || value.isNull()) {
			return null;
		}
		if (!value.isIntegralNumber() || !value.canConvertToLong()) {
			fail("price must be an integer or null");
		}
		long result = value.longValue();
		if (result < 0 || result > 100_000_000L) {
			fail("price is outside its bound");
		}
		return result;
	}

	public static void requireValidBusinessHoursValue(JsonNode value) {
		JsonNode root = object(value, "businessHours.value");
		exact(root, Set.of("timeZone", "days", "exceptions"));
		if (!"Asia/Seoul".equals(requiredText(root, "timeZone"))) {
			fail("invalid hours time zone");
		}
		JsonNode days = root.get("days");
		JsonNode exceptions = root.get("exceptions");
		if (days == null || !days.isArray() || days.size() != 7
				|| exceptions == null || !exceptions.isArray() || exceptions.size() > 8) {
			fail("invalid structured hours cardinality");
		}
		List<String> names = List.of("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN");
		for (int index = 0; index < days.size(); index++) {
			JsonNode day = object(days.get(index), "businessHours.day");
			exact(day, Set.of("day", "status", "openIntervals", "breakIntervals"));
			if (!names.get(index).equals(requiredText(day, "day"))) {
				fail("business hours days are not canonical");
			}
			validateSchedule(day);
		}
		Set<String> exceptionKeys = new HashSet<>();
		for (JsonNode exception : exceptions) {
			JsonNode item = object(exception, "businessHours.exception");
			exact(item, Set.of("kind", "label", "status", "openIntervals", "breakIntervals"));
			String kind = requiredText(item, "kind");
			if (!Set.of("PUBLIC_HOLIDAY", "LUNAR_NEW_YEAR", "CHUSEOK", "NTH_WEEKDAY")
					.contains(kind)) {
				fail("invalid hours exception kind");
			}
			String label = requiredText(item, "label");
			text(label, "hours exception label", 128);
			boolean matchingLabel = switch (kind) {
				case "PUBLIC_HOLIDAY" -> label.startsWith("공휴일");
				case "LUNAR_NEW_YEAR" -> label.startsWith("설날");
				case "CHUSEOK" -> label.startsWith("추석");
				case "NTH_WEEKDAY" -> label.startsWith("매월 ");
				default -> false;
			};
			if (!matchingLabel) {
				fail("hours exception kind and label differ");
			}
			if (!exceptionKeys.add(kind + "\u0000" + label)) {
				fail("duplicate hours exception");
			}
			validateSchedule(item, false);
		}
		boolean hasStatedSchedule = java.util.stream.IntStream.range(0, days.size())
				.mapToObj(days::get)
				.anyMatch(day -> !"NOT_STATED".equals(requiredText(day, "status")))
				|| exceptions.size() > 0;
		if (!hasStatedSchedule) {
			fail("business hours have no stated schedule");
		}
	}

	private static void validateSchedule(JsonNode schedule) {
		validateSchedule(schedule, true);
	}

	private static void validateSchedule(JsonNode schedule, boolean allowNotStated) {
		String status = requiredText(schedule, "status");
		Set<String> statuses = allowNotStated
				? Set.of("OPEN", "CLOSED", "OPEN_24_HOURS", "NOT_STATED")
				: Set.of("OPEN", "CLOSED", "OPEN_24_HOURS");
		if (!statuses.contains(status)) {
			fail("invalid schedule status");
		}
		List<HoursInterval> opens = intervals(schedule.get("openIntervals"));
		List<HoursInterval> breaks = intervals(schedule.get("breakIntervals"));
		if (!"OPEN".equals(status)) {
			if (!opens.isEmpty() || !breaks.isEmpty()) {
				fail("non-open schedule contains intervals");
			}
			return;
		}
		if (opens.isEmpty()) {
			fail("open schedule has no interval");
		}
		canonicalIntervals(opens);
		canonicalIntervals(breaks);
		for (HoursInterval candidate : breaks) {
			if (opens.stream().noneMatch(open -> open.contains(candidate))) {
				fail("break interval is not contained by an open interval");
			}
		}
	}

	private static List<HoursInterval> intervals(JsonNode intervals) {
		if (intervals == null || !intervals.isArray() || intervals.size() > 3) {
			fail("invalid schedule interval cardinality");
		}
		List<HoursInterval> result = new ArrayList<>();
		for (JsonNode interval : intervals) {
			JsonNode item = object(interval, "hours interval");
			exact(item, Set.of("start", "end", "endsNextDay"));
			String start = requiredText(item, "start");
			String end = requiredText(item, "end");
			JsonNode next = item.get("endsNextDay");
			if (!start.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
					|| !(end.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
							|| "24:00".equals(end)) || next == null || !next.isBoolean()) {
				fail("invalid hours interval");
			}
			int startMinute = minute(start);
			int endMinute = "24:00".equals(end) ? 1_440 : minute(end);
			if (startMinute == endMinute || next.booleanValue() != (endMinute < startMinute)) {
				fail("invalid endsNextDay or equal interval endpoints");
			}
			result.add(new HoursInterval(startMinute,
					endMinute < startMinute ? endMinute + 1_440 : endMinute));
		}
		return List.copyOf(result);
	}

	private static void canonicalIntervals(List<HoursInterval> intervals) {
		for (int index = 1; index < intervals.size(); index++) {
			HoursInterval previous = intervals.get(index - 1);
			HoursInterval current = intervals.get(index);
			if (previous.start() >= current.start() || previous.end() >= current.start()) {
				fail("hours intervals are not sorted, disjoint and merged");
			}
		}
	}

	private static int minute(String value) {
		return Integer.parseInt(value.substring(0, 2)) * 60
				+ Integer.parseInt(value.substring(3));
	}

	private static JsonNode object(JsonNode value, String name) {
		if (value == null || !value.isObject()) {
			fail(name + " must be an object");
		}
		return value;
	}

	private static void exact(JsonNode value, Set<String> names) {
		if (!Set.copyOf(value.propertyNames()).equals(names)) {
			fail("JSON value has an invalid member set");
		}
	}

	private static String requiredText(JsonNode object, String name) {
		JsonNode value = object.get(name);
		if (value == null || !value.isTextual()) {
			fail(name + " must be text");
		}
		return value.textValue();
	}

	private static void text(JsonNode value, String name, int maximumBytes) {
		if (value == null || !value.isTextual()) {
			fail(name + " must be text");
		}
		text(value.textValue(), name, maximumBytes);
	}

	private static void text(String value, String name, int maximumBytes) {
		if (value == null || value.isBlank() || !value.equals(value.trim())
				|| !Normalizer.isNormalized(value, Normalizer.Form.NFC)
				|| value.getBytes(StandardCharsets.UTF_8).length > maximumBytes
				|| value.codePoints().anyMatch(codePoint -> {
					int type = Character.getType(codePoint);
					return type == Character.CONTROL || type == Character.FORMAT
							|| type == Character.LINE_SEPARATOR
							|| type == Character.PARAGRAPH_SEPARATOR;
				}) || hasUnpairedSurrogate(value)) {
			fail(name + " is outside its text bound");
		}
	}

	private static void sourceText(String value, String name, int maximumBytes) {
		if (value == null || value.indexOf('\u0000') >= 0 || hasUnpairedSurrogate(value)) {
			fail(name + " is outside its text bound");
		}
		int bytes = value.getBytes(StandardCharsets.UTF_8).length;
		if (bytes < 1 || bytes > maximumBytes) {
			fail(name + " is outside its text bound");
		}
	}

	private static boolean hasUnpairedSurrogate(String value) {
		for (int index = 0; index < value.length(); index++) {
			char current = value.charAt(index);
			if (Character.isHighSurrogate(current)) {
				if (index + 1 >= value.length()
						|| !Character.isLowSurrogate(value.charAt(++index))) {
					return true;
				}
			}
			else if (Character.isLowSurrogate(current)) {
				return true;
			}
		}
		return false;
	}

	private static void second(Instant value, String name) {
		if (value == null || value.isBefore(Instant.EPOCH)
				|| !value.equals(value.truncatedTo(ChronoUnit.SECONDS))) {
			fail(name + " must be a canonical UTC-second instant");
		}
	}

	private static Set<UUID> unique(List<UUID> values, String name) {
		Set<UUID> result = new HashSet<>(values);
		if (result.size() != values.size()) {
			fail("duplicate " + name + " id");
		}
		return result;
	}

	private static <T> List<T> copy(List<T> values, String name, int maximum) {
		Objects.requireNonNull(values, name);
		if (values.size() > maximum || values.stream().anyMatch(Objects::isNull)) {
			fail(name + " is outside its cardinality bound");
		}
		return List.copyOf(values);
	}

	private static void fail(String message) {
		throw new IllegalArgumentException(message);
	}

	private record HoursInterval(int start, int end) {
		boolean contains(HoursInterval candidate) {
			return this.start <= candidate.start && candidate.end <= this.end
					|| this.end > 1_440 && candidate.end <= this.end - 1_440
							&& this.start <= candidate.start + 1_440;
		}
	}

	public record SourceContext(
			UUID sourceId, String sourceContextId, String status, String summary,
			List<String> keywords, List<MentionedItem> mentionedItems,
			List<CaptionBusinessHours> businessHours) {
		public SourceContext {
			Objects.requireNonNull(sourceId, "sourceId");
			if (sourceContextId == null || !sourceContextId.matches("pc-(?:[1-9]|10)")
					|| !CONTEXT_STATUSES.contains(status)) {
				fail("invalid source context identity or status");
			}
			keywords = copy(keywords, "source context keywords", 5);
			mentionedItems = copy(mentionedItems, "mentionedItems", 8);
			businessHours = copy(businessHours, "caption businessHours", 4);
			if (summary != null) {
				sourceText(summary, "source context summary", 600);
			}
			keywords.forEach(value -> sourceText(value, "source context keyword", 64));
			boolean descriptive = summary != null || !keywords.isEmpty() || !mentionedItems.isEmpty();
			if (descriptive != "AVAILABLE".equals(status)) {
				fail("source context status does not match descriptive fields");
			}
		}
	}

	public record MentionedItem(String type, String text) {
		public MentionedItem {
			if (!MENTION_TYPES.contains(type)) {
				fail("invalid mentioned item type");
			}
			SavedPlaceCardDetailV2.sourceText(text, "mentioned item text", 128);
		}
	}

	public record CaptionBusinessHours(String text, String provenance) {
		public CaptionBusinessHours(String text) {
			this(text, "CAPTION_MENTION");
		}
		public CaptionBusinessHours {
			SavedPlaceCardDetailV2.sourceText(text, "caption hours text", 256);
			if (!"CAPTION_MENTION".equals(provenance)) {
				fail("invalid caption hours provenance");
			}
		}
	}

	public record SharedPlaceClaim(UUID sourceId, String attributeType, String text) {
		public SharedPlaceClaim {
			Objects.requireNonNull(sourceId, "sourceId");
			if (!CLAIM_TYPES.contains(attributeType)) {
				fail("invalid shared claim type");
			}
			SavedPlaceCardDetailV2.sourceText(text, "shared claim text", 256);
		}
	}

	public record PlaceEnrichment(
			String status, Instant researchedAt, List<Fact> facts, List<Citation> citations,
			List<SummaryItem> summaryItems, List<String> keywords,
			BusinessHours businessHours) {
		public PlaceEnrichment {
			facts = copy(facts, "facts", 20);
			citations = copy(citations, "citations", 32);
			summaryItems = copy(summaryItems, "summaryItems", 15);
			keywords = copy(keywords, "enrichment keywords", 45);
			keywords.forEach(value -> text(value, "enrichment keyword", 256));
			Objects.requireNonNull(businessHours, "businessHours");
		}
	}

	public record Fact(UUID id, String type, JsonNode value, List<UUID> citationIds) {
		public Fact {
			Objects.requireNonNull(id, "id");
			Objects.requireNonNull(value, "value");
			citationIds = copy(citationIds, "fact citationIds", 3);
		}
	}

	public record Citation(
			UUID id, String sourceKind, String retrievalMethod, String sourceUrl,
			String sourceTitle, Instant publishedAt, Instant observedAt) {
		public Citation {
			Objects.requireNonNull(id, "id");
			if (!("GENERAL_WEB_PAGE".equals(sourceKind)
						&& ("TAVILY_SEARCH".equals(retrievalMethod) || "TAVILY_RESEARCH".equals(retrievalMethod))
					|| "KAKAO_MAP_PLACE_PAGE".equals(sourceKind)
							&& "TAVILY_EXTRACT".equals(retrievalMethod))) {
				fail("invalid citation kind/method pair");
			}
			if ("KAKAO_MAP_PLACE_PAGE".equals(sourceKind) && sourceTitle != null) {
				fail("Kakao citation title must be null");
			}
			URI url = URI.create(Objects.requireNonNull(sourceUrl, "sourceUrl"));
			if (!url.isAbsolute() || url.isOpaque() || url.getHost() == null || url.getFragment() != null) {
				fail("citation URL is outside the public perimeter");
			}
			if (sourceTitle != null) {
				text(sourceTitle, "citation title", 256);
			}
			second(observedAt, "citation observedAt");
			if (publishedAt != null) {
				second(publishedAt, "citation publishedAt");
				if (!"TAVILY_RESEARCH".equals(retrievalMethod) || publishedAt.isAfter(observedAt))
					fail("invalid Research publication date");
			}
		}
	}

	public record SummaryItem(
			String topic, String text, List<UUID> factIds, List<UUID> citationIds,
			List<String> keywordValues) {
		public SummaryItem {
			SavedPlaceCardDetailV2.text(text, "summary text", 512);
			factIds = copy(factIds, "summary factIds", 3);
			citationIds = copy(citationIds, "summary citationIds", 9);
			keywordValues = copy(keywordValues, "summary keywordValues", 3);
			if (keywordValues.isEmpty()) {
				fail("summary keywordValues must not be empty");
			}
			keywordValues.forEach(value -> SavedPlaceCardDetailV2.text(
					value, "summary keyword", 256));
		}
	}

	public record BusinessHours(
			String status, JsonNode value, Instant observedAt, List<UUID> citationIds) {
		public BusinessHours {
			if (!HOURS_STATUSES.contains(status)) {
				fail("invalid business hours status");
			}
			citationIds = copy(citationIds, "hours citationIds", 3);
		}
	}
}
