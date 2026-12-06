package com.pinpop.placeidentity.application.port.in;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import java.math.BigDecimal;
import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.*;
class NeutralIdentityKeysTest {
    @Test void OwnerFullNameBranchAddressAndTupleRemainIdentity(){
        var owner=UUID.randomUUID();var a=new NeutralIdentityKeys.Tuple(owner," <b>카페</b>  A (교동점) ",NeutralIdentityKeys.AddressKind.ROAD,"대구  중구 국채보상로 60 1층");
        var b=new NeutralIdentityKeys.Tuple(owner,"카페 A (교동점)",NeutralIdentityKeys.AddressKind.ROAD,"대구광역시 중구 국채보상로 60 1층");
        assertThat(a).isEqualTo(b);assertThat(a.identityDigest()).isEqualTo(b.identityDigest());
        assertThat(a.identityDigest()).isNotEqualTo(new NeutralIdentityKeys.Tuple(UUID.randomUUID(),a.name(),a.addressKind(),a.addressTuple()).identityDigest());
        assertThat(a.identityDigest()).isNotEqualTo(new NeutralIdentityKeys.Tuple(owner,"카페 A",a.addressKind(),a.addressTuple()).identityDigest());
        var upstairs=new NeutralIdentityKeys.Tuple(owner,a.name(),a.addressKind(),"대구 중구 국채보상로 60 2층");
        assertThat(a.identityDigest()).isNotEqualTo(upstairs.identityDigest());assertThat(a.rewardDigest("대구 중구 국채보상로 60")).isEqualTo(upstairs.rewardDigest("대구광역시 중구 국채보상로 60"));
    }
    @Test void AddressFragmentsCannotBecomePermanentIdentityKeys(){
        var owner=UUID.randomUUID();
        for(String address:new String[]{"중구 공평동 82-8","대구 공평동 82-8","중구 국채보상로 60","경기도 한누리로 60"}){
            var kind=address.contains("공평동")?NeutralIdentityKeys.AddressKind.LOT:NeutralIdentityKeys.AddressKind.ROAD;
            assertThatThrownBy(()->new NeutralIdentityKeys.Tuple(owner,"카페",kind,address)).isInstanceOf(IllegalArgumentException.class).hasMessage("incomplete identity address");
        }
        assertThat(new NeutralIdentityKeys.Tuple(owner,"카페",NeutralIdentityKeys.AddressKind.ROAD,"세종 한누리대로 60").addressTuple()).isEqualTo("세종특별자치시 한누리대로 60");
    }

