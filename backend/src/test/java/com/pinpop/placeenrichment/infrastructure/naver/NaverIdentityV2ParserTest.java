package com.pinpop.placeenrichment.infrastructure.naver;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Target;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import static org.assertj.core.api.Assertions.*;

class NaverIdentityV2ParserTest {
    private static final TargetProfile TARGET=new TargetProfile(new Target("합성식당 성수점","서울 성동구 예시로 7",null,"FOOD",Instant.EPOCH),"성수점");
    private static Map<String,Object> row(String id,String road) {
        return Map.of("__typename","PlaceListBusinessesItem","id",id,"name","<mark>합성식당</mark> 성수",
            "commonAddress","서울 성동구 성수동1가","roadAddress",road,"address","성수동1가 1-1");
    }
    private static String html(List<Map<String,Object>> rows) {
        return "<script>window.__APOLLO_STATE__ = "+JsonMapper.builder().build().writeValueAsString(
            Map.of("ROOT_QUERY",Map.of("placeList",Map.of("businesses",Map.of("items",rows)))))+";</script>";
    }
    @Test void v2IsAnExplicitChoiceAndNeverAResponseRewrite() {
        String actualShape=html(List.of(row("101","예시로 7"))); var parser=new NaverPublicPlaceParser();
        try(var legacy=parser.parse(actualShape,TARGET,Instant.EPOCH,NaverDirectIdentity.searchUri(TARGET.target()));
            var current=parser.parse(actualShape,TARGET,Instant.EPOCH,NaverDirectIdentity.searchUri(TARGET.target()),NaverParserVersion.V2)) {
            assertThat(legacy.failure()).isEqualTo(NaverPlaceObservation.Failure.IDENTITY_UNVERIFIED);
            assertThat(current.usable()).isTrue(); assertThat(current.layout()).isEqualTo(NaverPlaceObservation.Layout.LIST_ONLY);
        }
    }
    @Test void duplicateIdsAndConflictingCopiesStillFailClosed() {
        var parser=new NaverPublicPlaceParser();
        for(var rows:List.of(List.of(row("101","예시로 7"),row("102","예시로 7")),
                List.of(row("101","예시로 7"),row("101","다른로 9"))))
            try(var current=parser.parse(html(rows),TARGET,Instant.EPOCH,NaverDirectIdentity.searchUri(TARGET.target()),NaverParserVersion.V2)) {
                assertThat(current.failure()).isEqualTo(NaverPlaceObservation.Failure.IDENTITY_UNVERIFIED);
                assertThat(current.photos()).isEmpty();
            }
    }
}
