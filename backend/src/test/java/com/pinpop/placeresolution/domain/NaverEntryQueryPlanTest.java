package com.pinpop.placeresolution.domain;

import com.pinpop.placeresolution.domain.region.NaverEntryQueryPlan;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class NaverEntryQueryPlanTest {
    @Test void addressDiscoveryDoesNotDependOnOptionalCategoryOrOtherRegionText() {
        String address="대구 중구 경상감영길 190 2층";
        for(String hint:new String[]{null,"","카페","카페 술집 맛집","추가 단서"}) {
            var plan=NaverEntryQueryPlan.plan(null,address,"다른 지역",hint);
            assertThat(plan.kind()).isEqualTo(NaverEntryQueryPlan.Kind.ADDRESS);
            assertThat(plan.query()).isEqualTo(address);assertThat(plan.addressEvidence()).isEqualTo(address);
        }
    }
    @Test void surroundingWhitespaceIsTrimmedWithoutRemovingFloorOrAppendingCategory() {
        var plan=NaverEntryQueryPlan.plan("  ","  대구 중구 경상감영길 190 2층  ",null,"카페");
        assertThat(plan.kind()).isEqualTo(NaverEntryQueryPlan.Kind.ADDRESS);
        assertThat(plan.query()).isEqualTo("대구 중구 경상감영길 190 2층");
        assertThat(plan.addressEvidence()).isEqualTo("  대구 중구 경상감영길 190 2층  ");
    }
    @Test void absentAddressStillCannotTriggerDiscovery() {
        for(String address:new String[]{null,"","  "})assertThat(NaverEntryQueryPlan.plan(null,address,"대구 중구","카페").kind()).isEqualTo(NaverEntryQueryPlan.Kind.UNRESOLVED);
    }
    @Test void utf8QueryLimitStillRejectsOversizedAddressWithoutInventedTruncation() {
        assertThat(NaverEntryQueryPlan.plan(null,"x".repeat(512),null,null).kind()).isEqualTo(NaverEntryQueryPlan.Kind.ADDRESS);
        for(String address:new String[]{"x".repeat(513),"가".repeat(171)})assertThat(NaverEntryQueryPlan.plan(null,address,null,null).kind()).isEqualTo(NaverEntryQueryPlan.Kind.QUERY_TOO_LONG);
    }
    @Test void namedSearchKeepsItsExistingAdministrativePrefixPolicy() {
        var plan=NaverEntryQueryPlan.plan("언덕집","대구 중구 동성로12길 82","교동","카페");
        assertThat(plan.kind()).isEqualTo(NaverEntryQueryPlan.Kind.NAMED);assertThat(plan.query()).isEqualTo("언덕집 대구 중구");
    }
}
