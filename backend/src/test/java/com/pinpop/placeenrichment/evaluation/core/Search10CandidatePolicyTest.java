package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter.ConflictAlternative;
import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter.ConflictClaim;
import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter.OfficialClaim;
import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter.Search10Output;

class Search10CandidatePolicyTest {
	private static final String OPERATOR = "상호: 성수 일미락";
	private static final String NUMBER = "사업자등록번호: 123-45-67890";

	@Test
	void longerExtractAndShorterSearchAreNotAConflictWithoutDistinctFacts() {
		SourceAcquisition source = extracted("store", "https://ilmilak.example/store",
				"2026-09-24", "성수 일미락 메뉴와 영업시간. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.OFFICIAL_STORE);
		assertThat(source.evidence().layers()).hasSize(2);
		Candidate candidate = candidate(List.of(fact("menu", Field.MENU, "육회", "store", "메뉴")));
		var result = evaluate(List.of(source), candidate, List.of(), List.of());

		assertThat(result.actualConflictCount()).isZero();
		assertThat(result.unresolved()).isFalse();
		assertThat(new Search10QualityContract.QualityGate().assess(target(), List.of(source),
				result.validation(), java.util.Set.of(), result.unresolved()).outcome())
				.isEqualTo(CandidateExtractionOutcome.USABLE);
	}

	@Test
	void targetOperatorNumberInExtractCanPrioritizeButDoesNotDiscardOpposingEvidence() {
		SourceAcquisition store = extracted("store", "https://ilmilak.example/store",
				"2026-09-24", "성수 일미락 메뉴 A 6,000원. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.OTHER);
		SourceAcquisition blog = extracted("blog", "https://blog.naver.com/other",
				"2026-09-20", "성수일미락 메뉴 A 7,000원", "성수일미락 메뉴",
				SourceTier.OFFICIAL_STORE);
		ConflictClaim conflict = priceConflict("store", "6,000원", "blog", "7,000원");
		Candidate candidate = candidate(List.of(fact("price", Field.PRICE, "6,000원",
				"store", "6,000원")));
		var result = evaluate(List.of(store, blog), candidate, List.of(conflict),
				List.of(new OfficialClaim("store", OPERATOR, NUMBER),
						new OfficialClaim("blog", "성수일미락", NUMBER)));

		assertThat(result.actualConflictCount()).isEqualTo(1);
		assertThat(result.verifiedOfficialSourceCount()).isEqualTo(1);
		assertThat(result.officialPriorityCount()).isEqualTo(1);
		assertThat(result.unresolved()).isFalse();
		assertThat(result.conflicts().getFirst().prioritySourceId()).isEqualTo("store");
		assertThat(result.conflicts().getFirst().claim().alternatives()).hasSize(2);
	}

	@Test
	void targetOperatedHostedPageCanBeOfficialWhenExtractCarriesOperatorNumber() {
		SourceAcquisition hosted = extracted("hosted", "https://blog.naver.com/ilmilak",
				"2026-09-24", "성수 일미락 메뉴 A 6,000원. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.EDITORIAL);
		SourceAcquisition review = extracted("review", "https://review.example/one",
				"2026-09-20", "성수일미락 메뉴 A 7,000원", "성수일미락 메뉴",
				SourceTier.EDITORIAL);
		var result = evaluate(List.of(hosted, review), candidate(List.of(
				fact("price", Field.PRICE, "6,000원", "hosted", "6,000원"))),
				List.of(priceConflict("hosted", "6,000원", "review", "7,000원")),
				List.of(new OfficialClaim("hosted", OPERATOR, NUMBER)));

		assertThat(result.verifiedOfficialSourceCount()).isEqualTo(1);
		assertThat(result.officialPriorityCount()).isEqualTo(1);
		assertThat(result.unresolved()).isFalse();
	}

	@Test
	void officialConflictReplacesTheOpposingCandidateValueAndEvidence() {
		SourceAcquisition store = extracted("store", "https://ilmilak.example/store",
				"2026-09-24", "성수 일미락 메뉴 A 6,000원. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.OTHER);
		SourceAcquisition blog = extracted("blog", "https://blog.naver.com/other",
				"2026-09-20", "성수일미락 메뉴 A 7,000원", "성수일미락 메뉴",
				SourceTier.EDITORIAL);
		ConflictClaim conflict = priceConflict("store", "6,000원", "blog", "7,000원");
		Candidate candidate = candidate(List.of(fact("price", Field.PRICE, "7,000원",
				"blog", "7,000원")));
		var result = evaluate(List.of(store, blog), candidate, List.of(conflict),
				List.of(new OfficialClaim("store", OPERATOR, NUMBER)));

		assertThat(result.officialPriorityCount()).isEqualTo(1);
		assertThat(result.unresolved()).isFalse();
		assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
				.containsExactly("메뉴 A 6,000원");
		assertThat(result.validation().candidate().facts().getFirst().evidence().getFirst().sourceId())
				.isEqualTo("store");
		assertThat(result.conflicts().getFirst().claim().alternatives()).hasSize(2);
		assertThat(new Search10QualityContract.QualityGate().assess(target(),
				List.of(store, blog), result.validation(), java.util.Set.of(),
				result.unresolved()).outcome()).isEqualTo(CandidateExtractionOutcome.USABLE);
	}

	@Test
	void officialAmountReplacesRatherThanRetainingAnIncorrectAmountWithTheSameQuote() {
		SourceAcquisition store = extracted("store", "https://ilmilak.example/store",
				"2026-09-24", "성수 일미락 메뉴 A 6,000원. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.OTHER);
		SourceAcquisition blog = extracted("blog", "https://blog.naver.com/other",
				"2026-09-20", "성수일미락 메뉴 A 7,000원", "성수일미락 메뉴",
				SourceTier.EDITORIAL);
		Candidate candidate = candidate(List.of(fact("price", Field.PRICE, "16,000원",
				"store", "6,000원")));
		var result = evaluate(List.of(store, blog), candidate,
				List.of(priceConflict("store", "6,000원", "blog", "7,000원")),
				List.of(new OfficialClaim("store", OPERATOR, NUMBER)));

		assertThat(result.officialPriorityCount()).isEqualTo(1);
		assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
				.containsExactly("메뉴 A 6,000원");
	}

	@Test
	void anotherMenuPriceFromBlogDoesNotInvalidateOfficialPriority() {
		SourceAcquisition store = extracted("store", "https://ilmilak.example/store",
				"2026-09-24", "성수 일미락 메뉴 A 6,000원. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.OTHER);
		SourceAcquisition blog = extracted("blog", "https://blog.naver.com/other",
				"2026-09-20", "성수일미락 메뉴 A 7,000원, 메뉴 B 8,000원",
				"성수일미락 메뉴", SourceTier.EDITORIAL);
		Candidate candidate = candidate(List.of(
				fact("price-a", Field.PRICE, "메뉴 A 6,000원", "store", "6,000원"),
				fact("price-b", Field.PRICE, "메뉴 B 8,000원", "blog", "8,000원")));
		var result = evaluate(List.of(store, blog), candidate,
				List.of(priceConflict("store", "6,000원", "blog", "7,000원")),
				List.of(new OfficialClaim("store", OPERATOR, NUMBER)));

		assertThat(result.officialPriorityCount()).isEqualTo(1);
		assertThat(result.unresolved()).isFalse();
		assertThat(result.validation().candidate().facts()).hasSize(2);
	}

	@Test
	void freeTextOpposingPriceIsRemovedWhileOfficialAlternativeIsAdopted() {
		SourceAcquisition store = extracted("store", "https://ilmilak.example/store",
				"2026-09-24", "성수 일미락 메뉴 A 6,000원. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.OTHER);
		SourceAcquisition blog = extracted("blog", "https://blog.naver.com/other",
				"2026-09-20", "성수일미락 메뉴 A 가격은 7,000원",
				"성수일미락 메뉴", SourceTier.EDITORIAL);
		Candidate candidate = candidate(List.of(
				fact("official", Field.PRICE, "메뉴 A 가격은 6,000원", "store", "6,000원"),
				fact("opposing", Field.PRICE, "메뉴 A 가격은 7,000원", "blog", "7,000원")));
		var result = evaluate(List.of(store, blog), candidate,
				List.of(priceConflict("store", "6,000원", "blog", "7,000원")),
				List.of(new OfficialClaim("store", OPERATOR, NUMBER)));

		assertThat(result.officialPriorityCount()).isEqualTo(1);
		assertThat(result.unresolved()).isFalse();
		assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
				.containsExactly("메뉴 A 6,000원");
		assertThat(new Search10QualityContract.QualityGate().assess(target(),
				List.of(store, blog), result.validation(), java.util.Set.of(),
				result.unresolved()).outcome()).isEqualTo(CandidateExtractionOutcome.USABLE);
	}

	@Test
	void opposingPriceWithoutSubjectIsReplacedWhenTheSameEvidenceMatches() {
		SourceAcquisition store = extracted("store", "https://ilmilak.example/store",
				"2026-09-24", "성수 일미락 메뉴 A 6,000원. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.OTHER);
		SourceAcquisition blog = extracted("blog", "https://blog.naver.com/other",
				"2026-09-20", "성수일미락 메뉴 A 7,000원", "성수일미락 메뉴",
				SourceTier.EDITORIAL);
		var result = evaluate(List.of(store, blog), candidate(List.of(
				fact("official", Field.PRICE, "현재 가격 6,000원", "store", "6,000원"),
				fact("opposing", Field.PRICE, "현재 가격 7,000원", "blog", "7,000원"))),
				List.of(priceConflict("store", "6,000원", "blog", "7,000원")),
				List.of(new OfficialClaim("store", OPERATOR, NUMBER)));

		assertThat(result.officialPriorityCount()).isEqualTo(1);
		assertThat(result.validUnresolvedConflictCount()).isZero();
		assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
				.containsExactly("메뉴 A 6,000원");
	}

	@Test
	void samePriceForAnotherMenuIsNotAnOpposingEvidenceMatch() {
		SourceAcquisition store = extracted("store", "https://ilmilak.example/store",
				"2026-09-24", "성수 일미락 메뉴 A 6,000원. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.OTHER);
		SourceAcquisition blog = extracted("blog", "https://blog.naver.com/other",
				"2026-09-20", "성수일미락 메뉴 A 7,000원, 메뉴 B 7,000원",
				"성수일미락 메뉴", SourceTier.EDITORIAL);
		ConflictClaim conflict = new ConflictClaim(Field.PRICE, "메뉴 A", List.of(
				new ConflictAlternative("6,000원", new EvidenceLocator("store", "메뉴 A 6,000원")),
				new ConflictAlternative("7,000원", new EvidenceLocator("blog", "메뉴 A 7,000원"))));
		var result = evaluate(List.of(store, blog), candidate(List.of(
				fact("official", Field.PRICE, "6,000원", "store", "메뉴 A 6,000원"),
				fact("other-menu", Field.PRICE, "7,000원", "blog", "메뉴 B 7,000원"))),
				List.of(conflict), List.of(new OfficialClaim("store", OPERATOR, NUMBER)));

		assertThat(result.officialPriorityCount()).isEqualTo(1);
		assertThat(result.unresolved()).isFalse();
		assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
				.containsExactly("메뉴 A 6,000원", "7,000원");
		assertThat(result.validation().candidate().facts().getLast())
				.isEqualTo(fact("other-menu", Field.PRICE, "7,000원", "blog", "메뉴 B 7,000원"));
	}

	@Test
	void subjectPrefixInAnotherMenuCannotMatchWithoutTheSameEvidence() {
		SourceAcquisition store = extracted("store", "https://ilmilak.example/store",
				"2026-09-24", "성수 일미락 메뉴 A 6,000원. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.OTHER);
		SourceAcquisition blog = extracted("blog", "https://review.example/one",
				"2026-09-20", "성수일미락 메뉴 A 7,000원, 메뉴 ABC 7,000원",
				"성수일미락 메뉴", SourceTier.EDITORIAL);
		ConflictClaim conflict = new ConflictClaim(Field.PRICE, "메뉴 A", List.of(
				new ConflictAlternative("6,000원", new EvidenceLocator("store", "메뉴 A 6,000원")),
				new ConflictAlternative("7,000원", new EvidenceLocator("blog", "메뉴 A 7,000원"))));
		var result = evaluate(List.of(store, blog), candidate(List.of(
				fact("official", Field.PRICE, "6,000원", "store", "메뉴 A 6,000원"),
				fact("other-menu", Field.PRICE, "메뉴 ABC 7,000원", "blog", "메뉴 ABC 7,000원"))),
				List.of(conflict), List.of(new OfficialClaim("store", OPERATOR, NUMBER)));

		assertThat(result.officialPriorityCount()).isEqualTo(1);
		assertThat(result.unresolved()).isFalse();
	}

	@Test
	void duplicateConflictClaimsCombineCompetingOfficialAlternatives() {
		SourceAcquisition first = extracted("first", "https://ilmilak.example/store",
				"2026-09-24", "성수 일미락 메뉴 A 6,000원. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.OTHER);
		SourceAcquisition blog = extracted("blog", "https://blog.naver.com/other",
				"2026-09-20", "성수일미락 메뉴 A 7,000원",
				"성수일미락 메뉴", SourceTier.EDITORIAL);
		SourceAcquisition second = extracted("second", "https://ilmilak-two.example/store",
				"2026-09-24", "성수 일미락 메뉴 A 8,000원. " + OPERATOR
						+ " 사업자등록번호: 987-65-43210",
				"성수일미락 메뉴", SourceTier.OTHER);
		Candidate candidate = candidate(List.of(fact("price", Field.PRICE, "6,000원",
				"first", "6,000원")));
		var result = evaluate(List.of(first, blog, second), candidate,
				List.of(priceConflict("first", "6,000원", "blog", "7,000원"),
						priceConflict("first", "6,000원", "second", "8,000원")),
				List.of(new OfficialClaim("first", OPERATOR, NUMBER),
						new OfficialClaim("second", OPERATOR,
								"사업자등록번호: 987-65-43210")));

		assertThat(result.conflicts()).hasSize(1);
		assertThat(result.conflicts().getFirst().claim().alternatives()).hasSize(3);
		assertThat(result.conflicts().getFirst().prioritySourceId()).isEqualTo("first");
		assertThat(result.officialPriorityCount()).isEqualTo(1);
		assertThat(result.unresolved()).isFalse();
	}

	@Test
	void aSharedWholeMenuQuoteDoesNotRemoveOtherNamedItemsWithTheSamePrice() {
		String quote = "메뉴 A 7,000원, 메뉴 B 7,000원";
		var store = extracted("store", "https://store.example/one", "2026-09-24",
				"성수일미락 메뉴 A 6,000원 " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.OTHER);
		var blog = extracted("blog", "https://blog.example/one", "2026-09-20",
				"성수일미락 " + quote, "성수일미락 메뉴", SourceTier.OTHER);
		var result = evaluate(List.of(store, blog), candidate(List.of(
				fact("a", Field.PRICE, "메뉴 A 7,000원", "blog", quote),
				fact("b", Field.PRICE, "메뉴 B 7,000원", "blog", quote))),
				List.of(priceConflict("store", "6,000원", "blog", "7,000원")),
				List.of(new OfficialClaim("store", OPERATOR, NUMBER)));
		assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
				.containsExactly("메뉴 A 6,000원", "메뉴 B 7,000원");
	}

	@Test
	void baseDishConflictReplacesOnlyTheNamedSizeAndRetainsOtherSizePrices() {
		for (String largePrice : List.of("7,000원", "10,000원")) {
			String quote = "감자탕 소 7,000원, 감자탕 대 " + largePrice;
			var first = extracted("first", "https://a.example/store", "2026-09-20",
					"성수일미락 " + quote, "성수일미락 메뉴", SourceTier.OTHER);
			var second = extracted("second", "https://b.example/store", "2026-09-24",
					"성수일미락 감자탕 소 6,000원", "성수일미락 메뉴", SourceTier.OTHER);
			var claim = new ConflictClaim(Field.PRICE, "감자탕", List.of(
					new ConflictAlternative("감자탕 소 7,000원", new EvidenceLocator("first", quote)),
					new ConflictAlternative("감자탕 소 6,000원", new EvidenceLocator("second", "감자탕 소 6,000원"))));
			var result = evaluate(List.of(first, second), candidate(List.of(
					fact("small", Field.PRICE, "감자탕 소 7,000원", "first", quote),
					fact("large", Field.PRICE, "감자탕 대 " + largePrice, "first", quote))),
					List.of(claim), List.of());
			assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
					.containsExactly("감자탕 소 6,000원", "감자탕 대 " + largePrice);
			assertThat(result.unresolved()).isFalse();
		}
	}

	@Test
	void amountBeforeItemNameStillReplacesTheOpposingPrice() {
		var first = extracted("first", "https://a.example/store", "2026-09-20",
				"성수일미락 감자탕 소 7,000원", "성수일미락 메뉴", SourceTier.OTHER);
		var second = extracted("second", "https://b.example/store", "2026-09-24",
				"성수일미락 감자탕 소 6,000원", "성수일미락 메뉴", SourceTier.OTHER);
		var claim = new ConflictClaim(Field.PRICE, "감자탕 소", List.of(
				new ConflictAlternative("감자탕 소 7,000원", new EvidenceLocator("first", "감자탕 소 7,000원")),
				new ConflictAlternative("감자탕 소 6,000원", new EvidenceLocator("second", "감자탕 소 6,000원"))));
		var result = evaluate(List.of(first, second), candidate(List.of(
				fact("old-price", Field.PRICE, "7,000원 감자탕 소", "first", "감자탕 소 7,000원"))),
				List.of(claim), List.of());
		assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
				.containsExactly("감자탕 소 6,000원");
		assertThat(result.unresolved()).isFalse();
	}

	@Test
	void priceAlternativeCannotInventAnAmountAbsentFromItsExactQuote() {
		var first = extracted("first", "https://a.example/store", "2026-09-24",
				"성수일미락 메뉴 A 7,000원", "성수일미락 메뉴", SourceTier.OTHER);
		var second = extracted("second", "https://b.example/store", "2026-09-20",
				"성수일미락 메뉴 A 8,000원", "성수일미락 메뉴", SourceTier.OTHER);
		for (String value : List.of("6,000원", "6000원", "16,000원")) {
			var claim = new ConflictClaim(Field.PRICE, "메뉴 A", List.of(
					new ConflictAlternative(value, new EvidenceLocator("first", "메뉴 A 7,000원")),
					new ConflictAlternative("8,000원", new EvidenceLocator("second", "메뉴 A 8,000원"))));
			var result = evaluate(List.of(first, second), candidate(List.of(
					fact("price", Field.PRICE, "메뉴 A 8,000원", "second", "메뉴 A 8,000원"))),
					List.of(claim), List.of());
			assertThat(result.conflicts().getFirst().status()).isEqualTo(Search10CandidatePolicy.ConflictStatus.INVALID_EVIDENCE);
			assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
					.containsExactly("메뉴 A 8,000원");
		}
		var matching = new ConflictClaim(Field.PRICE, "메뉴 A", List.of(
				new ConflictAlternative("7000원", new EvidenceLocator("first", "메뉴 A 7,000원")),
				new ConflictAlternative("8,000원", new EvidenceLocator("second", "메뉴 A 8,000원"))));
		assertThat(evaluate(List.of(first, second), candidate(List.of()), List.of(matching), List.of()).unresolved()).isFalse();
	}

	@Test
	void differentKnownBranchesAreNotOneConflictForBranchlessTarget() {
		SourceAcquisition seongsu = extractedWithBranch("seongsu",
				"https://ilmilak.example/seongsu", "성수점", "2026-09-24",
				"성수 일미락 성수점 메뉴 A 6,000원. " + OPERATOR + " " + NUMBER,
				"성수일미락 성수점 메뉴", SourceTier.OTHER);
		SourceAcquisition gangnam = extractedWithBranch("gangnam",
				"https://review.example/gangnam", "강남점", "2026-09-20",
				"성수 일미락 강남점 메뉴 A 7,000원",
				"성수일미락 강남점 메뉴", SourceTier.EDITORIAL);
		var result = evaluate(List.of(seongsu, gangnam), candidate(List.of(
				fact("price", Field.PRICE, "6,000원", "seongsu", "6,000원"))),
				List.of(priceConflict("seongsu", "6,000원", "gangnam", "7,000원")),
				List.of(new OfficialClaim("seongsu", OPERATOR, NUMBER)));

		assertThat(result.actualConflictCount()).isZero();
		assertThat(result.officialPriorityCount()).isZero();
		assertThat(result.conflicts().getFirst().status())
				.isEqualTo(Search10CandidatePolicy.ConflictStatus.INVALID_EVIDENCE);
		assertThat(result.unresolved()).isTrue();
	}

	@Test
	void olderOfficialStillWinsWhileSearchOnlyNumberDoesNotGrantOfficialPriority() {
		SourceAcquisition store = extracted("store", "https://ilmilak.example/store",
				"2026-09-10", "성수 일미락 메뉴 A 6,000원. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.BRAND);
		SourceAcquisition newer = extracted("newer", "https://review.example/one",
				"2026-09-24", "성수일미락 메뉴 A 7,000원", "성수일미락 메뉴",
				SourceTier.EDITORIAL);
		ConflictClaim conflict = priceConflict("store", "6,000원", "newer", "7,000원");
		Candidate candidate = candidate(List.of(fact("price", Field.PRICE, "6,000원",
				"store", "6,000원")));
		var old = evaluate(List.of(store, newer), candidate, List.of(conflict),
				List.of(new OfficialClaim("store", OPERATOR, NUMBER)));
		var searchOnly = evaluate(List.of(store, newer), candidate, List.of(conflict),
				List.of(new OfficialClaim("newer", "성수일미락", NUMBER)));

		assertThat(old.officialPriorityCount()).isEqualTo(1);
		assertThat(old.conflicts().getFirst().reason())
				.isEqualTo("official_priority");
		assertThat(searchOnly.verifiedOfficialSourceCount()).isZero();
		assertThat(searchOnly.resolvedCount(Search10CandidatePolicy.ConflictStatus.LATEST_PRIORITY)).isEqualTo(1);
		assertThat(searchOnly.unresolved()).isFalse();
	}

	@Test
	void platformOwnedOrSearchOnlyRegistrationNumberNeverCreatesOfficialPriority() {
		SourceAcquisition platform = extracted("platform", "https://blog.naver.com/store",
				"2026-09-24", "성수 일미락 메뉴 A 6,000원. 운영 주체: 네이버 예약 " + NUMBER,
				"성수일미락 메뉴", SourceTier.OFFICIAL_STORE);
		SourceAcquisition searchOnly = extracted("search", "https://ilmilak.example/store",
				"2026-09-24", "성수 일미락 메뉴 A 7,000원.",
				"성수일미락 메뉴 A 7,000원. " + OPERATOR + " " + NUMBER,
				SourceTier.OFFICIAL_STORE);
		Candidate candidate = candidate(List.of(fact("price", Field.PRICE, "6,000원",
				"platform", "6,000원")));
		var result = evaluate(List.of(platform, searchOnly), candidate,
				List.of(priceConflict("platform", "6,000원", "search", "7,000원")),
				List.of(new OfficialClaim("platform", "운영 주체: 네이버 예약", NUMBER),
						new OfficialClaim("search", OPERATOR, NUMBER)));

		assertThat(result.verifiedOfficialSourceCount()).isZero();
		assertThat(result.actualConflictCount()).isEqualTo(1);
		assertThat(result.officialPriorityCount()).isZero();
		assertThat(result.resolvedCount(Search10CandidatePolicy.ConflictStatus.PROVIDER_ORDER_PRIORITY)).isEqualTo(1);
		assertThat(result.unresolved()).isFalse();
	}

	@Test
	void validCompetingOfficialValuesUseTieBreaksButInvalidQuotesRemainRejected() {
		SourceAcquisition first = extracted("first", "https://store-one.example/one",
				"2026-09-24", "성수 일미락 메뉴 A 6,000원. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.BRAND);
		SourceAcquisition second = extracted("second", "https://store-two.example/two",
				"2026-09-24", "성수 일미락 메뉴 A 7,000원. " + OPERATOR
						+ " 사업자등록번호: 987-65-43210", "성수일미락 메뉴", SourceTier.BRAND);
		Candidate candidate = candidate(List.of(fact("price", Field.PRICE, "6,000원",
				"first", "6,000원")));
		var both = evaluate(List.of(first, second), candidate,
				List.of(priceConflict("first", "6,000원", "second", "7,000원")),
				List.of(new OfficialClaim("first", OPERATOR, NUMBER),
						new OfficialClaim("second", OPERATOR,
								"사업자등록번호: 987-65-43210")));
		var invalid = evaluate(List.of(first, second), candidate,
				List.of(priceConflict("first", "6,000원", "second", "8,000원")),
				List.of(new OfficialClaim("first", OPERATOR, NUMBER)));

		assertThat(both.officialPriorityCount()).isZero();
		assertThat(both.conflicts().getFirst().reason()).isEqualTo("provider_order_priority");
		assertThat(both.validUnresolvedConflictCount()).isZero();
		assertThat(both.invalidEvidenceConflictCount()).isZero();
		assertThat(invalid.actualConflictCount()).isZero();
		assertThat(invalid.validUnresolvedConflictCount()).isZero();
		assertThat(invalid.invalidEvidenceConflictCount()).isEqualTo(1);
		assertThat(invalid.unresolved()).isTrue();
		assertThat(invalid.conflicts().getFirst().status())
				.isEqualTo(Search10CandidatePolicy.ConflictStatus.INVALID_EVIDENCE);
	}

	@Test
	void oneOfficialPageCannotResolveItsOwnExtractVersusSearchContradiction() {
		SourceAcquisition source = extracted("store", "https://ilmilak.example/store",
				"2026-09-24", "성수 일미락 메뉴 A 6,000원. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴 A 7,000원", SourceTier.BRAND);
		Candidate candidate = candidate(List.of(fact("price", Field.PRICE, "6,000원",
				"store", "6,000원")));
		var result = evaluate(List.of(source), candidate,
				List.of(priceConflict("store", "6,000원", "store", "7,000원")),
				List.of(new OfficialClaim("store", OPERATOR, NUMBER)));

		assertThat(result.actualConflictCount()).isEqualTo(1);
		assertThat(result.officialPriorityCount()).isZero();
		assertThat(result.unresolved()).isTrue();
	}

	@Test
	void validatedMenusKeepModelImportanceOrderDedupeThenCapWithoutDroppingPrice() {
		SourceAcquisition source = extracted("store", "https://ilmilak.example/store",
				"2026-09-24", "성수일미락 메뉴: A, B, C, D. A 6,000원.",
				"성수일미락 메뉴", SourceTier.BRAND);
		List<CandidateFact> facts = new ArrayList<>();
		facts.add(fact("a", Field.MENU, "B", "store", "B"));
		facts.add(fact("b", Field.MENU, "A", "store", "A"));
		facts.add(fact("duplicate", Field.MENU, " A ", "store", "A"));
		facts.add(fact("c", Field.MENU, "C", "store", "C"));
		facts.add(fact("d", Field.MENU, "D", "store", "D"));
		facts.add(fact("price", Field.PRICE, "6,000원", "store", "6,000원"));
		var result = evaluate(List.of(source), candidate(facts), List.of(), List.of());

		assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
				.containsExactly("B", "A", "C", "6,000원");
		assertThat(result.duplicateMenusRemoved()).isEqualTo(1);
		assertThat(result.menusCapped()).isEqualTo(1);
	}

	@Test
	void cappedOfficialMenuCannotResolveAConflict() {
		SourceAcquisition store = extracted("store", "https://ilmilak.example/store",
				"2026-09-24", "성수 일미락 메뉴 A, 메뉴 B, 메뉴 C, 메뉴 D. "
						+ OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.OTHER);
		SourceAcquisition blog = extracted("blog", "https://review.example/one",
				"2026-09-20", "성수일미락 메뉴 E", "성수일미락 메뉴",
				SourceTier.EDITORIAL);
		var result = evaluate(List.of(store, blog), candidate(List.of(
				fact("a", Field.MENU, "A", "store", "메뉴 A"),
				fact("b", Field.MENU, "B", "store", "메뉴 B"),
				fact("c", Field.MENU, "C", "store", "메뉴 C"),
				fact("d", Field.MENU, "D", "store", "메뉴 D"))),
				List.of(menuConflict("store", "D", "blog", "E")),
				List.of(new OfficialClaim("store", OPERATOR, NUMBER)));

		assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
				.containsExactly("A", "B", "C");
		assertThat(result.menusCapped()).isEqualTo(1);
		assertThat(result.officialPriorityCount()).isZero();
		assertThat(result.validUnresolvedConflictCount()).isEqualTo(1);
	}

	@Test
	void officialMenuReplacementPreservesPriorityEvidenceThroughDedupe() {
		SourceAcquisition store = extracted("store", "https://ilmilak.example/store",
				"2026-09-24", "성수 일미락 메뉴 D. " + OPERATOR + " " + NUMBER,
				"성수일미락 메뉴", SourceTier.OTHER);
		SourceAcquisition blog = extracted("blog", "https://review.example/one",
				"2026-09-20", "성수일미락 메뉴 D, 메뉴 E",
				"성수일미락 메뉴", SourceTier.EDITORIAL);
		var result = evaluate(List.of(store, blog), candidate(List.of(
				fact("blog-d", Field.MENU, "D", "blog", "메뉴 D"),
				fact("store-d", Field.MENU, "D", "store", "메뉴 D"))),
				List.of(menuConflict("store", "D", "blog", "E")),
				List.of(new OfficialClaim("store", OPERATOR, NUMBER)));

		assertThat(result.validation().candidate().facts()).extracting(CandidateFact::factId)
				.containsExactly("blog-d");
		assertThat(result.duplicateMenusRemoved()).isZero();
		assertThat(result.officialPriorityCount()).isEqualTo(1);
		assertThat(result.validUnresolvedConflictCount()).isZero();
		assertThat(result.validation().candidate().facts().getFirst().evidence().getFirst().sourceId())
				.isEqualTo("store");
	}

	@Test
	void identicalMenusFromPrimaryAndOutputRecoveryReachDuplicateMetric() {
		SourceAcquisition store = extracted("store", "https://ilmilak.example/store",
				"2026-09-24", "성수일미락 메뉴 A", "성수일미락 메뉴 A",
				SourceTier.OTHER);
		String duplicate = "{\"field\":\"MENU\",\"value\":\"A\","
				+ "\"evidence\":[{\"sourceId\":\"store\",\"quote\":\"메뉴 A\"}]}";
		String body = "{\"facts\":[" + duplicate + "," + duplicate + "]}";
		var input = new FlashInput(FlashInputOutcome.READY,
				List.of(store.source().document()));
		for (boolean recover : List.of(false, true)) {
			var output = EvaluationCandidateAdapter.search10().runSearch10(Arm.C,
					target().target(), input, invocation -> {
				assertThat(invocation.systemInstruction()).contains("one dish type", "주차 없음 and 주차 불가능",
						"whole supported schedule from one source");
				return new EvaluationCandidateAdapter.ModelResponse(
						recover && invocation.group() == EvaluationCandidateProfile.Group.PRIMARY
								? FinishReason.MAX_TOKENS : FinishReason.STOP,
						invocation.group() == EvaluationCandidateProfile.Group.PRIMARY && !recover
								|| invocation.group() == EvaluationCandidateProfile.Group.MENU_PRICES
								? body : "{\"facts\":[]}");
			});
			assertThat(output.candidate().facts()).hasSize(2);
			var result = evaluate(List.of(store), output.candidate(), List.of(), List.of());
			assertThat(result.duplicateMenusRemoved()).isEqualTo(1);
			assertThat(result.validation().candidate().facts()).hasSize(1);
		}
	}

	@Test
	void comparableIsoRfcAndEpochDatesChooseTheLatestEvenWithLowerScore() {
		for (String date : List.of("2026-09-24", "2026-09-24T10:00:00+09:00",
				"Thu, 24 Sep 2026 10:00:00 GMT",
				Long.toString(Instant.parse("2026-09-24T10:00:00Z").toEpochMilli()),
				Long.toString(Instant.parse("2026-09-24T10:00:00Z").getEpochSecond()))) {
			var older = metadata(extracted("old", "https://old.example/store", "2026-09-20",
					"성수일미락 메뉴 A 6,000원", "성수일미락 메뉴", SourceTier.OTHER), "2026-09-20", "0.99", 0);
			var newer = metadata(extracted("new", "https://new.example/store", date,
					"성수일미락 메뉴 A 7,000원", "성수일미락 메뉴", SourceTier.OTHER), date, "0.1", 1);
			var result = evaluate(List.of(older, newer), candidate(List.of(
					fact("old-price", Field.PRICE, "메뉴 A 6,000원", "old", "메뉴 A 6,000원"))),
					List.of(priceConflict("old", "6,000원", "new", "7,000원")), List.of());
			assertThat(result.conflicts().getFirst().status()).isEqualTo(Search10CandidatePolicy.ConflictStatus.LATEST_PRIORITY);
			assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
					.containsExactly("메뉴 A 7,000원");
		}
	}

	@Test
	void anyUnknownOrFutureDateSkipsTheWholeDateTierAndUsesScore() {
		for (String unknown : java.util.Arrays.asList(null, "not-a-date", "2030-01-01")) {
			var a = metadata(extracted("a", "https://a.example/store", "2026-09-20",
					"성수일미락 메뉴 A 6,000원", "성수일미락 메뉴", SourceTier.OTHER), "2026-09-20", "0.8", 2);
			var b = metadata(extracted("b", "https://b.example/store", "2026-09-24",
					"성수일미락 메뉴 A 7,000원", "성수일미락 메뉴", SourceTier.OTHER), "2026-09-24", "0.7", 1);
			var c = metadata(extracted("c", "https://c.example/store", unknown,
					"성수일미락 메뉴 A 8,000원", "성수일미락 메뉴", SourceTier.OTHER), unknown, "0.9", 0);
			var claim = new ConflictClaim(Field.PRICE, "메뉴 A", List.of(
					new ConflictAlternative("6,000원", new EvidenceLocator("a", "6,000원")),
					new ConflictAlternative("7,000원", new EvidenceLocator("b", "7,000원")),
					new ConflictAlternative("8,000원", new EvidenceLocator("c", "8,000원"))));
			var result = evaluate(List.of(a, b, c), candidate(List.of()), List.of(claim), List.of());
			assertThat(result.conflicts().getFirst().status()).isEqualTo(Search10CandidatePolicy.ConflictStatus.SCORE_PRIORITY);
			assertThat(result.conflicts().getFirst().prioritySourceId()).isEqualTo("c");
			assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value).containsExactly("메뉴 A 8,000원");
		}
	}

	@Test
	void missingAndTiedScoresUseOriginalProviderOrderNotModelArrayOrder() {
		for (String score : java.util.Arrays.asList(null, "0.7")) {
			var first = metadata(extracted("first", "https://a.example/store", null,
					"성수일미락 메뉴 A 6,000원", "성수일미락 메뉴", SourceTier.OTHER), null, score, 0);
			var second = metadata(extracted("second", "https://b.example/store", null,
					"성수일미락 메뉴 A 7,000원", "성수일미락 메뉴", SourceTier.OTHER), null, score, 1);
			var result = evaluate(List.of(second, first), candidate(List.of()),
					List.of(priceConflict("second", "7,000원", "first", "6,000원")), List.of());
			assertThat(result.conflicts().getFirst().status()).isEqualTo(Search10CandidatePolicy.ConflictStatus.PROVIDER_ORDER_PRIORITY);
			assertThat(result.conflicts().getFirst().prioritySourceId()).isEqualTo("first");
		}
	}

	@Test
	void parkingUnavailableSynonymsAreEquivalentButPaidConditionsAreNot() {
		var first = extracted("first", "https://a.example/store", "2026-09-20",
				"성수일미락 주차 없음", "성수일미락 주차", SourceTier.OTHER);
		for (String secondValue : List.of("주차 불가능", "유료 주차 가능")) {
			var second = extracted("second", "https://b.example/store", "2026-09-24",
					"성수일미락 " + secondValue, "성수일미락 주차", SourceTier.OTHER);
			var claim = new ConflictClaim(Field.PARKING, "주차", List.of(
					new ConflictAlternative("주차 없음", new EvidenceLocator("first", "주차 없음")),
					new ConflictAlternative(secondValue, new EvidenceLocator("second", secondValue))));
			var result = evaluate(List.of(first, second), candidate(List.of()), List.of(claim), List.of());
			assertThat(result.actualConflictCount()).isEqualTo(secondValue.equals("주차 불가능") ? 0 : 1);
			assertThat(result.conflicts().getFirst().status()).isEqualTo(secondValue.equals("주차 불가능")
					? Search10CandidatePolicy.ConflictStatus.EQUIVALENT : Search10CandidatePolicy.ConflictStatus.LATEST_PRIORITY);
			assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value).containsExactly(secondValue);
			assertThat(result.conflicts().getFirst().claim().alternatives()).hasSize(2);
		}
	}

	@Test
	void resolvingFreeVersusPaidParkingKeepsValetAndWeekdayConditions() {
		String quote = "무료 주차 가능, 발렛 가능, 평일만 이용 가능";
		var first = extracted("first", "https://a.example/store", "2026-09-20",
				"성수일미락 " + quote, "성수일미락 주차", SourceTier.OTHER);
		var second = extracted("second", "https://b.example/store", "2026-09-24",
				"성수일미락 유료 주차 가능", "성수일미락 주차", SourceTier.OTHER);
		var claim = new ConflictClaim(Field.PARKING, "주차 요금", List.of(
				new ConflictAlternative("무료 주차 가능", new EvidenceLocator("first", quote)),
				new ConflictAlternative("유료 주차 가능", new EvidenceLocator("second", "유료 주차 가능"))));
		var result = evaluate(List.of(first, second), candidate(List.of(
				fact("parking", Field.PARKING, "무료 주차 가능", "first", quote),
				fact("valet", Field.PARKING, "발렛 가능", "first", quote),
				fact("weekday", Field.PARKING, "평일만 이용 가능", "first", quote))), List.of(claim), List.of());
		assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
				.containsExactly("유료 주차 가능", "발렛 가능", "평일만 이용 가능");
		assertThat(result.unresolved()).isFalse();
		assertThat(result.validation().candidate().facts().subList(1, 3))
				.containsExactly(fact("valet", Field.PARKING, "발렛 가능", "first", quote),
						fact("weekday", Field.PARKING, "평일만 이용 가능", "first", quote));
	}

	@Test
	void compoundParkingReplacesOnlyTheExplicitClauseAndRetainsOriginalEvidence() {
		for (String separator : List.of(", ", "; ", "\n")) {
			String quote = "무료 주차 가능" + separator + "발렛 가능" + separator + "평일만 이용 가능";
			var result = parkingResult(quote, List.of(fact("compound", Field.PARKING, quote, "first", quote)));
			assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
					.containsExactly("유료 주차 가능", "발렛 가능, 평일만 이용 가능");
			assertThat(result.validation().candidate().facts().getFirst().evidence())
					.containsExactly(new EvidenceLocator("second", "유료 주차 가능"));
			assertThat(result.validation().candidate().facts().getLast().evidence())
					.containsExactly(new EvidenceLocator("first", quote));
			assertThat(result.conflicts().getFirst().status()).isEqualTo(Search10CandidatePolicy.ConflictStatus.LATEST_PRIORITY);
			assertThat(result.conflicts().getFirst().reason()).isEqualTo("latest_priority");
			assertThat(result.conflicts().getFirst().claim().alternatives()).hasSize(2);
			assertThat(result.unresolved()).isFalse();
		}
	}

	@Test
	void wholeCompoundParkingAlternativesStayUnresolvedWithoutClauseLinks() {
		String older = "무료 주차 가능, 발렛 불가능";
		String newer = "유료 주차 가능, 발렛 가능";
		var first = extracted("first", "https://a.example/store", "2026-09-20",
				"성수일미락 " + older, "성수일미락 주차", SourceTier.OTHER);
		var second = extracted("second", "https://b.example/store", "2026-09-24",
				"성수일미락 " + newer, "성수일미락 주차", SourceTier.OTHER);
		var claim = new ConflictClaim(Field.PARKING, "주차", List.of(
				new ConflictAlternative(older, new EvidenceLocator("first", older)),
				new ConflictAlternative(newer, new EvidenceLocator("second", newer))));
		var original = fact("parking", Field.PARKING, older, "first", older);
		var result = evaluate(List.of(first, second), candidate(List.of(original)), List.of(claim), List.of());
		assertThat(result.validation().candidate().facts()).containsExactly(original);
		assertThat(result.conflicts().getFirst().reason()).isEqualTo("parking_clause_ambiguous");
		assertThat(result.conflicts().getFirst().selectedAlternative()).isNull();
		assertThat(result.unresolved()).isTrue();
	}

	@Test
	void wholeParkingAlternativesCannotDiscardIndependentClauses() {
		for (List<String> values : List.of(
				List.of("무료 주차 가능, 발렛 가능", "유료 주차 가능"),
				List.of("무료 주차 가능, 발렛 가능, 평일만 이용 가능", "유료 주차 가능, 발렛 가능"),
				List.of("무료 주차 가능, 발렛 가능", "유료 주차 가능, 평일만 이용 가능"),
				List.of("무료 주차 가능, 발렛 가능", "유료 주차 가능, 발렛 가능"),
				List.of("무료 주차 가능 및 발렛 가능", "유료 주차 가능"),
				List.of("무료 주차 가능 그리고 발렛 가능", "유료 주차 가능"),
				List.of("무료 주차 가능 또는 발렛 가능", "유료 주차 가능"),
				List.of("무료 주차 가능 혹은 발렛 가능", "유료 주차 가능"),
				List.of("무료 주차 가능 / 발렛 가능", "유료 주차 가능"),
				List.of("무료 주차 가능 & 발렛 가능", "유료 주차 가능"),
				List.of("무료 주차 가능·발렛 가능", "유료 주차 가능"),
				List.of("무료 주차 가능", "유료 주차 가능 및 발렛 가능"))) {
			String older = values.getFirst();
			String newer = values.getLast();
			var first = extracted("first", "https://a.example/store", "2026-09-20",
					"성수일미락 " + older, "성수일미락 주차", SourceTier.OTHER);
			var second = extracted("second", "https://b.example/store", "2026-09-24",
					"성수일미락 " + newer, "성수일미락 주차", SourceTier.OTHER);
			var claim = new ConflictClaim(Field.PARKING, "주차", List.of(
					new ConflictAlternative(older, new EvidenceLocator("first", older)),
					new ConflictAlternative(newer, new EvidenceLocator("second", newer))));
			var original = fact("parking", Field.PARKING, older, "first", older);
			var result = evaluate(List.of(first, second), candidate(List.of(original)), List.of(claim), List.of());
			assertThat(result.validation().candidate().facts()).containsExactly(original);
			assertThat(result.conflicts().getFirst().reason()).isEqualTo("parking_clause_ambiguous");
			assertThat(result.conflicts().getFirst().selectedAlternative()).isNull();
			assertThat(result.resolvedCount(Search10CandidatePolicy.ConflictStatus.LATEST_PRIORITY)).isZero();
			assertThat(result.unresolved()).isTrue();
		}
	}

	@Test
	void numericCommaIsNotAClauseBoundaryAndNarrowConflictQuoteKeepsTheOtherEvidence() {
		String quote = "무료 주차 가능, 발렛 요금 2,000원";
		var result = parkingResult("무료 주차 가능", List.of(
				fact("compound", Field.PARKING, quote, "first", quote)), quote);
		assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
				.containsExactly("유료 주차 가능", "발렛 요금 2,000원");
		assertThat(result.validation().candidate().facts().getLast().evidence())
				.containsExactly(new EvidenceLocator("first", quote));
		assertThat(result.unresolved()).isFalse();
	}

	@Test
	void fullWidthNumericCommasAndUnicodeDigitsRemainLiteralInRetainedClauses() {
		for (String amount : List.of("2，000", "２，０００", "２,０００")) {
			String quote = "무료 주차 가능， 발렛 요금 " + amount + "원";
			var result = parkingResult("무료 주차 가능", List.of(
					fact("compound", Field.PARKING, quote, "first", quote)), quote);
			assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value)
					.containsExactly("유료 주차 가능", "발렛 요금 " + amount + "원");
			assertThat(result.validation().candidate().facts().getLast().evidence())
					.containsExactly(new EvidenceLocator("first", quote));
			assertThat(result.unresolved()).isFalse();
		}
	}

	@Test
	void retainedClauseCanUseItsOwnAlreadyValidatedSourceEvidence() {
		var first = extracted("first", "https://a.example/store", "2026-09-20",
				"성수일미락 무료 주차 가능", "성수일미락 주차", SourceTier.OTHER);
		var second = extracted("second", "https://b.example/store", "2026-09-24",
				"성수일미락 유료 주차 가능", "성수일미락 주차", SourceTier.OTHER);
		var valet = extracted("valet", "https://c.example/store", "2026-09-20",
				"성수일미락 발렛 가능", "성수일미락 주차", SourceTier.OTHER);
		var locators = List.of(new EvidenceLocator("first", "무료 주차 가능"),
				new EvidenceLocator("valet", "발렛 가능"));
		var original = new CandidateFact("compound", Field.PARKING, "무료 주차 가능, 발렛 가능", locators);
		var claim = new ConflictClaim(Field.PARKING, "주차 요금", List.of(
				new ConflictAlternative("무료 주차 가능", locators.getFirst()),
				new ConflictAlternative("유료 주차 가능", new EvidenceLocator("second", "유료 주차 가능"))));
		var result = evaluate(List.of(first, second, valet), candidate(List.of(original)), List.of(claim), List.of());
		assertThat(result.validation().candidate().facts()).containsExactly(
				fact("priority-0", Field.PARKING, "유료 주차 가능", "second", "유료 주차 가능"),
				new CandidateFact("compound", Field.PARKING, "발렛 가능", locators));
		assertThat(result.unresolved()).isFalse();
	}

	@Test
	void ambiguousCompoundParkingCannotPartiallyRemoveAnEarlierFact() {
		String quote = "무료 주차 가능 및 발렛 가능";
		List<CandidateFact> facts = List.of(
				fact("simple", Field.PARKING, "무료 주차 가능", "first", quote),
				fact("compound", Field.PARKING, quote, "first", quote));
		var result = parkingResult(quote, facts);
		assertThat(result.validation().candidate().facts()).containsExactlyElementsOf(facts);
		assertThat(result.conflicts().getFirst().status()).isEqualTo(Search10CandidatePolicy.ConflictStatus.UNRESOLVED);
		assertThat(result.conflicts().getFirst().reason()).isEqualTo("parking_clause_ambiguous");
		assertThat(result.conflicts().getFirst().selectedAlternative()).isNull();
		assertThat(result.resolvedCount(Search10CandidatePolicy.ConflictStatus.LATEST_PRIORITY)).isZero();
		assertThat(result.unresolved()).isTrue();
	}

	@Test
	void conflictingValueWithoutAnEvidenceAssociationIsNotLeftBesideTheSelectedValue() {
		String quote = "무료 주차 가능, 발렛 가능";
		var first = extracted("first", "https://a.example/store", "2026-09-20",
				"성수일미락 " + quote, "성수일미락 주차", SourceTier.OTHER);
		var second = extracted("second", "https://b.example/store", "2026-09-24",
				"성수일미락 유료 주차 가능", "성수일미락 주차", SourceTier.OTHER);
		var third = extracted("third", "https://c.example/store", "2026-09-20",
				"성수일미락 " + quote, "성수일미락 주차", SourceTier.OTHER);
		var claim = new ConflictClaim(Field.PARKING, "주차 요금", List.of(
				new ConflictAlternative("무료 주차 가능", new EvidenceLocator("first", quote)),
				new ConflictAlternative("유료 주차 가능", new EvidenceLocator("second", "유료 주차 가능"))));
		var original = fact("unassociated", Field.PARKING, quote, "third", quote);
		var result = evaluate(List.of(first, second, third), candidate(List.of(original)), List.of(claim), List.of());
		assertThat(result.validation().candidate().facts()).containsExactly(original);
		assertThat(result.conflicts().getFirst().reason()).isEqualTo("parking_clause_ambiguous");
		assertThat(result.unresolved()).isTrue();
	}

	@Test
	void compoundReplacementAtTheFactCapLeavesAllOriginalFactsAndEvidenceUntouched() {
		String quote = "무료 주차 가능, 발렛 가능";
		for (int size : List.of(CANDIDATE_FACT_CAP - 1, CANDIDATE_FACT_CAP)) {
			List<CandidateFact> facts = new ArrayList<>();
			facts.add(fact("compound", Field.PARKING, quote, "first", quote));
			for (int i = 1; i < size; i++)
				facts.add(fact("feature-" + i, Field.FEATURE_REVIEW, "발렛 가능", "first", quote));
			var result = parkingResult(quote, facts);
			if (size == CANDIDATE_FACT_CAP) {
				assertThat(result.validation().candidate().facts()).containsExactlyElementsOf(facts);
				assertThat(result.conflicts().getFirst().reason()).isEqualTo("candidate_fact_cap");
				assertThat(result.unresolved()).isTrue();
			}
			else {
				assertThat(result.validation().candidate().facts()).hasSize(CANDIDATE_FACT_CAP);
				assertThat(result.validation().candidate().facts().getFirst().value()).isEqualTo("유료 주차 가능");
				assertThat(result.unresolved()).isFalse();
			}
		}
	}

	@Test
	void hoursUseOneWholeScheduleAndLeaveOtherFieldsUnchanged() {
		String olderHours = "매일 08:00~18:00 휴게 12:00~13:00";
		String newerHours = "평일 09:00~21:00 휴게 15:00~16:00 마지막 주문 20:30 주말 휴무";
		var first = extracted("first", "https://a.example/store", "2026-09-20",
				"성수일미락 메뉴 A 6,000원. " + olderHours, "성수일미락 영업시간", SourceTier.OTHER);
		var second = extracted("second", "https://b.example/store", "2026-09-24",
				"성수일미락 " + newerHours, "성수일미락 영업시간", SourceTier.OTHER);
		var claim = new ConflictClaim(Field.BUSINESS_HOURS, "영업시간", List.of(
				new ConflictAlternative(olderHours, new EvidenceLocator("first", olderHours)),
				new ConflictAlternative(newerHours, new EvidenceLocator("second", newerHours))));
		var result = evaluate(List.of(first, second), candidate(List.of(
				fact("hours", Field.BUSINESS_HOURS, olderHours, "first", olderHours),
				fact("menu", Field.MENU, "A", "first", "메뉴 A"))), List.of(claim), List.of());
		assertThat(result.validation().candidate().facts()).extracting(CandidateFact::value).containsExactly(newerHours, "A");
		assertThat(result.validation().candidate().facts().getFirst().evidence()).containsExactly(new EvidenceLocator("second", newerHours));
	}

	private static SourceAcquisition metadata(SourceAcquisition source, String date, String score, int order) {
		SourceDocument original = source.source().document();
		SourceDocument document = new SourceDocument(original.sourceId(), original.url(), original.title(),
				original.text(), date, order, score == null ? null : new BigDecimal(score));
		SearchSource mapped = new SearchSource(document, source.source().pageKind(), source.source().tier(),
				source.source().searchCoverage(), source.source().explicitIdentity());
		return new SourceAcquisition(mapped, source.outcome(), source.coverage(), source.reason(), source.attempts(), source.evidence());
	}

	private static Search10CandidatePolicy.Assessment parkingResult(String quote, List<CandidateFact> facts) {
		return parkingResult(quote, facts, quote);
	}

	private static Search10CandidatePolicy.Assessment parkingResult(String conflictQuote,
			List<CandidateFact> facts, String extractQuote) {
		var first = extracted("first", "https://a.example/store", "2026-09-20",
				"성수일미락 " + extractQuote, "성수일미락 주차", SourceTier.OTHER);
		var second = extracted("second", "https://b.example/store", "2026-09-24",
				"성수일미락 유료 주차 가능", "성수일미락 주차", SourceTier.OTHER);
		var claim = new ConflictClaim(Field.PARKING, "주차 요금", List.of(
				new ConflictAlternative("무료 주차 가능", new EvidenceLocator("first", conflictQuote)),
				new ConflictAlternative("유료 주차 가능", new EvidenceLocator("second", "유료 주차 가능"))));
		return evaluate(List.of(first, second), candidate(facts), List.of(claim), List.of());
	}

	private static Search10CandidatePolicy.Assessment evaluate(List<SourceAcquisition> sources,
			Candidate candidate, List<ConflictClaim> conflicts, List<OfficialClaim> official) {
		AcquisitionBatch batch = new AcquisitionBatch(sources, 1, 0);
		MechanicalValidation validation = validateCandidate(candidate, batch.usableEvidence());
		return new Search10CandidatePolicy().assess(target(), batch,
				new Search10Output(candidate, conflicts, official), validation);
	}

	private static TargetProfile target() {
		return new TargetProfile(new Target("성수일미락", "서울 성동구", null,
				"식당", Instant.parse("2026-09-25T00:00:00Z")), null);
	}

	private static Candidate candidate(List<CandidateFact> facts) {
		return new Candidate(Arm.C, facts.isEmpty() ? CandidateOutcome.NO_FACTS
				: CandidateOutcome.SUCCESS, facts, 1);
	}

	private static CandidateFact fact(String id, Field field, String value,
			String sourceId, String quote) {
		return new CandidateFact(id, field, value, List.of(new EvidenceLocator(sourceId, quote)));
	}

	private static ConflictClaim priceConflict(String first, String firstValue,
			String second, String secondValue) {
		return new ConflictClaim(Field.PRICE, "메뉴 A", List.of(
				new ConflictAlternative(firstValue, new EvidenceLocator(first, firstValue)),
				new ConflictAlternative(secondValue, new EvidenceLocator(second, secondValue))));
	}

	private static ConflictClaim menuConflict(String first, String firstValue,
			String second, String secondValue) {
		return new ConflictClaim(Field.MENU, "대표 메뉴", List.of(
				new ConflictAlternative(firstValue,
						new EvidenceLocator(first, "메뉴 " + firstValue)),
				new ConflictAlternative(secondValue,
						new EvidenceLocator(second, "메뉴 " + secondValue))));
	}

	private static SourceAcquisition extracted(String id, String url, String date,
			String extract, String search, SourceTier tier) {
		return extractedWithBranch(id, url, null, date, extract, search, tier);
	}

	private static SourceAcquisition extractedWithBranch(String id, String url,
			String branch, String date, String extract, String search, SourceTier tier) {
		URI uri = URI.create(url);
		String title = "성수 일미락" + (branch == null ? "" : " " + branch);
		SourceDocument document = new SourceDocument(id, uri, title, search, date, 0);
		SearchSource source = new SearchSource(document, PageKind.DETAIL, tier,
				SourceCoverage.FULL, ExplicitIdentity.none());
		LayeredEvidence evidence = new LayeredEvidence(id, uri, List.of(
				new EvidenceLayer(EvidenceLayerKind.EXTRACT, title, extract,
						date, SourceCoverage.FULL),
				new EvidenceLayer(EvidenceLayerKind.SEARCH, title, search,
						date, SourceCoverage.FULL)), false);
		return new SourceAcquisition(source, SourceAcquisitionOutcome.EXTRACT_USABLE,
				SourceCoverage.FULL, "basic_extract_usable", List.of(new Attempt(ExtractDepth.BASIC,
					AttemptOutcome.SUCCESS, null, Duration.ZERO)), evidence);
	}
}
