package com.pinpop.placeenrichment.domain.mapfirst;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** New-profile final information completion, independent of intermediate warnings. */
public final class MapFirstCompletionPolicy {
	public static final Set<Field> OBJECTIVE_FIELDS = Set.of(Field.MENU, Field.PRICE, Field.PARKING, Field.BUSINESS_HOURS);
	private MapFirstCompletionPolicy() { }

	public static Assessment assess(MapFirstEvidenceSet evidence, ModelOutput output, Set<Field> objectiveAllowlist) {
		require(OBJECTIVE_FIELDS.containsAll(objectiveAllowlist), "invalid objective allowlist");
		Set<String> eligible = new LinkedHashSet<>();
		Map<String, String> branches = new LinkedHashMap<>();
		for (SourceAcquisition source : evidence.sources()) {
			if (evidence.targetEligible(source)) eligible.add(source.source().document().sourceId());
			if (evidence.target().branchName() == null) {
				String branch = evidence.observedBranch(source);
				if (branch != null) branches.put(source.source().document().sourceId(), branch);
			}
		}
		MechanicalValidation raw = validateCandidate(output.candidate(), evidence.usableEvidence(), eligible, branches);
		List<CandidateFact> facts = new ArrayList<>();
		List<MechanicalRejection> rejected = new ArrayList<>(raw.rejections());
		for (CandidateFact fact : raw.candidate().facts()) {
			String reason = rejection(evidence, fact, objectiveAllowlist);
			if (reason == null) facts.add(fact);
			else rejected.add(new MechanicalRejection(fact.factId(), reason));
		}
		List<ConflictClaim> permitted = new ArrayList<>();
		List<Warning> warnings = new ArrayList<>();
		if (output.candidate().outcome() == CandidateOutcome.PARTIAL) warnings.add(new Warning(WarningCode.STAGE_FAILURE, null));
		for (MechanicalRejection item : rejected) {
			output.candidate().facts().stream().filter(fact -> fact.factId().equals(item.factId())).findFirst()
					.ifPresent(fact -> {
						MapFirstDiagnosticContext.factRejected(MapFirstDiagnosticEvent.Branch.CANDIDATE_FACT_REJECTION, fact, item.reason());
					});
			Field field = output.candidate().facts().stream().filter(fact -> fact.factId().equals(item.factId()))
					.map(diagnosticInput -> diagnosticInput.field()).findFirst().orElse(null);
			warnings.add(new Warning(WarningCode.REJECTED_ITEM, field));
		}
		for (ConflictClaim claim : output.conflicts()) {
			if (claim.field() != Field.FEATURE_REVIEW && !objectiveAllowlist.contains(claim.field())) {
				warnings.add(new Warning(WarningCode.REJECTED_ITEM, claim.field()));
				continue;
			}
			permitted.add(claim);
		}
		var validation = new MechanicalValidation(candidate(facts), rejected);
		var assessment = new MapFirstConflictPolicy().assess(evidence.target(), evidence,
				new ModelOutput(output.candidate(), permitted, output.officialClaims(), output.keywordMerges()), validation);
		for (var decision : assessment.conflicts()) {
			if (decision.status() == MapFirstConflictPolicy.ConflictStatus.INVALID_EVIDENCE)
				warnings.add(new Warning(WarningCode.REJECTED_ITEM, decision.claim().field()));
			else if (decision.status() == MapFirstConflictPolicy.ConflictStatus.SINGLETON)
				warnings.add(new Warning(WarningCode.SINGLETON_CONFLICT, decision.claim().field()));
			else if (decision.status() != MapFirstConflictPolicy.ConflictStatus.EQUIVALENT)
				warnings.add(new Warning(WarningCode.CONFLICT, decision.claim().field()));
		}
		var curated = curate(assessment.validation().candidate().facts(), rejected, warnings);
		// Curation may remove an overflow keyword/menu selected by a conflict. Never advertise
		// a selected value that is absent from the actual result.
		List<MapFirstConflictPolicy.ConflictDecision> conflicts = retainedSelections(curated, assessment.conflicts());
		MapFirstDiagnosticContext.fieldAssessment(output.candidate().facts(), curated.facts());
		return new Assessment(curated, conflicts, warnings, rejected);
	}

	/** Reconcile both stage curation and the final map/web keyword merge. */
	private static List<MapFirstConflictPolicy.ConflictDecision> retainedSelections(Candidate candidate,
			List<MapFirstConflictPolicy.ConflictDecision> decisions) {
		List<MapFirstConflictPolicy.ConflictDecision> result = new ArrayList<>();
		for (var decision : decisions) {
			if (decision.status() == MapFirstConflictPolicy.ConflictStatus.INVALID_EVIDENCE) continue;
			boolean retained = decision.selectedValue() == null || candidate.facts().stream().anyMatch(fact ->
					fact.field() == decision.claim().field() && fact.value().equals(decision.selectedValue()));
			result.add(retained ? decision : new MapFirstConflictPolicy.ConflictDecision(decision.claim(),
					MapFirstConflictPolicy.ConflictStatus.UNRESOLVED, null, "selected_value_not_retained", null));
		}
		return List.copyOf(result);
	}