    @Test void permanentIdentityAndRewardKeysAcceptCanonicalNaverRoadCharacters() {
        var owner=UUID.randomUUID();
        for(String road:java.util.List.of("5·18대로","AI로","A1길","국채보상로102길")) {
            String building="광주 서구 "+road+" 123";
            var tuple=new NeutralIdentityKeys.Tuple(owner,"카페",NeutralIdentityKeys.AddressKind.ROAD,building+" 1층");
            assertThat(tuple.addressTuple()).isEqualTo("광주광역시 서구 "+road+" 123 1층");
            assertThat(tuple.identityDigest()).isEqualTo(new NeutralIdentityKeys.Tuple(owner,"카페",NeutralIdentityKeys.AddressKind.ROAD,tuple.addressTuple()).identityDigest());
            assertThat(tuple.rewardDigest(building)).isEqualTo(tuple.rewardDigest("광주광역시 서구 "+road+" 123"));
        }
        for(String address:java.util.List.of("서구 5·18대로 123","광주 5·18대로 123","광주 서구 5·18대로","광주 서구 5/18대로 123"))
            assertThatThrownBy(()->new NeutralIdentityKeys.Tuple(owner,"카페",NeutralIdentityKeys.AddressKind.ROAD,address)).isInstanceOf(IllegalArgumentException.class).hasMessage("incomplete identity address");
    }
    @Test void dottedRoadAddressesRetainExactIdentityAndRewardTuples() {
        var owner=UUID.randomUUID();
        for(String road:java.util.List.of("4.19로","4.19로13길")) {
            String building="서울 강북구 "+road+" 23-3";
            var tuple=new NeutralIdentityKeys.Tuple(owner,"합성 장소",NeutralIdentityKeys.AddressKind.ROAD,building+" 1층");
            assertThat(tuple.addressTuple()).isEqualTo("서울특별시 강북구 "+road+" 23-3 1층");
            var canonical=new NeutralIdentityKeys.Tuple(owner,"합성 장소",NeutralIdentityKeys.AddressKind.ROAD,tuple.addressTuple());
            assertThat(tuple.identityDigest()).isEqualTo(canonical.identityDigest());
            assertThat(tuple.rewardDigest(building)).isEqualTo(canonical.rewardDigest("서울특별시 강북구 "+road+" 23-3"));
            var middleDot=new NeutralIdentityKeys.Tuple(owner,"합성 장소",NeutralIdentityKeys.AddressKind.ROAD,building.replace('.', '·')+" 1층");
            assertThat(tuple.identityDigest()).isNotEqualTo(middleDot.identityDigest());
            assertThat(tuple.rewardDigest(building)).isNotEqualTo(middleDot.rewardDigest(building.replace('.', '·')));
        }
        for(String address:java.util.List.of("강북구 4.19로 114","서울 4.19로 114","서울 강북구 4.19로","서울 강북구 4/19로 114"))
            assertThatThrownBy(()->new NeutralIdentityKeys.Tuple(owner,"합성 장소",NeutralIdentityKeys.AddressKind.ROAD,address))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("incomplete identity address");
    }
    @Test void slashAlternativesCannotBecomePermanentIdentityOrRewardKeys() {
        var owner=UUID.randomUUID();
        for(var kind:NeutralIdentityKeys.AddressKind.values()) {
            String building=kind==NeutralIdentityKeys.AddressKind.ROAD
                ? "서울 강북구 4.19로 114" : "대구 중구 공평동 82-8";
            var tuple=new NeutralIdentityKeys.Tuple(owner,"합성 장소",kind,building+" 1층 101호");
            assertThat(tuple.identityDigest()).isEqualTo(new NeutralIdentityKeys.Tuple(owner,"합성 장소",kind,tuple.addressTuple()).identityDigest());
            assertThat(tuple.rewardDigest(building)).hasSize(64);
            for(String suffix:java.util.List.of(" / 116"," /116"," 1층 / 116"," 1층 101호 / 102호")) {
                assertThatThrownBy(()->new NeutralIdentityKeys.Tuple(owner,"합성 장소",kind,building+suffix))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("incomplete identity address");
                assertThatThrownBy(()->tuple.rewardDigest(building+suffix))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("incomplete reward address");
            }
        }
    }
    @Test void FloorDistanceAndProvenanceConflictsCannotAutoMerge(){
        BigDecimal x=new BigDecimal("128.6"),y=new BigDecimal("35.9");
        assertThat(NeutralIdentityKeys.automaticReuseAllowed(Match.MATCHED,Match.MATCHED,x,y,CoordinateKind.NAVER_POI,x,y,CoordinateKind.NAVER_POI)).isTrue();
        assertThat(NeutralIdentityKeys.automaticReuseAllowed(Match.CONFLICTED,Match.NOT_CONSTRAINED,x,y,CoordinateKind.NAVER_POI,x,y,CoordinateKind.NAVER_POI)).isFalse();
        assertThat(NeutralIdentityKeys.automaticReuseAllowed(Match.MATCHED,Match.MATCHED,x,y,CoordinateKind.NAVER_POI,x,y,CoordinateKind.ADDRESS_GEOCODE)).isFalse();
        assertThat(NeutralIdentityKeys.automaticReuseAllowed(Match.MATCHED,Match.MATCHED,x,y,CoordinateKind.NAVER_POI,x.add(new BigDecimal("0.001")),y,CoordinateKind.NAVER_POI)).isFalse();
    }
}
