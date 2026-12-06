package com.pinpop.placeresolution.domain.region;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
class NaverNamedQueryPlanTest {
 @Test void QueryUsesCityDistrictWhileFullAddressAndTownRemainEvidence(){
  var a=NaverNamedQueryPlan.entry("헤이트커피","대구 중구 교동 82-8 1층",null);assertThat(a.query()).isEqualTo("헤이트커피 대구 중구");assertThat(a.addressEvidence()).isEqualTo("대구 중구 교동 82-8 1층");
  assertThat(NaverNamedQueryPlan.entry("우드리버브","대구 중구 국채보상로102길 60 1층",null).query()).isEqualTo("우드리버브 대구 중구");
  assertThat(NaverNamedQueryPlan.entry("헤이트커피",null,"교동").query()).isEqualTo("헤이트커피 교동");assertThat(NaverNamedQueryPlan.entry("교동짬뽕",null,null).query()).isEqualTo("교동짬뽕");
  assertThatThrownBy(()->NaverNamedQueryPlan.entry("가".repeat(171),null,null)).isInstanceOf(IllegalArgumentException.class).hasMessage("QUERY_TOO_LONG");
 }
 @Test void PrivateAssociationNeedsTheSameOwnerJobRevisionEntryWithoutFullAddressEquality(){
  var c=new NaverSourceAssociationPolicy.Context(UUID.randomUUID(),UUID.randomUUID(),1,"pc-1");
  assertThat(NaverSourceAssociationPolicy.mayAttach(c,c,true,false,NaverSourceAssociationPolicy.RegionComparison.UNVERIFIABLE)).isTrue();
  assertThat(NaverSourceAssociationPolicy.mayAttach(c,new NaverSourceAssociationPolicy.Context(c.owner(),c.job(),2,"pc-1"),true,false,NaverSourceAssociationPolicy.RegionComparison.MATCHED)).isFalse();
  assertThat(NaverSourceAssociationPolicy.mayAttach(c,new NaverSourceAssociationPolicy.Context(UUID.randomUUID(),c.job(),1,"pc-1"),true,false,NaverSourceAssociationPolicy.RegionComparison.MATCHED)).isFalse();
  assertThat(NaverSourceAssociationPolicy.mayAttach(c,c,true,true,NaverSourceAssociationPolicy.RegionComparison.MATCHED)).isFalse();
 }

 @Test void TownNeedsCityDistrictAndComparableEvidenceInsteadOfGuessingLegalAdminRelations(){
  var source=new NaverRegionComparison.Evidence("대구광역시",java.util.List.of("중구"),"교동",NaverRegionComparison.TownKind.LEGAL);
  var missing=new NaverRegionComparison.Evidence("대구광역시",java.util.List.of("중구"),null,NaverRegionComparison.TownKind.UNKNOWN);
  assertThat(NaverRegionComparison.compare(source,missing,false)).isEqualTo(NaverRegionComparison.Match.UNVERIFIABLE);
  var admin=new NaverRegionComparison.Evidence("대구광역시",java.util.List.of("중구"),"성내1동",NaverRegionComparison.TownKind.ADMINISTRATIVE);
  assertThat(NaverRegionComparison.compare(source,admin,false)).isEqualTo(NaverRegionComparison.Match.UNVERIFIABLE);
  assertThat(NaverRegionComparison.compare(source,admin,true)).isEqualTo(NaverRegionComparison.Match.MATCHED);
  var districtUnknown=new NaverRegionComparison.Evidence("대구광역시",java.util.List.of(),"교동",NaverRegionComparison.TownKind.LEGAL);
  assertThat(NaverRegionComparison.compare(districtUnknown,districtUnknown,false)).isEqualTo(NaverRegionComparison.Match.UNVERIFIABLE);
  var otherCity=new NaverRegionComparison.Evidence("서울특별시",java.util.List.of("중구"),"교동",NaverRegionComparison.TownKind.LEGAL);
  assertThat(NaverRegionComparison.compare(source,otherCity,true)).isEqualTo(NaverRegionComparison.Match.CONFLICTED);
  assertThat(NaverRegionComparison.selectable(NaverRegionComparison.Match.UNVERIFIABLE)).isTrue();assertThat(NaverRegionComparison.selectable(NaverRegionComparison.Match.CONFLICTED)).isFalse();
 }

 @Test void PartialAddressUsesAvailableExplicitCityDistrictWithoutLosingEitherEvidence(){
  for(String address:java.util.List.of("교동 82-8","교동","국채보상로102길 60 1층")){
   var p=NaverNamedQueryPlan.entry("헤이트커피",address,"대구 중구");assertThat(p.query()).isEqualTo("헤이트커피 대구 중구");assertThat(p.addressEvidence()).isEqualTo(address);assertThat(p.regionEvidence()).isEqualTo("대구 중구");
  }
  assertThat(NaverNamedQueryPlan.entry("헤이트커피","대구 중구 교동 82-8","서울 중구").query()).isEqualTo("헤이트커피 대구 중구");
  assertThat(NaverNamedQueryPlan.entry("헤이트커피","교동 82-8",null).query()).isEqualTo("헤이트커피");
 }

