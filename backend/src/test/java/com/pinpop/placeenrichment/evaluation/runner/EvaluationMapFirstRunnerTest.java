package com.pinpop.placeenrichment.evaluation.runner;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.*;
import static org.assertj.core.api.Assertions.*;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter;
import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateProfile;
import com.pinpop.placeenrichment.evaluation.core.KakaoMapEvidence;
import com.pinpop.placeenrichment.evaluation.core.MapFirstEnrichmentContract;

import tools.jackson.databind.json.JsonMapper;

class EvaluationMapFirstRunnerTest {
	@TempDir Path temporary;
	static final String NAME = "예시식당 성수점";
	static final String WEB = NAME + " 메뉴 우동 9,000원. 주차 없음. 매일 11:00-20:00. 조용한 공간.";
	static final String MAP = "## 장소 기본정보\n" + NAME + "\n우동 9,000원\n주차 없음\n매일 11:00-20:00\n"
			+ "## 리뷰\n조용한 공간\n## 서비스 이용정보\n제외할 화면 안내";

	@Test void populatedMapUsesSearchSnippetsForKeywordsWithoutWebExtractOrThirdModel() {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var gateway = new Fake(approved);
		var run = run(approved, gateway);
		assertThat(run.status()).isEqualTo(EvaluationRunner.RunStatus.COMPLETE);
		assertThat(run.calls()).extracting(EvaluationRunner.CallRecord::stage).containsExactly(
				EvaluationRunner.Stage.MAP_EXTRACT, EvaluationRunner.Stage.MAP_FLASH,
				EvaluationRunner.Stage.SEARCH, EvaluationRunner.Stage.FLASH);
		var result = run.cases().getFirst();
		assertThat(result.terminal()).isEqualTo(CaseTerminal.USABLE);
		assertThat(result.mapFlow().initialMissing()).isEmpty();
		assertThat(result.acquisitions()).isNull();
		assertThat(gateway.requested).isEmpty();
		assertThat(result.validation().candidate().facts()).hasSize(5);
		var keyword = result.validation().candidate().facts().stream()
				.filter(fact -> fact.field() == Field.FEATURE_REVIEW).findFirst().orElseThrow();
		assertThat(keyword.evidence()).extracting(EvidenceLocator::sourceId)
				.containsExactly("web-1", KakaoMapEvidence.REVIEW_SOURCE);
		assertThat(run.cost().chargedUsd()).isEqualByComparingTo("0.4");
	}

	@Test void onlyWholeEmptyFieldsAreSupplementedAndMapValuesCannotBeOverwritten() {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var gateway = new Fake(approved);
		gateway.mapFields = Set.of(Field.MENU, Field.PARKING, Field.BUSINESS_HOURS);
		gateway.webFields = MapFirstEnrichmentContract.OBJECTIVE_FIELDS;
		var run = run(approved, gateway);
		assertThat(gateway.requested).containsExactly(Field.PRICE);
		assertThat(run.providerCalls()).isEqualTo(5);
		var result = run.cases().getFirst();
		assertThat(result.terminal()).isEqualTo(CaseTerminal.USABLE);
		assertThat(result.mapFlow().merge().ignoredLockedFacts()).isEqualTo(3);
		assertThat(result.validation().candidate().facts()).filteredOn(fact -> fact.field() == Field.MENU)
				.singleElement().satisfies(fact -> assertThat(fact.evidence().getFirst().sourceId())
						.isEqualTo(KakaoMapEvidence.BASIC_SOURCE));
		assertThat(result.validation().candidate().facts()).filteredOn(fact -> fact.field() == Field.PRICE)
				.singleElement().satisfies(fact -> assertThat(fact.evidence().getFirst().sourceId()).isEqualTo("web-1"));
	}

	@Test void exactRequestedMapDoesNotRequireBranchNameRepeatedInEveryBlock() {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var gateway = new Fake(approved);
		gateway.mapTitle = "예시식당";
		gateway.mapText = MAP.replace(NAME, "예시식당");
		gateway.webKeywordSource = KakaoMapEvidence.REVIEW_SOURCE;
		var run = run(approved, gateway);
		var result = run.cases().getFirst();
		assertThat(result.terminal()).isEqualTo(CaseTerminal.USABLE);
		assertThat(result.validation().rejections()).isEmpty();
		assertThat(result.validation().candidate().facts()).hasSize(5);
		assertThat(result.validation().candidate().facts()).filteredOn(fact -> fact.field() == Field.FEATURE_REVIEW)
				.singleElement().satisfies(fact -> assertThat(fact.evidence()).extracting(EvidenceLocator::sourceId)
						.containsExactly(KakaoMapEvidence.REVIEW_SOURCE));
	}

