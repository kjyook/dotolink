package com.pinpop.placeresolution.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.pinpop.placeresolution.application.port.out.context.ContextField;
import com.pinpop.placeresolution.application.port.out.context.Evidence;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.domain.region.EffectiveRegionResolverV1;

class KakaoQueryPolicyV1Test {

	@Test
	void canonicalRawAndMissingRegionsAllProduceOneEligibleQueryShape() {
		ContextField name = field("카페 핀팝");
		ContextField branch = field("성수점");

		var canonical = KakaoQueryPolicyV1.compose(
				EffectiveRegionResolverV1.resolve("서울", null), name, branch);
		var raw = KakaoQueryPolicyV1.compose(
				EffectiveRegionResolverV1.resolve("서울", "성수"), name, branch);
		var missing = KakaoQueryPolicyV1.compose(
				EffectiveRegionResolverV1.resolve(null, null), name, branch);

		assertThat(canonical.value()).isEqualTo("서울 카페 핀팝 성수점");
		assertThat(raw.value()).isEqualTo("서울 성수 카페 핀팝 성수점");
		assertThat(missing.value()).isEqualTo("카페 핀팝 성수점");
		assertThat(List.of(canonical, raw, missing)).allMatch(KakaoQueryPolicyV1.Query::eligible);
	}

	@Test
	void addressHintCannotEnterTheQueryBecauseThePolicyHasNoAddressInput() {
		var query = KakaoQueryPolicyV1.compose(
				EffectiveRegionResolverV1.resolve(null, null),
				field("카페 핀팝"), ContextField.absent());

		assertThat(query.value()).isEqualTo("카페 핀팝");
	}

	@Test
	void queryEligibilityUsesUtf8BytesWithoutTruncation() {
		String exact = "가".repeat(170);
		String tooLong = "가".repeat(171);

		assertThat(KakaoQueryPolicyV1.compose(
				EffectiveRegionResolverV1.resolve(null, null),
				field(exact), ContextField.absent()).utf8Bytes()).isEqualTo(510);
		assertThat(KakaoQueryPolicyV1.compose(
				EffectiveRegionResolverV1.resolve(null, null),
				field(exact), ContextField.absent()).eligible()).isTrue();
		assertThat(KakaoQueryPolicyV1.compose(
				EffectiveRegionResolverV1.resolve(null, null),
				field(tooLong), ContextField.absent()).eligible()).isFalse();
	}

	private static ContextField field(String value) {
		return new ContextField(
				value,
				new Evidence(EvidenceChannel.CAPTION, value, 0,
						value.codePointCount(0, value.length())),
				List.of());
	}
}
