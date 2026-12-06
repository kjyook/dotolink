package com.pinpop.placeenrichment.application.port.out;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import com.pinpop.placeenrichment.domain.mapfirst.KakaoMapEvidence;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.FlashInput;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.SearchSource;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSelectionRecovery;

/** A runtime adapter will use the existing modelinference public capability, never direct HTTP. */
public interface MapFirstModelPort {
	String RESOURCE_ROOT = "place-enrichment/map-first-completion-v1/";
	/** Exact serialized request size, including system/schema/envelope and JSON escaping.
	 * Preparation is local: no provider dispatch, credential access, or content logging.
	 * The adapter must dispatch the same prepared bytes after this preflight. */
	int requestBytes(Generation input);
	int requestBytes(Selection input);
	ModelOutput generate(Generation input);
	MapFirstSelectionRecovery.Reply select(Selection input);
	enum Stage { MAP, WEB }
	record Generation(Stage stage, TargetProfile target, Set<Field> missing, List<CandidateFact> mapFacts,
			KakaoMapEvidence.Capture map, FlashInput sources, MapFirstEnrichmentPort.CallControl control) {
		public Generation {
			Objects.requireNonNull(stage); Objects.requireNonNull(target); Objects.requireNonNull(map);
			Objects.requireNonNull(sources); Objects.requireNonNull(control);
			missing = Set.copyOf(missing); mapFacts = List.copyOf(mapFacts);
		}
		public String systemResource() { return RESOURCE_ROOT + (stage == Stage.MAP ? "map-system-v1.txt" : "web-system-v1.txt"); }
		public String schemaResource() { return RESOURCE_ROOT + "candidate-output-schema-v1.json"; }
		@Override public String toString() { return "MapFirstGeneration[stage=" + stage + ", <redacted>]"; }
	}
	record Selection(TargetProfile target, List<SearchSource> sources, MapFirstEnrichmentPort.CallControl control) {
		public Selection { Objects.requireNonNull(target); sources = List.copyOf(sources); Objects.requireNonNull(control); }
		public String systemResource() { return RESOURCE_ROOT + "selection-system-v1.txt"; }
		public String schemaResource() { return RESOURCE_ROOT + "selection-output-schema-v1.json"; }
		@Override public String toString() { return "MapFirstSelectionInput[<redacted>]"; }
	}
}