	@Test void mapPartialRejectionRemainsLoggedButValidSupplementCompletesFinalResult() {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var gateway = new Fake(approved); gateway.rejectMapPrice = true;
		gateway.webFields = Set.of(Field.PRICE);
		var run = run(approved, gateway);
		var result = run.cases().getFirst();
		assertThat(result.mapFlow().mapValidation().candidate().outcome()).isEqualTo(CandidateOutcome.PARTIAL);
		assertThat(result.mapFlow().mapValidation().rejections()).isNotEmpty();
		assertThat(result.mapFlow().initialMissing()).containsExactly(Field.PRICE);
		assertThat(result.terminal()).isEqualTo(CaseTerminal.USABLE);
		assertThat(result.validation().candidate().facts()).filteredOn(value -> value.field() == Field.PRICE)
				.singleElement().satisfies(value -> assertThat(value.evidence().getFirst().sourceId()).isEqualTo("web-1"));
		assertThat(run.providerCalls()).isEqualTo(5);
	}

	@ParameterizedTest @ValueSource(strings = {"shell", "fetch", "unrecognized"})
	void noUsableMapSkipsFirstModelAndUsesExistingWebFlow(String kind) {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var gateway = new Fake(approved); gateway.mapKind = kind;
		gateway.webFields = MapFirstEnrichmentContract.OBJECTIVE_FIELDS;
		var run = run(approved, gateway);
		assertThat(run.status()).isEqualTo(EvaluationRunner.RunStatus.COMPLETE);
		assertThat(run.providerCalls()).isEqualTo(4);
		assertThat(run.calls()).noneMatch(call -> call.stage() == EvaluationRunner.Stage.MAP_FLASH);
		assertThat(gateway.requested).containsExactlyInAnyOrderElementsOf(MapFirstEnrichmentContract.OBJECTIVE_FIELDS);
		assertThat(run.cases().getFirst().validation().candidate().facts()).hasSize(5);
		assertThat(run.cases().getFirst().mapFlow().capture().usable()).isFalse();
	}

	@Test void inputTooLargeStopsBeforeAnyMapModelOrSearchCall() {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var gateway = new Fake(approved); gateway.mapKind = "oversized";
		var run = run(approved, gateway);
		assertThat(run.providerCalls()).isEqualTo(1);
		assertThat(run.cases()).singleElement().satisfies(result -> {
			assertThat(result.terminalReason()).isEqualTo("map_input_limit");
			assertThat(result.validation().candidate().outcome()).isEqualTo(CandidateOutcome.INPUT_LIMIT);
		});
	}

	@Test void failedSearchPreservesMapFactsAndEvaluatesFinalCompleteness() {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var gateway = new Fake(approved); gateway.searchFails = true;
		var run = run(approved, gateway);
		assertThat(run.providerCalls()).isEqualTo(3);
		assertThat(run.cases().getFirst().terminal()).isEqualTo(CaseTerminal.USABLE);
		assertThat(run.cases().getFirst().validation().candidate().facts()).hasSize(5);
		assertThat(run.cases().getFirst().terminalReason()).isEqualTo(CandidateExtractionOutcome.USABLE.code());
		assertThat(run.cases().getFirst().mapFlow().diagnostic().status())
				.isEqualTo(MapFirstEnrichmentContract.DiagnosticStatus.RESPONSE_QUERY_MISSING);
	}

	@ParameterizedTest @ValueSource(strings = {"INPUT_LIMIT", "PROVIDER_FAILURE"})
	void failedWebModelPreservesMapAndDoesNotInvokeOutputRecovery(String outcome) {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var gateway = new Fake(approved); gateway.webFailure = CandidateOutcome.valueOf(outcome);
		var run = run(approved, gateway);
		assertThat(run.providerCalls()).isEqualTo(4);
		assertThat(run.cases().getFirst().terminal()).isEqualTo(outcome.equals("INPUT_LIMIT")
				? CaseTerminal.STRUCTURE_FAILED : CaseTerminal.USABLE);
		assertThat(run.cases().getFirst().validation().candidate().facts()).hasSize(5);
		assertThat(run.cases().getFirst().stages().get(EvaluationRunner.Stage.FLASH).reason())
				.isEqualTo(outcome.equals("INPUT_LIMIT") ? "gemini_input_limit" : "gemini_http_rejected");
	}