 @Test void PartialAddressUsesRicherSameRegionIncludingDistrictWithoutChangingEvidence(){
  for(String address:java.util.List.of("대구 교동 82-8","대구광역시 교동 82-8","대구")){
   var p=NaverNamedQueryPlan.entry("헤이트커피",address,"대구 중구");assertThat(p.query()).isEqualTo("헤이트커피 대구 중구");assertThat(p.addressEvidence()).isEqualTo(address);assertThat(p.regionEvidence()).isEqualTo("대구 중구");
  }
  var p=NaverNamedQueryPlan.entry("카페","경기 수원시 인계동 10","경기도 수원시 팔달구");assertThat(p.query()).isEqualTo("카페 경기도 수원시 팔달구");assertThat(p.addressEvidence()).isEqualTo("경기 수원시 인계동 10");
 }
 @Test void RicherRegionCannotOverwriteAConflictingAddressPrefix(){
  assertThat(NaverNamedQueryPlan.entry("카페","대구 교동 82-8","서울 중구").query()).isEqualTo("카페 대구");
  assertThat(NaverNamedQueryPlan.entry("카페","경기 수원시 인계동 10","경기 용인시 처인구").query()).isEqualTo("카페 경기 수원시");
  assertThat(NaverNamedQueryPlan.entry("카페","서울 중구 세종대로 1","서울 종로구").query()).isEqualTo("카페 서울 중구");
  assertThat(NaverNamedQueryPlan.entry("카페","대구 교동 82-8","교동").query()).isEqualTo("카페 대구");
 }

 @Test void KeepsObservedMunicipalityDistrictPrefixesWithoutInferringAProvince(){
  for(String region:java.util.List.of("수원시 영통구","수원시 영통구 교동","중구","양평군 양평읍")){
   var p=NaverNamedQueryPlan.entry("카페","교동 82-8",region);
   assertThat(p.query()).isEqualTo("카페 "+region.replace(" 교동", "").replace(" 양평읍", ""));
   assertThat(p.addressEvidence()).isEqualTo("교동 82-8");assertThat(p.regionEvidence()).isEqualTo(region);
  }
  assertThat(NaverNamedQueryPlan.entry("카페",null,"수원시 영통구 교동").query()).isEqualTo("카페 수원시 영통구");
  assertThat(NaverNamedQueryPlan.entry("카페","수원시 영통구 교동 82-8",null).query()).isEqualTo("카페 수원시 영통구");
  assertThat(NaverNamedQueryPlan.entry("카페","중구 교동 82-8",null).query()).isEqualTo("카페 중구");
  assertThat(NaverNamedQueryPlan.entry("카페","수원시 교동 10","교동").query()).isEqualTo("카페 수원시");
 }
 @Test void CombinesOnlyObservedCompatibleAdministrativeLevels(){
  assertThat(NaverNamedQueryPlan.entry("카페","수원시 교동 10","수원시 영통구").query()).isEqualTo("카페 수원시 영통구");
  assertThat(NaverNamedQueryPlan.entry("카페","경기 수원시 교동 10","수원시 영통구").query()).isEqualTo("카페 경기 수원시 영통구");
  assertThat(NaverNamedQueryPlan.entry("카페","수원시 교동 10","경기도 수원시 영통구").query()).isEqualTo("카페 경기도 수원시 영통구");
  assertThat(NaverNamedQueryPlan.entry("카페","경기 교동 10","수원시 영통구").query()).isEqualTo("카페 경기 수원시 영통구");
  assertThat(NaverNamedQueryPlan.entry("카페","영통구 교동 10","수원시 영통구").query()).isEqualTo("카페 수원시 영통구");
  for(String region:java.util.List.of("용인시 처인구","수원시 팔달구","충북 수원시 영통구"))
   assertThat(NaverNamedQueryPlan.entry("카페","경기 수원시 영통구 교동 10",region).query()).isEqualTo("카페 경기 수원시 영통구");
  assertThat(NaverNamedQueryPlan.entry("카페","수원시 교동 10","용인시 처인구").query()).isEqualTo("카페 수원시");
  assertThat(NaverNamedQueryPlan.entry("카페","중구 교동 10","서울 종로구").query()).isEqualTo("카페 중구");
 }


 @Test void SourceUsesOnlyExplicitCitiesWithoutChangingManualQueriesOrRawEvidence(){
  for(String city:java.util.List.of("서울","대구","부산광역시","세종특별자치시","수원시"))
   assertThat(NaverNamedQueryPlan.sourceEntry("카페",null,city).query()).isEqualTo(city+" 카페");
  for(String region:java.util.List.of("경기도","양평군","중구","교동","합정역","수원"))
   assertThat(NaverNamedQueryPlan.sourceEntry("카페",null,region).query()).isEqualTo("카페");
  var city=NaverNamedQueryPlan.sourceEntry("카페",null,"경기도 수원시 영통구");
  assertThat(city.query()).isEqualTo("수원시 카페");assertThat(city.regionEvidence()).isEqualTo("경기도 수원시 영통구");
  assertThat(NaverNamedQueryPlan.sourceEntry("카페","경기도 양평군 양평읍 시민로 10",null).query()).isEqualTo("경기도 양평군 카페");
  assertThat(NaverNamedQueryPlan.entry("카페",null,"양평군").query()).isEqualTo("카페 양평군");
  assertThat(NaverNamedQueryPlan.sourceQueryBasis("카페",null,"대구")).isEqualTo("EXPLICIT_CITY");
  assertThat(NaverNamedQueryPlan.sourceQueryBasis("카페",null,"경기도")).isEqualTo("NAME_ONLY");
  assertThat(NaverNamedQueryPlan.sourceQueryBasis("카페","대구 중구 동문동 4-19",null)).isEqualTo("ADDRESS_ADMIN");
 }

}
