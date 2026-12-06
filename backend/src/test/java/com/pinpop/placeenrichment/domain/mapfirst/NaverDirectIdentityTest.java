package com.pinpop.placeenrichment.domain.mapfirst;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Target;
import static org.assertj.core.api.Assertions.*;

class NaverDirectIdentityTest {
    private static final TargetProfile TARGET = new TargetProfile(new Target("합성카페 성수점", "서울 성동구 예시로 7", null, "CAFE", Instant.EPOCH), "성수점");

    @ParameterizedTest @ValueSource(strings = {"<mark>합성카페</mark> 성수점", "<b>합성카페 성수점</b>", "<MARK><b>합성카페</b></MARK> 성수점", "<mark>합성\u200b카페</mark>\u00a0성수점"})
    void acceptsOnlyObservedBalancedEmphasis(String name) {
        assertThat(NaverDirectIdentity.nameMatches(TARGET, name)).isTrue();
    }
    @ParameterizedTest @ValueSource(strings = {"<mark>합성카페</b> 성수점", "<mark>합성카페 성수점", "<span>합성카페</span> 성수점", "<mark onclick='x'>합성카페</mark> 성수점", "<mark>합성카페</mark> 강남점"})
    void rejectsUnknownBrokenMarkupAndAnotherBranch(String name) {
        assertThat(NaverDirectIdentity.nameMatches(TARGET, name)).isFalse();
    }
    @Test void usesOnlyAnExplicitSameRecordRegionAndDoesNotConcealContradictions() {
        assertThat(NaverDirectIdentity.withObservedRegion("예시로 7", "서울특별시 성동구")).isEqualTo("서울 성동구 예시로 7");
        assertThat(NaverDirectIdentity.withObservedRegion("예시로 7", null)).isEqualTo("예시로 7");
        assertThat(NaverDirectIdentity.withObservedRegion("예시로 7", "서울의 맛집")).isEqualTo("예시로 7");
        assertThat(NaverDirectIdentity.withObservedRegion("서울 광진구 예시로 7", "서울 성동구")).isNull();
        assertThat(NaverDirectIdentity.addressMatches(TARGET.target().roadAddress(), "예시로 7")).isFalse();
        assertThat(NaverDirectIdentity.addressMatches(TARGET.target().roadAddress(), "서울 성동구 예시로 9")).isFalse();
    }
    @Test void completeAddressKeepsItsObservedPrefixWhenCommonRegionUsesAnAlias() {
        for (var pair : java.util.Map.of("경기 성남시 분당구", "경기도 성남시 분당구",
            "충북 청주시", "충청북도 청주시", "전북 전주시", "전북특별자치도 전주시").entrySet()) {
            String observed = pair.getKey() + " 검토로 7";
            assertThat(NaverDirectIdentity.withObservedRegion(observed, pair.getValue())).isEqualTo(observed);
            assertThat(NaverDirectIdentity.withObservedRegion(observed, "부산 중구")).isNull();
        }
        assertThat(NaverDirectIdentity.withObservedRegion("경기 성남시 분당구 검토로 7", "경기도 수원시 영통구")).isNull();
        // Explicit administrative aliases compare equally; a different district still does not.
        assertThat(NaverDirectIdentity.addressMatches("경기도 성남시 분당구 검토로 7", "경기 성남시 분당구 검토로 7")).isTrue();
    }

    @Test void completesAnAbbreviationWithTheSameRecordsRegionInEitherObservedSpelling() {
        for (var pair : java.util.Map.of("경기 성남시 분당구", "경기도 성남시 분당구", "충북 청주시", "충청북도 청주시", "전북 전주시", "전북특별자치도 전주시").entrySet())
            for (String expected : new String[]{pair.getKey(), pair.getValue()})
                for (String region : new String[]{pair.getKey(), pair.getValue()})
                    assertThat(NaverDirectIdentity.addressMatches(expected + " 검토로 7", NaverDirectIdentity.withObservedRegion("검토로 7", region))).isTrue();
        assertThat(NaverDirectIdentity.addressMatches("경기 성남시 분당구 검토로 7", NaverDirectIdentity.withObservedRegion("검토로 7", "경기도 수원시 영통구"))).isFalse();
    }
    @Test void knownOtherNameIsOnlyANegativeSummaryDecision() {
        assertThat(NaverDirectIdentity.knownOtherName(TARGET, "<mark>다른식당</mark>")).isTrue();
        for (String value : new String[]{"합성카페 성수점", "합성카페 강남점", "<span>다른식당</span>", ""})
            assertThat(NaverDirectIdentity.knownOtherName(TARGET, value)).isFalse();
    }

    @Test void completesOnlyAnObservedAdministrativeSuffixWithoutReplacingAConflict() {
        for (String observed : new String[]{"분당구 검토로 7", "성남시 분당구 검토로 7", "검토로 7"})
            assertThat(NaverDirectIdentity.withObservedRegion(observed, "경기도 성남시 분당구"))
                .isEqualTo("경기 성남시 분당구 검토로 7");
        for (String observed : new String[]{"수정구 검토로 7", "수원시 분당구 검토로 7", "부산 분당구 검토로 7", "서울 성남시 분당구 검토로 7"})
            assertThat(NaverDirectIdentity.withObservedRegion(observed, "경기도 성남시 분당구")).isNull();
        assertThat(NaverDirectIdentity.withObservedRegion("분당구 검토로 7", "분당구")).isEqualTo("분당구 검토로 7");
    }
    @Test void recognizedSingleLevelRegionIsActualEvidenceButADistrictAloneIsNot() {
        for (String region : new String[]{"세종특별자치시", "세종시", "세종"})
            assertThat(NaverDirectIdentity.withObservedRegion("한누리대로 2130", region)).isEqualTo("세종 한누리대로 2130");
        for (String region : new String[]{"서울특별시", "서울", "경기도", "경기"})
            assertThat(NaverDirectIdentity.withObservedRegion("검토로 7", region)).isEqualTo(NaverDirectIdentity.address(region) + " 검토로 7");
        assertThat(NaverDirectIdentity.withObservedRegion("검토로 7", "중구")).isEqualTo("검토로 7");
        assertThat(NaverDirectIdentity.withObservedRegion("검토로 7", "대한민국")).isEqualTo("검토로 7");
    }

}