	@Test void blockedMapAccessDoesNotFallBackToSearch() {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var gateway = new Fake(approved); gateway.mapKind = "blocked";
		var run = run(approved, gateway);
		assertThat(run.status()).isEqualTo(EvaluationRunner.RunStatus.STOPPED);
		assertThat(run.providerCalls()).isEqualTo(1);
		assertThat(run.cases().getFirst().terminalReason()).isEqualTo("map_access_blocked");
	}

	@ParameterizedTest @ValueSource(strings = {"LOGIN_REQUIRED", "PRIVATE_CONTENT", "POLICY_BLOCKED", "CHALLENGE_REQUIRED"})
	void blockedWebSourceCannotBeRetriedOrReplacedWithItsSearchSnippet(String failure) {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var gateway = new Fake(approved);
		gateway.mapFields = Set.of(Field.MENU, Field.PARKING, Field.BUSINESS_HOURS);
		gateway.webAccessFailure = FailureKind.valueOf(failure);
		var run = run(approved, gateway);
		assertThat(run.providerCalls()).isEqualTo(4);
		assertThat(run.calls()).noneMatch(call -> call.stage() == EvaluationRunner.Stage.ADVANCED_EXTRACT
				|| call.stage() == EvaluationRunner.Stage.FLASH);
		var result = run.cases().getFirst();
		assertThat(result.terminal()).isEqualTo(CaseTerminal.INCOMPLETE);
		assertThat(result.terminalReason()).isEqualTo("all_sources_fetch_failed");
		assertThat(result.validation().candidate().facts()).hasSize(4);
		assertThat(result.acquisitions().usableEvidence()).isEmpty();
		assertThat(result.acquisitions().sources()).singleElement().satisfies(source ->
				assertThat(source.coverage()).isEqualTo(SourceCoverage.BLOCKED));
	}

	@Test void inputLimitDuringOutputRecoveryStopsRemainingGroupsAndKeepsMapFacts() {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var gateway = new Fake(approved);
		gateway.webOutputLimit = true; gateway.failRecoveryInput = true;
		var run = run(approved, gateway);
		assertThat(run.providerCalls()).isEqualTo(5);
		assertThat(run.cases().getFirst().terminal()).isEqualTo(CaseTerminal.STRUCTURE_FAILED);
		assertThat(run.cases().getFirst().validation().candidate().facts()).hasSize(5);
		assertThat(run.cases().getFirst().stages().get(EvaluationRunner.Stage.FLASH).reason())
				.isEqualTo("gemini_input_limit");
	}

	@Test void bothOutputLimitsUseOnlyTheExistingThreeRecoveryGroupsPerStage() {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var gateway = new Fake(approved); gateway.mapOutputLimit = true; gateway.webOutputLimit = true;
		var run = run(approved, gateway);
		assertThat(run.providerCalls()).isEqualTo(10);
		assertThat(run.calls().stream().filter(call -> call.operation() == EvaluationRunProtocol.Operation.FLASH))
				.hasSize(8);
		assertThat(run.cases().getFirst().stages().get(EvaluationRunner.Stage.MAP_FLASH).calls()).isEqualTo(4);
		assertThat(run.cases().getFirst().stages().get(EvaluationRunner.Stage.FLASH).calls()).isEqualTo(4);
	}

	@Test void webCannotUseMapReviewForObjectiveFieldsAndRawQuoteChecksStillApply() {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var capture = KakaoMapEvidence.capture("123456", mapReply(MAP));
		var fact = new CandidateFact("wrong", Field.PRICE, "우동 9,000원",
				List.of(new EvidenceLocator(KakaoMapEvidence.REVIEW_SOURCE, "조용한 공간")));
		var raw = new Candidate(Arm.C, CandidateOutcome.SUCCESS, List.of(fact), 1);
		var target = new TargetProfile(approved.corpus().cases().getFirst().target(), "성수점");
		var validation = EvaluationMapFirstSupport.validateWeb(target,
				capture, raw, EvaluationMapFirstSupport.mapViews(target, capture));
		assertThat(validation.candidate().facts()).isEmpty();
		assertThat(validation.rejections()).extracting(MechanicalRejection::reason)
				.containsExactly("MAP_BLOCK_EVIDENCE_REJECTED");
	}

