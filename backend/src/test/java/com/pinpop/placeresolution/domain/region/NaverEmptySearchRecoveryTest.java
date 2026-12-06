package com.pinpop.placeresolution.domain.region;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;

class NaverEmptySearchRecoveryTest {
    @Test void zeroResultsKeepWholeKoreanNameAndUseOnlyClosedBilingualAlias() {
        assertThat(NaverEmptySearchRecovery.zeroResultsQuery("동문동 소주방","대구 동문동 소주방")).isEqualTo("동문동소주방");
        assertThat(NaverEmptySearchRecovery.zeroResultsQuery("페이지커피","대구 페이지커피")).isEqualTo("페이지커피");
        assertThat(NaverEmptySearchRecovery.zeroResultsQuery("플래드 PLAD","서울 플래드 PLAD")).isEqualTo("플래드");
        assertThat(NaverEmptySearchRecovery.zeroResultsQuery("PLAD","PLAD")).isNull();
        assertThat(NaverEmptySearchRecovery.zeroResultsQuery("산수다락","산수다락")).isNull();
    }
    @Test void filteredEmptyNeedsAnExactBuildingAndAClosedAliasOrAttachedCity() {
        assertThat(NaverEmptySearchRecovery.filteredResultsQuery("산수다락","전남광주 동구 무등로415번길 15 101호","산수다락"))
                .isEqualTo("광주 동구 산수다락");
        assertThat(NaverEmptySearchRecovery.filteredResultsQuery("산수다락","전남광주 동구 무등로415번길","산수다락")).isNull();
        assertThat(NaverEmptySearchRecovery.filteredResultsQuery("헤이트커피","대구 중구 교동 10","대구 중구 헤이트커피")).isNull();
        assertThat(NaverEmptySearchRecovery.filteredResultsQuery("플래드 PLAD","서울 성동구 왕십리로 10","서울 성동구 플래드 PLAD")).isEqualTo("플래드");
        assertThat(NaverEmptySearchRecovery.filteredResultsQuery("플래드 PLAD","서울 성동구 왕십리로","서울 성동구 플래드 PLAD")).isNull();
        assertThat(NaverEmptySearchRecovery.filteredResultsQuery("동문동 소주방",null,"대구 동문동 소주방")).isNull();
    }

    @Test void automaticExactBuildingAliasHasNoHiddenBranchGuardWhileManualStillDoes() {
        assertThat(NaverEmptySearchRecovery.sourceExactBuildingAliasMatches("플래드 PLAD","플래드카페 성수점")).isTrue();
        assertThat(NaverEmptySearchRecovery.sourceExactBuildingAliasMatches("PLAD","플래드카페 성수점")).isFalse();
        assertThat(NaverEmptySearchRecovery.exactBuildingAliasMatches("플래드 PLAD","서울숲점","플래드카페 성수점")).isFalse();
    }

}
