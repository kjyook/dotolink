package com.pinpop.placeenrichment.domain.research;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.pinpop.placeenrichment.domain.research.GeneralResearchParser.SearchSource;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Citation;
import com.pinpop.placeenrichment.domain.research.ResearchFact.PriceRange;
import com.pinpop.placeenrichment.domain.research.ResearchFact.RetrievalMethod;
import com.pinpop.placeenrichment.domain.research.ResearchFact.SourceKind;

class GeneralResearchParserTest {

	private static final Instant OBSERVED_AT = Instant.parse("2026-09-02T01:02:03Z");

	@Test
	void keepsRealReviewAndMenuSentencesInsteadOfNaverNoticeText() {
		var result = GeneralResearchParser.parse(List.of(source("https://blog.naver.com/synthetic/10",
				identity() + "\n" + """
				커피 맛이 좋았어요. 메뉴는 라테, 푸딩입니다.
				RSS 2.0 RSS 1.0 ATOM 0.3
				더 좋은 서비스로 보답하겠습니다.

				안전한 서비스 이용을 위해 비밀번호를 확인해 주세요.
				""", 0)), "카페 온", "서울 마포구 길 12");
		assertThat(result.facts()).as(result.toString()).extracting(ResearchFact::value).containsExactlyInAnyOrder(
				new ResearchFact.SignatureFeature("「커피 맛이 좋았어요.」라는 후기", ResearchFact.Predicate.HAS),
				new ResearchFact.RepresentativeMenu("라테"),
				new ResearchFact.RepresentativeMenu("푸딩"));
	}

	@Test
	void preservesShortSentencesFromAnOversizedPhysicalTableCell() {
		var result = GeneralResearchParser.parse(List.of(source("https://blog.example.org/long-cell",
				identity() + "\n| " + "배경 설명 ".repeat(90)
						+ "입니다. 커피 맛이 좋았어요. 메뉴는 라테, 푸딩입니다. |", 0)),
				"카페 온", "서울 마포구 길 12");
		assertThat(result.facts()).extracting(ResearchFact::value).containsExactlyInAnyOrder(
				new ResearchFact.SignatureFeature("「커피 맛이 좋았어요.」라는 후기", ResearchFact.Predicate.HAS),
				new ResearchFact.RepresentativeMenu("라테"),
				new ResearchFact.RepresentativeMenu("푸딩"));
		assertThat(result.validSubsetOnly()).isTrue();
	}

	@Test
	void readsExplicitSpecialtyMenuNamesWithoutTurningAWholeLongIntroductionIntoALabel() {
		var result = GeneralResearchParser.parse(List.of(source("https://brand.example.org/about",
				identity() + "\n카페 온은 작은 브랜드의 두 번째 브랜드로, 동네에 위치한 라테와 푸딩 전문점입니다."
						+ "\n카페 온의 메뉴는 밀크셰이크(딸기, 초코), 감자튀김입니다.", 0)),
				"카페 온", "서울 마포구 길 12");
		assertThat(result.facts()).extracting(ResearchFact::value).containsExactlyInAnyOrder(
				new ResearchFact.RepresentativeMenu("라테"),
				new ResearchFact.RepresentativeMenu("푸딩"),
				new ResearchFact.RepresentativeMenu("밀크셰이크(딸기, 초코)"),
				new ResearchFact.RepresentativeMenu("감자튀김"));
	}

	@Test
	void neverPromotesConditionalHistoricalNegativeOrOtherBusinessIntroductionsToMenus() {
		for (String description : List.of(
				"만약 카페 온은 라테와 푸딩 전문점이라면 좋겠어요.",
				"예전에 카페 온은 라테와 푸딩 전문점이었습니다.",
				"카페 온은 라테와 푸딩 전문점이 아닙니다.",
				"다른 가게인 카페 밖은 라테와 푸딩 전문점입니다.",
				"카페 온은 다른 카페의 두 번째 공간이며 라테와 푸딩 전문점입니다.")) {
			var result = GeneralResearchParser.parse(List.of(source("https://blog.example.org/negative",
					identity() + "\n" + description, 0)), "카페 온", "서울 마포구 길 12");
			assertThat(result.facts()).as(description).noneMatch(fact ->
					fact.value() instanceof ResearchFact.RepresentativeMenu);
		}
	}

