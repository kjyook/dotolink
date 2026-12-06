package com.pinpop.placeenrichment.evaluation.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateProfile;
import com.pinpop.placeenrichment.evaluation.core.EvaluationContract;
import com.pinpop.placeenrichment.evaluation.core.EvaluationContract.Target;
import com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract;
import com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract;

class EvaluationLiveGatewayTest {

	@Test
	void searchPreservesValidDateAndScoreAndUnknownMetadataDoesNotDiscardSources() {
		var target = new Search10EvaluationContract.TargetProfile(new Target("성수일미락",
				"서울 성동구", null, "식당", Instant.parse("2026-09-25T00:00:00Z")), null);
		byte[] body = ("""
				{"results":[
				{"title":"성수 일미락","url":"https://a.example/store","content":"성수 일미락 메뉴",
				 "published_date":"Thu, 24 Sep 2026 10:00:00 GMT","score":0.83},
				{"title":"성수 일미락","url":"https://b.example/store","content":"성수 일미락 메뉴",
				 "published_date":null,"score":-0.2},
				{"title":"성수 일미락","url":"https://c.example/store","content":"성수 일미락 메뉴",
				 "published_date":99,"score":1.1},
				{"title":"성수 일미락","url":"https://d.example/store","content":"성수 일미락 메뉴",
				 "published_date":"%s","score":"bad"}]}""".formatted("x".repeat(100)))
				.getBytes(StandardCharsets.UTF_8);
		var mapped = EvaluationLiveSearchMapper.parse(body, target);
		assertThat(mapped.sources()).hasSize(4);
		assertThat(mapped.sources().getFirst().document().publishedDate()).isEqualTo("Thu, 24 Sep 2026 10:00:00 GMT");
		assertThat(mapped.sources().getFirst().document().relevanceScore()).isEqualByComparingTo("0.83");
		assertThat(mapped.sources().subList(1, 4)).allSatisfy(source -> {
			assertThat(source.document().publishedDate()).isNull();
			assertThat(source.document().relevanceScore()).isNull();
		});
		assertThat(mapped.sources()).extracting(source -> source.document().providerOrder()).containsExactly(0, 1, 2, 3);
	}

	@Test
	void spacedKoreanStoreTitleFromSearchReachesTheExtractSelectionPlan() {
		var target = new Search10EvaluationContract.TargetProfile(new Target(
				"성수일미락", "서울 성동구", null, "식당",
				Instant.parse("2026-09-24T00:00:00Z")), null);
		byte[] body = """
				{"results":[
				{"title":"성수 일미락","url":"https://ilmilak.example/store",
				 "raw_content":"성수 일미락 메뉴 6,000원"},
				{"title":"다른 식당 성수점","url":"https://other.example/store",
				 "raw_content":"다른 식당 성수점 메뉴 7,000원"}
				]}
				""".getBytes(StandardCharsets.UTF_8);
		var mapped = EvaluationLiveSearchMapper.parse(body, target);
		var plan = new Search10EvaluationContract.Planner().plan(target,
				new Search10EvaluationContract.SearchAcquisition(
						Search10EvaluationContract.SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
						mapped.sources(), null, 100));

		assertThat(mapped.sources().getFirst().pageKind())
				.isEqualTo(Search10EvaluationContract.PageKind.DETAIL);
		assertThat(plan.sourceSelection().selected()).extracting(source ->
					source.document().url()).containsExactly(URI.create("https://ilmilak.example/store"));
		assertThat(plan.downstreamCalls().extractUrlCalls()).isEqualTo(1);
	}

	@ParameterizedTest
	@CsvSource({"login required after timeout,LOGIN_REQUIRED",
			"private content with rate limit,PRIVATE_CONTENT",
			"policy_blocked with 429,POLICY_BLOCKED",
			"challenge required after timeout,CHALLENGE_REQUIRED"})
	void explicitAccessErrorsTakePriorityInPerSourceAndHttpErrorResponses(String error,
			Search10ExtractContract.FailureKind expected) {
		assertThat(EvaluationLiveGateway.classifyError(error)).isEqualTo(expected);
		String perSource = "{\"results\":[],\"failed_results\":[{\"url\":\"https://example.test/cafe\","
				+ "\"error\":\"" + error + "\"}]}";
		assertThat(EvaluationLiveGateway.parseExtract(perSource.getBytes(StandardCharsets.UTF_8),
				java.util.List.of(URI.create("https://example.test/cafe")))
				.batch().failedResults().getFirst().kind()).isEqualTo(expected);
		for (String body : java.util.List.of("{\"error\":\"" + error + "\"}",
				"{\"error\":{\"message\":\"" + error + "\"}}", "{\"detail\":\"" + error + "\"}")) {
			assertThat(EvaluationLiveGateway.extractHttpFailure(403, body.getBytes(StandardCharsets.UTF_8)))
					.isEqualTo(expected);
		}
	}

