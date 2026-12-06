package com.pinpop.placeresolution.infrastructure.discovery;

import static org.assertj.core.api.Assertions.assertThat;
import static com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.Kind.ADDRESS_CANDIDATES;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.*;
import com.pinpop.placeresolution.application.port.out.observability.ProviderUsageObserver;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** Minimal hand-authored module fixtures; no live provider or downloaded page is used. */
class AddressPlaceModuleParserTest {
    @Test void theThreeRequestedBuildingsYieldObservedPlaceNamesWithoutQueryNames() {
        var parser = new AddressPlaceModuleParser();
        var cafe = parser.parse(module("대구광역시 중구 공평동 82-8", "도로명대구광역시 중구 동성로4길 113-8",
                bullet("카페든","카페,디저트","2050558048","128.5994748","35.8697438")),"대구 중구 공평동 82-8");
        assertThat(cafe.verified()).isTrue(); assertThat(cafe.places()).extracting(Place::name).containsExactly("카페든");
        assertThat(cafe.places().getFirst().roadAddress()).isEqualTo("대구광역시 중구 동성로4길 113-8");
        var wood = parser.parse(module("대구광역시 중구 국채보상로102길 60", "지번[대구광역시 중구 동산동 237](#)",
                bullet("우드 리버브(Wood Reverb)","카페,디저트","2014361488","128.5865707","35.8678806")
                + bullet("쎄라비","카페,디저트","2044920526","128.5865707","35.8678806")),"대구 중구 국채보상로102길 60 1층");
        assertThat(wood.places()).extracting(Place::name).containsExactly("우드 리버브(Wood Reverb)","쎄라비");
        assertThat(wood.places().getFirst().lotAddress()).isEqualTo("대구광역시 중구 동산동 237");
        var tribe = parser.parse(module("대구광역시 중구 명륜로23길 49", "지번대구광역시 중구 남산동 917-17",
                bullet("트라이브레스토랑","예약스파게티,파스타전문","1386356767","128.5953904","35.8622116")),"대구 중구 명륜로23길 49 1층");
        assertThat(tribe.places()).extracting(Place::name).containsExactly("트라이브레스토랑");
        assertThat(tribe.places().getFirst().providerCategoryRaw()).isEqualTo("스파게티,파스타전문");
        assertThat(tribe.places().getFirst().coordinate().longitude()).isEqualByComparingTo("128.5953904");
        assertThat(tribe.places().getFirst().websiteUrl()).isNull();
    }
    @Test void blogAnchorsOtherBuildingsOrUncorroboratedHeadersCannotSupplyCandidates() {
        String anchor = bullet("샘플","카페","123","128.6","35.8");
        var parser = new AddressPlaceModuleParser();
        assertThat(parser.parse(anchor,"대구 중구 공평동 82-8").verified()).isFalse();
        assertThat(parser.parse(module("대구 중구 공평동 82-9","",anchor),"대구 중구 공평동 82-8").verified()).isFalse();
        String valid = module("대구 중구 공평동 82-8","",anchor);
        String noHeaderDirections = valid.replace("[길찾기](https://map.naver.com/p/directions/-/1,2,"+encoded("대구 중구 공평동 82-8")+",1,PLACE_POI/-/car)","");
        assertThat(parser.parse(noHeaderDirections,"대구 중구 공평동 82-8").verified()).isFalse();
        assertThat(parser.parse(valid+"\n[외부 검색 결과](https://example.test/)\n"+bullet("다른 업체","카페","456","128.6","35.8"),"대구 중구 공평동 82-8").places()).hasSize(1);
    }
    @Test void floorConflictStaysSelectableWhileMismatchedDirectionsIdRejectsTheDocument() {
        String valid = module("대구 중구 공평동 82-8","",bullet("샘플","","123","128.6","35.8"));
        var parser = new AddressPlaceModuleParser();
        assertThat(parser.parse(valid,"대구 중구 공평동 82-8 1층").places()).hasSize(1); // absent floor is retained, never declared a match
        String otherFloor = valid.replace("  [길찾기]", "  대구 중구 공평동 82-8 2층\n\n  [길찾기]");
        assertThat(parser.parse(otherFloor,"대구 중구 공평동 82-8 1층").places().getFirst().lotAddress()).endsWith("2층");
        assertThat(parser.parse(valid.replace(",123,PLACE_POI",",456,PLACE_POI"),"대구 중구 공평동 82-8").places()).isEmpty();
        assertThat(parser.parse(valid,"대구 중구 공평동 82-8").places().getFirst().providerCategoryRaw()).isNull();
        var projected = parser.parse(valid.replace("lng=128.6&lat=35.8","lng=14315628&lat=4282710"),"대구 중구 공평동 82-8");
        assertThat(projected.places()).hasSize(1); assertThat(projected.places().getFirst().coordinate()).isNull();
    }
    @Test void extractUsesOnlyBasicMarkdownSingleUrlAndKeepsReportedZeroDistinctFromUnknown() {
        String address = "대구 중구 공평동 82-8", query = address+" 카페";
        String markdown = module("대구 중구 공평동 82-8","",bullet("카페든","카페,디저트","2050558048","128.5994748","35.8697438"));
        String url = "https://search.naver.com/search.naver?query="+encoded(query);
        String body = DiscoveryJson.JSON.writeValueAsString(Map.of("results",List.of(Map.of("url",url,"raw_content",markdown)),"failed_results",List.of(),"usage",Map.of("credits",0)));
        var captured = new AtomicReference<java.net.http.HttpRequest>();
        var adapter = new NaverDiscoveryAdapter((request,cap)->{
            captured.set(request); assertThat(cap).isEqualTo(1024*1024);
            return new com.pinpop.placeresolution.infrastructure.kakao.KakaoBoundedResponse(200,body.getBytes(StandardCharsets.UTF_8));
        },NaverDiscoveryAdapter.Endpoints.production(),new NaverDiscoveryAdapter.Credentials(null,null,null,null,"test-secret"),Map.of());
        var result = (Delivered)adapter.discover(new Request(ADDRESS_CANDIDATES,query,address,System.nanoTime()+DurationHelper.TWELVE_SECONDS,System::nanoTime,()->false),()->{});
        assertThat(result.places()).extracting(Place::name).containsExactly("카페든");
        assertThat(result.reportedCredits()).isZero();
        assertThat(captured.get().uri().toString()).isEqualTo("https://api.tavily.com/extract");
        assertThat(captured.get().headers().firstValue("Authorization")).contains("Bearer test-secret");
        assertThat(captured.get().headers().firstValue("X-NCP-APIGW-API-KEY")).isEmpty();
    }
    static String module(String address,String alternate,String bullets) {
        return address+"\n\n[길찾기](https://map.naver.com/p/directions/-/1,2,"+encoded(address)+",1,PLACE_POI/-/car)\n\n"+alternate+"\n\n*이 주소의 장소*\n\n"+bullets;
    }
    static String bullet(String name,String category,String id,String lng,String lat) {
        return "* ["+name+category+"](https://map.naver.com/p/entry/place/"+id+"?lng="+lng+"&lat="+lat+")\n\n  [길찾기](https://map.naver.com/p/directions/-/14315628,4282710,"+encoded(name)+","+id+",PLACE_POI/-/car)\n\n";
    }
    static String encoded(String value) { return URLEncoder.encode(value,StandardCharsets.UTF_8).replace("+","%20"); }
    static class DurationHelper { static final long TWELVE_SECONDS = java.time.Duration.ofSeconds(12).toNanos(); }
}
