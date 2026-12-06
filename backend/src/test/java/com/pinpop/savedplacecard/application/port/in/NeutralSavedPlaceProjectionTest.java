package com.pinpop.savedplacecard.application.port.in;

import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.pinpop.savedplacecard.application.port.in.NeutralSavedPlaceProjection.*;

class NeutralSavedPlaceProjectionTest {
    @Test void basicReaderRetainsCanonicalCoordinateCategoryAndNoEnrichment() {
        var coordinate=new Coordinate(new BigDecimal("35.871234567890123"),new BigDecimal("128.601234567890123"),CoordinateKind.NAVER_POI);
        var observation=observation(coordinate,"카페>디저트");
        var card=new NeutralSavedPlaceProjection(UUID.randomUUID(),UUID.randomUUID(),IdentityStatus.CONFIRMED,UUID.randomUUID(),RewardEligibility.ELIGIBLE,observation,1);
        assertThat(card.latitude()).isEqualTo("35.871234567890123");assertThat(card.longitude()).isEqualTo("128.601234567890123");
        assertThat(card.category()).isEqualTo(new Category("카페>디저트",null,null));assertThat(card.displayCategoryLabel()).isEqualTo("디저트");
        assertThat(card.enrichmentEligible()).isFalse();assertThat(card.toString()).isEqualTo("NeutralSavedPlaceProjection[redacted]");
        var missing=new NeutralSavedPlaceProjection(UUID.randomUUID(),UUID.randomUUID(),IdentityStatus.PROVISIONAL,null,RewardEligibility.IDENTITY_NOT_CONFIRMED,observation(null,null),1);
        assertThat(missing.latitude()).isNull();assertThat(missing.longitude()).isNull();assertThat(missing.displayCategoryLabel()).isEqualTo("기타");
    }
    @Test void rejectsLegacyIdentifiersGroupsAndUnnormalisedCoordinates() {
        assertThatThrownBy(()->new Category("카페","CE7",null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new Alias("NAVER",UUID.randomUUID().toString())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new Coordinate(new BigDecimal("358700000"),new BigDecimal("1286000000"),CoordinateKind.NAVER_POI)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new NeutralSavedPlaceProjection(UUID.nameUUIDFromBytes(new byte[]{1}),UUID.randomUUID(),IdentityStatus.CONFIRMED,null,RewardEligibility.ELIGIBLE,observation(null,null),1)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void provisionalIdentityNeverOffersVisits() {
        var observation=observation(null,null);
        assertThat(new NeutralSavedPlaceProjection(UUID.randomUUID(),UUID.randomUUID(),IdentityStatus.PROVISIONAL,null,RewardEligibility.IDENTITY_NOT_CONFIRMED,observation,1).visitAvailability()).isEqualTo(RewardEligibility.IDENTITY_NOT_CONFIRMED);
        for(var availability:java.util.List.of(RewardEligibility.ELIGIBLE,RewardEligibility.LOCATION_UNVERIFIED))assertThatThrownBy(()->new NeutralSavedPlaceProjection(UUID.randomUUID(),UUID.randomUUID(),IdentityStatus.PROVISIONAL,null,availability,observation,1)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void locationEligibilityRequiresConfirmedRewardGroupAndPoi() {
        var id=UUID.randomUUID();var poi=new Coordinate(new BigDecimal("37.5666103"),new BigDecimal("126.9873882"),CoordinateKind.NAVER_POI);var building=new Coordinate(poi.lat(),poi.lng(),CoordinateKind.ADDRESS_GEOCODE);
        assertThatThrownBy(()->new NeutralSavedPlaceProjection(id,UUID.randomUUID(),IdentityStatus.CONFIRMED,null,RewardEligibility.ELIGIBLE,observation(poi,null),1)).isInstanceOf(IllegalArgumentException.class);
        for(Coordinate point:new Coordinate[]{null,building})assertThatThrownBy(()->new NeutralSavedPlaceProjection(id,UUID.randomUUID(),IdentityStatus.CONFIRMED,UUID.randomUUID(),RewardEligibility.ELIGIBLE,observation(point,null),1)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new NeutralSavedPlaceProjection(id,UUID.randomUUID(),IdentityStatus.CONFIRMED,UUID.randomUUID(),RewardEligibility.LOCATION_UNVERIFIED,observation(building,null),1).visitAvailability()).isEqualTo(RewardEligibility.LOCATION_UNVERIFIED);
    }
    @Test void locationUnverifiedRequiresConfirmedRewardsAndNoPoi() {
        var poi=new Coordinate(new BigDecimal("37.5666103"),new BigDecimal("126.9873882"),CoordinateKind.NAVER_POI);var building=new Coordinate(poi.lat(),poi.lng(),CoordinateKind.ADDRESS_GEOCODE);
        for(Coordinate point:new Coordinate[]{null,building}) {
            assertThat(new NeutralSavedPlaceProjection(UUID.randomUUID(),UUID.randomUUID(),IdentityStatus.CONFIRMED,UUID.randomUUID(),RewardEligibility.LOCATION_UNVERIFIED,observation(point,null),1).visitAvailability()).isEqualTo(RewardEligibility.LOCATION_UNVERIFIED);
            assertThatThrownBy(()->new NeutralSavedPlaceProjection(UUID.randomUUID(),UUID.randomUUID(),IdentityStatus.CONFIRMED,null,RewardEligibility.LOCATION_UNVERIFIED,observation(point,null),1)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(()->new NeutralSavedPlaceProjection(UUID.randomUUID(),UUID.randomUUID(),IdentityStatus.CONFIRMED,UUID.randomUUID(),RewardEligibility.LOCATION_UNVERIFIED,observation(poi,null),1)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void savedNavigationRequiresItsObservationPointListingAndProvenance() {
        var point=new Coordinate(new BigDecimal("37.5666103"),new BigDecimal("126.9873882"),CoordinateKind.NAVER_POI);
        var action=new MapAction("NAVER",MapActionMode.COORDINATE,"https://map.naver.com/p?c=126.9873882,37.5666103",MapActionProvenance.NAVER_POI);
        assertThat(navigate(point,null,null,action,EvidenceKind.NAVER_LOCAL).coordinate()).isEqualTo(point);
        assertThatThrownBy(()->navigate(null,null,null,action,EvidenceKind.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->navigate(new Coordinate(point.lat(),point.lng(),CoordinateKind.ADDRESS_GEOCODE),null,null,action,EvidenceKind.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->navigate(point,null,null,new MapAction("NAVER",MapActionMode.COORDINATE,"https://map.naver.com/p?c=128.6,35.87",MapActionProvenance.NAVER_POI),EvidenceKind.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class);
        var anchor="https://m.place.naver.com/restaurant/123/home";var exact=new MapAction("NAVER",MapActionMode.EXACT_PLACE,"https://map.naver.com/p/entry/place/123",MapActionProvenance.SERP_ADDRESS_BLOCK);
        assertThat(navigate(null,null,anchor,exact,EvidenceKind.SERP_ADDRESS_BLOCK).mapAction()).isEqualTo(exact);
        assertThatThrownBy(()->navigate(null,null,null,exact,EvidenceKind.SERP_ADDRESS_BLOCK)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->navigate(null,new Alias("NAVER","456"),anchor,exact,EvidenceKind.SERP_ADDRESS_BLOCK)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->navigate(null,null,"https://map.naver.com/p/entry/place/456",exact,EvidenceKind.SERP_ADDRESS_BLOCK)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->navigate(null,null,anchor,exact,EvidenceKind.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->navigate(null,null,anchor+"?synthetic-private=%",exact,EvidenceKind.SERP_ADDRESS_BLOCK)).isInstanceOf(IllegalArgumentException.class).hasMessage("invalid Naver listing URL").hasNoCause();
    }
    @Test void searchNavigationRequiresTheObservedFullNameAndAddress() {
        String name="카페",address="대구 중구";
        for(String query:java.util.List.of(name+" "+address,"  "+name+"   "+address+"  ",java.text.Normalizer.normalize(name+" "+address,java.text.Normalizer.Form.NFD),name+"\uFEFF"+address)) {
            var action=new MapAction("NAVER",MapActionMode.SEARCH,searchUrl(query),MapActionProvenance.NAME_ADDRESS);
            assertThat(navigate(null,null,null,action,EvidenceKind.NAVER_LOCAL).mapAction()).isEqualTo(action);
        }
        for(String query:java.util.List.of("다른카페 "+address,name+" 대구",name,address)) {
            var action=new MapAction("NAVER",MapActionMode.SEARCH,searchUrl(query),MapActionProvenance.NAME_ADDRESS);
            assertThatThrownBy(()->navigate(null,null,null,action,EvidenceKind.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class).hasMessage("inconsistent Naver map search").hasNoCause();
        }
        for(String url:java.util.List.of("https://map.naver.com/p/search/%",searchUrl(name+" "+address)+"/home")) {
            var action=new MapAction("NAVER",MapActionMode.SEARCH,url,MapActionProvenance.NAME_ADDRESS);
            assertThatThrownBy(()->navigate(null,null,null,action,EvidenceKind.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class).hasMessage("inconsistent Naver map search").hasNoCause();
        }
    }
    @Test void malformedUtf8SearchCannotImpersonateAReplacementCharacterName() {
        String address="대구 중구 국채보상로102길 60";
        var invalid=new MapAction("NAVER",MapActionMode.SEARCH,searchUrl("카페� "+address).replace("%EF%BF%BD","%FF"),MapActionProvenance.NAME_ADDRESS);
        assertThatThrownBy(()->new Observation("카페�",null,LibraryCategory.OTHER,"saved-place-library-category.v2",address,null,null,null,null,null,invalid,EvidenceKind.NAVER_LOCAL,"a".repeat(64),"profile-1",UUID.randomUUID())).isInstanceOf(IllegalArgumentException.class).hasMessage("inconsistent Naver map search").hasNoCause();
    }

    @Test void savedAliasesRequireActualAnchorsForSearchAndCoordinateActions() {
        var base=observation(null,null);var alias=new Alias("NAVER","123");
        assertThatThrownBy(()->navigate(null,alias,null,base.mapAction(),base.evidenceKind())).isInstanceOf(IllegalArgumentException.class);
        var search=new MapAction("NAVER",MapActionMode.SEARCH,searchUrl("카페 대구 중구"),MapActionProvenance.NAME_ADDRESS);
        for(String anchor:java.util.List.of("https://map.naver.com/p/entry/place/123","https://m.place.naver.com/restaurant/123/home?x=1")) {
            assertThat(navigate(null,alias,anchor,search,EvidenceKind.NAVER_LOCAL).externalAlias()).isEqualTo(alias);
            assertThat(navigate(null,null,anchor,search,EvidenceKind.NAVER_LOCAL).externalAlias()).isNull();
            assertThatThrownBy(()->navigate(null,new Alias("NAVER","456"),anchor,search,EvidenceKind.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class);
        }
        var point=new Coordinate(new BigDecimal("35.87"),new BigDecimal("128.6"),CoordinateKind.NAVER_POI);
        var action=new MapAction("NAVER",MapActionMode.COORDINATE,"https://map.naver.com/p?c=128.6,35.87",MapActionProvenance.NAVER_POI);
        assertThatThrownBy(()->navigate(point,alias,null,action,EvidenceKind.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void cardUuidIsAlreadyRequiredIndependentlyOfPlaceUuidVersion() {
        var observation=observation(null,null);var placeId=UUID.randomUUID();
        assertThatNullPointerException().isThrownBy(()->new NeutralSavedPlaceProjection(placeId,null,IdentityStatus.PROVISIONAL,null,RewardEligibility.IDENTITY_NOT_CONFIRMED,observation,1));
        for(UUID cardId:java.util.List.of(UUID.nameUUIDFromBytes(new byte[]{1}),UUID.fromString("11111111-1111-7111-8111-111111111111")))
            assertThat(new NeutralSavedPlaceProjection(placeId,cardId,IdentityStatus.PROVISIONAL,null,RewardEligibility.IDENTITY_NOT_CONFIRMED,observation,1).cardId()).isEqualTo(cardId);
    }
    @Test void savedHomepageMatchesTheSharedUnicodeWhitespaceRule() {
        for(String url:java.util.List.of("https://example.com","https://example.com/카페?q=1#home"))assertThat(website(url).websiteUrl()).isEqualTo(url);
        for(String url:java.util.List.of("https://","http://example.com","https://example.com/a b","https://example.com/a\u00a0b","https://example.com/a\uFEFFb","https://example.com/"+"x".repeat(4096)))assertThatThrownBy(()->website(url)).isInstanceOf(IllegalArgumentException.class);
    }
    private static Observation website(String url) {
        var o=observation(null,null);return new Observation(o.name(),o.providerCategoryRaw(),o.libraryCategory(),o.categoryPolicyVersion(),o.roadAddress(),o.lotAddress(),o.coordinate(),o.externalAlias(),url,o.observedPlaceUrl(),o.mapAction(),o.evidenceKind(),o.observationDigest(),o.rightsProfileId(),o.dataEpoch());
    }

    @Test void allSavedUrlsRejectRawUnicodeWhitespaceButKeepEncodedTracking() {
        String anchor="https://map.naver.com/p/entry/place/123";String search=searchUrl("카페 대구 중구");
        var action=new MapAction("NAVER",MapActionMode.SEARCH,search,MapActionProvenance.NAME_ADDRESS);
        for(String suffix:java.util.List.of("?tracking=x\u00a0y","?tracking=x\uFEFFy")) {
            assertThatThrownBy(()->new MapAction("NAVER",MapActionMode.SEARCH,search+suffix,MapActionProvenance.NAME_ADDRESS)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(()->navigate(null,null,anchor+suffix,action,EvidenceKind.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class);
        }
        var encoded=new MapAction("NAVER",MapActionMode.SEARCH,search+"?tracking=x%20y",MapActionProvenance.NAME_ADDRESS);
        assertThat(navigate(null,null,anchor+"?tracking=x%20y",encoded,EvidenceKind.NAVER_LOCAL).observedPlaceUrl()).isEqualTo(anchor+"?tracking=x%20y");
    }
    @Test void serpPoiRequiresObservedPlaceAnchorForEveryNavigationMode() {
        var poi=new Coordinate(new BigDecimal("35.87"),new BigDecimal("128.6"),CoordinateKind.NAVER_POI);
        var coordinateAction=new MapAction("NAVER",MapActionMode.COORDINATE,"https://map.naver.com/p?c=128.6,35.87",MapActionProvenance.NAVER_POI);
        var search=new MapAction("NAVER",MapActionMode.SEARCH,searchUrl("카페 대구 중구"),MapActionProvenance.NAME_ADDRESS);
        String anchor="https://m.place.naver.com/restaurant/123/home";
        for(var action:java.util.List.of(search,coordinateAction)) {
            assertThatThrownBy(()->navigate(poi,null,null,action,EvidenceKind.SERP_ADDRESS_BLOCK))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("inconsistent Naver map observation").hasNoCause();
            assertThat(navigate(poi,null,anchor,action,EvidenceKind.SERP_ADDRESS_BLOCK).coordinate()).isEqualTo(poi);
            assertThat(navigate(poi,new Alias("NAVER","123"),anchor,action,EvidenceKind.SERP_ADDRESS_BLOCK).externalAlias()).isEqualTo(new Alias("NAVER","123"));
            assertThatThrownBy(()->navigate(poi,new Alias("NAVER","456"),anchor,action,EvidenceKind.SERP_ADDRESS_BLOCK)).isInstanceOf(IllegalArgumentException.class);
            assertThat(navigate(poi,null,null,action,EvidenceKind.NAVER_LOCAL).coordinate()).isEqualTo(poi);
        }
        var addressPoint=new Coordinate(poi.lat(),poi.lng(),CoordinateKind.ADDRESS_GEOCODE);
        var addressAction=new MapAction("NAVER",MapActionMode.COORDINATE,coordinateAction.url(),MapActionProvenance.ADDRESS_GEOCODE);
        for(var action:java.util.List.of(search,addressAction))
            assertThat(navigate(addressPoint,null,null,action,EvidenceKind.SERP_ADDRESS_BLOCK).coordinate()).isEqualTo(addressPoint);
        assertThat(navigate(null,null,null,search,EvidenceKind.SERP_ADDRESS_BLOCK).coordinate()).isNull();
    }
    private static String searchUrl(String query) {return "https://map.naver.com/p/search/"+java.net.URLEncoder.encode(query,java.nio.charset.StandardCharsets.UTF_8).replace("+","%20");}
    private static Observation navigate(Coordinate coordinate,Alias alias,String anchor,MapAction action,EvidenceKind evidence) {
        return new Observation("카페",null,LibraryCategory.OTHER,"saved-place-library-category.v2","대구 중구",null,coordinate,alias,null,anchor,action,evidence,"a".repeat(64),"profile-1",UUID.randomUUID());
    }
    private static Observation observation(Coordinate coordinate,String category) {
        return new Observation("카페",category,category==null?LibraryCategory.OTHER:LibraryCategory.CAFE,"saved-place-library-category.v2","대구 중구 국채보상로102길 60",null,coordinate,null,null,null,new MapAction("NAVER",MapActionMode.SEARCH,"https://map.naver.com/p/search/"+java.net.URLEncoder.encode("카페 대구 중구 국채보상로102길 60",java.nio.charset.StandardCharsets.UTF_8).replace("+","%20"),MapActionProvenance.NAME_ADDRESS),EvidenceKind.NAVER_LOCAL,"a".repeat(64),"profile-1",UUID.randomUUID());
    }

    @Test void generalRewardUuidsAndUnicodeCategoryLabelsMatchTheSharedProjection() {
        for(UUID reward:java.util.List.of(UUID.nameUUIDFromBytes(new byte[]{1}),UUID.fromString("11111111-1111-7111-8111-111111111111"))) {
            var card=new NeutralSavedPlaceProjection(UUID.randomUUID(),UUID.randomUUID(),IdentityStatus.CONFIRMED,reward,RewardEligibility.LOCATION_UNVERIFIED,observation(null,"카페>\u00a0디저트\uFEFF>\u2007"),1);
            assertThat(card.rewardGroupId()).isEqualTo(reward);assertThat(card.displayCategoryLabel()).isEqualTo("디저트");
        }
    }

}
