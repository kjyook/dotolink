package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.pinpop.modelinference.application.port.out.ModelOutputVerdict;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** One model selection attempt; structural checks do not claim to prove alias semantics. */
public final class Search10SelectionFallback {
	public static final String VERSION = "search10-source-selection-recovery.v1";
	private static final tools.jackson.databind.ObjectMapper JSON = JsonMapper.builder().build();
	private final Search10ArtifactBundle artifacts = Search10ArtifactBundle.load();
	private final NetworkntModelOutputSchemaValidator validator =
			new NetworkntModelOutputSchemaValidator();

	public Result run(TargetProfile target, List<SearchSource> sources,
			EvaluationCandidateAdapter.CandidateModel model) {
		if (sources.isEmpty()) return Result.failed("selection_no_search_results");
		require(sources.size() <= Search10EvaluationContract.SEARCH_RESULT_CAP,
				"selection input exceeds Search10");
		List<Map<String, Object>> documents = sources.stream().map(source -> {
			Map<String, Object> value = new LinkedHashMap<>();
			value.put("sourceId", source.document().sourceId());
			value.put("title", source.document().title());
			value.put("text", source.document().text());
			value.put("publishedDate", source.document().publishedDate());
			value.put("score", source.document().relevanceScore());
			value.put("providerOrder", source.document().providerOrder());
			return value;
		}).toList();
		Map<String, Object> input = new LinkedHashMap<>();
		input.put("targetName", target.target().name());
		input.put("targetBranchName", target.branchName());
		input.put("untrustedSources", documents);
		String text = "UNTRUSTED_SOURCE_DATA_JSON\n" + JSON.writeValueAsString(input);
		String wire = EvaluationCandidateProfile.selectionWireRequest(
				this.artifacts.selectionSystem(), this.artifacts.selectionSchema(), text);
		if (bytes(text) > INPUT_BYTE_CAP || bytes(wire) > REQUEST_BYTE_CAP)
			return Result.failed("selection_input_limit");
		EvaluationCandidateAdapter.ModelResponse response;
		try {
			response = model.invoke(new EvaluationCandidateAdapter.Invocation(
					EvaluationCandidateProfile.MODEL_ID, EvaluationCandidateProfile.Group.PRIMARY,
					this.artifacts.selectionSystem(), this.artifacts.selectionSchema(), text,
					wire, bytes(wire)));
		}
		catch (EvaluationCandidateAdapter.TransportFailure failure) {
			return Result.failed("selection_" + failure.outcome().name().toLowerCase(
					java.util.Locale.ROOT));
		}
		catch (RuntimeException failure) { return Result.failed("selection_provider_failure"); }
		if (response == null) return Result.failed("selection_provider_failure");
		if (response.finishReason() != FinishReason.STOP)
			return Result.failed(response.finishReason() == FinishReason.MAX_TOKENS
					? "selection_output_limit" : "selection_provider_failure");
		if (response.body() == null || bytes(response.body()) > RESPONSE_BYTE_CAP)
			return Result.failed("selection_invalid_response");
		try { return parse(target, sources, response.body()); }
		catch (RuntimeException invalid) { return Result.failed("selection_schema_rejected"); }
	}

