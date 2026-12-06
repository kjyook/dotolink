package com.pinpop.placeenrichment.domain.persistence;

import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDescription;

/** Validated derived data only. Quotes, prompts and source bodies cannot be persisted here. */
public record MapFirstSnapshot(UUID id, UUID jobId, UUID providerPlaceId, String status, Instant researchedAt,
		List<Fact> facts, List<Citation> citations, List<Keyword> keywords, List<Conflict> conflicts, List<Warning> warnings,
        MapFirstDescription descriptionGeneration) {
    public MapFirstSnapshot(UUID id, UUID jobId, UUID providerPlaceId, String status, Instant researchedAt,
            List<Fact> facts, List<Citation> citations, List<Keyword> keywords, List<Conflict> conflicts, List<Warning> warnings) {
        this(id, jobId, providerPlaceId, status, researchedAt, facts, citations, keywords, conflicts, warnings, null);
    }
    public MapFirstSnapshot withDescription(MapFirstDescription description) {
        return new MapFirstSnapshot(id, jobId, providerPlaceId, status, researchedAt,
                facts, citations, keywords, conflicts, warnings, Objects.requireNonNull(description));
    }
    /** Final snapshot owns the writing material and reference graph; prose never depends back on persistence. */
    public Map<UUID, MapFirstDescription.Material> descriptionMaterials() {
        return descriptionMaterials(facts, keywords, conflicts);
    }
    private static Map<UUID, MapFirstDescription.Material> descriptionMaterials(List<Fact> facts, List<Keyword> keywords, List<Conflict> conflicts) {
        var unresolved = EnumSet.noneOf(Field.class);
        conflicts.stream().filter(c -> c.selectionReason().equals("UNRESOLVED")).forEach(c -> unresolved.add(c.field()));
        Map<UUID, MapFirstDescription.Material> result = new LinkedHashMap<>();
        facts.stream().filter(f -> !unresolved.contains(f.field())).forEach(f -> result.put(f.id(),
            new MapFirstDescription.Material(f.field().name(), f.value(), f.citationIds())));
        keywords.forEach(k -> result.put(k.id(), new MapFirstDescription.Material("FEATURE_REVIEW", k.text(), k.citationIds())));
        return Collections.unmodifiableMap(result);
    }
	public MapFirstSnapshot {
		Objects.requireNonNull(id); Objects.requireNonNull(jobId); Objects.requireNonNull(providerPlaceId); Objects.requireNonNull(researchedAt);
		if (!Set.of("READY", "PARTIAL").contains(status) || researchedAt.getNano() != 0 || researchedAt.isBefore(Instant.EPOCH)) throw invalid();
		facts = List.copyOf(facts); citations = List.copyOf(citations); keywords = List.copyOf(keywords);
		conflicts = List.copyOf(conflicts); warnings = List.copyOf(warnings);
		if (facts.size() + keywords.size() > 48 || keywords.size() > 16 || citations.size() > 5 || conflicts.size() > 32 || warnings.size() > 512) throw invalid();
		Set<UUID> ids = new HashSet<>(); for (Citation citation : citations) if (!ids.add(citation.id()) || !citation.observedAt().equals(researchedAt)) throw invalid();
		Set<UUID> factIds = new HashSet<>(); Set<Field> fields = EnumSet.noneOf(Field.class);
		for (Fact fact : facts) { if (!factIds.add(fact.id()) || !ids.containsAll(fact.citationIds())) throw invalid(); fields.add(fact.field()); }
		if (facts.stream().filter(f -> f.field() == Field.MENU).count() > 3) throw invalid();
		for (Keyword keyword : keywords) if (!factIds.add(keyword.id()) || !ids.containsAll(keyword.citationIds())) throw invalid();
		for (Conflict conflict : conflicts) {
			for (Alternative alternative : conflict.alternatives()) if (!ids.containsAll(alternative.citationIds())) throw invalid();
			if (conflict.selectedValue() != null && facts.stream().noneMatch(f -> f.field() == conflict.field() && f.value().equals(conflict.selectedValue()))) throw invalid();
		}
		if (status.equals("READY") && (!fields.containsAll(Set.of(Field.MENU, Field.PRICE, Field.PARKING, Field.BUSINESS_HOURS)) || keywords.isEmpty())) throw invalid();
        if (descriptionGeneration != null && descriptionGeneration.status() == MapFirstDescription.Status.GENERATED) {
            var materials = descriptionMaterials(facts, keywords, conflicts);
            Set<UUID> expected = new HashSet<>();
            for (UUID ref : descriptionGeneration.itemRefs()) {
                var item = materials.get(ref); if (item == null) throw invalid();
                expected.addAll(item.citationIds());
            }
            if (!expected.equals(new HashSet<>(descriptionGeneration.citationIds()))) throw invalid();
        }
	}
	public record Fact(UUID id, Field field, String value, List<UUID> citationIds) {
		public Fact { Objects.requireNonNull(id); objective(field); value = display(value); citationIds = links(citationIds); }
	}
	public record Keyword(UUID id, String text, List<UUID> citationIds) {
		public Keyword { Objects.requireNonNull(id); text = display(text); if (MapFirstTypes.bytes(text) > 64) throw invalid(); citationIds = links(citationIds); }
	}
	public record Citation(UUID id, String sourceKind, String retrievalMethod, String sourceUrl, String sourceTitle, Instant publishedAt, Instant observedAt) {
		public Citation {
			Objects.requireNonNull(id); Objects.requireNonNull(observedAt); CitationUrlValidator.validate(sourceUrl);
			if (observedAt.getNano() != 0 || observedAt.isBefore(Instant.EPOCH)) throw invalid();
			if (!Set.of("GENERAL_WEB_PAGE", "KAKAO_MAP_PLACE_PAGE").contains(sourceKind)
					|| !Set.of("TAVILY_SEARCH", "TAVILY_EXTRACT").contains(retrievalMethod)
					|| sourceKind.equals("KAKAO_MAP_PLACE_PAGE") && (!retrievalMethod.equals("TAVILY_EXTRACT") || sourceTitle != null || publishedAt != null || !sourceUrl.matches("https://place\\.map\\.kakao\\.com/[1-9][0-9]*"))
					|| publishedAt != null && (publishedAt.isAfter(observedAt) || publishedAt.getNano() != 0 || publishedAt.isBefore(Instant.EPOCH))) throw invalid();
			if (sourceTitle != null && (MapFirstTypes.bytes(sourceTitle) > 256 || sourceTitle.isBlank() || !java.text.Normalizer.isNormalized(sourceTitle, java.text.Normalizer.Form.NFC))) throw invalid();
		}
	}
	public record Alternative(String value, List<UUID> citationIds) { public Alternative { value = display(value); citationIds = links(citationIds); } }
	public record Conflict(Field field, List<Alternative> alternatives, String selectedValue, String selectionReason) {
		public Conflict {
			objective(field); alternatives = List.copyOf(alternatives);
			if (alternatives.isEmpty() || alternatives.size() > 48 || !Set.of("OFFICIAL", "LATEST", "SCORE", "RETURN_ORDER", "SINGLETON", "UNRESOLVED").contains(selectionReason)
					|| (selectedValue == null) != selectionReason.equals("UNRESOLVED")) throw invalid();
			if (selectedValue != null) selectedValue = display(selectedValue);
		}
	}
	public record Warning(String code, Field field) {
		public Warning { if (!Set.of("CONFLICT", "SINGLETON_CONFLICT", "REJECTED_ITEM", "STAGE_FAILURE", "SUPPLEMENTED", "SKIPPED").contains(code)) throw invalid(); if (field != null) objective(field); }
	}
	private static List<UUID> links(List<UUID> values) { values = List.copyOf(values); if (values.isEmpty() || values.size() > 3 || new HashSet<>(values).size() != values.size()) throw invalid(); return values; }
	private static void objective(Field field) { if (field == null || field == Field.FEATURE_REVIEW) throw invalid(); }
	private static String display(String value) { if (value == null || value.isBlank() || MapFirstTypes.bytes(value) > 4096 || value.indexOf('\0') >= 0) throw invalid(); return java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFC); }
	private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid map-first snapshot"); }
	@Override public String toString() { return "MapFirstSnapshot[<redacted>]"; }
}
