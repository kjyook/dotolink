package com.pinpop.placeresolution.application.port.in;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate.*;

class NaverPlaceCandidateTest {
    @Test void canonicalCoordinateIsAcceptedOnceWithoutScalingAndMissingCoordinateKeepsPlace() {
        var pair = new Coordinate(new BigDecimal("35.871234567890123"), new BigDecimal("128.601234567890123"), CoordinateKind.NAVER_POI);
        assertThat(pair.lat().toPlainString()).isEqualTo("35.871234567890123");
        assertThat(pair.lng().toPlainString()).isEqualTo("128.601234567890123");
        assertThat(candidate(pair).coordinate()).isEqualTo(pair);
        assertThat(candidate(null).coordinate()).isNull();
        assertThatThrownBy(() -> new Coordinate(new BigDecimal("35.8712345678901231"), new BigDecimal("128.6"), CoordinateKind.NAVER_POI)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Coordinate(new BigDecimal("128.6"), new BigDecimal("35.87"), CoordinateKind.NAVER_POI)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Coordinate(new BigDecimal("358700000"), new BigDecimal("1286000000"), CoordinateKind.NAVER_POI)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void internalUuidNeverBecomesExternalListingAliasOrExactPlaceUrl() {
        String uuid = UUID.randomUUID().toString();
        assertThatThrownBy(() -> new Alias("NAVER", uuid)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Alias("KAKAO", "123")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MapAction("NAVER", MapActionMode.EXACT_PLACE, "https://map.naver.com/p/entry/place/" + uuid, MapActionProvenance.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MapAction("NAVER", MapActionMode.EXACT_PLACE, "https://example.com", MapActionProvenance.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new MapAction("NAVER", MapActionMode.EXACT_PLACE, "https://m.place.naver.com/restaurant/123/home", MapActionProvenance.SERP_ADDRESS_BLOCK).mode()).isEqualTo(MapActionMode.EXACT_PLACE);
    }
    @Test void identityOptionsRequireOwnerCardRevisionAndUuidV4Representation() {
        var id = UUID.randomUUID();
        assertThat(new IdentityOption(id, UUID.randomUUID(), 1, "카페", "대구 중구").placeId()).isEqualTo(id);
        assertThatThrownBy(() -> new IdentityOption(UUID.nameUUIDFromBytes(new byte[]{1}), UUID.randomUUID(), 1, "카페", "대구 중구")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IdentityOption(id, UUID.randomUUID(), 0, "카페", "대구 중구")).isInstanceOf(IllegalArgumentException.class);
        assertThat(candidate(null).toString()).isEqualTo("NaverPlaceCandidate[redacted]");
    }
    @Test void mapActionsRequireThisObservedListingOrCoordinateAndProvenance() {
        var point=new Coordinate(new BigDecimal("37.5666103"),new BigDecimal("126.9873882"),CoordinateKind.NAVER_POI);
        var action=new MapAction("NAVER",MapActionMode.COORDINATE,"https://map.naver.com/p?c=126.987388200,37.566610300",MapActionProvenance.NAVER_POI);
        assertThat(navigate(point,null,null,action,EvidenceKind.NAVER_LOCAL).coordinate()).isEqualTo(point);
        assertThatThrownBy(()->navigate(null,null,null,action,EvidenceKind.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->navigate(new Coordinate(point.lat(),point.lng(),CoordinateKind.ADDRESS_GEOCODE),null,null,action,EvidenceKind.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class);
        for(String url:List.of("https://map.naver.com/p?c=128.6,35.87","https://map.naver.com/p?c=126.9873882,37.5666103&c=128.6,35.87","https://map.naver.com/p?c=126.987388200000001,37.5666103"))assertThatThrownBy(()->navigate(point,null,null,new MapAction("NAVER",MapActionMode.COORDINATE,url,MapActionProvenance.NAVER_POI),EvidenceKind.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class);
        var anchor="https://m.place.naver.com/restaurant/123/home?x=1";
        var exact=new MapAction("NAVER",MapActionMode.EXACT_PLACE,"https://map.naver.com/p/entry/place/123?x=2",MapActionProvenance.SERP_ADDRESS_BLOCK);
        assertThat(navigate(null,null,anchor,exact,EvidenceKind.SERP_ADDRESS_BLOCK).externalAlias()).isNull();
        assertThatThrownBy(()->navigate(null,null,null,exact,EvidenceKind.SERP_ADDRESS_BLOCK)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->navigate(null,new Alias("NAVER","456"),anchor,exact,EvidenceKind.SERP_ADDRESS_BLOCK)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->navigate(null,null,"https://map.naver.com/p/entry/place/456",exact,EvidenceKind.SERP_ADDRESS_BLOCK)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->navigate(null,null,anchor,exact,EvidenceKind.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->navigate(null,null,anchor+"&synthetic-private=%",exact,EvidenceKind.SERP_ADDRESS_BLOCK)).isInstanceOf(IllegalArgumentException.class).hasMessage("invalid Naver listing URL").hasNoCause();
    }
    @Test void searchNavigationRequiresTheObservedFullNameAndAddress() {
        String name="카페",address="대구 중구 국채보상로102길 60";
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
        String address="대구 중구 국채보상로102길 60";var c=candidate(null);
        var invalid=new MapAction("NAVER",MapActionMode.SEARCH,searchUrl("카페� "+address).replace("%EF%BF%BD","%FF"),MapActionProvenance.NAME_ADDRESS);
        assertThatThrownBy(()->new NaverPlaceCandidate(c.candidateId(),c.sourceEntryId(),"카페�",c.providerCategoryRaw(),c.libraryCategory(),c.categoryPolicyVersion(),c.roadAddress(),c.lotAddress(),c.regionMatch(),c.floorUnitMatch(),null,null,null,null,null,c.identitySelection(),c.identityOptions(),invalid,EvidenceKind.NAVER_LOCAL,c.observationDigest(),c.rightsProfileId(),c.dataEpoch(),c.placeId(),c.identityScheme(),c.mapActionEvidenceKind())).isInstanceOf(IllegalArgumentException.class).hasMessage("inconsistent Naver map search").hasNoCause();
    }

    @Test void externalAliasAlwaysRequiresMatchingObservedAnchorEvenForSearchOrCoordinate() {
        var c=candidate(null);var alias=new Alias("NAVER","123");
        assertThatThrownBy(()->navigate(null,alias,null,c.mapAction(),c.evidenceKind())).isInstanceOf(IllegalArgumentException.class);
        for(String anchor:List.of("https://map.naver.com/p/entry/place/123","https://m.place.naver.com/restaurant/123/home?x=1")) {
            assertThat(navigate(null,alias,anchor,c.mapAction(),c.evidenceKind()).externalAlias()).isEqualTo(alias);
            assertThat(navigate(null,null,anchor,c.mapAction(),c.evidenceKind()).externalAlias()).isNull();
            assertThatThrownBy(()->navigate(null,new Alias("NAVER","456"),anchor,c.mapAction(),c.evidenceKind())).isInstanceOf(IllegalArgumentException.class);
        }
        var point=new Coordinate(new BigDecimal("35.87"),new BigDecimal("128.6"),CoordinateKind.NAVER_POI);
        var action=new MapAction("NAVER",MapActionMode.COORDINATE,"https://map.naver.com/p?c=128.6,35.87",MapActionProvenance.NAVER_POI);
        assertThatThrownBy(()->navigate(point,alias,null,action,EvidenceKind.NAVER_LOCAL)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void homepageUsesTheSameBoundedNonWhitespaceHttpsShapeAsShared() {
        for(String url:List.of("https://example.com","https://example.com/카페?q=1#home"))assertThat(website(url).websiteUrl()).isEqualTo(url);
        for(String url:List.of("https://","http://example.com","https://example.com/a b","https://example.com/a\u00a0b","https://example.com/a\uFEFFb","https://example.com/"+"x".repeat(4096)))assertThatThrownBy(()->website(url)).isInstanceOf(IllegalArgumentException.class);
    }
    private static NaverPlaceCandidate website(String url) {
        var c=candidate(null);return new NaverPlaceCandidate(c.candidateId(),c.sourceEntryId(),c.name(),c.providerCategoryRaw(),c.libraryCategory(),c.categoryPolicyVersion(),c.roadAddress(),c.lotAddress(),c.regionMatch(),c.floorUnitMatch(),c.coordinate(),c.externalAlias(),url,c.observedPlaceUrl(),c.savedCardId(),c.identitySelection(),c.identityOptions(),c.mapAction(),c.evidenceKind(),c.observationDigest(),c.rightsProfileId(),c.dataEpoch(),c.placeId(),c.identityScheme(),c.mapActionEvidenceKind());
    }

    @Test void allCandidateUrlsRejectRawUnicodeWhitespaceButKeepEncodedTracking() {
        var c=candidate(null);String anchor="https://map.naver.com/p/entry/place/123";
        for(String suffix:List.of("?tracking=x\u00a0y","?tracking=x\uFEFFy")) {
            assertThatThrownBy(()->new MapAction("NAVER",MapActionMode.SEARCH,c.mapAction().url()+suffix,MapActionProvenance.NAME_ADDRESS)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(()->navigate(null,null,anchor+suffix,c.mapAction(),c.evidenceKind())).isInstanceOf(IllegalArgumentException.class);
        }
        var encoded=new MapAction("NAVER",MapActionMode.SEARCH,c.mapAction().url()+"?tracking=x%20y",MapActionProvenance.NAME_ADDRESS);
        assertThat(navigate(null,null,anchor+"?tracking=x%20y",encoded,c.evidenceKind()).observedPlaceUrl()).isEqualTo(anchor+"?tracking=x%20y");
    }

    @Test void identityOptionsRequireDistinctPlacesAndCardsWithinOneCandidate() {
        var first=new IdentityOption(UUID.randomUUID(),UUID.randomUUID(),1,"카페","대구 중구");
        var second=new IdentityOption(UUID.randomUUID(),UUID.randomUUID(),1,"카페","대구 중구");
        assertThatThrownBy(()->options(List.of(first,second))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->options(List.of(first,new IdentityOption(first.placeId(),second.cardId(),1,"카페","대구 중구")))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->options(List.of(first,new IdentityOption(second.placeId(),first.cardId(),1,"카페","대구 중구")))).isInstanceOf(IllegalArgumentException.class);
    }
    private static NaverPlaceCandidate options(List<IdentityOption> choices) {
        var c=candidate(null);return new NaverPlaceCandidate(c.candidateId(),c.sourceEntryId(),c.name(),c.providerCategoryRaw(),c.libraryCategory(),c.categoryPolicyVersion(),c.roadAddress(),c.lotAddress(),c.regionMatch(),c.floorUnitMatch(),c.coordinate(),c.externalAlias(),c.websiteUrl(),c.observedPlaceUrl(),c.savedCardId(),IdentitySelection.CHOOSE_EXISTING_OR_NEW,choices,c.mapAction(),c.evidenceKind(),c.observationDigest(),c.rightsProfileId(),c.dataEpoch(),c.placeId(),c.identityScheme(),c.mapActionEvidenceKind());
    }
    @Test void serpPoiRequiresObservedPlaceAnchorForEveryNavigationMode() {
        var poi=new Coordinate(new BigDecimal("35.87"),new BigDecimal("128.6"),CoordinateKind.NAVER_POI);
        var coordinateAction=new MapAction("NAVER",MapActionMode.COORDINATE,"https://map.naver.com/p?c=128.6,35.87",MapActionProvenance.NAVER_POI);
        var search=candidate(null).mapAction();
        String anchor="https://m.place.naver.com/restaurant/123/home";
        for(var action:java.util.List.of(search,coordinateAction)) {
            assertThatThrownBy(()->navigate(poi,null,null,action,EvidenceKind.SERP_ADDRESS_BLOCK))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid map link evidence").hasNoCause();
            assertThat(navigate(poi,null,anchor,action,EvidenceKind.SERP_ADDRESS_BLOCK).coordinate()).isEqualTo(poi);
            assertThat(navigate(poi,new Alias("NAVER","123"),anchor,action,EvidenceKind.SERP_ADDRESS_BLOCK).externalAlias()).isEqualTo(new Alias("NAVER","123"));
            assertThatThrownBy(()->navigate(poi,new Alias("NAVER","456"),anchor,action,EvidenceKind.SERP_ADDRESS_BLOCK)).isInstanceOf(IllegalArgumentException.class);
            assertThat(navigate(poi,null,null,action,EvidenceKind.NAVER_LOCAL).coordinate()).isEqualTo(poi);
        }
        var addressPoint=new Coordinate(poi.lat(),poi.lng(),CoordinateKind.ADDRESS_GEOCODE);
        var addressAction=new MapAction("NAVER",MapActionMode.COORDINATE,coordinateAction.url(),MapActionProvenance.ADDRESS_GEOCODE);
        for(var action:java.util.List.of(search,addressAction))
            assertThatThrownBy(()->navigate(addressPoint,null,null,action,EvidenceKind.SERP_ADDRESS_BLOCK)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->navigate(null,null,null,search,EvidenceKind.SERP_ADDRESS_BLOCK)).isInstanceOf(IllegalArgumentException.class);
    }
    private static String searchUrl(String query) {return "https://map.naver.com/p/search/"+java.net.URLEncoder.encode(query,java.nio.charset.StandardCharsets.UTF_8).replace("+","%20");}
    private static NaverPlaceCandidate navigate(Coordinate coordinate,Alias alias,String anchor,MapAction action,EvidenceKind evidence) {
        var c=candidate(null);return new NaverPlaceCandidate(c.candidateId(),c.sourceEntryId(),c.name(),c.providerCategoryRaw(),c.libraryCategory(),c.categoryPolicyVersion(),c.roadAddress(),c.lotAddress(),c.regionMatch(),c.floorUnitMatch(),coordinate,alias,c.websiteUrl(),anchor,c.savedCardId(),c.identitySelection(),c.identityOptions(),action,EvidenceKind.NAVER_LOCAL,c.observationDigest(),c.rightsProfileId(),c.dataEpoch(),c.placeId(),c.identityScheme(),evidence);
    }
    private static NaverPlaceCandidate candidate(Coordinate coordinate) {
        return new NaverPlaceCandidate("candidate-1", null, "카페", "카페,디저트", LibraryCategory.CAFE,
                CATEGORY_POLICY_VERSION, "대구 중구 국채보상로102길 60", null, Match.NOT_CONSTRAINED,
                new FloorUnitMatch(Match.NOT_CONSTRAINED, Match.NOT_CONSTRAINED), coordinate, null,
                null, null, null, IdentitySelection.NEW, List.of(),
                new MapAction("NAVER", MapActionMode.SEARCH, "https://map.naver.com/p/search/"+java.net.URLEncoder.encode("카페 대구 중구 국채보상로102길 60",java.nio.charset.StandardCharsets.UTF_8).replace("+","%20"), MapActionProvenance.NAME_ADDRESS),
                EvidenceKind.NAVER_LOCAL, "a".repeat(64), "profile-1", UUID.randomUUID(),
                com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection("카페","대구 중구 국채보상로102길 60",null).publicId().value(),"NAVER_LOCAL_PUBLIC_V1",EvidenceKind.NAVER_LOCAL);
    }
}
