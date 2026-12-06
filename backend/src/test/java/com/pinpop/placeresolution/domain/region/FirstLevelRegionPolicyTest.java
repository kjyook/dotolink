package com.pinpop.placeresolution.domain.region;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class FirstLevelRegionPolicyTest {
    @ParameterizedTest
    @CsvSource({
        "남영동, 서울 용산구 청파로45길 3 3층, 서울",
        "서울 강남구 역삼동, 서울 용산구 청파로45길 3, 서울",
        "부산 해운대구, , 부산",
        "남영동, 청파로45길 3, NONE",
        ", , NONE",
        "광주, , NONE"
    })
    void namedConstraintKeepsOnlyExplicitFirstLevel(String local, String address, String expected) {
        var region = EffectiveRegionResolverV2.resolve(null, local, address);
        assertThat(region.lookupEligible()).isTrue();
        if (expected.equals("NONE")) assertThat(region.effectiveRegion()).isNull();
        else {
            assertThat(region.effectiveRegion().displayText()).isEqualTo(expected);
            assertThat(region.effectiveRegion().lowerLevelTokens()).isEmpty();
            assertThat(region.effectiveRegion().policyVersion()).isEqualTo("korean-first-level-region-v1");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"· 서울 용산구", "/서울", ",서울", " /,· 서울 용산구"})
    void acceptedSourceSeparatorsPreserveFirstLevelEvidence(String evidence) {
        for (var region : new EffectiveRegionResolverV2.Resolution[]{
                EffectiveRegionResolverV2.resolve(null, evidence, null),
                EffectiveRegionResolverV2.resolve(evidence, "남영동", null)}) {
            assertThat(region.lookupEligible()).isTrue();
            assertThat(region.effectiveRegion().displayText()).isEqualTo("서울");
            assertThat(region.effectiveRegion().canonicalFirstLevel()).isEqualTo("서울특별시");
            assertThat(region.effectiveRegion().lowerLevelTokens()).isEmpty();
        }
    }

    @Test void sourceConflictUsesOnlyFirstLevelAndCollectionIsFallback() {
        assertThat(EffectiveRegionResolverV2.resolve(null,"부산 남구","서울 용산구 청파로45길 3").lookupEligible()).isFalse();
        var local = EffectiveRegionResolverV2.resolve("부산", "서울 강남구", "서울 용산구 청파로45길 3");
        assertThat(local.lookupEligible()).isTrue();
        assertThat(local.sourceConflict()).isFalse();
        assertThat(local.effectiveRegion().canonicalFirstLevel()).isEqualTo("서울특별시");
        assertThat(EffectiveRegionResolverV2.resolve("서울 성동구", "남영동", null).effectiveRegion().displayText()).isEqualTo("서울");
        for (String ambiguous : new String[]{"서울/부산", "서울 부산", "경기 광주 서울"})
            assertThat(EffectiveRegionResolverV2.resolve(null, ambiguous, null).effectiveRegion()).isNull();
    }

    @ParameterizedTest
    @CsvSource({
        "서울, 서울 용산구 청파동3가 24-50, 서울 용산구 청파로45길 3, RETAIN, VERIFIED",
        "서울, 서울 강남구 역삼동 1, 서울 마포구 다른길 2, RETAIN, VERIFIED",
        "서울, 용산구 청파동3가 24-50, 서울 용산구 청파로45길 3, RETAIN, VERIFIED",
        "서울, 서울 용산구 청파동3가 24-50, 용산구 청파로45길 3, RETAIN, VERIFIED",
        "서울, 용산구 청파동3가 24-50, 용산구 청파로45길 3, RETAIN, UNVERIFIED",
        "서울, 부산 해운대구 1, , REGION_MISMATCH, NONE",
        "서울, , 부산 해운대로 1, REGION_MISMATCH, NONE",
        "서울, 서울 용산구 1, 부산 해운대로 1, REGION_ADDRESS_CONFLICT, NONE",
        ", 서울 용산구 1, 부산 해운대로 1, REGION_ADDRESS_CONFLICT, NONE",
        ", 서울 용산구 1, , RETAIN, NOT_CONSTRAINED",
        ", 용산구 1, 용산구 청파로45길 3, RETAIN, NOT_CONSTRAINED"
    })
    void providerMatrixDoesNotPromoteUnknownToVerified(String source, String lot, String road, String decision, String grade) {
        var region = EffectiveRegionResolverV2.resolve(null, source, null);
        assertThat(RegionMatchPolicyV2.decide(region,false,null,lot,road).name()).isEqualTo(decision);
        if (decision.equals("RETAIN")) assertThat(RegionMatchPolicyV2.grade(region,false,lot,road).name()).isEqualTo(grade);
    }

    @Test void addressOnlyStillRequiresFullAddressIdentity() {
        String address="서울 용산구 청파로45길 3 3층";
        var region=EffectiveRegionResolverV2.resolveAddressOnly(address);
        assertThat(region.effectiveRegion().lowerLevelTokens()).containsExactly("용산구");
        assertThat(RegionMatchPolicyV2.decide(region,true,address,"서울 용산구 청파동3가 24-50","서울 용산구 청파로45길 3")).isEqualTo(RegionMatchPolicyV2.Decision.RETAIN);
        for(String wrong:new String[]{"서울 용산구 청파로45길 4","서울 마포구 청파로45길 3","부산 용산구 청파로45길 3"})
            assertThat(RegionMatchPolicyV2.decide(region,true,address,null,wrong)).isNotEqualTo(RegionMatchPolicyV2.Decision.RETAIN);
        var lot=EffectiveRegionResolverV2.resolveAddressOnly("서울 용산구 청파동 24-50");
        assertThat(RegionMatchPolicyV2.decide(lot,true,"서울 용산구 청파동 24-50","서울 용산구 청파동 24-51",null)).isEqualTo(RegionMatchPolicyV2.Decision.REGION_MISMATCH);
    }
}