	@Test
	void genericHttpRejectionAndTransientErrorsDoNotBecomeAccessBlocks() {
		assertThat(EvaluationLiveGateway.extractHttpFailure(403,
				"{\"error\":\"invalid API key\"}".getBytes(StandardCharsets.UTF_8)))
				.isEqualTo(Search10ExtractContract.FailureKind.PROVIDER_ERROR);
		assertThat(EvaluationLiveGateway.extractHttpFailure(429, new byte[0]))
				.isEqualTo(Search10ExtractContract.FailureKind.RATE_LIMIT);
		assertThat(EvaluationLiveGateway.extractHttpFailure(503, new byte[0]))
				.isEqualTo(Search10ExtractContract.FailureKind.SERVER_ERROR);
		assertThat(EvaluationLiveGateway.classifyError("timeout"))
				.isEqualTo(Search10ExtractContract.FailureKind.TIMEOUT);
		assertThat(EvaluationLiveGateway.classifyError("rate limited"))
				.isEqualTo(Search10ExtractContract.FailureKind.RATE_LIMIT);
	}

	@Test
	void everyLiveOperationHasOneCanonicalHttpsBindingAndExactModelIdentity() {
		for (EvaluationRunProtocol.Operation operation : EvaluationRunProtocol.Operation.values()) {
			EvaluationRunProtocol.OperationBinding value = EvaluationRunProtocol.expectedBinding(
					operation, Duration.ofSeconds(30), BigDecimal.ONE);
			assertThat(value.endpoint().getScheme()).isEqualTo("https");
			assertThat(value.endpoint().getRawQuery()).isNull();
		}
		assertThat(EvaluationRunProtocol.expectedBinding(EvaluationRunProtocol.Operation.FLASH,
				Duration.ofSeconds(30), BigDecimal.ONE).identity())
				.isEqualTo(EvaluationCandidateProfile.MODEL_ID);
		assertThat(EvaluationRunProtocol.Operation.values()).hasSize(5);
	}

	@Test
	void liveGatewayContainsNoResearchApiOrProductionAAdapter() throws Exception {
		String source = Files.readString(repository().resolve(
				"backend/src/test/java/com/pinpop/placeenrichment/evaluation/runner/"
				+ "EvaluationLiveGateway.java"));

		assertThat(source).doesNotContain("/research", "TavilyStructuredResearchAdapter",
				"EvaluationControlAAdapter", "ResearchSubmissionPort", "Operation.JUDGE",
				"Search10SingleCandidateJudge", "gemini-3.1-pro", "proInputUsd");
		assertThat(source).contains("Operation.SEARCH", "Operation.BASIC_EXTRACT",
				"Operation.ADVANCED_EXTRACT", "Operation.FLASH");
	}

