package com.pinpop.placeenrichment.domain.mapfirst;

import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;

/** Practical completion for the explicit neutral profile; optional material never creates missing fields. */
public final class NeutralPracticalCompletion {
    private final Supplier<UUID> ids;
    private final Map<Field, FieldState> fields = new EnumMap<>(Field.class);
    private final List<MapFirstSnapshot.Fact> facts = new ArrayList<>();
    private final List<Citation> citations = new ArrayList<>();
    private final List<MapFirstSnapshot.Keyword> keywords = new ArrayList<>();
    private final List<MapFirstSnapshot.Conflict> conflicts = new ArrayList<>();
    private final List<Warning> warnings = new ArrayList<>();
    private final Set<String> applicabilityFields;
    private Description description;
    private Reason practicalFailure;
    public NeutralPracticalCompletion(TargetProfile target, NaverPlaceObservation observation, EnrichmentSourceAuthority profile, Instant now) {
        this(target, observation, profile, now, UUID::randomUUID);
    }
    NeutralPracticalCompletion(TargetProfile target, NaverPlaceObservation observation, EnrichmentSourceAuthority profile, Instant now, Supplier<UUID> ids) {
        this.ids = Objects.requireNonNull(ids);
        Applicability menu = menuApplicability(target.target().category(), observation);
        // Category-only evidence still contributes even when it produces no fact or photo.
        boolean storedApplicability = Set.of("food", "cafe", "exhibition").contains(NaverDirectIdentity.normalize(target.target().category()));
        applicabilityFields = !storedApplicability && menu != Applicability.UNKNOWN
            ? Set.of(observation.menuApplicability() == NaverPlaceObservation.MenuApplicability.UNKNOWN ? "menus" : "category") : Set.of();
        for (Field field : PRACTICAL) {
            Applicability applicable = field == Field.MENU || field == Field.PRICE ? menu : Applicability.APPLICABLE;
            fields.put(field, new FieldState(applicable, applicable == Applicability.NOT_APPLICABLE ? FieldStatus.NOT_APPLICABLE : FieldStatus.UNKNOWN, List.of()));
        }
        if (menu == Applicability.UNKNOWN) warning(WarningCode.APPLICABILITY_UNKNOWN, Field.MENU);
        if (!observation.usable()) {
            warning(observation.failure() == NaverPlaceObservation.Failure.IDENTITY_UNVERIFIED ? WarningCode.IDENTITY_UNVERIFIED : WarningCode.STAGE_FAILURE, null);
            return;
        }
        Citation citation = new Citation(ids.get(), SourceKind.NAVER_PLACE_OBSERVATION, RetrievalMethod.NAVER_DIRECT_HTTP,
            "https://search.naver.com", observation.pageDigest(), observation.observedAt(), null);
        for (Field field : PRACTICAL.stream().sorted().toList()) {
            var evidence = observation.fields().get(field);
            if (observation.unverifiedFields().contains(field)) warning(WarningCode.NAVER_PARTIAL, field);
            if (fields.get(field).applicability() != Applicability.APPLICABLE || evidence.values().isEmpty()
                || !permitsFact(profile, field, now)) continue;
            List<UUID> factIds = new ArrayList<>();
            for (String value : evidence.values()) {
                if (facts.size() == 48) { warning(WarningCode.REJECTED_ITEM, field); break; }
                UUID id = ids.get(); facts.add(new MapFirstSnapshot.Fact(id, field, value, List.of(citation.id()))); factIds.add(id);
            }
            if (!factIds.isEmpty()) fields.put(field, new FieldState(Applicability.APPLICABLE, evidence.status(), factIds));
        }
        if (!facts.isEmpty()) citations.add(citation);
        if (!facts.isEmpty() && profile != null && profile.permits(Capability.PARSE_STRUCTURED_FACTS, List.of("keywords"), now)
                && profile.permitsDerived("keywords", now)) {
            for (String keyword : observation.keywords()) if (facts.size() + keywords.size() < 48 && keywords.size() < 16)
                keywords.add(new MapFirstSnapshot.Keyword(ids.get(), keyword, List.of(citation.id())));
        }
    }
    private static Applicability menuApplicability(String category, NaverPlaceObservation observation) {
        String stored = NaverDirectIdentity.normalize(category);
        if (Set.of("food", "cafe").contains(stored)) return Applicability.APPLICABLE;
        if (stored.equals("exhibition")) return Applicability.NOT_APPLICABLE;
        if (observation.usable()) {
            if (observation.menuApplicability() == NaverPlaceObservation.MenuApplicability.NON_FOOD) return Applicability.NOT_APPLICABLE;
            if (observation.menuApplicability() == NaverPlaceObservation.MenuApplicability.FOOD
                    || !observation.fields().get(Field.MENU).values().isEmpty()) return Applicability.APPLICABLE;
        }
        return Applicability.UNKNOWN;
    }
    public Set<Field> missing() {
        var missing = EnumSet.noneOf(Field.class);
        fields.forEach((field, state) -> { if (state.applicability() == Applicability.APPLICABLE && state.status() != FieldStatus.PRESENT) missing.add(field); });
        return Set.copyOf(missing);
    }
    public void confirmFoodMenus() {
        for (Field field : List.of(Field.MENU, Field.PRICE)) if (fields.get(field).applicability() == Applicability.UNKNOWN)
            fields.put(field, new FieldState(Applicability.APPLICABLE, FieldStatus.UNKNOWN, List.of()));
    }
    public Set<String> applicabilityFields() { return applicabilityFields; }
    public boolean hasPracticalFacts() { return !facts.isEmpty(); }
    public List<MapFirstSnapshot.Fact> facts() { return List.copyOf(facts); }
    public List<Citation> citations() { return List.copyOf(citations); }
    public List<MapFirstSnapshot.Conflict> conflicts() { return List.copyOf(conflicts); }
    public List<MapFirstSnapshot.Keyword> keywords() { return List.copyOf(keywords); }
    public Map<Field, FieldState> fields() { return Map.copyOf(fields); }
    public void warning(WarningCode code, Field field) { if (warnings.size() < 512) warnings.add(new Warning(code, field)); }
    /** Each complete supplement must stand alone; weekly schedules are never joined across sources. */
    public void supplement(Field field, FieldStatus status, List<MapFirstSnapshot.Fact> additions, List<Citation> sources,
            List<MapFirstSnapshot.Conflict> conflicts) {
        if (!missing().contains(field) || status != FieldStatus.PRESENT && status != FieldStatus.PARTIAL || additions.isEmpty()) return;
        if (additions.stream().anyMatch(fact -> fact.field() != field)) throw new IllegalArgumentException("supplement field mismatch");
        var existingIds = new HashSet<UUID>(); facts.forEach(fact -> existingIds.add(fact.id())); keywords.forEach(k -> existingIds.add(k.id()));
        var byCitation = new LinkedHashMap<UUID, Citation>(); citations.forEach(c -> byCitation.put(c.id(), c)); sources.forEach(c -> byCitation.putIfAbsent(c.id(), c));
        if (byCitation.size() > 5) throw new IllegalArgumentException("supplement citation cap");
        var reconciled = new ArrayList<>(conflicts);
        var consistency = NeutralSupplementConsistency.assess(field, facts, additions);
        if (consistency.incomplete()) status = FieldStatus.PARTIAL;
        if (consistency.conflict() != null) { reconciled.add(consistency.conflict()); warning(WarningCode.CONFLICT, field); }
        if (this.conflicts.stream().anyMatch(conflict -> conflict.field() == field && conflict.selectedValue() == null)) status = FieldStatus.PARTIAL;
        List<UUID> adopted = new ArrayList<>(fields.get(field).factIds()); boolean overflow = false;
        for (var fact : additions) {
            if (!existingIds.add(fact.id()) || !byCitation.keySet().containsAll(fact.citationIds())) throw new IllegalArgumentException("invalid supplement graph");
            int same = -1;
            for (int i = 0; i < facts.size(); i++) if (facts.get(i).field() == field && facts.get(i).value().equals(fact.value())) { same = i; break; }
            if (same >= 0) {
                var old = facts.get(same); var refs = new LinkedHashSet<>(old.citationIds()); refs.addAll(fact.citationIds());
                if (refs.size() > 3) { overflow = true; continue; }
                facts.set(same, new MapFirstSnapshot.Fact(old.id(), field, old.value(), List.copyOf(refs)));
                continue;
            }
            if (facts.size() + keywords.size() == 48 || field == Field.MENU && adopted.size() == 3) { overflow = true; continue; }
            facts.add(fact); adopted.add(fact.id());
        }
        if (adopted.isEmpty()) return;
        fields.put(field, new FieldState(Applicability.APPLICABLE, overflow ? FieldStatus.PARTIAL : status, adopted));
        Set<UUID> used = new HashSet<>(); facts.forEach(f -> used.addAll(f.citationIds())); keywords.forEach(k -> used.addAll(k.citationIds()));
        for (var conflict : this.conflicts) for (var alternative : conflict.alternatives()) used.addAll(alternative.citationIds());
        for (var conflict : reconciled) for (var alternative : conflict.alternatives()) used.addAll(alternative.citationIds());
        citations.clear(); for (var citation : byCitation.values()) if (used.contains(citation.id())) citations.add(citation);
        for (var conflict : reconciled) if (this.conflicts.size() < 32) this.conflicts.add(conflict);
        warning(WarningCode.SUPPLEMENTED, field);
    }
    public void keywords(List<MapFirstSnapshot.Keyword> additions) { keywords(additions, List.of()); }
    public void keywords(List<MapFirstSnapshot.Keyword> additions, List<Citation> sources) {
        var available = new LinkedHashMap<UUID, Citation>();
        citations.forEach(c -> available.put(c.id(), c)); sources.forEach(c -> available.putIfAbsent(c.id(), c));
        var retained = new LinkedHashSet<UUID>(); citations.forEach(c -> retained.add(c.id()));
        for (var keyword : additions) {
            if (keywords.size() == 16 || facts.size() + keywords.size() == 48) break;
            if (keywords.stream().anyMatch(old -> old.text().equals(keyword.text())) || !available.keySet().containsAll(keyword.citationIds())) continue;
            var refs = new LinkedHashSet<>(retained); refs.addAll(keyword.citationIds());
            if (refs.size() > 5) continue;
            keywords.add(keyword);
            // A validated keyword may be the only contribution from this source.
            for (var citation : available.values()) if (refs.contains(citation.id()) && retained.add(citation.id())) citations.add(citation);
        }
    }
    public void failure(Reason reason) { practicalFailure = Objects.requireNonNull(reason); }
    public void description(Description description) { this.description = description; }
    public NeutralEnrichmentResult finish(Instant terminalAt, Reason failure) {
        if (failure == Reason.STALE_TARGET || failure == Reason.CAPABILITY_EXPIRED || failure == Reason.OWNER_INACTIVE)
            return NeutralEnrichmentResult.empty(Status.SKIPPED, failure, null);
        if (practicalFailure != null) failure = practicalFailure;
        if (facts.isEmpty()) return new NeutralEnrichmentResult(Status.FAILED, POLICY, terminalAt,
            failure == null ? Reason.SOURCE_INCOMPLETE : failure, unknownFields(), List.of(), List.of(), List.of(), List.of(), warnings.stream().distinct().toList(), null);
        boolean ready = fields.values().stream().allMatch(f -> f.applicability() == Applicability.NOT_APPLICABLE || f.status() == FieldStatus.PRESENT);
        if (!ready) for (Field field : missing()) warning(WarningCode.SOURCE_INCOMPLETE, field);
        return new NeutralEnrichmentResult(ready ? Status.READY : Status.PARTIAL, POLICY, terminalAt, ready ? null : Reason.SOURCE_INCOMPLETE,
            fields, facts, citations, keywords, conflicts, warnings.stream().distinct().toList(), description);
    }
    private static Map<Field, FieldState> unknownFields() {
        var fields = new EnumMap<Field, FieldState>(Field.class); PRACTICAL.forEach(field -> fields.put(field, FieldState.unknown())); return fields;
    }
    public static String fieldName(Field field) { return switch (field) {
        case MENU -> "menus"; case PRICE -> "prices"; case PARKING -> "parking"; case BUSINESS_HOURS -> "businessHours"; case FEATURE_REVIEW -> "keywords";
    }; }
    public static boolean permitsFact(EnrichmentSourceAuthority profile, Field field, Instant now) {
        return profile != null && profile.permits(Capability.PERSIST_FACT_PROJECTION, List.of(fieldName(field)), now)
            && profile.capabilities().contains(Capability.DISPLAY_PROJECTION);
    }
}
