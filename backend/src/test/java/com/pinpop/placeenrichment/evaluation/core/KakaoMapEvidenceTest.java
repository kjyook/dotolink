package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.KakaoMapEvidence.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.*;
import static org.assertj.core.api.Assertions.*;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;

class KakaoMapEvidenceTest {
	static final String PLACE = "900000000001";
	static final String BODY = """
			## 카카오맵 본문
			### 장소명 예시식당 성수점
			#### 장소 기본 정보
			##### 영업정보
			매일 11:00~20:00, 월요일 휴무
			##### 주소
			서울 예시로 1
			#### 매장 정보
			##### 태그
			조용한 분위기
			#### 메뉴 보기
			우동 9,000원
			#### 시간별 방문자 데이터
			확인된 방문자 수 55
			#### 성수동2가 친구공유 랭킹
			다른가게 메뉴 1,000원
			#### 블로그 리뷰
			개인 후기: 주말 대기가 길었다. 주차 불가능. 22:00까지.
			#### 리뷰 요약
			카카오 요약: 면발이 쫄깃하다.
			## 서비스 이용정보
			Kakao 사업자번호 000-00-00000
			""";
	static Capture capture(String text) {
		return KakaoMapEvidence.capture(PLACE, new BasicBatch(List.of(new ProviderResult(placeUrl(PLACE),
				URI.create(placeUrl(PLACE) + "#mainContent"), null, null, "예시식당 성수점", text,
				SourceCoverage.PARTIAL)), List.of()));
	}
	@Test void advancedRequestIsOneExactPlaceWithoutChunkingOrImages() {
		assertThat(request(PLACE)).containsEntry("urls", List.of(placeUrl(PLACE).toASCIIString()))
				.containsEntry("extract_depth", "advanced").containsEntry("include_usage", true)
				.containsEntry("include_images", false).containsEntry("format", "markdown")
				.doesNotContainKeys("query", "chunks_per_source");
		assertThatThrownBy(() -> request("0001")).isInstanceOf(IllegalArgumentException.class);
	}
	@Test void knownHeadingsKeepPrimaryAndReviewSeparateWithOriginalCoverage() {
		Capture captured = capture(BODY);
		assertThat(captured.outcome()).isEqualTo(Outcome.USABLE);
		assertThat(captured.coverage()).isEqualTo(SourceCoverage.PARTIAL);
		assertThat(captured.sources()).extracting(SourceDocument::sourceId).containsExactly(BASIC_SOURCE, REVIEW_SOURCE);
		assertThat(captured.sources().getFirst().text()).contains("11:00~20:00", "우동", "조용한 분위기")
				.doesNotContain("주차 불가능", "22:00", "다른가게", "사업자번호", "방문자 수");
		assertThat(captured.sources().getLast().text()).contains("개인 후기", "카카오 요약");
		assertThat(captured.blocks()).anyMatch(block -> block.kind() == Kind.REVIEW_SUMMARY);
		assertThat(captured.supports(Field.PARKING, new EvidenceLocator(REVIEW_SOURCE, "주차 불가능"))).isFalse();
		assertThat(captured.supports(Field.FEATURE_REVIEW, new EvidenceLocator(REVIEW_SOURCE, "대기가 길었다"))).isTrue();
		assertThat(captured.supports(Field.PRICE, new EvidenceLocator(BASIC_SOURCE, "우동 9,000원"))).isTrue();
	}
	@Test void retainedLongBodyIsNotAHeadOnlyTruncation() {
		String original = "#### 메뉴\n" + "설명 ".repeat(10_000) + "끝 메뉴 12,000원";
		Capture captured = capture(original);
		assertThat(captured.blocks().getFirst().rawText()).isEqualTo(original);
		assertThat(captured.sources().getFirst().text()).isEqualTo(original);
	}
	@Test void unknownSiblingIsNotTreatedAsStoreInformation() {
		Capture captured = capture("#### 장소 기본 정보\n주차 없음\n#### 새 모듈\n다른 매장 무료 주차\n");
		assertThat(captured.sources().getFirst().text()).contains("주차 없음").doesNotContain("다른 매장");
		assertThat(captured.blocks()).anyMatch(block -> block.kind() == Kind.UNKNOWN);
	}
	@Test void nestedMenuCannotEscapeExcludedOrUnrecognizedParentModules() {
		for (String text : List.of(
				"#### 성수동2가 친구공유 랭킹\n##### 다른가게\n###### 메뉴\n다른가게 세트 1,000원",
				"#### 새 모듈\n##### 메뉴\n다른가게 세트 1,000원",
				"## 카카오맵 본문\n### 새 모듈\n#### 메뉴\n다른가게 세트 1,000원")) {
			Capture captured = capture(text);
			assertThat(captured.usable()).isFalse();
			assertThat(captured.sources()).isEmpty();
			assertThat(captured.supports(Field.MENU,
					new EvidenceLocator(BASIC_SOURCE, "다른가게 세트 1,000원"))).isFalse();
		}
		Capture legitimateSibling = capture("#### 새 모듈\n##### 메뉴\n다른가게 세트 1,000원\n#### 메뉴\n우동 9,000원");
		assertThat(legitimateSibling.sources().getFirst().text()).contains("우동 9,000원").doesNotContain("다른가게");
	}
	@Test void shellAndUnrecognizedStructureAreNotSuccessfulMapAcquisitions() {
		Capture shell = capture("## 카카오맵 본문\n## 서비스 이용정보\n고객센터 로그인 개인정보처리방침\n");
		assertThat(shell.outcome()).isEqualTo(Outcome.SHELL_ONLY);
		assertThat(shell.sources()).isEmpty();
		Capture unknown = capture("### 새 장소 모듈\n메뉴 9,000원 영업시간 10:00~20:00\n");
		assertThat(unknown.outcome()).isEqualTo(Outcome.UNRECOGNIZED);
		assertThat(unknown.sources()).isEmpty();
	}
	@Test void recognizedHeadingCannotTurnLoginBoilerplateIntoUsableEvidence() {
		Capture shell = capture("#### 메뉴\n로그인 개인정보처리방침 고객센터");
		assertThat(shell.outcome()).isEqualTo(Outcome.SHELL_ONLY);
		assertThat(shell.sources()).isEmpty();
		assertThat(shell.supports(Field.MENU,
				new EvidenceLocator(BASIC_SOURCE, "로그인 개인정보처리방침 고객센터"))).isFalse();
		Capture mixed = capture("#### 기본정보\n주차 없음\n#### 메뉴\n로그인 개인정보처리방침 고객센터");
		assertThat(mixed.usable()).isTrue();
		assertThat(mixed.sources().getFirst().text()).contains("주차 없음").doesNotContain("로그인");
		assertThat(mixed.supports(Field.MENU,
				new EvidenceLocator(BASIC_SOURCE, "로그인 개인정보처리방침 고객센터"))).isFalse();
		assertThat(capture("#### 메뉴\n로그인 안내\n우동 9,000원").sources().getFirst().text())
				.contains("우동 9,000원");
	}
	@Test void nestedOtherStoreHeadingsStayExcludedUnderBasicInformation() {
		for (String heading : List.of("다른 가게", "다른 매장")) {
			String module = "#### 장소 기본 정보\n##### " + heading + "\n###### 메뉴\n다른가게 세트 1,000원";
			assertThat(capture(module).sources()).isEmpty();
			Capture mixed = capture(module + "\n##### 영업정보\n매일 11:00~20:00\n#### 메뉴\n우동 9,000원");
			assertThat(mixed.sources().getFirst().text()).contains("매일 11:00~20:00", "우동 9,000원")
					.doesNotContain("다른가게");
			assertThat(mixed.supports(Field.MENU,
					new EvidenceLocator(BASIC_SOURCE, "다른가게 세트 1,000원"))).isFalse();
		}
	}
	@Test void loginNoticeDoesNotDiscardParkingOrReviewInTheSameBlock() {
		Capture parking = capture("#### 기본정보\n로그인 후 확인\n주차 가능");
		assertThat(parking.usable()).isTrue();
		assertThat(parking.sources().getFirst().text()).contains("주차 가능");
		assertThat(parking.supports(Field.PARKING, new EvidenceLocator(BASIC_SOURCE, "주차 가능"))).isTrue();
		Capture review = capture("#### 블로그 리뷰\n개인정보처리방침\n면발이 쫄깃하다");
		assertThat(review.usable()).isTrue();
		assertThat(review.supports(Field.FEATURE_REVIEW,
				new EvidenceLocator(REVIEW_SOURCE, "면발이 쫄깃하다"))).isTrue();
		assertThat(capture("#### 기본정보\n로그인\n개인정보처리방침\n고객센터").usable()).isFalse();
	}
	@Test void combinedTitleAndBodyLimitReturnsTypedInputLimitWithoutTruncationOrModelCall() {
		String title = "예시식당 성수점";
		String prefix = "#### 메뉴\n";
		String text = prefix + "a".repeat(INPUT_BYTE_CAP - bytes(title) - bytes(prefix));
		Capture boundary = capture(text);
		assertThat(boundary.flashInput().outcome()).isEqualTo(FlashInputOutcome.READY);
		assertThat(boundary.sources().getFirst().text()).isEqualTo(text);
		Capture limited = capture(text + "a");
		assertThat(limited.usable()).isTrue();
		assertThat(limited.sources()).isEmpty();
		assertThat(limited.flashInput().outcome()).isEqualTo(FlashInputOutcome.INPUT_LIMIT);
		Candidate result = EvaluationCandidateAdapter.mapFirst(MapFirstEnrichmentContract.mapContext(limited))
				.run(Arm.C, new Target(title, "서울 예시로", null, "음식점", java.time.Instant.EPOCH),
						limited.flashInput(), invocation -> { throw new AssertionError("input limit must not call model"); });
		assertThat(result.outcome()).isEqualTo(CandidateOutcome.INPUT_LIMIT);
		assertThat(result.modelCalls()).isZero();
		assertThat(limited.blocks().getFirst().rawText()).isEqualTo(text + "a");
	}
	@Test void nestedMenuWithinReviewKeepsReviewProvenanceAcrossSiblings() {
		for (String heading : List.of("블로그 리뷰", "리뷰 요약")) {
			Capture captured = capture("#### " + heading
					+ "\n##### 메뉴\n후기 주장 우동 9,000원\n##### 주변 가게\n###### 메뉴\n다른가게 1,000원"
					+ "\n##### 메뉴\n후기 주장 라면 8,000원\n#### 메뉴\n매장 우동 10,000원");
			assertThat(captured.sources().getFirst().text()).contains("매장 우동 10,000원")
					.doesNotContain("후기 주장", "다른가게");
			assertThat(captured.sources().getLast().text()).contains("후기 주장 우동", "후기 주장 라면")
					.doesNotContain("다른가게");
			assertThat(captured.supports(Field.PRICE,
					new EvidenceLocator(BASIC_SOURCE, "후기 주장 우동 9,000원"))).isFalse();
			assertThat(captured.supports(Field.PRICE,
					new EvidenceLocator(BASIC_SOURCE, "후기 주장 라면 8,000원"))).isFalse();
			assertThat(captured.supports(Field.FEATURE_REVIEW,
					new EvidenceLocator(REVIEW_SOURCE, "후기 주장 라면 8,000원"))).isTrue();
		}
	}
	@Test void failedAndEmptyProviderListsAreExplicitOrdinaryIncompleteStates() {
		assertThat(KakaoMapEvidence.capture(PLACE, new BasicBatch(List.of(), List.of()))
				.outcome()).isEqualTo(Outcome.EMPTY);
		Capture failed = KakaoMapEvidence.capture(PLACE, new BasicBatch(List.of(), List.of(
				new ProviderFailure(placeUrl(PLACE), FailureKind.TIMEOUT, null))));
		assertThat(failed.outcome()).isEqualTo(Outcome.FETCH_FAILED);
		assertThat(failed.hardStop()).isFalse();
	}
	@Test void blockedFailureCannotBeHiddenBySuccessfulOrForeignResult() {
		ProviderResult result = new ProviderResult(placeUrl(PLACE), placeUrl(PLACE), null, null,
				"매장", BODY, SourceCoverage.FULL);
		Capture blocked = KakaoMapEvidence.capture(PLACE, new BasicBatch(List.of(result), List.of(
				new ProviderFailure(placeUrl("900000000002"), FailureKind.PRIVATE_CONTENT, null))));
		assertThat(blocked.hardStop()).isTrue();
		assertThat(blocked.sources()).isEmpty();
	}
	@Test void anotherPlaceRedirectAndContradictoryListsAreRejected() {
		ProviderResult result = new ProviderResult(placeUrl(PLACE), placeUrl("900000000002"), null, null,
				"매장", BODY, SourceCoverage.FULL);
		assertThat(KakaoMapEvidence.capture(PLACE, new BasicBatch(List.of(result), List.of()))
				.outcome()).isEqualTo(Outcome.CONTENT_INVALID);
		ProviderResult bound = new ProviderResult(placeUrl(PLACE), placeUrl(PLACE), null, null,
				"매장", BODY, SourceCoverage.FULL);
		assertThat(KakaoMapEvidence.capture(PLACE, new BasicBatch(List.of(bound), List.of(
				new ProviderFailure(placeUrl(PLACE), FailureKind.TIMEOUT, null))))
				.outcome()).isEqualTo(Outcome.CONTENT_INVALID);
	}
	@Test void blockConcatenationCannotManufactureAnExactRawQuote() {
		Capture captured = capture("#### 기본정보\n첫째\n#### 시간별 방문자 데이터\n중간\n#### 메뉴\n둘째\n");
		String artificial = "첫째\n\n#### 메뉴";
		assertThat(captured.sources().getFirst().text()).contains(artificial);
		assertThat(captured.supports(Field.MENU, new EvidenceLocator(BASIC_SOURCE, artificial))).isFalse();
		assertThat(captured.toString()).doesNotContain("첫째", placeUrl(PLACE).toASCIIString());
	}
}
