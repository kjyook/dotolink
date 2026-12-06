package com.pinpop.placeresolution.domain.region;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;

class ManualSourceIdentityTest {
    @Test void cafeMuneExactBuildingAndOnlyExplicitTrailingUnitsMatch() {
        for (String address : new String[]{"서울 용산구 청파로45길 3", "서울특별시 용산구 청파로45길 3 3층", "서울 용산구 청파로45길 3 지하1층 301호"})
            assertThat(ManualSourceIdentity.matches("  Cafe  무네 ", null, address,"CAFE 무네","서울 용산구 청파동3가 24-50","서울 용산구 청파로45길 3")).isTrue();
        assertThat(ManualSourceIdentity.matches("무네",null,"서울 용산구 청파로45길 3","무네",null,"서울특별시 용산구 청파로45길 3")).isTrue();
    }
    @Test void anAlreadyIncludedBranchIsNotDuplicatedAtAnyPosition() {
        for (String name : new String[]{"남영점 카페무네", "카페무네 남영점 본관", "카페무네(남영점)", "카페무네 남영점", "카페무네남영점"})
            assertThat(ManualSourceIdentity.matches(name,"남영점","서울 용산구 청파로45길 3",name,null,"서울특별시 용산구 청파로45길 3")).as(name).isTrue();
        assertThat(ManualSourceIdentity.matches("카페무네","남영점","서울 용산구 청파로45길 3","카페무네 홍대점",null,"서울 용산구 청파로45길 3")).isFalse();
        assertThat(ManualSourceIdentity.matches("카페무네(남영점)","남영점","서울 용산구 청파로45길 3","카페무네 남영점",null,"서울 용산구 청파로45길 3")).isFalse();
    }
    @Test void exactNameBranchKindAndCompleteHierarchyAreRequired() {
        for (String address : new String[]{null,"청파로45길 3","서울 청파로45길 3","서울 용산구 청파로45길","서울 용산구 청파로45길 3-1","서울 중구 청파로45길 3","서울 용산구 청파로45길 3 본관","서울 용산구 청파로45길 3 3"})
            assertThat(ManualSourceIdentity.matches("무네",null,address,"무네",null,"서울 용산구 청파로45길 3")).as(address).isFalse();
        assertThat(ManualSourceIdentity.matches("무네","홍대점","서울 용산구 청파로45길 3","무네",null,"서울 용산구 청파로45길 3")).isFalse();
        assertThat(ManualSourceIdentity.matches("무네 홍대점","홍대점","서울 용산구 청파로45길 3","무네 홍대점",null,"서울 용산구 청파로45길 3")).isTrue();
        assertThat(ManualSourceIdentity.matches("무네",null,"서울 용산구 청파동3가 24-50","무네","서울특별시 용산구 청파동3가 24-50",null)).isTrue();
        assertThat(ManualSourceIdentity.matches("무네",null,"서울 용산구 청파동3가 산24-50","무네","서울특별시 용산구 청파동3가 산 24-50",null)).isTrue();
        assertThat(ManualSourceIdentity.matches("무네",null,"서울 용산구 청파동3가 24-50","무네","서울 용산구 청파동3가 산 24-50",null)).isFalse();
        assertThat(ManualSourceIdentity.matches("무네",null,"서울 용산구 청파로45길 3","무네","서울 용산구 청파동3가 24-50",null)).isFalse();
    }
}
