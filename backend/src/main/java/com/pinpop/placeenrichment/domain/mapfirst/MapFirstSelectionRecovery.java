package com.pinpop.placeenrichment.domain.mapfirst;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Checks model-selected sources, not every unselected semantic judgement. */
public final class MapFirstSelectionRecovery {
	private MapFirstSelectionRecovery() { }
	private static final Set<String> USABLE = Set.of(
			"MATCHED", "OTHER_BRANCH_REFERENCE", "BRANCH_UNSPECIFIED_REFERENCE");

	public static Result validate(TargetProfile target, List<SearchSource> sources, Reply reply) {
		require(!sources.isEmpty() && sources.size() <= MapFirstSourceSelection.SEARCH_RESULT_CAP,
				"selection input outside Search10");
		Map<String, SearchSource> originals = new LinkedHashMap<>();
		for (SearchSource source : sources)
			require(originals.put(source.document().sourceId(), source) == null, "duplicate input ID");
		Map<String, Evaluation> evaluations = new LinkedHashMap<>();
		for (Evaluation evaluation : reply.evaluations()) {
			require(originals.containsKey(evaluation.sourceId())
					&& evaluations.put(evaluation.sourceId(), evaluation) == null, "unknown/duplicate evaluation ID");
			// Unknown identifiers are structural errors even when the candidate is unselected.
			for (EvidenceLocator locator : evaluation.evidence())
				require(originals.containsKey(locator.sourceId()), "unknown selection evidence ID");
		}
		require(evaluations.keySet().equals(originals.keySet()), "incomplete selection evaluations");
		Set<String> ids = new HashSet<>();
		for (String id : reply.selectedSourceIds())
			require(evaluations.containsKey(id) && ids.add(id), "unknown/duplicate selected ID");
		Map<String, String> invalid = new LinkedHashMap<>();
		for (Evaluation evaluation : evaluations.values()) {
			String reason = qualification(originals.get(evaluation.sourceId()), evaluation, originals);
			MapFirstDiagnosticContext.sourceReport(MapFirstDiagnosticEvent.Stage.SELECTION,
					MapFirstDiagnosticEvent.Branch.SELECTION_QUALIFICATION,
					reason == null ? MapFirstDiagnosticEvent.Outcome.PASSED : MapFirstDiagnosticEvent.Outcome.REJECTED,
					reason == null ? MapFirstDiagnosticEvent.Reason.NONE : switch (reason ){
						case "ACCESS_BLOCKED" -> MapFirstDiagnosticEvent.Reason.ACCESS_BLOCKED;
						case "IDENTITY_UNQUALIFIED" -> MapFirstDiagnosticEvent.Reason.IDENTITY_UNQUALIFIED;
						case "NAME_UNOBSERVABLE" -> MapFirstDiagnosticEvent.Reason.NAME_UNOBSERVABLE;
						case "BRANCH_UNOBSERVABLE" -> MapFirstDiagnosticEvent.Reason.BRANCH_UNOBSERVABLE;
						case "QUOTE_ABSENT" -> MapFirstDiagnosticEvent.Reason.QUOTE_ABSENT;
						default -> MapFirstDiagnosticEvent.Reason.UNCLASSIFIED_REASON;
					}, evaluation.sourceId(), originals.get(evaluation.sourceId()).searchCoverage(), 1, reason == null ? 1 : 0, 0, true);
			if (reason != null) invalid.put(evaluation.sourceId(), reason);
		}
		boolean singleExists = evaluations.values().stream().anyMatch(evaluation ->
				evaluation.usableForExtract() && evaluation.pageKind().equals("SINGLE_STORE")
						&& !invalid.containsKey(evaluation.sourceId())
						&& relation(target, evaluation).targetFactEligible());
		List<SearchSource> selected = new ArrayList<>();
		Set<String> urls = new HashSet<>();
		for (String id : reply.selectedSourceIds()) {
			Evaluation evaluation = evaluations.get(id);
			require(evaluation.usableForExtract() && !invalid.containsKey(id), "selected qualification rejected");
			require(!singleExists || evaluation.pageKind().equals("SINGLE_STORE"), "individual source precedes list");
			SearchSource source = originals.get(id);
			require(urls.add(canonicalUrl(source.document().url())), "duplicate selected URL");
			var proof = new Proof(evaluation.sourceName(), evaluation.branchName(), relation(target, evaluation),
					evaluation.pageKind(), evaluation.evidence(), evaluation.reason());
			var candidate = new SearchSource(source.document(), source.pageKind(), source.tier(),
					source.searchCoverage(), source.explicitIdentity(), source.providerMetadata(), proof);
			if (branchRelation(target, candidate) != BranchRelation.ADDRESS_MISMATCH_REFERENCE) selected.add(candidate);
		}
		return new Result(selected, invalid);
	}

