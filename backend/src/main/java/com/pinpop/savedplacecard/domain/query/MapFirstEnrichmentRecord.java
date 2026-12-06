package com.pinpop.savedplacecard.domain.query;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Persistence-neutral read graph; the application maps it to the validated public contract. */
public record MapFirstEnrichmentRecord(String status, Instant researchedAt, List<Fact> facts,
		List<Citation> citations, List<Keyword> keywords, List<Conflict> conflicts, List<Warning> warnings,
        Description description) {
    public MapFirstEnrichmentRecord(String status, Instant researchedAt, List<Fact> facts,
            List<Citation> citations, List<Keyword> keywords, List<Conflict> conflicts, List<Warning> warnings) {
        this(status, researchedAt, facts, citations, keywords, conflicts, warnings, null);
    }
	public MapFirstEnrichmentRecord {
		facts = List.copyOf(facts); citations = List.copyOf(citations); keywords = List.copyOf(keywords);
		conflicts = List.copyOf(conflicts); warnings = List.copyOf(warnings);
	}
	public record Fact(UUID id, String field, String value, List<UUID> citationIds) {
		public Fact { citationIds = List.copyOf(citationIds); }
	}
	public record Citation(UUID id, String sourceKind, String retrievalMethod, String sourceUrl,
			String sourceTitle, Instant publishedAt, Instant observedAt) { }
	public record Keyword(String text, List<UUID> citationIds) {
		public Keyword { citationIds = List.copyOf(citationIds); }
	}
	public record Alternative(String value, List<UUID> citationIds) {
		public Alternative { citationIds = List.copyOf(citationIds); }
	}
	public record Conflict(String field, List<Alternative> alternatives, String selectedValue, String selectionReason) {
		public Conflict { alternatives = List.copyOf(alternatives); }
	}
	public record Warning(String code, String field) { }
    public record Description(String text, List<UUID> citationIds) {
        public Description {
            requireDescriptionText(text); citationIds = List.copyOf(citationIds);
            if (citationIds.isEmpty() || citationIds.size() > 5 || new java.util.HashSet<>(citationIds).size() != citationIds.size())
                throw new IllegalArgumentException("invalid description citation links");
        }
        @Override public String toString() { return "Description[<redacted>]"; }
    }
    public static void requireDescriptionText(String text) {
        if (text == null || text.isBlank() || text.indexOf('\0') >= 0 || text.codePointCount(0, text.length()) > 200
                || text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 600
                || !java.text.Normalizer.isNormalized(text, java.text.Normalizer.Form.NFC))
            throw new IllegalArgumentException("invalid description text");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= text.length() || !Character.isLowSurrogate(text.charAt(i))) throw new IllegalArgumentException("invalid description Unicode");
            } else if (Character.isLowSurrogate(c)) throw new IllegalArgumentException("invalid description Unicode");
        }
    }
	@Override public String toString() { return "MapFirstEnrichmentRecord[<redacted>]"; }
}
