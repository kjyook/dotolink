package com.pinpop.placeresolution.domain;

import com.pinpop.placeresolution.domain.region.NaverAddressEvidence;
import static com.pinpop.placeresolution.domain.region.NaverRegionComparison.Match.*;
import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class NaverAddressEvidenceTest {
    private static final String ROAD="대구광역시 중구 동성로12길 82 언덕집";
    private static final String LOT="대구광역시 중구 공평동 100-1 언덕집";
    @Test void fullAddressPriorityUsesRoadOrLotNumbersAndExplicitFloorAndUnit() {
        assertThat(NaverAddressEvidence.exactAddressMatch("대구 중구 달구벌대로 2109-17","대구광역시 중구 달구벌대로 2109-17 1층","대구광역시 중구 덕산동 127-10 1층")).isTrue();
        assertThat(NaverAddressEvidence.exactAddressMatch("대구 중구 덕산동 127 - 10","대구광역시 중구 달구벌대로 2109-17 1층","대구광역시 중구 덕산동 127-10 1층")).isTrue();
        assertThat(NaverAddressEvidence.exactAddressMatch("대구 중구 달구벌대로 2109-17","대구광역시 중구 달구벌대로 2077 더현대 대구 5층",null)).isFalse();
        assertThat(NaverAddressEvidence.exactAddressMatch("대구 중구 달구벌대로 2109-17 1층 101호","대구 중구 달구벌대로 2109-17 1층 101호",null)).isTrue();
        assertThat(NaverAddressEvidence.exactAddressMatch("대구 중구 달구벌대로 2109-17 1층 101호","대구 중구 달구벌대로 2109-17 2층 201호",null)).isFalse();
        assertThat(NaverAddressEvidence.exactAddressMatch("대구 중구 달구벌대로 2109-17 1층","대구 중구 달구벌대로 2109-17",null)).isFalse();
    }
    @Test void fallbackRequiresTheObservedRoadOrTownRatherThanTheSameDistrict() {
        assertThat(NaverAddressEvidence.looseAddressMatch("대구 중구 달구벌대로 2109-17","대구 중구 달구벌대로 2077",null)).isTrue();
        assertThat(NaverAddressEvidence.looseAddressMatch("대구 중구 달구벌대로 2109-17","대구 중구 동성로 20",null)).isFalse();
        assertThat(NaverAddressEvidence.looseAddressMatch("대구 중구 덕산동 127-10",null,"대구 중구 덕산동 200")).isTrue();
        assertThat(NaverAddressEvidence.looseAddressMatch("대구 중구 덕산동 127-10",null,"대구 중구 계산동2가 200")).isFalse();
        assertThat(NaverAddressEvidence.looseAddressMatch("대구 중구 달구벌대로 2109-17","서울 중구 달구벌대로 2077",null)).isFalse();
        assertThat(NaverAddressEvidence.looseAddressMatch("대구 중구 달구벌대로 12길","대구 중구 달구벌대로12길 9",null)).isTrue();
        assertThat(NaverAddressEvidence.hasLocalAddressConstraint("대구 중구")).isFalse();
        assertThat(NaverAddressEvidence.hasLocalAddressConstraint("대구 중구 덕산동")).isTrue();
        assertThat(NaverAddressEvidence.looseAddressMatch("대구 중구 달구벌대로 2109-17","덕산동","대구 중구 다른길 20","대구 중구 덕산동 200")).isTrue();
        assertThat(NaverAddressEvidence.hasLocalAddressConstraint(null,"대구 중구 덕산동")).isFalse();
    }
    @Test void exactObservedBuildingVerifiesTheCandidateDespiteAnUnknownTownNickname() {
        assertThat(NaverAddressEvidence.compare("대구 중구 동성로12길 82","대구 중구 교동",ROAD,LOT)).isEqualTo(MATCHED);
        assertThat(NaverAddressEvidence.compare("대구 중구 공평동 100-1","대구 중구 교동",ROAD,LOT)).isEqualTo(MATCHED);
    }
    @Test void neighboringBuildingsAndOnlyRegionEvidenceNeverBecomeVerified() {
        assertThat(NaverAddressEvidence.compare("대구 중구 동성로12길 83","대구 중구 교동",ROAD,LOT)).isEqualTo(UNVERIFIABLE);
        assertThat(NaverAddressEvidence.compare(null,"대구 중구 교동",ROAD,LOT)).isEqualTo(UNVERIFIABLE);
        assertThat(NaverAddressEvidence.compare("중구 동성로12길 82","교동",ROAD,LOT)).isEqualTo(UNVERIFIABLE);
        assertThat(NaverAddressEvidence.compare("대구 중구 동성로12길","대구 중구 교동",ROAD,LOT)).isEqualTo(UNVERIFIABLE);
    }
    @Test void townMismatchDoesNotOverrideAConflictingProvinceOrDistrict() {
        assertThat(NaverAddressEvidence.compare("서울 중구 동성로12길 82","서울 중구 교동",ROAD,LOT)).isEqualTo(CONFLICTED);
        assertThat(NaverAddressEvidence.compare("대구 북구 동성로12길 82","대구 북구 교동",ROAD,LOT)).isEqualTo(CONFLICTED);
        assertThat(NaverAddressEvidence.compare("대구 중구 동성로12길 82","대구 중구 교동",ROAD,"서울 중구 공평동 100-1")).isEqualTo(CONFLICTED);
    }
    @Test void exactBuildingNeverCertifiesMissingOrConflictingFloorsAndUnits() {
        String source="대구 중구 동성로12길 82 1층 101호";
        assertThat(NaverAddressEvidence.compare(source,"대구 중구 교동",ROAD,LOT)).isEqualTo(MATCHED);
        assertThat(NaverAddressEvidence.floor(source,ROAD,LOT,false)).isEqualTo(UNVERIFIABLE);
        assertThat(NaverAddressEvidence.floor(source,ROAD,LOT,true)).isEqualTo(UNVERIFIABLE);
        assertThat(NaverAddressEvidence.floor(source,"대구 중구 동성로12길 82 2층 202호",LOT,false)).isEqualTo(CONFLICTED);
        assertThat(NaverAddressEvidence.floor(source,"대구 중구 동성로12길 82 2층 202호",LOT,true)).isEqualTo(CONFLICTED);
    }
}
