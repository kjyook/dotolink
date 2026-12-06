package com.pinpop.placeenrichment.evaluation.runner;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter;
import com.pinpop.placeenrichment.evaluation.core.EvaluationContract;
import com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract;
import com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract;
import com.pinpop.placeenrichment.evaluation.core.Search10QualityContract;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EvaluationReportTest {

	@TempDir Path temporary;

	@Test
	void sanitizedReportExplainsRawCountsLatencyCostAndHumanDecision() throws Exception {
		EvaluationExecutionGate.ApprovedRun approved = RunnerTestFixtures.approved(this.temporary, 1);
		EvaluationRunner.RunResult run = new EvaluationRunner(new StaticTime()).run(approved,
				new SafeStopGateway(approved.record().authority()),
				EvaluationRunner.EvidenceReviewBundle.none());

		EvaluationReport.Written written = EvaluationReport.write(approved, run, null);
		String raw = Files.readString(written.json());
		JsonNode root = JsonMapper.builder().build().readTree(raw);

		assertThat(raw).doesNotContain("Example Cafe Central", "123456", "1 Example-ro",
				"https://example.com", "tavily-secret", "gemini-secret");
		assertThat(root.path("humanDecision").path("automaticWinner").booleanValue()).isFalse();
		assertThat(root.path("aggregate").path("latency").path("sampleCount").intValue())
				.isEqualTo(1);
		assertThat(root.path("aggregate").path("lossAndAccuracy")
				.path("collection").path("denominator").longValue()).isZero();
		JsonNode addressSelection = root.path("cases").get(0).path("selection")
				.path("addressUsedForSelection");
		assertThat(addressSelection.isBoolean()).isTrue();
		assertThat(addressSelection.booleanValue()).isFalse();
		assertThat(root.path("cases").get(0).path("selection")
				.path("targetExclusionReasons").path("NAME_MISMATCH").longValue())
				.isEqualTo(1);
		assertThat(root.path("cases").get(0).path("quality").path("usable").booleanValue())
				.isFalse();
		assertThat(root.path("cases").get(0).path("quality").path("coverage")
				.path("numerator").longValue()).isZero();
		assertThat(root.path("cases").get(0).path("quality").path("coverage")
				.path("percent").decimalValue()).isEqualByComparingTo("0.0");
		assertThat(root.path("aggregate").path("lossAndAccuracy")
				.path("fieldCoverage").path("MENU").path("denominator").longValue())
				.isEqualTo(1);
		assertThat(root.path("aggregate").path("lossAndAccuracy")
				.path("fieldCorrectness").path("MENU").path("status").stringValue())
				.isEqualTo("UNAVAILABLE");
		assertThat(root.path("aggregate").path("lossAndAccuracy")
				.path("menu").path("representativeSummary").path("status").stringValue())
				.isEqualTo("UNAVAILABLE");
		assertThat(root.path("cost").path("currentCandidateOperational")
				.path("kind").stringValue()).isEqualTo("ACTUAL");
		assertThat(Files.readString(written.human()))
				.contains("사람이", "p50 / p95", "주소는 검색어 힌트로 전달되지만, 출처 선택 기준으로는 사용하지 않았습니다.")
				.doesNotContain("Example Cafe Central", "1 Example-ro");
	}

	@Test
	void incidentalLowEntropyIdentitySubstringDoesNotRejectASanitizedReport() throws Exception {
		Path reportDirectory = Files.createDirectory(this.temporary.resolve("short-identity-report"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(reportDirectory, 1);
		EvaluationRunProtocol.CaseInput input = new EvaluationRunProtocol.CaseInput("case-1", "1",
				new EvaluationContract.Target("상태", "1", null, "Cafe", RunnerTestFixtures.NOW),
				null);
		EvaluationRunProtocol.Corpus corpus = new EvaluationRunProtocol.Corpus(
				base.corpus().path(), base.corpus().phase(), List.of(input), base.corpus().digest());
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				base.record(), corpus, reportDirectory, null, base.artifactDigest(),
				base.implementationRef(), base.sourceDigest(), base.approvedAt(),
				base.tavilyCredential(), base.geminiCredential(), null, null);
		EvaluationRunner.RunResult run = new EvaluationRunner(new StaticTime()).run(approved,
				new SafeStopGateway(approved.record().authority()),
				EvaluationRunner.EvidenceReviewBundle.none());

		EvaluationReport.Written written = EvaluationReport.write(approved, run, null);

		assertThat(Files.readString(written.json())).doesNotContain("\"providerPlaceId\"");
		assertThat(Files.readString(written.human())).contains("상태: `COMPLETE`");
	}

	@Test
	void comparableOfflineResearchBaselineIsCountedOnceAndNeverAsNewSpend() throws Exception {
		Path reportDirectory = Files.createDirectory(this.temporary.resolve("baseline-report"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(reportDirectory, 1);
		EvaluationRunProtocol.ResearchBaseline baseline = new EvaluationRunProtocol.ResearchBaseline(
				this.temporary.resolve("offline-research.json"), "research-1",
				base.implementationRef(), base.artifactDigest(), base.corpus().digest(),
				EvaluationReport.COMPARABLE_RESEARCH_PROFILE,
				base.record().authority().pricing().basisDigest(), new BigDecimal("5"),
				RunnerTestFixtures.DIGEST);
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				base.record(), base.corpus(), reportDirectory, null, base.artifactDigest(),
				base.implementationRef(), base.sourceDigest(), base.approvedAt(),
				base.tavilyCredential(), base.geminiCredential(), baseline, null);
		EvaluationRunner.RunResult run = new EvaluationRunner(new StaticTime()).run(approved,
				new SafeStopGateway(approved.record().authority()),
				EvaluationRunner.EvidenceReviewBundle.none());

		JsonNode cost = JsonMapper.builder().build().readTree(
				Files.readString(EvaluationReport.write(approved, run, null).json())).path("cost");

		assertThat(cost.path("currentCandidateOperational").path("chargedUsd").stringValue())
				.isEqualTo("0.25");
		assertThat(cost.path("researchBaseline").path("costUsd").stringValue())
				.isEqualTo("5");
		assertThat(cost.path("researchBaseline").path("newSpendUsd").stringValue())
				.isEqualTo("0");
		assertThat(cost.path("allIncurred").path("chargedUsd").stringValue())
				.isEqualTo("5.25");
		assertThat(cost.path("allIncurred").path("baselineIncludedExactlyOnce").booleanValue())
				.isTrue();
		assertThat(cost.path("researchReduction").path("percent").decimalValue())
				.isEqualByComparingTo("95.0");
	}

	@Test
	void zeroProviderUsageCannotBecomeAResearchCostReduction() throws Exception {
		Path reportDirectory = Files.createDirectory(this.temporary.resolve("zero-usage-report"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(reportDirectory, 1);
		EvaluationRunProtocol.ResearchBaseline baseline = new EvaluationRunProtocol.ResearchBaseline(
				this.temporary.resolve("zero-usage-research.json"), "research-1",
				base.implementationRef(), base.artifactDigest(), base.corpus().digest(),
				EvaluationReport.COMPARABLE_RESEARCH_PROFILE,
				base.record().authority().pricing().basisDigest(), new BigDecimal("5"),
				RunnerTestFixtures.DIGEST);
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				base.record(), base.corpus(), reportDirectory, null, base.artifactDigest(),
				base.implementationRef(), base.sourceDigest(), base.approvedAt(),
				base.tavilyCredential(), base.geminiCredential(), baseline, null);
		EvaluationRunner.RunResult run = new EvaluationRunner(new StaticTime()).run(approved,
				new SafeStopGateway(approved.record().authority(), Optional.of(BigDecimal.ZERO)),
				EvaluationRunner.EvidenceReviewBundle.none());

		JsonNode cost = JsonMapper.builder().build().readTree(
				Files.readString(EvaluationReport.write(approved, run, null).json())).path("cost");

		assertThat(cost.path("currentCandidateOperational").path("kind").stringValue())
				.isEqualTo("CONSERVATIVE_UPPER_BOUND");
		assertThat(cost.path("currentCandidateOperational").path("chargedUsd").stringValue())
				.isEqualTo("1");
		assertThat(cost.path("researchReduction").path("available").booleanValue()).isFalse();
		assertThat(cost.path("researchReduction").path("reason").stringValue())
				.isEqualTo("candidate_cost_not_actual");
	}

	@Test
	void stoppedRunWithNoProviderCallsCannotBecomeAResearchCostReduction() throws Exception {
		Path reportDirectory = Files.createDirectory(this.temporary.resolve("no-call-report"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(reportDirectory, 1);
		EvaluationRunProtocol.Authority authority = authorityWithBudget(
				base.record().authority(), new BigDecimal("0.5"));
		EvaluationRunProtocol.ResearchBaseline baseline = new EvaluationRunProtocol.ResearchBaseline(
				this.temporary.resolve("no-call-research.json"), "research-1",
				base.implementationRef(), base.artifactDigest(), base.corpus().digest(),
				EvaluationReport.COMPARABLE_RESEARCH_PROFILE,
				base.record().authority().pricing().basisDigest(), new BigDecimal("5"),
				RunnerTestFixtures.DIGEST);
		EvaluationExecutionGate.ApprovedRun approved = withAuthority(base, authority, baseline);
		EvaluationRunner.RunResult run = new EvaluationRunner(new StaticTime()).run(approved,
				new SafeStopGateway(authority), EvaluationRunner.EvidenceReviewBundle.none());

		JsonNode cost = JsonMapper.builder().build().readTree(
				Files.readString(EvaluationReport.write(approved, run, null).json())).path("cost");

		assertThat(run.status()).isEqualTo(EvaluationRunner.RunStatus.STOPPED);
		assertThat(run.providerCalls()).isZero();
		assertThat(cost.path("currentCandidateOperational").path("kind").stringValue())
				.isEqualTo("UNAVAILABLE");
		assertThat(cost.path("candidateAllAttempts").path("knownActualLowerBoundUsd")
				.stringValue()).isEqualTo("0");
		assertThat(cost.path("allIncurred").path("knownActualLowerBoundUsd")
				.stringValue()).isEqualTo("5");
		assertThat(cost.path("researchReduction").path("available").booleanValue()).isFalse();
		assertThat(cost.path("researchReduction").path("reason").stringValue())
				.isEqualTo("run_not_complete");
	}

	@Test
	void retryReductionUsesPriorAndCurrentAttemptCostTogether() throws Exception {
		Path reportDirectory = Files.createDirectory(this.temporary.resolve("retry-report"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(reportDirectory, 1);
		EvaluationRunProtocol.Authority value = base.record().authority();
		EvaluationRunProtocol.Authority retry = new EvaluationRunProtocol.Authority(
				value.phase(), EvaluationRunProtocol.AttemptKind.RETRY,
				value.reviewedImplementationRef(), value.runnerSourceDigest(), value.artifactDigest(),
				value.corpusDigest(), value.caseCount(), value.operations(),
				value.tavilyCredentialRef(), value.geminiCredentialRef(), value.terms(), value.pricing(),
				value.attemptBudgetUsd(), value.availableCreditsUsd(), value.callCap(),
				value.operationalTimeout(), "pilot-previous", new BigDecimal("4"),
				new BigDecimal("4"), value.researchBaseline(), value.evidenceReview(),
				value.pilotReportDigest(), value.pilotApprovalReference(),
				value.pilotReviewCleanupDigest());
		EvaluationRunProtocol.ResearchBaseline baseline = new EvaluationRunProtocol.ResearchBaseline(
				this.temporary.resolve("retry-research.json"), "research-1",
				base.implementationRef(), base.artifactDigest(), base.corpus().digest(),
				EvaluationReport.COMPARABLE_RESEARCH_PROFILE,
				base.record().authority().pricing().basisDigest(), new BigDecimal("10"),
				RunnerTestFixtures.DIGEST);
		EvaluationRunProtocol.RetryPredecessor predecessor =
				new EvaluationRunProtocol.RetryPredecessor("pilot-previous",
						EvaluationRunProtocol.AttemptKind.PRIMARY, RunnerTestFixtures.DIGEST,
						"ACTUAL", new BigDecimal("4"), new BigDecimal("4"),
						new BigDecimal("4"), BigDecimal.ZERO, RunnerTestFixtures.SHA);
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				new EvaluationRunProtocol.ParsedRecord(base.record().path(),
						base.record().relativePath(), base.record().executionId(),
						base.record().specRef(), retry),
				base.corpus(), reportDirectory, null, base.artifactDigest(), base.implementationRef(),
				base.sourceDigest(), base.approvedAt(), base.tavilyCredential(),
				base.geminiCredential(), baseline, null, predecessor);
		EvaluationRunner.RunResult run = new EvaluationRunner(new StaticTime()).run(approved,
				new SafeStopGateway(retry), EvaluationRunner.EvidenceReviewBundle.none());

		JsonNode cost = JsonMapper.builder().build().readTree(
				Files.readString(EvaluationReport.write(approved, run, null).json())).path("cost");

		assertThat(cost.path("candidateAllAttempts").path("chargedUsd").stringValue())
				.isEqualTo("4.25");
		assertThat(cost.path("primaryAttemptUsd").stringValue()).isEqualTo("4");
		assertThat(cost.path("retryAttemptUsd").stringValue()).isEqualTo("0.25");
		assertThat(cost.path("priorAttempt").path("kind").stringValue()).isEqualTo("ACTUAL");
		assertThat(cost.path("researchReduction").path("percent").decimalValue())
				.isEqualByComparingTo("57.5");

		Path chainedDirectory = Files.createDirectory(this.temporary.resolve("chained-retry-report"));
		EvaluationRunProtocol.Authority conservativeRetry = new EvaluationRunProtocol.Authority(
				value.phase(), EvaluationRunProtocol.AttemptKind.RETRY,
				value.reviewedImplementationRef(), value.runnerSourceDigest(), value.artifactDigest(),
				value.corpusDigest(), value.caseCount(), value.operations(),
				value.tavilyCredentialRef(), value.geminiCredentialRef(), value.terms(), value.pricing(),
				value.attemptBudgetUsd(), value.availableCreditsUsd(), value.callCap(),
				value.operationalTimeout(), "pilot-previous", null, new BigDecimal("4"),
				value.researchBaseline(), value.evidenceReview(), value.pilotReportDigest(),
				value.pilotApprovalReference(), value.pilotReviewCleanupDigest());
		EvaluationRunProtocol.RetryPredecessor chainedPredecessor =
				new EvaluationRunProtocol.RetryPredecessor("pilot-previous",
						EvaluationRunProtocol.AttemptKind.RETRY, RunnerTestFixtures.DIGEST,
						"CONSERVATIVE_UPPER_BOUND", new BigDecimal("4"),
						new BigDecimal("2.5"), new BigDecimal("3.5"),
						new BigDecimal("0.5"), RunnerTestFixtures.SHA);
		EvaluationExecutionGate.ApprovedRun chained = new EvaluationExecutionGate.ApprovedRun(
				new EvaluationRunProtocol.ParsedRecord(approved.record().path(),
						approved.record().relativePath(), approved.record().executionId(),
						approved.record().specRef(), conservativeRetry),
				approved.corpus(), chainedDirectory, null,
				approved.artifactDigest(), approved.implementationRef(), approved.sourceDigest(),
				approved.approvedAt(), approved.tavilyCredential(), approved.geminiCredential(),
				baseline, null, chainedPredecessor);
		EvaluationRunner.RunResult chainedRun = new EvaluationRunner(new StaticTime()).run(chained,
				new SafeStopGateway(conservativeRetry),
				EvaluationRunner.EvidenceReviewBundle.none());
		JsonNode chainedCost = JsonMapper.builder().build().readTree(
				Files.readString(EvaluationReport.write(chained, chainedRun, null).json())).path("cost");
		assertThat(chainedCost.path("primaryAttemptUsd").stringValue()).isEqualTo("3.5");
		assertThat(chainedCost.path("retryAttemptUsd").stringValue()).isEqualTo("0.75");
		assertThat(chainedCost.path("candidateAllAttempts").path("chargedUsd").stringValue())
				.isEqualTo("4.25");
		assertThat(chainedCost.path("candidateAllAttempts").path("kind").stringValue())
				.isEqualTo("CONSERVATIVE_UPPER_BOUND");
		assertThat(chainedCost.path("candidateAllAttempts")
				.path("knownActualLowerBoundUsd").stringValue()).isEqualTo("2.75");
	}

	@Test
	void reportLeavesSemanticMetricsPendingEvenWhenMechanicalQualityIsUsable()
			throws Exception {
		Path reportDirectory = Files.createDirectory(this.temporary.resolve("metric-report"));
		EvaluationExecutionGate.ApprovedRun approved = RunnerTestFixtures.approved(reportDirectory, 1);
		EvaluationContract.Candidate candidate = new EvaluationContract.Candidate(
				EvaluationContract.Arm.C, EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(
						new EvaluationContract.CandidateFact("menu-1", EvaluationContract.Field.MENU,
								"Menu A", List.of(new EvaluationContract.EvidenceLocator("s-1", "Menu A"))),
						new EvaluationContract.CandidateFact("price-1", EvaluationContract.Field.PRICE,
								"5,000원", List.of(new EvaluationContract.EvidenceLocator("s-1", "5,000원")))),
				1);
		Map<EvaluationContract.Field, Boolean> coverage = new EnumMap<>(EvaluationContract.Field.class);
		for (EvaluationContract.Field field : EvaluationContract.Field.values()) coverage.put(field,
				field == EvaluationContract.Field.MENU || field == EvaluationContract.Field.PRICE);
		Search10QualityContract.QualityDecision quality = new Search10QualityContract.QualityDecision(
				Search10EvaluationContract.CandidateExtractionOutcome.USABLE, coverage,
				true, true, true, false, List.of());
		Map<EvaluationRunner.Stage, EvaluationRunner.StageRecord> stages =
				new EnumMap<>(EvaluationRunner.Stage.class);
		for (EvaluationRunner.Stage stage : EvaluationRunner.Stage.values())
			stages.put(stage, new EvaluationRunner.StageRecord(stage, "success", null, 0, 0));
		Map<Search10EvaluationContract.ExclusionReason, Long> exclusions =
				new EnumMap<>(Search10EvaluationContract.ExclusionReason.class);
		for (Search10EvaluationContract.ExclusionReason reason
				: Search10EvaluationContract.ExclusionReason.values()) exclusions.put(reason, 0L);
		EvaluationRunner.CaseRun caseRun = new EvaluationRunner.CaseRun("case-1",
				Search10EvaluationContract.CaseTerminal.USABLE, "usable", 0, 0, 0,
				exclusions, exclusions, true, Map.of(), null,
				new EvaluationContract.MechanicalValidation(candidate, List.of()), quality, null,
				EvaluationRunner.ReviewMaterial.READY, stages, 10,
				new EvaluationRunner.CostSnapshot(EvaluationRunner.CostKind.ACTUAL,
						BigDecimal.ZERO, BigDecimal.ZERO));
		EvaluationRunner.RunResult run = new EvaluationRunner.RunResult(
				EvaluationRunner.RunStatus.COMPLETE, null, null, null, null, 0,
				RunnerTestFixtures.NOW, RunnerTestFixtures.NOW.plusMillis(10), 10, 0,
				new EvaluationRunner.CostSnapshot(EvaluationRunner.CostKind.ACTUAL,
						BigDecimal.ZERO, BigDecimal.ZERO), List.of(), List.of(caseRun));

		JsonNode metrics = JsonMapper.builder().build().readTree(
				Files.readString(EvaluationReport.write(approved, run, null).json()))
				.path("aggregate").path("lossAndAccuracy");

		assertThat(metrics.path("fieldCorrectness").path("MENU").path("numerator").longValue())
				.isZero();
		assertThat(metrics.path("fieldCorrectness").path("MENU").path("denominator").longValue())
				.isZero();
		assertThat(metrics.path("fieldCorrectness").path("PRICE").path("numerator").longValue())
				.isZero();
		assertThat(metrics.path("menu").path("representativeSummary").path("status").stringValue())
				.isEqualTo("PENDING");
		assertThat(metrics.path("menu").path("exactMenuName").path("status").stringValue())
				.isEqualTo("PENDING");
		assertThat(metrics.path("menu").path("exactPrice").path("status").stringValue())
				.isEqualTo("PENDING");
		assertThat(metrics.path("semanticPrecision").path("percent").isNull()).isTrue();
		assertThat(metrics.path("semanticCoverage").path("sampleCount").longValue()).isZero();
	}

	@Test
	void reportPairsEachPseudonymousSourceWithItsUsabilityCoverageAndAttempts()
			throws Exception {
		Path reportDirectory = Files.createDirectory(this.temporary.resolve("source-report"));
		EvaluationExecutionGate.ApprovedRun approved = RunnerTestFixtures.approved(reportDirectory, 1);
		EvaluationContract.SourceDocument firstDocument = new EvaluationContract.SourceDocument(
				"upstream-source-a", URI.create("https://example.com/a"), "First",
				"Example Cafe Central 메뉴 5,000원", null, 0);
		Search10EvaluationContract.SearchSource firstSource =
				new Search10EvaluationContract.SearchSource(firstDocument,
						Search10EvaluationContract.PageKind.DETAIL,
						Search10EvaluationContract.SourceTier.OFFICIAL_STORE,
						Search10EvaluationContract.SourceCoverage.FULL,
						Search10EvaluationContract.ExplicitIdentity.none());
		Search10ExtractContract.EvidenceLayer firstLayer =
				new Search10ExtractContract.EvidenceLayer(
						Search10ExtractContract.EvidenceLayerKind.EXTRACT, "First",
						"Example Cafe Central 메뉴 5,000원", null,
						Search10EvaluationContract.SourceCoverage.FULL);
		Search10ExtractContract.SourceAcquisition first =
				new Search10ExtractContract.SourceAcquisition(firstSource,
						Search10EvaluationContract.SourceAcquisitionOutcome.EXTRACT_USABLE,
						Search10EvaluationContract.SourceCoverage.FULL,
						"basic_extract_usable",
						List.of(new Search10ExtractContract.Attempt(
								Search10ExtractContract.ExtractDepth.BASIC,
								Search10ExtractContract.AttemptOutcome.SUCCESS, null,
								Duration.ZERO)),
						new Search10ExtractContract.LayeredEvidence("upstream-source-a",
								URI.create("https://example.com/a"), List.of(firstLayer), false));

		EvaluationContract.SourceDocument secondDocument = new EvaluationContract.SourceDocument(
				"upstream-source-b", URI.create("https://example.com/b"), "Second",
				"Example Cafe Central", null, 1);
		Search10EvaluationContract.SearchSource secondSource =
				new Search10EvaluationContract.SearchSource(secondDocument,
						Search10EvaluationContract.PageKind.DETAIL,
						Search10EvaluationContract.SourceTier.OTHER,
						Search10EvaluationContract.SourceCoverage.UNKNOWN,
						Search10EvaluationContract.ExplicitIdentity.none());
		Search10ExtractContract.SourceAcquisition second =
				new Search10ExtractContract.SourceAcquisition(secondSource,
						Search10EvaluationContract.SourceAcquisitionOutcome.FETCH_FAILED,
						Search10EvaluationContract.SourceCoverage.BLOCKED,
						"basic_private_content",
						List.of(new Search10ExtractContract.Attempt(
								Search10ExtractContract.ExtractDepth.BASIC,
								Search10ExtractContract.AttemptOutcome.FAILURE,
								Search10ExtractContract.FailureKind.PRIVATE_CONTENT,
								Duration.ZERO)), null);
		EvaluationContract.SourceDocument thirdDocument = new EvaluationContract.SourceDocument(
				"upstream-source-c", URI.create("https://example.com/c"), "Third",
				"Example Cafe West 메뉴 6,000원", null, 2);
		Search10EvaluationContract.SearchSource thirdSource =
				new Search10EvaluationContract.SearchSource(thirdDocument,
						Search10EvaluationContract.PageKind.DETAIL,
						Search10EvaluationContract.SourceTier.BRAND,
						Search10EvaluationContract.SourceCoverage.FULL,
						new Search10EvaluationContract.ExplicitIdentity(
								"Example Cafe West", "West", null));
		Search10ExtractContract.EvidenceLayer thirdLayer =
				new Search10ExtractContract.EvidenceLayer(
						Search10ExtractContract.EvidenceLayerKind.EXTRACT, "Third",
						"Example Cafe West 메뉴 6,000원", null,
						Search10EvaluationContract.SourceCoverage.FULL);
		Search10ExtractContract.SourceAcquisition third =
				new Search10ExtractContract.SourceAcquisition(thirdSource,
						Search10EvaluationContract.SourceAcquisitionOutcome.EXTRACT_USABLE,
						Search10EvaluationContract.SourceCoverage.FULL,
						"basic_extract_usable",
						List.of(new Search10ExtractContract.Attempt(
								Search10ExtractContract.ExtractDepth.BASIC,
								Search10ExtractContract.AttemptOutcome.SUCCESS, null,
								Duration.ZERO)),
						new Search10ExtractContract.LayeredEvidence("upstream-source-c",
								thirdDocument.url(), List.of(thirdLayer), false));
		Search10ExtractContract.AcquisitionBatch acquisitions =
				new Search10ExtractContract.AcquisitionBatch(List.of(first, second, third), 1, 0);

		Map<EvaluationRunner.Stage, EvaluationRunner.StageRecord> stages =
				new EnumMap<>(EvaluationRunner.Stage.class);
		for (EvaluationRunner.Stage stage : EvaluationRunner.Stage.values())
			stages.put(stage, new EvaluationRunner.StageRecord(stage, "not_run", null, 0, 0));
		Map<Search10EvaluationContract.ExclusionReason, Long> exclusions =
				new EnumMap<>(Search10EvaluationContract.ExclusionReason.class);
		for (Search10EvaluationContract.ExclusionReason reason
				: Search10EvaluationContract.ExclusionReason.values()) exclusions.put(reason, 0L);
		EvaluationRunner.CaseRun caseRun = new EvaluationRunner.CaseRun("case-1",
				Search10EvaluationContract.CaseTerminal.FETCH_FAILED, "fetch_failed", 0, 3, 0,
				exclusions, exclusions, true, Map.of("upstream-source-a",
					Search10EvaluationContract.BranchRelation.SAME_BRANCH, "upstream-source-b",
					Search10EvaluationContract.BranchRelation.SAME_BRANCH, "upstream-source-c",
					Search10EvaluationContract.BranchRelation.OTHER_BRANCH_REFERENCE),
				acquisitions, null, null, null,
				EvaluationRunner.ReviewMaterial.UPSTREAM_TERMINAL, stages, 10,
				new EvaluationRunner.CostSnapshot(EvaluationRunner.CostKind.ACTUAL,
						BigDecimal.ZERO, BigDecimal.ZERO));
		EvaluationRunner.RunResult run = new EvaluationRunner.RunResult(
				EvaluationRunner.RunStatus.COMPLETE, null, null, null, null, 0,
				RunnerTestFixtures.NOW, RunnerTestFixtures.NOW.plusMillis(10), 10, 0,
				new EvaluationRunner.CostSnapshot(EvaluationRunner.CostKind.ACTUAL,
						BigDecimal.ZERO, BigDecimal.ZERO), List.of(), List.of(caseRun));

		String raw = Files.readString(EvaluationReport.write(approved, run, null).json());
		JsonNode sources = JsonMapper.builder().build().readTree(raw)
				.path("cases").get(0).path("sourceAcquisition").path("sources");
		JsonNode collection = JsonMapper.builder().build().readTree(raw)
				.path("aggregate").path("lossAndAccuracy").path("collection");

		assertThat(sources).hasSize(3);
		assertThat(collection.path("numerator").longValue()).isEqualTo(1);
		assertThat(collection.path("denominator").longValue()).isEqualTo(2);
		assertThat(sources.get(0).path("reportSourceId").stringValue()).isEqualTo("source-1");
		assertThat(sources.get(0).path("outcome").stringValue()).isEqualTo("EXTRACT_USABLE");
		assertThat(sources.get(0).path("usable").booleanValue()).isTrue();
		assertThat(sources.get(0).path("coverage").stringValue()).isEqualTo("FULL");
		assertThat(sources.get(0).path("attempts").get(0).path("depth").stringValue())
				.isEqualTo("BASIC");
		assertThat(sources.get(1).path("outcome").stringValue()).isEqualTo("FETCH_FAILED");
		assertThat(sources.get(1).path("usable").booleanValue()).isFalse();
		assertThat(sources.get(1).path("coverage").stringValue()).isEqualTo("BLOCKED");
		assertThat(sources.get(2).path("branchRelation").stringValue())
				.isEqualTo("OTHER_BRANCH_REFERENCE");
		assertThat(sources.get(2).path("contentUsable").booleanValue()).isTrue();
		assertThat(sources.get(2).path("referenceOnly").booleanValue()).isTrue();
		assertThat(sources.get(2).path("usable").booleanValue()).isFalse();
		assertThat(sources.get(2).path("coverage").stringValue())
				.isEqualTo("NOT_APPLICABLE");
		assertThat(raw).doesNotContain("upstream-source-a", "upstream-source-b",
				"upstream-source-c", "https://example.com/a", "https://example.com/b",
				"https://example.com/c");
	}

	private static final class SafeStopGateway implements EvaluationRunner.Gateway {
		private final EvaluationRunProtocol.Authority authority;
		private final Optional<BigDecimal> actualCost;
		private SafeStopGateway(EvaluationRunProtocol.Authority authority) {
			this(authority, Optional.of(new BigDecimal("0.25")));
		}
		private SafeStopGateway(EvaluationRunProtocol.Authority authority,
				Optional<BigDecimal> actualCost) {
			this.authority = authority;
			this.actualCost = actualCost;
		}
		@Override public Search10EvaluationContract.SearchAcquisition search(
				Search10EvaluationContract.TargetProfile target,
				EvaluationRunner.DispatchControl control) {
			return control.dispatch(EvaluationRunner.Stage.SEARCH,
					EvaluationRunProtocol.Operation.SEARCH,
					this.authority.operations().get(EvaluationRunProtocol.Operation.SEARCH), timeout -> {
						EvaluationContract.SourceDocument source = new EvaluationContract.SourceDocument(
								"s-1", URI.create("https://example.com/other"), "Other",
								"Other Cafe 99 Other-ro 메뉴", null, 0);
						return EvaluationRunner.DispatchReply.success(
								new Search10EvaluationContract.SearchAcquisition(
										Search10EvaluationContract.SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
								List.of(new Search10EvaluationContract.SearchSource(source,
										Search10EvaluationContract.PageKind.DETAIL,
										Search10EvaluationContract.SourceTier.OTHER,
										Search10EvaluationContract.SourceCoverage.PARTIAL,
										Search10EvaluationContract.ExplicitIdentity.none())), null, 64),
								this.actualCost);
					});
		}
		@Override public Search10ExtractContract.BasicBatch basicExtract(List<URI> urls,
				EvaluationRunner.DispatchControl control) { throw new AssertionError(); }
		@Override public Search10ExtractContract.AdvancedReply advancedExtract(URI url,
				EvaluationRunner.DispatchControl control) { throw new AssertionError(); }
		@Override public EvaluationCandidateAdapter.ModelResponse flash(
				EvaluationCandidateAdapter.Invocation invocation,
				EvaluationRunner.DispatchControl control) { throw new AssertionError(); }
	}

	private static EvaluationRunProtocol.Authority authorityWithBudget(
			EvaluationRunProtocol.Authority value, BigDecimal budget) {
		return new EvaluationRunProtocol.Authority(value.phase(), value.attemptKind(),
				value.reviewedImplementationRef(), value.runnerSourceDigest(), value.artifactDigest(),
				value.corpusDigest(), value.caseCount(), value.operations(),
				value.tavilyCredentialRef(), value.geminiCredentialRef(), value.terms(), value.pricing(),
				budget, budget, value.callCap(), value.operationalTimeout(),
				value.predecessorExecutionId(), value.priorSpendUsd(),
				value.priorSpendUpperBoundUsd(), value.researchBaseline(), value.evidenceReview(),
				value.pilotReportDigest(), value.pilotApprovalReference(),
				value.pilotReviewCleanupDigest());
	}

	private static EvaluationExecutionGate.ApprovedRun withAuthority(
			EvaluationExecutionGate.ApprovedRun value, EvaluationRunProtocol.Authority authority,
			EvaluationRunProtocol.ResearchBaseline baseline) {
		return new EvaluationExecutionGate.ApprovedRun(
				new EvaluationRunProtocol.ParsedRecord(value.record().path(),
						value.record().relativePath(), value.record().executionId(),
						value.record().specRef(), authority),
				value.corpus(), value.reportDirectory(), value.reviewDirectory(),
				value.artifactDigest(), value.implementationRef(), value.sourceDigest(),
				value.approvedAt(), value.tavilyCredential(), value.geminiCredential(), baseline,
				value.pilot());
	}

	private static final class StaticTime implements EvaluationRunner.RuntimeTime {
		@Override public Instant now() { return RunnerTestFixtures.NOW; }
		@Override public long nanoTime() { return 0; }
		@Override public void await(Duration duration) { }
	}
}