	private static String rejection(MapFirstEvidenceSet evidence, CandidateFact fact, Set<Field> objectiveAllowlist) {
		if (!fact.evidence().stream().allMatch(locator -> evidence.permits(fact.field(), locator))) return "FIELD_EVIDENCE_REJECTED";
		if (fact.field() == Field.FEATURE_REVIEW) return validKeyword(fact.value()) ? null : "KEYWORD_BYTE_LIMIT";
		if (!objectiveAllowlist.contains(fact.field())) return "MAP_FIELD_LOCKED";
		if (fact.field() == Field.PRICE && !hasPricePattern(fact.value())) return "PRICE_PATTERN_REJECTED";
		if (fact.field() == Field.BUSINESS_HOURS && !hasHoursPattern(fact.value())) return "HOURS_PATTERN_REJECTED";
		return null;
	}

	public static boolean validKeyword(String value) {
		return value != null && !value.isBlank() && bytes(value) >= 1 && bytes(value) <= KEYWORD_BYTE_CAP;
	}
	public static Set<Field> missingFields(Candidate candidate) {
		EnumSet<Field> missing = EnumSet.copyOf(OBJECTIVE_FIELDS);
		for (CandidateFact fact : candidate.facts()) missing.remove(fact.field());
		return Set.copyOf(missing);
	}
	public static boolean missingKeywords(Candidate candidate) {
		return candidate.facts().stream().noneMatch(fact -> fact.field() == Field.FEATURE_REVIEW && validKeyword(fact.value()));
	}
	public static Candidate candidate(List<CandidateFact> facts) {
		return new Candidate(facts.isEmpty() ? CandidateOutcome.NO_FACTS : CandidateOutcome.SUCCESS, facts);
	}
	public static Candidate namespaced(Candidate candidate, String prefix) {
		return candidate(candidate.facts().stream().map(fact ->
				new CandidateFact(prefix + fact.factId(), fact.field(), fact.value(), fact.evidence())).toList());
	}

	/** Map objective fields are whole-field locks, never partial weekday/menu splices. */
	public static Merge merge(Candidate map, Candidate web, List<KeywordMerge> merges) {
		Set<Field> missing = missingFields(map);
		List<CandidateFact> facts = new ArrayList<>(map.facts().stream().filter(fact -> fact.field() != Field.FEATURE_REVIEW).toList());
		Map<String, CandidateFact> old = new LinkedHashMap<>();
		for (CandidateFact fact : map.facts()) if (fact.field() == Field.FEATURE_REVIEW) old.put(fact.factId(), fact);
		List<CandidateFact> keywords = new ArrayList<>();
		List<Warning> warnings = new ArrayList<>();
		List<MechanicalRejection> rejected = new ArrayList<>();
		Set<String> absorbed = new LinkedHashSet<>();
		for (CandidateFact fact : web.facts()) {
			var renamed = new CandidateFact("web-" + fact.factId(), fact.field(), fact.value(), fact.evidence());
			if (fact.field() != Field.FEATURE_REVIEW) {
				if (missing.contains(fact.field())) facts.add(renamed);
				else {
					MapFirstDiagnosticContext.factRejected(MapFirstDiagnosticEvent.Branch.MERGE_FIELD_LOCK, fact, "MAP_FIELD_LOCKED");
					warnings.add(new Warning(WarningCode.REJECTED_ITEM, fact.field()));
				}
				continue;
			}
			List<String> inputs = merges.stream().filter(merge -> merge.outputValue().equals(fact.value()))
					.flatMap(merge -> merge.inputFactIds().stream()).distinct().toList();
			Set<EvidenceLocator> union = new LinkedHashSet<>(fact.evidence());
			boolean valid = inputs.stream().allMatch(diagnosticInput -> old.containsKey(diagnosticInput));
			if (valid) for (String id : inputs) union.addAll(old.get(id).evidence());
			if (valid && union.size() <= EVIDENCE_PER_FACT_CAP) {
				keywords.add(new CandidateFact(renamed.factId(), fact.field(), fact.value(), List.copyOf(union)));
				absorbed.addAll(inputs);
			}
			else {
				MapFirstDiagnosticContext.keywordMergeRejected(fact, valid
						? MapFirstDiagnosticEvent.Reason.KEYWORD_MERGE_EVIDENCE_CAP
						: MapFirstDiagnosticEvent.Reason.KEYWORD_MERGE_INPUT_MISSING, union.size());
				keywords.add(renamed); warnings.add(new Warning(WarningCode.REJECTED_ITEM, Field.FEATURE_REVIEW));
			}
		}
		for (CandidateFact fact : old.values()) if (!absorbed.contains(fact.factId())) keywords.add(fact);
		facts.addAll(keywords);
		return new Merge(curate(facts, rejected, warnings), warnings, rejected);
	}

