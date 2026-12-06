package com.pinpop.placeresolution.domain.region;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class RegionConstraintV1Test {

	@ParameterizedTest
	@MethodSource("approvedFirstLevelAliases")
	void canonicalizesEveryApprovedFirstLevelAlias(String alias, String canonical) {
		RegionConstraintV1 constraint = RegionConstraintV1.parse(alias).orElseThrow();

		assertThat(constraint.canonicalFirstLevel()).isEqualTo(canonical);
		assertThat(constraint.lowerLevelTokens()).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"광주",
			"광주시",
			"중구",
			"성수",
			"홍대",
			"해운대",
			"판교"})
	void keepsAmbiguousOrFirstLevelFreeTextRaw(String sourceText) {
		assertThat(RegionConstraintV1.parse(sourceText)).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"서울/부산",
			"서울/부산시",
			"서울 성동구 부산",
			"서울 성동구 연무장길 5 부산광역시"})
	void refusesParallelFirstLevelRegionsEvenAfterTheGreedyPrefix(String sourceText) {
		assertThat(RegionConstraintV1.parse(sourceText)).isEmpty();
	}

	@Test
	void consumesOnlyTheGreedyAdministrativePrefixAndIgnoresAddressTail() {
		RegionConstraintV1 street = RegionConstraintV1.parse(
				"서울 성동구 연무장길 5").orElseThrow();
		RegionConstraintV1 lot = RegionConstraintV1.parse(
				"경기도 성남시 분당구 백현동 532").orElseThrow();

		assertThat(street.canonicalFirstLevel()).isEqualTo("서울특별시");
		assertThat(street.lowerLevelTokens()).containsExactly("성동구");
		assertThat(lot.canonicalFirstLevel()).isEqualTo("경기도");
		assertThat(lot.lowerLevelTokens())
				.containsExactly("성남시", "분당구", "백현동");
	}

	@Test
	void usesOnlyTheApprovedSeparatorsAndNfkcCompatibilityForms() {
		RegionConstraintV1 constraint = RegionConstraintV1.parse(
				"  서울／성동구·금호동  ").orElseThrow();

		assertThat(constraint.canonicalFirstLevel()).isEqualTo("서울특별시");
		assertThat(constraint.lowerLevelTokens()).containsExactly("성동구", "금호동");
	}

	private static Stream<Arguments> approvedFirstLevelAliases() {
		return Stream.of(
				aliases("서울특별시", "서울", "서울시", "서울특별시"),
				aliases("부산광역시", "부산", "부산시", "부산광역시"),
				aliases("대구광역시", "대구", "대구시", "대구광역시"),
				aliases("인천광역시", "인천", "인천시", "인천광역시"),
				aliases("대전광역시", "대전", "대전시", "대전광역시"),
				aliases("울산광역시", "울산", "울산시", "울산광역시"),
				aliases("세종특별자치시", "세종", "세종시", "세종특별자치시"),
				aliases("경기도", "경기", "경기도"),
				aliases("강원특별자치도", "강원", "강원도", "강원특별자치도"),
				aliases("충청북도", "충북", "충청북도"),
				aliases("충청남도", "충남", "충청남도"),
				aliases("전북특별자치도", "전북", "전라북도", "전북특별자치도"),
				aliases("전라남도", "전남", "전라남도"),
				aliases("경상북도", "경북", "경상북도"),
				aliases("경상남도", "경남", "경상남도"),
				aliases("제주특별자치도", "제주", "제주도", "제주특별자치도"),
				aliases("광주광역시", "광주광역시"))
				.flatMap(stream -> stream);
	}

	private static Stream<Arguments> aliases(String canonical, String... aliases) {
		return Stream.of(aliases).map(alias -> Arguments.of(alias, canonical));
	}
}
