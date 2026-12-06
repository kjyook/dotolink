package com.pinpop.placeidentity.application.port.in;

import org.junit.jupiter.api.Test;
import java.text.Normalizer;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class NaverPublicPlaceIdentityTest {
    @Test void matchesRfcAndApprovedUnicodeVectors() {
        assertThat(NaverPublicPlaceIdentity.uuid5(UUID.fromString("6ba7b810-9dad-11d1-80b4-00c04fd430c8"), "www.example.com"))
                .isEqualTo(UUID.fromString("2ed6657d-e927-568b-95e1-2665a8aea6a2"));
        assertThat(NaverPublicPlaceIdentity.uuid5(UUID.fromString("6ba7b811-9dad-11d1-80b4-00c04fd430c8"), "urn:pinpop:naver-local:place:v1"))
                .isEqualTo(NaverPublicPlaceIdentity.NAMESPACE);
        var tuple = NaverPublicPlaceIdentity.fromProjection("헤이즈커피 성수점", "서울특별시 성동구 예시로 12 1층", "다른 지번");
        assertThat(tuple.publicId().value()).isEqualTo(UUID.fromString("592e3147-99a1-5b88-bf1b-0fd02df7bdfc"));
        assertThat(tuple.canonicalName()).isEqualTo("[\"naver-local-place.v1\",\"헤이즈커피 성수점\",\"ROAD\",\"서울특별시 성동구 예시로 12 1층\"]");
    }
    @Test void normalizationIsExactAndDoesNotDecodeAgainOrDropBranchAndFloor() {
        String title = "  " + Normalizer.normalize("헤이즈커피", Normalizer.Form.NFD) + "\u2002\u00a0성수점\u3000";
        var first = NaverPublicPlaceIdentity.fromProjection(title, "서울특별시\u202f성동구 예시로 12 1층", null);
        var same = NaverPublicPlaceIdentity.fromProjection("헤이즈커피 성수점", "서울특별시 성동구 예시로 12 1층", "ignored");
        assertThat(first).isEqualTo(same);
        assertThat(first.publicId()).isEqualTo(same.publicId());
        assertThat(NaverPublicPlaceIdentity.normalize("A &amp; B")).isEqualTo("A &amp; B");
        assertThat(NaverPublicPlaceIdentity.fromProjection("헤이즈 커피 성수점", same.fullAddress(), null).publicId()).isNotEqualTo(same.publicId());
        assertThat(NaverPublicPlaceIdentity.fromProjection(same.title(), "서울특별시 성동구 예시로 12", null).publicId()).isNotEqualTo(same.publicId());
        assertThat(NaverPublicPlaceIdentity.fromProjection(same.title(), null, same.fullAddress()).publicId()).isNotEqualTo(same.publicId());
    }
    @Test void rejectsControlBomSurrogateOversizeAndMissingAddress() {
        for (String value : new String[]{"a\tb", "a\nb", "a\u0085b", "a\ufeffb", "a\ud800", "a\udc00", "가".repeat(342)})
            assertThatThrownBy(() -> NaverPublicPlaceIdentity.normalize(value)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NaverPublicPlaceIdentity.fromProjection("name", " ", "\u3000")).isInstanceOf(IllegalArgumentException.class);
        assertThat(NaverPublicPlaceIdentity.fromProjection("name", "\u3000", "lot").addressKind()).isEqualTo(NaverPublicPlaceIdentity.AddressKind.LOT);
        assertThat(NaverPublicPlaceIdentity.normalize("a".repeat(1024))).hasSize(1024);
    }
    @Test void jsonEscapingIsUnambiguousAndInternalIdsCannotBeInterchanged() {
        var tuple = NaverPublicPlaceIdentity.fromProjection("A\"B/C\\D", "road", null);
        assertThat(tuple.canonicalName()).contains("A\\\"B/C\\\\D");
        assertThatThrownBy(() -> new NaverPublicPlaceIdentity.PublicPlaceId(UUID.randomUUID())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NaverPublicPlaceIdentity.OwnerBindingId(tuple.publicId().value())).isInstanceOf(IllegalArgumentException.class);
        assertThat(tuple.toString()).doesNotContain(tuple.title());
    }
}