	private static String qualification(SearchSource source, Evaluation evaluation, Map<String, SearchSource> sources) {
		if (!evaluation.usableForExtract()) return null;
		if (source.searchCoverage() == SourceCoverage.BLOCKED) return "ACCESS_BLOCKED";
		if (!USABLE.contains(evaluation.identityStatus()) || evaluation.pageKind().equals("UNKNOWN")
				|| evaluation.sourceName() == null || evaluation.evidence().isEmpty()) return "IDENTITY_UNQUALIFIED";
		if (!containsBaseName(source.document().searchableText(), evaluation.sourceName())) return "NAME_UNOBSERVABLE";
		if (evaluation.branchName() != null && !branchObservable(source.document(), evaluation.branchName()))
			return "BRANCH_UNOBSERVABLE";
		for (EvidenceLocator locator : evaluation.evidence()) {
			SourceDocument document = sources.get(locator.sourceId()).document();
			if (!EvidenceQuoteMatcher.contains(document.title(), locator.quote())
					&& !EvidenceQuoteMatcher.contains(document.text(), locator.quote())) return "QUOTE_ABSENT";
		}
		return null;
	}

	/** Only a model-classified branch is compared; this does not discover regional names. */
	public static boolean branchObservable(SourceDocument document, String branch) {
		String core = normalizeBranch(branch);
		String title = Normalizer.normalize(document.title(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
		return !core.isBlank() && normalizeIdentity(title).contains(core)
				|| containsBaseName(document.searchableText(), branch);
	}

	private static BranchRelation relation(TargetProfile target, Evaluation evaluation) {
		if (target.branchName() == null) return evaluation.branchName() == null
				? BranchRelation.TARGET_BRANCH_UNSPECIFIED : BranchRelation.TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN;
		if (evaluation.identityStatus().equals("OTHER_BRANCH_REFERENCE")) return BranchRelation.OTHER_BRANCH_REFERENCE;
		if (evaluation.branchName() == null) return BranchRelation.BRANCH_UNSPECIFIED_REFERENCE;
		return normalizeBranch(evaluation.branchName()).equals(normalizeBranch(target.branchName()))
				? BranchRelation.SAME_BRANCH : BranchRelation.OTHER_BRANCH_REFERENCE;
	}

	public record Proof(String sourceName, String sourceBranch, BranchRelation branchRelation,
			String pageKind, List<EvidenceLocator> evidence, String reason) {
		public Proof { evidence = List.copyOf(evidence); Objects.requireNonNull(branchRelation); }
		@Override public String toString() { return "SelectionProof[<redacted>]"; }
	}
	public record Evaluation(String sourceId, String identityStatus, String pageKind, boolean usableForExtract,
			String sourceName, String branchName, List<EvidenceLocator> evidence, String reason) {
		public Evaluation {
			sourceId = token(sourceId, "source ID", 96);
			require(Set.of("MATCHED", "OTHER_BRANCH_REFERENCE", "BRANCH_UNSPECIFIED_REFERENCE", "OTHER_STORE", "UNCERTAIN")
					.contains(identityStatus), "invalid selection identity");
			require(Set.of("SINGLE_STORE", "MULTI_STORE", "UNKNOWN").contains(pageKind), "invalid page kind");
			sourceName = sourceName == null ? null : bounded(sourceName, "source name", 512, false);
			branchName = branchName == null ? null : bounded(branchName, "branch", 512, false);
			evidence = List.copyOf(evidence);
			require(evidence.size() <= EVIDENCE_PER_FACT_CAP, "selection evidence cap");
			reason = bounded(reason, "selection reason", 2048, false);
		}
		@Override public String toString() { return "SelectionEvaluation[<redacted>]"; }
	}
	public record Reply(List<Evaluation> evaluations, List<String> selectedSourceIds, String reason) {
		public Reply {
			evaluations = List.copyOf(evaluations); selectedSourceIds = List.copyOf(selectedSourceIds);
			require(!evaluations.isEmpty() && evaluations.size() <= MapFirstSourceSelection.SEARCH_RESULT_CAP,
					"evaluation count outside Search10");
			require(selectedSourceIds.size() <= SELECTED_SOURCE_CAP, "selection cap");
			reason = bounded(reason, "selection reason", 2048, false);
		}
		@Override public String toString() { return "SelectionReply[<redacted>]"; }
	}
	public record Result(List<SearchSource> selected, Map<String, String> rejectedUnselected) {
		public Result { selected = List.copyOf(selected); rejectedUnselected = Map.copyOf(rejectedUnselected); }
		public boolean usedMultiStoreFallback() {
			return selected.stream().anyMatch(source -> source.selectionProof().pageKind().equals("MULTI_STORE"));
		}
	}
}
