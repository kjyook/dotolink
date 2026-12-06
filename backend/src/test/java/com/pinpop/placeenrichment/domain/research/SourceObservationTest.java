package com.pinpop.placeenrichment.domain.research;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SourceObservationTest {

	@Test
	void classifiesTheObservedTextWithoutLettingTheAttributionSuffixHideItsTopic() {
		assertThat(keyword("「한옥 인테리어와 테라스 분위기가 좋았어요」라는 후기"))
				.isEqualTo("공간·분위기");
		assertThat(keyword("「파스타와 디저트 메뉴를 소개합니다」라는 소개"))
				.isEqualTo("메뉴 소개");
		assertThat(keyword("「직원이 친절해서 좋았어요」라는 후기"))
				.isEqualTo("방문 후기");
		assertThat(keyword("「여러 체험을 제공하는 카페입니다」라는 소개"))
				.isEqualTo("장소 소개");
	}

	private static String keyword(String label) {
		return SourceObservation.keyword(new ResearchFact.SignatureFeature(
				label, ResearchFact.Predicate.HAS));
	}
}
