package com.pinpop.placeenrichment.domain.persistence;

import java.text.Normalizer;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.Citation;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.Fact;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.FactSource;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.SummaryItem;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.SummaryItemCitation;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.SummaryItemFact;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.FactType;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobTerminalReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.RetrievalMethod;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SnapshotStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SourceKind;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.StageStatus;

/** Fail-closed validation for every authoritative cross-row V6 aggregate invariant. */
final class PlaceEnrichmentAggregateValidator {

	private static final List<FactType> SUMMARY_TOPIC_ORDER = List.of(
			FactType.SIGNATURE_FEATURE,
			FactType.REPRESENTATIVE_MENU,
			FactType.PARKING,
			FactType.PRICE_RANGE);

	private PlaceEnrichmentAggregateValidator() {
	}

	static void validate(PlaceEnrichmentAggregate aggregate) {
		validateSecond(aggregate.researchedAt(), "researchedAt");
		validateSnapshotShape(aggregate);

		Map<UUID, Fact> facts = unique(aggregate.facts(), Fact::id, "fact id");
		Map<UUID, Citation> citations = unique(
				aggregate.citations(), Citation::id, "citation id");
		Map<UUID, SummaryItem> items = unique(
				aggregate.summaryItems(), SummaryItem::id, "summary item id");
		validateFacts(aggregate, facts);
		validateCitations(aggregate, citations);
		Map<UUID, List<Citation>> citationsByFact = validateFactSources(
				aggregate.factSources(), facts, citations);
		validateSummary(aggregate, facts, citations, items, citationsByFact);
	}

	private static void validateSnapshotShape(PlaceEnrichmentAggregate aggregate) {
		if (aggregate.status() == SnapshotStatus.READY && aggregate.partialReason() != null) {
			fail("READY snapshot must not have a partial reason");
		}
		if (aggregate.status() == SnapshotStatus.PARTIAL
				&& (aggregate.partialReason() == null
						|| aggregate.partialReason() == JobTerminalReason.ATTEMPT_EXHAUSTED
						|| aggregate.partialReason() == JobTerminalReason.PROVIDER_PERMANENT_FAILURE)) {
			fail("PARTIAL snapshot must have one partial reason");
		}
		boolean generalFailed = aggregate.generalFactsStatus() == StageStatus.FAILED;
		boolean hoursFailed = aggregate.businessHoursStatus() == StageStatus.FAILED;
		boolean generalConflict = aggregate.generalFactsStatus() == StageStatus.CONFLICTED;
		boolean hoursConflict = aggregate.businessHoursStatus() == StageStatus.CONFLICTED;
		if (aggregate.status() == SnapshotStatus.READY
				&& (generalFailed || hoursFailed || generalConflict || hoursConflict)) {
			fail("READY snapshot cannot contain a failed or conflicted stage");
		}
		if (aggregate.status() != SnapshotStatus.PARTIAL
				|| aggregate.partialReason() == JobTerminalReason.SUMMARY_TEMPLATE_UNSUPPORTED) {
			return;
		}
		JobTerminalReason expectedStageReason = generalFailed || hoursFailed
				? JobTerminalReason.STAGE_FAILED
				: generalConflict
						? JobTerminalReason.GENERAL_CONFLICT
						: hoursConflict ? JobTerminalReason.BUSINESS_HOURS_CONFLICT : null;
		if (expectedStageReason != null && aggregate.partialReason() != expectedStageReason) {
			fail("PARTIAL reason must follow stage-failure and conflict priority");
		}
		if (expectedStageReason == null
				&& (aggregate.partialReason() == JobTerminalReason.STAGE_FAILED
						|| aggregate.partialReason() == JobTerminalReason.GENERAL_CONFLICT
						|| aggregate.partialReason()
								== JobTerminalReason.BUSINESS_HOURS_CONFLICT)) {
			fail("stage-derived PARTIAL reason requires its matching stage outcome");
		}
	}

