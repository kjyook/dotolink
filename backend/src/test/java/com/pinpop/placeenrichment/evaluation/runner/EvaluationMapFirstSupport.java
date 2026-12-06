package com.pinpop.placeenrichment.evaluation.runner;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter;
import com.pinpop.placeenrichment.evaluation.core.KakaoMapEvidence;
import com.pinpop.placeenrichment.evaluation.core.MapFirstEnrichmentContract;
import com.pinpop.placeenrichment.evaluation.core.Search10CandidatePolicy;
import com.pinpop.placeenrichment.evaluation.core.Search10SelectionFallback;

/** Evidence-only projections for the existing policy; never transport/call receipts. */
final class EvaluationMapFirstSupport {
	private EvaluationMapFirstSupport() { }

	static Candidate empty(CandidateOutcome outcome) { return new Candidate(Arm.C, outcome, List.of(), 0); }

	static List<SourceAcquisition> mapViews(TargetProfile target, KakaoMapEvidence.Capture capture) {
		// Capture is already bound to the case's exact requested Kakao Place ID. Carry
		// that identity into each retained block; a review need not repeat the branch.
		var binding = new Search10SelectionFallback.Proof(target.target().name(), target.branchName(),
				target.branchName() == null ? BranchRelation.TARGET_BRANCH_UNSPECIFIED : BranchRelation.SAME_BRANCH,
				"SINGLE_STORE", List.of(), "exact_requested_kakao_place_id");
		return capture.sources().stream().map(document -> view(new SearchSource(document, PageKind.DETAIL,
				SourceTier.OTHER, capture.coverage(), ExplicitIdentity.none(), Map.of(), binding), EvidenceLayerKind.EXTRACT)).toList();
	}

	static List<SourceAcquisition> snippetViews(List<SearchSource> selected) {
		return selected.stream().map(source -> view(source, EvidenceLayerKind.SEARCH)).toList();
	}

	private static SourceAcquisition view(SearchSource source, EvidenceLayerKind kind) {
		SourceDocument document = source.document();
		LayeredEvidence evidence = new LayeredEvidence(document.sourceId(), document.url(), List.of(
				new EvidenceLayer(kind, document.title(), document.text(), document.publishedDate(),
						source.searchCoverage())), false);
		return new SourceAcquisition(source, kind == EvidenceLayerKind.EXTRACT
				? SourceAcquisitionOutcome.EXTRACT_USABLE : SourceAcquisitionOutcome.SEARCH_ONLY_USABLE,
				source.searchCoverage(), "policy_evidence_view", List.of(new Attempt(
						kind == EvidenceLayerKind.EXTRACT ? ExtractDepth.ADVANCED : ExtractDepth.BASIC,
						AttemptOutcome.SUCCESS, null, Duration.ZERO)), evidence);
	}

	static Search10CandidatePolicy.Assessment mapAssessment(TargetProfile target,
			KakaoMapEvidence.Capture capture, EvaluationCandidateAdapter.Search10Output output) {
		List<SourceAcquisition> views = mapViews(target, capture);
		if (views.isEmpty()) return new Search10CandidatePolicy.Assessment(
				new MechanicalValidation(output.candidate(), List.of()), List.of(), List.of(), 0, 0);
		MechanicalValidation raw = validateCandidate(output.candidate(), evidence(views));
		List<EvaluationCandidateAdapter.ConflictClaim> validConflicts = new ArrayList<>();
		List<Search10CandidatePolicy.ConflictDecision> blockConflicts = new ArrayList<>();
		for (var claim : output.conflicts()) {
			if (claim.alternatives().stream().allMatch(alternative -> capture.supports(claim.field(), alternative.evidence())))
				validConflicts.add(claim);
			else blockConflicts.add(new Search10CandidatePolicy.ConflictDecision(claim,
					Search10CandidatePolicy.ConflictStatus.INVALID_EVIDENCE, null, "map_block_evidence_rejected", null));
		}
		// Kakao platform registration numbers are not operator/official-store authority.
		var policy = new Search10CandidatePolicy().assess(target, policyProjection(views),
				new EvaluationCandidateAdapter.Search10Output(output.candidate(), validConflicts, List.of()), raw);
		MechanicalValidation blocks = MapFirstEnrichmentContract.validateMap(capture, policy.validation().candidate());
		List<MechanicalRejection> rejected = new ArrayList<>(policy.validation().rejections());
		rejected.addAll(blocks.rejections());
		List<Search10CandidatePolicy.ConflictDecision> conflicts = new ArrayList<>(policy.conflicts());
		conflicts.addAll(blockConflicts);
		return new Search10CandidatePolicy.Assessment(new MechanicalValidation(blocks.candidate(), rejected),
				conflicts, List.of(), policy.duplicateMenusRemoved(), policy.menusCapped());
	}

	static AcquisitionBatch policyProjection(List<SourceAcquisition> views) {
		// The legacy policy requires this Select3 container. Its counters are deliberately not
		// published: actual calls/depth/cost/time always come from DispatchControl.
		return new AcquisitionBatch(views, 1, 0);
	}

	static List<LayeredEvidence> evidence(List<SourceAcquisition> views) {
		return views.stream().map(SourceAcquisition::evidence).filter(java.util.Objects::nonNull).toList();
	}

