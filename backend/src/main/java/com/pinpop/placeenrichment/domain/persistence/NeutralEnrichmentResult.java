package com.pinpop.placeenrichment.domain.persistence;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;

/** Immutable practical-information graph. Freshness is a read projection, never stored here. */
public record NeutralEnrichmentResult(Status status, String policyVersion, Instant researchedAt, Reason reason,
        Map<Field, FieldState> fields, List<MapFirstSnapshot.Fact> facts, List<Citation> citations,
        List<MapFirstSnapshot.Keyword> keywords, List<MapFirstSnapshot.Conflict> conflicts,
        List<Warning> warnings, Description description, Map<Field, NeutralFieldSummary> fieldSummaries, NeutralPracticalDetails practicalDetails) {
    public NeutralEnrichmentResult(Status status,String policyVersion,Instant researchedAt,Reason reason,
            Map<Field,FieldState> fields,List<MapFirstSnapshot.Fact> facts,List<Citation> citations,
            List<MapFirstSnapshot.Keyword> keywords,List<MapFirstSnapshot.Conflict> conflicts,List<Warning> warnings,
            Description description,Map<Field,NeutralFieldSummary> fieldSummaries){
        this(status,policyVersion,researchedAt,reason,fields,facts,citations,keywords,conflicts,warnings,description,fieldSummaries,NeutralPracticalDetails.empty());
    }
    public NeutralEnrichmentResult(Status status, String policyVersion, Instant researchedAt, Reason reason,
            Map<Field, FieldState> fields, List<MapFirstSnapshot.Fact> facts, List<Citation> citations,
            List<MapFirstSnapshot.Keyword> keywords, List<MapFirstSnapshot.Conflict> conflicts,
            List<Warning> warnings, Description description) {
        this(status, policyVersion, researchedAt, reason, fields, facts, citations, keywords, conflicts, warnings, description, Map.of());
    }
    public NeutralEnrichmentResult withFieldSummaries(Map<Field, NeutralFieldSummary> summaries) {
        return new NeutralEnrichmentResult(status, policyVersion, researchedAt, reason, fields, facts, citations, keywords,
            conflicts, warnings, description, summaries, practicalDetails);
    }

    public NeutralEnrichmentResult withPracticalDetails(NeutralPracticalDetails details){
        return new NeutralEnrichmentResult(status,policyVersion,researchedAt,reason,fields,facts,citations,keywords,conflicts,warnings,description,fieldSummaries,details);
    }

    public static final String POLICY = "naver-direct-enrichment.v1";
    public static final Set<Field> PRACTICAL = Set.of(Field.MENU, Field.PRICE, Field.PARKING, Field.BUSINESS_HOURS);
    public enum Status { PENDING, PROCESSING, RETRY_WAIT, READY, PARTIAL, FAILED, SKIPPED }
    public enum Reason { SOURCE_INCOMPLETE, IDENTITY_UNVERIFIED, ACCESS_BLOCKED, PROVIDER_UNAVAILABLE,
        BUDGET_EXHAUSTED, ATTEMPT_EXHAUSTED, DEADLINE, STALE_TARGET, CAPABILITY_EXPIRED, OWNER_INACTIVE, INTERNAL_FAILURE }
    public enum Applicability { APPLICABLE, UNKNOWN, NOT_APPLICABLE }
    public enum FieldStatus { PRESENT, PARTIAL, UNKNOWN, NOT_APPLICABLE }
    public enum SourceKind { NAVER_PLACE_OBSERVATION, GENERAL_WEB_PAGE }
    public enum RetrievalMethod { NAVER_DIRECT_HTTP, TAVILY_SEARCH, TAVILY_EXTRACT }
    public enum WarningCode { CONFLICT, SINGLETON_CONFLICT, REJECTED_ITEM, STAGE_FAILURE, SUPPLEMENTED, SKIPPED,
        NAVER_PARTIAL, SOURCE_INCOMPLETE, IDENTITY_UNVERIFIED, APPLICABILITY_UNKNOWN, SUPPLEMENT_SKIPPED,
        BUDGET_EXHAUSTED, OPTIONAL_MODEL_FAILED }
    public record FieldState(Applicability applicability, FieldStatus status, List<UUID> factIds) {
        public FieldState {
            Objects.requireNonNull(applicability); Objects.requireNonNull(status);
            factIds = ids(factIds, 0, 48);
            require((applicability == Applicability.NOT_APPLICABLE) == (status == FieldStatus.NOT_APPLICABLE));
            switch (status) {
                case PRESENT, PARTIAL -> require(applicability == Applicability.APPLICABLE && !factIds.isEmpty());
                case UNKNOWN, NOT_APPLICABLE -> require(factIds.isEmpty());
            }
        }
        public static FieldState unknown() { return new FieldState(Applicability.UNKNOWN, FieldStatus.UNKNOWN, List.of()); }
    }
    public record Citation(UUID id, SourceKind sourceKind, RetrievalMethod retrievalMethod,
            String sourceOrigin, String pageDigest, Instant observedAt, Instant publishedAt) {
        public Citation {
            Objects.requireNonNull(id); Objects.requireNonNull(sourceKind); Objects.requireNonNull(retrievalMethod);
            origin(sourceOrigin); digest(pageDigest); second(observedAt);
            require((sourceKind == SourceKind.NAVER_PLACE_OBSERVATION) == (retrievalMethod == RetrievalMethod.NAVER_DIRECT_HTTP));
            if (publishedAt != null) { second(publishedAt); require(!publishedAt.isAfter(observedAt)); }
        }
        @Override public String toString() { return "Citation[<redacted>]"; }
    }
    public record Warning(WarningCode code, Field field) {
        public Warning { Objects.requireNonNull(code); require(field == null || PRACTICAL.contains(field)); }
    }
    public record Description(String text, List<UUID> citationIds) {
        public Description {
            safeText(text, 2000); com.pinpop.placeenrichment.domain.mapfirst.NaverJointDescription.requireText(text);
            // Legacy writers keep their own 200/600 bound; Naver v2 permits 500/2000. At persistence the bounded
            // nonblank text and evidence graph are authoritative; punctuation is not a language parser.
            citationIds = ids(citationIds, 1, 5);
        }
        @Override public String toString() { return "Description[<redacted>]"; }
    }
    public NeutralEnrichmentResult {
        Objects.requireNonNull(status); require(POLICY.equals(policyVersion));
        fields = Map.copyOf(fields); require(fields.keySet().equals(PRACTICAL));
        facts = List.copyOf(facts); citations = List.copyOf(citations); keywords = List.copyOf(keywords);
        conflicts = List.copyOf(conflicts); warnings = List.copyOf(warnings);
        require(facts.size() + keywords.size() <= 48 && keywords.size() <= 16 && citations.size() <= 5
            && conflicts.size() <= 32 && warnings.size() <= 512);
        boolean nonterminal = status == Status.PENDING || status == Status.PROCESSING || status == Status.RETRY_WAIT;
        boolean hasPracticalResult = status == Status.READY || status == Status.PARTIAL;
        if (nonterminal || status == Status.SKIPPED) require(researchedAt == null);
        else second(researchedAt);
        switch (status) {
            case PENDING, PROCESSING, RETRY_WAIT -> require(reason == null && warnings.isEmpty());
            case READY -> require(reason == null);
            case PARTIAL -> require(reason == Reason.SOURCE_INCOMPLETE);
            case FAILED -> require(reason != null && Set.of(Reason.SOURCE_INCOMPLETE, Reason.IDENTITY_UNVERIFIED,
                Reason.ACCESS_BLOCKED, Reason.PROVIDER_UNAVAILABLE, Reason.BUDGET_EXHAUSTED,
                Reason.ATTEMPT_EXHAUSTED, Reason.DEADLINE, Reason.INTERNAL_FAILURE).contains(reason));
            case SKIPPED -> require(reason != null && Set.of(Reason.STALE_TARGET, Reason.CAPABILITY_EXPIRED, Reason.OWNER_INACTIVE).contains(reason));
        }
        if (!hasPracticalResult) {
            require(fields.values().stream().allMatch(FieldState.unknown()::equals));
            require(facts.isEmpty() && citations.isEmpty() && keywords.isEmpty() && conflicts.isEmpty() && description == null);
        } else require(!facts.isEmpty());
        Set<UUID> citationIds = new HashSet<>();
        for (Citation citation : citations) {
            require(citationIds.add(citation.id()));
            require(researchedAt != null && !citation.observedAt().isAfter(researchedAt));
        }
        Map<UUID, MapFirstSnapshot.Fact> byId = new HashMap<>(); Set<UUID> allItems = new HashSet<>();
        for (var fact : facts) {
            require(PRACTICAL.contains(fact.field()) && allItems.add(fact.id()) && citationIds.containsAll(fact.citationIds()));
            safeText(fact.value(), 4096); byId.put(fact.id(), fact);
        }
        require(facts.stream().filter(f -> f.field() == Field.MENU).count() <= 3);
        Set<UUID> referencedFacts = new HashSet<>();
        for (var entry : fields.entrySet()) for (UUID id : entry.getValue().factIds()) {
            var fact = byId.get(id); require(fact != null && fact.field() == entry.getKey() && referencedFacts.add(id));
        }
        require(referencedFacts.equals(byId.keySet()));
        for (var keyword : keywords) {
            require(allItems.add(keyword.id()) && citationIds.containsAll(keyword.citationIds())); safeText(keyword.text(), 64);
        }
        for (var conflict : conflicts) {
            for (var alternative : conflict.alternatives()) {
                safeText(alternative.value(), 4096); require(citationIds.containsAll(alternative.citationIds()));
            }
            if (conflict.selectedValue() != null) {
                boolean selected = false;
                for (var fact : facts) if (fact.field() == conflict.field() && fact.value().equals(conflict.selectedValue())) selected = true;
                require(selected);
            }
        }
        if (description != null) require(citationIds.containsAll(description.citationIds()));
        boolean complete = fields.values().stream().allMatch(f -> f.applicability() == Applicability.NOT_APPLICABLE
            || (f.applicability() == Applicability.APPLICABLE && f.status() == FieldStatus.PRESENT));
        if (status == Status.READY) require(complete);
        if (status == Status.PARTIAL) require(!complete);
        var bound = new EnumMap<Field, NeutralFieldSummary>(Field.class);
        if (fieldSummaries != null) for (var entry : fieldSummaries.entrySet()) {
            var state = fields.get(entry.getKey()); var summary = entry.getValue();
            if (state != null && summary != null && !state.factIds().isEmpty() && state.factIds().equals(summary.factIds()))
                bound.put(entry.getKey(), summary);
        }
        fieldSummaries = Map.copyOf(bound);
        practicalDetails = (practicalDetails==null?NeutralPracticalDetails.empty():practicalDetails).boundTo(fields);
    }
    public boolean terminal() { return switch (status) { case READY, PARTIAL, FAILED, SKIPPED -> true; default -> false; }; }
    public void requireTerminalAt(Instant terminalAt) {
        require(terminal()); second(terminalAt);
        require(status == Status.SKIPPED || terminalAt.equals(researchedAt));
    }
    public static NeutralEnrichmentResult empty(Status status, Reason reason, Instant researchedAt) {
        var fields = new EnumMap<Field, FieldState>(Field.class);
        PRACTICAL.forEach(field -> fields.put(field, FieldState.unknown()));
        return new NeutralEnrichmentResult(status, POLICY, researchedAt, reason, fields,
            List.of(), List.of(), List.of(), List.of(), List.of(), null);
    }
    static List<UUID> ids(List<UUID> ids, int min, int max) {
        ids = List.copyOf(ids); require(ids.size() >= min && ids.size() <= max && new HashSet<>(ids).size() == ids.size()); return ids;
    }
    static void second(Instant value) {
        require(value != null && value.getNano() == 0 && !value.isBefore(Instant.EPOCH)
            && value.isBefore(Instant.parse("+10000-01-01T00:00:00Z")));
    }
    static void digest(String value) { require(value != null && value.matches("[0-9a-f]{64}")); }
    static void safeText(String value, int maxBytes) {
        require(value != null && !value.isBlank() && value.indexOf('\0') < 0
            && value.getBytes(StandardCharsets.UTF_8).length <= maxBytes
            && !value.toLowerCase(Locale.ROOT).matches("(?s).*(?:https?://|data:image/|<script|<html).*"));
        for (int i=0; i<value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) { require(i+1 < value.length() && Character.isLowSurrogate(value.charAt(++i))); }
            else require(!Character.isLowSurrogate(c));
        }
    }
    static void origin(String value) {
        require(value != null && value.length() <= 253);
        try {
            URI uri = URI.create(value);
            require("https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null
                && uri.getPort() == -1 && uri.getRawPath().isEmpty() && uri.getRawQuery() == null && uri.getRawFragment() == null
                && value.equals("https://" + uri.getHost().toLowerCase(Locale.ROOT)));
        } catch (RuntimeException failure) { throw invalid(); }
    }
    static void require(boolean condition) { if (!condition) throw invalid(); }
    static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid neutral enrichment metadata"); }
    @Override public String toString() { return "NeutralEnrichmentResult[<redacted>]"; }
}
