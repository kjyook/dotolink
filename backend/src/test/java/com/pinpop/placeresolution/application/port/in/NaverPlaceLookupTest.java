package com.pinpop.placeresolution.application.port.in;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
class NaverPlaceLookupTest {
 @Test void EmptyTimeoutQuotaAndAuthenticationRemainDistinct(){
  var empty=new NaverPlaceLookup(NaverPlaceLookup.Status.NO_CANDIDATE,NaverPlaceLookup.Reason.PROVIDER_ZERO_RESULTS,false,List.of(),null);assertThat(empty.diagnostic()).isNull();
  var auth=new PlaceProviderDiagnostic(PlaceProviderDiagnostic.Stage.NAVER_LOCAL,PlaceProviderDiagnostic.Code.AUTHENTICATION_FAILED,false);
  assertThat(NaverProviderProblem.of(auth).code()).isEqualTo(NaverProviderProblem.Code.PLACE_PROVIDER_UNAVAILABLE);
  assertThat(new NaverPlaceLookup(NaverPlaceLookup.Status.FAILED,NaverPlaceLookup.Reason.PLACE_PROVIDER_FAILED,false,List.of(),auth).retryable()).isFalse();
  assertThatThrownBy(()->new NaverPlaceLookup(NaverPlaceLookup.Status.NO_CANDIDATE,NaverPlaceLookup.Reason.PROVIDER_ZERO_RESULTS,false,List.of(),auth)).isInstanceOf(IllegalArgumentException.class);
  var quota=new PlaceProviderDiagnostic(PlaceProviderDiagnostic.Stage.NAVER_LOCAL,PlaceProviderDiagnostic.Code.QUOTA_REJECTED,false);
  assertThatThrownBy(()->new NaverPlaceLookup(NaverPlaceLookup.Status.RATE_LIMITED,NaverPlaceLookup.Reason.PLACE_PROVIDER_RATE_LIMITED,true,List.of(),quota)).isInstanceOf(IllegalArgumentException.class);
  var timeout=new PlaceProviderDiagnostic(PlaceProviderDiagnostic.Stage.NAVER_LOCAL,PlaceProviderDiagnostic.Code.TRANSPORT_TIMEOUT,true);
  assertThat(new NaverPlaceLookup(NaverPlaceLookup.Status.TIMED_OUT,NaverPlaceLookup.Reason.PLACE_PROVIDER_TIMEOUT,true,List.of(),timeout).status()).isEqualTo(NaverPlaceLookup.Status.TIMED_OUT);
 }

 @Test void LookupRejectsWrongRegionsButRetainsFloorAndUnitConflicts(){
  for(var match:java.util.List.of(NaverPlaceCandidate.Match.MATCHED,NaverPlaceCandidate.Match.UNVERIFIABLE,NaverPlaceCandidate.Match.NOT_CONSTRAINED))assertThat(new NaverPlaceLookup(NaverPlaceLookup.Status.SINGLE_CANDIDATE,null,false,List.of(candidate(match)),null).candidates()).hasSize(1);
  assertThatThrownBy(()->new NaverPlaceLookup(NaverPlaceLookup.Status.SINGLE_CANDIDATE,null,false,List.of(candidate(NaverPlaceCandidate.Match.CONFLICTED)),null)).isInstanceOf(IllegalArgumentException.class);
 }
 private static NaverPlaceCandidate candidate(NaverPlaceCandidate.Match region){
  return new NaverPlaceCandidate("a","pc-1","카페",null,NaverPlaceCandidate.LibraryCategory.OTHER,"saved-place-library-category.v2","대구 중구",null,region,new NaverPlaceCandidate.FloorUnitMatch(NaverPlaceCandidate.Match.CONFLICTED,NaverPlaceCandidate.Match.CONFLICTED),null,null,null,null,null,NaverPlaceCandidate.IdentitySelection.NEW,List.of(),new NaverPlaceCandidate.MapAction("NAVER",NaverPlaceCandidate.MapActionMode.SEARCH,"https://map.naver.com/p/search/"+java.net.URLEncoder.encode("카페 대구 중구",java.nio.charset.StandardCharsets.UTF_8).replace("+","%20"),NaverPlaceCandidate.MapActionProvenance.NAME_ADDRESS),NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL,"a".repeat(64),"profile-1",java.util.UUID.randomUUID(),com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection("카페","대구 중구",null).publicId().value(),"NAVER_LOCAL_PUBLIC_V1",NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL);
 }

}