	private static void validateFacts(
			PlaceEnrichmentAggregate aggregate, Map<UUID, Fact> facts) {
		Map<FactType, List<Integer>> ordinals = new EnumMap<>(FactType.class);
		Set<String> digests = new HashSet<>();
		BusinessHoursValueValidator.BusinessHoursShape hoursShape = null;
		for (Fact fact : aggregate.facts()) {
			if (fact.ordinal() < 0 || fact.ordinal() >= fact.type().cap()) {
				fail("fact ordinal exceeds its type cap");
			}
			if (fact.canonicalValueJson().isBlank()
					|| fact.canonicalValueJson().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
							> 16_384) {
				fail("fact value JSON is outside its persistence bound");
			}
			ordinals.computeIfAbsent(fact.type(), ignored -> new ArrayList<>())
					.add(fact.ordinal());
			if (!digests.add(java.util.HexFormat.of().formatHex(fact.digest()))) {
				fail("fact digest must be unique within a snapshot");
			}
			CanonicalJson.requireDigest(fact);
			if (fact.type() == FactType.BUSINESS_HOURS) {
				hoursShape = BusinessHoursValueValidator.validate(fact.canonicalValueJson());
			}
		}
		for (Map.Entry<FactType, List<Integer>> entry : ordinals.entrySet()) {
			entry.getValue().sort(Integer::compareTo);
			if (!entry.getValue().equals(contiguous(entry.getValue().size()))) {
				fail("fact ordinals must be contiguous per type");
			}
		}

		long hours = aggregate.facts().stream()
				.filter(fact -> fact.type() == FactType.BUSINESS_HOURS).count();
		long general = aggregate.facts().size() - hours;
		validateGeneralCount(aggregate.generalFactsStatus(), general);
		validateHoursCount(aggregate.businessHoursStatus(), hours, hoursShape);
	}

	private static void validateGeneralCount(StageStatus status, long count) {
		if ((status == StageStatus.AVAILABLE && count < 1)
				|| ((status == StageStatus.NOT_FOUND || status == StageStatus.FAILED) && count != 0)) {
			fail("general stage status does not match its fact count");
		}
	}

	private static void validateHoursCount(
			StageStatus status,
			long count,
			BusinessHoursValueValidator.BusinessHoursShape shape) {
		if ((status == StageStatus.AVAILABLE && count != 1)
				|| ((status == StageStatus.NOT_FOUND || status == StageStatus.FAILED) && count != 0)
				|| (status == StageStatus.CONFLICTED && (count > 1
						|| (count == 1 && (shape == null || !shape.hasSurvivor()))))) {
			fail("business-hours stage status does not match its fact count");
		}
	}

	private static void validateCitations(
			PlaceEnrichmentAggregate aggregate, Map<UUID, Citation> citations) {
		if (citations.size() > 32) {
			fail("citation cap exceeded");
		}
		Set<String> digests = new HashSet<>();
		List<Integer> ordinals = new ArrayList<>();
		for (Citation citation : aggregate.citations()) {
			if (citation.ordinal() < 0 || citation.ordinal() > 31) {
				fail("citation ordinal exceeds its cap");
			}
			ordinals.add(citation.ordinal());
			validateSecond(citation.observedAt(), "citation observedAt");
			if (!citation.observedAt().equals(aggregate.researchedAt())) {
				fail("citation observedAt must equal snapshot researchedAt");
			}
			if (citation.publishedAt() != null) {
				validateSecond(citation.publishedAt(), "citation publishedAt");
				if (citation.retrievalMethod() != RetrievalMethod.TAVILY_RESEARCH
						|| citation.publishedAt().isAfter(citation.observedAt()))
					fail("invalid Research publication date");
			}
			if ((citation.sourceKind() == SourceKind.GENERAL_WEB_PAGE
					&& citation.retrievalMethod() != RetrievalMethod.TAVILY_SEARCH
					&& citation.retrievalMethod() != RetrievalMethod.TAVILY_RESEARCH)
					|| (citation.sourceKind() == SourceKind.KAKAO_MAP_PLACE_PAGE
							&& (citation.retrievalMethod() != RetrievalMethod.TAVILY_EXTRACT
									|| citation.sourceTitle() != null))) {
				fail("citation source kind and retrieval method do not match");
			}
			if (!digests.add(java.util.HexFormat.of().formatHex(citation.digest()))) {
				fail("citation digest must be unique within a snapshot");
			}
			CitationUrlValidator.validate(citation.sourceUrl());
			CanonicalJson.requireDigest(citation);
		}
		ordinals.sort(Integer::compareTo);
		if (!ordinals.equals(contiguous(ordinals.size()))) {
			fail("citation ordinals must be contiguous");
		}
	}

