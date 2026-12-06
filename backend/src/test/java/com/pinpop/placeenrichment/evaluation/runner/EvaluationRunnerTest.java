package com.pinpop.placeenrichment.evaluation.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter;
import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateProfile;
import com.pinpop.placeenrichment.evaluation.core.EvaluationContract;
import com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract;
import com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EvaluationRunnerTest {

	@TempDir java.nio.file.Path temporary;

	@Test
	void happyPathRunsOnlySearchBasicExtractAndFlashInOrder() {
		FakeTime time = new FakeTime();
		EvaluationExecutionGate.ApprovedRun approved = RunnerTestFixtures.approved(temporary, 1);
		FakeGateway gateway = new FakeGateway(approved.record().authority(), true);

		EvaluationRunner.RunResult result = new EvaluationRunner(time).run(approved, gateway,
				EvaluationRunner.EvidenceReviewBundle.none());

		assertThat(result.status()).isEqualTo(EvaluationRunner.RunStatus.COMPLETE);
		assertThat(result.calls()).extracting(EvaluationRunner.CallRecord::operation)
				.containsExactly(EvaluationRunProtocol.Operation.SEARCH,
						EvaluationRunProtocol.Operation.BASIC_EXTRACT,
						EvaluationRunProtocol.Operation.FLASH);
		assertThat(result.calls()).noneMatch(call ->
				call.operation() == EvaluationRunProtocol.Operation.ADVANCED_EXTRACT);
		assertThat(result.cases()).singleElement().satisfies(value -> {
			assertThat(value.terminal()).isEqualTo(
					Search10EvaluationContract.CaseTerminal.USABLE);
			assertThat(value.selectedSourceCount()).isEqualTo(1);
			assertThat(value.validation().candidate().facts()).hasSize(1);
			assertThat(value.reviewMaterial()).isEqualTo(EvaluationRunner.ReviewMaterial.DISABLED);
		});
	}

	@ParameterizedTest
	@ValueSource(strings = {"SINGLE_STORE", "MULTI_STORE"})
	void zeroSelectionRecoveryReachesExtractFlashQualityAndPrivateReview(String pageKind) throws Exception {
		var report = Files.createDirectory(this.temporary.resolve("recovery-report"));
		var review = Files.createDirectory(this.temporary.resolve("recovery-review"));
		var policy = new EvaluationRunProtocol.ReviewPolicy(true, 1, 65_536, Duration.ofHours(1));
		var approved = RunnerTestFixtures.approvedWithReview(report, review, 1, policy);
		var bundle = EvaluationEvidenceReviewBundle.create(approved, Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		String alias = "예시카페";
		boolean multi = pageKind.equals("MULTI_STORE");
		String sourceName = multi ? "Example Cafe Central" : alias;
		String rawSearch = multi ? thisTargetName() + " 메뉴 소개; 다른 가게의 후기"
				: alias + " 성수 메뉴 후기";
		var gateway = new FakeGateway(approved.record().authority(), true) {
			@Override public Search10EvaluationContract.SearchAcquisition search(
					Search10EvaluationContract.TargetProfile target, EvaluationRunner.DispatchControl control) {
				var selected = new Search10EvaluationContract.SearchSource(
						new EvaluationContract.SourceDocument("s-1", this.url, sourceName, rawSearch, null, 0),
						Search10EvaluationContract.PageKind.LIST, Search10EvaluationContract.SourceTier.OTHER,
						Search10EvaluationContract.SourceCoverage.FULL, Search10EvaluationContract.ExplicitIdentity.none());
				var bridge = new Search10EvaluationContract.SearchSource(
						new EvaluationContract.SourceDocument("bridge", URI.create("https://example.com/bridge"),
								"가게 모음", "Example Cafe Central (예시카페)", null, 1),
						Search10EvaluationContract.PageKind.LIST, Search10EvaluationContract.SourceTier.OTHER,
						Search10EvaluationContract.SourceCoverage.FULL, Search10EvaluationContract.ExplicitIdentity.none());
				return dispatch(control, EvaluationRunner.Stage.SEARCH, EvaluationRunProtocol.Operation.SEARCH,
						() -> new Search10EvaluationContract.SearchAcquisition(
								Search10EvaluationContract.SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
								List.of(selected, bridge), null, 100));
			}
			@Override public EvaluationCandidateAdapter.ModelResponse selectSources(
					EvaluationCandidateAdapter.Invocation invocation, EvaluationRunner.DispatchControl control) {
				assertThat(invocation.inputText()).contains("s-1", "bridge", rawSearch);
				String body = "{\"evaluations\":[{\"sourceId\":\"s-1\",\"identityStatus\":\"MATCHED\","
						+ "\"pageKind\":\"" + pageKind + "\",\"usableForExtract\":true,"
						+ "\"sourceName\":\"" + sourceName + "\",\"branchName\":null,"
						+ "\"evidence\":[{\"sourceId\":\"bridge\",\"quote\":\"Example Cafe Central (예시카페)\"}],"
						+ "\"reason\":\"원문 별칭 근거\"},{\"sourceId\":\"bridge\",\"identityStatus\":\"UNCERTAIN\","
						+ "\"pageKind\":\"MULTI_STORE\",\"usableForExtract\":false,\"sourceName\":null,"
						+ "\"branchName\":null,\"evidence\":[],\"reason\":\"별칭 보조 근거만 사용\"}],"
						+ "\"selectedSourceIds\":[\"s-1\"],\"selectionReason\":\"최대 3개지만 한 개만 필요\"}";
				return dispatch(control, EvaluationRunner.Stage.SELECTION_RECOVERY, EvaluationRunProtocol.Operation.FLASH,
						() -> new EvaluationCandidateAdapter.ModelResponse(EvaluationContract.FinishReason.STOP, body));
			}
			@Override public Search10ExtractContract.BasicBatch basicExtract(List<URI> urls,
					EvaluationRunner.DispatchControl control) {
				assertThat(urls).containsExactly(this.url);
				return dispatch(control, EvaluationRunner.Stage.BASIC_EXTRACT, EvaluationRunProtocol.Operation.BASIC_EXTRACT,
						() -> new Search10ExtractContract.BasicBatch(List.of(new Search10ExtractContract.ProviderResult(
								this.url, this.url, null, null, sourceName,
								this.content.replace("Example Cafe Central", sourceName),
								Search10EvaluationContract.SourceCoverage.FULL)), List.of()));
			}
			@Override public EvaluationCandidateAdapter.ModelResponse flash(EvaluationCandidateAdapter.Invocation invocation,
					EvaluationRunner.DispatchControl control) {
				assertThat(invocation.inputText()).contains("[SOURCE_KIND " + pageKind + "]", "[SELECTION_ALIAS " + sourceName + "]");
				return super.flash(invocation, control);
			}
		};
		var run = new EvaluationRunner(new FakeTime()).run(approved, gateway, bundle);
		assertThat(run.providerCalls()).isEqualTo(4);
		assertThat(run.calls()).extracting(EvaluationRunner.CallRecord::stage).containsExactly(
				EvaluationRunner.Stage.SEARCH, EvaluationRunner.Stage.SELECTION_RECOVERY,
				EvaluationRunner.Stage.BASIC_EXTRACT, EvaluationRunner.Stage.FLASH);
		assertThat(run.cases().getFirst().terminal()).isEqualTo(Search10EvaluationContract.CaseTerminal.USABLE);
		assertThat(run.cases().getFirst().acquisitions().sources().getFirst().source().pageKind())
				.isEqualTo(Search10EvaluationContract.PageKind.LIST);
		assertThat(run.cost().chargedUsd()).isEqualByComparingTo("0.4");
		String sample = Files.readString(review.resolve("case-case-1.json"));
		assertThat(sample).contains("originalExclusions", "selectionRecovery", "bridge",
				"Example Cafe Central (예시카페)", pageKind, rawSearch);
		var written = EvaluationReport.write(approved, run, bundle.finish());
		assertThat(Files.readString(written.json())).contains("SELECTION_RECOVERY", "selectionRecovered", pageKind)
				.doesNotContain(alias, "https://example.com", rawSearch);
		EvaluationEvidenceReviewBundle.cleanup(review, this.temporary.resolve("recovery-cleanup.json"), false,
				Clock.fixed(RunnerTestFixtures.NOW.plus(Duration.ofHours(2)), ZoneOffset.UTC), "pilot-1", policy);
	}

	private static String thisTargetName() { return "Example Cafe Central"; }

	@ParameterizedTest
	@ValueSource(strings = {"not JSON", "{\"evaluations\":[],\"selectedSourceIds\":[\"unknown\"],\"selectionReason\":\"bad\"}"})
	void invalidRecoveryStopsWithNoExtractOrSecondModelCall(String invalid) {
		var approved = RunnerTestFixtures.approved(temporary, 1);
		var gateway = new FakeGateway(approved.record().authority(), false) {
			@Override public EvaluationCandidateAdapter.ModelResponse selectSources(
					EvaluationCandidateAdapter.Invocation invocation, EvaluationRunner.DispatchControl control) {
				return dispatch(control, EvaluationRunner.Stage.SELECTION_RECOVERY, EvaluationRunProtocol.Operation.FLASH,
						() -> new EvaluationCandidateAdapter.ModelResponse(EvaluationContract.FinishReason.STOP, invalid));
			}
		};
		var run = new EvaluationRunner(new FakeTime()).run(approved, gateway, EvaluationRunner.EvidenceReviewBundle.none());
		assertThat(run.providerCalls()).isEqualTo(2);
		assertThat(run.cases().getFirst().terminal()).isEqualTo(Search10EvaluationContract.CaseTerminal.SAFE_STOP);
		assertThat(run.cases().getFirst().terminalReason()).isEqualTo("selection_schema_rejected");
		assertThat(run.cases().getFirst().acquisitions()).isNull();
	}

	@Test
	void selectionRecoveryCannotHideOrBypassBudgetStop() {
		var base = RunnerTestFixtures.approved(temporary, 1);
		var authority = authorityWithLimits(base.record().authority(), new BigDecimal("1.00"), 10, Duration.ofMinutes(1));
		var approved = withAuthority(base, authority);
		var run = new EvaluationRunner(new FakeTime()).run(approved, new FakeGateway(authority, false),
				EvaluationRunner.EvidenceReviewBundle.none());
		assertThat(run.status()).isEqualTo(EvaluationRunner.RunStatus.STOPPED);
		assertThat(run.stopStage()).isEqualTo(EvaluationRunner.Stage.SELECTION_RECOVERY);
		assertThat(run.providerCalls()).isEqualTo(1);
		assertThat(run.cases().getFirst().terminal()).isEqualTo(Search10EvaluationContract.CaseTerminal.DISPATCH_BLOCKED);
		assertThat(run.cases().getFirst().acquisitions()).isNull();
	}

	@Test
	void actualConflictAndOperatorEvidenceReachQualityAndSanitizedReport() throws Exception {
		var reportDirectory = Files.createDirectory(this.temporary.resolve("conflict-report"));
		var reviewDirectory = Files.createDirectory(this.temporary.resolve("conflict-review"));
		var reviewPolicy = new EvaluationRunProtocol.ReviewPolicy(true, 1, 65_536,
				Duration.ofHours(1));
		EvaluationExecutionGate.ApprovedRun approved = RunnerTestFixtures.approvedWithReview(
				reportDirectory, reviewDirectory, 1, reviewPolicy);
		URI otherUrl = URI.create("https://blog.naver.com/review/store");
		FakeGateway gateway = new FakeGateway(approved.record().authority(), true) {
			@Override public Search10EvaluationContract.SearchAcquisition search(
					Search10EvaluationContract.TargetProfile target,
					EvaluationRunner.DispatchControl control) {
				return dispatch(control, EvaluationRunner.Stage.SEARCH,
						EvaluationRunProtocol.Operation.SEARCH, () ->
								new Search10EvaluationContract.SearchAcquisition(
										Search10EvaluationContract.SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
										List.of(new Search10EvaluationContract.SearchSource(
												new EvaluationContract.SourceDocument("store", this.url,
														"Example Cafe Central", "Example Cafe Central menu A 5,000원",
														"2026-09-24", 0),
												Search10EvaluationContract.PageKind.DETAIL,
												Search10EvaluationContract.SourceTier.OTHER,
												Search10EvaluationContract.SourceCoverage.FULL,
												Search10EvaluationContract.ExplicitIdentity.none()),
											new Search10EvaluationContract.SearchSource(
												new EvaluationContract.SourceDocument("blog", otherUrl,
														"Example Cafe Central review",
														"Example Cafe Central parking and menu A 7,000원",
														"2026-09-20", 1),
												Search10EvaluationContract.PageKind.DETAIL,
												Search10EvaluationContract.SourceTier.EDITORIAL,
												Search10EvaluationContract.SourceCoverage.FULL,
												Search10EvaluationContract.ExplicitIdentity.none())), null, 100));
			}
			@Override public Search10ExtractContract.BasicBatch basicExtract(List<URI> urls,
					EvaluationRunner.DispatchControl control) {
				assertThat(urls).containsExactlyInAnyOrder(this.url, otherUrl);
				return dispatch(control, EvaluationRunner.Stage.BASIC_EXTRACT,
						EvaluationRunProtocol.Operation.BASIC_EXTRACT, () ->
								new Search10ExtractContract.BasicBatch(List.of(
										new Search10ExtractContract.ProviderResult(this.url, this.url,
												this.url, null, "Example Cafe Central",
												"Example Cafe Central menu A 6,000원. "
														+ "상호: Example Cafe Central 사업자등록번호: 123-45-67890",
												Search10EvaluationContract.SourceCoverage.FULL),
										new Search10ExtractContract.ProviderResult(otherUrl, otherUrl,
												otherUrl, null, "Example Cafe Central review",
												"Example Cafe Central parking and menu A 7,000원",
												Search10EvaluationContract.SourceCoverage.FULL)), List.of()));
			}
			@Override public EvaluationCandidateAdapter.ModelResponse flash(
					EvaluationCandidateAdapter.Invocation invocation,
					EvaluationRunner.DispatchControl control) {
				return dispatch(control, EvaluationRunner.Stage.FLASH,
						EvaluationRunProtocol.Operation.FLASH, () ->
								new EvaluationCandidateAdapter.ModelResponse(
										EvaluationContract.FinishReason.STOP,
										"{\"facts\":[{\"field\":\"PRICE\",\"value\":\"7,000원\","
										+ "\"evidence\":[{\"sourceId\":\"blog\",\"quote\":\"7,000원\"}]}],"
										+ "\"conflicts\":[{\"field\":\"PRICE\",\"subject\":\"menu A\","
										+ "\"alternatives\":[{\"value\":\"6,000원\",\"sourceId\":\"store\","
										+ "\"quote\":\"6,000원\"},{\"value\":\"7,000원\",\"sourceId\":\"blog\","
										+ "\"quote\":\"7,000원\"}]}],"
										+ "\"officialSources\":[{\"sourceId\":\"store\","
										+ "\"operatorQuote\":\"상호: Example Cafe Central\","
										+ "\"businessRegistrationQuote\":\"사업자등록번호: 123-45-67890\"}]}"));
			}
		};
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved,
				Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		EvaluationRunner.RunResult run = new EvaluationRunner(new FakeTime()).run(approved,
				gateway, bundle);
		EvaluationRunner.CaseRun result = run.cases().getFirst();
		assertThat(result.assessment().actualConflictCount()).isEqualTo(1);
		assertThat(result.assessment().officialPriorityCount()).isEqualTo(1);
		assertThat(result.terminal()).isEqualTo(Search10EvaluationContract.CaseTerminal.USABLE);
		String sample = Files.readString(reviewDirectory.resolve("case-case-1.json"));
		assertThat(sample).contains("official_priority", "6,000원", "7,000원",
				"사업자등록번호: 123-45-67890", "\"prioritySourceId\":\"store\"",
				"\"selectedValue\":\"menu A 6,000원\"", "\"selectedEvidence\":", "\"searchMetadata\":");
		assertThat(result.validation().candidate().facts()).extracting(EvaluationContract.CandidateFact::value)
				.containsExactly("menu A 6,000원");
		JsonNode report = JsonMapper.builder().build().readTree(Files.readString(
				EvaluationReport.write(approved, run, bundle.finish()).json()));
		assertThat(report.path("cases").get(0).path("candidatePolicy")
				.path("officialPriorityConflicts").longValue()).isEqualTo(1);
		assertThat(report.path("cases").get(0).path("candidatePolicy")
				.path("unresolvedConflicts").longValue()).isZero();
		assertThat(report.path("cases").get(0).path("candidatePolicy")
				.path("invalidEvidenceConflicts").longValue()).isZero();
		assertThat(report.path("aggregate").path("candidatePolicy")
				.path("actualConflicts").longValue()).isEqualTo(1);
		assertThat(report.path("aggregate").path("candidatePolicy")
				.path("unresolvedConflicts").longValue()).isZero();
		assertThat(report.path("aggregate").path("candidatePolicy")
				.path("invalidEvidenceConflicts").longValue()).isZero();
		assertThat(report.toString()).doesNotContain("123-45-67890", "https://example.com/store");
		EvaluationEvidenceReviewBundle.cleanup(reviewDirectory,
				this.temporary.resolve("conflict-cleanup.json"), false,
				Clock.fixed(RunnerTestFixtures.NOW.plus(Duration.ofHours(2)), ZoneOffset.UTC),
				"pilot-1", reviewPolicy);
	}

	@Test
	void runnerKeepsBranchesFirstFoundInExtractForReportAndCrossBranchValidation() throws Exception {
		var report = Files.createDirectory(this.temporary.resolve("branch-report"));
		var review = Files.createDirectory(this.temporary.resolve("branch-review"));
		var policy = new EvaluationRunProtocol.ReviewPolicy(true, 1, 65_536,
				Duration.ofHours(1));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approvedWithReview(
				report, review, 1, policy);
		EvaluationRunProtocol.CaseInput input = new EvaluationRunProtocol.CaseInput(
				"case-1", "123456", new EvaluationContract.Target("Example Cafe",
						"1 Example-ro", null, "Cafe", RunnerTestFixtures.NOW), null);
		EvaluationRunProtocol.Corpus corpus = new EvaluationRunProtocol.Corpus(
				base.corpus().path(), base.corpus().phase(), List.of(input),
				base.corpus().digest());
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				base.record(), corpus, base.reportDirectory(), base.reviewDirectory(),
				base.artifactDigest(), base.implementationRef(), base.sourceDigest(),
				base.approvedAt(), base.tavilyCredential(), base.geminiCredential(),
				base.researchBaseline(), base.pilot());
		URI westUrl = URI.create("https://example.com/west");
		FakeGateway gateway = new FakeGateway(approved.record().authority(), true) {
			@Override public Search10EvaluationContract.SearchAcquisition search(
					Search10EvaluationContract.TargetProfile target,
					EvaluationRunner.DispatchControl control) {
				return dispatch(control, EvaluationRunner.Stage.SEARCH,
						EvaluationRunProtocol.Operation.SEARCH, () ->
								new Search10EvaluationContract.SearchAcquisition(
										Search10EvaluationContract.SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
										List.of(new Search10EvaluationContract.SearchSource(
												new EvaluationContract.SourceDocument("central", this.url,
														"Example Cafe Home", "Example Cafe hours 09:00-18:00.",
														"2026-09-24", 0),
												Search10EvaluationContract.PageKind.DETAIL,
												Search10EvaluationContract.SourceTier.BRAND,
												Search10EvaluationContract.SourceCoverage.UNKNOWN,
												Search10EvaluationContract.ExplicitIdentity.none()),
											new Search10EvaluationContract.SearchSource(
												new EvaluationContract.SourceDocument("west", westUrl,
														"Example Cafe Official", "Example Cafe menu is available.",
														"2026-09-24", 1),
												Search10EvaluationContract.PageKind.DETAIL,
												Search10EvaluationContract.SourceTier.BRAND,
												Search10EvaluationContract.SourceCoverage.UNKNOWN,
												Search10EvaluationContract.ExplicitIdentity.none())), null, 100));
			}
			@Override public Search10ExtractContract.BasicBatch basicExtract(List<URI> urls,
					EvaluationRunner.DispatchControl control) {
				assertThat(urls).containsExactly(this.url, westUrl);
				return dispatch(control, EvaluationRunner.Stage.BASIC_EXTRACT,
						EvaluationRunProtocol.Operation.BASIC_EXTRACT, () ->
								new Search10ExtractContract.BasicBatch(List.of(
										new Search10ExtractContract.ProviderResult(this.url, this.url,
												this.url, null, "Example Cafe Central",
												"Example Cafe Central hours 09:00-18:00.",
												Search10EvaluationContract.SourceCoverage.FULL),
										new Search10ExtractContract.ProviderResult(westUrl, westUrl,
												westUrl, null, "Example Cafe West",
												"Example Cafe West hours 10:00-20:00.",
												Search10EvaluationContract.SourceCoverage.FULL)), List.of()));
			}
			@Override public EvaluationCandidateAdapter.ModelResponse flash(
					EvaluationCandidateAdapter.Invocation invocation,
					EvaluationRunner.DispatchControl control) {
				assertThat(invocation.inputText()).contains(
						"Example Cafe Central", "Example Cafe West",
						"SOURCE_RELATION TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN");
				return dispatch(control, EvaluationRunner.Stage.FLASH,
						EvaluationRunProtocol.Operation.FLASH, () ->
								new EvaluationCandidateAdapter.ModelResponse(
										EvaluationContract.FinishReason.STOP,
										"{\"facts\":[{\"field\":\"BUSINESS_HOURS\",\"value\":\"09:00-20:00\","
										+ "\"evidence\":[{\"sourceId\":\"central\",\"quote\":\"09:00-18:00\"},"
										+ "{\"sourceId\":\"west\",\"quote\":\"10:00-20:00\"}]}]}"));
			}
		};
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved,
				Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		EvaluationRunner.RunResult result = new EvaluationRunner(new FakeTime()).run(approved,
				gateway, bundle);
		EvaluationRunner.CaseRun caseRun = result.cases().getFirst();
		assertThat(caseRun.selectedRelations()).containsEntry("central",
				Search10EvaluationContract.BranchRelation.TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN)
				.containsEntry("west",
						Search10EvaluationContract.BranchRelation.TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN);
		assertThat(caseRun.validation().rejections()).extracting(
				EvaluationContract.MechanicalRejection::reason)
				.containsExactly("CROSS_BRANCH_EVIDENCE");
		JsonNode sample = JsonMapper.builder().build().readTree(
				Files.readString(review.resolve("case-case-1.json")));
		assertThat(sample.path("sources").get(0).path("branchRelation").stringValue())
				.isEqualTo("TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN");
		assertThat(sample.path("sources").get(1).path("branchRelation").stringValue())
				.isEqualTo("TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN");
		EvaluationEvidenceReviewBundle.cleanup(review,
				this.temporary.resolve("branch-cleanup.json"), false,
				Clock.fixed(RunnerTestFixtures.NOW.plus(Duration.ofHours(2)), ZoneOffset.UTC),
				"pilot-1", policy);
	}

	@Test
	void runnerMarksExtractDiscoveredOtherBranchAsReferenceOnly() {
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(temporary, 1);
		EvaluationRunProtocol.CaseInput input = new EvaluationRunProtocol.CaseInput(
				"case-1", "123456", base.corpus().cases().getFirst().target(), "Central");
		EvaluationRunProtocol.Corpus corpus = new EvaluationRunProtocol.Corpus(
				base.corpus().path(), base.corpus().phase(), List.of(input),
				base.corpus().digest());
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				base.record(), corpus, base.reportDirectory(), base.reviewDirectory(),
				base.artifactDigest(), base.implementationRef(), base.sourceDigest(),
				base.approvedAt(), base.tavilyCredential(), base.geminiCredential(),
				base.researchBaseline(), base.pilot());
		FakeGateway gateway = new FakeGateway(approved.record().authority(), true) {
			@Override public Search10EvaluationContract.SearchAcquisition search(
					Search10EvaluationContract.TargetProfile target,
					EvaluationRunner.DispatchControl control) {
				return dispatch(control, EvaluationRunner.Stage.SEARCH,
						EvaluationRunProtocol.Operation.SEARCH, () ->
								new Search10EvaluationContract.SearchAcquisition(
										Search10EvaluationContract.SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
										List.of(new Search10EvaluationContract.SearchSource(
												new EvaluationContract.SourceDocument("s-1", this.url,
														"Example Cafe Home", "Example Cafe menu is available.",
														"2026-09-24", 0),
												Search10EvaluationContract.PageKind.DETAIL,
												Search10EvaluationContract.SourceTier.BRAND,
												Search10EvaluationContract.SourceCoverage.UNKNOWN,
												Search10EvaluationContract.ExplicitIdentity.none())), null, 100));
			}
			@Override public Search10ExtractContract.BasicBatch basicExtract(List<URI> urls,
					EvaluationRunner.DispatchControl control) {
				return dispatch(control, EvaluationRunner.Stage.BASIC_EXTRACT,
						EvaluationRunProtocol.Operation.BASIC_EXTRACT, () ->
								new Search10ExtractContract.BasicBatch(List.of(
										new Search10ExtractContract.ProviderResult(this.url, this.url,
												this.url, null, "Example Cafe West",
												"Example Cafe West menu costs 6,000원.",
												Search10EvaluationContract.SourceCoverage.FULL)), List.of()));
			}
			@Override public EvaluationCandidateAdapter.ModelResponse flash(
					EvaluationCandidateAdapter.Invocation invocation,
					EvaluationRunner.DispatchControl control) {
				assertThat(invocation.inputText())
						.contains("SOURCE_RELATION OTHER_BRANCH_REFERENCE");
				return dispatch(control, EvaluationRunner.Stage.FLASH,
						EvaluationRunProtocol.Operation.FLASH, () ->
								new EvaluationCandidateAdapter.ModelResponse(
										EvaluationContract.FinishReason.STOP,
										"{\"facts\":[{\"field\":\"PRICE\",\"value\":\"6,000원\","
										+ "\"evidence\":[{\"sourceId\":\"s-1\",\"quote\":\"6,000원\"}]}]}"));
			}
		};
		EvaluationRunner.CaseRun result = new EvaluationRunner(new FakeTime()).run(approved,
				gateway, EvaluationRunner.EvidenceReviewBundle.none()).cases().getFirst();
		assertThat(result.selectedRelations()).containsEntry("s-1",
				Search10EvaluationContract.BranchRelation.OTHER_BRANCH_REFERENCE);
		assertThat(result.validation().rejections()).extracting(
				EvaluationContract.MechanicalRejection::reason)
				.containsExactly("REFERENCE_ONLY_SOURCE");
	}

	@Test
	void outputLimitUsesOnlyTheExistingThreeFlashRecoveryGroups() {
		EvaluationExecutionGate.ApprovedRun approved = RunnerTestFixtures.approved(temporary, 1);
		List<EvaluationCandidateProfile.Group> groups = new ArrayList<>();
		FakeGateway gateway = new FakeGateway(approved.record().authority(), true) {
			@Override public EvaluationCandidateAdapter.ModelResponse flash(
					EvaluationCandidateAdapter.Invocation invocation, EvaluationRunner.DispatchControl control) {
				groups.add(invocation.group());
				if (invocation.group() == EvaluationCandidateProfile.Group.MENU_PRICES)
					return super.flash(invocation, control);
				return dispatch(control, EvaluationRunner.Stage.FLASH, EvaluationRunProtocol.Operation.FLASH,
						() -> new EvaluationCandidateAdapter.ModelResponse(
								invocation.group() == EvaluationCandidateProfile.Group.PRIMARY
										? EvaluationContract.FinishReason.MAX_TOKENS : EvaluationContract.FinishReason.STOP,
								"{\"facts\":[]}"));
			}
		};
		EvaluationRunner.RunResult result = new EvaluationRunner(new FakeTime()).run(approved,
				gateway, EvaluationRunner.EvidenceReviewBundle.none());
		assertThat(result.status()).isEqualTo(EvaluationRunner.RunStatus.COMPLETE);
		assertThat(groups).containsExactly(EvaluationCandidateProfile.Group.PRIMARY,
				EvaluationCandidateProfile.Group.FEATURES_REVIEWS, EvaluationCandidateProfile.Group.MENU_PRICES,
				EvaluationCandidateProfile.Group.PARKING_HOURS);
		assertThat(result.providerCalls()).isEqualTo(6);
		assertThat(result.cases().getFirst().validation().candidate().facts()).hasSize(1);
		assertThat(result.cost().chargedUsd()).isEqualByComparingTo("0.6");
	}

	@Test
	void inputLimitDuringOutputRecoveryStopsWithoutJudgeOrOtherFallback() {
		EvaluationExecutionGate.ApprovedRun approved = RunnerTestFixtures.approved(temporary, 1);
		List<EvaluationCandidateProfile.Group> groups = new ArrayList<>();
		FakeGateway gateway = new FakeGateway(approved.record().authority(), true) {
			@Override public EvaluationCandidateAdapter.ModelResponse flash(
					EvaluationCandidateAdapter.Invocation invocation, EvaluationRunner.DispatchControl control) {
				groups.add(invocation.group());
				if (invocation.group() == EvaluationCandidateProfile.Group.PRIMARY)
					return dispatch(control, EvaluationRunner.Stage.FLASH, EvaluationRunProtocol.Operation.FLASH,
							() -> new EvaluationCandidateAdapter.ModelResponse(EvaluationContract.FinishReason.MAX_TOKENS, null));
				control.dispatch(EvaluationRunner.Stage.FLASH, EvaluationRunProtocol.Operation.FLASH,
						this.authority.operations().get(EvaluationRunProtocol.Operation.FLASH), timeout ->
								new EvaluationRunner.DispatchReply<>(null, Optional.of(new BigDecimal("0.1")),
										EvaluationRunner.CallTerminal.PROVIDER_FAILURE, "gemini_input_limit"));
				throw new EvaluationCandidateAdapter.TransportFailure(EvaluationContract.CandidateOutcome.INPUT_LIMIT);
			}
		};
		EvaluationRunner.RunResult result = new EvaluationRunner(new FakeTime()).run(approved,
				gateway, EvaluationRunner.EvidenceReviewBundle.none());
		assertThat(groups).hasSize(2);
		assertThat(result.providerCalls()).isEqualTo(4);
		assertThat(result.cases().getFirst().validation().candidate().outcome())
				.isEqualTo(EvaluationContract.CandidateOutcome.INPUT_LIMIT);
	}

	@Test
	void syntheticEndToEndPreparesSameInputManualReviewAndReportsCapWithoutPaidJudge() throws Exception {
		var report = Files.createDirectory(this.temporary.resolve("e2e-report"));
		var review = Files.createDirectory(this.temporary.resolve("e2e-review"));
		EvaluationRunProtocol.ReviewPolicy policy = new EvaluationRunProtocol.ReviewPolicy(
				true, 1, 65_536, Duration.ofHours(1));
		EvaluationExecutionGate.ApprovedRun approved = RunnerTestFixtures.approvedWithReview(report, review, 2, policy);
		Clock clock = Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC);
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved, clock);
		EvaluationRunner.RunResult run = new EvaluationRunner(new FakeTime()).run(approved,
				new FakeGateway(approved.record().authority(), true), bundle);
		EvaluationReport.Written written = EvaluationReport.write(approved, run, bundle.finish());
		JsonNode root = JsonMapper.builder().build().readTree(Files.readString(written.json()));
		assertThat(run.providerCalls()).isEqualTo(6);
		assertThat(run.cost().chargedUsd()).isEqualByComparingTo("0.6");
		assertThat(run.cases()).extracting(EvaluationRunner.CaseRun::reviewMaterial)
				.containsExactly(EvaluationRunner.ReviewMaterial.READY, EvaluationRunner.ReviewMaterial.SAMPLE_CAP);
		assertThat(root.path("semanticReview").path("reviewedCaseCount").intValue()).isZero();
		assertThat(root.path("cases").get(0).path("semanticReview").path("status").stringValue()).isEqualTo("PENDING");
		assertThat(root.path("cases").get(1).path("semanticReview").path("status").stringValue()).isEqualTo("UNAVAILABLE");
		assertThat(root.path("aggregate").path("lossAndAccuracy").path("semanticPrecision").path("percent").isNull()).isTrue();
		String sample = Files.readString(review.resolve("case-case-1.json"));
		assertThat(sample).contains("Example Cafe Central", "Menu A costs 5,000원.", "5,000원", "untrusted data")
				.doesNotContain("providerPlaceId", "123456", "tavily-secret", "gemini-secret");
		assertThat(Files.readString(written.json())).doesNotContain("Example Cafe Central", "Menu A costs", "5,000원");
		EvaluationEvidenceReviewBundle.cleanup(review, this.temporary.resolve("e2e-cleanup.json"), false,
				Clock.fixed(RunnerTestFixtures.NOW.plus(Duration.ofHours(2)), ZoneOffset.UTC), "pilot-1", policy);
		try (var remaining = Files.list(review)) { assertThat(remaining.toList()).isEmpty(); }
	}

	@ParameterizedTest
	@EnumSource(value = Search10ExtractContract.FailureKind.class,
			names = {"LOGIN_REQUIRED", "PRIVATE_CONTENT", "POLICY_BLOCKED", "CHALLENGE_REQUIRED"})
	void explicitAccessBlockNeverEntersFlashOrReviewWhileTheNormalSourceSurvives(
			Search10ExtractContract.FailureKind failure) throws Exception {
		var report = Files.createDirectory(this.temporary.resolve("mixed-report"));
		var review = Files.createDirectory(this.temporary.resolve("mixed-review"));
		var policy = new EvaluationRunProtocol.ReviewPolicy(true, 1, 65_536, Duration.ofHours(1));
		var approved = RunnerTestFixtures.approvedWithReview(report, review, 1, policy);
		var bundle = EvaluationEvidenceReviewBundle.create(approved, Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		FakeGateway gateway = new FakeGateway(approved.record().authority(), true) {
			private final URI blocked = URI.create("https://blocked.example.com/store");
			@Override public Search10EvaluationContract.SearchAcquisition search(
					Search10EvaluationContract.TargetProfile target, EvaluationRunner.DispatchControl control) {
				var normal = super.search(target, control);
				var blockedDocument = new EvaluationContract.SourceDocument("blocked-source", this.blocked,
						"Example", this.content.replace("Menu A costs 5,000원.", "Blocked menu costs 6,000원."),
						"2026-09-24", 1);
				return new Search10EvaluationContract.SearchAcquisition(normal.outcome(), List.of(normal.sources().getFirst(),
						new Search10EvaluationContract.SearchSource(blockedDocument, Search10EvaluationContract.PageKind.DETAIL,
								Search10EvaluationContract.SourceTier.OFFICIAL_STORE, Search10EvaluationContract.SourceCoverage.FULL,
								Search10EvaluationContract.ExplicitIdentity.none())), null, 200);
			}
			@Override public Search10ExtractContract.BasicBatch basicExtract(List<URI> urls,
					EvaluationRunner.DispatchControl control) {
				assertThat(urls).containsExactly(this.url, this.blocked);
				return dispatch(control, EvaluationRunner.Stage.BASIC_EXTRACT, EvaluationRunProtocol.Operation.BASIC_EXTRACT,
						() -> new Search10ExtractContract.BasicBatch(List.of(new Search10ExtractContract.ProviderResult(
								this.url, this.url, null, null, "Example", this.content, Search10EvaluationContract.SourceCoverage.FULL)),
								List.of(new Search10ExtractContract.ProviderFailure(this.blocked, failure, null))));
			}
			@Override public EvaluationCandidateAdapter.ModelResponse flash(EvaluationCandidateAdapter.Invocation invocation,
					EvaluationRunner.DispatchControl control) {
				assertThat(invocation.inputText()).contains("Menu A costs").doesNotContain("Blocked menu", "blocked-source");
				return super.flash(invocation, control);
			}
		};
		var run = new EvaluationRunner(new FakeTime()).run(approved, gateway, bundle);
		var written = EvaluationReport.write(approved, run, bundle.finish());

		assertThat(run.providerCalls()).isEqualTo(3);
		assertThat(run.cases().getFirst().acquisitions().sources().get(1).coverage())
				.isEqualTo(Search10EvaluationContract.SourceCoverage.BLOCKED);
		assertThat(Files.readString(review.resolve("case-case-1.json"))).contains("Menu A costs")
				.doesNotContain("Blocked menu", "blocked-source", "blocked.example.com");
		assertThat(Files.readString(written.json())).contains("BLOCKED").doesNotContain("Blocked menu");
		EvaluationEvidenceReviewBundle.cleanup(review, this.temporary.resolve("mixed-cleanup.json"), false,
				Clock.fixed(RunnerTestFixtures.NOW.plus(Duration.ofHours(2)), ZoneOffset.UTC), "pilot-1", policy);
		try (var remaining = Files.list(review)) { assertThat(remaining.toList()).isEmpty(); }
	}

	@Test
	void noRecoverableTargetSafeStopsAfterOneSelectionCallAndNoExtract() throws Exception {
		FakeTime time = new FakeTime();
		EvaluationExecutionGate.ApprovedRun approved = RunnerTestFixtures.approved(temporary, 1);
		FakeGateway gateway = new FakeGateway(approved.record().authority(), false);

		EvaluationRunner.RunResult result = new EvaluationRunner(time).run(approved, gateway,
				EvaluationRunner.EvidenceReviewBundle.none());

		assertThat(result.providerCalls()).isEqualTo(2);
		assertThat(result.calls()).extracting(EvaluationRunner.CallRecord::operation)
				.containsExactly(EvaluationRunProtocol.Operation.SEARCH, EvaluationRunProtocol.Operation.FLASH);
		assertThat(result.cases().getFirst().terminal())
				.isEqualTo(Search10EvaluationContract.CaseTerminal.SAFE_STOP);
		assertThat(result.cases().getFirst().stages().get(EvaluationRunner.Stage.FLASH).terminal())
				.isEqualTo("not_run");
		assertThat(result.cases().getFirst().terminalReason()).isEqualTo("selection_no_source");
		var written = EvaluationReport.write(approved, result, null);
		var report = tools.jackson.databind.json.JsonMapper.builder().build()
				.readTree(Files.readString(written.json()));
		var counts = report.path("aggregate").path("candidatePolicy");
		assertThat(counts.size()).isEqualTo(12);
		for (String key : List.of("actualConflicts", "officialPriorityConflicts", "latestPriorityConflicts",
				"scorePriorityConflicts", "providerOrderPriorityConflicts", "equivalentClaims",
				"unresolvedOrInvalidConflicts", "unresolvedConflicts", "invalidEvidenceConflicts",
				"verifiedOfficialSources", "duplicateMenusRemoved", "menusCapped")) {
			assertThat(counts.has(key)).isTrue();
			assertThat(counts.path(key).longValue()).isZero();
			assertThat(report.path("cases").get(0).path("candidatePolicy").path(key).longValue()).isZero();
		}
		assertThat(report.path("cases").get(0).path("candidatePolicy").path("ran").booleanValue()).isFalse();
	}

	@Test
	void retryEligibleBasicFailureRunsExactlyOneAdvancedAttemptBeforeFlash() {
		FakeTime time = new FakeTime();
		EvaluationExecutionGate.ApprovedRun approved = RunnerTestFixtures.approved(temporary, 1);
		RetryGateway gateway = new RetryGateway(approved.record().authority());

		EvaluationRunner.RunResult result = new EvaluationRunner(time).run(approved, gateway,
				EvaluationRunner.EvidenceReviewBundle.none());

		assertThat(result.status()).isEqualTo(EvaluationRunner.RunStatus.COMPLETE);
		assertThat(result.calls()).extracting(EvaluationRunner.CallRecord::operation)
				.containsExactly(EvaluationRunProtocol.Operation.SEARCH,
						EvaluationRunProtocol.Operation.BASIC_EXTRACT,
						EvaluationRunProtocol.Operation.ADVANCED_EXTRACT,
						EvaluationRunProtocol.Operation.FLASH);
		assertThat(gateway.advancedCalls).isEqualTo(1);
		assertThat(result.cases()).singleElement().satisfies(value -> {
			assertThat(value.acquisitions().advancedCalls()).isEqualTo(1);
			assertThat(value.terminal()).isEqualTo(
					Search10EvaluationContract.CaseTerminal.USABLE);
		});
	}

	@Test
	void firstAdvancedDispatchStopPreventsLaterRetryTransportCalls() {
		FakeTime time = new FakeTime();
		EvaluationExecutionGate.ApprovedRun approved = RunnerTestFixtures.approved(temporary, 1);
		MultipleRetryStopGateway gateway = new MultipleRetryStopGateway(
				approved.record().authority());

		EvaluationRunner.RunResult result = new EvaluationRunner(time).run(approved, gateway,
				EvaluationRunner.EvidenceReviewBundle.none());

		assertThat(result.status()).isEqualTo(EvaluationRunner.RunStatus.STOPPED);
		assertThat(result.stopStage()).isEqualTo(EvaluationRunner.Stage.ADVANCED_EXTRACT);
		assertThat(gateway.advancedCalls).isEqualTo(1);
		assertThat(result.calls()).extracting(EvaluationRunner.CallRecord::operation)
				.containsExactly(EvaluationRunProtocol.Operation.SEARCH,
						EvaluationRunProtocol.Operation.BASIC_EXTRACT,
						EvaluationRunProtocol.Operation.ADVANCED_EXTRACT);
	}

	@Test
	void midCaseBudgetStopPreservesThePartialCaseAndItsSourceQualityInTheReport()
			throws Exception {
		FakeTime time = new FakeTime();
		java.nio.file.Path report = Files.createDirectory(this.temporary.resolve("stopped-report"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(report, 1);
		EvaluationRunProtocol.Authority authority = authorityWithLimits(
				base.record().authority(), new BigDecimal("1.15"), 9, Duration.ofMinutes(1));
		EvaluationExecutionGate.ApprovedRun approved = withAuthority(base, authority);

		EvaluationRunner.RunResult result = new EvaluationRunner(time).run(approved,
				new FakeGateway(authority, true), EvaluationRunner.EvidenceReviewBundle.none());

		assertThat(result.status()).isEqualTo(EvaluationRunner.RunStatus.STOPPED);
		assertThat(result.stopStage()).isEqualTo(EvaluationRunner.Stage.FLASH);
		assertThat(result.cases()).singleElement().satisfies(value -> {
			assertThat(value.terminal()).isEqualTo(
					Search10EvaluationContract.CaseTerminal.DISPATCH_BLOCKED);
			assertThat(value.acquisitions()).isNotNull();
			assertThat(value.acquisitions().sources()).singleElement().satisfies(source -> {
				assertThat(source.outcome().usable()).isTrue();
				assertThat(source.coverage()).isEqualTo(
						Search10EvaluationContract.SourceCoverage.FULL);
			});
			assertThat(value.validation()).isNull();
			assertThat(value.quality()).isNull();
			assertThat(value.stages().get(EvaluationRunner.Stage.FLASH).terminal())
					.isEqualTo("dispatch_blocked");
		});
		JsonNode root = JsonMapper.builder().build().readTree(
				Files.readString(EvaluationReport.write(approved, result, null).json()));
		assertThat(root.path("cases")).hasSize(1);
		assertThat(root.path("cases").get(0).path("sourceAcquisition").path("sources"))
				.hasSize(1);
		assertThat(root.path("aggregate").path("latency").path("sampleCount").intValue())
				.isEqualTo(1);
		assertThat(root.path("aggregate").path("selection")
				.path("selectedSourceCount").intValue()).isEqualTo(1);
	}

	@Test
	void concurrentAdmissionCannotExceedOneCallOrBudgetReservation() throws Exception {
		FakeTime time = new FakeTime();
		EvaluationRunProtocol.Authority base = RunnerTestFixtures.authority(1);
		EvaluationRunProtocol.Authority oneCall = authorityWithLimits(base, BigDecimal.ONE, 1,
				Duration.ofMinutes(1));
		EvaluationRunner.DispatchControl control = new EvaluationRunner.DispatchControl(oneCall,
				time.now(), time);
		control.beginCase("case-1");
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(2);
		try {
			var first = executor.submit(() -> control.dispatch(EvaluationRunner.Stage.SEARCH,
					EvaluationRunProtocol.Operation.SEARCH,
					oneCall.operations().get(EvaluationRunProtocol.Operation.SEARCH), timeout -> {
						entered.countDown();
						release.await();
						return EvaluationRunner.DispatchReply.success("ok", Optional.of(BigDecimal.ONE));
					}));
			entered.await();
			var second = executor.submit(() -> assertThatThrownBy(() -> control.dispatch(
					EvaluationRunner.Stage.SEARCH, EvaluationRunProtocol.Operation.SEARCH,
					oneCall.operations().get(EvaluationRunProtocol.Operation.SEARCH), timeout ->
							EvaluationRunner.DispatchReply.success("bad", Optional.of(BigDecimal.ONE))))
					.isInstanceOf(EvaluationRunner.DispatchBlocked.class)
					.hasMessage("call_cap_exhausted"));
			second.get();
			release.countDown();
			assertThat(first.get()).isEqualTo("ok");
			assertThat(control.callCount()).isEqualTo(1);
		}
		finally { executor.shutdownNow(); }
	}

	@Test
	void missingUsageKeepsUpperBoundAndBlocksTheNextPaidDispatch() {
		FakeTime time = new FakeTime();
		EvaluationRunProtocol.Authority base = RunnerTestFixtures.authority(1);
		EvaluationRunProtocol.Authority limited = authorityWithLimits(base, BigDecimal.ONE, 10,
				Duration.ofMinutes(1));
		EvaluationRunner.DispatchControl control = new EvaluationRunner.DispatchControl(limited,
				time.now(), time);
		control.beginCase("case-1");

		control.dispatch(EvaluationRunner.Stage.SEARCH, EvaluationRunProtocol.Operation.SEARCH,
				limited.operations().get(EvaluationRunProtocol.Operation.SEARCH), timeout ->
						EvaluationRunner.DispatchReply.success("ok", Optional.empty()));

		assertThat(control.costSnapshot().kind())
				.isEqualTo(EvaluationRunner.CostKind.CONSERVATIVE_UPPER_BOUND);
		assertThat(control.costSnapshot().chargedUsd()).isEqualByComparingTo("1");
		assertThatThrownBy(() -> control.dispatch(EvaluationRunner.Stage.FLASH,
				EvaluationRunProtocol.Operation.FLASH,
				limited.operations().get(EvaluationRunProtocol.Operation.FLASH), timeout ->
						EvaluationRunner.DispatchReply.success("bad", Optional.of(BigDecimal.ONE))))
				.isInstanceOf(EvaluationRunner.DispatchBlocked.class)
				.hasMessage("budget_exhausted");
	}

	@Test
	void zeroTavilyCreditsAndZeroGeminiTokensKeepTheirApprovedUpperBounds() {
		FakeTime time = new FakeTime();
		EvaluationRunProtocol.Authority base = RunnerTestFixtures.authority(1);
		EvaluationRunProtocol.Authority limited = authorityWithLimits(base,
				new BigDecimal("2"), 10, Duration.ofMinutes(1));
		EvaluationRunner.DispatchControl control = new EvaluationRunner.DispatchControl(limited,
				time.now(), time);
		control.beginCase("case-1");

		control.dispatch(EvaluationRunner.Stage.SEARCH, EvaluationRunProtocol.Operation.SEARCH,
				limited.operations().get(EvaluationRunProtocol.Operation.SEARCH), timeout ->
						EvaluationRunner.DispatchReply.success("tavily", Optional.of(BigDecimal.ZERO)));
		control.dispatch(EvaluationRunner.Stage.FLASH, EvaluationRunProtocol.Operation.FLASH,
				limited.operations().get(EvaluationRunProtocol.Operation.FLASH), timeout ->
						EvaluationRunner.DispatchReply.success("gemini", Optional.of(BigDecimal.ZERO)));

		assertThat(control.callRecords()).allSatisfy(call -> {
			assertThat(call.costKind())
					.isEqualTo(EvaluationRunner.CostKind.CONSERVATIVE_UPPER_BOUND);
			assertThat(call.chargedUsd()).isEqualByComparingTo("1");
			assertThat(call.knownActualUsd()).isZero();
		});
		assertThat(control.costSnapshot().kind())
				.isEqualTo(EvaluationRunner.CostKind.CONSERVATIVE_UPPER_BOUND);
		assertThat(control.costSnapshot().chargedUsd()).isEqualByComparingTo("2");
	}

	@Test
	void stopBeforeTheFirstProviderCallHasUnavailableCostInsteadOfActualZero() {
		FakeTime time = new FakeTime();
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(this.temporary, 1);
		EvaluationRunProtocol.Authority authority = authorityWithLimits(
				base.record().authority(), new BigDecimal("0.5"), 10, Duration.ofMinutes(1));
		EvaluationExecutionGate.ApprovedRun approved = withAuthority(base, authority);

		EvaluationRunner.RunResult result = new EvaluationRunner(time).run(approved,
				new FakeGateway(authority, true), EvaluationRunner.EvidenceReviewBundle.none());

		assertThat(result.status()).isEqualTo(EvaluationRunner.RunStatus.STOPPED);
		assertThat(result.providerCalls()).isZero();
		assertThat(result.calls()).isEmpty();
		assertThat(result.cost().kind()).isEqualTo(EvaluationRunner.CostKind.UNAVAILABLE);
		assertThat(result.cost().chargedUsd()).isZero();
		assertThat(result.cost().knownActualUsd()).isZero();
	}

	@Test
	void timeoutOwnedByRemainingAttemptDeadlineIsNotReportedAsProviderFailure() {
		FakeTime time = new FakeTime();
		EvaluationRunProtocol.Authority base = RunnerTestFixtures.authority(1);
		EvaluationRunProtocol.Authority shortRun = authorityWithLimits(base,
				BigDecimal.TEN, 10, Duration.ofSeconds(5));
		EvaluationRunner.DispatchControl control = new EvaluationRunner.DispatchControl(shortRun,
				time.now(), time);
		control.beginCase("case-1");

		assertThatThrownBy(() -> control.dispatch(EvaluationRunner.Stage.SEARCH,
				EvaluationRunProtocol.Operation.SEARCH,
				shortRun.operations().get(EvaluationRunProtocol.Operation.SEARCH), timeout -> {
					time.advance(timeout);
					throw new EvaluationRunner.TransportTimedOut();
				})).isInstanceOf(EvaluationRunner.DeadlineExceeded.class)
				.hasMessage("operational_deadline");
		assertThat(control.callRecords()).singleElement().satisfies(call ->
				assertThat(call.terminal()).isEqualTo(
						EvaluationRunner.CallTerminal.DEADLINE_EXCEEDED));
	}

	@Test
	void responseArrivingAfterAttemptDeadlineIsRecordedAsDeadlineExceeded() {
		FakeTime time = new FakeTime();
		EvaluationRunProtocol.Authority base = RunnerTestFixtures.authority(1);
		EvaluationRunProtocol.Authority shortRun = authorityWithLimits(base,
				BigDecimal.TEN, 10, Duration.ofSeconds(5));
		EvaluationRunner.DispatchControl control = new EvaluationRunner.DispatchControl(shortRun,
				time.now(), time);
		control.beginCase("case-1");

		assertThatThrownBy(() -> control.dispatch(EvaluationRunner.Stage.SEARCH,
				EvaluationRunProtocol.Operation.SEARCH,
				shortRun.operations().get(EvaluationRunProtocol.Operation.SEARCH), timeout -> {
					time.advance(timeout.plusNanos(1));
					return EvaluationRunner.DispatchReply.success("late",
							Optional.of(new BigDecimal("0.25")));
				})).isInstanceOf(EvaluationRunner.DeadlineExceeded.class)
				.hasMessage("operational_deadline");
		assertThat(control.callRecords()).singleElement().satisfies(call -> {
			assertThat(call.terminal()).isEqualTo(
					EvaluationRunner.CallTerminal.DEADLINE_EXCEEDED);
			assertThat(call.chargedUsd()).isEqualByComparingTo("0.25");
		});
	}

	@Test
	void actualCostAboveApprovedMaximumIsRecordedAndStopsFurtherDispatch() {
		FakeTime time = new FakeTime();
		EvaluationRunProtocol.Authority base = RunnerTestFixtures.authority(1);
		EvaluationRunProtocol.Authority authority = authorityWithLimits(base,
				BigDecimal.TEN, 10, Duration.ofMinutes(1));
		EvaluationRunner.DispatchControl control = new EvaluationRunner.DispatchControl(authority,
				time.now(), time);
		control.beginCase("case-1");

		assertThatThrownBy(() -> control.dispatch(EvaluationRunner.Stage.SEARCH,
				EvaluationRunProtocol.Operation.SEARCH,
				authority.operations().get(EvaluationRunProtocol.Operation.SEARCH), timeout ->
						EvaluationRunner.DispatchReply.success("unexpected",
								Optional.of(new BigDecimal("1.1")))))
				.isInstanceOf(EvaluationRunner.DispatchBlocked.class)
				.hasMessage("actual_cost_exceeds_approved_maximum");
		assertThat(control.callRecords()).singleElement().satisfies(call -> {
			assertThat(call.terminal()).isEqualTo(
					EvaluationRunner.CallTerminal.DISPATCH_BLOCKED);
			assertThat(call.chargedUsd()).isEqualByComparingTo("1.1");
		});
	}

	private static EvaluationRunProtocol.Authority authorityWithLimits(
			EvaluationRunProtocol.Authority value, BigDecimal budget, int callCap,
			Duration timeout) {
		return new EvaluationRunProtocol.Authority(value.phase(), value.attemptKind(),
				value.reviewedImplementationRef(), value.runnerSourceDigest(), value.artifactDigest(),
				value.corpusDigest(), value.caseCount(), value.operations(),
				value.tavilyCredentialRef(), value.geminiCredentialRef(), value.terms(),
				value.pricing(), budget, budget, callCap, timeout, value.predecessorExecutionId(),
				value.priorSpendUsd(), value.priorSpendUpperBoundUsd(), value.researchBaseline(),
				value.evidenceReview(), value.pilotReportDigest(), value.pilotApprovalReference(),
				value.pilotReviewCleanupDigest());
	}

	private static EvaluationExecutionGate.ApprovedRun withAuthority(
			EvaluationExecutionGate.ApprovedRun value, EvaluationRunProtocol.Authority authority) {
		return new EvaluationExecutionGate.ApprovedRun(
				new EvaluationRunProtocol.ParsedRecord(value.record().path(),
						value.record().relativePath(), value.record().executionId(),
						value.record().specRef(), authority),
				value.corpus(), value.reportDirectory(), value.reviewDirectory(),
				value.artifactDigest(), value.implementationRef(), value.sourceDigest(),
				value.approvedAt(), value.tavilyCredential(), value.geminiCredential(),
				value.researchBaseline(), value.pilot());
	}

	private static class FakeGateway implements EvaluationRunner.Gateway {
		protected final EvaluationRunProtocol.Authority authority;
		private final boolean exact;
		protected final URI url = URI.create("https://example.com/store");
		protected final String content = "Example Cafe Central 1 Example-ro. "
				+ "Menu A costs 5,000원. 영업시간 08:00-18:00.";

		protected FakeGateway(EvaluationRunProtocol.Authority authority, boolean exact) {
			this.authority = authority;
			this.exact = exact;
		}

		@Override
		public Search10EvaluationContract.SearchAcquisition search(
				Search10EvaluationContract.TargetProfile target,
				EvaluationRunner.DispatchControl control) {
			return dispatch(control, EvaluationRunner.Stage.SEARCH,
					EvaluationRunProtocol.Operation.SEARCH, () -> {
						String text = this.exact ? this.content : "A different cafe 99 Other-ro 메뉴";
						EvaluationContract.SourceDocument document = new EvaluationContract.SourceDocument(
								"s-1", this.url, "Example", text, "2026-09-24", 0);
						return new Search10EvaluationContract.SearchAcquisition(
								Search10EvaluationContract.SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
								List.of(new Search10EvaluationContract.SearchSource(document,
										Search10EvaluationContract.PageKind.DETAIL,
										Search10EvaluationContract.SourceTier.OFFICIAL_STORE,
										Search10EvaluationContract.SourceCoverage.FULL,
										Search10EvaluationContract.ExplicitIdentity.none())), null, 100);
					});
		}

		@Override
		public EvaluationCandidateAdapter.ModelResponse selectSources(
				EvaluationCandidateAdapter.Invocation invocation, EvaluationRunner.DispatchControl control) {
			assertThat(this.exact).isFalse();
			return dispatch(control, EvaluationRunner.Stage.SELECTION_RECOVERY, EvaluationRunProtocol.Operation.FLASH,
					() -> new EvaluationCandidateAdapter.ModelResponse(EvaluationContract.FinishReason.STOP,
							"{\"evaluations\":[{\"sourceId\":\"s-1\",\"identityStatus\":\"OTHER_STORE\","
							+ "\"pageKind\":\"SINGLE_STORE\",\"usableForExtract\":false,\"sourceName\":null,"
							+ "\"branchName\":null,\"evidence\":[],\"reason\":\"다른 가게\"}],"
							+ "\"selectedSourceIds\":[],\"selectionReason\":\"대상 자료 없음\"}"));
		}

		@Override
		public Search10ExtractContract.BasicBatch basicExtract(List<URI> urls,
				EvaluationRunner.DispatchControl control) {
			return dispatch(control, EvaluationRunner.Stage.BASIC_EXTRACT,
					EvaluationRunProtocol.Operation.BASIC_EXTRACT, () ->
							new Search10ExtractContract.BasicBatch(List.of(
									new Search10ExtractContract.ProviderResult(this.url, this.url,
											null, null, "Example", this.content,
											Search10EvaluationContract.SourceCoverage.FULL)), List.of()));
		}

		@Override
		public Search10ExtractContract.AdvancedReply advancedExtract(URI url,
				EvaluationRunner.DispatchControl control) {
			throw new AssertionError("Advanced retry is not expected in the happy fixture");
		}

		@Override
		public EvaluationCandidateAdapter.ModelResponse flash(
				EvaluationCandidateAdapter.Invocation invocation,
				EvaluationRunner.DispatchControl control) {
			return dispatch(control, EvaluationRunner.Stage.FLASH,
					EvaluationRunProtocol.Operation.FLASH, () ->
							new EvaluationCandidateAdapter.ModelResponse(
									EvaluationContract.FinishReason.STOP,
									"{\"facts\":[{\"field\":\"PRICE\","
									+ "\"value\":\"Menu A costs 5,000원\",\"evidence\":[{"
									+ "\"sourceId\":\"s-1\",\"quote\":\"Menu A costs 5,000원.\"}]}]}"));
		}

		protected <T> T dispatch(EvaluationRunner.DispatchControl control,
				EvaluationRunner.Stage stage, EvaluationRunProtocol.Operation operation,
				CallableValue<T> value) {
			return control.dispatch(stage, operation, this.authority.operations().get(operation),
					timeout -> EvaluationRunner.DispatchReply.success(value.get(),
							Optional.of(new BigDecimal("0.1"))));
		}
	}

	private static final class RetryGateway extends FakeGateway {
		private int advancedCalls;

		private RetryGateway(EvaluationRunProtocol.Authority authority) {
			super(authority, true);
		}

		@Override
		public Search10ExtractContract.BasicBatch basicExtract(List<URI> urls,
				EvaluationRunner.DispatchControl control) {
			return dispatch(control, EvaluationRunner.Stage.BASIC_EXTRACT,
					EvaluationRunProtocol.Operation.BASIC_EXTRACT, () ->
							new Search10ExtractContract.BasicBatch(List.of(), List.of(
									new Search10ExtractContract.ProviderFailure(this.url,
											Search10ExtractContract.FailureKind.TIMEOUT, null))));
		}

		@Override
		public Search10ExtractContract.AdvancedReply advancedExtract(URI requested,
				EvaluationRunner.DispatchControl control) {
			this.advancedCalls++;
			return dispatch(control, EvaluationRunner.Stage.ADVANCED_EXTRACT,
					EvaluationRunProtocol.Operation.ADVANCED_EXTRACT, () ->
							Search10ExtractContract.AdvancedReply.success(
									new Search10ExtractContract.ProviderResult(this.url, this.url,
											null, null, "Example", this.content,
											Search10EvaluationContract.SourceCoverage.FULL)));
		}
	}

	private static final class MultipleRetryStopGateway extends FakeGateway {
		private final URI second = URI.create("https://example.com/store-2");
		private int advancedCalls;

		private MultipleRetryStopGateway(EvaluationRunProtocol.Authority authority) {
			super(authority, true);
		}

		@Override
		public Search10EvaluationContract.SearchAcquisition search(
				Search10EvaluationContract.TargetProfile target,
				EvaluationRunner.DispatchControl control) {
			return dispatch(control, EvaluationRunner.Stage.SEARCH,
					EvaluationRunProtocol.Operation.SEARCH, () -> {
						List<Search10EvaluationContract.SearchSource> sources =
								List.of(this.url, this.second).stream().map(value -> {
							EvaluationContract.SourceDocument document =
									new EvaluationContract.SourceDocument(
											value.equals(this.url) ? "s-1" : "s-2", value,
											"Example", this.content,
											"2026-09-24", value.equals(this.url) ? 0 : 1);
							return new Search10EvaluationContract.SearchSource(document,
									Search10EvaluationContract.PageKind.DETAIL,
									Search10EvaluationContract.SourceTier.OFFICIAL_STORE,
									Search10EvaluationContract.SourceCoverage.FULL,
									Search10EvaluationContract.ExplicitIdentity.none());
						}).toList();
						return new Search10EvaluationContract.SearchAcquisition(
								Search10EvaluationContract.SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
								sources, null, 200);
					});
		}

		@Override
		public Search10ExtractContract.BasicBatch basicExtract(List<URI> urls,
				EvaluationRunner.DispatchControl control) {
			return dispatch(control, EvaluationRunner.Stage.BASIC_EXTRACT,
					EvaluationRunProtocol.Operation.BASIC_EXTRACT, () ->
							new Search10ExtractContract.BasicBatch(List.of(), urls.stream()
									.map(url -> new Search10ExtractContract.ProviderFailure(url,
											Search10ExtractContract.FailureKind.TIMEOUT, null))
									.toList()));
		}

		@Override
		public Search10ExtractContract.AdvancedReply advancedExtract(URI requested,
				EvaluationRunner.DispatchControl control) {
			this.advancedCalls++;
			return control.dispatch(EvaluationRunner.Stage.ADVANCED_EXTRACT,
					EvaluationRunProtocol.Operation.ADVANCED_EXTRACT,
					this.authority.operations().get(EvaluationRunProtocol.Operation.ADVANCED_EXTRACT),
					timeout -> EvaluationRunner.DispatchReply.success(
							Search10ExtractContract.AdvancedReply.success(
									new Search10ExtractContract.ProviderResult(requested, requested,
											null, null, "Example", this.content,
											Search10EvaluationContract.SourceCoverage.FULL)),
							Optional.of(new BigDecimal("1.1"))));
		}
	}

	@FunctionalInterface private interface CallableValue<T> { T get(); }

	private static final class FakeTime implements EvaluationRunner.RuntimeTime {
		private Instant now = RunnerTestFixtures.NOW;
		private long nanos;
		@Override public Instant now() { return this.now; }
		@Override public long nanoTime() { return this.nanos; }
		@Override public void await(Duration duration) { advance(duration); }
		void advance(Duration duration) {
			this.now = this.now.plus(duration);
			this.nanos += duration.toNanos();
		}
	}
}
