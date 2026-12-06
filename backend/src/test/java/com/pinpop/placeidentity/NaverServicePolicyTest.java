package com.pinpop.placeidentity;

import com.pinpop.placeidentity.application.port.in.*;
import static com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.*;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class NaverServicePolicyTest {
    @Test void policyDigestMatchesThePersistedSqlProtocol() {
        assertThat(NaverServicePolicy.digest(Source.NAVER_LOCAL)).isEqualTo("d9c54651c513424a013a123ce04ddbb7f9ed115fab1190c00be65f5084d3b969");
        assertThat(NaverServicePolicy.digest(Source.NAVER_GEOCODE)).isEqualTo("182e4424a9e1f4eaf047804cc8516232fd8d62222cfff9e737bfcc5ae536cf56");
        assertThat(NaverServicePolicy.digest(Source.NAVER_SERP_DISCOVERY)).isEqualTo("fb75de7629671d63563f76915ca8f128f74faacb2b3a46e109fbfb9a2089395d");
    }
    @Test void providerSourcesHaveStableNonExpiringBindingsWithFiniteExecutionCaps() {
        Instant now=Instant.parse("2099-01-01T00:00:00Z"),expiry=now.plusSeconds(900);
        for(var source:List.of(Source.NAVER_LOCAL,Source.NAVER_GEOCODE,Source.NAVER_SERP_DISCOVERY)){
            var b=NaverServicePolicy.bind(source,NaverServicePolicy.fields(source));
            assertThat(b.validUntil()).isEqualTo(Instant.EPOCH);assertThat(b.retentionDeadline()).isEqualTo(Instant.EPOCH);
            assertThat(b.activeAt(now)).isTrue();assertThat(NaverServicePolicy.permits(b)).isTrue();
            assertThat(NaverServicePolicy.cap(b,expiry)).isEqualTo(expiry);
            assertThat(NaverServicePolicy.storageDeadline(List.of(b),false)).isEqualTo(Instant.EPOCH);
            assertThat(NaverServicePolicy.digest(source)).matches("[0-9a-f]{64}");
        }
        assertThat(NaverServicePolicy.fields(Source.NAVER_GEOCODE)).containsExactly("coordinate","lotAddress","roadAddress");
        assertThat(NaverServicePolicy.fields(Source.NAVER_LOCAL)).doesNotContain("caption","summary","memo","ownerId");
        assertThat(NaverServicePolicy.fields(Source.NAVER_SERP_DISCOVERY)).doesNotContain("coordinate","providerCategoryRaw");
    }
    @Test void bookmarkProfileRequiresSeparateCurrentRights() {
        var bookmark = NaverBookmarkRightsProfile.bind("fixture.v1", NaverPublicPlaceIdentity.AddressKind.ROAD);
        assertThat(NaverBookmarkRightsProfile.matches(bookmark)).isTrue();
        assertThat(NaverServicePolicy.permits(bookmark)).isFalse();
        assertThat(bookmark.activeAt(Instant.parse("2026-11-12T00:00:00Z"))).isFalse();
        assertThatThrownBy(() -> NaverServicePolicy.bind(Source.NAVER_BOOKMARK, List.of("name")))
                .isInstanceOf(IllegalArgumentException.class);
    }
    @Test void markerIdDigestSourceAndFieldsCannotBeForgedOrMixedWithAFiniteDate() {
        var b=NaverServicePolicy.bind(Source.NAVER_LOCAL,List.of("name"));var now=Instant.parse("2026-10-19T00:00:00Z");
        for(var bad:List.of(new RightsBinding(b.source(),"other",b.rightsProfileDigest(),b.effectiveFieldAllowlist(),Instant.EPOCH,Instant.EPOCH),
            new RightsBinding(b.source(),b.rightsProfileId(),"a".repeat(64),b.effectiveFieldAllowlist(),Instant.EPOCH,Instant.EPOCH),
            new RightsBinding(Source.NAVER_GEOCODE,b.rightsProfileId(),b.rightsProfileDigest(),List.of("name"),Instant.EPOCH,Instant.EPOCH),
            new RightsBinding(b.source(),b.rightsProfileId(),b.rightsProfileDigest(),List.of("name"),Instant.EPOCH,now.plusSeconds(60)))){
            assertThat(NaverServicePolicy.permits(bad)).isFalse();assertThat(bad.activeAt(now)).isFalse();
        }
        assertThatThrownBy(()->NaverServicePolicy.bind(Source.NAVER_GEOCODE,List.of("name"))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void historicalFiniteBindingKeepsItsOriginalDateSemanticsWithoutBecomingCurrentPolicy() {
        Instant now=Instant.parse("2026-10-19T00:00:00Z"),end=now.plusSeconds(60);
        var b=new RightsBinding(Source.NAVER_LOCAL,"legacy","a".repeat(64),List.of("name"),end,end);
        assertThat(b.activeAt(now)).isTrue();assertThat(b.activeAt(end)).isFalse();assertThat(NaverServicePolicy.permits(b)).isFalse();
        assertThat(NaverServicePolicy.cap(b,now.plusSeconds(900))).isEqualTo(end);
    }
}
