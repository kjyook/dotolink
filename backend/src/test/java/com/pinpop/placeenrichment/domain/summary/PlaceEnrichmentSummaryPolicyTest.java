package com.pinpop.placeenrichment.domain.summary;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.FactType;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Availability;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Parking;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Predicate;
import com.pinpop.placeenrichment.domain.research.ResearchFact.PriceBasis;
import com.pinpop.placeenrichment.domain.research.ResearchFact.PriceRange;
import com.pinpop.placeenrichment.domain.research.ResearchFact.RepresentativeMenu;
import com.pinpop.placeenrichment.domain.research.ResearchFact.SignatureFeature;
import com.pinpop.placeenrichment.domain.summary.PlaceEnrichmentSummaryComposer.FactInput;

class PlaceEnrichmentSummaryPolicyTest {

	private final PlaceEnrichmentSummaryPolicy policy = new PlaceEnrichmentSummaryPolicy();

	@Test
	void rendersEightSignaturesAsGreedyThreeThreeTwoWithExactParticlesAndBytes() {
		List<FactInput> facts = List.of(
				signature(0, "말차", Predicate.SELLS),
				signature(1, "베이킹", Predicate.OFFERS),
				signature(2, "루프탑", Predicate.HAS),
				signature(3, "원두", Predicate.SELLS),
				signature(4, "클래스", Predicate.OFFERS),
				signature(5, "정원", Predicate.HAS),
				signature(6, "tea", Predicate.SELLS),
				signature(7, "뷰", Predicate.HAS));

		var rendered = this.policy.render(facts);

		assertThat(rendered).hasSize(3);
		assertThat(rendered).extracting(item -> item.factIds().size())
				.containsExactly(3, 3, 2);
		assertThat(rendered).extracting(PlaceEnrichmentSummaryComposer.RenderedItem::text)
				.containsExactly(
						"말차를 판매하고 베이킹을 제공하고 루프탑이 있어요.",
						"원두를 판매하고 클래스를 제공하고 정원이 있어요.",
						"tea을 판매하고 뷰가 있어요.");
		assertThat(rendered).allSatisfy(item ->
				assertThat(item.templateKey()).isEqualTo(
						PlaceEnrichmentSummaryPolicy.SIGNATURE_TEMPLATE));
	}

	@Test
	void partitionsEverySignatureCountOneThroughEightWithoutDroppingAFact() {
		List<List<Integer>> expected = List.of(
				List.of(1), List.of(2), List.of(3), List.of(3, 1),
				List.of(3, 2), List.of(3, 3), List.of(3, 3, 1), List.of(3, 3, 2));
		for (int count = 1; count <= 8; count++) {
			List<FactInput> facts = new ArrayList<>();
			for (int ordinal = 0; ordinal < count; ordinal++) {
				facts.add(signature(ordinal, "특징" + ordinal, Predicate.HAS));
			}

			var rendered = this.policy.render(facts);

			assertThat(rendered).extracting(item -> item.factIds().size())
					.as("signature count %s", count)
					.containsExactlyElementsOf(expected.get(count - 1));
			assertThat(rendered.stream().flatMap(item -> item.factIds().stream()).toList())
					.as("signature fact coverage %s", count)
					.containsExactlyElementsOf(
							facts.stream().map(FactInput::factId).toList());
		}
	}

	@Test
	void rendersExactCrossTopicOrderAndClosedFifteenItemMaximum() {
		List<FactInput> facts = new ArrayList<>();
		for (int index = 0; index < 8; index++) {
			facts.add(signature(index, "특징" + index, Predicate.HAS));
			facts.add(new FactInput(id(20 + index), FactType.REPRESENTATIVE_MENU, index,
					new RepresentativeMenu("메뉴" + index)));
		}
		facts.add(new FactInput(id(40), FactType.PARKING, 0,
				new Parking(Availability.AVAILABLE)));
		facts.add(price(50, 0, 10_000L, 10_000L, PriceBasis.ITEM, "라떼"));
		facts.add(price(51, 1, 20_000L, 30_000L, PriceBasis.PERSON, null));
		facts.add(price(52, 2, null, 40_000L, PriceBasis.UNKNOWN, null));

		var rendered = this.policy.render(facts);

		assertThat(rendered).hasSize(15);
		assertThat(rendered).extracting(PlaceEnrichmentSummaryComposer.RenderedItem::topic)
				.containsExactly(
						FactType.SIGNATURE_FEATURE, FactType.SIGNATURE_FEATURE,
						FactType.SIGNATURE_FEATURE,
						FactType.REPRESENTATIVE_MENU, FactType.REPRESENTATIVE_MENU,
						FactType.REPRESENTATIVE_MENU, FactType.REPRESENTATIVE_MENU,
						FactType.REPRESENTATIVE_MENU, FactType.REPRESENTATIVE_MENU,
						FactType.REPRESENTATIVE_MENU, FactType.REPRESENTATIVE_MENU,
						FactType.PARKING,
						FactType.PRICE_RANGE, FactType.PRICE_RANGE, FactType.PRICE_RANGE);
		assertThat(rendered.stream().flatMap(item -> item.factIds().stream()).toList())
				.containsExactlyInAnyOrderElementsOf(
						facts.stream().map(FactInput::factId).toList());
		assertThat(rendered.get(12).text()).isEqualTo("출처에 기재된 라떼 가격은 10000원이에요.");
		assertThat(rendered.get(12).keywords()).containsExactly("라떼 10000원");
		assertThat(rendered.get(13).text()).isEqualTo("출처에 기재된 1인 가격은 20000원~30000원이에요.");
		assertThat(rendered.get(13).keywords()).containsExactly("1인 20000원~30000원");
		assertThat(rendered.get(14).text()).isEqualTo("출처에 기재된 가격은 40000원 이하예요.");
		assertThat(rendered.get(14).keywords()).containsExactly("40000원 이하");
	}

