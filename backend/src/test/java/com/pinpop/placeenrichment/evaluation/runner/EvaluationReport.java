package com.pinpop.placeenrichment.evaluation.runner;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Sanitized machine report plus a Korean operator view. It never chooses a winner. */
final class EvaluationReport {

	static final String VERSION = "place-enrichment-conflict-priority-report.v1";
	static final String MAP_FIRST_VERSION = "place-enrichment-kakao-map-first-keywords-report.v1";
	static final String JSON_FILE = "report.json";
	static final String HUMAN_FILE = "report.ko.md";
	static final String COMPARABLE_RESEARCH_PROFILE = "production-research-a.v1";
	private static final ObjectMapper JSON = JsonMapper.builder().build();

	private EvaluationReport() { }

	static Written write(EvaluationExecutionGate.ApprovedRun approved,
			EvaluationRunner.RunResult run, EvidenceBundleReceipt evidenceReceipt) {
		Objects.requireNonNull(approved);
		Objects.requireNonNull(run);
		Map<String, Object> root = root(approved, run, evidenceReceipt);
		byte[] json;
		try { json = (JSON.writeValueAsString(root) + "\n").getBytes(StandardCharsets.UTF_8); }
		catch (RuntimeException failure) { throw new ReportFailure("report JSON cannot be encoded"); }
		String human = human(approved, run);
		assertSanitized(approved, json, human);
		Path jsonPath = approved.reportDirectory().resolve(JSON_FILE);
		Path humanPath = approved.reportDirectory().resolve(HUMAN_FILE);
		writeNew(humanPath, human.getBytes(StandardCharsets.UTF_8));
		// Publish the authoritative completion receipt only after both views are ready.
		writeNew(jsonPath, json);
		return new Written(jsonPath, humanPath, EvaluationRunProtocol.sha256(json));
	}

	static Receipt readReceipt(byte[] bytes) {
		try {
			JsonNode root = JSON.readTree(bytes);
			require(root != null && root.isObject() && java.util.Set.of(VERSION, MAP_FIRST_VERSION).contains(text(root, "schemaVersion")),
					"Pilot report version is invalid");
			JsonNode aggregate = root.get("aggregate");
			JsonNode cases = root.get("cases");
			JsonNode decision = root.get("humanDecision");
			JsonNode evidenceReview = root.get("evidenceReview");
			require(aggregate != null && aggregate.isObject() && cases != null && cases.isArray()
					&& decision != null && decision.path("required").booleanValue()
					&& !decision.path("automaticWinner").booleanValue()
					&& evidenceReview != null && evidenceReview.isObject(),
					"Pilot report completion contract is invalid");
			boolean reviewEnabled = evidenceReview.path("enabled").booleanValue();
			String reviewBundleDigest = null;
			if (reviewEnabled) {
				reviewBundleDigest = digest(text(evidenceReview, "bundleDigest"));
				require(evidenceReview.path("cleanupRequired").booleanValue(),
						"Pilot evidence review cleanup is not required");
			}
			int expected = aggregate.path("expectedCaseCount").intValue();
			int completed = aggregate.path("completedCaseCount").intValue();
			boolean complete = "COMPLETE".equals(text(root, "status"))
					&& expected == completed && completed == cases.size();
			return new Receipt(complete, EvaluationRunProtocol.Phase.valueOf(text(root, "phase")),
					text(root, "executionId"), text(root, "implementationRef"),
					digest(text(root, "artifactDigest")), digest(text(root, "corpusDigest")),
					reviewEnabled, reviewBundleDigest);
		}
		catch (ReportFailure failure) { throw failure; }
		catch (RuntimeException failure) { throw new ReportFailure("Pilot report receipt is invalid"); }
	}

	static void writeRejection(Path directory, String reason) {
		if (directory == null || !Files.isDirectory(directory) || Files.isSymbolicLink(directory)
				|| reason == null || !reason.matches("[A-Za-z0-9 _.-]{1,160}")) return;
		try (var entries = Files.list(directory)) {
			if (entries.findAny().isPresent()) return;
		}
		catch (IOException failure) { return; }
		Map<String, Object> value = new LinkedHashMap<>();
		value.put("schemaVersion", VERSION);
		value.put("status", "REJECTED");
		value.put("reason", reason);
		value.put("providerCalls", 0);
		value.put("messageKo", "실행 전 승인 조건을 만족하지 못해 외부 호출 없이 거부했습니다.");
		try {
			writeNew(directory.resolve("rejection.json"),
					(JSON.writeValueAsString(value) + "\n").getBytes(StandardCharsets.UTF_8));
		}
		catch (RuntimeException ignored) { }
	}

	static boolean writeFailure(EvaluationExecutionGate.ApprovedRun approved,
			EvaluationRunner.RunResult run) {
		Path directory = approved.reportDirectory();
		if (!Files.isDirectory(directory) || Files.isSymbolicLink(directory)) return false;
		try {
			Map<String, Object> value = new LinkedHashMap<>();
			value.put("schemaVersion", VERSION);
			value.put("status", "FAILED");
			value.put("reason", "execution_or_finalization_failure");
			value.put("executionId", approved.record().executionId());
			value.put("providerCalls", run == null ? null : run.providerCalls());
			value.put("usageUncertain", run == null || run.providerCalls() != run.calls().size()
					|| run.cost().kind() != EvaluationRunner.CostKind.ACTUAL);
			value.put("cost", costSnapshot(failureCost(approved, run)));
			value.put("messageKo", "실행 시작 후 실패했습니다. 확인된 호출·비용을 보존하며, "
					+ "불확실한 사용량은 승인된 이번 실행의 비용 상한으로 표시합니다. 자동 재실행하지 않습니다.");
			byte[] bytes = (JSON.writeValueAsString(value) + "\n").getBytes(StandardCharsets.UTF_8);
			assertSanitized(approved, bytes, "");
			writeNew(directory.resolve("failure.json"), bytes);
			return true;
		}
		catch (RuntimeException failure) { return false; }
	}

	static String failureSummary(EvaluationExecutionGate.ApprovedRun approved,
			EvaluationRunner.RunResult run) {
		EvaluationRunner.CostSnapshot cost = failureCost(approved, run);
		return "providerCalls=" + (run == null ? "UNKNOWN" : run.providerCalls())
				+ "; costUsd=" + money(cost.chargedUsd()) + " (" + cost.kind() + ")";
	}

