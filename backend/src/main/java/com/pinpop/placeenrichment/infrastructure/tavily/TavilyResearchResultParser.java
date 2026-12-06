package com.pinpop.placeenrichment.infrastructure.tavily;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.*;
import com.pinpop.placeenrichment.domain.research.CitationUrlCanonicalizer;
import com.pinpop.placeenrichment.domain.research.PlaceIdentityMatcher;
import com.pinpop.placeenrichment.domain.research.ResearchFact;
import com.pinpop.placeenrichment.domain.research.ResearchFact.*;
import com.pinpop.placeenrichment.domain.research.ResearchText;
import com.pinpop.placeenrichment.domain.persistence.BusinessHoursValueValidator;
import com.pinpop.placeenrichment.domain.summary.PlaceEnrichmentFactJson;
import tools.jackson.databind.JsonNode;

/** Shape/provenance checks, not a second natural-language extraction engine. */
final class TavilyResearchResultParser {
	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private TavilyResearchResultParser() { }

	static Result parse(JsonNode envelope, Request request) {
		JsonNode content = envelope.get("content");
		if (content != null && content.isTextual()) content = JsonSupport.JSON.readTree(content.textValue());
		if (content == null || !content.isObject()) throw invalid();
		String name = text(content, "place_name", 256);
		String address = text(content, "address", 512);
		var identity = PlaceIdentityMatcher.assess(ResearchText.document(name + "\n" + address),
				request.name(), request.roadAddress(), request.lotAddress());
		if (identity.explicitConflict() || identity.strength() != PlaceIdentityMatcher.Strength.STRONG)
			return new Result(StageResult.failed(new Failure(FailureReason.SOURCE_IDENTITY_UNVERIFIED, false, 0)), empty());
		Map<String, Citation> sources = sources(envelope, request);
		List<ResearchFact> facts = new ArrayList<>();
		boolean[] partial = { false };
		add(content, "features", 8, sources, facts, partial, item ->
				new SignatureFeature(text(item, "text", 128), Predicate.HAS));
		add(content, "menus", 8, sources, facts, partial, item ->
				new RepresentativeMenu(text(item, "name", 128)));
		add(content, "prices", 3, sources, facts, partial, item ->
				new PriceRange("KRW", amount(item, "minimum_krw"), amount(item, "maximum_krw"),
						PriceBasis.ITEM, text(item, "subject", 128)));
		List<ResearchFact> parking = new ArrayList<>();
		for (JsonNode item : observations(content, "parking", 16, partial)) {
			try {
				String description = text(item, "text", 128);
				List<Citation> citations = references(item, sources);
				String availability = text(item, "availability", 32);
				if (!Set.of("AVAILABLE", "UNAVAILABLE", "CONDITIONAL").contains(availability))
					throw invalid();
				String compact = description.replaceAll("\\s+", "");
				boolean conditional = availability.equals("CONDITIONAL")
						|| compact.matches(".*(?:경우|조건|문의|인근|근처|공영|유료|예약|확인필요|가능여부|발렛|"
								+ "이용시|방문시|구매시|평일|주말|에만|만가능|한정|시간무료|선착순).*" );
				if (conditional) {
					SignatureFeature observation = new SignatureFeature(description, Predicate.HAS);
					if (facts.stream().anyMatch(fact -> fact.value().equals(observation))) continue;
					long count = facts.stream().filter(f -> f.value() instanceof SignatureFeature).count();
					if (count < 8) facts.add(new ResearchFact(observation, citations));
					else partial[0] = true;
					continue;
				}
				Availability value = Availability.valueOf(availability);
				boolean negative = compact.matches(".*(?:불가|불가능|없|안돼|안됨|않|못|어려움|곤란).*" );
				boolean positive = !negative && compact.matches(".*(?:가능|제공|주차장있).*" );
				if (negative) value = Availability.UNAVAILABLE;
				else if (value != Availability.AVAILABLE || !positive) throw invalid();
				parking.add(new ResearchFact(new Parking(value), citations));
			}
			catch (IllegalArgumentException invalid) { partial[0] = true; }
		}
		boolean conflict = parking.stream().map(ResearchFact::value).distinct().count() > 1;
		if (!conflict && !parking.isEmpty()) facts.add(parking.getFirst());
		StageResult businessHours = hours(content, sources, request);
		// Reserve the hours source first; trim citation links, not usable sibling facts.
		var retainedSources = new java.util.LinkedHashSet<Citation>();
		businessHours.facts().forEach(fact -> retainedSources.addAll(fact.citations()));
		List<ResearchFact> bounded = new ArrayList<>();
		for (ResearchFact fact : facts) {
			List<Citation> linked = new ArrayList<>();
			for (Citation citation : fact.citations()) {
				// Leave one slot for the exact Kakao citation selected by the adapter.
				if (retainedSources.contains(citation) || retainedSources.size() < 31) {
					retainedSources.add(citation);
					linked.add(citation);
				}
				else partial[0] = true;
			}
			if (!linked.isEmpty()) bounded.add(new ResearchFact(fact.value(), linked));
		}
		facts = bounded;
		StageResult general = new StageResult(conflict ? StageStatus.CONFLICTED
				: facts.isEmpty() ? StageStatus.NOT_FOUND : StageStatus.AVAILABLE,
				facts, null, !facts.isEmpty() && partial[0], false);
		return new Result(general, businessHours);
	}