	private static Candidate curate(List<CandidateFact> inputs, List<MechanicalRejection> rejected, List<Warning> warnings) {
		List<CandidateFact> facts = new ArrayList<>();
		Set<String> menus = new LinkedHashSet<>();
		int keywords = 0;
		for (CandidateFact fact : inputs) {
			String reason = null;
			if (fact.field() == Field.MENU && (!menus.add(fact.value()) || menus.size() > 3)) reason = "MENU_CAP";
			if (fact.field() == Field.FEATURE_REVIEW) {
				if (!validKeyword(fact.value())) reason = "KEYWORD_BYTE_LIMIT";
				else {
					int same = -1;
					for (int i = 0; i < facts.size(); i++) if (facts.get(i).field() == Field.FEATURE_REVIEW
							&& facts.get(i).value().equals(fact.value())) { same = i; break; }
					if (same >= 0) {
						CandidateFact prior = facts.get(same);
						Set<EvidenceLocator> union = new LinkedHashSet<>(prior.evidence()); union.addAll(fact.evidence());
						if (union.size() <= EVIDENCE_PER_FACT_CAP) {
							facts.set(same, new CandidateFact(prior.factId(), prior.field(), prior.value(), List.copyOf(union)));
							continue;
						}
					}
					if (keywords == KEYWORD_CAP) reason = "KEYWORD_COUNT_LIMIT"; else keywords++;
				}
			}
			if (facts.size() == CANDIDATE_FACT_CAP) reason = "FACT_CAP";
			if (reason == null) facts.add(fact);
			else {
				MapFirstDiagnosticContext.factRejected(MapFirstDiagnosticEvent.Branch.CURATION_FACT_REJECTION, fact, reason);
				rejected.add(new MechanicalRejection(fact.factId(), reason)); warnings.add(new Warning(WarningCode.REJECTED_ITEM, fact.field()));
			}
		}
		return candidate(facts);
	}

	public enum ServiceStatus { READY, PARTIAL, FAILED }
	public enum StageStatus { AVAILABLE, UNAVAILABLE }
	public enum WarningCode { CONFLICT, SINGLETON_CONFLICT, REJECTED_ITEM, STAGE_FAILURE, SUPPLEMENTED, SKIPPED }
	public record Warning(WarningCode code, Field field) { }
	public record Assessment(Candidate candidate, List<MapFirstConflictPolicy.ConflictDecision> conflicts,
			List<Warning> warnings, List<MechanicalRejection> rejections) {
		public Assessment { conflicts = List.copyOf(conflicts); warnings = List.copyOf(warnings); rejections = List.copyOf(rejections); }
	}
	public record Merge(Candidate candidate, List<Warning> warnings, List<MechanicalRejection> rejections) {
		public Merge { warnings = List.copyOf(warnings); rejections = List.copyOf(rejections); }
	}
	public record Result(Candidate candidate, List<MapFirstConflictPolicy.ConflictDecision> conflicts,
			List<Warning> warnings, List<MechanicalRejection> rejections, boolean hardStop) {
		public Result {
			conflicts = retainedSelections(candidate, conflicts);
			warnings = warnings.stream().distinct().toList(); rejections = List.copyOf(rejections);
		}
		public ServiceStatus serviceStatus() {
			ServiceStatus status = !hardStop && missingFields(candidate).isEmpty() && !missingKeywords(candidate)
					? ServiceStatus.READY : candidate.facts().isEmpty() ? ServiceStatus.FAILED : ServiceStatus.PARTIAL;
			MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.POLICY,
					MapFirstDiagnosticEvent.Branch.CANDIDATE_COMPLETENESS, switch (status ){
						case READY -> MapFirstDiagnosticEvent.Outcome.READY; case PARTIAL -> MapFirstDiagnosticEvent.Outcome.PARTIAL;
						case FAILED -> MapFirstDiagnosticEvent.Outcome.FAILED;
					}, hardStop ? MapFirstDiagnosticEvent.Reason.HARD_STOP : switch (status ){
						case READY -> MapFirstDiagnosticEvent.Reason.CANDIDATE_COMPLETE;
						case PARTIAL -> MapFirstDiagnosticEvent.Reason.CANDIDATE_INCOMPLETE;
						case FAILED -> MapFirstDiagnosticEvent.Reason.CANDIDATE_EMPTY;
					},
					MapFirstDiagnosticEvent.Field.NONE, MapFirstDiagnosticEvent.SourceKind.NONE,
					MapFirstDiagnosticEvent.Block.NONE, MapFirstDiagnosticEvent.Coverage.NONE, -1, -1,
					candidate.facts().size(), candidate.facts().size(), 0, !candidate.facts().isEmpty());
			return status;
		}
		public StageStatus stageStatus() { return candidate.facts().isEmpty() ? StageStatus.UNAVAILABLE : StageStatus.AVAILABLE; }
		public String trialOutcome() { return serviceStatus() == ServiceStatus.READY ? "USABLE" : hardStop ? "SAFE_STOP" : "INCOMPLETE"; }
		@Override public String toString() { return "MapFirstResult[status=" + serviceStatus() + ", hardStop=" + hardStop + ", <redacted>]"; }
	}
}
