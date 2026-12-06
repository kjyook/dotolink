package com.pinpop.placeenrichment.domain.research;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/** Synthetic layout cases, not retained provider responses. */
class SearchSourceTextTest {

	@Test
	void skipsWholeNoticesUntilAnExplicitArticleBoundary() {
		var prepared = SearchSourceText.prepare("""
				# 카페 온
				커피 서비스가 친절했어요.
				##### 글 보내기 서비스 안내
				더 좋은 서비스로 보답하겠습니다.

				작성자 이외의 방문자에게는 이용이 제한됩니다.

				비밀번호를 확인해 주세요.
				## 본문
				차분한 분위기의 공간이에요.
				""", "https://blog.naver.com/synthetic/1");
		assertThat(prepared.text()).contains("커피 서비스가 친절했어요.", "차분한 분위기의 공간이에요.")
				.doesNotContain("보답", "방문자", "비밀번호");
	}

	@Test
	void restoresOnlyAnUnfinishedSentenceAcrossItsPhysicalLayout() {
		var prepared = SearchSourceText.prepare("""
				알고보니 동네 카페

				'음표'의 두번째 공간이었어!
				커피 맛이 좋았어요.
				""", "https://blog.example.org/layout");
		assertThat(prepared.text()).contains("알고보니 동네 카페 '음표'의 두번째 공간이었어!\n")
				.doesNotContain("공간이었어! 커피");
		assertThat(SourceObservation.fromLine("알고보니 동네 카페", "카페 온")).isEmpty();
		assertThat(SourceObservation.fromLine("'음표'의 두번째 공간이었어!", "카페 온")).isEmpty();
	}

	@Test
	void doesNotJoinAcrossHeadingsCataloguesTablesCodeOrNotices() {
		for (String boundary : List.of("## 다른 장소", "전체메뉴", "| 항목 | 설명 |",
				"```\nignored\n```", "##### 글 보내기 서비스 안내")) {
			var prepared = SearchSourceText.prepare("알고보니 동네 카페\n" + boundary
					+ "\n'음표'의 두번째 공간이었어!", "https://blog.naver.com/synthetic/2");
			assertThat(prepared.text()).as(boundary)
					.doesNotContain("알고보니 동네 카페 '음표'");
		}
	}

	@Test
	void keepsLineAndByteLookaheadBoundedWithoutSynthesizingATruncatedSentence() {
		for (String gap : List.of("\n".repeat(16), "짧은 조각\n".repeat(8), "가".repeat(1400) + "\n")) {
			var prepared = SearchSourceText.prepare("알고보니 동네 카페\n" + gap + "공간이었어!",
					"https://blog.example.org/bound");
			assertThat(prepared.text()).startsWith("알고보니 동네 카페\n");
		}
	}

	@Test
	void splitsLongPhysicalLinesOnlyAtWholeSentenceBoundaries() {
		var prepared = SearchSourceText.prepare("| " + "배경 설명 ".repeat(90)
				+ "입니다. 커피 맛이 좋았어요. 메뉴는 라테, 푸딩입니다. |",
				"https://blog.example.org/long-cell");
		var document = ResearchText.document(prepared.text());
		assertThat(document.rejectedLine()).isTrue();
		assertThat(document.lines()).extracting(ResearchText.Line::value)
				.contains("커피 맛이 좋았어요.", "메뉴는 라테, 푸딩입니다.");
	}
}