	private static Map<String, Citation> sources(JsonNode envelope, Request request) {
		Map<String, Citation> result = new LinkedHashMap<>();
		for (JsonNode item : array(envelope, "sources", 64)) {
			try {
				String url = CitationUrlCanonicalizer.canonicalize(text(item, "url", 2048)).value();
				String title = null;
				try {
					if (item.hasNonNull("title")) title = ResearchText.sourceTitle(text(item, "title", 256));
				}
				catch (IllegalArgumentException invalidTitle) { /* A title is optional; keep a valid source URL. */ }
				result.putIfAbsent(url, new Citation(SourceKind.GENERAL_WEB_PAGE,
						RetrievalMethod.TAVILY_RESEARCH, url, title, null, request.observedAt()));
			}
			catch (IllegalArgumentException invalid) { /* Invalid source does not erase siblings. */ }
		}
		return result;
	}

	private static void add(JsonNode content, String field, int cap, Map<String, Citation> sources,
			List<ResearchFact> facts, boolean[] partial, java.util.function.Function<JsonNode, Value> mapper) {
		List<Value> seen = new ArrayList<>();
		for (JsonNode item : observations(content, field, 32, partial)) {
			try {
				Value value = mapper.apply(item);
				List<Citation> citations = references(item, sources);
				if (seen.contains(value)) continue;
				if (seen.size() >= cap) { partial[0] = true; continue; }
				seen.add(value);
				facts.add(new ResearchFact(value, citations));
			}
			catch (IllegalArgumentException invalid) { partial[0] = true; }
		}
	}

	private static List<Citation> references(JsonNode item, Map<String, Citation> sources) {
		List<Citation> result = new ArrayList<>();
		for (JsonNode url : array(item, "source_urls", 8)) {
			if (!url.isTextual()) continue;
			try {
				Citation citation = sources.get(CitationUrlCanonicalizer.canonicalize(url.textValue()).value());
				if (citation != null && !result.contains(citation) && result.size() < 3) result.add(citation);
			}
			catch (IllegalArgumentException invalid) { /* Keep other linked citations. */ }
		}
		if (result.isEmpty()) throw invalid();
		return List.copyOf(result);
	}