	@Test
	void retainsWrappedBusinessRelationshipAsOneObservationOrNotAtAll() {
		var result = GeneralResearchParser.parse(List.of(source("https://blog.example.org/relationship",
				identity() + "\n알고보니 동네 카페\n\n'음표'의 두번째 공간이었어!", 0)),
				"카페 온", "서울 마포구 길 12");
		assertThat(result.facts()).extracting(ResearchFact::value).containsExactly(
				new ResearchFact.SignatureFeature("「알고보니 동네 카페 '음표'의 두번째 공간이었어!」라는 소개",
						ResearchFact.Predicate.HAS));
		assertThat(SourceObservation.fromLine("입수하고 방문했어!", "카페 온")).isEmpty();
		assertThat(SourceObservation.fromLine("분위기가 좋았지만..", "카페 온")).isEmpty();
	}

	@Test
	void toleratesBrokenTableUiAndReadsMultilineMenuWithoutCallingTotalsItems() {
		var result = GeneralResearchParser.parse(List.of(source("https://food.example.org/list",
				identity() + "\n" + """
				|
				||
				| --- | --- |
				##### 전체메뉴
				* 유자 샌드위치

				  12,000원
				  ![메뉴 이미지](https://images.example.org/menu.png)
				* 버섯 수프
				  8,000원
				> 총 20,000원
				> 총합 20,000원
				> 합계 20,000원
				> 유자 샌드위치 x 2 24,000원
				주차불가
				""", 0)), "카페 온", "서울 마포구 길 12");
		assertThat(result.facts()).as(result.toString()).extracting(ResearchFact::value)
				.contains(new ResearchFact.RepresentativeMenu("유자 샌드위치"),
						new ResearchFact.RepresentativeMenu("버섯 수프"),
						new PriceRange("KRW", 12000L, 12000L, ResearchFact.PriceBasis.ITEM, "유자 샌드위치"),
						new ResearchFact.Parking(ResearchFact.Availability.UNAVAILABLE))
				.noneMatch(value -> value.toString().contains("총") || value.toString().contains("합계")
						|| value.toString().contains("24000"));
	}

	@Test
	void ignoresOperatorFooterButNeverMergesAnotherBusinessAtTheSameAddress() {
		var result = GeneralResearchParser.parse(List.of(source("https://food.example.org/place",
					identity() + "\n" + """
				메뉴
				유자 샌드위치 12,000
				주차불가
				### 사이트 운영사
				사업자번호: 111-11-11111
				서울특별시 중구 세종대로 99
				""", 0)), "카페 온", "서울 마포구 길 12");
		assertThat(result.facts()).as(result.toString()).extracting(ResearchFact::value).containsExactlyInAnyOrder(
				new ResearchFact.RepresentativeMenu("유자 샌드위치"),
				new ResearchFact.Parking(ResearchFact.Availability.UNAVAILABLE));
		var other = GeneralResearchParser.parse(List.of(source("https://shop.example.org/about", """
				원예 상점
				서울 마포구 길 12 2층
				도자기 만들기 체험을 제공한다.
				""", 0)), "카페 온", "서울 마포구 길 12");
		assertThat(other.facts()).isEmpty();
	}

	@Test
	void retainsAttributedDescriptionsAndNegativeReviewsWithoutActionableFieldPromotion() {
		var result = GeneralResearchParser.parse(List.of(source("https://blog.example.org/review",
					identity() + "\n" + """
				한옥에서 즐기는 오마카세를 소개해요.
				음식은 맛있었지만 서비스는 아쉬웠어요.
				인근 공영주차장에서 무료 주차 가능해요.
				과거에는 메뉴 가격이 6,000원이었어요.
				""", 0)), "카페 온", "서울 마포구 길 12");
		assertThat(result.facts()).extracting(ResearchFact::value)
				.contains(new ResearchFact.SignatureFeature("「한옥에서 즐기는 오마카세를 소개해요.」라는 소개", ResearchFact.Predicate.HAS),
						new ResearchFact.SignatureFeature("「음식은 맛있었지만 서비스는 아쉬웠어요.」라는 후기", ResearchFact.Predicate.HAS))
				.noneMatch(value -> value instanceof ResearchFact.Parking || value instanceof PriceRange);
		assertThat(result.facts()).allSatisfy(fact -> assertThat(fact.citations()).hasSize(1));
	}

