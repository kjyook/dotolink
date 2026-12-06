package com.pinpop.placeenrichment.domain.mapfirst;

import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;

/** Removes disallowed optional material before generation, including every contributor of a derived item. */
public final class NeutralOptionalMaterials {
    private NeutralOptionalMaterials() { }
    public record Allowed(Map<UUID, MapFirstDescription.Material> items, Map<Source, Set<String>> fields) {
        public Allowed { items = Collections.unmodifiableMap(new LinkedHashMap<>(items)); fields = Map.copyOf(fields); }
        @Override public String toString() { return "OptionalMaterials[<redacted>]"; }
    }
    public static Allowed select(NeutralPracticalCompletion state, Map<Source, ? extends EnrichmentSourceAuthority> profiles, String output, Instant now) {
        Map<UUID, Source> citations = new HashMap<>();
        state.citations().forEach(c -> citations.put(c.id(), c.sourceKind() == NeutralEnrichmentResult.SourceKind.NAVER_PLACE_OBSERVATION ? Source.NAVER_PUBLIC_HTML : Source.TAVILY_WEB));
        Map<UUID, MapFirstDescription.Material> candidates = new LinkedHashMap<>();
        Set<MapFirstTypes.Field> unresolved = EnumSet.noneOf(MapFirstTypes.Field.class);
        state.conflicts().stream().filter(c -> c.selectionReason().equals("UNRESOLVED")).forEach(c -> unresolved.add(c.field()));
        state.facts().stream().filter(f -> !unresolved.contains(f.field())).forEach(f -> candidates.put(f.id(), new MapFirstDescription.Material(f.field().name(), f.value(), f.citationIds())));
        state.keywords().forEach(k -> candidates.put(k.id(), new MapFirstDescription.Material("FEATURE_REVIEW", k.text(), k.citationIds())));
        Map<UUID, MapFirstDescription.Material> allowed = new LinkedHashMap<>(); Map<Source, Set<String>> used = new EnumMap<>(Source.class);
        for (var entry : candidates.entrySet()) {
            String field = NeutralPracticalCompletion.fieldName(MapFirstTypes.Field.valueOf(entry.getValue().field()));
            Set<Source> sources = EnumSet.noneOf(Source.class); boolean permitted = true;
            for (UUID id : entry.getValue().citationIds()) {
                Source source = citations.get(id); var profile = source == null ? null : profiles.get(source);
                if (profile == null || !profile.permitsDerived(output, now) || !profile.permits(Capability.MODEL_INPUT, List.of(field), now)) { permitted = false; break; }
                sources.add(source);
            }
            if (!permitted) continue;
            Set<Source> all = EnumSet.noneOf(Source.class); all.addAll(used.keySet()); all.addAll(sources);
            if (all.size() > 1 && all.stream().anyMatch(source -> !profiles.get(source).capabilities().contains(Capability.COMBINE_SOURCES))) continue;
            allowed.put(entry.getKey(), entry.getValue());
            for (Source source : sources) used.computeIfAbsent(source, unused -> new HashSet<>()).add(field);
        }
        var fields = new EnumMap<Source, Set<String>>(Source.class); used.forEach((source, values) -> fields.put(source, Set.copyOf(values)));
        return new Allowed(allowed, fields);
    }
    public record Sentence(String text, List<UUID> itemRefs) { public Sentence { itemRefs = List.copyOf(itemRefs); } }
    /** Malformed optional prose is isolated from the practical graph and never repaired by another call. */
    public static NeutralEnrichmentResult.Description description(List<Sentence> sentences, Map<UUID, MapFirstDescription.Material> materials) {
        if (sentences == null || sentences.isEmpty()) return null;
        try {
            if (sentences.size() > 2) return null;
            Set<UUID> citations = new LinkedHashSet<>(); List<String> text = new ArrayList<>();
            for (Sentence sentence : sentences) {
                if (sentence.text() == null || sentence.text().isBlank() || sentence.itemRefs().isEmpty() || sentence.itemRefs().size() > 48
                    || new HashSet<>(sentence.itemRefs()).size() != sentence.itemRefs().size()) return null;
                MapFirstDescription.requireText(sentence.text()); text.add(sentence.text());
                for (UUID id : sentence.itemRefs()) { var item = materials.get(id); if (item == null) return null; citations.addAll(item.citationIds()); }
            }
            String joined = String.join(" ", text); MapFirstDescription.requireText(joined);
            if (citations.isEmpty() || citations.size() > 5) return null;
            return new NeutralEnrichmentResult.Description(joined, List.copyOf(citations));
        } catch (RuntimeException malformed) { return null; }
    }
}
