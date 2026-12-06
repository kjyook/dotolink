package com.pinpop.auth.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

class CanonicalKakaoSubjectTest {

	@Test
	void acceptsOnlyCanonicalPositiveSignedLongDecimals() {
		assertThat(new CanonicalKakaoSubject("1").value()).isEqualTo("1");
		assertThat(new CanonicalKakaoSubject(Long.toString(Long.MAX_VALUE)).value())
			.isEqualTo(Long.toString(Long.MAX_VALUE));

		for (String rejected : List.of("", "0", "-1", "+1", "01", " 1", "1 ", "1.0",
				"1e1", "9223372036854775808")) {
			assertThatThrownBy(() -> new CanonicalKakaoSubject(rejected))
				.describedAs("%s is not a canonical Kakao subject", rejected)
				.isInstanceOf(IllegalArgumentException.class);
		}
		assertThatThrownBy(() -> new CanonicalKakaoSubject(null))
			.isInstanceOf(IllegalArgumentException.class);
	}
}