	@Test
	void doesNotTruncateLongReviewsOrLeakBoilerplateIntoObservations() {
		var result = GeneralResearchParser.parse(List.of(source("https://blog.example.org/long",
				identity() + "\n음식과 분위기가 " + "아주 ".repeat(50) + "좋았어요.\n" + """
				맛있는 메뉴가 많아서...
				예약 문의: guest@example.org
				[{"title":"카페 온 맛있는 메뉴 소개","profile":"private"}]
				Copyright 2026
				후식 메뉴가 맛있어요.
				""", 0)), "카페 온", "서울 마포구 길 12");
		assertThat(result.facts()).isEmpty();
	}

	@Test
	void keepsCompleteSentencesAndTargetClausesWithoutSplittingAdverbsOrRetainingNavigation() {
		assertThat(SourceObservation.fromLine("메뉴들이 다 평범합니다.", "카페 온"))
				.containsExactly(new ResearchFact.SignatureFeature(
						"「메뉴들이 다 평범합니다.」라는 후기", ResearchFact.Predicate.HAS));
		assertThat(SourceObservation.fromLine("음식이 맛있어요. 새로운 메뉴는...", "카페 온"))
				.containsExactly(new ResearchFact.SignatureFeature(
						"「음식이 맛있어요.」라는 후기", ResearchFact.Predicate.HAS));
		String locationPrefix = "서울의 오래된 골목 안쪽에 자리한 ";
		assertThat(SourceObservation.fromLine(locationPrefix
				+ "카페 온은 계절 재료로 만드는 다양한 요리를 선보여요", "카페 온"))
				.containsExactly(new ResearchFact.SignatureFeature(
						"「계절 재료로 만드는 다양한 요리를 선보여요」라는 소개", ResearchFact.Predicate.HAS));
		assertThat(SourceObservation.fromLine("예전에 " + locationPrefix
				+ "카페 온은 계절 재료로 만드는 다양한 요리를 선보여요", "카페 온")).isEmpty();
		for (String navigation : List.of("다이닝코드는 회원분들에게 보다", "이곳과 비슷한 맛집",
				"상세 메뉴는 아래 사진을 참고해 주세요!", "근처에는 식당이 많아요.", "많이 방문해 주세요")) {
			assertThat(SourceObservation.fromLine(navigation, "카페 온")).isEmpty();
		}
	}

	@Test
	void separatesCataloguePriceRangesFromMenuNamesWithoutAssumingCurrency() {
		var result = GeneralResearchParser.parse(List.of(source("https://food.example.org/ranges",
					identity() + "\n" + """
				메뉴
				차 5,000 - 8,000
				칵테일 12,000 ~ 18,000원
				""", 0)), "카페 온", "서울 마포구 길 12");
		assertThat(result.facts()).extracting(ResearchFact::value).containsExactlyInAnyOrder(
				new ResearchFact.RepresentativeMenu("차"),
				new ResearchFact.RepresentativeMenu("칵테일"),
				new PriceRange("KRW", 12000L, 18000L, ResearchFact.PriceBasis.ITEM, "칵테일"));
	}

	@Test
	void acceptsMenuCatalogueAndQuotedItemPriceWithoutInventingMissingCurrency() {
		var result = GeneralResearchParser.parse(List.of(source(
					"https://food.example.org/catalogue", identity() + "\n" + """

				메뉴
				바질 샌드위치 12000
				레몬 파이 7,500원
				# 방문 후기
				> 콜드브루 5,500원
				> 주차 요금 3,000원
				> 과거에는 라떼 2,000원
				""", 0)), "카페 온", "서울 마포구 길 12");
		assertThat(result.facts()).extracting(ResearchFact::value)
			.contains(new ResearchFact.RepresentativeMenu("바질 샌드위치"),
					new ResearchFact.RepresentativeMenu("레몬 파이"),
					new ResearchFact.RepresentativeMenu("콜드브루"))
			.noneMatch(value -> value instanceof PriceRange price && Long.valueOf(12000).equals(price.minimumKrw()))
			.noneMatch(value -> value.toString().contains("주차 요금") || value.toString().contains("과거"));
	}

