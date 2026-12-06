package com.pinpop.savedplacecard.infrastructure.query;

import java.time.Instant;
import java.util.*;
import com.pinpop.savedplacecard.domain.query.MapFirstEnrichmentRecord;
import com.pinpop.savedplacecard.domain.query.MapFirstEnrichmentRecord.*;
import tools.jackson.databind.JsonNode;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticContext;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort;

/** Jackson/SQL shape mapping stays outside application public ports. */
final class StoredMapFirstEnrichmentReader {
	private StoredMapFirstEnrichmentReader() { }
	static MapFirstEnrichmentRecord read(String status, Instant researchedAt, JsonNode facts, JsonNode citations, JsonNode metadata) {
		try { return readGraph(status, researchedAt, facts, citations, metadata); }
		catch (RuntimeException invalidStoredGraph) {
			// Includes UUID/date/record-constructor guards, not just Jackson shape rejection.
			SavedPlaceCardDiagnosticContext.report(SavedPlaceCardDiagnosticPort.Boundary.METADATA_VALIDATE,
					SavedPlaceCardDiagnosticPort.Outcome.REJECTED, SavedPlaceCardDiagnosticPort.Reason.INVALID_METADATA);
			throw invalidStoredGraph;
		}
	}
	private static MapFirstEnrichmentRecord readGraph(String status, Instant researchedAt, JsonNode facts, JsonNode citations, JsonNode metadata) {
		SavedPlaceCardDiagnosticContext.report(SavedPlaceCardDiagnosticPort.Boundary.METADATA_READ,
				SavedPlaceCardDiagnosticPort.Outcome.STARTED, SavedPlaceCardDiagnosticPort.Reason.MAP_FIRST);
		List<Fact> values = new ArrayList<>(); List<Keyword> keywords = new ArrayList<>(); Set<UUID> storedIds = new HashSet<>();
		for (JsonNode f : array(facts, 48)) {
			exact(f, "id", "type", "value", "citationIds"); exact(f.get("value"), "text");
			if (!storedIds.add(UUID.fromString(text(f.get("id"))))) throw invalid();
			String type = text(f.get("type")), value = text(f.get("value").get("text"));
			if (type.equals("SIGNATURE_FEATURE")) keywords.add(new Keyword(value, ids(f.get("citationIds"))));
			else values.add(new Fact(UUID.fromString(text(f.get("id"))), switch (type ){
				case "REPRESENTATIVE_MENU" -> "MENU"; case "PRICE_RANGE" -> "PRICE"; case "PARKING" -> "PARKING";
				case "BUSINESS_HOURS" -> "BUSINESS_HOURS"; default -> { throw invalid(); }
			}, value, ids(f.get("citationIds"))));
		}
		List<Citation> sources = new ArrayList<>();
		for (JsonNode c : array(citations, 5)) {
			exact(c, "id", "sourceKind", "retrievalMethod", "sourceUrl", "sourceTitle", "publishedAt", "observedAt");
			sources.add(new Citation(UUID.fromString(text(c.get("id"))), text(c.get("sourceKind")), text(c.get("retrievalMethod")),
					text(c.get("sourceUrl")), nullable(c.get("sourceTitle")), c.get("publishedAt").isNull() ? null : Instant.parse(text(c.get("publishedAt"))), Instant.parse(text(c.get("observedAt")))));
		}
		if (metadata != null && metadata.has("descriptionGeneration")) exact(metadata, "conflicts", "warnings", "descriptionGeneration");
        else exact(metadata, "conflicts", "warnings");
        List<Conflict> conflicts = new ArrayList<>(); List<Warning> warnings = new ArrayList<>();
		for (JsonNode c : array(metadata.get("conflicts"), 32)) {
			exact(c, "field", "alternatives", "selectedValue", "selectionReason"); List<Alternative> alternatives = new ArrayList<>();
			for (JsonNode a : array(c.get("alternatives"), 48)) { exact(a, "value", "citationIds"); alternatives.add(new Alternative(text(a.get("value")), ids(a.get("citationIds")))); }
			conflicts.add(new Conflict(text(c.get("field")), alternatives, nullable(c.get("selectedValue")), text(c.get("selectionReason"))));
		}
		for (JsonNode w : array(metadata.get("warnings"), 512)) { exact(w, "code", "field"); warnings.add(new Warning(text(w.get("code")), nullable(w.get("field")))); }
		MapFirstEnrichmentRecord base = new MapFirstEnrichmentRecord(status, researchedAt, values, sources, keywords, conflicts, warnings);
        Description description = optionalDescription(metadata.get("descriptionGeneration"), facts, base);
        MapFirstEnrichmentRecord record = new MapFirstEnrichmentRecord(status, researchedAt, values, sources, keywords, conflicts, warnings, description);
		SavedPlaceCardDiagnosticContext.report(SavedPlaceCardDiagnosticPort.Boundary.METADATA_VALIDATE,
				SavedPlaceCardDiagnosticPort.Outcome.PASSED, SavedPlaceCardDiagnosticPort.Reason.MAP_FIRST,
				SavedPlaceCardDiagnosticPort.Field.NONE, facts.size() + citations.size(), values.size() + keywords.size(), 0, true);
		return record;
	}
    private static Description optionalDescription(JsonNode row, JsonNode facts, MapFirstEnrichmentRecord base) {
        if (row == null) return null;
        try {
            exact(row, "policyVersion", "status", "reason", "text", "itemRefs", "citationIds");
            if (!text(row.get("policyVersion")).equals("map-first-description.v1")) throw invalid();
            String status = text(row.get("status")), reason = text(row.get("reason"));
            var refs = descriptionIds(row.get("itemRefs"), 48);
            var citations = descriptionIds(row.get("citationIds"), 5);
            if (!status.equals("GENERATED")) {
                Set<String> reasons = switch (status) {
                    case "SKIPPED" -> Set.of("NO_MATERIAL", "INSUFFICIENT_BUDGET", "EMPTY_OUTPUT", "SLOT_CONSUMED", "PRIOR_STAGE_STOPPED");
                    case "FAILED" -> Set.of("TIMED_OUT", "RATE_LIMITED", "UNAVAILABLE", "SAFETY_REJECTED", "INVALID_JSON", "INVALID_SCHEMA", "INVALID_REFERENCES");
                    default -> throw invalid();
                };
                if (!reasons.contains(reason) || !row.get("text").isNull() || !refs.isEmpty() || !citations.isEmpty()) throw invalid();
                return null;
            }
            if (!reason.equals("GENERATED") || refs.isEmpty()) throw invalid();
            Set<String> unresolved = new HashSet<>();
            base.conflicts().stream().filter(c -> c.selectionReason().equals("UNRESOLVED")).forEach(c -> unresolved.add(c.field()));
            Set<UUID> excluded = new HashSet<>();
            base.facts().stream().filter(f -> unresolved.contains(f.field())).forEach(f -> excluded.add(f.id()));
            Map<UUID, List<UUID>> permitted = new HashMap<>();
            for (var f : facts) {
                UUID id = UUID.fromString(text(f.get("id")));
                if (!excluded.contains(id)) permitted.put(id, ids(f.get("citationIds")));
            }
            Set<UUID> expected = new HashSet<>();
            for (UUID id : refs) {
                if (!permitted.containsKey(id)) throw invalid();
                expected.addAll(permitted.get(id));
            }
            if (!expected.equals(new HashSet<>(citations))) throw invalid();
            return new Description(text(row.get("text")), citations);
        } catch (RuntimeException invalidDescriptionOnly) {
            SavedPlaceCardDiagnosticContext.report(SavedPlaceCardDiagnosticPort.Boundary.METADATA_VALIDATE,
                    SavedPlaceCardDiagnosticPort.Outcome.REJECTED, SavedPlaceCardDiagnosticPort.Reason.INVALID_METADATA);
            return null;
        }
    }
    private static List<UUID> descriptionIds(JsonNode row, int cap) {
        List<UUID> values = new ArrayList<>();
        for (var value : array(row, cap)) {
            String literal = text(value); UUID id = UUID.fromString(literal);
            if (!id.toString().equals(literal) || values.contains(id)) throw invalid();
            values.add(id);
        }
        return List.copyOf(values);
    }
	private static void exact(JsonNode row, String... keys) { if (row == null || !row.isObject() || row.size() != keys.length || Arrays.stream(keys).anyMatch(k -> !row.has(k))) throw invalid(); }
	private static JsonNode array(JsonNode row, int cap) { if (row == null || !row.isArray() || row.size() > cap) throw invalid(); return row; }
	private static List<UUID> ids(JsonNode row) { List<UUID> ids = new ArrayList<>(); for (var id : array(row, 3)) ids.add(UUID.fromString(text(id))); return List.copyOf(ids); }
	private static String text(JsonNode value) { if (value == null || !value.isTextual()) throw invalid(); return value.textValue(); }
	private static String nullable(JsonNode value) { if (value == null) throw invalid(); return value.isNull() ? null : text(value); }
	private static IllegalArgumentException invalid() {
		return new IllegalArgumentException("invalid stored map-first read graph");
	}
}