	@Test
	void rendersAtomicMenuParkingAndEveryPriceAmountForm() {
		assertThat(this.policy.render(List.of(new FactInput(id(1),
				FactType.REPRESENTATIVE_MENU, 0, new RepresentativeMenu("팥빙수")))))
				.singleElement().satisfies(item -> {
					assertThat(item.text()).isEqualTo("출처에 팥빙수 메뉴가 소개돼 있어요.");
					assertThat(item.keywords()).containsExactly("팥빙수");
				});
		assertThat(this.policy.render(List.of(new FactInput(id(2), FactType.PARKING, 0,
				new Parking(Availability.UNAVAILABLE)))))
				.singleElement().extracting(PlaceEnrichmentSummaryComposer.RenderedItem::text)
				.isEqualTo("출처에는 주차 불가로 안내돼 있어요.");
		assertThat(this.policy.render(List.of(
				price(3, 0, 1_000L, 1_000L, PriceBasis.UNKNOWN, null),
				price(4, 1, 2_000L, 3_000L, PriceBasis.ITEM, null),
				price(5, 2, 4_000L, null, PriceBasis.PERSON, null))))
				.extracting(item -> item.keywords().getFirst())
				.containsExactly("1000원", "2000원~3000원", "1인 4000원부터");
	}

	@Test
	void rendersEveryPriceBasisSubjectAndAmountFormWithExactKeywordBytes() {
		record Amount(Long minimum, Long maximum, String text, String keyword) { }
		List<Amount> amounts = List.of(
				new Amount(1_000L, 1_000L, "가격은 1000원이에요.", "1000원"),
				new Amount(2_000L, 3_000L, "가격은 2000원~3000원이에요.",
						"2000원~3000원"),
				new Amount(4_000L, null, "가격은 4000원부터예요.", "4000원부터"),
				new Amount(null, 5_000L, "가격은 5000원 이하예요.", "5000원 이하"));
		long id = 100;
		for (PriceBasis basis : PriceBasis.values()) {
			for (String subject : java.util.Arrays.asList(null, "라떼")) {
				String prefix = subject != null ? subject + " "
						: basis == PriceBasis.PERSON ? "1인 " : "";
				for (Amount amount : amounts) {
					var rendered = this.policy.render(List.of(price(
							id++, 0, amount.minimum(), amount.maximum(), basis, subject)));
					assertThat(rendered).singleElement().satisfies(item -> {
						assertThat(item.text()).isEqualTo("출처에 기재된 " + prefix + amount.text());
						assertThat(item.keywords()).containsExactly(prefix + amount.keyword());
					});
				}
			}
		}
	}

	@Test
	void removesExactDuplicateKeywordsInFirstOrderWithoutDroppingFacts() {
		var rendered = this.policy.render(List.of(
				signature(0, "말차", Predicate.SELLS),
				signature(1, "말차", Predicate.OFFERS),
				signature(2, "정원", Predicate.HAS))).getFirst();

		assertThat(rendered.factIds()).hasSize(3);
		assertThat(rendered.keywords()).containsExactly("말차", "정원");
	}

	@Test
	void attributesReviewExistenceAndKeepsQuotedTextOutOfKeywords() {
		var rendered = this.policy.render(List.of(signature(0,
				"「음식은 맛있었지만 서비스는 아쉬웠어요.」라는 후기", Predicate.HAS))).getFirst();
		assertThat(rendered.text()).isEqualTo("「음식은 맛있었지만 서비스는 아쉬웠어요.」라는 후기가 있어요.");
		assertThat(rendered.keywords()).containsExactly("방문 후기");
		assertThat(rendered.factIds()).containsExactly(id(1));
	}

	private static FactInput signature(int ordinal, String label, Predicate predicate) {
		return new FactInput(id(ordinal + 1), FactType.SIGNATURE_FEATURE, ordinal,
				new SignatureFeature(label, predicate));
	}

	private static FactInput price(
			long id, int ordinal, Long minimum, Long maximum, PriceBasis basis, String subject) {
		return new FactInput(id(id), FactType.PRICE_RANGE, ordinal,
				new PriceRange("KRW", minimum, maximum, basis, subject));
	}

	private static UUID id(long value) {
		return new UUID(0, value);
	}
}