	private static EvaluationRunner.CostSnapshot failureCost(
			EvaluationExecutionGate.ApprovedRun approved, EvaluationRunner.RunResult run) {
		if (run != null && run.providerCalls() == run.calls().size()
				&& run.cost().kind() != EvaluationRunner.CostKind.UNAVAILABLE) return run.cost();
		BigDecimal known = run == null ? BigDecimal.ZERO : run.cost().knownActualUsd();
		BigDecimal upper = approved.record().authority().attemptBudgetUsd();
		if (run != null) upper = upper.max(run.cost().chargedUsd());
		return new EvaluationRunner.CostSnapshot(EvaluationRunner.CostKind.CONSERVATIVE_UPPER_BOUND,
				upper, known);
	}

	private static Map<String, Object> root(EvaluationExecutionGate.ApprovedRun approved,
			EvaluationRunner.RunResult run, EvidenceBundleReceipt evidenceReceipt) {
		EvaluationRunProtocol.Authority authority = approved.record().authority();
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("schemaVersion", authority.mapFirst() ? MAP_FIRST_VERSION : VERSION);
		root.put("status", run.status().name());
		root.put("stopReason", run.stopReason());
		root.put("stopStage", run.stopStage() == null ? null : run.stopStage().name());
		root.put("stopTerminal", run.stopTerminal());
		root.put("stoppedCase", run.stoppedCaseId() == null ? null : Map.of(
				"reportCaseId", run.stoppedCaseId(), "stage", run.stopStage().name(),
				"terminal", run.stopTerminal(), "reason", run.stopReason(),
				"elapsedMillis", run.stoppedCaseElapsedMillis()));
		root.put("phase", authority.phase().name());
		root.put("attemptKind", authority.attemptKind().name());
		root.put("executionId", approved.record().executionId());
		root.put("specRef", approved.record().specRef());
		root.put("implementationRef", authority.reviewedImplementationRef());
		root.put("runnerSourceDigest", approved.sourceDigest());
		root.put("artifactDigest", approved.artifactDigest());
		root.put("corpusDigest", approved.corpus().digest());
		root.put("startedAt", run.startedAt().toString());
		root.put("finishedAt", run.finishedAt().toString());
		root.put("elapsedMillis", run.elapsedMillis());
		root.put("providerCalls", run.providerCalls());
		root.put("cost", cost(approved, run));
		root.put("cases", run.cases().stream().map(value -> caseJson(value, run.calls())).toList());
		root.put("aggregate", aggregate(approved, run));
		root.put("semanticReview", Map.of("status", reviewStatus(run.cases()),
				"reviewedCaseCount", 0, "chatUsage", "SEPARATE_SUBSCRIPTION_OR_USAGE_LIMIT",
				"chatReviewTime", "NOT_RECORDED", "includedInApiCostOrLatency", false,
				"messageKo", "Pro API 평가는 실행하지 않습니다. 이 채팅의 검토 메모와 사용자 승인은 별도입니다."));
		root.put("evidenceReview", evidenceReceipt == null ? Map.of("enabled", false)
				: Map.of("enabled", true, "sampleCount", evidenceReceipt.sampleCount(),
						"bytes", evidenceReceipt.bytes(), "bundleDigest", evidenceReceipt.bundleDigest(),
						"expiresAt", evidenceReceipt.expiresAt().toString(), "cleanupRequired", true));
		root.put("humanDecision", Map.of(
				"required", true,
				"automaticWinner", false,
				"automaticProductionAdoption", false,
				"messageKo", "정확도·비용·응답시간과 실패 이유를 사람이 확인한 뒤 다음 단계를 승인합니다."));
		return root;
	}

	private static Map<String, Object> caseJson(EvaluationRunner.CaseRun value,
			List<EvaluationRunner.CallRecord> allCalls) {
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("reportCaseId", value.reportCaseId());
		result.put("terminal", value.terminal().name());
		result.put("terminalReason", value.terminalReason());
		result.put("elapsedMillis", value.elapsedMillis());
		result.put("selection", Map.of(
				"addressUsedForSelection", false,
				"targetExcludedCount", value.targetExcludedCount(),
				"selectedSourceCount", value.selectedSourceCount(),
				"selectionExcludedCount", value.selectionExcludedCount(),
				"targetBranchSpecified", value.targetBranchSpecified(),
				"selectedBranchRelations", enumCounts(branchCounts(value.selectedRelations())),
				"targetExclusionReasons", enumCounts(value.targetExclusionReasons()),
				"selectionExclusionReasons", enumCounts(value.selectionExclusionReasons())));
		result.put("sourceAcquisition", acquisition(value.acquisitions(),
				value.selectedRelations()));
		result.put("candidate", candidate(value));
		result.put("candidatePolicy", policy(value));
		result.put("mapFirst", mapFirst(value));
		result.put("quality", quality(value));
		result.put("semanticReview", Map.of("status", reviewStatus(value),
				"material", value.reviewMaterial().name(), "reviewed", false));
		Map<String, Object> stages = new LinkedHashMap<>();
		for (EvaluationRunner.Stage stage : EvaluationRunner.Stage.values()) {
			EvaluationRunner.StageRecord record = value.stages().get(stage);
			List<EvaluationRunner.CallRecord> calls = allCalls.stream()
					.filter(call -> call.reportCaseId().equals(value.reportCaseId())
							&& call.stage() == stage).toList();
			Map<String, Object> stageJson = new LinkedHashMap<>();
			stageJson.put("terminal", record.terminal());
			stageJson.put("reason", record.reason());
			stageJson.put("calls", record.calls());
			stageJson.put("latencyMillis", record.latencyMillis());
			stageJson.put("cost", costSnapshot(costOf(calls)));
			stages.put(stage.name(), stageJson);
		}
		result.put("stages", stages);
		result.put("cost", costSnapshot(value.cost()));
		var recovery = value.stages().get(EvaluationRunner.Stage.SELECTION_RECOVERY);
		boolean attempted = !recovery.terminal().equals("not_run");
		result.put("selectionRecovery", Map.of("attempted", attempted,
				"recovered", attempted && value.selectedSourceCount() > 0,
				"selectedSourceCount", attempted ? value.selectedSourceCount() : 0));
		return result;
	}