	@Test
	void stalledResponseBodyIsCancelledAtTheDispatchBound() {
		BlockingInputStream input = new BlockingInputStream();
		long started = System.nanoTime();

		assertThatThrownBy(() -> EvaluationLiveGateway.bounded(input, 64,
				Duration.ofMillis(25)))
				.isInstanceOf(EvaluationRunner.TransportTimedOut.class);

		assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(1));
		assertThat(input.closed).isTrue();
	}

	@Test
	void providerTimeoutRemainsRetryEligibleForAdvancedExtract() {
		var failure = EvaluationLiveGateway.dispatchFailure(
				new EvaluationRunner.ProviderCallFailure("provider_timeout"));

		assertThat(failure).isEqualTo(Search10ExtractContract.FailureKind.TIMEOUT);
		assertThat(new Search10ExtractContract.ProviderFailure(
				URI.create("https://example.com/store"), failure, null)
				.retryEligible()).isTrue();
		assertThat(EvaluationLiveGateway.dispatchFailure(
				new EvaluationRunner.ProviderCallFailure("transport_failure")))
				.isEqualTo(Search10ExtractContract.FailureKind.PROVIDER_ERROR);
	}

	@Test
	void retryAfterAcceptsDeltaSecondsAndHttpDateWithoutRetryingEarly() {
		Instant now = RunnerTestFixtures.NOW;
		String httpDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(
				ZonedDateTime.ofInstant(now.plusSeconds(90), ZoneOffset.UTC));

		assertThat(EvaluationLiveGateway.retryAfter("120", now))
				.isEqualTo(Duration.ofSeconds(120));
		assertThat(EvaluationLiveGateway.retryAfter(httpDate, now))
				.isEqualTo(Duration.ofSeconds(90));
		assertThat(EvaluationLiveGateway.retryAfter(DateTimeFormatter.RFC_1123_DATE_TIME.format(
				ZonedDateTime.ofInstant(now.minusSeconds(1), ZoneOffset.UTC)), now))
				.isEqualTo(Duration.ZERO);
		assertThat(EvaluationLiveGateway.retryAfter("not-a-retry-date", now)).isNull();
	}

	@Test
	void liveSearchMappingPreservesListWrongBranchAndOfficialPrioritySignals() {
		Search10EvaluationContract.TargetProfile target = new Search10EvaluationContract.TargetProfile(
				new Target("Example Cafe Central", "1 Example-ro", null, "Cafe",
						Instant.parse("2026-09-24T00:00:00Z")), "Central");
		String body = """
				{
				  "usage":{"credits":1},
				  "results":[
				    {"title":"Top 10 cafes including Example Cafe Central","url":"https://guide.test/list/cafes","raw_content":"Example Cafe Central 1 Example-ro 메뉴 가격 외 여러 카페"},
				    {"title":"Example Cafe West","url":"https://brand.test/west","raw_content":"Example Cafe West 9 West-ro 메뉴 9,000원"},
				    {"title":"Example Cafe Central 공식","url":"https://brand.test/central","raw_content":"Example Cafe Central 1 Example-ro 메뉴 5,000원"},
				    {"title":"Example Cafe Central review","url":"https://blog.naver.com/review/1","content":"Example Cafe Central 1 Example-ro 메뉴 5,000원"}
				  ]
				}
				""";

		EvaluationLiveSearchMapper.MappedSearch mapped = EvaluationLiveSearchMapper.parse(
				body.getBytes(StandardCharsets.UTF_8), target);

		assertThat(mapped.credits()).isEqualByComparingTo("1");
		assertThat(mapped.sources()).extracting(Search10EvaluationContract.SearchSource::pageKind)
				.containsExactly(Search10EvaluationContract.PageKind.LIST,
						Search10EvaluationContract.PageKind.DETAIL,
						Search10EvaluationContract.PageKind.DETAIL,
						Search10EvaluationContract.PageKind.DETAIL);
		assertThat(mapped.sources().get(1).explicitIdentity().branchName()).isEqualTo("West");
		assertThat(mapped.sources().get(2).tier())
				.isEqualTo(Search10EvaluationContract.SourceTier.OFFICIAL_STORE);
		assertThat(mapped.sources().get(3).tier())
				.isEqualTo(Search10EvaluationContract.SourceTier.EDITORIAL);
		assertThat(mapped.sources().get(2).searchCoverage())
				.isEqualTo(Search10EvaluationContract.SourceCoverage.FULL);
		assertThat(mapped.sources().get(3).searchCoverage())
				.isEqualTo(Search10EvaluationContract.SourceCoverage.PARTIAL);

		Search10EvaluationContract.TargetSelection selection =
				new Search10EvaluationContract.ExactTargetSelector().identify(target,
						mapped.sources().subList(0, 2));
		assertThat(selection.outcome())
				.isEqualTo(Search10EvaluationContract.TargetSelectionOutcome.NAME_MATCHED);
		assertThat(selection.exactCandidates()).singleElement().satisfies(source ->
				assertThat(Search10EvaluationContract.branchRelation(target, source))
						.isEqualTo(Search10EvaluationContract.BranchRelation.OTHER_BRANCH_REFERENCE));
		assertThat(selection.excluded()).extracting(Search10EvaluationContract.ExcludedSource::reason)
				.containsExactly(Search10EvaluationContract.ExclusionReason.LIST_PAGE);

		Search10EvaluationContract.PipelinePlan plan = new Search10EvaluationContract.Planner().plan(
				target, new Search10EvaluationContract.SearchAcquisition(
						Search10EvaluationContract.SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
						mapped.sources(), null, body.getBytes(StandardCharsets.UTF_8).length));
		assertThat(plan.sourceSelection().selected()).extracting(
				value -> value.document().url().toString())
				.startsWith("https://brand.test/central");
	}

	@Test
	void branchlessKoreanTargetAcceptsCompactBranchTitleWithoutFieldKeywords() {
		Search10EvaluationContract.TargetProfile target =
				new Search10EvaluationContract.TargetProfile(new Target(
						"스타벅스", "1 Example-ro", null, "Cafe",
						Instant.parse("2026-09-24T00:00:00Z")), null);
		byte[] body = """
				{"usage":{"credits":1},"results":[
				  {"title":"스타벅스강남점","url":"https://example.test/store",
				   "raw_content":"스타벅스강남점에 오신 것을 환영합니다."}
				]}
				""".getBytes(StandardCharsets.UTF_8);

		EvaluationLiveSearchMapper.MappedSearch mapped =
				EvaluationLiveSearchMapper.parse(body, target);
		Search10EvaluationContract.PipelinePlan plan =
				new Search10EvaluationContract.Planner().plan(target,
						new Search10EvaluationContract.SearchAcquisition(
								Search10EvaluationContract.SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
								mapped.sources(), null, body.length));

		assertThat(mapped.sources().getFirst().pageKind())
				.isEqualTo(Search10EvaluationContract.PageKind.DETAIL);
		assertThat(mapped.sources().getFirst().explicitIdentity().branchName())
				.isEqualTo("강남점");
		assertThat(plan.sourceSelection().selected()).hasSize(1);
	}

	@Test
	void genericAndAddressTitlesDoNotOverrideFullTargetInBody() {
		Search10EvaluationContract.TargetProfile target = new Search10EvaluationContract.TargetProfile(
				new Target("Example Cafe Central", "1 Example-ro", null, "Cafe",
						Instant.parse("2026-09-24T00:00:00Z")), "Central");
		byte[] body = """
				{"usage":{"credits":1},"results":[
				  {"title":"Example Cafe Home","url":"https://example.test/home",
				   "raw_content":"Example Cafe Central Menu A 5,000원"},
				  {"title":"Example Cafe West","url":"https://example.test/west",
				   "raw_content":"Example Cafe West Menu B. Example Cafe Central is nearby."},
				  {"title":"Example Cafe 9 West-ro","url":"https://example.test/address",
				   "raw_content":"Example Cafe Central Menu C 7,000원"},
				  {"title":"Example Cafe 9A West-ro","url":"https://example.test/address-9a",
				   "raw_content":"Example Cafe Central Menu D 8,000원"},
				  {"title":"Example Cafe 강남대로","url":"https://example.test/address-road",
				   "raw_content":"Example Cafe Central Menu E 9,000원"}
				]}
				""".getBytes(StandardCharsets.UTF_8);

		EvaluationLiveSearchMapper.MappedSearch mapped =
				EvaluationLiveSearchMapper.parse(body, target);

		assertThat(Search10EvaluationContract.branchRelation(target, mapped.sources().get(0)))
				.isEqualTo(Search10EvaluationContract.BranchRelation.SAME_BRANCH);
		assertThat(Search10EvaluationContract.branchRelation(target, mapped.sources().get(1)))
				.isEqualTo(Search10EvaluationContract.BranchRelation.OTHER_BRANCH_REFERENCE);
		assertThat(mapped.sources().get(2).explicitIdentity().branchName()).isEqualTo("Central");
		assertThat(Search10EvaluationContract.branchRelation(target, mapped.sources().get(2)))
				.isEqualTo(Search10EvaluationContract.BranchRelation.SAME_BRANCH);
		assertThat(Search10EvaluationContract.branchRelation(target, mapped.sources().get(3)))
				.isEqualTo(Search10EvaluationContract.BranchRelation.SAME_BRANCH);
		assertThat(Search10EvaluationContract.branchRelation(target, mapped.sources().get(4)))
				.isEqualTo(Search10EvaluationContract.BranchRelation.SAME_BRANCH);
	}

	@Test
	void otherStoreTitleCannotBecomeTargetThroughAnIncidentalBodyMention() {
		Search10EvaluationContract.TargetProfile target = new Search10EvaluationContract.TargetProfile(
				new Target("Example Cafe Central", "1 Example-ro", null, "Cafe",
						Instant.parse("2026-09-24T00:00:00Z")), "Central");
		byte[] body = """
				{"usage":{"credits":1},"results":[
				  {"title":"Other Cafe","url":"https://example.test/other",
				   "raw_content":"Other Cafe menu 6,000원. Example Cafe Central is nearby."},
				  {"title":"Other Cafe Menu","url":"https://example.test/other-menu",
				   "raw_content":"Other Cafe menu 6,000원. Example Cafe Central is nearby."},
				  {"title":"Other Cafe West Menu","url":"https://example.test/other-west",
				   "raw_content":"Other Cafe West menu 6,000원. Example Cafe Central is nearby."},
				  {"title":"Cafe","url":"https://example.test/generic",
				   "raw_content":"Example Cafe Central Menu A 5,000원"},
				  {"title":"Weekend notes","url":"https://example.test/review",
				   "raw_content":"Example Cafe Central Menu A 5,000원"}
				]}
				""".getBytes(StandardCharsets.UTF_8);

		EvaluationLiveSearchMapper.MappedSearch mapped =
				EvaluationLiveSearchMapper.parse(body, target);
		Search10EvaluationContract.TargetSelection selection =
				new Search10EvaluationContract.ExactTargetSelector().identify(target, mapped.sources());

		assertThat(mapped.sources().get(0).explicitIdentity().fullName()).isEqualTo("Other Cafe");
		assertThat(mapped.sources().get(1).explicitIdentity().fullName())
				.isEqualTo("Other Cafe Menu");
		assertThat(mapped.sources().get(2).explicitIdentity().fullName())
				.isEqualTo("Other Cafe West Menu");
		assertThat(selection.exactCandidates())
				.containsExactly(mapped.sources().get(3), mapped.sources().get(4));
		assertThat(selection.excluded()).containsExactlyElementsOf(
				java.util.stream.IntStream.range(0, 3).mapToObj(index ->
						new Search10EvaluationContract.ExcludedSource(
								mapped.sources().get(index).document().sourceId(),
								Search10EvaluationContract.ExclusionReason.EXPLICIT_OTHER_TARGET))
						.toList());
	}

	@Test
	void koreanSpacedBranchRemainsCompleteWhenSearchIdentifiesTheStore() {
		Search10EvaluationContract.TargetProfile target =
				new Search10EvaluationContract.TargetProfile(new Target(
						"싱카이 인천공항 제1여객터미널점", "1 Example-ro", null, "Restaurant",
						Instant.parse("2026-09-24T00:00:00Z")),
						"인천공항 제1여객터미널점");
		byte[] body = """
				{"usage":{"credits":1},"results":[
				  {"title":"싱카이 인천공항 제1여객터미널점","url":"https://example.test/t1",
				   "raw_content":"싱카이 인천공항 제1여객터미널점은 메뉴가 있습니다."},
				  {"title":"싱카이 인천공항 제2여객터미널점","url":"https://example.test/t2",
				   "raw_content":"싱카이 인천공항 제2여객터미널점은 메뉴가 있습니다."}
				]}
				""".getBytes(StandardCharsets.UTF_8);

		EvaluationLiveSearchMapper.MappedSearch mapped =
				EvaluationLiveSearchMapper.parse(body, target);
		assertThat(target.baseName()).isEqualTo("싱카이");
		assertThat(mapped.sources()).extracting(source -> source.explicitIdentity().branchName())
				.containsExactly("인천공항 제1여객터미널점", "인천공항 제2여객터미널점");
		assertThat(mapped.sources()).extracting(Search10EvaluationContract.SearchSource::pageKind)
				.containsExactly(Search10EvaluationContract.PageKind.DETAIL,
						Search10EvaluationContract.PageKind.DETAIL);
		assertThat(mapped.sources()).extracting(source ->
				Search10EvaluationContract.branchRelation(target, source))
				.containsExactly(Search10EvaluationContract.BranchRelation.SAME_BRANCH,
						Search10EvaluationContract.BranchRelation.OTHER_BRANCH_REFERENCE);
	}

	@Test
	void koreanReviewRatingTitleDoesNotTurnOneStoreIntoBranchList() {
		Search10EvaluationContract.TargetProfile target =
				new Search10EvaluationContract.TargetProfile(new Target(
						"블루보틀 강남점", "1 Example-ro", null, "Cafe",
						Instant.parse("2026-09-24T00:00:00Z")), "강남점");
		byte[] body = """
				{"usage":{"credits":1},"results":[
				  {"title":"블루보틀 후기 평점","url":"https://example.test/review",
				   "raw_content":"블루보틀 강남점에서 메뉴를 주문했습니다."},
				  {"title":"블루보틀 강남 평점","url":"https://example.test/rating",
				   "raw_content":"블루보틀 강남점에서 메뉴를 주문했습니다."},
				  {"title":"블루보틀 평점","url":"https://example.test/score",
				   "raw_content":"블루보틀 강남점에서 메뉴를 주문했습니다."},
				  {"title":"블루보틀 별점","url":"https://example.test/stars",
				   "raw_content":"블루보틀 강남점에서 메뉴를 주문했습니다."}
				]}
				""".getBytes(StandardCharsets.UTF_8);

		EvaluationLiveSearchMapper.MappedSearch mapped =
				EvaluationLiveSearchMapper.parse(body, target);
		assertThat(mapped.sources()).extracting(Search10EvaluationContract.SearchSource::pageKind)
				.containsExactly(Search10EvaluationContract.PageKind.DETAIL,
						Search10EvaluationContract.PageKind.DETAIL,
						Search10EvaluationContract.PageKind.DETAIL,
						Search10EvaluationContract.PageKind.DETAIL);
		assertThat(mapped.sources()).extracting(source -> source.explicitIdentity().branchName())
				.containsExactly("강남점", "강남점", "강남점", "강남점");
	}

	@Test
	void koreanHeadAndBranchWordsPreserveBranchlessTargetSourceProvenance() {
		Search10EvaluationContract.TargetProfile target =
				new Search10EvaluationContract.TargetProfile(new Target(
						"우래옥", "1 Example-ro", null, "Restaurant",
						Instant.parse("2026-09-24T00:00:00Z")), null);
		byte[] body = """
				{"usage":{"credits":1},"results":[
				  {"title":"우래옥 을지로 본점","url":"https://example.test/head",
				   "raw_content":"우래옥 을지로 본점의 메뉴가 있습니다."},
				  {"title":"우래옥 강남 지점","url":"https://example.test/branch",
				   "raw_content":"우래옥 강남 지점의 메뉴가 있습니다."}
				]}
				""".getBytes(StandardCharsets.UTF_8);

		EvaluationLiveSearchMapper.MappedSearch mapped =
				EvaluationLiveSearchMapper.parse(body, target);
		assertThat(mapped.sources()).extracting(source -> source.explicitIdentity().branchName())
				.containsExactly("을지로 본점", "강남 지점");
		assertThat(mapped.sources()).extracting(Search10EvaluationContract.SearchSource::pageKind)
				.containsExactly(Search10EvaluationContract.PageKind.DETAIL,
						Search10EvaluationContract.PageKind.DETAIL);
	}

	@Test
	void koreanBareOtherStoreTitleOverridesIncidentalTargetMention() {
		Search10EvaluationContract.TargetProfile target =
				new Search10EvaluationContract.TargetProfile(new Target(
						"블루보틀 강남점", "1 Example-ro", null, "Cafe",
						Instant.parse("2026-09-24T00:00:00Z")), "강남점");
		byte[] body = """
				{"usage":{"credits":1},"results":[
				  {"title":"스타벅스 강남점","url":"https://example.test/other",
				   "raw_content":"스타벅스 강남점 메뉴 6,000원. 근처에 블루보틀 강남점이 있습니다."},
				  {"title":"블루보틀 강남점","url":"https://example.test/target",
				   "raw_content":"블루보틀 강남점 메뉴 5,000원."},
				  {"title":"동네 산책 기록","url":"https://example.test/notes",
				   "raw_content":"블루보틀 강남점 메뉴 5,000원."}
				]}
				""".getBytes(StandardCharsets.UTF_8);

		EvaluationLiveSearchMapper.MappedSearch mapped =
				EvaluationLiveSearchMapper.parse(body, target);
		Search10EvaluationContract.TargetSelection selection =
				new Search10EvaluationContract.ExactTargetSelector().identify(target, mapped.sources());

		assertThat(selection.excluded()).containsExactly(
				new Search10EvaluationContract.ExcludedSource(
						mapped.sources().getFirst().document().sourceId(),
						Search10EvaluationContract.ExclusionReason.EXPLICIT_OTHER_TARGET));
		assertThat(selection.exactCandidates())
				.containsExactly(mapped.sources().get(1), mapped.sources().get(2));
	}

	@Test
	void branchlessTargetRetainsDifferentEnglishBranchNamesFromLiveSearchTitles() {
		Search10EvaluationContract.TargetProfile target =
				new Search10EvaluationContract.TargetProfile(new Target(
						"Example Cafe", "1 Example-ro", null, "Cafe",
						Instant.parse("2026-09-24T00:00:00Z")), null);
		byte[] body = """
				{"usage":{"credits":1},"results":[
				  {"title":"Example Cafe Central","url":"https://example.test/central",
				   "raw_content":"Example Cafe Central menu 5,000원"},
				  {"title":"Example Cafe West","url":"https://example.test/west",
				   "raw_content":"Example Cafe West parking available"}
				]}
				""".getBytes(StandardCharsets.UTF_8);

		EvaluationLiveSearchMapper.MappedSearch mapped =
				EvaluationLiveSearchMapper.parse(body, target);

		assertThat(mapped.sources()).extracting(source -> source.explicitIdentity().branchName())
				.containsExactly("Central", "West");
		assertThat(mapped.sources()).allSatisfy(source ->
				assertThat(Search10EvaluationContract.branchRelation(target, source))
						.isEqualTo(Search10EvaluationContract.BranchRelation
								.TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN));
		List<Search10ExtractContract.LayeredEvidence> evidence = mapped.sources().stream()
				.map(source -> new Search10ExtractContract.LayeredEvidence(
						source.document().sourceId(), source.document().url(), List.of(
								new Search10ExtractContract.EvidenceLayer(
										Search10ExtractContract.EvidenceLayerKind.SEARCH,
										source.document().title(), source.document().text(),
										source.document().publishedDate(),
										Search10EvaluationContract.SourceCoverage.FULL)), false))
				.toList();
		String centralId = mapped.sources().get(0).document().sourceId();
		String westId = mapped.sources().get(1).document().sourceId();
		EvaluationContract.Candidate mixed = new EvaluationContract.Candidate(
				EvaluationContract.Arm.C, EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(new EvaluationContract.CandidateFact("mixed",
						EvaluationContract.Field.FEATURE_REVIEW, "merged branches", List.of(
								new EvaluationContract.EvidenceLocator(centralId, "menu 5,000원"),
								new EvaluationContract.EvidenceLocator(westId,
										"parking available")))), 1);

		EvaluationContract.MechanicalValidation checked =
				Search10ExtractContract.validateCandidate(mixed, evidence,
						Set.of(centralId, westId), Map.of(centralId, "Central", westId, "West"));
		assertThat(checked.candidate().facts()).isEmpty();
		assertThat(checked.rejections()).extracting(
				EvaluationContract.MechanicalRejection::reason)
				.containsExactly("CROSS_BRANCH_EVIDENCE");
	}

	@Test
	void branchlessGenericPageExcludesMixedBranchFactsAndKeepsSingleBranchProvenance() {
		Search10EvaluationContract.TargetProfile target =
				new Search10EvaluationContract.TargetProfile(new Target(
						"Example Cafe", "1 Example-ro", null, "Cafe",
						Instant.parse("2026-09-24T00:00:00Z")), null);
		byte[] body = """
				{"usage":{"credits":1},"results":[
				  {"title":"Example Cafe Home","url":"https://example.test/mixed",
				   "page_kind":"detail",
				   "raw_content":"Example Cafe Central Menu A 5,000원. Example Cafe West Menu B 6,000원."},
				  {"title":"Example Cafe Home","url":"https://example.test/west",
				   "raw_content":"Example Cafe West Menu B 6,000원."},
				  {"title":"Example Cafe Central","url":"https://example.test/ordinary",
				   "raw_content":"Example Cafe offers parking. Example Cafe Central Menu C 7,000원."}
				]}
				""".getBytes(StandardCharsets.UTF_8);

		EvaluationLiveSearchMapper.MappedSearch mapped =
				EvaluationLiveSearchMapper.parse(body, target);
		Search10EvaluationContract.TargetSelection selected =
				new Search10EvaluationContract.ExactTargetSelector()
						.identify(target, mapped.sources());

		assertThat(mapped.sources().get(0).pageKind())
				.isEqualTo(Search10EvaluationContract.PageKind.LIST);
		assertThat(selected.excluded()).containsExactly(
				new Search10EvaluationContract.ExcludedSource(
						mapped.sources().get(0).document().sourceId(),
						Search10EvaluationContract.ExclusionReason.LIST_PAGE));
		assertThat(mapped.sources().get(1).explicitIdentity().branchName()).isEqualTo("West");
		assertThat(mapped.sources().get(2).pageKind())
				.isEqualTo(Search10EvaluationContract.PageKind.DETAIL);
		assertThat(selected.exactCandidates())
				.containsExactly(mapped.sources().get(1), mapped.sources().get(2));
	}

	@Test
	void koreanBranchParticlesStillExposeAMixedBranchSearchPage() {
		Search10EvaluationContract.TargetProfile target =
				new Search10EvaluationContract.TargetProfile(new Target(
						"스타벅스", "1 Example-ro", null, "Cafe",
						Instant.parse("2026-09-24T00:00:00Z")), null);
		byte[] body = """
				{"usage":{"credits":1},"results":[
				  {"title":"스타벅스 공식","url":"https://example.test/mixed",
				   "page_kind":"detail",
				   "raw_content":"스타벅스강남점으로 이동. 스타벅스서초점은 메뉴가 6,000원."}
				]}
				""".getBytes(StandardCharsets.UTF_8);

		EvaluationLiveSearchMapper.MappedSearch mapped =
				EvaluationLiveSearchMapper.parse(body, target);
		assertThat(mapped.sources().getFirst().pageKind())
				.isEqualTo(Search10EvaluationContract.PageKind.LIST);
		assertThat(new Search10EvaluationContract.ExactTargetSelector()
				.identify(target, mapped.sources()).excluded())
				.containsExactly(new Search10EvaluationContract.ExcludedSource(
						mapped.sources().getFirst().document().sourceId(),
						Search10EvaluationContract.ExclusionReason.LIST_PAGE));
	}

	@Test
	void koreanSingleBranchWithPostpositionRemainsASelectableSource() {
		Search10EvaluationContract.TargetProfile target =
				new Search10EvaluationContract.TargetProfile(new Target(
						"스타벅스", "1 Example-ro", null, "Cafe",
						Instant.parse("2026-09-24T00:00:00Z")), null);
		byte[] body = """
				{"usage":{"credits":1},"results":[
				  {"title":"스타벅스 공식","url":"https://example.test/central",
				   "page_kind":"detail",
				   "raw_content":"스타벅스강남점은 아메리카노 5,000원."}
				]}
				""".getBytes(StandardCharsets.UTF_8);

		EvaluationLiveSearchMapper.MappedSearch mapped =
				EvaluationLiveSearchMapper.parse(body, target);
		assertThat(mapped.sources()).hasSize(1);
		assertThat(mapped.sources().getFirst().explicitIdentity().branchName())
				.isEqualTo("강남점");
		assertThat(new Search10EvaluationContract.ExactTargetSelector()
				.identify(target, mapped.sources()).exactCandidates())
				.containsExactly(mapped.sources().getFirst());
	}

	@Test
	void nonemptySearchWithNoValidMembersIsMalformedRatherThanEmptySuccess() {
		Search10EvaluationContract.TargetProfile target = new Search10EvaluationContract.TargetProfile(
				new Target("Example Cafe Central", "1 Example-ro", null, "Cafe",
						Instant.parse("2026-09-24T00:00:00Z")), "Central");
		byte[] body = """
				{"usage":{"credits":1},"results":[
				  {"url":"https://example.test/one","content":""},
				  {"title":"missing URL and content"}
				]}
				""".getBytes(StandardCharsets.UTF_8);

		assertThatThrownBy(() -> EvaluationLiveSearchMapper.parse(body, target))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("all Search result members are invalid");
	}

	@Test
	void onlyStructuredProviderDeclaredTokenOverflowIsAnInputLimit() {
		byte[] declared = """
				{"error":{"code":400,"status":"INVALID_ARGUMENT",
				"message":"The input token count exceeds the maximum number of tokens."}}
				""".getBytes(StandardCharsets.UTF_8);
		byte[] generic = """
				{"error":{"code":400,"status":"INVALID_ARGUMENT",
				"message":"Request contains an unsupported model parameter."}}
				""".getBytes(StandardCharsets.UTF_8);

		assertThat(EvaluationLiveGateway.providerDeclaredGeminiInputLimit(400, declared)).isTrue();
		assertThat(EvaluationLiveGateway.providerDeclaredGeminiInputLimit(400, generic)).isFalse();
		assertThat(EvaluationLiveGateway.providerDeclaredGeminiInputLimit(500, declared)).isFalse();
		assertThat(EvaluationLiveGateway.providerDeclaredGeminiInputLimit(400,
				"not-json".getBytes(StandardCharsets.UTF_8))).isFalse();
	}

	private static Path repository() {
		Path current = Path.of("").toAbsolutePath().normalize();
		return Files.isDirectory(current.resolve("backend")) ? current : current.getParent();
	}

	private static final class BlockingInputStream extends InputStream {
		private boolean closed;

		@Override
		public synchronized int read() throws IOException {
			while (!this.closed) {
				try { wait(); }
				catch (InterruptedException failure) {
					Thread.currentThread().interrupt();
					throw new IOException("interrupted", failure);
				}
			}
			throw new IOException("closed");
		}

		@Override
		public synchronized void close() {
			this.closed = true;
			notifyAll();
		}
	}
}
