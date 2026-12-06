package com.pinpop.placeresolution.domain.region;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.pinpop.placeresolution.domain.region.EffectiveRegionResolverV1.Resolution;
import com.pinpop.placeresolution.domain.region.RegionMatchPolicyV1.CandidateRegionMatch;
import com.pinpop.placeresolution.domain.region.RegionMatchPolicyV1.Decision;
import com.pinpop.placeresolution.domain.region.RegionMatchPolicyV1.Observation;
import com.pinpop.placeresolution.domain.region.RegionMatchPolicyV1.RejectionReasonCounts;
import com.pinpop.placeresolution.domain.region.RegionMatchPolicyV1.Selection;
import org.junit.jupiter.api.Test;

class RegionMatchPolicyV1Test {

	@Test
	void matchesExactCanonicalAndLowerLevelAddressPrefixes() {
		Resolution source = EffectiveRegionResolverV1.resolve("대구 중구", null);

		assertDecision(source, "대구 중구 동성로2길 10", null, Decision.RETAIN_VERIFIED);
		assertDecision(source, "대구광역시 중구 중앙대로 1", null,
				Decision.RETAIN_VERIFIED);
		assertDecision(source, "대구 수성구 중구로 1", null, Decision.REGION_MISMATCH);
		assertDecision(source, "중구 동성로 1", null, Decision.REGION_UNVERIFIABLE);
		assertDecision(source, "부산광역시 중구 대청로 1", null,
				Decision.REGION_MISMATCH);
	}

	@Test
	void matchesGyeonggiGwangjuWithoutPromotingBareGwangju() {
		Resolution source = EffectiveRegionResolverV1.resolve("경기도 광주시", null);

		assertDecision(source, "경기 광주시 경안동 1", null, Decision.RETAIN_VERIFIED);
		assertThat(EffectiveRegionResolverV1.resolve("광주", null).status())
				.isEqualTo(EffectiveRegionResolverV1.Status.RAW);
		assertThat(EffectiveRegionResolverV1.resolve("광주시", null).status())
				.isEqualTo(EffectiveRegionResolverV1.Status.RAW);
	}

	@Test
	void rejectsReversedHierarchyAndDistinguishesMissingLevelsFromConflicts() {
		Resolution source = EffectiveRegionResolverV1.resolve("경기 성남시 분당구", null);

		assertDecision(source, "경기도 성남시 분당구 백현동 1", null,
				Decision.RETAIN_VERIFIED);
		assertDecision(source, "경기 분당구 성남시 1", null, Decision.REGION_UNVERIFIABLE);
		assertDecision(source, "경기 성남시 백현동 분당구 1", null,
				Decision.REGION_UNVERIFIABLE);
		assertDecision(source, "경기 성남시", null, Decision.REGION_UNVERIFIABLE);
		assertDecision(source, "경기 성남시 수정구 1", null, Decision.REGION_MISMATCH);
	}

	@Test
	void matchesOmittedUpperLevelsAndOnlyTheExactBaseDongNumberedGaRelationship() {
		Resolution source = EffectiveRegionResolverV1.resolve("대구 삼덕동", null);
		for (int ga = 1; ga <= 3; ga++) {
			assertDecision(source, "대구광역시 중구 삼덕동" + ga + "가 10", null,
					Decision.RETAIN_VERIFIED);
		}
		assertDecision(source, "대구 중구 삼덕동 10", null, Decision.RETAIN_VERIFIED);
		assertDecision(source, "대구 중구 대봉동 10", null, Decision.REGION_MISMATCH);
		assertDecision(source, "부산 중구 삼덕동1가 10", null, Decision.REGION_MISMATCH);
		assertDecision(source, "대구 중구 삼덕제1동 10", null, Decision.REGION_MISMATCH);
		assertDecision(source, "대구 중구 삼덕동12 10", null, Decision.REGION_UNVERIFIABLE);
		assertDecision(source, "대구 중구 삼덕동0가 10", null, Decision.REGION_UNVERIFIABLE);
		assertDecision(source, "대구 중구 중앙대로 10 삼덕동1가", null,
				Decision.REGION_UNVERIFIABLE);
		assertDecision(EffectiveRegionResolverV1.resolve("대구 중구 삼덕동", null),
				"대구 수성구 삼덕동1가 10", null, Decision.REGION_MISMATCH);
		Resolution exactGa = EffectiveRegionResolverV1.resolve("서울 성수동1가", null);
		assertDecision(exactGa, "서울 성동구 성수동2가 10", null, Decision.REGION_MISMATCH);
		assertDecision(exactGa, "서울 성동구 성수동 10", null, Decision.REGION_MISMATCH);
	}