	@Test void branchlessWebProjectionDoesNotCombineSchedulesFromDifferentBranches() {
		var target = new TargetProfile(new Target("예시식당", "서울 예시로 1", null, "음식점", RunnerTestFixtures.NOW), null);
		var sources = List.of(new SearchSource(new SourceDocument("east", URI.create("https://example.com/east"),
				"예시식당 성수점", "예시식당 성수점 영업시간 09:00-18:00", "2026-09-24", 0),
				PageKind.DETAIL, SourceTier.OTHER, SourceCoverage.FULL, new ExplicitIdentity("예시식당 성수점", "성수점", null)),
				new SearchSource(new SourceDocument("west", URI.create("https://example.com/west"),
						"예시식당 강남점", "예시식당 강남점 영업시간 10:00-20:00", "2026-09-24", 1),
						PageKind.DETAIL, SourceTier.OTHER, SourceCoverage.FULL, new ExplicitIdentity("예시식당 강남점", "강남점", null)));
		var candidate = new Candidate(Arm.C, CandidateOutcome.SUCCESS, List.of(new CandidateFact("mixed-hours",
				Field.BUSINESS_HOURS, "09:00-20:00", List.of(new EvidenceLocator("east", "09:00-18:00"),
						new EvidenceLocator("west", "10:00-20:00")))), 1);
		var capture = KakaoMapEvidence.capture("123456", new BasicBatch(List.of(), List.of()));
		var validation = EvaluationMapFirstSupport.validateWeb(target, capture, candidate,
				EvaluationMapFirstSupport.snippetViews(sources));
		assertThat(validation.rejections()).extracting(MechanicalRejection::reason)
				.containsExactly("CROSS_BRANCH_EVIDENCE");
	}