	private static Map<String, Object> acquisition(Search10ExtractContract.AcquisitionBatch value,
			Map<String, BranchRelation> relations) {
		if (value == null) return Map.of("ran", false);
		List<Map<String, Object>> sources = new ArrayList<>();
		for (int index = 0; index < value.sources().size(); index++) {
			Search10ExtractContract.SourceAcquisition source = value.sources().get(index);
			BranchRelation relation = relations.get(source.source().document().sourceId());
			if (relation == null) throw new ReportFailure("selected source relation is missing");
			List<Map<String, Object>> attempts = new ArrayList<>();
			for (Search10ExtractContract.Attempt attempt : source.attempts()) {
				Map<String, Object> attemptJson = new LinkedHashMap<>();
				attemptJson.put("depth", attempt.depth().name());
				attemptJson.put("outcome", attempt.outcome().name());
				attemptJson.put("failure", attempt.failure() == null
						? "NONE" : attempt.failure().name());
				attemptJson.put("retryDelayMillis", attempt.retryDelay().toMillis());
				attempts.add(attemptJson);
			}
			Map<String, Object> sourceJson = new LinkedHashMap<>();
			sourceJson.put("reportSourceId", "source-" + (index + 1));
			sourceJson.put("branchRelation", relation.name());
			sourceJson.put("referenceOnly", !relation.targetFactEligible());
			sourceJson.put("originalPageKind", source.source().pageKind().name());
			var proof = source.source().selectionProof();
			sourceJson.put("selectionRecovered", proof != null);
			sourceJson.put("selectionPageKind", proof == null ? "NOT_APPLICABLE" : proof.pageKind());
			sourceJson.put("outcome", source.outcome().name());
			sourceJson.put("contentUsable", source.outcome().usable());
			sourceJson.put("usable", relation.targetFactEligible()
					&& source.outcome().usable());
			sourceJson.put("contentCoverage", source.coverage().name());
			sourceJson.put("coverage", relation.targetFactEligible()
					? source.coverage().name() : "NOT_APPLICABLE");
			sourceJson.put("reason", source.reason());
			sourceJson.put("attempts", attempts);
			sources.add(sourceJson);
		}
		Map<String, Long> outcomes = new LinkedHashMap<>();
		for (SourceAcquisitionOutcome outcome : SourceAcquisitionOutcome.values()) {
			outcomes.put(outcome.name(), value.sources().stream()
					.filter(source -> source.outcome() == outcome).count());
		}
		Map<String, Long> coverage = new LinkedHashMap<>();
		for (SourceCoverage state : SourceCoverage.values()) {
			coverage.put(state.name(), value.sources().stream()
					.filter(source -> relations.get(source.source().document().sourceId())
							.targetFactEligible() && source.coverage() == state).count());
		}
		return Map.of("ran", true, "basicCalls", value.basicCalls(),
				"advancedCalls", value.advancedCalls(), "retryCount", value.advancedCalls(),
				"sources", sources, "outcomes", outcomes, "coverage", coverage);
	}

	private static Map<String, Object> candidate(EvaluationRunner.CaseRun value) {
		if (value.validation() == null) return Map.of("ran", false);
		Candidate candidate = value.validation().candidate();
		return Map.of("ran", true, "outcome", candidate.outcome().name(),
				"factCount", candidate.facts().size(), "modelCalls", value.mapFlow() == null ? candidate.modelCalls()
						: value.stages().get(EvaluationRunner.Stage.MAP_FLASH).calls() + value.stages().get(EvaluationRunner.Stage.FLASH).calls(),
				"mechanicalRejectionCount", value.validation().rejections().size());
	}

	private static Map<String, Object> mapFirst(EvaluationRunner.CaseRun value) {
		var flow = value.mapFlow();
		if (flow == null) return Map.of("ran", false);
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("ran", true);
		result.put("collectionOutcome", flow.capture().outcome().name());
		result.put("coverage", flow.capture().coverage().name());
		result.put("inputLimited", flow.capture().inputLimited());
		result.put("mapCandidateOutcome", flow.mapValidation().candidate().outcome().name());
		result.put("keywordOnly", flow.keywordOnly());
		result.put("webExtractSkipped", value.stages().get(EvaluationRunner.Stage.BASIC_EXTRACT).calls() == 0);
		result.put("initialMissingFields", flow.initialMissing().stream().sorted().map(Enum::name).toList());
		Map<String, Object> fields = new LinkedHashMap<>();
		for (Field field : com.pinpop.placeenrichment.evaluation.core.MapFirstEnrichmentContract.OBJECTIVE_FIELDS.stream().sorted().toList()) {
			long original = flow.mapValidation().candidate().facts().stream().filter(fact -> fact.field() == field).count();
			long retained = value.validation() == null ? 0 : value.validation().candidate().facts().stream()
					.filter(fact -> fact.field() == field).count();
			fields.put(field.name(), Map.of("mapFactCount", original, "finalFactCount", retained,
					"locked", original > 0, "supplemented", original == 0 && retained > 0,
					"completenessOrCorrectnessVerified", false));
		}
		result.put("fields", fields);
		Map<String, Long> blocks = new LinkedHashMap<>();
		for (var kind : com.pinpop.placeenrichment.evaluation.core.KakaoMapEvidence.Kind.values())
			blocks.put(kind.name(), flow.capture().blocks().stream().filter(block -> block.kind() == kind).count());
		result.put("blockCounts", blocks);
		result.put("searchDiagnostic", Map.of("status", flow.diagnostic() == null ? "NOT_OBSERVED" : flow.diagnostic().status().name(),
				"requestIdPresent", flow.diagnostic() != null && flow.diagnostic().requestId() != null));
		result.put("keywords", Map.of("mapCount", flow.mapValidation().candidate().facts().stream().filter(fact -> fact.field() == Field.FEATURE_REVIEW).count(),
				"finalCount", value.validation() == null ? 0 : value.validation().candidate().facts().stream().filter(fact -> fact.field() == Field.FEATURE_REVIEW).count(),
				"semanticQuality", "MANUAL_REVIEW_NOT_COMPLETED", "rejectedMerges", flow.merge() == null ? 0 : flow.merge().rejectedKeywordMerges(),
				"projectionLimited", flow.merge() != null && flow.merge().projectionLimited()));
		result.put("ignoredLockedFacts", flow.merge() == null ? 0 : flow.merge().ignoredLockedFacts());
		return result;
	}

