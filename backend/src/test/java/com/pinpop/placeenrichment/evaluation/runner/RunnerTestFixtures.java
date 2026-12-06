package com.pinpop.placeenrichment.evaluation.runner;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import com.pinpop.placeenrichment.evaluation.core.EvaluationContract.Target;
import com.pinpop.placeenrichment.evaluation.core.Search10ArtifactBundle;

final class RunnerTestFixtures {

	static final Instant NOW = Instant.parse("2026-09-25T00:00:00Z");
	static final String SHA = "a".repeat(40);
	static final String DIGEST = "b".repeat(64);

	private RunnerTestFixtures() { }

	static EvaluationRunProtocol.Authority authority(int cases) {
		Map<EvaluationRunProtocol.Operation, EvaluationRunProtocol.OperationBinding> operations =
				new EnumMap<>(EvaluationRunProtocol.Operation.class);
		for (EvaluationRunProtocol.Operation operation : EvaluationRunProtocol.legacyOperations()) {
			operations.put(operation, EvaluationRunProtocol.expectedBinding(operation,
					Duration.ofSeconds(30), new BigDecimal("1.000000000")));
		}
		return new EvaluationRunProtocol.Authority(EvaluationRunProtocol.Phase.PILOT,
				EvaluationRunProtocol.AttemptKind.PRIMARY, SHA, DIGEST,
				Search10ArtifactBundle.load().digest(), DIGEST, cases, operations,
				"TAVILY_API_KEY", "GEMINI_API_KEY",
				new EvaluationRunProtocol.Terms(true, true, true, true, true, true, true),
				new EvaluationRunProtocol.Pricing(NOW.minusSeconds(60), NOW.plusSeconds(3600),
						DIGEST, new BigDecimal("0.01"), new BigDecimal("0.10"),
						new BigDecimal("0.20")),
				BigDecimal.valueOf(cases * 10L), BigDecimal.valueOf(cases * 10L),
				cases * EvaluationRunProtocol.MAX_CALLS_PER_CASE, Duration.ofMinutes(5),
				null, null, null, null,
				new EvaluationRunProtocol.ReviewPolicy(false, 0, 0, Duration.ZERO),
				null, null, null);
	}

	static EvaluationRunProtocol.CaseInput caseInput(String id) {
		return new EvaluationRunProtocol.CaseInput(id, "123456",
				new Target("Example Cafe Central", "1 Example-ro", null, "Cafe", NOW), null);
	}

	static EvaluationExecutionGate.ApprovedRun approved(Path report, int cases) {
		EvaluationRunProtocol.Authority authority = authority(cases);
		EvaluationRunProtocol.ParsedRecord record = new EvaluationRunProtocol.ParsedRecord(
				Path.of("record.md"), "docs/executions/" + EvaluationRunProtocol.FEATURE_SLUG
						+ "/pilot-1.md", "pilot-1", SHA, authority);
		List<EvaluationRunProtocol.CaseInput> values = java.util.stream.IntStream.range(0, cases)
				.mapToObj(index -> caseInput("case-" + (index + 1))).toList();
		EvaluationRunProtocol.Corpus corpus = new EvaluationRunProtocol.Corpus(
				Path.of("corpus.json"), EvaluationRunProtocol.Phase.PILOT, values, DIGEST);
		return new EvaluationExecutionGate.ApprovedRun(record, corpus, report, null,
				authority.artifactDigest(), SHA, DIGEST, NOW, "tavily-secret", "gemini-secret",
				null, null);
	}

	static Map<String, String> credentials() {
		return Map.of("TAVILY_API_KEY", "tavily-secret", "GEMINI_API_KEY", "gemini-secret");
	}

	static EvaluationExecutionGate.ApprovedRun mapFirst(Path report, Path review) {
		var base = approved(report, 1);
		var value = base.record().authority();
		var policy = review == null ? value.evidenceReview()
				: new EvaluationRunProtocol.ReviewPolicy(true, 1, 1_048_576, Duration.ofHours(1));
		String artifacts = com.pinpop.placeenrichment.evaluation.core.MapFirstArtifactBundle.load().digest();
		var operations = new EnumMap<EvaluationRunProtocol.Operation, EvaluationRunProtocol.OperationBinding>(value.operations());
		for (var operation : List.of(EvaluationRunProtocol.Operation.SEARCH, EvaluationRunProtocol.Operation.BASIC_EXTRACT,
				EvaluationRunProtocol.Operation.ADVANCED_EXTRACT)) operations.put(operation, EvaluationRunProtocol.expectedBinding(operation,
				Duration.ofSeconds(operation == EvaluationRunProtocol.Operation.SEARCH ? 8 : 10), BigDecimal.ONE));
		operations.put(EvaluationRunProtocol.Operation.MAP_EXTRACT, EvaluationRunProtocol.expectedBinding(
				EvaluationRunProtocol.Operation.MAP_EXTRACT, Duration.ofSeconds(60), BigDecimal.ONE));
		var authority = new EvaluationRunProtocol.Authority(value.phase(), value.attemptKind(), value.reviewedImplementationRef(),
				value.runnerSourceDigest(), artifacts, value.corpusDigest(), value.caseCount(), operations,
				value.tavilyCredentialRef(), value.geminiCredentialRef(), value.terms(), value.pricing(),
				BigDecimal.valueOf(15), BigDecimal.valueOf(15), 15, value.operationalTimeout(), null, null, null,
				null, policy, null, null, null, true);
		var input = new EvaluationRunProtocol.CaseInput("case-1", "123456", new Target("예시식당 성수점",
				"서울 예시로 1", null, "음식점", NOW), "성수점");
		var record = new EvaluationRunProtocol.ParsedRecord(base.record().path(), "docs/executions/"
				+ EvaluationRunProtocol.MAP_REPAIR_FEATURE_SLUG + "/pilot-1.md", "pilot-1", SHA, authority);
		return new EvaluationExecutionGate.ApprovedRun(record, new EvaluationRunProtocol.Corpus(base.corpus().path(),
				value.phase(), List.of(input), DIGEST), report, review, artifacts, SHA, DIGEST, NOW,
				base.tavilyCredential(), base.geminiCredential(), null, null);
	}

	static EvaluationExecutionGate.ApprovedRun approvedWithReview(Path report, Path review,
			int cases, EvaluationRunProtocol.ReviewPolicy policy) {
		EvaluationExecutionGate.ApprovedRun base = approved(report, cases);
		EvaluationRunProtocol.Authority value = base.record().authority();
		EvaluationRunProtocol.Authority authority = new EvaluationRunProtocol.Authority(
				value.phase(), value.attemptKind(), value.reviewedImplementationRef(),
				value.runnerSourceDigest(), value.artifactDigest(), value.corpusDigest(),
				value.caseCount(), value.operations(), value.tavilyCredentialRef(),
				value.geminiCredentialRef(), value.terms(), value.pricing(), value.attemptBudgetUsd(),
				value.availableCreditsUsd(), value.callCap(), value.operationalTimeout(),
				null, null, null, null, policy, null, null, null);
		return new EvaluationExecutionGate.ApprovedRun(new EvaluationRunProtocol.ParsedRecord(
				base.record().path(), base.record().relativePath(), base.record().executionId(),
				base.record().specRef(), authority), base.corpus(), report, review,
				base.artifactDigest(), base.implementationRef(), base.sourceDigest(), base.approvedAt(),
				base.tavilyCredential(), base.geminiCredential(), null, null);
	}
}
