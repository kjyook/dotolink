package com.pinpop.placeresolution.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CandidateRegionMatch;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceCandidate;
class SelectionPolicyV1Test {

	@Test
	void everyNonEmptyCandidateSetRequiresSelectionRegardlessOfRegionGrade() {
		assertThat(SelectionPolicyV1.requiresSelection(List.of())).isFalse();
		for (CandidateRegionMatch grade : CandidateRegionMatch.values()) {
			assertThat(SelectionPolicyV1.requiresSelection(List.of(candidate(grade)))).isTrue();
		}
	}

	private static PlaceCandidate candidate(CandidateRegionMatch grade) {
		return new PlaceCandidate(
				"kc-1-1", "KAKAO", "123", "카페 핀팝",
				null, null, null, null,
				"서울특별시 성동구 성수동1가 1", null,
				BigDecimal.valueOf(127), BigDecimal.valueOf(37),
				"https://place.map.kakao.com/123", 1, grade);
	}
}