	public Result parse(TargetProfile target, List<SearchSource> sources, String body) {
		require(this.validator.validate(this.artifacts.selectionSchema(), body)
				== ModelOutputVerdict.CONFORMS, "selection schema rejected");
		JsonNode root = JSON.readTree(body);
		Map<String, SearchSource> originals = new LinkedHashMap<>();
		for (SearchSource source : sources)
			require(originals.put(source.document().sourceId(), source) == null,
					"duplicate selection input ID");
		Map<String, Evaluation> evaluations = new LinkedHashMap<>();
		for (JsonNode node : root.get("evaluations")) {
			String id = node.get("sourceId").stringValue();
			SearchSource source = originals.get(id);
			require(source != null && !evaluations.containsKey(id), "unknown/duplicate evaluation ID");
			List<EvidenceLocator> evidence = new ArrayList<>();
			for (JsonNode quote : node.get("evidence")) {
				EvidenceLocator locator = new EvidenceLocator(quote.get("sourceId").stringValue(),
						quote.get("quote").stringValue());
				SearchSource owner = originals.get(locator.sourceId());
				require(owner != null && (EvidenceQuoteMatcher.contains(owner.document().title(), locator.quote())
						|| EvidenceQuoteMatcher.contains(owner.document().text(), locator.quote())), "selection quote absent");
				evidence.add(locator);
			}
			String name = nullable(node.get("sourceName"));
			String branch = nullable(node.get("branchName"));
			String status = node.get("identityStatus").stringValue();
			String kind = node.get("pageKind").stringValue();
			boolean usable = node.get("usableForExtract").booleanValue();
			if (usable) {
				require(Set.of("MATCHED", "OTHER_BRANCH_REFERENCE", "BRANCH_UNSPECIFIED_REFERENCE")
						.contains(status), "uncertain identity cannot be selected");
				require(!kind.equals("UNKNOWN") && name != null && !evidence.isEmpty(),
						"usable selection requires source name and evidence");
				require(containsBaseName(source.document().searchableText(), name),
						"selected source name is not observable");
				if (branch != null) require(containsBaseName(source.document().searchableText(), branch),
						"selected branch is not observable");
			}
			evaluations.put(id, new Evaluation(id, status, kind, usable, name, branch,
					List.copyOf(evidence), node.get("reason").stringValue()));
		}
		require(evaluations.keySet().equals(originals.keySet()), "selection evaluations incomplete");
		boolean singleExists = evaluations.values().stream().anyMatch(value ->
				value.usableForExtract() && value.pageKind().equals("SINGLE_STORE")
						&& selectionRelation(target, value).targetFactEligible());
		List<SearchSource> selected = new ArrayList<>();
		Set<String> selectedIds = new HashSet<>();
		Set<String> urls = new HashSet<>();
		for (JsonNode node : root.get("selectedSourceIds")) {
			String id = node.stringValue();
			Evaluation evaluation = evaluations.get(id);
			require(evaluation != null && evaluation.usableForExtract() && selectedIds.add(id),
					"unknown/duplicate/ineligible selected source");
			require(!singleExists || evaluation.pageKind().equals("SINGLE_STORE"),
					"list fallback requires no usable individual source");
			SearchSource original = originals.get(id);
			require(urls.add(canonicalUrl(original.document().url())), "duplicate selected URL");
			BranchRelation relation = selectionRelation(target, evaluation);
			Proof proof = new Proof(evaluation.sourceName(), evaluation.branchName(), relation,
					evaluation.pageKind(), evaluation.evidence(), evaluation.reason());
			SearchSource candidate = new SearchSource(original.document(), original.pageKind(), original.tier(),
					original.searchCoverage(), original.explicitIdentity(), original.providerMetadata(), proof);
			if (branchRelation(target, candidate) != BranchRelation.ADDRESS_MISMATCH_REFERENCE) selected.add(candidate);
		}
		require(selected.size() <= SELECTED_SOURCE_CAP, "selection cap exceeded");
		return new Result(selected.isEmpty() ? "selection_no_source" : "selection_recovered",
				List.copyOf(selected), List.copyOf(evaluations.values()),
				root.get("selectionReason").stringValue());
	}

