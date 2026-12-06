package com.pinpop.placeenrichment.application.service.mapfirst;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstCompletionPolicy.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Branch.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.net.URI;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates;
import com.pinpop.placeenrichment.application.port.out.MapFirstEnrichmentPort;
import com.pinpop.placeenrichment.application.port.out.MapFirstSourcePort;
import com.pinpop.placeenrichment.application.port.out.MapFirstModelPort;
import com.pinpop.placeenrichment.application.port.out.MapFirstProviderFailure;
import com.pinpop.placeenrichment.domain.mapfirst.KakaoMapEvidence;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCompletionPolicy;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidenceSet;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSelectionRecovery;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstConflictPolicy;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Stage;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Outcome;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason;

/** Bounded synchronous work inside the existing asynchronous worker, not a new executor. */
public final class MapFirstEnrichmentService implements MapFirstEnrichmentPort {
	private final MapFirstSourcePort sources;
	private final MapFirstModelPort model;
	public MapFirstEnrichmentService(MapFirstSourcePort sources, MapFirstModelPort model) {
		this.sources = Objects.requireNonNull(sources); this.model = Objects.requireNonNull(model);
	}
	@Override public Result enrich(Input input) { return enrich(input, null); }
	@Override public WithImages enrichWithImages(Input input) {
		var images = new ImageAcquisition();
		try {
			Result result = enrich(input, images);
			return new WithImages(result, result.hardStop() ? MapFirstImageCandidates.empty()
					: MapFirstImageCandidates.select(images.accepted, images.pages));
		} finally { images.pages.clear(); images.accepted = List.of(); }
	}
	private static final class ImageAcquisition {
		final List<MapFirstImageCandidates.Page> pages = new ArrayList<>();
		List<URI> accepted = List.of();
	}
	private Result enrich(Input input, ImageAcquisition images) {
		Candidate mapFacts = candidate(List.of());
		Candidate webFacts = candidate(List.of());
		List<MapFirstConflictPolicy.ConflictDecision> conflicts = new ArrayList<>();
		List<Warning> warnings = new ArrayList<>();
		List<MechanicalRejection> rejected = new ArrayList<>();
		try {
			input.control().check();
			KakaoMapEvidence.Capture capture;
			MapFirstDiagnosticContext.report(Stage.CAPTURE, MAP_CAPTURE, Outcome.STARTED, Reason.REQUEST_STARTED);
			try { capture = KakaoMapEvidence.capture(input.kakaoPlaceId(), images == null
					? sources.map(input.kakaoPlaceId(), input.control())
					: sources.mapWithImages(input.kakaoPlaceId(), input.control(), images.pages::add)); }
			catch (MapFirstProviderFailure failure) {
				MapFirstDiagnosticContext.report(Stage.CAPTURE, MAP_CAPTURE, Outcome.THROWN,
						MapFirstDiagnosticContext.providerReason(failure.reason().name()));
				if (failure.hardStop()) throw failure;
				capture = KakaoMapEvidence.capture(input.kakaoPlaceId(), new BasicBatch(List.of(), List.of()));
				warnings.add(new Warning(WarningCode.STAGE_FAILURE, null));
			}
			MapFirstDiagnosticContext.captureResult(capture);
			if (capture.inputLimited())
				MapFirstDiagnosticContext.report(Stage.MODEL, MAP_MODEL, Outcome.SKIPPED, Reason.INPUT_LIMIT);
			if (capture.hardStop() || capture.inputLimited())
				return result(mapFacts, conflicts, warnings, rejected, true);
			if (capture.usable()) {
				if (images != null) images.accepted = List.of(KakaoMapEvidence.placeUrl(input.kakaoPlaceId()));
				try {
					input.control().check();
					ModelOutput output = generate(new MapFirstModelPort.Generation(MapFirstModelPort.Stage.MAP,
							input.target(), OBJECTIVE_FIELDS, List.of(), capture, capture.flashInput(), input.control()));
					Assessment assessed = assess(MapFirstEvidenceSet.of(input.target(), capture, List.of()), output, OBJECTIVE_FIELDS);
					mapFacts = namespaced(assessed.candidate(), "map-");
					conflicts.addAll(assessed.conflicts()); warnings.addAll(assessed.warnings()); rejected.addAll(assessed.rejections());
				}
				catch (MapFirstProviderFailure failure) {
					MapFirstDiagnosticContext.report(Stage.MODEL, MAP_MODEL, Outcome.THROWN,
							MapFirstDiagnosticContext.providerReason(failure.reason().name()));
					if (failure.hardStop()) throw failure;
					warnings.add(new Warning(WarningCode.STAGE_FAILURE, null));
				}
			}
			else {
				MapFirstDiagnosticContext.report(Stage.MODEL, MAP_MODEL, Outcome.SKIPPED,
						MapFirstDiagnosticContext.captureReason(capture.outcome()));
				warnings.add(new Warning(WarningCode.STAGE_FAILURE, null));
			}
			if (missingFields(mapFacts).isEmpty() && !missingKeywords(mapFacts)) {
				input.control().check();
				warnings.add(new Warning(WarningCode.SKIPPED, null));
				MapFirstDiagnosticContext.report(Stage.SEARCH, WEB_SEARCH, Outcome.SKIPPED, Reason.MAP_COMPLETE);
				return result(mapFacts, conflicts, warnings, rejected, false);
			}
			Set<Field> missing = missingFields(mapFacts);
			input.control().check();
			MapFirstDiagnosticContext.report(Stage.SEARCH, WEB_SEARCH, Outcome.STARTED, Reason.REQUEST_STARTED);
			SearchAcquisition search = images == null ? sources.search(input.target(), missing, input.control())
					: sources.searchWithImages(input.target(), missing, input.control(), images.pages::add);
			if (!search.downstreamAllowed()) {
				MapFirstDiagnosticContext.report(Stage.SELECTION, SOURCE_SELECT, Outcome.SKIPPED,
						search.outcome() == SearchAcquisitionOutcome.SEARCH_RESPONSE_TOO_LARGE ? Reason.RESPONSE_TOO_LARGE : Reason.SEARCH_FAILED);
				warnings.add(new Warning(WarningCode.STAGE_FAILURE, null));
				return result(mapFacts, conflicts, warnings, rejected, false);
			}
			TargetSelection target = new ExactTargetSelector().identify(input.target(), search.sources());
			List<SearchSource> selected = target.outcome() == TargetSelectionOutcome.NAME_MATCHED
					? new SourceSelector().select(input.target(), target).selected() : List.of();
			if (selected.isEmpty() && !search.sources().isEmpty()) {
				MapFirstDiagnosticContext.report(Stage.SELECTION, SELECT_RECOVERY, Outcome.STARTED, Reason.REQUEST_STARTED);
				input.control().check();
				var selection = new MapFirstModelPort.Selection(input.target(), search.sources(), input.control());
				checkRequestBytes(model.requestBytes(selection));
				input.control().check();
				var reply = model.select(selection);
				MapFirstSelectionRecovery.Result recovery;
				try { recovery = MapFirstSelectionRecovery.validate(input.target(), search.sources(), reply); }
				catch (IllegalArgumentException invalid) {
					MapFirstDiagnosticContext.report(Stage.SELECTION, ENRICH_RECOVERY_INVALID, Outcome.REJECTED, Reason.CONTENT_INVALID);
					warnings.add(new Warning(WarningCode.STAGE_FAILURE, null));
					return result(mapFacts, conflicts, warnings, rejected, false);
				}
				selected = recovery.selected();
				if (!recovery.rejectedUnselected().isEmpty())
					warnings.add(new Warning(WarningCode.REJECTED_ITEM, null));
			}
			if (selected.isEmpty()) {
				MapFirstDiagnosticContext.report(Stage.MODEL, WEB_MODEL, Outcome.SKIPPED, Reason.NO_SELECTED_SOURCE);
				return result(mapFacts, conflicts, warnings, rejected, false);
			}
			List<SourceAcquisition> web;
			if (missing.isEmpty()) {
				MapFirstDiagnosticContext.report(Stage.EXTRACTION, SOURCE_ACQUIRE, Outcome.SKIPPED, Reason.KEYWORD_ONLY);
				web = selected.stream().map(diagnosticInput -> MapFirstEvidenceSet.snippet(diagnosticInput)).toList();
			}
			else {
				input.control().check();
				MapFirstDiagnosticContext.report(Stage.EXTRACTION, SOURCE_ACQUIRE, Outcome.STARTED, Reason.REQUEST_STARTED);
				AcquisitionBatch batch = images == null ? sources.acquire(input.target(), selected, input.control())
						: sources.acquireWithImages(input.target(), selected, input.control(), images.pages::add);
				require(batch.sources().stream().map(source -> source.source().document().sourceId()).collect(
						java.util.stream.Collectors.toSet()).equals(selected.stream().map(source -> source.document().sourceId())
								.collect(java.util.stream.Collectors.toSet())), "acquisition must belong to selected sources");
				for (SourceAcquisition acquired : batch.sources()) {
					SearchSource original = selected.stream().filter(source -> source.document().sourceId()
							.equals(acquired.source().document().sourceId())).findFirst().orElseThrow();
					require(original.equals(acquired.source()), "acquisition source/proof changed");
				}
				web = batch.sources();
			}
			if (images != null) {
				List<URI> accepted = new ArrayList<>(images.accepted);
				for (SearchSource source : selected) {
					boolean usable = missing.isEmpty() || web.stream().anyMatch(acquired -> acquired.source().equals(source)
							&& acquired.outcome().usable());
					if (usable && !accepted.contains(source.document().url())) accepted.add(source.document().url());
				}
				images.accepted = List.copyOf(accepted);
			}
			MapFirstEvidenceSet evidence = MapFirstEvidenceSet.of(input.target(), capture, web);
			List<SourceDocument> documents = new ArrayList<>(capture.sources());
			for (SourceAcquisition source : web) if (source.evidence() != null) {
				// Use the same bounded wrapping as extraction; keyword-only views never issue Extract.
				documents.add(com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.modelDocument(
						input.target(), source, documents.size()));
			}
			if (documents.isEmpty()) {
				MapFirstDiagnosticContext.report(Stage.MODEL, WEB_MODEL, Outcome.SKIPPED, Reason.NO_MODEL_DOCUMENT);
				return result(mapFacts, conflicts, warnings, rejected, false);
			}
			requireDocumentsBound(documents);
			input.control().check();
			ModelOutput output = generate(new MapFirstModelPort.Generation(MapFirstModelPort.Stage.WEB,
					input.target(), missing, mapFacts.facts(), capture, new FlashInput(FlashInputOutcome.READY, documents), input.control()));
			Assessment assessed = assess(evidence, output, missing);
			webFacts = assessed.candidate();
			conflicts.addAll(assessed.conflicts()); warnings.addAll(assessed.warnings()); rejected.addAll(assessed.rejections());
			Merge merged = MapFirstCompletionPolicy.merge(mapFacts, webFacts, output.keywordMerges());
			warnings.addAll(merged.warnings()); warnings.add(new Warning(WarningCode.SUPPLEMENTED, null));
			rejected.addAll(merged.rejections());
			input.control().check();
			return result(merged.candidate(), conflicts, warnings, rejected, false);
		}
		catch (MapFirstProviderFailure failure) {
			MapFirstDiagnosticContext.report(Stage.MODEL, ENRICH_PROVIDER_FAILURE, Outcome.THROWN,
					MapFirstDiagnosticContext.providerReason(failure.reason().name()));
			warnings.add(new Warning(WarningCode.STAGE_FAILURE, null));
			return result(MapFirstCompletionPolicy.merge(mapFacts, webFacts, List.of()).candidate(),
					conflicts, warnings, rejected, failure.hardStop());
		}
		catch (RuntimeException invalid) {
			MapFirstDiagnosticContext.unexpected(ENRICH_UNEXPECTED);
			// Do not leak a thrown provider payload or continue after an unknown protocol failure.
			warnings.add(new Warning(WarningCode.STAGE_FAILURE, null));
			return result(MapFirstCompletionPolicy.merge(mapFacts, webFacts, List.of()).candidate(),
					conflicts, warnings, rejected, true);
		}
	}
	private static void requireDocumentsBound(List<SourceDocument> documents) {
		require(documents.size() <= 5 && documents.stream().map(diagnosticInput -> diagnosticInput.sourceId()).distinct().count()
				== documents.size(), "map/web input collision or cap");
	}
	private ModelOutput generate(MapFirstModelPort.Generation input) {
		MapFirstDiagnosticContext.report(Stage.MODEL, input.stage() == MapFirstModelPort.Stage.MAP ? MAP_MODEL : WEB_MODEL,
				Outcome.STARTED, Reason.REQUEST_STARTED);
		checkRequestBytes(model.requestBytes(input));
		input.control().check();
		ModelOutput output = Objects.requireNonNull(model.generate(input));
		CandidateOutcome outcome = output.candidate().outcome();
		MapFirstDiagnosticContext.report(Stage.MODEL, GENERATE_CANDIDATE_OUTCOME,
				outcome == CandidateOutcome.SUCCESS || outcome == CandidateOutcome.PARTIAL ? Outcome.RETURNED
						: outcome == CandidateOutcome.NO_FACTS ? Outcome.SKIPPED : Outcome.REJECTED,
				outcome == CandidateOutcome.INPUT_LIMIT ? Reason.INPUT_LIMIT : outcome == CandidateOutcome.NO_FACTS
						? Reason.CANDIDATE_EMPTY : outcome == CandidateOutcome.SUCCESS ? Reason.CANDIDATE_COMPLETE
								: outcome == CandidateOutcome.PARTIAL ? Reason.CANDIDATE_INCOMPLETE : Reason.INVALID_OUTPUT);
		if (outcome != CandidateOutcome.SUCCESS && outcome != CandidateOutcome.PARTIAL && outcome != CandidateOutcome.NO_FACTS)
			throw new MapFirstProviderFailure(outcome == CandidateOutcome.INPUT_LIMIT
					? MapFirstProviderFailure.Reason.INPUT_LIMIT : MapFirstProviderFailure.Reason.INVALID_OUTPUT,
					false, outcome == CandidateOutcome.INPUT_LIMIT);
		return output;
	}
	private static void checkRequestBytes(int requestBytes) {
		require(requestBytes > 0, "invalid prepared request size");
		if (requestBytes > REQUEST_BYTE_CAP)
			throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INPUT_LIMIT, false, true);
	}
	private static Result result(Candidate candidate, List<MapFirstConflictPolicy.ConflictDecision> conflicts,
			List<Warning> warnings, List<MechanicalRejection> rejected, boolean hardStop) {
		return new Result(candidate, conflicts, warnings, rejected, hardStop);
	}
}