	static MechanicalValidation validateWeb(TargetProfile target, KakaoMapEvidence.Capture capture,
			Candidate candidate, List<SourceAcquisition> views) {
		Map<String, String> branches = new LinkedHashMap<>();
		if (target.branchName() == null) for (SourceAcquisition view : views) {
			String branch = observedBranch(target, view);
			if (branch != null && effectiveBranchRelation(target, view) != BranchRelation.SAME_ADDRESS)
				branches.put(view.source().document().sourceId(), branch);
		}
		MechanicalValidation raw = validateCandidate(candidate, evidence(views), eligible(target, views), branches);
		List<CandidateFact> facts = new ArrayList<>();
		List<MechanicalRejection> rejected = new ArrayList<>(raw.rejections());
		for (CandidateFact fact : raw.candidate().facts()) {
			boolean permitted = fact.evidence().stream().allMatch(locator ->
					!Set.of(KakaoMapEvidence.BASIC_SOURCE, KakaoMapEvidence.REVIEW_SOURCE).contains(locator.sourceId())
							|| capture.supports(fact.field(), locator));
			if (permitted) facts.add(fact);
			else rejected.add(new MechanicalRejection(fact.factId(), "MAP_BLOCK_EVIDENCE_REJECTED"));
		}
		CandidateOutcome outcome = raw.candidate().outcome();
		if (rejected.size() > raw.rejections().size()) outcome = facts.isEmpty()
				? CandidateOutcome.MECHANICAL_REJECTION : CandidateOutcome.PARTIAL;
		return new MechanicalValidation(new Candidate(candidate.arm(), outcome, facts, candidate.modelCalls()), rejected);
	}

	static FlashInput webInput(KakaoMapEvidence.Capture capture, FlashInput web) {
		if (web.outcome() == FlashInputOutcome.INPUT_LIMIT) return web;
		List<SourceDocument> sources = new ArrayList<>(capture.sources());
		sources.addAll(web.sources());
		if (sources.stream().map(SourceDocument::sourceId).distinct().count() != sources.size())
			throw new IllegalArgumentException("map/web source identity collision");
		return new FlashInput(FlashInputOutcome.READY, sources);
	}

	static FlashInput snippets(TargetProfile target, List<SourceAcquisition> views) {
		// Reuse identical source-kind/relation wrapping and byte admission without issuing Extract.
		return policyProjection(views).flashInput(target);
	}

	static Search10CandidatePolicy.Assessment combine(MechanicalValidation projection,
			Search10CandidatePolicy.Assessment map, Search10CandidatePolicy.Assessment web) {
		List<Search10CandidatePolicy.ConflictDecision> conflicts = new ArrayList<>();
		List<EvaluationCandidateAdapter.OfficialClaim> official = new ArrayList<>();
		int duplicates = 0, capped = 0;
		for (var assessment : java.util.Arrays.asList(map, web)) if (assessment != null) {
			conflicts.addAll(assessment.conflicts()); official.addAll(assessment.verifiedOfficialSources());
			duplicates += assessment.duplicateMenusRemoved(); capped += assessment.menusCapped();
		}
		return new Search10CandidatePolicy.Assessment(projection, conflicts, official, duplicates, capped);
	}

	static Set<String> eligible(TargetProfile target, List<SourceAcquisition> views) {
		return views.stream().filter(source -> effectiveBranchRelation(target, source).targetFactEligible())
				.map(source -> source.source().document().sourceId()).collect(java.util.stream.Collectors.toSet());
	}

	static Map<String, Object> validationTrace(Candidate before, MechanicalValidation after,
			List<SourceAcquisition> views) {
		Map<String, String> rejected = new LinkedHashMap<>();
		for (var rejection : after.rejections()) rejected.put(rejection.factId(), rejection.reason());
		List<Map<String, Object>> items = new ArrayList<>();
		for (CandidateFact fact : before.facts()) {
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("factId", fact.factId()); item.put("field", fact.field().name()); item.put("value", fact.value());
			item.put("rejectionReason", rejected.get(fact.factId()));
			item.put("retained", after.candidate().facts().stream().anyMatch(value ->
					value.factId().equals(fact.factId()) || value.factId().equals("map-" + fact.factId())));
			if (Boolean.FALSE.equals(item.get("retained")) && item.get("rejectionReason") == null)
				item.put("rejectionReason", "POLICY_NOT_RETAINED");
			item.put("evidence", fact.evidence().stream().map(locator -> {
				List<Map<String, Object>> matches = new ArrayList<>();
				for (SourceAcquisition view : views) if (view.evidence() != null
						&& view.evidence().sourceId().equals(locator.sourceId()))
					for (EvidenceLayer layer : view.evidence().layers()) matches.add(Map.of(
							"layer", layer.kind().name(), "rawSourceRef", locator.sourceId(),
							"titleMatch", com.pinpop.placeenrichment.evaluation.core.EvidenceQuoteMatcher.match(layer.title(), locator.quote()).name(),
							"textMatch", com.pinpop.placeenrichment.evaluation.core.EvidenceQuoteMatcher.match(layer.text(), locator.quote()).name()));
				return Map.of("sourceId", locator.sourceId(), "modelQuote", locator.quote(), "matches", matches);
			}).toList());
			items.add(item);
		}
		return Map.of("kind", "VALIDATION", "parsedOutcome", before.outcome().name(),
				"validatedOutcome", after.candidate().outcome().name(), "items", items,
				"rejections", after.rejections().stream().map(item -> Map.of("factId", item.factId(), "reason", item.reason())).toList());
	}
}