	@Test
	void parsesNaturalKoreanFactsAndRejectsUnsupportedContext() {
		var result = GeneralResearchParser.parse(List.of(source(
				"https://food.example.org/natural", """
						카페 온은 서울특별시 마포구 어울마당로 12에 있다.
						말차라떼가 인기다.
						도자기 만들기 체험을 제공한다.
						주차할 수 없다.
						라떼는 6,000원이다.
						과거에는 아메리카노가 인기다.
						주차 가능 여부 문의?
						옆 가게는 주차 가능하다.
						""", 0)),
				"카페 온", "서울특별시 마포구 어울마당로 12", null);

		assertThat(result.status()).isEqualTo(GeneralResearchParser.Status.AVAILABLE);
		assertThat(result.facts()).extracting(ResearchFact::value)
			.contains(new ResearchFact.RepresentativeMenu("말차라떼"),
					new ResearchFact.SignatureFeature("도자기 만들기 체험",
							ResearchFact.Predicate.OFFERS),
					new ResearchFact.Parking(ResearchFact.Availability.UNAVAILABLE),
					new PriceRange("KRW", 6_000L, 6_000L,
							ResearchFact.PriceBasis.ITEM, "라떼"))
			.noneMatch(value -> value.toString().contains("아메리카노"));
	}

	@Test
	void parsesNaturalFactsInsideMarkdownTableCells() {
		var result = GeneralResearchParser.parse(List.of(source(
				"https://food.example.org/table", """
						| 장소 | 카페 온 |
						| --- | --- |
						| 주소 | 서울특별시 마포구 어울마당로 12 |
						| 추천 | 콜드브루가 인기다 |
						| 체험 | 드립 클래스 체험을 제공한다 |
						""", 0)),
				"카페 온", "서울특별시 마포구 어울마당로 12", null);

		assertThat(result.facts()).extracting(ResearchFact::value)
			.containsExactlyInAnyOrder(
					new ResearchFact.RepresentativeMenu("콜드브루"),
					new ResearchFact.SignatureFeature("드립 클래스 체험",
							ResearchFact.Predicate.OFFERS));
	}

	@Test
	void nameOnlyIdentityKeepsWeakFactsButRequiresBranchOrAddressForSensitiveFacts() {
		var result = GeneralResearchParser.parse(List.of(source(
				"https://food.example.org/name-only", """
						카페 온
						말차라떼가 인기다.
						도자기 체험을 제공한다.
						라떼는 6,000원이다.
						주차할 수 없다.
						""", 0)),
				"카페 온", "서울특별시 마포구 어울마당로 12", null);

		assertThat(result.facts()).extracting(ResearchFact::value)
			.containsExactlyInAnyOrder(
					new ResearchFact.RepresentativeMenu("말차라떼"),
					new ResearchFact.SignatureFeature("도자기 체험",
							ResearchFact.Predicate.OFFERS));
		assertThat(result.validSubsetOnly()).isTrue();
	}

	@Test
	void scopesAMultiPlaceArticleToTheTargetParagraph() {
		var result = GeneralResearchParser.parse(List.of(source(
				"https://food.example.org/multiple", """
						# 본지르르 성수점
						본지르르 성수점에서는 말차라떼가 인기다.
						서울특별시 성동구 광나루로4가길 13

						# 본지르르 한남점
						본지르르 한남점에서는 크림라떼가 인기다.
						서울특별시 용산구 이태원로 20
						""", 0)),
				"본지르르 성수점", "서울특별시 성동구 광나루로4가길 13", null);

		assertThat(result.facts()).extracting(ResearchFact::value)
			.containsExactly(new ResearchFact.RepresentativeMenu("말차라떼"));
	}

	@Test
	void preservesHeadingBulletsAndStrongIdentityParkingAndPrice() {
		String markdown = """
				# 카페 온
				서울특별시 마포구 어울마당로 12
				# 대표 메뉴
				- 말차라떼
				- 카푸치노
				주차 가능
				가격: 10,000원대
				""";

		var result = GeneralResearchParser.parse(
				List.of(source("https://food.example.org/a", markdown, 0)),
				"카페 온", "서울특별시 마포구 어울마당로 12");

		assertThat(result.status()).isEqualTo(GeneralResearchParser.Status.AVAILABLE);
		assertThat(result.facts()).hasSize(4);
		assertThat(result.facts().stream().map(ResearchFact::value))
			.anyMatch(value -> value instanceof ResearchFact.RepresentativeMenu menu
					&& menu.name().equals("말차라떼"))
			.anyMatch(value -> value instanceof ResearchFact.RepresentativeMenu menu
					&& menu.name().equals("카푸치노"))
			.anyMatch(value -> value instanceof ResearchFact.Parking)
			.anyMatch(value -> value instanceof PriceRange price
					&& price.currency().equals("KRW")
					&& price.minimumKrw() == 10_000 && price.maximumKrw() == 19_999);
	}