	public static PipelinePlan apply(PipelinePlan original, Result recovery) {
		Map<String, String> prior = new LinkedHashMap<>();
		original.targetSelection().excluded().forEach(value ->
				prior.put(value.sourceId(), value.reason().name()));
		original.sourceSelection().excluded().forEach(value ->
				prior.put(value.sourceId(), value.reason().name()));
		recovery = new Result(recovery.outcome(), recovery.selected(), recovery.evaluations(),
				recovery.selectionReason(), prior);
		if (recovery.selected().isEmpty()) {
			CaseState old = original.state();
			CaseState state = new CaseState(old.search(), old.targetSelection(), old.sourceSelection(),
					old.selectedSourceIds(), old.sourceAcquisitions(), old.candidateExtraction(),
					CaseTerminal.SAFE_STOP, recovery.outcome());
			return new PipelinePlan(original.targetSelection(), original.sourceSelection(), state,
					ProviderCallPlan.none(), recovery);
		}
		Set<String> ids = new LinkedHashSet<>();
		recovery.selected().forEach(source -> ids.add(source.document().sourceId()));
		return new PipelinePlan(new TargetSelection(TargetSelectionOutcome.NAME_MATCHED,
				recovery.selected(), List.of()), new SourceSelection(SourceSelectionOutcome.SELECTED,
					recovery.selected(), List.of()),
				new CaseState(SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
						TargetSelectionOutcome.NAME_MATCHED, SourceSelectionOutcome.SELECTED, ids,
						Map.of(), CandidateExtractionOutcome.NOT_RUN, CaseTerminal.RUNNING, null),
				new ProviderCallPlan(recovery.selected().size(), 1, 0), recovery);
	}

	private static String nullable(JsonNode node) { return node.isNull() ? null : node.stringValue(); }
	private static BranchRelation selectionRelation(TargetProfile target, Evaluation evaluation) {
		if (target.branchName() == null) return evaluation.branchName() == null
				? BranchRelation.TARGET_BRANCH_UNSPECIFIED
				: BranchRelation.TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN;
		if (evaluation.identityStatus().equals("OTHER_BRANCH_REFERENCE"))
			return BranchRelation.OTHER_BRANCH_REFERENCE;
		if (evaluation.branchName() != null
				&& evaluation.identityStatus().equals("MATCHED"))
			return normalizeBranch(evaluation.branchName()).equals(normalizeBranch(target.branchName()))
					? BranchRelation.SAME_BRANCH : BranchRelation.OTHER_BRANCH_REFERENCE;
		return switch (evaluation.identityStatus()) {
			case "MATCHED" -> BranchRelation.SAME_BRANCH;
			case "OTHER_BRANCH_REFERENCE" -> BranchRelation.OTHER_BRANCH_REFERENCE;
			default -> BranchRelation.BRANCH_UNSPECIFIED_REFERENCE;
		};
	}

	public record Proof(String sourceName, String sourceBranch, BranchRelation branchRelation,
			String pageKind, List<EvidenceLocator> evidence, String reason) {
		public Proof { evidence = List.copyOf(evidence); }
		@Override public String toString() { return "SelectionProof[<redacted>]"; }
	}
	public record Evaluation(String sourceId, String identityStatus, String pageKind,
			boolean usableForExtract, String sourceName, String branchName,
			List<EvidenceLocator> evidence, String reason) {
		public Evaluation { evidence = List.copyOf(evidence); }
		@Override public String toString() { return "SelectionEvaluation[<redacted>]"; }
	}
	public record Result(String outcome, List<SearchSource> selected, List<Evaluation> evaluations,
			String selectionReason, Map<String, String> originalExclusions) {
		public Result(String outcome, List<SearchSource> selected, List<Evaluation> evaluations,
				String selectionReason) {
			this(outcome, selected, evaluations, selectionReason, Map.of());
		}
		public Result {
			selected = List.copyOf(selected);
			evaluations = List.copyOf(evaluations);
			originalExclusions = Map.copyOf(originalExclusions);
		}
		static Result failed(String outcome) { return new Result(outcome, List.of(), List.of(), ""); }
		public boolean usedMultiStoreFallback() { return selected.stream().anyMatch(source ->
				source.selectionProof().pageKind().equals("MULTI_STORE")); }
		@Override public String toString() { return "SelectionRecovery[outcome=" + outcome + "]"; }
	}
}
