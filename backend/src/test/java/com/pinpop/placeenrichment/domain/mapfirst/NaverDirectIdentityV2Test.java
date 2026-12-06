package com.pinpop.placeenrichment.domain.mapfirst;

import java.time.Instant;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Target;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import static org.assertj.core.api.Assertions.*;

class NaverDirectIdentityV2Test {
    static TargetProfile profile(String name, String address) {
        String last=name.substring(name.lastIndexOf(' ')+1);
        String branch=name.contains(" ") && last.endsWith("점") ? last : null;
        return new TargetProfile(new Target(name,address,null,"FOOD",Instant.EPOCH),branch);
    }
    // The durable spec records these observed public structures. IDs/URLs/bodies are not fixtures.
    static Stream<Arguments> observedStructures() {
        return Stream.of(
            Arguments.of("명동교자", "서울 중구 명동10길 29", "<mark>명동교자</mark> 후", "명동10길 29", "명동2가 25-2", "서울 중구 명동2가", false),
            Arguments.of("명동교자", "서울 중구 명동10길 10", "<mark>명동교자</mark> 1호점", "명동10길 10 명동교자", "명동2가 33-4", "서울 중구 명동2가", true),
            Arguments.of("성심당 본점", "대전 중구 대종로480번길 15", "<mark>성심당 본점</mark>", "대종로480번길 15", "은행동 145-1", "대전 중구 은행동", true),
            Arguments.of("성심당 DCC점", "대전 유성구 엑스포로 107", "<mark>성심당 DCC점</mark>", "엑스포로 107", "도룡동 4-19", "대전 유성구 도룡동", true),
            Arguments.of("런던베이글뮤지엄 안국점", "서울 종로구 북촌로4길 20", "런던베이글뮤지엄 안국", "서울 종로구 북촌로4길 20", "서울 종로구 계동 102-1", null, true),
            Arguments.of("런던베이글뮤지엄 도산점", "서울 강남구 언주로168길 33", "런던베이글뮤지엄 도산", "서울 강남구 언주로168길 33 1, 2층", "서울 강남구 신사동 642-25", null, true),
            Arguments.of("중앙식당", "부산 중구 해관로 20-3", "<mark>중앙식당</mark>", "해관로 20-3", "중앙동1가 22-3", "부산 중구 중앙동1가", true),
            Arguments.of("중앙식당", "서울 동작구 노들로 674", "<mark>중앙식당</mark>", "노들로 674 노량진수산시장 2층 중앙식당", "노량진동 334", "서울 동작구 노량진동", true),
            Arguments.of("유자당", "전남 고흥군 고흥읍 여산당촌길 50-1", "유자당", "전남광주 고흥군 고흥읍 여산당촌길 50-1 유자당", "전남광주 고흥군 고흥읍 서문리 215-10", null, false)
        );
    }
    @ParameterizedTest @MethodSource("observedStructures")
    void observedStructuresRetainTheirIdentityBoundary(String name,String input,String observed,String road,String lot,String common,boolean expected) {
        assertThat(NaverDirectIdentityV2.matches(profile(name,input),observed,road,lot,common)).isEqualTo(expected);
    }
    @Test void existingV1DoesNotAcquireTheNewBranchOrRegionMeaning() {
        var target=profile("합성식당 성수점","서울 성동구 예시로 7");
        assertThat(NaverDirectIdentity.nameMatches(target,"합성식당 성수")).isFalse();
        assertThat(NaverDirectIdentity.withObservedRegion("예시로 7","서울 성동구 성수동1가")).isEqualTo("예시로 7");
        assertThat(NaverDirectIdentityV2.matches(target,"합성식당 성수","예시로 7",null,"서울 성동구 성수동1가")).isTrue();
    }
    @Test void differentBranchCoreNumberOrRegionIsNeverRepaired() {
        var target=profile("합성식당 성수점","서울 성동구 예시로 7-1");
        assertThat(NaverDirectIdentityV2.matches(target,"합성식당 성수","예시로 7-1",null,"서울 성동구 성수동")).isTrue();
        for(String road:new String[]{"예시로 7","예시로 7-2","다른로 7-1","부산 중구 예시로 7-1"})
            assertThat(NaverDirectIdentityV2.matches(target,"합성식당 성수",road,null,"서울 성동구 성수동")).as(road).isFalse();
        for(String name:new String[]{"합성식당 도산","합성식당 성수 후","합성식당 본","다른식당 성수","<mark class=x>합성식당</mark> 성수"})
            assertThat(NaverDirectIdentityV2.matches(target,name,"예시로 7-1",null,"서울 성동구 성수동")).as(name).isFalse();
        assertThat(NaverDirectIdentityV2.matches(target,"합성식당 성수","예시로 7-1",null,"경기 성동구 성수동")).isFalse();
        assertThat(NaverDirectIdentityV2.matches(profile("합성식당 본점","서울 성동구 예시로 7"),"합성식당 본","서울 성동구 예시로 7",null,null)).isFalse();
    }
    @Test void explicitFloorUnitAndBuildingRemainConstraints() {
        var target=profile("합성식당 성수점","서울 성동구 예시로 7 2층 101호");
        assertThat(NaverDirectIdentityV2.matches(target,"합성식당 성수","서울 성동구 예시로 7 2층 101호 합성식당 성수",null,null)).isTrue();
        for(String suffix:new String[]{"","3층 101호","2층 102호","1, 2층 101호"})
            assertThat(NaverDirectIdentityV2.matches(target,"합성식당 성수","서울 성동구 예시로 7 "+suffix,null,null)).as(suffix).isFalse();
        var building=profile("합성식당 성수점","서울 성동구 예시로 7 가나빌딩");
        assertThat(NaverDirectIdentityV2.matches(building,"합성식당 성수","서울 성동구 예시로 7 다른빌딩",null,null)).isFalse();
        assertThat(NaverDirectIdentityV2.matches(profile("합성식당 성수점","서울 성동구 예시로 7"),"합성식당 성수","서울 성동구 예시로 7 부산 중구 다른로 9",null,null)).isFalse();
    }
    @Test void unknownAdministrativePrefixIsNotCorrectedAndLotUsesTheSameRecord() {
        var target=profile("유자당","전남 고흥군 고흥읍 여산당촌길 50-1");
        assertThat(NaverDirectIdentityV2.matches(target,"유자당","전남광주 고흥군 고흥읍 여산당촌길 50-1 유자당",null,null)).isFalse();
        var lot=new TargetProfile(new Target("합성식당",null,"서울 중구 예시동 33-4","FOOD",Instant.EPOCH),null);
        assertThat(NaverDirectIdentityV2.matches(lot,"합성식당",null,"예시동 33-4","서울 중구 예시동")).isTrue();
        assertThat(NaverDirectIdentityV2.matches(lot,"합성식당",null,"예시동 33-5","서울 중구 예시동")).isFalse();
    }
    @Test void anotherAddressCannotHideAnExplicitFloorConflict(){
        var target=new TargetProfile(new Target("합성식당 성수점","서울 성동구 예시로 7 2층","서울 성동구 예시동 1-1","FOOD",Instant.EPOCH),"성수점");
        assertThat(NaverDirectIdentityV2.matches(target,"합성식당 성수","서울 성동구 예시로 7 3층","서울 성동구 예시동 1-1",null)).isFalse();
        assertThat(NaverDirectIdentityV2.matches(target,"합성식당 성수","서울 성동구 예시로 7 2층","서울 성동구 예시동 1-1",null)).isTrue();
    }
    @Test void matchingAddressCannotHideAnotherExplicitRegionConflictWithoutCommonAddress() {
        var both=new TargetProfile(new Target("합성식당","서울 성동구 예시로 7","서울 성동구 예시동 1-1","FOOD",Instant.EPOCH),null);
        assertThat(NaverDirectIdentityV2.matches(both,"합성식당","부산 중구 예시로 7","서울 성동구 예시동 1-1",null)).isFalse();
        assertThat(NaverDirectIdentityV2.matches(both,"합성식당","서울 성동구 예시로 7","서울 중구 예시동 1-1",null)).isFalse();
        var road=profile("합성식당","서울 성동구 예시로 7");
        assertThat(NaverDirectIdentityV2.matches(road,"합성식당","서울 성동구 예시로 7","부산 중구 예시동 1-1",null)).isFalse();
        assertThat(NaverDirectIdentityV2.matches(road,"합성식당","서울 성동구 예시로 7","강남구 예시동 1-1",null)).isFalse();
        assertThat(NaverDirectIdentityV2.matches(road,"합성식당","서울 성동구 예시로 7",null,"부산 중구 예시동 1-1")).isFalse();
        assertThat(NaverDirectIdentityV2.matches(road,"합성식당","서울 성동구 예시로 7","성동구 예시동 1-1",null)).isTrue();
        var lot=new TargetProfile(new Target("합성식당",null,"서울 성동구 예시동 1-1","FOOD",Instant.EPOCH),null);
        assertThat(NaverDirectIdentityV2.matches(lot,"합성식당","부산 중구 예시로 7","서울 성동구 예시동 1-1",null)).isFalse();
        assertThat(NaverDirectIdentityV2.matches(both,"합성식당","서울 성동구 예시로 7","서울 성동구 예시동 1-1",null)).isTrue();
        assertThat(NaverDirectIdentityV2.matches(road,"합성식당","예시로 7","예시동 1-1","서울 성동구 성수동")).isTrue();
    }
    @Test void onlyTheClosedParserPinsAreExecutable() {
        assertThat(NaverParserVersion.fromPin("naver-public-html.v1")).isEqualTo(NaverParserVersion.V1);
        assertThat(NaverParserVersion.fromPin("naver-public-html.v2")).isEqualTo(NaverParserVersion.V2);
        assertThat(NaverParserVersion.fromPin("naver-public-html.v3")).isEqualTo(NaverParserVersion.V3);
        assertThat(NaverParserVersion.fromPin("naver-public-html.v4")).isEqualTo(NaverParserVersion.V4);
        assertThat(NaverParserVersion.fromPin("naver-public-html.v5")).isEqualTo(NaverParserVersion.V5);
        assertThatThrownBy(()->NaverParserVersion.fromPin("naver-public-html.v6")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->NaverParserVersion.fromPin(null)).isInstanceOf(IllegalArgumentException.class);
    }
}