	@Test
	void appliesParkingGrammarToEveryLineConsumedByAHeadingBlock() {
		var result = GeneralResearchParser.parse(List.of(source(
					"https://food.example.org/heading-parking", identity() + "\n" + """

				# 대표 메뉴
				- 말차라떼
				- 주차 가능
				""", 0)), "카페 온", "서울 마포구 길 12");

		assertThat(result.facts()).anyMatch(fact -> fact.value()
				.equals(new ResearchFact.Parking(ResearchFact.Availability.AVAILABLE)));
	}

	@Test
	void acceptsOnlyTheExactZeroToThreeSpaceMarkdownBulletPrefix() {
		for (String prefix : List.of("", " ", "  ", "   ")) {
			var accepted = GeneralResearchParser.parse(List.of(source(
					"https://food.example.org/accepted-" + prefix.length(),
					identity() + "\n# 대표 메뉴\n" + prefix + "- 말차라떼", 0)),
					"카페 온", "서울 마포구 길 12");
			assertThat(accepted.facts()).as("leading spaces=" + prefix.length()).hasSize(1);
		}

		var codeBlock = GeneralResearchParser.parse(List.of(source(
				"https://food.example.org/code-block",
				identity() + "\n# 대표 메뉴\n    - 말차라떼", 0)),
				"카페 온", "서울 마포구 길 12");

		assertThat(codeBlock.status()).isEqualTo(GeneralResearchParser.Status.NOT_FOUND);
		assertThat(codeBlock.facts()).isEmpty();
	}

	@Test
	void keepsValidSiblingsWhenPriceIsMalformedAndMarksSubset() {
		String markdown = """
				# 카페 온
				서울 마포구 어울마당로 12
				대표 메뉴: 말차라떼
				가격: 01원
				""";

		var result = GeneralResearchParser.parse(
				List.of(source("https://food.example.org/a", markdown, 0)),
				"카페 온", "서울특별시 마포구 어울마당로 12");

		assertThat(result.facts()).hasSize(1);
		assertThat(result.validSubsetOnly()).isTrue();
	}

	@Test
	void dropsOnlyConflictedParkingClassAndPreservesMenu() {
		String markdown = """
				# 카페 온
				서울 마포구 어울마당로 12
				대표 메뉴: 말차라떼
				주차 가능
				주차 불가
				""";

		var result = GeneralResearchParser.parse(
				List.of(source("https://food.example.org/a", markdown, 0)),
				"카페 온", "서울 마포구 어울마당로 12");

		assertThat(result.status()).isEqualTo(GeneralResearchParser.Status.CONFLICTED);
		assertThat(result.facts()).singleElement()
			.extracting(ResearchFact::value)
			.isInstanceOf(ResearchFact.RepresentativeMenu.class);
	}

	@Test
	void dedupesExactMenuAndRetainsDiverseCitations() {
		String first = "# 카페 온\n서울 마포구 길 12\n대표 메뉴: 말차라떼";
		String second = "# 카페 온\n서울 마포구 길 12\n인기 메뉴: 말차라떼";

		var result = GeneralResearchParser.parse(List.of(
				source("https://one.example.org/a", first, 0),
				source("https://two.example.org/a", second, 1)),
				"카페 온", "서울 마포구 길 12");

		assertThat(result.facts()).singleElement()
			.satisfies(fact -> assertThat(fact.citations()).hasSize(2));
		assertThat(result.candidateCount()).isEqualTo(2);
		assertThat(result.acceptedCandidateCount()).isEqualTo(1);
		assertThat(result.deduplicatedCandidateCount()).isEqualTo(1);
		assertThat(result.rejectedCandidateCount()).isZero();
		assertThat(result.conflictRemovedCandidateCount()).isZero();
		assertThat(result.capDroppedCandidateCount()).isZero();
	}