	private static Map<UUID, List<Citation>> validateFactSources(
			List<FactSource> links, Map<UUID, Fact> facts, Map<UUID, Citation> citations) {
		Map<UUID, List<FactSource>> byFact = new HashMap<>();
		Set<String> pairs = new HashSet<>();
		for (FactSource link : links) {
			if (!facts.containsKey(link.factId()) || !citations.containsKey(link.citationId())) {
				fail("fact-source link must stay inside its snapshot");
			}
			if (link.ordinal() < 0 || link.ordinal() > 2) {
				fail("fact-source ordinal exceeds its cap");
			}
			if (!pairs.add(link.factId() + ":" + link.citationId())) {
				fail("duplicate fact-source link");
			}
			byFact.computeIfAbsent(link.factId(), ignored -> new ArrayList<>()).add(link);
		}
		for (UUID factId : facts.keySet()) {
			List<FactSource> factLinks = byFact.getOrDefault(factId, List.of());
			if (factLinks.isEmpty() || factLinks.size() > 3) {
				fail("every fact must have between one and three citations");
			}
			if (facts.get(factId).type() == FactType.BUSINESS_HOURS
					&& factLinks.size() != 1) {
				fail("business hours must come from exactly one source");
			}
			List<Integer> ordinals = factLinks.stream().map(FactSource::ordinal).sorted().toList();
			if (!ordinals.equals(contiguous(ordinals.size()))) {
				fail("fact-source ordinals must be contiguous");
			}
		}
		Set<UUID> referenced = links.stream().map(FactSource::citationId)
				.collect(java.util.stream.Collectors.toSet());
		if (!referenced.equals(citations.keySet())) {
			fail("every citation must be reverse-reachable from a fact");
		}
		Map<UUID, List<Citation>> result = new HashMap<>();
		for (Map.Entry<UUID, List<FactSource>> entry : byFact.entrySet()) {
			result.put(entry.getKey(), entry.getValue().stream()
					.sorted(Comparator.comparingInt(FactSource::ordinal))
					.map(link -> citations.get(link.citationId()))
					.toList());
		}
		return result;
	}

	private static void validateSummary(
			PlaceEnrichmentAggregate aggregate,
			Map<UUID, Fact> facts,
			Map<UUID, Citation> citations,
			Map<UUID, SummaryItem> items,
			Map<UUID, List<Citation>> citationsByFact) {
		boolean unsupported = aggregate.partialReason()
				== JobTerminalReason.SUMMARY_TEMPLATE_UNSUPPORTED;
		if (unsupported) {
			if (!items.isEmpty() || !aggregate.summaryItemFacts().isEmpty()
					|| !aggregate.summaryItemCitations().isEmpty()) {
				fail("unsupported rendering must persist zero summary rows");
			}
			return;
		}
		if (items.size() > 15) {
			fail("summary item cap exceeded");
		}
		List<SummaryItem> orderedItems = aggregate.summaryItems().stream()
				.sorted(Comparator.comparingInt(SummaryItem::ordinal)).toList();
		if (!orderedItems.stream().map(SummaryItem::ordinal).toList()
				.equals(contiguous(orderedItems.size()))) {
			fail("summary item ordinals must be contiguous");
		}

		Map<UUID, List<SummaryItemFact>> factsByItem = new HashMap<>();
		Set<UUID> summarizedFacts = new HashSet<>();
		for (SummaryItemFact link : aggregate.summaryItemFacts()) {
			SummaryItem item = items.get(link.summaryItemId());
			Fact fact = facts.get(link.factId());
			if (item == null || fact == null || item.topic() != fact.type()
					|| fact.type() == FactType.BUSINESS_HOURS) {
				fail("summary fact link has an invalid topic or reference");
			}
			if (!summarizedFacts.add(link.factId())) {
				fail("each eligible fact must occur exactly once in summary");
			}
			factsByItem.computeIfAbsent(link.summaryItemId(), ignored -> new ArrayList<>())
					.add(link);
		}
		Set<UUID> eligibleFacts = new HashSet<>();
		for (Fact fact : facts.values()) {
			if (fact.type() != FactType.BUSINESS_HOURS) {
				eligibleFacts.add(fact.id());
			}
		}
		if (!summarizedFacts.equals(eligibleFacts)) {
			fail("summary must contain every and only eligible fact");
		}

		Map<UUID, List<SummaryItemCitation>> citationsByItem = new HashMap<>();
		for (SummaryItemCitation link : aggregate.summaryItemCitations()) {
			if (!items.containsKey(link.summaryItemId()) || !citations.containsKey(link.citationId())) {
				fail("summary citation link has an invalid reference");
			}
			citationsByItem.computeIfAbsent(link.summaryItemId(), ignored -> new ArrayList<>())
					.add(link);
		}

		int previousTopic = -1;
		for (SummaryItem item : orderedItems) {
			int topicIndex = SUMMARY_TOPIC_ORDER.indexOf(item.topic());
			if (topicIndex < previousTopic || topicIndex < 0) {
				fail("summary topics must follow the approved precedence");
			}
			previousTopic = topicIndex;
			validateKeywords(item.keywordValues());
			List<SummaryItemFact> itemFacts = factsByItem.getOrDefault(item.id(), List.of())
					.stream().sorted(Comparator.comparingInt(SummaryItemFact::ordinal)).toList();
			if (itemFacts.isEmpty() || itemFacts.size() > 3
					|| !itemFacts.stream().map(SummaryItemFact::ordinal).toList()
							.equals(contiguous(itemFacts.size()))
					|| (item.topic() != FactType.SIGNATURE_FEATURE && itemFacts.size() != 1)) {
				fail("summary item fact cardinality or ordinal is invalid");
			}
			List<Citation> expected = itemFacts.stream()
					.flatMap(link -> citationsByFact.get(link.factId()).stream())
					.sorted(Comparator.comparingInt(Citation::ordinal).thenComparing(Citation::id))
					.collect(java.util.stream.Collectors.collectingAndThen(
							java.util.stream.Collectors.toMap(
									Citation::id, value -> value, (first, ignored) -> first,
									java.util.LinkedHashMap::new),
							map -> List.copyOf(map.values())));
			List<SummaryItemCitation> actualLinks = citationsByItem
					.getOrDefault(item.id(), List.of()).stream()
					.sorted(Comparator.comparingInt(SummaryItemCitation::ordinal)).toList();
			if (!actualLinks.stream().map(SummaryItemCitation::ordinal).toList()
					.equals(contiguous(actualLinks.size()))
					|| !actualLinks.stream().map(SummaryItemCitation::citationId).toList()
							.equals(expected.stream().map(Citation::id).toList())) {
				fail("summary citations must equal the stable union of item fact citations");
			}
		}
		validateSignatureGreedyGrouping(orderedItems, factsByItem, facts);
	}

