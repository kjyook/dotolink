package com.pinpop.savedplacecard.application.port.in.query;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

/** Bounded read contract; derived values only, with no quote/prompt/provider payload fields. */
public record MapFirstSavedEnrichment(String status, Instant researchedAt, List<Fact> facts,
		List<Citation> citations, List<Keyword> keywords, List<Conflict> conflicts, List<Warning> warnings,
        Description description) {
    public MapFirstSavedEnrichment(String status, Instant researchedAt, List<Fact> facts,
            List<Citation> citations, List<Keyword> keywords, List<Conflict> conflicts, List<Warning> warnings) {
        this(status, researchedAt, facts, citations, keywords, conflicts, warnings, null);
    }
	private static final Set<String> FIELDS = Set.of("MENU", "PRICE", "PARKING", "BUSINESS_HOURS");
	public MapFirstSavedEnrichment {
		if (!Set.of("READY", "PARTIAL", "FAILED").contains(status)) throw invalid();
		second(researchedAt); facts = List.copyOf(facts); citations = List.copyOf(citations); keywords = List.copyOf(keywords);
		conflicts = List.copyOf(conflicts); warnings = List.copyOf(warnings);
		if (facts.size() + keywords.size() > 48 || keywords.size() > 16 || citations.size() > 5 || conflicts.size() > 32 || warnings.size() > 512
				|| facts.stream().filter(f -> f.field().equals("MENU")).count() > 3) throw invalid();
		Set<UUID> citeIds = new HashSet<>(), used = new HashSet<>(), factIds = new HashSet<>();
		for (Citation c : citations) if (!citeIds.add(c.id()) || !researchedAt.equals(c.observedAt())) throw invalid();
		for (Fact f : facts) { if (!factIds.add(f.id()) || !citeIds.containsAll(f.citationIds())) throw invalid(); used.addAll(f.citationIds()); }
		for (Keyword k : keywords) { if (!citeIds.containsAll(k.citationIds())) throw invalid(); used.addAll(k.citationIds()); }
		for (Conflict c : conflicts) {
			for (Alternative a : c.alternatives()) { if (!citeIds.containsAll(a.citationIds())) throw invalid(); used.addAll(a.citationIds()); }
			if (c.selectedValue() != null && facts.stream().noneMatch(f -> f.field().equals(c.field()) && f.value().equals(c.selectedValue()))) throw invalid();
		}
		if (!used.equals(citeIds)) throw invalid();
        if (description != null && !citeIds.containsAll(description.citationIds())) throw invalid();
		if (status.equals("READY") && (keywords.isEmpty() || !facts.stream().map(Fact::field).collect(java.util.stream.Collectors.toSet()).containsAll(FIELDS))) throw invalid();
	}
	public record Fact(UUID id, String field, String value, List<UUID> citationIds) {
		public Fact { Objects.requireNonNull(id); requireField(field); display(value, 4096); citationIds = links(citationIds); }
	}
	public record Keyword(String text, List<UUID> citationIds) {
		public Keyword { display(text, 64); citationIds = links(citationIds); }
	}
	public record Citation(UUID id, String sourceKind, String retrievalMethod, String sourceUrl,
			String sourceTitle, Instant publishedAt, Instant observedAt) {
		public Citation {
			Objects.requireNonNull(id); second(observedAt); URI url = URI.create(sourceUrl);
			if ("KAKAO_MAP_PLACE_PAGE".equals(sourceKind) && !sourceUrl.matches("https://place\\.map\\.kakao\\.com/[1-9][0-9]*")) throw invalid();
			if (!Set.of("http", "https").contains(url.getScheme()) || url.isOpaque() || url.getHost() == null || url.getRawUserInfo() != null
					|| url.getRawFragment() != null || sourceUrl.getBytes(StandardCharsets.UTF_8).length > 2048) throw invalid();
			if (!Set.of("GENERAL_WEB_PAGE", "KAKAO_MAP_PLACE_PAGE").contains(sourceKind) || !Set.of("TAVILY_SEARCH", "TAVILY_EXTRACT").contains(retrievalMethod)) throw invalid();
			if (sourceKind.equals("KAKAO_MAP_PLACE_PAGE") && (!retrievalMethod.equals("TAVILY_EXTRACT") || sourceTitle != null || publishedAt != null)) throw invalid();
			if (sourceTitle != null) display(sourceTitle, 256);
			if (publishedAt != null) { second(publishedAt); if (publishedAt.isAfter(observedAt)) throw invalid(); }
		}
	}
	public record Alternative(String value, List<UUID> citationIds) {
		public Alternative { display(value, 4096); citationIds = links(citationIds); }
	}
	public record Conflict(String field, List<Alternative> alternatives, String selectedValue, String selectionReason) {
		public Conflict {
			requireField(field); alternatives = List.copyOf(alternatives);
			if (alternatives.isEmpty() || alternatives.size() > 48 || !Set.of("OFFICIAL", "LATEST", "SCORE", "RETURN_ORDER", "SINGLETON", "UNRESOLVED").contains(selectionReason)
					|| (selectedValue == null) != selectionReason.equals("UNRESOLVED")) throw invalid();
			if (selectedValue != null) display(selectedValue, 4096);
		}
	}
	public record Warning(String code, String field) {
		public Warning { if (!Set.of("CONFLICT", "SINGLETON_CONFLICT", "REJECTED_ITEM", "STAGE_FAILURE", "SUPPLEMENTED", "SKIPPED").contains(code)) throw invalid(); if (field != null) requireField(field); }
	}
    public record Description(String text, List<UUID> citationIds) {
        public Description {
            descriptionText(text);
            citationIds = List.copyOf(citationIds);
            if (citationIds.isEmpty() || citationIds.size() > 5 || new HashSet<>(citationIds).size() != citationIds.size()) throw invalid();
        }
        @Override public String toString() { return "Description[<redacted>]"; }
    }
	private static void descriptionText(String text) {
        if (text == null || text.isBlank() || text.indexOf('\0') >= 0 || text.codePointCount(0, text.length()) > 200
                || text.getBytes(StandardCharsets.UTF_8).length > 600
                || !java.text.Normalizer.isNormalized(text, java.text.Normalizer.Form.NFC)) throw invalid();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= text.length() || !Character.isLowSurrogate(text.charAt(i))) throw invalid();
            } else if (Character.isLowSurrogate(c)) throw invalid();
        }
    }
	private static List<UUID> links(List<UUID> ids) { ids = List.copyOf(ids); if (ids.isEmpty() || ids.size() > 3 || new HashSet<>(ids).size() != ids.size()) throw invalid(); return ids; }
	private static void requireField(String field) { if (!FIELDS.contains(field)) throw invalid(); }
	private static void second(Instant time) { if (time == null || time.getNano() != 0 || time.isBefore(Instant.EPOCH)) throw invalid(); }
	private static void display(String value, int cap) { if (value == null || value.isBlank() || value.indexOf('\0') >= 0 || value.getBytes(StandardCharsets.UTF_8).length > cap || !java.text.Normalizer.isNormalized(value, java.text.Normalizer.Form.NFC)) throw invalid(); }
	private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid map-first read projection"); }
	@Override public String toString() { return "MapFirstSavedEnrichment[<redacted>]"; }
}
