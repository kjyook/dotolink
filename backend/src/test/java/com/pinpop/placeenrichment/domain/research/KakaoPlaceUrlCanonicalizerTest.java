package com.pinpop.placeenrichment.domain.research;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

class KakaoPlaceUrlCanonicalizerTest {

	@Test
	void canonicalizesOnlyTheRequestedKakaoPlaceIdentity() {
		for (String value : List.of(
				"https://place.map.kakao.com/00123",
				"HTTPS://PLACE.MAP.KAKAO.COM:443/00123/",
				"https://place.map.kakao.com/00123#ignored")) {
			assertThat(KakaoPlaceUrlCanonicalizer.canonicalize(value, "00123"))
				.isEqualTo("https://place.map.kakao.com/00123");
		}
	}

	@Test
	void rejectsCoercionAndUnsafeOrAmbiguousUris() {
		for (String value : List.of(
				"http://place.map.kakao.com/123",
				"https://user@place.map.kakao.com/123",
				"https://place.map.kakao.com:444/123",
				"https://place.map.kakao.com/123?x=1",
				"https://place.map.kakao.com/123/extra",
				"https://place.map.kakao.com/%31%32%33",
				"https://place.map.kakao.com/0123",
				"https://place.map.kakao.com/123%2Fextra",
				"https://evil.example/123")) {
			assertThatThrownBy(() -> KakaoPlaceUrlCanonicalizer.canonicalize(value, "123"))
				.as(value).isInstanceOf(IllegalArgumentException.class);
		}
	}
}