	private static Map<String, Object> policy(EvaluationRunner.CaseRun value) {
		var assessment = value.assessment();
		Map<String, Object> result = new LinkedHashMap<>(policyCounts(assessment));
		result.put("ran", assessment != null);
		return result;
	}

	private static Map<String, Number> policyCounts(
			com.pinpop.placeenrichment.evaluation.core.Search10CandidatePolicy.Assessment assessment) {
		Map<String, Number> result = new LinkedHashMap<>();
		result.put("actualConflicts", assessment == null ? 0 : assessment.actualConflictCount());
		result.put("officialPriorityConflicts", assessment == null ? 0 : assessment.officialPriorityCount());
		for (var status : List.of(
				com.pinpop.placeenrichment.evaluation.core.Search10CandidatePolicy.ConflictStatus.LATEST_PRIORITY,
				com.pinpop.placeenrichment.evaluation.core.Search10CandidatePolicy.ConflictStatus.SCORE_PRIORITY,
				com.pinpop.placeenrichment.evaluation.core.Search10CandidatePolicy.ConflictStatus.PROVIDER_ORDER_PRIORITY,
				com.pinpop.placeenrichment.evaluation.core.Search10CandidatePolicy.ConflictStatus.EQUIVALENT)) {
			String key = switch (status) {
				case LATEST_PRIORITY -> "latestPriorityConflicts";
				case SCORE_PRIORITY -> "scorePriorityConflicts";
				case PROVIDER_ORDER_PRIORITY -> "providerOrderPriorityConflicts";
				case EQUIVALENT -> "equivalentClaims";
				default -> throw new IllegalStateException("unexpected policy counter");
			};
			result.put(key, assessment == null ? 0 : assessment.resolvedCount(status));
		}
		result.put("unresolvedOrInvalidConflicts", assessment == null ? 0 : assessment.unresolvedConflictCount());
		result.put("unresolvedConflicts", assessment == null ? 0 : assessment.validUnresolvedConflictCount());
		result.put("invalidEvidenceConflicts", assessment == null ? 0 : assessment.invalidEvidenceConflictCount());
		result.put("verifiedOfficialSources", assessment == null ? 0 : assessment.verifiedOfficialSourceCount());
		result.put("duplicateMenusRemoved", assessment == null ? 0 : assessment.duplicateMenusRemoved());
		result.put("menusCapped", assessment == null ? 0 : assessment.menusCapped());
		return result;
	}

	private static Map<String, Object> quality(EvaluationRunner.CaseRun value) {
		if (value.quality() == null) {
			Map<String, Boolean> fields = new LinkedHashMap<>();
			for (Field field : Field.values()) fields.put(field.name(), false);
			Map<String, Object> result = new LinkedHashMap<>();
			result.put("ran", false);
			result.put("usable", false);
			result.put("coverage", raw(0, Field.values().length, 1));
			result.put("fieldCoverage", fields);
			result.put("fieldCorrectness", fieldCorrectness(value));
			result.put("menu", menuMetrics(value));
			result.put("correctnessAuthority", "MANUAL_REVIEW_NOT_COMPLETED");
			return result;
		}
		Map<String, Boolean> fields = new LinkedHashMap<>();
		for (Field field : Field.values()) fields.put(field.name(),
				value.quality().fieldCoverage().get(field));
		long covered = fields.values().stream().filter(Boolean::booleanValue).count();
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("ran", true);
		result.put("usable", value.terminal() == CaseTerminal.USABLE);
		result.put("coverage", raw(covered, Field.values().length, 1));
		result.put("outcome", value.quality().outcome().name());
		result.put("fieldCoverage", fields);
		result.put("contentQualityPassed", value.quality().contentQualityPassed());
		result.put("pricePatternPassed", value.quality().pricePatternPassed());
		result.put("hoursPatternPassed", value.quality().hoursPatternPassed());
		result.put("unresolvedConflict", value.quality().unresolvedConflict());
		result.put("reasons", value.quality().reasons());
		result.put("fieldCorrectness", fieldCorrectness(value));
		result.put("menu", menuMetrics(value));
		result.put("correctnessAuthority", "MANUAL_REVIEW_NOT_COMPLETED");
		return result;
	}

	private static Map<String, Object> fieldCorrectness(EvaluationRunner.CaseRun value) {
		Map<String, Object> fields = new LinkedHashMap<>();
		for (Field field : Field.values()) fields.put(field.name(), semanticMetric(reviewStatus(value)));
		return fields;
	}

	private static Map<String, Object> menuMetrics(EvaluationRunner.CaseRun value) {
		return Map.of(
				"representativeSummary", semanticMetric(reviewStatus(value)),
				"exactMenuName", semanticMetric(reviewStatus(value)),
				"exactPrice", semanticMetric(reviewStatus(value)));
	}

	private static String reviewStatus(EvaluationRunner.CaseRun value) {
		return value.reviewMaterial() == EvaluationRunner.ReviewMaterial.READY ? "PENDING" : "UNAVAILABLE";
	}

	private static String reviewStatus(List<EvaluationRunner.CaseRun> cases) {
		return cases.stream().anyMatch(value -> value.reviewMaterial() == EvaluationRunner.ReviewMaterial.READY)
				? "PENDING" : "UNAVAILABLE";
	}