	private static void validateSignatureGreedyGrouping(
			List<SummaryItem> items,
			Map<UUID, List<SummaryItemFact>> factsByItem,
			Map<UUID, Fact> facts) {
		List<Fact> signatures = facts.values().stream()
				.filter(fact -> fact.type() == FactType.SIGNATURE_FEATURE)
				.sorted(Comparator.comparingInt(Fact::ordinal)).toList();
		List<List<UUID>> expected = new ArrayList<>();
		for (int index = 0; index < signatures.size(); index += 3) {
			expected.add(signatures.subList(index, Math.min(index + 3, signatures.size()))
					.stream().map(Fact::id).toList());
		}
		List<List<UUID>> actual = items.stream()
				.filter(item -> item.topic() == FactType.SIGNATURE_FEATURE)
				.map(item -> factsByItem.getOrDefault(item.id(), List.of()).stream()
						.sorted(Comparator.comparingInt(SummaryItemFact::ordinal))
						.map(SummaryItemFact::factId).toList())
				.toList();
		if (!actual.equals(expected)) {
			fail("signature facts must use greedy consecutive groups of three");
		}
	}

	private static void validateKeywords(List<String> keywords) {
		if (keywords.isEmpty() || keywords.size() > 3
				|| new LinkedHashSet<>(keywords).size() != keywords.size()) {
			fail("summary keywords must contain one to three first-order unique values");
		}
		for (String keyword : keywords) {
			if (keyword == null || keyword.isBlank() || !keyword.equals(keyword.trim())
					|| !Normalizer.isNormalized(keyword, Normalizer.Form.NFC)
					|| keyword.indexOf('\n') >= 0 || keyword.indexOf('\r') >= 0
					|| keyword.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 256
					|| keyword.codePoints().anyMatch(codePoint -> {
						int type = Character.getType(codePoint);
						return type == Character.CONTROL || type == Character.FORMAT
								|| type == Character.LINE_SEPARATOR
								|| type == Character.PARAGRAPH_SEPARATOR;
					})) {
				fail("summary keyword has invalid text shape");
			}
		}
	}

	private static void validateSecond(Instant value, String name) {
		if (value.isBefore(Instant.EPOCH) || !value.equals(value.truncatedTo(ChronoUnit.SECONDS))) {
			fail(name + " must be an epoch-or-later UTC-second instant");
		}
	}

	private static <T> Map<UUID, T> unique(
			List<T> values, java.util.function.Function<T, UUID> identifier, String name) {
		Map<UUID, T> result = new HashMap<>();
		for (T value : values) {
			if (result.put(identifier.apply(value), value) != null) {
				fail(name + " must be unique");
			}
		}
		return Map.copyOf(result);
	}

	private static List<Integer> contiguous(int size) {
		return java.util.stream.IntStream.range(0, size).boxed().toList();
	}

	private static void fail(String message) {
		throw new IllegalArgumentException(message);
	}
}