	@Test
	void onlyACompleteLotAddressCanCorroborateARoadLocalityOmission() {
		Resolution source = EffectiveRegionResolverV1.resolve("대구 삼덕동", null);
		String lot = "대구 중구 삼덕동2가 10";
		String road = "대구광역시 중구 테스트로12길 10";
		assertDecision(source, lot, road, Decision.RETAIN_VERIFIED);
		assertDecision(source, lot, "대구광역시 중구 샘플대로 443길 39",
				Decision.RETAIN_VERIFIED);
		assertDecision(source, lot, "대구광역시 중구 샘플로 12번길 39",
				Decision.RETAIN_VERIFIED);
		assertDecision(source, null, road, Decision.REGION_UNVERIFIABLE);
		assertDecision(source, null, "대구광역시 중구 샘플대로 443길 39",
				Decision.REGION_UNVERIFIABLE);
		assertDecision(source, lot, "대구광역시 중구 샘플대로 443길",
				Decision.REGION_ADDRESS_CONFLICT);
		assertDecision(source, lot, "대구광역시 중구 샘플대로 0443길 39",
				Decision.REGION_ADDRESS_CONFLICT);
		assertDecision(source, "대구 중구 10", road, Decision.REGION_UNVERIFIABLE);
		assertDecision(source, lot, "대구 중구", Decision.REGION_ADDRESS_CONFLICT);
		assertDecision(source, lot, "대구 중구 테스트로", Decision.REGION_ADDRESS_CONFLICT);
		assertDecision(source, lot, "대구 테스트로 10", Decision.REGION_ADDRESS_CONFLICT);
		assertDecision(source, lot, "대구 수성구 테스트로 10", Decision.REGION_ADDRESS_CONFLICT);
		assertDecision(source, lot, "대한민국 대구 중구 테스트로 10",
				Decision.REGION_ADDRESS_CONFLICT);
		assertDecision(source, lot, "대구 중구 대봉동 테스트로 10",
				Decision.REGION_ADDRESS_CONFLICT);
		assertDecision(EffectiveRegionResolverV1.resolve("대구", null),
				lot, "대구 수성구 테스트로 10", Decision.REGION_ADDRESS_CONFLICT);
		assertDecision(EffectiveRegionResolverV1.resolve("충북 청주시 오송읍", null),
				"충북 청주시 흥덕구 오송읍 테스트리 10", "충북 청주시 흥덕구 테스트로 10",
				Decision.RETAIN_VERIFIED);
	}

	@Test
	void sourceAddressHintOnlyVetoesExplicitUpperRegionConflictsAfterVerification() {
		Resolution source = EffectiveRegionResolverV1.resolve("대구 삼덕동", null);
		String lot = "대구 중구 삼덕동2가 10";
		String road = "대구 중구 테스트로 10";
		for (String hint : List.of("대구 중구 테스트로 10 1층", "중구 테스트로 10",
				"대구 중구", "대구 중구 대봉동 10")) {
			assertThat(RegionMatchPolicyV1.decide(source, lot, road, hint))
					.isEqualTo(Decision.RETAIN_VERIFIED);
		}
		for (String hint : List.of("대구 수성구 테스트로 10", "부산 중구 테스트로 10")) {
			assertThat(RegionMatchPolicyV1.decide(source, lot, road, hint))
					.isEqualTo(Decision.REGION_MISMATCH);
		}
		assertThat(RegionMatchPolicyV1.decide(source, null, road, road))
				.isEqualTo(Decision.REGION_UNVERIFIABLE);
		assertThat(RegionMatchPolicyV1.decide(
				EffectiveRegionResolverV1.resolve("삼덕동", null), lot, road, "부산 중구 10"))
				.isEqualTo(Decision.RETAIN_UNVERIFIED);
		assertThat(RegionMatchPolicyV1.decide(
				EffectiveRegionResolverV1.resolve(null, null), lot, road, "부산 중구 10"))
				.isEqualTo(Decision.RETAIN_NOT_CONSTRAINED);
	}

	@Test
	void appliesTheCompleteRoadAndLotAddressMatrix() {
		Resolution source = EffectiveRegionResolverV1.resolve("서울 중구", null);

		assertDecision(source, "서울 중구 필동 1", null, Decision.RETAIN_VERIFIED);
		assertDecision(source, null, "서울특별시 중구 퇴계로 1", Decision.RETAIN_VERIFIED);
		assertDecision(source, "서울 중구 필동 1", "서울 중구 퇴계로 1",
				Decision.RETAIN_VERIFIED);
		assertDecision(source, "서울 중구 필동 1", "부산 중구 중앙대로 1",
				Decision.REGION_ADDRESS_CONFLICT);
		assertDecision(source, "부산 중구 1", "대구 중구 1", Decision.REGION_ADDRESS_CONFLICT);
		assertDecision(source, "서울 중구 1", "대한민국 서울 중구 1",
				Decision.REGION_ADDRESS_CONFLICT);
		assertDecision(source, "부산 중구 1", "대한민국 서울 중구 1",
				Decision.REGION_UNVERIFIABLE);
		assertDecision(source, "대한민국 서울 중구 1", "부산 중구 1",
				Decision.REGION_UNVERIFIABLE);
		assertDecision(source, "대한민국 서울 중구 1", "한국 서울 중구 1",
				Decision.REGION_UNVERIFIABLE);
		assertDecision(source, null, null, Decision.REGION_UNVERIFIABLE);
	}