	@Test
	void preservesDistinctExactCitationsThatShareOneCanonicalUrl() {
		String markdown = identity() + "\n대표 메뉴: 말차라떼";
		String url = "https://one.example.org/a";
		var first = new Citation(SourceKind.GENERAL_WEB_PAGE,
				RetrievalMethod.TAVILY_SEARCH, url, "첫 제목", null, OBSERVED_AT);
		var second = new Citation(SourceKind.GENERAL_WEB_PAGE,
				RetrievalMethod.TAVILY_SEARCH, url, "둘째 제목", null, OBSERVED_AT);

		var result = GeneralResearchParser.parse(List.of(
				new SearchSource(first, markdown, 0),
				new SearchSource(second, markdown, 1)),
				"카페 온", "서울 마포구 길 12");

		assertThat(result.facts()).singleElement()
			.satisfies(fact -> assertThat(fact.citations()).containsExactlyInAnyOrder(first, second));
	}

	@Test
	void normalizesEveryUnicodeWhiteSpaceInSourceTitlesAndRejectsEmptyPlaceNames() {
		assertThat(ResearchText.sourceTitle("카페\u0085온")).isEqualTo("카페 온");
		assertThat(ResearchText.sourceTitle("카페\u001c온")).isNull();
		assertThat(ResearchText.sourceTitle("\u001c카페 온")).isNull();
		assertThat(ResearchText.sourceTitle("카페 온\u001c")).isNull();
		assertThat(ResearchText.sourceTitle("카페\u200B온")).isNull();
		assertThat(ResearchText.sourceTitle("카페\u2028온")).isNull();
		assertThat(ResearchText.sourceTitle("   ")).isNull();
		assertThat(PlaceIdentityMatcher.match(ResearchText.document("서울 마포구 길 12"),
				"---", "서울 마포구 길 12"))
			.isEqualTo(PlaceIdentityMatcher.Strength.NONE);
	}

	@Test
	void findsAddressAnchorsAcrossTheEligibleNameWindow() {
		var document = ResearchText.document("# 카페 온\n서울\n마포구\n길 12");

		assertThat(PlaceIdentityMatcher.match(document, "카페 온", "서울 마포구 길 12"))
			.isEqualTo(PlaceIdentityMatcher.Strength.STRONG);
	}

	@Test
	void normalizesDatabaseAddressPunctuationForDocumentScopedIdentity() {
		var document = ResearchText.document("# 카페 온\n서울 마포구 길 12");

		assertThat(PlaceIdentityMatcher.match(
				document, "카페 온", "서울특별시, 마포구 길 12"))
			.isEqualTo(PlaceIdentityMatcher.Strength.STRONG);
	}

	@Test
	void exposesBoundedInputAndLocalRejectionSignalsWithoutChangingNotFound() {
		String truncated = identity() + "\n" + "무관한 줄\n".repeat(4_095);
		var bounded = GeneralResearchParser.parse(List.of(source(
				"https://food.example.org/bounded", truncated, 0)),
				"카페 온", "서울 마포구 길 12");
		var rejected = GeneralResearchParser.parse(List.of(source(
				"https://food.example.org/rejected", identity() + "\n가격: 01원", 0)),
				"카페 온", "서울 마포구 길 12");

		assertThat(bounded.boundedInputTruncated()).isTrue();
		assertThat(bounded.validSubsetOnly()).isFalse();
		assertThat(rejected.status()).isEqualTo(GeneralResearchParser.Status.NOT_FOUND);
		assertThat(rejected.localRejection()).isTrue();
		assertThat(rejected.validSubsetOnly()).isFalse();
	}

	@Test
	void rejectsAnOversizeNormalizedLineBeforeTrimmingTrailingSpaces() {
		String candidate = "대표 메뉴: 말차";
		int padding = 1_025 - candidate.getBytes(StandardCharsets.UTF_8).length;
		var result = GeneralResearchParser.parse(List.of(source(
				"https://food.example.org/trailing-spaces",
				identity() + "\n" + candidate + " ".repeat(padding), 0)),
				"카페 온", "서울 마포구 길 12");

		assertThat(result.status()).isEqualTo(GeneralResearchParser.Status.NOT_FOUND);
		assertThat(result.facts()).isEmpty();
		assertThat(result.localRejection()).isTrue();
	}