	private static Map<String, Object> aggregate(EvaluationExecutionGate.ApprovedRun approved,
			EvaluationRunner.RunResult run) {
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("expectedCaseCount", approved.record().authority().caseCount());
		result.put("completedCaseCount", run.cases().size());
		List<Long> elapsed = run.cases().stream().map(EvaluationRunner.CaseRun::elapsedMillis)
				.sorted().toList();
		Map<String, Object> latency = new LinkedHashMap<>();
		latency.put("sampleCount", elapsed.size());
		latency.put("p50Millis", percentile(elapsed, 0.50));
		latency.put("p95Millis", percentile(elapsed, 0.95));
		result.put("latency", latency);
		Map<String, Object> stages = new LinkedHashMap<>();
		for (EvaluationRunner.Stage stage : EvaluationRunner.Stage.values()) {
			List<EvaluationRunner.CallRecord> calls = run.calls().stream()
					.filter(value -> value.stage() == stage).toList();
			stages.put(stage.name(), Map.of(
					"calls", calls.size(),
					"latencyMillis", calls.stream().mapToLong(
							EvaluationRunner.CallRecord::latencyMillis).sum(),
					"cost", costSnapshot(costOf(calls))));
		}
		result.put("stages", stages);
		if (approved.record().authority().mapFirst()) {
			Map<String, Long> diagnostics = new LinkedHashMap<>();
			for (String state : List.of("MATCHED", "DIFFERENT", "RESPONSE_QUERY_MISSING", "NOT_OBSERVED"))
				diagnostics.put(state, run.cases().stream().filter(value -> value.mapFlow() != null && state.equals(
						value.mapFlow().diagnostic() == null ? "NOT_OBSERVED" : value.mapFlow().diagnostic().status().name())).count());
			result.put("searchDiagnostics", diagnostics);
			result.put("mapFirst", Map.of("keywordOnlyCases", run.cases().stream().filter(value -> value.mapFlow() != null && value.mapFlow().keywordOnly()).count(),
					"usableMapCases", run.cases().stream().filter(value -> value.mapFlow() != null && value.mapFlow().capture().usable()).count()));
		}
		var recoveryCases = run.cases().stream().filter(value ->
				!value.stages().get(EvaluationRunner.Stage.SELECTION_RECOVERY).terminal().equals("not_run")).toList();
		result.put("selectionRecovery", Map.of(
				"attemptedCases", recoveryCases.size(),
				"recoveredCases", recoveryCases.stream().filter(value -> value.selectedSourceCount() > 0).count(),
				"noSourceCases", recoveryCases.stream().filter(value ->
						"selection_no_source".equals(value.terminalReason())).count(),
				"failedOrBlockedCases", recoveryCases.stream().filter(value ->
						value.selectedSourceCount() == 0 && !"selection_no_source".equals(value.terminalReason())).count(),
				"selectedSourceCount", recoveryCases.stream().mapToInt(EvaluationRunner.CaseRun::selectedSourceCount).sum()));
		result.put("selection", Map.of(
				"selectedSourceCount", run.cases().stream().mapToInt(
						EvaluationRunner.CaseRun::selectedSourceCount).sum(),
				"targetExcludedCount", run.cases().stream().mapToInt(
						EvaluationRunner.CaseRun::targetExcludedCount).sum(),
				"selectionExcludedCount", run.cases().stream().mapToInt(
						EvaluationRunner.CaseRun::selectionExcludedCount).sum(),
				"targetExclusionReasons", aggregateExclusions(run.cases(), true),
				"selectionExclusionReasons", aggregateExclusions(run.cases(), false)));
		result.put("lossAndAccuracy", aggregateMetrics(run.cases()));
		Map<String, Long> policyTotals = new LinkedHashMap<>();
		policyCounts(null).forEach((key, count) -> policyTotals.put(key, 0L));
		for (var item : run.cases()) if (item.assessment() != null)
			policyCounts(item.assessment()).forEach((key, count) -> policyTotals.merge(key, count.longValue(), Long::sum));
		result.put("candidatePolicy", policyTotals);
		result.put("explanationKo", List.of(
				"SELECTION_RECOVERY는 기존 선택 결과가 0개일 때만 수행하는 Flash 선택 복구입니다. 추가 호출·비용·속도는 이 단계에 포함되며 원래 분류, 별칭 근거와 모델의 선택 이유는 임시 검토자료에 남습니다. 목록 글의 다른 가게 정보가 섞일 위험은 사람 검토로 확인해야 합니다.",
				"collection은 선택한 대상 사실용 출처 중 실제 사용 가능한 근거를 얻은 비율입니다. 참고용 출처는 분자·분모에서 모두 제외합니다.",
				"structuring은 Flash가 만든 사실 중 기계 검증을 통과한 비율입니다.",
				"기계 검증과 usable은 정확도의 정답지가 아닙니다. 의미 정확도·누락은 현재 채팅에서 원문 검토 전까지 pending/unavailable입니다.",
				"충돌은 모델이 반환하고 원문 인용이 검증된 사실 대안만 셉니다. 미발견 의미 충돌은 자동 검증할 수 없으므로 원문 검토가 필요합니다.",
				"충돌값은 검증된 공식 자료 → 남은 출처 모두 비교 가능한 최신 날짜 → Tavily 관련도 score → 반환 순서로 채택합니다. 선택은 진실성 보증이 아니며 원래 대안·근거·선택 이유는 임시 검토자료에 남습니다.",
				"대표 메뉴는 Gemini 순서에서 검증된 중복을 빼고 최대 3개만 남깁니다. 초과·중복 수는 candidatePolicy에 기록합니다.",
				"READY는 검토 자료가 준비됐다는 뜻일 뿐 검토 완료가 아닙니다. cap 생략·상류 실패·비활성화는 case별 material에 기록합니다.",
				"API 비용·latency는 Tavily와 Flash만 포함합니다. 채팅 구독/사용 한도와 검토 시간은 별도이며 무료나 0 비용으로 단정하지 않습니다.",
				"보고서는 자동 승자나 production 전환 결론을 만들지 않습니다."));
		return result;
	}

	private static Map<String, Object> aggregateMetrics(List<EvaluationRunner.CaseRun> cases) {
		long selected = cases.stream().filter(value -> value.mapFlow() == null || !value.mapFlow().keywordOnly())
				.flatMap(value -> value.selectedRelations().values().stream())
				.filter(BranchRelation::targetFactEligible).count();
		long usableSources = cases.stream().filter(value -> value.acquisitions() != null)
				.flatMap(value -> value.acquisitions().sources().stream()
						.filter(source -> value.selectedRelations()
								.get(source.source().document().sourceId())
								.targetFactEligible() && source.outcome().usable())).count();
		long candidateFacts = cases.stream().filter(value -> value.validation() != null)
				.mapToLong(value -> value.validation().candidate().facts().size()
						+ value.validation().rejections().size()
						+ (value.assessment() == null ? 0
								: value.assessment().duplicateMenusRemoved()
										+ value.assessment().menusCapped())).sum();
		long acceptedFacts = cases.stream().filter(value -> value.validation() != null)
				.mapToLong(value -> value.validation().candidate().facts().size()).sum();
		Map<String, Object> fields = new LinkedHashMap<>();
		Map<String, Object> fieldCorrectness = new LinkedHashMap<>();
		for (Field field : Field.values()) {
			long denominator = cases.size();
			long numerator = cases.stream().filter(value -> value.quality() != null
					&& value.quality().fieldCoverage().get(field)).count();
			fields.put(field.name(), raw(numerator, denominator, denominator));
			fieldCorrectness.put(field.name(), semanticMetric(reviewStatus(cases)));
		}
		return Map.of(
				"collection", raw(usableSources, selected, cases.size()),
				"structuring", raw(acceptedFacts, candidateFacts, cases.size()),
				"semanticPrecision", semanticMetric(reviewStatus(cases)),
				"semanticCoverage", semanticMetric(reviewStatus(cases)),
				"fieldCoverage", fields,
				"fieldCorrectness", fieldCorrectness,
				"menu", Map.of(
						"representativeSummary", semanticMetric(reviewStatus(cases)),
						"exactMenuName", semanticMetric(reviewStatus(cases)),
						"exactPrice", semanticMetric(reviewStatus(cases))),
				"correctnessAuthority", "MANUAL_REVIEW_NOT_COMPLETED");
	}