	@Test void generatedReportAndPrivateBundleSeparateRawDiagnosticsAndSupportCleanup() throws Exception {
		Path report = Files.createDirectory(temporary.resolve("report"));
		Path review = Files.createDirectory(temporary.resolve("review"));
		var approved = RunnerTestFixtures.mapFirst(report, review);
		var bundle = EvaluationEvidenceReviewBundle.create(approved, Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		var gateway = new Fake(approved);
		var run = new EvaluationRunner(new Time()).run(approved, gateway, bundle);
		var receipt = bundle.finish();
		var written = EvaluationReport.write(approved, run, receipt);
		String privateJson = Files.readString(review.resolve("case-case-1.json"));
		assertThat(privateJson).contains(NAME, "kakao-map-review", "initialMissingFields", "keywordOnly", "request-private-123", "FINAL_DECISION")
				.doesNotContain("제외할 화면 안내", "tavily-secret", "gemini-secret");
		String durable = Files.readString(written.json());
		assertThat(durable).contains(EvaluationReport.MAP_FIRST_VERSION, "completenessOrCorrectnessVerified", "MANUAL_REVIEW_NOT_COMPLETED")
				.doesNotContain(NAME, "request-private-123", "https://", "조용한 공간");
		var json = JsonMapper.builder().build().readTree(durable);
		assertThat(json.path("cases").get(0).path("mapFirst").path("webExtractSkipped").booleanValue()).isTrue();
		assertThat(json.path("aggregate").path("lossAndAccuracy").path("collection").path("denominator").longValue()).isZero();
		assertThat(Files.readString(written.human())).contains("지도", "키워드", "USD");
		EvaluationEvidenceReviewBundle.cleanup(review, temporary.resolve("cleanup.json"), false,
				Clock.fixed(RunnerTestFixtures.NOW.plus(Duration.ofHours(2)), ZoneOffset.UTC), "pilot-1", approved.record().authority().evidenceReview());
		try (var paths = Files.list(review)) { assertThat(paths.toList()).isEmpty(); }
	}

	private static EvaluationRunner.RunResult run(EvaluationExecutionGate.ApprovedRun approved, Fake gateway) {
		return new EvaluationRunner(new Time()).run(approved, gateway, EvaluationRunner.EvidenceReviewBundle.none());
	}
	private static BasicBatch mapReply(String text) {
		return mapReply(NAME, text);
	}
	private static BasicBatch mapReply(String title, String text) {
		URI url = KakaoMapEvidence.placeUrl("123456");
		return new BasicBatch(List.of(new ProviderResult(url, url, null, null, title, text, SourceCoverage.FULL)), List.of());
	}
	static final class Time implements EvaluationRunner.RuntimeTime {
		private Instant now = RunnerTestFixtures.NOW;
		@Override public Instant now() { return now; }
		@Override public long nanoTime() { return Duration.between(RunnerTestFixtures.NOW, now).toNanos(); }
		@Override public void await(Duration value) { now = now.plus(value); }
	}
	private static class Fake implements EvaluationRunner.Gateway {
		final EvaluationExecutionGate.ApprovedRun approved;
		String mapKind = "full";
		String mapTitle = NAME, mapText = MAP, webKeywordSource = "web-1";
		Set<Field> mapFields = MapFirstEnrichmentContract.OBJECTIVE_FIELDS;
		Set<Field> webFields = Set.of();
		Set<Field> requested;
		boolean searchFails, mapOutputLimit, webOutputLimit, failRecoveryInput, rejectMapPrice;
		FailureKind webAccessFailure;
		CandidateOutcome webFailure;
		Fake(EvaluationExecutionGate.ApprovedRun approved) { this.approved = approved; }
		@Override public BasicBatch mapExtract(String placeId, EvaluationRunner.DispatchControl control) {
			assertThat(placeId).isEqualTo("123456");
			return dispatch(control, EvaluationRunner.Stage.MAP_EXTRACT, EvaluationRunProtocol.Operation.MAP_EXTRACT, () -> {
				URI url = KakaoMapEvidence.placeUrl(placeId);
				if (mapKind.equals("fetch") || mapKind.equals("blocked")) return new BasicBatch(List.of(), List.of(
						new ProviderFailure(url, mapKind.equals("blocked") ? FailureKind.POLICY_BLOCKED : FailureKind.PROVIDER_ERROR, null)));
				return mapReply(mapTitle, switch (mapKind) {
					case "shell" -> "## 카카오맵 본문\n검색\n## 서비스 이용정보\n고객센터";
					case "unrecognized" -> "알 수 없는 페이지 " + NAME;
					case "oversized" -> "## 장소 기본정보\n" + "x".repeat(INPUT_BYTE_CAP
							- "## 장소 기본정보\n".getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
					default -> mapText;
				});
			});
		}
		@Override public EvaluationCandidateAdapter.ModelResponse mapFlash(EvaluationCandidateAdapter.Invocation invocation,
				EvaluationRunner.DispatchControl control) {
			assertThat(invocation.inputText()).contains(NAME).doesNotContain("제외할 화면 안내");
			return dispatch(control, EvaluationRunner.Stage.MAP_FLASH, EvaluationRunProtocol.Operation.FLASH,
					() -> model(invocation, true));
		}
		@Override public SearchAcquisition search(TargetProfile target, EvaluationRunner.DispatchControl control) {
			throw new AssertionError("map-first must use its versioned Search request");
		}
		@Override public EvaluationRunner.SearchExchange search(TargetProfile target, Set<Field> missing,
				EvaluationRunner.DispatchControl control) {
			requested = missing;
			var acquisition = dispatch(control, EvaluationRunner.Stage.SEARCH, EvaluationRunProtocol.Operation.SEARCH,
					() -> searchFails ? SearchAcquisition.failed(SearchFailureReason.PROVIDER_ERROR) : new SearchAcquisition(
							SearchAcquisitionOutcome.SEARCH_SUCCEEDED, List.of(new SearchSource(new SourceDocument("web-1",
									URI.create("https://example.com/store"), NAME, WEB, "2026-09-24", 0), PageKind.DETAIL,
									SourceTier.OTHER, SourceCoverage.FULL, ExplicitIdentity.none())), null, 100));
			var request = MapFirstEnrichmentContract.searchRequest(target.target(), missing);
			return new EvaluationRunner.SearchExchange(acquisition, new MapFirstEnrichmentContract.SearchDiagnostic(
					request, searchFails ? null : (String) request.get("query"), "request-private-123"));
		}
		@Override public BasicBatch basicExtract(List<URI> urls, EvaluationRunner.DispatchControl control) {
			assertThat(requested).isNotEmpty();
			return dispatch(control, EvaluationRunner.Stage.BASIC_EXTRACT, EvaluationRunProtocol.Operation.BASIC_EXTRACT,
					() -> webAccessFailure == null ? new BasicBatch(List.of(new ProviderResult(urls.getFirst(), urls.getFirst(), null, null, NAME, WEB,
							SourceCoverage.FULL)), List.of()) : new BasicBatch(List.of(),
							List.of(new ProviderFailure(urls.getFirst(), webAccessFailure, null))));
		}
		@Override public AdvancedReply advancedExtract(URI url, EvaluationRunner.DispatchControl control) {
			throw new AssertionError("web Advanced fallback not expected");
		}
		@Override public EvaluationCandidateAdapter.ModelResponse flash(EvaluationCandidateAdapter.Invocation invocation,
				EvaluationRunner.DispatchControl control) {
			assertThat(invocation.inputText()).contains("WEB", "missingFields", "web-1");
			if (failRecoveryInput && invocation.group() != EvaluationCandidateProfile.Group.PRIMARY)
				webFailure = CandidateOutcome.INPUT_LIMIT;
			if (webFailure != null) {
				control.dispatch(EvaluationRunner.Stage.FLASH, EvaluationRunProtocol.Operation.FLASH,
						approved.record().authority().operations().get(EvaluationRunProtocol.Operation.FLASH), timeout ->
								new EvaluationRunner.DispatchReply<>(false, Optional.of(new BigDecimal("0.1")),
										EvaluationRunner.CallTerminal.PROVIDER_FAILURE,
										webFailure == CandidateOutcome.INPUT_LIMIT ? "gemini_input_limit" : "gemini_http_rejected"));
				throw new EvaluationCandidateAdapter.TransportFailure(webFailure);
			}
			return dispatch(control, EvaluationRunner.Stage.FLASH, EvaluationRunProtocol.Operation.FLASH, () -> model(invocation, false));
		}
		private EvaluationCandidateAdapter.ModelResponse model(EvaluationCandidateAdapter.Invocation invocation, boolean map) {
			if ((map ? mapOutputLimit : webOutputLimit) && invocation.group() == EvaluationCandidateProfile.Group.PRIMARY)
				return new EvaluationCandidateAdapter.ModelResponse(FinishReason.MAX_TOKENS, "partial");
			List<Object> facts = new ArrayList<>();
			for (Field field : (map ? mapFields : webFields).stream().sorted().toList()) if (invocation.group().allowedFields().contains(field)) {
				String value = switch (field) {
					case MENU -> "우동"; case PRICE -> "우동 9,000원"; case PARKING -> "주차 없음";
					case BUSINESS_HOURS -> "매일 11:00-20:00"; default -> throw new AssertionError();
				};
				facts.add(java.util.Map.of("field", field.name(), "value", value, "evidence", List.of(java.util.Map.of(
						"sourceId", map ? KakaoMapEvidence.BASIC_SOURCE : "web-1", "quote", map && rejectMapPrice && field == Field.PRICE
								? "우동 90,000원" : field == Field.MENU ? "우동 9,000원" : value))));
			}
			if (invocation.group().allowedFields().contains(Field.FEATURE_REVIEW)) facts.add(java.util.Map.of(
					"field", "FEATURE_REVIEW", "value", "조용한 공간", "evidence", List.of(java.util.Map.of(
							"sourceId", map ? KakaoMapEvidence.REVIEW_SOURCE : webKeywordSource, "quote", "조용한 공간"))));
			var body = new java.util.LinkedHashMap<String, Object>(); body.put("facts", facts);
			if (!map && invocation.group().allowedFields().contains(Field.FEATURE_REVIEW)) {
				var context = JsonMapper.builder().build().readTree(invocation.inputText().substring(invocation.inputText().indexOf('{')));
				List<String> ids = new ArrayList<>();
				for (var fact : context.path("mapFirst").path("mapFacts")) if ("FEATURE_REVIEW".equals(fact.path("field").stringValue()))
					ids.add(fact.path("factId").stringValue());
				if (!ids.isEmpty()) body.put("keywordMerges", List.of(java.util.Map.of("outputValue", "조용한 공간", "inputFactIds", ids)));
			}
			return new EvaluationCandidateAdapter.ModelResponse(FinishReason.STOP, JsonMapper.builder().build().writeValueAsString(body));
		}
		private <T> T dispatch(EvaluationRunner.DispatchControl control, EvaluationRunner.Stage stage,
				EvaluationRunProtocol.Operation operation, Supplier<T> value) {
			return control.dispatch(stage, operation, approved.record().authority().operations().get(operation), timeout ->
					EvaluationRunner.DispatchReply.success(value.get(), Optional.of(new BigDecimal("0.1"))));
		}
	}
}