	@Test
	void rawAndMissingRegionsNeverRunTheAddressRejectionMatrix() {
		Resolution synthesized = EffectiveRegionResolverV1.resolve("서울", "중구");
		Resolution parallel = EffectiveRegionResolverV1.resolve(null, "서울/부산시");
		Resolution missing = EffectiveRegionResolverV1.resolve(null, null);

		assertDecision(synthesized, "부산 중구 중앙대로 1", null,
				Decision.RETAIN_UNVERIFIED);
		assertDecision(parallel, "부산 해운대구 1", null, Decision.RETAIN_UNVERIFIED);
		assertDecision(missing, null, null, Decision.RETAIN_NOT_CONSTRAINED);
	}

	@Test
	void selectionPreservesProviderOrderAndExposesOnlyExclusiveRejectionCounts() {
		Resolution source = EffectiveRegionResolverV1.resolve("서울 중구", null);
		Selection<String> selection = RegionMatchPolicyV1.select(source, List.of(
				new Observation<>("rank-1", "서울 중구 필동 1", null),
				new Observation<>("rank-2", "부산 중구 중앙대로 1", null),
				new Observation<>("rank-3", "서울 중구 1", "부산 중구 1"),
				new Observation<>("rank-4", "대한민국 서울 중구 1", null),
				new Observation<>("rank-5", "서울특별시 중구 을지로 1", null)));

		assertThat(selection.retained())
				.extracting(RegionMatchPolicyV1.Retained::value)
				.containsExactly("rank-1", "rank-5");
		assertThat(selection.retained())
				.extracting(RegionMatchPolicyV1.Retained::regionMatch)
				.containsOnly(CandidateRegionMatch.VERIFIED);
		assertThat(selection.observedCount()).isEqualTo(5);
		assertThat(selection.rejectionReasonCounts())
				.isEqualTo(new RejectionReasonCounts(1, 1, 1));
	}

	@Test
	void rawAndMissingSelectionsHaveNoRegionRejections() {
		List<Observation<String>> observations = List.of(
				new Observation<>("first", "부산 해운대구 1", null),
				new Observation<>("second", null, null));

		Selection<String> raw = RegionMatchPolicyV1.select(
				EffectiveRegionResolverV1.resolve("서울", "성수"), observations);
		Selection<String> missing = RegionMatchPolicyV1.select(
				EffectiveRegionResolverV1.resolve(null, null), observations);

		assertThat(raw.retained())
				.extracting(RegionMatchPolicyV1.Retained::value)
				.containsExactly("first", "second");
		assertThat(raw.retained())
				.extracting(RegionMatchPolicyV1.Retained::regionMatch)
				.containsOnly(CandidateRegionMatch.UNVERIFIED);
		assertThat(raw.rejectionReasonCounts().total()).isZero();
		assertThat(missing.retained())
				.extracting(RegionMatchPolicyV1.Retained::regionMatch)
				.containsOnly(CandidateRegionMatch.NOT_CONSTRAINED);
		assertThat(missing.rejectionReasonCounts().total()).isZero();
	}

	@Test
	void shorthandRegionSelectionKeepsOrderAndFiveExclusiveOutcomes() {
		Selection<String> selected = RegionMatchPolicyV1.select(
				EffectiveRegionResolverV1.resolve("대구 삼덕동", null), List.of(
						new Observation<>("first", "대구 중구 삼덕동1가 10", "대구 중구 테스트로 10"),
						new Observation<>("mismatch", "대구 중구 대봉동 10", null),
						new Observation<>("incomplete", null, "대구 중구 테스트로 10"),
						new Observation<>("conflict", "대구 중구 삼덕동1가 10", "대구 수성구 테스트로 10"),
						new Observation<>("last", "대구 중구 삼덕동3가 10", "대구 중구 테스트길 10")));
		assertThat(selected.retained()).extracting(RegionMatchPolicyV1.Retained::value)
				.containsExactly("first", "last");
		assertThat(selected.observedCount()).isEqualTo(5);
		assertThat(selected.rejectionReasonCounts()).isEqualTo(new RejectionReasonCounts(1, 1, 1));
	}

	@Test
	void providerValuesAndAddressesAreRedactedFromWrapperDiagnostics() {
		Observation<String> observation = new Observation<>(
				"provider-secret-value", "서울 중구 필동 1", "서울 중구 퇴계로 1");
		Selection<String> selection = RegionMatchPolicyV1.select(
				EffectiveRegionResolverV1.resolve("서울 중구", null), List.of(observation));

		assertThat(observation.toString())
				.doesNotContain("provider-secret-value", "서울", "필동", "퇴계로");
		assertThat(selection.toString())
				.doesNotContain("provider-secret-value", "서울", "필동", "퇴계로");
	}

	private static void assertDecision(
			Resolution source,
			String addressName,
			String roadAddressName,
			Decision expected) {
		assertThat(RegionMatchPolicyV1.decide(source, addressName, roadAddressName))
				.isEqualTo(expected);
	}
}
