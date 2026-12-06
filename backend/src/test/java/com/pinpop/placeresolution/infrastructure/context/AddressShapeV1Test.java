package com.pinpop.placeresolution.infrastructure.context;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AddressShapeV1Test {

	@ParameterizedTest
	@ValueSource(strings = {
			"서울 마포구 백범로 12",
			"마포구 백범로 12",
			"연남동 227-15",
			"경기도 성남시 분당구 판교역로 235",
			"제주시 첨단로 242"})
	void acceptsTextCarryingBothAnAdministrativeUnitAndAStreetOrLot(String address) {
		assertThat(AddressShapeV1.matches(address)).isTrue();
	}

	/**
	 * Every rejected case here is a region rather than an address, or an address fragment with
	 * nothing to place it. Regions belong in the region hint, which is what keeps a caption like
	 * {@code 서울 A, 부산 B} from publishing {@code 부산} as A's address.
	 */
	@ParameterizedTest
	@ValueSource(strings = {
			"부산",
			"서울",
			"서울 마포구",
			"해운대구",
			"성수동",
			"백범로 12",
			"12",
			"227-15",
			"연남동카페",
			""})
	void rejectsRegionNamesAndAddressFragments(String text) {
		assertThat(AddressShapeV1.matches(text)).isFalse();
	}

	@Test
	void rejectsAbsentText() {
		assertThat(AddressShapeV1.matches(null)).isFalse();
	}

	@Test
	void splitsOnEveryApprovedSeparatorAndCollapsesWhitespace() {
		assertThat(AddressShapeV1.matches("서울,마포구/백범로·12")).isTrue();
		assertThat(AddressShapeV1.matches("  마포구   백범로\n12  ")).isTrue();
	}

	@Test
	void readsCompatibilityFormsThroughNfkcNormalization() {
		assertThat(AddressShapeV1.matches("마포구 백범로 １２")).isTrue();
	}

	/**
	 * The predicate never consults a region vocabulary, and these two cases are what that buys.
	 * An address is recognised without naming a province, and a first-level region name on its
	 * own is still refused — so widening any alias table elsewhere cannot change either answer.
	 */
	@Test
	void decidesWithoutAnyRegionVocabulary() {
		assertThat(AddressShapeV1.matches("마포구 백범로 12")).isTrue();
		assertThat(AddressShapeV1.matches("서울특별시")).isFalse();
	}
}