	private static StageResult hours(JsonNode content, Map<String, Citation> sources, Request request) {
		List<ResearchFact> candidates = new ArrayList<>();
		boolean[] partial = { false };
		for (JsonNode item : observations(content, "business_hours", 16, partial)) {
			try {
				String url = CitationUrlCanonicalizer.canonicalize(text(item, "source_url", 2048)).value();
				Citation source = sources.get(url);
				if (source == null) throw invalid();
				Instant published = publication(item, request.observedAt());
				Citation citation = new Citation(source.sourceKind(), source.retrievalMethod(), url,
						source.sourceTitle(), published, source.observedAt());
				List<DayHours> days = new ArrayList<>();
				for (JsonNode day : array(item, "days", 7)) days.add(new DayHours(
						Day.valueOf(text(day, "day", 3)), HoursStatus.valueOf(text(day, "status", 16)),
						intervals(day, "openIntervals"), intervals(day, "breakIntervals")));
				List<ExceptionHours> exceptions = new ArrayList<>();
				for (JsonNode exception : array(item, "exceptions", 8)) exceptions.add(new ExceptionHours(
						ExceptionKind.valueOf(text(exception, "kind", 32)), text(exception, "label", 128),
						HoursStatus.valueOf(text(exception, "status", 16)),
						intervals(exception, "openIntervals"), intervals(exception, "breakIntervals")));
				BusinessHours value = new BusinessHours("Asia/Seoul", days, exceptions);
				BusinessHoursValueValidator.requireValid(PlaceEnrichmentFactJson.encode(value).json());
				if (days.stream().allMatch(day -> day.status() == HoursStatus.NOT_STATED) && exceptions.isEmpty()) continue;
				candidates.add(new ResearchFact(value, List.of(citation)));
			}
			catch (IllegalArgumentException | DateTimeException invalid) { partial[0] = true; }
		}
		if (candidates.isEmpty()) return empty();
		Instant latest = candidates.stream().map(f -> f.citations().getFirst().publishedAt())
				.filter(java.util.Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
		List<ResearchFact> newest = candidates.stream().filter(f -> java.util.Objects.equals(
				f.citations().getFirst().publishedAt(), latest)).toList();
		if (newest.stream().map(ResearchFact::value).distinct().count() != 1)
			return new StageResult(StageStatus.CONFLICTED, List.of(), null, false, false);
		ResearchFact selected = newest.getFirst();
		boolean missingDays = ((BusinessHours) selected.value()).days().stream()
				.anyMatch(day -> day.status() == HoursStatus.NOT_STATED);
		return new StageResult(StageStatus.AVAILABLE, List.of(selected), null,
				partial[0] || missingDays || latest == null, false);
	}

	private static Instant publication(JsonNode item, Instant observedAt) {
		JsonNode date = item.get("published_date");
		if (date == null || date.isNull() || date.isTextual() && date.textValue().isBlank()) return null;
		if (!date.isTextual() || !date.textValue().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw invalid();
		String evidence = text(item, "date_evidence", 512);
		if (evidence.matches("(?is).*(?:저작권|copyright|©|ⓒ|\\(c\\)|all\\s+rights\\s+reserved|수집일|검색일).*"))
			throw invalid();
		Instant instant = LocalDate.parse(date.textValue()).atStartOfDay(SEOUL).toInstant();
		if (instant.isBefore(Instant.EPOCH) || instant.isAfter(observedAt)) throw invalid();
		return instant;
	}

	private static List<Interval> intervals(JsonNode root, String field) {
		List<Interval> values = new ArrayList<>();
		for (JsonNode item : array(root, field, 3)) {
			JsonNode next = item.get("endsNextDay");
			if (next == null || !next.isBoolean()) throw invalid();
			values.add(new Interval(text(item, "start", 5), text(item, "end", 5), next.booleanValue()));
		}
		return values;
	}

	private static List<JsonNode> array(JsonNode root, String field, int cap) {
		JsonNode value = root == null ? null : root.get(field);
		if (value == null || !value.isArray() || value.size() > cap) throw invalid();
		List<JsonNode> result = new ArrayList<>();
		value.forEach(result::add);
		return result;
	}
	private static List<JsonNode> observations(JsonNode root, String field, int cap, boolean[] partial) {
		JsonNode value = root.get(field);
		if (value == null || !value.isArray()) { partial[0] = true; return List.of(); }
		List<JsonNode> result = new ArrayList<>();
		for (JsonNode item : value) {
			if (result.size() == cap) { partial[0] = true; break; }
			result.add(item);
		}
		return result;
	}
	private static String text(JsonNode root, String field, int cap) {
		JsonNode value = root.get(field);
		if (value == null || !value.isTextual() || value.textValue().isBlank()
				|| value.textValue().getBytes(StandardCharsets.UTF_8).length > cap) throw invalid();
		return value.textValue().strip();
	}
	private static long amount(JsonNode root, String field) {
		JsonNode value = root.get(field);
		if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) throw invalid();
		return value.longValue();
	}
	private static StageResult empty() { return new StageResult(StageStatus.NOT_FOUND, List.of(), null, false, false); }
	private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid structured research observation"); }
}
