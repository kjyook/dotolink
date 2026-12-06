package com.pinpop.savedplacecard.domain.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class SavedPlaceCardRegionTest {

	@Test
	void resolvesEveryExactAliasWithoutNormalizationOrSubstringInference() {
		List<Alias> aliases = List.of(
				aliases(SavedPlaceCardRegion.Code.SEOUL, "서울", "서울특별시"),
				aliases(SavedPlaceCardRegion.Code.BUSAN, "부산", "부산광역시"),
				aliases(SavedPlaceCardRegion.Code.DAEGU, "대구", "대구광역시"),
				aliases(SavedPlaceCardRegion.Code.INCHEON, "인천", "인천광역시"),
				aliases(SavedPlaceCardRegion.Code.GWANGJU, "광주", "광주광역시"),
				aliases(SavedPlaceCardRegion.Code.DAEJEON, "대전", "대전광역시"),
				aliases(SavedPlaceCardRegion.Code.ULSAN, "울산", "울산광역시"),
				aliases(SavedPlaceCardRegion.Code.SEJONG, "세종", "세종특별자치시"),
				aliases(SavedPlaceCardRegion.Code.GYEONGGI, "경기", "경기도"),
				aliases(SavedPlaceCardRegion.Code.GANGWON,
						"강원", "강원도", "강원특별자치도"),
				aliases(SavedPlaceCardRegion.Code.CHUNGBUK, "충북", "충청북도"),
				aliases(SavedPlaceCardRegion.Code.CHUNGNAM, "충남", "충청남도"),
				aliases(SavedPlaceCardRegion.Code.JEONBUK,
						"전북", "전라북도", "전북특별자치도"),
				aliases(SavedPlaceCardRegion.Code.JEONNAM, "전남", "전라남도"),
				aliases(SavedPlaceCardRegion.Code.GYEONGBUK, "경북", "경상북도"),
				aliases(SavedPlaceCardRegion.Code.GYEONGNAM, "경남", "경상남도"),
				aliases(SavedPlaceCardRegion.Code.JEJU,
						"제주", "제주도", "제주특별자치도"));

		for (Alias group : aliases) {
			for (String alias : group.values()) {
				assertThat(SavedPlaceCardRegion.resolve(alias + " suffix", null).code())
						.as(alias).isEqualTo(group.code());
				assertThat(SavedPlaceCardRegion.resolve(null, alias).code())
						.as(alias).isEqualTo(group.code());
			}
		}
	}

	@Test
	void roadAndLotAgreementConflictAndUnrecognizedAreClosed() {
		assertThat(SavedPlaceCardRegion.resolve("대구광역시 중구", "대구 달서구"))
				.extracting(SavedPlaceCardRegion::status, SavedPlaceCardRegion::code)
				.containsExactly(
						SavedPlaceCardRegion.Status.AVAILABLE,
						SavedPlaceCardRegion.Code.DAEGU);
		assertThat(SavedPlaceCardRegion.resolve("서울 마포구", "대구 중구").reason())
				.isEqualTo(SavedPlaceCardRegion.Reason.ADDRESS_REGION_CONFLICT);
		assertThat(SavedPlaceCardRegion.resolve(null, "알수없음").reason())
				.isEqualTo(SavedPlaceCardRegion.Reason.ADDRESS_REGION_UNRECOGNIZED);
	}

	@Test
	void onlyTheFirstExactU0020DelimitedTokenHasAuthority() {
		for (String rejected : List.of(
				" 대구 중구", "대구광역시청 중구", "대구\u00a0중구", "daegu 중구", "대 구")) {
			assertThat(SavedPlaceCardRegion.resolve(rejected, null).reason())
					.as(rejected)
					.isEqualTo(SavedPlaceCardRegion.Reason.ADDRESS_REGION_UNRECOGNIZED);
		}
	}

	private static Alias aliases(SavedPlaceCardRegion.Code code, String... values) {
		return new Alias(code, List.of(values));
	}

	private record Alias(SavedPlaceCardRegion.Code code, List<String> values) {
	}
}