	@Test
	void scansAllNineHeadingBulletsThenUsesHostDiverseCap() {
		StringBuilder first = new StringBuilder(
				"# 카페 온\n서울 마포구 길 12\n# 대표 메뉴\n");
		for (int index = 1; index <= 9; index++) {
			first.append("- 메뉴").append(index).append('\n');
		}
		String second = "# 카페 온\n서울 마포구 길 12\n대표 메뉴: 다른호스트";

		var result = GeneralResearchParser.parse(List.of(
				source("https://one.example.org/a", first.toString(), 0),
				source("https://two.example.org/a", second, 1)),
				"카페 온", "서울 마포구 길 12");

		assertThat(result.facts()).hasSize(8);
		assertThat(result.capDropped()).isTrue();
		assertThat(result.facts()).anyMatch(fact -> fact.value()
				.equals(new ResearchFact.RepresentativeMenu("다른호스트")));
	}

	@Test
	void acceptsEveryApprovedPriceNumberAndRejectsNoncanonicalFormsLocally() {
		for (String value : List.of("0원", "1000원", "1,000원", "1,000,000원", "1만원",
				"10만원", "1,000만원")) {
			var result = GeneralResearchParser.parse(List.of(source(
					"https://food.example.org/" + value.hashCode(), identity() + "\n가격: " + value,
					0)), "카페 온", "서울 마포구 길 12");
			assertThat(result.facts()).as(value).hasSize(1);
		}
		for (String value : List.of("01원", "0,000원", "1,00원", "1,0만원", "1.5만원",
				"1만5000원", "-1000원", "+1000원")) {
			var result = GeneralResearchParser.parse(List.of(source(
					"https://food.example.org/" + Math.abs(value.hashCode()),
					identity() + "\n대표 메뉴: 말차\n가격: " + value, 0)),
					"카페 온", "서울 마포구 길 12");
			assertThat(result.facts()).as(value).hasSize(1);
			assertThat(result.validSubsetOnly()).as(value).isTrue();
		}
	}

	@Test
	void mapsEveryPriceFormBasisAndSubjectIntoTheClosedKrwShape() {
		var result = GeneralResearchParser.parse(List.of(source(
					"https://food.example.org/prices", identity() + "\n" + """

				1인 가격: 10,000원부터
				메뉴 가격: 말차 : 20,000원 이하
				가격대: 코스 30,000원~50,000원
				""", 0)), "카페 온", "서울 마포구 길 12");

		assertThat(result.facts()).extracting(ResearchFact::value)
			.containsExactlyInAnyOrder(
					new PriceRange("KRW", 10_000L, null,
							ResearchFact.PriceBasis.PERSON, null),
					new PriceRange("KRW", null, 20_000L,
							ResearchFact.PriceBasis.ITEM, "말차"),
					new PriceRange("KRW", 30_000L, 50_000L,
							ResearchFact.PriceBasis.UNKNOWN, "코스"));
	}

	@Test
	void rejectsUncertainParkingWithoutDiscardingAnUnrelatedMenu() {
		var result = GeneralResearchParser.parse(List.of(source(
				"https://food.example.org/parking",
				identity() + "\n대표 메뉴: 말차\n주차 가능 여부 문의", 0)),
				"카페 온", "서울 마포구 길 12");

		assertThat(result.facts()).singleElement()
			.extracting(ResearchFact::value)
			.isEqualTo(new ResearchFact.RepresentativeMenu("말차"));
		assertThat(result.validSubsetOnly()).isTrue();
	}

	@Test
	void goldenTestsTheExactNormalizedCitationJcsDigest() {
		var citation = new Citation(SourceKind.GENERAL_WEB_PAGE,
				RetrievalMethod.TAVILY_SEARCH, "https://food.example.org/a", "카페 온",
				null, OBSERVED_AT);

		assertThat(GeneralResearchParser.citationDigest(citation))
			.isEqualTo("d77152c90687d45189b67f0d5cd337670e8f1663ab00268e5200a9ed3f98cfdd");
	}

	private static String identity() {
		return "# 카페 온\n서울 마포구 길 12";
	}

	private static SearchSource source(String url, String markdown, int ordinal) {
		var canonical = CitationUrlCanonicalizer.canonicalize(url);
		return new SearchSource(new Citation(SourceKind.GENERAL_WEB_PAGE,
				RetrievalMethod.TAVILY_SEARCH, canonical.value(), null,
				null, OBSERVED_AT), markdown, ordinal);
	}
}