	private static Map<String, Long> aggregateExclusions(List<EvaluationRunner.CaseRun> cases,
			boolean target) {
		Map<ExclusionReason, Long> totals = new EnumMap<>(ExclusionReason.class);
		for (ExclusionReason reason : ExclusionReason.values()) totals.put(reason, 0L);
		for (EvaluationRunner.CaseRun value : cases) {
			Map<ExclusionReason, Long> source = target
					? value.targetExclusionReasons() : value.selectionExclusionReasons();
			for (ExclusionReason reason : ExclusionReason.values())
				totals.compute(reason, (key, count) -> count + source.get(reason));
		}
		return enumCounts(totals);
	}

	private static Map<String, Object> cost(EvaluationExecutionGate.ApprovedRun approved,
			EvaluationRunner.RunResult run) {
		EvaluationRunProtocol.Authority authority = approved.record().authority();
		BigDecimal prior = authority.priorSpendUsd() != null ? authority.priorSpendUsd()
				: authority.priorSpendUpperBoundUsd() != null ? authority.priorSpendUpperBoundUsd()
				: BigDecimal.ZERO;
		EvaluationRunner.CostKind priorKind = authority.priorSpendUsd() != null
				? EvaluationRunner.CostKind.ACTUAL
				: authority.priorSpendUpperBoundUsd() != null
						? EvaluationRunner.CostKind.CONSERVATIVE_UPPER_BOUND
							: EvaluationRunner.CostKind.ACTUAL;
		EvaluationRunProtocol.RetryPredecessor predecessor = approved.retryPredecessor();
		BigDecimal candidateAll = run.cost().chargedUsd().add(prior);
		BigDecimal priorKnown = predecessor != null
				? predecessor.knownActualLowerBoundUsd()
				: priorKind == EvaluationRunner.CostKind.ACTUAL ? prior : BigDecimal.ZERO;
		BigDecimal candidateKnown = run.cost().knownActualUsd().add(priorKnown);
		EvaluationRunner.CostKind candidateKind;
		if (run.cost().kind() == EvaluationRunner.CostKind.UNAVAILABLE) {
			candidateKind = EvaluationRunner.CostKind.UNAVAILABLE;
		}
		else if (run.cost().kind() == EvaluationRunner.CostKind.ACTUAL
				&& priorKind == EvaluationRunner.CostKind.ACTUAL) {
			candidateKind = EvaluationRunner.CostKind.ACTUAL;
		}
		else {
			candidateKind = EvaluationRunner.CostKind.CONSERVATIVE_UPPER_BOUND;
		}
		EvaluationRunProtocol.ResearchBaseline baseline = approved.researchBaseline();
		boolean comparable = baseline != null
				&& baseline.corpusDigest().equals(approved.corpus().digest())
				&& baseline.pricingBasisDigest().equals(authority.pricing().basisDigest())
				&& COMPARABLE_RESEARCH_PROFILE.equals(baseline.profileVersion());
		BigDecimal baselineCost = baseline == null ? BigDecimal.ZERO : baseline.costUsd();
		BigDecimal allIncurred = candidateAll.add(baselineCost);
		BigDecimal allIncurredKnown = candidateKnown.add(baselineCost);
		BigDecimal primaryAttempts = authority.attemptKind() == EvaluationRunProtocol.AttemptKind.PRIMARY
				? run.cost().chargedUsd()
				: predecessor == null ? prior : predecessor.primarySpendUsd();
		BigDecimal retryAttempts = authority.attemptKind() == EvaluationRunProtocol.AttemptKind.RETRY
				? run.cost().chargedUsd().add(predecessor == null
						? BigDecimal.ZERO : predecessor.retrySpendUsd())
				: BigDecimal.ZERO;
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("currentCandidateOperational", costSnapshot(run.cost()));
		result.put("primaryAttemptUsd", money(primaryAttempts));
		result.put("retryAttemptUsd", money(retryAttempts));
		result.put("priorAttempt", Map.of("kind", priorKind.name(), "chargedUsd", money(prior)));
		result.put("candidateAllAttempts", Map.of("kind", candidateKind.name(),
				"chargedUsd", money(candidateAll),
				"knownActualLowerBoundUsd", money(candidateKnown)));
		result.put("researchBaseline", baseline == null ? Map.of("available", false)
				: Map.of("available", true, "comparable", comparable, "costUsd", money(baselineCost),
						"reusedOffline", true, "newSpendUsd", money(BigDecimal.ZERO)));
		result.put("allIncurred", Map.of("kind", candidateKind.name(),
				"chargedUsd", money(allIncurred),
				"knownActualLowerBoundUsd", money(allIncurredKnown),
				"baselineIncludedExactlyOnce", baseline != null));
		if (comparable && run.status() == EvaluationRunner.RunStatus.COMPLETE
				&& run.providerCalls() > 0
				&& candidateKind == EvaluationRunner.CostKind.ACTUAL
				&& baselineCost.signum() > 0) {
			BigDecimal reduction = baselineCost.subtract(candidateAll)
					.divide(baselineCost, 6, RoundingMode.HALF_UP)
					.multiply(BigDecimal.valueOf(100));
			result.put("researchReduction", Map.of("available", true,
					"percent", reduction.setScale(1, RoundingMode.HALF_UP)));
		}
		else {
			result.put("researchReduction", Map.of("available", false,
					"reason", baseline == null ? "baseline_absent"
							: !comparable ? "baseline_not_comparable"
									: run.status() != EvaluationRunner.RunStatus.COMPLETE
											? "run_not_complete"
											: run.providerCalls() == 0 ? "no_provider_calls"
													: "candidate_cost_not_actual"));
		}
		return result;
	}

