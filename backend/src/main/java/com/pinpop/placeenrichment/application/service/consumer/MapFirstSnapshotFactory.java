package com.pinpop.placeenrichment.application.service.consumer;

import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.application.port.out.MapFirstWorkerPort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.Job;
import com.pinpop.placeenrichment.domain.persistence.MapFirstSnapshot;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;

/** Project only mechanically accepted facts/conflicts; raw evidence locators stay request-local. */
public final class MapFirstSnapshotFactory {
	private MapFirstSnapshotFactory() { }
	public static MapFirstSnapshot create(Job job, MapFirstWorkerPort.Run run, Instant observedAt) {
        if (run.preparedSnapshot() != null) {
            var prepared = run.preparedSnapshot();
            if (!prepared.jobId().equals(job.id()) || !prepared.providerPlaceId().equals(job.providerPlaceId())
                    || !prepared.researchedAt().equals(observedAt) || !prepared.status().equals(run.result().serviceStatus().name())
                    || !job.hasDescriptionPolicy() || prepared.descriptionGeneration() == null)
                throw new IllegalArgumentException("prepared map-first identity drift");
            return prepared;
        }
		MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.SNAPSHOT, MapFirstDiagnosticEvent.Branch.SNAPSHOT_BEGIN,
				MapFirstDiagnosticEvent.Outcome.STARTED, MapFirstDiagnosticEvent.Reason.NONE);
		Map<String, MapFirstWorkerPort.Source> sources = new LinkedHashMap<>();
		for (var source : run.sources()) sources.put(source.document().sourceId(), source);
		Map<String, UUID> ids = new HashMap<>(); Map<String, MapFirstSnapshot.Citation> citations = new LinkedHashMap<>();
		for (var source : sources.values()) {
			boolean map = source.document().sourceId().startsWith("kakao-map-");
			String canonicalUrl = MapFirstSourceSelection.canonicalUrl(source.document().url());
			String key = canonicalUrl + "\n" + source.method();
			if (!citations.containsKey(key)) {
				String title = java.text.Normalizer.normalize(source.document().title().replaceAll("\\s+", " ").strip(), java.text.Normalizer.Form.NFC);
				if (map || title.isBlank() || MapFirstTypes.bytes(title) > 256) title = null;
				var published = map ? null : MapFirstConflictPolicy.publishedDate(source.document().publishedDate(), observedAt);
				Instant date = published == null || published.isBefore(java.time.LocalDate.of(1970, 1, 1)) ? null : published.atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
				String actualUrl = com.pinpop.placeenrichment.domain.research.CitationUrlCanonicalizer.canonicalize(source.document().url().toASCIIString()).value();
				citations.put(key, new MapFirstSnapshot.Citation(UUID.randomUUID(), map ? "KAKAO_MAP_PLACE_PAGE" : "GENERAL_WEB_PAGE", source.method(), actualUrl, title, date, observedAt));
			}
			ids.put(source.document().sourceId(), citations.get(key).id());
		}
		List<MapFirstSnapshot.Fact> facts = new ArrayList<>(); List<MapFirstSnapshot.Keyword> keywords = new ArrayList<>();
		for (CandidateFact fact : run.result().candidate().facts()) {
			List<UUID> linked = fact.evidence().stream().map(e -> citation(ids, e.sourceId())).distinct().toList();
			if (fact.field() == Field.FEATURE_REVIEW) keywords.add(new MapFirstSnapshot.Keyword(UUID.randomUUID(), fact.value(), linked));
			else facts.add(new MapFirstSnapshot.Fact(UUID.randomUUID(), fact.field(), fact.value(), linked));
		}
		List<MapFirstSnapshot.Conflict> conflicts = new ArrayList<>();
		for (var decision : run.result().conflicts()) {
			if (decision.claim().field() == Field.FEATURE_REVIEW || decision.status() == MapFirstConflictPolicy.ConflictStatus.INVALID_EVIDENCE) continue;
			List<MapFirstSnapshot.Alternative> alternatives = decision.claim().alternatives().stream().map(alt ->
					new MapFirstSnapshot.Alternative(alt.value(), List.of(citation(ids, alt.evidence().sourceId())))).toList();
			String value = decision.selectedValue();
			String reason = value == null ? "UNRESOLVED" : switch (decision.status() ){
				case SINGLETON -> "SINGLETON"; case OFFICIAL_PRIORITY -> "OFFICIAL";
				case LATEST_PRIORITY -> "LATEST"; case SCORE_PRIORITY -> "SCORE"; default -> "RETURN_ORDER";
			};
			conflicts.add(new MapFirstSnapshot.Conflict(decision.claim().field(), alternatives, value, reason));
		}
		List<MapFirstSnapshot.Warning> warnings = run.result().warnings().stream().map(w ->
				new MapFirstSnapshot.Warning(w.code().name(), w.field() == Field.FEATURE_REVIEW ? null : w.field())).distinct().toList();
		Set<UUID> used = new HashSet<>(); facts.forEach(f -> used.addAll(f.citationIds())); keywords.forEach(k -> used.addAll(k.citationIds()));
		conflicts.forEach(c -> {
			c.alternatives().forEach(a -> used.addAll(a.citationIds()));
		});
		MapFirstSnapshot snapshot = new MapFirstSnapshot(UUID.randomUUID(), job.id(), job.providerPlaceId(), run.result().serviceStatus().name(), observedAt,
				facts, citations.values().stream().filter(c -> used.contains(c.id())).toList(), keywords, conflicts, warnings);
		MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.SNAPSHOT, MapFirstDiagnosticEvent.Branch.SNAPSHOT_RETURN,
				MapFirstDiagnosticEvent.Outcome.RETURNED, MapFirstDiagnosticEvent.Reason.SNAPSHOT_BUILT);
		return snapshot;
	}
	private static UUID citation(Map<String, UUID> ids, String sourceId) {
		UUID id = ids.get(sourceId);
		if (id == null) MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.SNAPSHOT,
				MapFirstDiagnosticEvent.Branch.SNAPSHOT_BUILD, MapFirstDiagnosticEvent.Outcome.REJECTED,
				MapFirstDiagnosticEvent.Reason.CITATION_BINDING_MISSING);
		return Objects.requireNonNull(id);
	}
}
