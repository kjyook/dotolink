package com.pinpop.placeenrichment.evaluation.core;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EvidenceQuoteMatcherTest {
	@Test void keepsIntrawordDoubleUnderscoresLiteral() {
		for (String source : java.util.List.of("메뉴__가격__정보", "메뉴__가격__ 정보", "__가격__정보")) {
			assertThat(EvidenceQuoteMatcher.displayText(source)).isEqualTo(source);
			assertThat(EvidenceQuoteMatcher.contains(source, source.replace("__", ""))).isFalse();
			assertThat(EvidenceQuoteMatcher.match(source, source)).isEqualTo(EvidenceQuoteMatcher.Mode.RAW_EXACT);
		}
		assertThat(EvidenceQuoteMatcher.match("__가격__ 9,000원", "가격 9,000원"))
				.isEqualTo(EvidenceQuoteMatcher.Mode.DISPLAY_NORMALIZED);
		assertThat(EvidenceQuoteMatcher.contains("가격**9,000원**입니다", "가격9,000원입니다")).isTrue();
	}
	@Test void rendersBalancedEscapedAndTitledInlineLinksWithoutChangingTheirLabels() {
		for (String destination : java.util.List.of("https://host/menu_(new)", "https://host/menu_((new))",
				"https://host/menu_\\(new\\)", "<https://host/menu_(new)>",
				"https://host/menu_(new) \"메뉴 안내\"", "https://host/menu '메뉴 안내'",
				"https://host/menu (메뉴 안내)")) {
			assertThat(EvidenceQuoteMatcher.match("오늘 [**메뉴**](" + destination + ") 9,000원 확인",
					"오늘 메뉴 9,000원 확인")).isEqualTo(EvidenceQuoteMatcher.Mode.DISPLAY_NORMALIZED);
			assertThat(EvidenceQuoteMatcher.contains("오늘 [메뉴](" + destination + ") 9,000원 확인",
					"오늘 메뉴 8,000원 확인")).isFalse();
		}
		assertThat(EvidenceQuoteMatcher.contains("오늘 [메뉴](https://host/menu_(new) 확인", "오늘 메뉴 확인")).isFalse();
		assertThat(EvidenceQuoteMatcher.contains("오늘 [메뉴](https://host/menu \"미완료) 확인", "오늘 메뉴 확인")).isFalse();
		assertThat(EvidenceQuoteMatcher.contains("오늘 ![메뉴](https://host/menu) 확인", "오늘 메뉴 확인")).isFalse();
		assertThat(EvidenceQuoteMatcher.contains("[메뉴](https://host/a) 그리고 [가격](https://host/b_(new))",
				"메뉴 그리고 가격")).isTrue();
	}
	@Test void toleratesDisplayOnlyDifferences() {
		assertThat(EvidenceQuoteMatcher.match("**항정살(180g)** 19,000원", "항정살(180g) 19,000원"))
				.isEqualTo(EvidenceQuoteMatcher.Mode.DISPLAY_NORMALIZED);
		assertThat(EvidenceQuoteMatcher.contains("[칼국수](https://example.test/menu)\n\t8,000원", "칼국수 8,000원")).isTrue();
		assertThat(EvidenceQuoteMatcher.contains("메뉴&nbsp;A &amp; B", "메뉴 A & B")).isTrue();
		assertThat(EvidenceQuoteMatcher.contains("caf\u00e9", "cafe\u0301")).isTrue();
		assertThat(EvidenceQuoteMatcher.match("가격 8,000원", "가격 8,000원")).isEqualTo(EvidenceQuoteMatcher.Mode.RAW_EXACT);
	}
	@Test void neverChangesContentsOrJoinsDisconnectedQuotes() {
		assertThat(EvidenceQuoteMatcher.contains("**항정살(180g)** 19,000원", "항정살(150g) 19,000원")).isFalse();
		assertThat(EvidenceQuoteMatcher.contains("**가격** 8,000원", "가격 9,000원")).isFalse();
		assertThat(EvidenceQuoteMatcher.contains("월요일 휴무가 아니다", "월요일 휴무다")).isFalse();
		assertThat(EvidenceQuoteMatcher.contains("~~가격 8,000원~~", "가격 8,000원")).isFalse();
		assertThat(EvidenceQuoteMatcher.contains("**메뉴** 중간에 다른 내용 8,000원", "메뉴 8,000원")).isFalse();
		assertThat(EvidenceQuoteMatcher.contains("아무 내용", "\u00a0 ")).isFalse();
	}
	@Test void requiresBothDeletionBoundariesForEveryOverlappingSpan() {
		assertThat(EvidenceQuoteMatcher.contains("~~가격 8,000원~~", "가격 8,000원~~")).isFalse();
		assertThat(EvidenceQuoteMatcher.contains("~~가격 8,000원~~", "~~가격 8,000원")).isFalse();
		assertThat(EvidenceQuoteMatcher.contains("~~가격 8,000원~~", "가격 8,000원~")).isFalse();
		assertThat(EvidenceQuoteMatcher.match("~~가격 8,000원~~", "~~가격 8,000원~~"))
				.isEqualTo(EvidenceQuoteMatcher.Mode.RAW_EXACT);
		assertThat(EvidenceQuoteMatcher.contains("~~이전 가격~~ 9,000원 ~~이전 메뉴~~", "9,000원")).isTrue();
		assertThat(EvidenceQuoteMatcher.contains("~~이전 가격~~ 9,000원", "~~이전 가격~~ 9,000원")).isTrue();
		assertThat(EvidenceQuoteMatcher.contains("~~가격 8,000원~~ / **가격 8,000원**", "가격 8,000원")).isTrue();
	}
}