	private static EvaluationRunner.CostSnapshot costOf(List<EvaluationRunner.CallRecord> calls) {
		BigDecimal charged = calls.stream().map(EvaluationRunner.CallRecord::chargedUsd)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
		BigDecimal actual = calls.stream().map(EvaluationRunner.CallRecord::knownActualUsd)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
		EvaluationRunner.CostKind kind = calls.isEmpty() ? EvaluationRunner.CostKind.UNAVAILABLE
				: calls.stream().allMatch(
						value -> value.costKind() == EvaluationRunner.CostKind.ACTUAL)
						? EvaluationRunner.CostKind.ACTUAL
						: EvaluationRunner.CostKind.CONSERVATIVE_UPPER_BOUND;
		return new EvaluationRunner.CostSnapshot(kind, charged, actual);
	}

	private static Map<String, Object> costSnapshot(EvaluationRunner.CostSnapshot value) {
		return Map.of("kind", value.kind().name(), "chargedUsd", money(value.chargedUsd()),
				"knownActualLowerBoundUsd", money(value.knownActualUsd()));
	}

	private static Map<String, Object> raw(long numerator, long denominator, long sampleCount) {
		Map<String, Object> value = new LinkedHashMap<>();
		value.put("numerator", numerator);
		value.put("denominator", denominator);
		value.put("sampleCount", sampleCount);
		value.put("percent", denominator == 0 ? null : BigDecimal.valueOf(numerator)
				.multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(denominator), 1,
						RoundingMode.HALF_UP));
		return value;
	}

	private static Map<String, Object> semanticMetric(String status) {
		Map<String, Object> value = new LinkedHashMap<>(raw(0, 0, 0));
		value.put("status", status);
		value.put("reason", "manual_review_not_completed");
		return value;
	}

	private static <E extends Enum<E>> Map<String, Long> enumCounts(Map<E, Long> counts) {
		Map<String, Long> result = new LinkedHashMap<>();
		counts.forEach((key, value) -> result.put(key.name(), value));
		return result;
	}

	private static Map<BranchRelation, Long> branchCounts(Map<String, BranchRelation> relations) {
		Map<BranchRelation, Long> result = new EnumMap<>(BranchRelation.class);
		for (BranchRelation relation : BranchRelation.values()) result.put(relation, 0L);
		for (BranchRelation relation : relations.values())
			result.compute(relation, (ignored, count) -> count + 1);
		return result;
	}

	private static Long percentile(List<Long> values, double percentile) {
		if (values.isEmpty()) return null;
		int index = Math.max(0, (int) Math.ceil(percentile * values.size()) - 1);
		return values.get(index);
	}

	private static String human(EvaluationExecutionGate.ApprovedRun approved,
			EvaluationRunner.RunResult run) {
		List<Long> elapsed = run.cases().stream().map(EvaluationRunner.CaseRun::elapsedMillis)
				.sorted().toList();
		StringBuilder value = new StringBuilder();
		value.append("# 장소 보강 Search10 평가 결과\n\n")
				.append("- 상태: `").append(run.status()).append("`\n")
				.append("- 완료 case: ").append(run.cases().size()).append(" / ")
				.append(approved.record().authority().caseCount()).append("\n")
				.append("- 외부 호출: ").append(run.providerCalls()).append("\n")
				.append("- 후보 실행 비용: $").append(money(run.cost().chargedUsd())).append(" (`")
				.append(run.cost().kind()).append("`)\n")
				.append("- 수집·구조화 case 지연 p50 / p95: ").append(percentile(elapsed, 0.50))
				.append("ms / ").append(percentile(elapsed, 0.95)).append("ms\n\n")
				.append("주소는 검색어 힌트로 전달되지만, 출처 선택 기준으로는 사용하지 않았습니다.\n\n")
				.append("Pro/대체 Judge API는 호출하지 않았습니다. 기계 검증 통과와 usable은 의미 정확도나 승인 결과가 아닙니다.\n\n")
				.append("원문 채팅 검토: ").append(reviewStatus(run.cases())).append(" (검토 완료 0건). ")
				.append("READY는 자료 준비, SAMPLE_CAP/BYTE_CAP은 생략, DISABLED는 미사용, UPSTREAM_TERMINAL은 상류 종료입니다.\n\n")
				.append("채팅은 별도 구독/사용 한도를 소비합니다. 금전 비용을 0으로 가정하지 않으며 검토 시간도 API 지연에 포함하지 않습니다. ")
				.append("case ID별 검토 메모와 사용자 판단을 별도로 남깁니다.\n\n");
		if (approved.record().authority().mapFirst()) value.append("## 지도 우선 흐름 읽는 법\n\n")
				.append("비용은 USD이며 각 단계의 실제 호출·상한 정산과 시간을 함께 표시합니다. 키워드 전용 단계의 의도적인 웹 Extract 생략은 수집 실패로 세지 않습니다.\n\n")
				.append("카카오 Advanced 응답에서 매장 기본정보·메뉴만 객관 정보에, 리뷰 블록은 키워드 참고에 사용했습니다. 화면 틀·실패는 별도 기록합니다. 지도 관측이 진실이나 공식 인증이라는 뜻은 아닙니다.\n\n")
				.append("메뉴·가격·주차·영업시간 중 전체가 비었던 필드만 웹으로 보강합니다. 메뉴 한 개·주차 불가·부분 요일도 populated로 유지하며 완전성 보증은 아닙니다. 모두 채워졌다면 Search 요약으로 키워드만 만들고 웹 Extract를 생략합니다.\n\n")
				.append("두 번째 Gemini가 키워드 통합을 함께 수행합니다. 출력 잘림 복구·선택 복구는 추가 호출로 집계하며 별도 키워드 다듬기 호출은 없습니다. 의미 품질·중복·누락은 원문 검토가 필요합니다.\n\n");
		for (EvaluationRunner.CaseRun item : run.cases()) {
			value.append("- ").append(item.reportCaseId()).append(": ").append(item.terminal())
					.append(" / 사유 ").append(item.terminalReason())
					.append(" / 대상 지점명 ").append(item.targetBranchSpecified() ? "있음" : "없음")
					.append(" / 선택 자료 관계 ").append(branchCounts(item.selectedRelations()))
					.append(" / 채택 사실 ").append(item.validation() == null ? 0 : item.validation().candidate().facts().size())
				.append(" / 기계 검증 탈락 ").append(item.validation() == null ? 0 : item.validation().rejections().size())
				.append(" / 실제 충돌 ").append(item.assessment() == null ? 0 : item.assessment().actualConflictCount())
				.append(" / 공식 우선 ").append(item.assessment() == null ? 0 : item.assessment().officialPriorityCount())
				.append(" / 최신·점수·순서·동치 ").append(item.assessment() == null ? "미실행" :
						policyCounts(item.assessment()).get("latestPriorityConflicts") + "·"
						+ policyCounts(item.assessment()).get("scorePriorityConflicts") + "·"
						+ policyCounts(item.assessment()).get("providerOrderPriorityConflicts") + "·"
						+ policyCounts(item.assessment()).get("equivalentClaims"))
				.append(" / 미해결 ").append(item.assessment() == null ? 0 : item.assessment().validUnresolvedConflictCount())
				.append(" / 근거오류 ").append(item.assessment() == null ? 0 : item.assessment().invalidEvidenceConflictCount())
					.append(" / 메뉴 중복·초과 ").append(item.assessment() == null ? 0 : item.assessment().duplicateMenusRemoved())
					.append("·").append(item.assessment() == null ? 0 : item.assessment().menusCapped())
					.append(" / 검토 자료 ").append(item.reviewMaterial())
					.append(" / 비용 $").append(money(item.cost().chargedUsd()))
					.append(" (").append(item.cost().kind()).append(") / ").append(item.elapsedMillis()).append("ms\n");
			if (item.mapFlow() != null) {
				var flow = item.mapFlow();
				value.append("  - 지도 수집: ").append(flow.capture().outcome()).append(" / coverage ").append(flow.capture().coverage())
						.append(" / 지도 구조화: ").append(flow.mapValidation().candidate().outcome()).append("\n")
						.append("  - 처음 빈 필드: ").append(flow.initialMissing()).append(" / 웹 경로: ").append(flow.keywordOnly() ? "키워드 전용" : "빈 필드 보강 + 키워드")
						.append(" / 지도 값 덮어쓰기 무시: ").append(flow.merge() == null ? 0 : flow.merge().ignoredLockedFacts()).append("\n")
						.append("  - 필드별 확보·보강·유지: ").append(mapFirst(item).get("fields")).append("\n")
						.append("  - 키워드·통합 한계: ").append(mapFirst(item).get("keywords")).append("\n")
						.append("  - 검색 요청/응답 대조: ").append(flow.diagnostic() == null ? "NOT_OBSERVED" : flow.diagnostic().status()).append(" (실제 query/options/request_id는 승인된 임시 자료에서만 대조)\n");
				for (EvaluationRunner.Stage stage : EvaluationRunner.Stage.values()) {
					var record = item.stages().get(stage);
					var calls = run.calls().stream().filter(call -> call.reportCaseId().equals(item.reportCaseId()) && call.stage() == stage).toList();
					value.append("  - ").append(stage).append(": ").append(record.terminal()).append(" / ").append(record.reason())
							.append(" / 호출 ").append(record.calls()).append(" / $").append(money(costOf(calls).chargedUsd())).append(" / ").append(record.latencyMillis()).append("ms\n");
				}
			}
		}
		value.append("\n각 case의 단계별 실패, 선택·제외·재시도, 비용·호출과 원시 분자/분모는 report.json에 있습니다.\n\n")
				.append("재실행 비용은 primary/retry로 분리합니다. 이 보고서는 자동 승자나 production 전환 결론을 내리지 않습니다. 사람이 보고 승인합니다.\n");
		return value.toString();
	}

	private static void assertSanitized(EvaluationExecutionGate.ApprovedRun approved,
			byte[] json, String human) {
		String combined = new String(json, StandardCharsets.UTF_8) + human;
		JsonNode structured;
		try { structured = JSON.readTree(json); }
		catch (RuntimeException failure) { throw new ReportFailure("report JSON cannot be inspected"); }
		for (EvaluationRunProtocol.CaseInput input : approved.corpus().cases()) {
			for (String forbidden : List.of(input.providerPlaceId(), input.target().name(),
					Objects.toString(input.target().roadAddress(), ""),
					Objects.toString(input.target().lotAddress(), ""))) {
				if (!forbidden.isBlank() && (containsTextValue(structured, forbidden)
						|| human.lines().map(String::strip).anyMatch(forbidden::equals)))
					throw new ReportFailure("report contains forbidden place identity");
			}
		}
		if (combined.contains(approved.tavilyCredential())
				|| combined.contains(approved.geminiCredential())
				|| combined.contains("https://api.tavily.com/")
				|| combined.contains("generativelanguage.googleapis.com"))
			throw new ReportFailure("report contains forbidden provider material");
	}

	private static boolean containsTextValue(JsonNode node, String forbidden) {
		if (node.isString()) return forbidden.equals(node.stringValue());
		if (!node.isObject() && !node.isArray()) return false;
		for (JsonNode child : node) {
			if (containsTextValue(child, forbidden)) return true;
		}
		return false;
	}

	private static void writeNew(Path target, byte[] bytes) {
		Path temporary = target.resolveSibling("." + target.getFileName() + ".tmp");
		try {
			if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
				throw new IOException("report target already exists");
			Files.write(temporary, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
			Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
		}
		catch (IOException failure) {
			try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
			throw new ReportFailure("report cannot be written");
		}
	}

	private static String money(BigDecimal value) {
		return value.setScale(9, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
	}

	private static String text(JsonNode root, String key) {
		JsonNode value = root.get(key);
		require(value != null && value.isTextual(), key + " is missing");
		return value.stringValue();
	}

	private static String digest(String value) {
		require(value.matches("[0-9a-f]{64}"), "invalid digest");
		return value;
	}

	private static void require(boolean condition, String message) {
		if (!condition) throw new ReportFailure(message);
	}

	record Written(Path json, Path human, String digest) { }
	record Receipt(boolean completed, EvaluationRunProtocol.Phase phase, String executionId,
			String implementationRef, String artifactDigest, String corpusDigest,
			boolean evidenceReviewEnabled, String evidenceBundleDigest) { }
	record EvidenceBundleReceipt(int sampleCount, long bytes, String bundleDigest,
			java.time.Instant expiresAt) { }

	static final class ReportFailure extends RuntimeException {
		ReportFailure(String message) { super(message, null, false, false); }
	}
}
