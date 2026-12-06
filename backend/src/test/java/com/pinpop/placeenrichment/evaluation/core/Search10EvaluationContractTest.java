package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class Search10EvaluationContractTest {

	@Test
	void decompressedResponseCapRunsBeforeJsonParsing() {
		SearchResponseGate gate = new SearchResponseGate();
		AtomicInteger parses = new AtomicInteger();

		SearchAcquisition atCap = gate.parse(new SizedInputStream(SEARCH_RESPONSE_BODY_CAP), body -> {
			parses.incrementAndGet();
			assertThat(body).hasSize(SEARCH_RESPONSE_BODY_CAP);
			return List.of();
		});
		SearchAcquisition overCap = gate.parse(
				new SizedInputStream(SEARCH_RESPONSE_BODY_CAP + 1), body -> {
					parses.incrementAndGet();
					return List.of();
				});

		assertThat(atCap.outcome()).isEqualTo(SearchAcquisitionOutcome.SEARCH_SUCCEEDED);
		assertThat(overCap.outcome())
				.isEqualTo(SearchAcquisitionOutcome.SEARCH_RESPONSE_TOO_LARGE);
		assertThat(overCap.sources()).isEmpty();
		assertThat(parses).hasValue(1);

		PipelinePlan plan = new Planner().plan(target(), overCap);
		assertThat(plan.state().terminal()).isEqualTo(CaseTerminal.SEARCH_RESPONSE_TOO_LARGE);
		assertThat(plan.state().targetSelection()).isEqualTo(TargetSelectionOutcome.NOT_RUN);
		assertThat(plan.downstreamCalls()).isEqualTo(ProviderCallPlan.none());
	}

	@Test
	void searchTransportFailureStaysDistinctFromNoExactUrl() {
		SearchAcquisition failed = SearchAcquisition.failed(SearchFailureReason.TIMEOUT);
		PipelinePlan failedPlan = new Planner().plan(target(), failed);
		SearchAcquisition emptySuccess = new SearchAcquisition(
				SearchAcquisitionOutcome.SEARCH_SUCCEEDED, List.of(), null, 17);
		PipelinePlan emptyPlan = new Planner().plan(target(), emptySuccess);

		assertThat(failedPlan.state().terminal()).isEqualTo(CaseTerminal.SEARCH_FAILED);
		assertThat(failedPlan.state().targetSelection())
				.isEqualTo(TargetSelectionOutcome.NOT_RUN);
		assertThat(emptyPlan.state().terminal()).isEqualTo(CaseTerminal.SAFE_STOP);
		assertThat(emptyPlan.state().targetSelection())
				.isEqualTo(TargetSelectionOutcome.NO_NAME_MATCH);
		assertThat(failedPlan.downstreamCalls()).isEqualTo(ProviderCallPlan.none());
		assertThat(emptyPlan.downstreamCalls()).isEqualTo(ProviderCallPlan.none());
	}

	@Test
	void baseNameIsRequiredWhileAddressAndOtherBranchDoNotBlockCandidates() {
		List<SearchSource> sources = List.of(
				source("exact", 0,
						"Example Cafe Central at 1 Example-ro. Menu costs 5,000원.",
						"https://official.test/central", PageKind.DETAIL,
						SourceTier.OFFICIAL_STORE, ExplicitIdentity.none()),
				source("name-only", 1, "Example Cafe Central menu",
						"https://blog.test/name", PageKind.DETAIL,
						SourceTier.EDITORIAL, ExplicitIdentity.none()),
				source("address-only", 2, "Cafe at 1 Example-ro has parking",
						"https://blog.test/address", PageKind.DETAIL,
						SourceTier.EDITORIAL, ExplicitIdentity.none()),
				source("other-branch", 3,
						"Example Cafe West at 9 West-ro. Menu costs 4,000원.",
						"https://official.test/west", PageKind.DETAIL,
						SourceTier.OFFICIAL_STORE,
						new ExplicitIdentity("Example Cafe West", "West", "9 West-ro")),
				source("list", 4,
						"Example Cafe Central at 1 Example-ro. Menu list.",
						"https://directory.test/list", PageKind.LIST,
						SourceTier.OTHER, ExplicitIdentity.none()));

		TargetSelection result = new ExactTargetSelector().identify(target(), sources);

		assertThat(result.outcome()).isEqualTo(TargetSelectionOutcome.NAME_MATCHED);
		assertThat(result.exactCandidates())
				.extracting(value -> value.document().sourceId())
				.containsExactly("exact", "name-only", "other-branch");
		assertThat(result.excluded()).extracting(ExcludedSource::reason)
				.containsExactlyInAnyOrder(ExclusionReason.NAME_MISMATCH,
						ExclusionReason.LIST_PAGE);
		assertThat(branchRelation(target(), sources.get(3)))
				.isEqualTo(BranchRelation.OTHER_BRANCH_REFERENCE);
	}

	@Test
	void explicitlyDifferentStoreIsWrongTargetWhileMissingNameIsNoExactUrl() {
		SearchSource other = source("other", 0,
				"Other Cafe West at 9 West-ro. Parking available.",
				"https://official.test/west", PageKind.DETAIL,
				SourceTier.OFFICIAL_STORE,
				new ExplicitIdentity("Other Cafe West", "West", "9 West-ro"));
		SearchSource nameOnly = source("partial", 0,
				"Unrelated place menu", "https://editorial.test/central",
				PageKind.DETAIL, SourceTier.EDITORIAL, ExplicitIdentity.none());

		assertThat(new ExactTargetSelector().identify(target(), List.of(other)).outcome())
				.isEqualTo(TargetSelectionOutcome.WRONG_TARGET);
		assertThat(new ExactTargetSelector().identify(target(), List.of(nameOnly)).outcome())
				.isEqualTo(TargetSelectionOutcome.NO_NAME_MATCH);

		PipelinePlan wrong = new Planner().plan(target(), success(List.of(other)));
		assertThat(wrong.state().terminal()).isEqualTo(CaseTerminal.SAFE_STOP);
		assertThat(wrong.downstreamCalls()).isEqualTo(ProviderCallPlan.none());
	}

	@Test
	void differentAddressDoesNotExcludeAMatchingStoreAndBranch() {
		SearchSource neighboringAddress = source("neighbor", 0,
				"Example Cafe Central at 11 Example-ro. Menu costs 5,000원.",
				"https://editorial.test/neighbor", PageKind.DETAIL,
				SourceTier.EDITORIAL, ExplicitIdentity.none());

		TargetSelection result = new ExactTargetSelector().identify(target(),
				List.of(neighboringAddress));

		assertThat(result.outcome()).isEqualTo(TargetSelectionOutcome.NAME_MATCHED);
		assertThat(result.exactCandidates()).containsExactly(neighboringAddress);
		assertThat(result.excluded()).isEmpty();
	}

	@Test
	void explicitOtherIdentityCannotBeOverriddenByTargetWordsElsewhereInThePage() {
		SearchSource mixedPage = source("mixed", 0,
				"Example Cafe Central at 1 Example-ro. Also Other Cafe West at 9 West-ro.",
				"https://editorial.test/mixed", PageKind.DETAIL,
				SourceTier.EDITORIAL,
				new ExplicitIdentity("Other Cafe West", "West", "9 West-ro"));

		TargetSelection result = new ExactTargetSelector().identify(target(),
				List.of(mixedPage));

		assertThat(result.outcome()).isEqualTo(TargetSelectionOutcome.WRONG_TARGET);
		assertThat(result.exactCandidates()).isEmpty();
		assertThat(result.excluded()).containsExactly(new ExcludedSource("mixed",
				ExclusionReason.EXPLICIT_OTHER_TARGET));
	}

	@Test
	void partialExplicitIdentityAllowsAnotherBranchOnlyAsReference() {
		SearchSource mixedPage = source("mixed", 0,
				"Example Cafe Central at 1 Example-ro. Provider branch: West. Menu 5,000원.",
				"https://editorial.test/mixed", PageKind.DETAIL,
				SourceTier.EDITORIAL, new ExplicitIdentity(null, "West", null));

		TargetSelection result = new ExactTargetSelector().identify(target(),
				List.of(mixedPage));

		assertThat(result.outcome()).isEqualTo(TargetSelectionOutcome.NAME_MATCHED);
		assertThat(result.exactCandidates()).containsExactly(mixedPage);
		assertThat(branchRelation(target(), mixedPage))
				.isEqualTo(BranchRelation.OTHER_BRANCH_REFERENCE);
	}

	@Test
	void omittedOptionalBranchIsNotEvidenceOfADifferentTarget() {
		SearchSource samePlace = source("same-place", 0,
				"Example Cafe Central at 1 Example-ro. Menu costs 5,000원.",
				"https://official.test/central", PageKind.DETAIL,
				SourceTier.OFFICIAL_STORE,
				new ExplicitIdentity("Example Cafe Central", null, "1 Example-ro"));

		TargetSelection result = new ExactTargetSelector().identify(target(),
				List.of(samePlace));

		assertThat(result.outcome()).isEqualTo(TargetSelectionOutcome.NAME_MATCHED);
		assertThat(result.exactCandidates()).containsExactly(samePlace);
		assertThat(result.excluded()).isEmpty();
	}

	@Test
	void priceSignalsAcceptCurrencyPrefixesAndSuffixes() {
		assertThat(List.of("₩5,000", "$12.50", "USD 12.50", "5,000원", "12.50 USD"))
				.allMatch(Search10EvaluationContract::hasPricePattern);
		assertThat(hasPricePattern("5000")).isFalse();
	}

	@Test
	void genericFieldWordsDoNotTurnBoilerplateIntoUsableContent() {
		assertThat(isBoilerplateOnly("LOGIN terms privacy cookie menu")).isTrue();
		assertThat(isBoilerplateOnly("LOGIN terms privacy cookie parking review")).isTrue();
		assertThat(isBoilerplateOnly("LOGIN notice. Menu A costs ₩5,000.")).isFalse();
		assertThat(isBoilerplateOnly("LOGIN notice. Business hours 09:00.")).isFalse();
	}

	@Test
	void hoursSignalsRequireACompleteValidTimeInsteadOfMatchingAPrefixOrSuffix() {
		assertThat(List.of("9:00", "09:00", "23:59", "9시", "9시 30"))
				.allMatch(Search10EvaluationContract::hasHoursPattern);
		assertThat(List.of("09:", "09:99", "24:00", "29:00", "109:00"))
				.noneMatch(Search10EvaluationContract::hasHoursPattern);
		assertThat(isBoilerplateOnly("LOGIN terms privacy cookie 09:99")).isTrue();
	}

	@Test
	void canonicalUrlsPreserveSchemeAndOnlyRemoveTheSchemeDefaultPort() {
		assertThat(canonicalUrl(URI.create("https://source.test:443/page")))
				.isEqualTo("https://source.test/page");
		assertThat(canonicalUrl(URI.create("http://source.test:80/page")))
				.isEqualTo("http://source.test/page");
		assertThat(canonicalUrl(URI.create("https://source.test:80/page")))
				.isEqualTo("https://source.test:80/page");
		assertThat(canonicalUrl(URI.create("http://source.test:443/page")))
				.isEqualTo("http://source.test:443/page");
		assertThat(canonicalUrl(URI.create("http://source.test/page")))
				.isNotEqualTo(canonicalUrl(URI.create("https://source.test/page")));
	}

	@Test
	void select3RanksOnlyExactCandidatesDeduplicatesAndDoesNotPad() {
		List<SearchSource> sources = new ArrayList<>();
		sources.add(source("official-identity", 4,
				"Example Cafe Central at 1 Example-ro.",
				"https://official.test/central?utm_source=one", PageKind.DETAIL,
				SourceTier.OFFICIAL_STORE, ExplicitIdentity.none()));
		sources.add(source("brand", 3,
				"Example Cafe Central at 1 Example-ro. Menu A 5,000원. 영업시간 09:00.",
				"https://brand.test/central", PageKind.DETAIL,
				SourceTier.BRAND, ExplicitIdentity.none()));
		sources.add(source("duplicate-url", 0,
				"Example Cafe Central at 1 Example-ro. Menu B 6,000원.",
				"https://official.test/central?utm_source=two", PageKind.DETAIL,
				SourceTier.OFFICIAL_STORE, ExplicitIdentity.none()));
		sources.add(source("editorial", 1,
				"Example Cafe Central at 1 Example-ro. 후기와 주차 정보.",
				"https://editorial.test/review", PageKind.DETAIL,
				SourceTier.EDITORIAL, ExplicitIdentity.none()));
		sources.add(source("fourth", 2,
				"Example Cafe Central at 1 Example-ro. Menu C 7,000원.",
				"https://orders.test/central", PageKind.DETAIL,
				SourceTier.ORDERING, ExplicitIdentity.none()));

		TargetSelection exact = new ExactTargetSelector().identify(target(), sources);
		SourceSelection selected = new SourceSelector().select(target(), exact);

		assertThat(selected.outcome()).isEqualTo(SourceSelectionOutcome.SELECTED);
		assertThat(selected.selected()).hasSize(3);
		assertThat(selected.selected()).extracting(value -> value.document().sourceId())
				.containsExactly("duplicate-url", "brand", "editorial");
		assertThat(selected.excluded()).extracting(ExcludedSource::reason)
				.contains(ExclusionReason.DUPLICATE_URL, ExclusionReason.CAP_REACHED);
	}

	@Test
	void exactButUnselectableSourcesProduceNoSelectedSourceSafeStop() {
		SearchSource identityOnlyOther = source("identity-only", 0,
				"Example Cafe Central at 1 Example-ro.", "https://other.test/central",
				PageKind.UNKNOWN, SourceTier.OTHER, ExplicitIdentity.none());

		PipelinePlan plan = new Planner().plan(target(), success(List.of(identityOnlyOther)));

		assertThat(plan.targetSelection().outcome())
				.isEqualTo(TargetSelectionOutcome.NAME_MATCHED);
		assertThat(plan.sourceSelection().outcome())
				.isEqualTo(SourceSelectionOutcome.NO_SELECTED_SOURCE);
		assertThat(plan.state().terminal()).isEqualTo(CaseTerminal.SAFE_STOP);
		assertThat(plan.downstreamCalls()).isEqualTo(ProviderCallPlan.none());
	}

	@Test
	void ownerStatesAndCoverageRemainIndependentThroughAggregation() {
		SearchSource selected = source("selected", 0,
				"Example Cafe Central at 1 Example-ro. Menu A 5,000원.",
				"https://brand.test/central", PageKind.DETAIL,
				SourceTier.BRAND, ExplicitIdentity.none());
		PipelinePlan plan = new Planner().plan(target(), success(List.of(selected)));

		CaseState acquired = plan.state().withSourceAcquisitions(List.of(
				new SourceState("selected", SourceAcquisitionOutcome.SEARCH_ONLY_USABLE,
						SourceCoverage.PARTIAL, "extract_timeout")));
		CaseState incomplete = acquired.withCandidate(CandidateExtractionOutcome.INCOMPLETE);

		assertThat(incomplete.search()).isEqualTo(SearchAcquisitionOutcome.SEARCH_SUCCEEDED);
		assertThat(incomplete.targetSelection()).isEqualTo(TargetSelectionOutcome.NAME_MATCHED);
		assertThat(incomplete.sourceSelection()).isEqualTo(SourceSelectionOutcome.SELECTED);
		assertThat(incomplete.sourceAcquisitions().get("selected").coverage())
				.isEqualTo(SourceCoverage.PARTIAL);
		assertThat(incomplete.sourceAcquisitions().get("selected").outcome())
				.isEqualTo(SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
		assertThat(incomplete.candidateExtraction())
				.isEqualTo(CandidateExtractionOutcome.INCOMPLETE);
		assertThat(incomplete.terminal()).isEqualTo(CaseTerminal.INCOMPLETE);
	}

	@Test
	void tenResultCapIsEnforcedAtTheSearchContractBoundary() {
		List<SearchSource> ten = new ArrayList<>();
		for (int index = 0; index < SEARCH_RESULT_CAP; index++) {
			ten.add(source("s-" + index, index,
					"Example Cafe Central at 1 Example-ro. Menu " + index + " 5,000원.",
					"https://source" + index + ".test/page", PageKind.DETAIL,
					SourceTier.EDITORIAL, ExplicitIdentity.none()));
		}
		SearchAcquisition result = success(ten);

		assertThat(searchRequest(target()))
				.containsEntry("max_results", 10)
				.containsEntry("search_depth", "basic")
				.containsEntry("include_raw_content", "markdown")
				.containsEntry("include_usage", true)
				.containsEntry("include_published_date", true)
				.containsEntry("include_answer", false);
		assertThat(result.sources()).hasSize(10);
		assertThat(new Planner().plan(target(), result).sourceSelection().selected()).hasSize(3);
	}

	@Test
	void targetWithoutBranchAcceptsAllSameStoreBranchesButNotAnotherStore() {
		TargetProfile branchless = new TargetProfile(new EvaluationContract.Target(
				"Example Cafe", "1 Example-ro", null, "Cafe",
				Instant.parse("2026-09-24T00:00:00Z")), null);
		SearchSource central = source("central", 0, "Example Cafe Central 메뉴 5,000원",
				"https://example.test/central", PageKind.DETAIL, SourceTier.BRAND,
				new ExplicitIdentity("Example Cafe Central", "Central", null));
		SearchSource west = source("west", 1, "Example Cafe West 주차 가능",
				"https://example.test/west", PageKind.DETAIL, SourceTier.BRAND,
				new ExplicitIdentity("Example Cafe West", "West", null));
		SearchSource unrelated = source("unrelated", 2, "Other Cafe 메뉴",
				"https://example.test/other", PageKind.DETAIL, SourceTier.BRAND,
				new ExplicitIdentity("Other Cafe", null, null));

		PipelinePlan plan = new Planner().plan(branchless,
				success(List.of(central, west, unrelated)));

		assertThat(plan.targetSelection().exactCandidates()).containsExactly(central, west);
		assertThat(plan.sourceSelection().selected()).containsExactly(central, west);
		assertThat(branchRelation(branchless, central))
				.isEqualTo(BranchRelation.TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN);
		assertThat(branchRelation(branchless, west))
				.isEqualTo(BranchRelation.TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN);
		assertThat(branchRelation(branchless, central).targetFactEligible()).isTrue();
		SearchSource unmarked = source("unmarked", 3, "Example Cafe 메뉴",
				"https://example.test/unmarked", PageKind.DETAIL, SourceTier.BRAND,
				new ExplicitIdentity("Example Cafe", null, null));
		assertThat(branchRelation(branchless, unmarked))
				.isEqualTo(BranchRelation.TARGET_BRANCH_UNSPECIFIED);
		assertThat(plan.targetSelection().excluded()).containsExactly(
				new ExcludedSource("unrelated", ExclusionReason.EXPLICIT_OTHER_TARGET));
	}

	@Test
	void branchUnmarkedAndOtherBranchAreReferenceOnlyWhenTargetHasBranch() {
		SearchSource same = source("same", 0,
				"Example Cafe Central Menu A 5,000원",
				"https://example.test/central", PageKind.DETAIL, SourceTier.BRAND,
				new ExplicitIdentity("Example Cafe Central", "Central", null));
		SearchSource unmarked = source("unmarked", 1,
				"Example Cafe 주차 가능 영업시간 09:00",
				"https://example.test/unmarked", PageKind.DETAIL, SourceTier.BRAND,
				new ExplicitIdentity("Example Cafe", null, null));
		SearchSource other = source("other", 2,
				"Example Cafe West 특징 후기",
				"https://example.test/west", PageKind.DETAIL, SourceTier.BRAND,
				new ExplicitIdentity("Example Cafe West", "West", null));

		PipelinePlan plan = new Planner().plan(target(), success(List.of(other, unmarked, same)));

		assertThat(plan.sourceSelection().selected()).containsExactly(same, unmarked, other);
		assertThat(branchRelation(target(), same)).isEqualTo(BranchRelation.SAME_BRANCH);
		assertThat(branchRelation(target(), unmarked))
				.isEqualTo(BranchRelation.BRANCH_UNSPECIFIED_REFERENCE);
		assertThat(branchRelation(target(), other))
				.isEqualTo(BranchRelation.OTHER_BRANCH_REFERENCE);
	}

	@Test
	void select3StopsAtOneOrTwoWhenRequestedSignalsAreAlreadyCovered() {
		SearchSource all = source("all", 0,
				"Example Cafe Central Menu A 5,000원 주차 영업시간 09:00 특징 후기",
				"https://example.test/all", PageKind.DETAIL, SourceTier.BRAND,
				ExplicitIdentity.none());
		SearchSource extra = source("extra", 2, "Example Cafe West Menu B 6,000원",
				"https://example.test/extra", PageKind.DETAIL, SourceTier.BRAND,
				new ExplicitIdentity("Example Cafe West", "West", null));
		PipelinePlan oneSource = new Planner().plan(target(), success(List.of(all, extra)));
		assertThat(oneSource.sourceSelection().selected()).containsExactly(all);
		assertThat(oneSource.sourceSelection().excluded()).containsExactly(
				new ExcludedSource("extra", ExclusionReason.ADDITIONAL_SOURCE_NOT_NEEDED));

		SearchSource menu = source("menu", 0,
				"Example Cafe Central Menu A 5,000원",
				"https://example.test/menu", PageKind.DETAIL, SourceTier.BRAND,
				ExplicitIdentity.none());
		SearchSource rest = source("rest", 1,
				"Example Cafe Central 주차 영업시간 09:00 특징 후기",
				"https://example.test/rest", PageKind.DETAIL, SourceTier.BRAND,
				ExplicitIdentity.none());
		PipelinePlan twoSources = new Planner().plan(target(), success(List.of(menu, rest, extra)));
		assertThat(twoSources.sourceSelection().selected()).containsExactlyInAnyOrder(menu, rest);
		assertThat(twoSources.sourceSelection().excluded()).containsExactly(
				new ExcludedSource("extra", ExclusionReason.ADDITIONAL_SOURCE_NOT_NEEDED));
	}

	@Test
	void select3LeavesRoomForAComplementaryReferenceInsteadOfPaddingSameBranch() {
		SearchSource first = source("first", 0,
				"Example Cafe Central Menu A 5,000원",
				"https://brand.test/first", PageKind.DETAIL, SourceTier.BRAND,
				ExplicitIdentity.none());
		SearchSource repeated1 = source("repeated-1", 1,
				"Example Cafe Central Menu B 6,000원",
				"https://brand.test/repeated-1", PageKind.DETAIL, SourceTier.BRAND,
				ExplicitIdentity.none());
		SearchSource repeated2 = source("repeated-2", 2,
				"Example Cafe Central Menu C 7,000원",
				"https://brand.test/repeated-2", PageKind.DETAIL, SourceTier.BRAND,
				ExplicitIdentity.none());
		SearchSource reference = source("reference", 3,
				"Example Cafe West 주차 가능 영업시간 09:00 특징 후기",
				"https://brand.test/west", PageKind.DETAIL, SourceTier.BRAND,
				new ExplicitIdentity("Example Cafe West", "West", null));

		PipelinePlan plan = new Planner().plan(target(), success(List.of(
				first, repeated1, repeated2, reference)));

		assertThat(plan.sourceSelection().selected()).containsExactly(first, reference);
		assertThat(plan.sourceSelection().excluded()).containsExactlyInAnyOrder(
				new ExcludedSource("repeated-1", ExclusionReason.ADDITIONAL_SOURCE_NOT_NEEDED),
				new ExcludedSource("repeated-2", ExclusionReason.ADDITIONAL_SOURCE_NOT_NEEDED));
		assertThat(plan.downstreamCalls().extractUrlCalls()).isEqualTo(2);
	}

	@Test
	void individualStorePageWithoutFieldKeywordsCanReachExtract() {
		SearchSource detail = source("detail", 0, "Example Cafe Central",
				"https://example.test/detail", PageKind.DETAIL, SourceTier.OTHER,
				ExplicitIdentity.none());

		PipelinePlan plan = new Planner().plan(target(), success(List.of(detail)));

		assertThat(plan.sourceSelection().selected()).containsExactly(detail);
		assertThat(plan.downstreamCalls().extractUrlCalls()).isEqualTo(1);
	}

	@Test
	void koreanStoreAndBranchCanBeWrittenWithoutSpaces() {
		TargetProfile korean = new TargetProfile(new EvaluationContract.Target(
				"스타벅스강남점", "1 Example-ro", null, "Cafe",
				Instant.parse("2026-09-24T00:00:00Z")), "강남점");
		SearchSource same = source("same", 0, "스타벅스강남점 메뉴 가격 5,000원",
				"https://example.test/kr", PageKind.DETAIL, SourceTier.BRAND,
				new ExplicitIdentity("스타벅스강남점", "강남점", null));

		PipelinePlan plan = new Planner().plan(korean, success(List.of(same)));

		assertThat(korean.baseName()).isEqualTo("스타벅스");
		assertThat(plan.sourceSelection().selected()).containsExactly(same);
		assertThat(branchRelation(korean, same)).isEqualTo(BranchRelation.SAME_BRANCH);
	}

	@Test
	void internalHangulWhitespaceKeepsTheSameStoreEligibleForExtractWithoutBroadeningOtherNames() {
		TargetProfile korean = new TargetProfile(new EvaluationContract.Target(
				"성수일미락", "서울 성동구", null, "식당",
				Instant.parse("2026-09-24T00:00:00Z")), null);
		SearchSource spaced = new SearchSource(new EvaluationContract.SourceDocument(
				"spaced", URI.create("https://ilmilak.example/store"), "성수 일미락",
				"성수 일미락 메뉴 6,000원", "2026-09-20", 0), PageKind.DETAIL,
				SourceTier.BRAND, SourceCoverage.FULL, ExplicitIdentity.none());
		SearchSource different = new SearchSource(new EvaluationContract.SourceDocument(
				"different", URI.create("https://other.example/store"), "성수 일미락카페",
				"성수 일미락카페 메뉴", "2026-09-20", 1), PageKind.DETAIL,
				SourceTier.BRAND, SourceCoverage.FULL, ExplicitIdentity.none());
		SearchSource list = new SearchSource(new EvaluationContract.SourceDocument(
				"list", URI.create("https://guide.example/list"), "성수 일미락 맛집 목록",
				"성수 일미락 메뉴", "2026-09-20", 2), PageKind.LIST,
				SourceTier.OTHER, SourceCoverage.FULL, ExplicitIdentity.none());

		PipelinePlan plan = new Planner().plan(korean, success(List.of(spaced, different, list)));

		assertThat(containsBaseName("성수 일미락", korean.baseName())).isTrue();
		assertThat(containsBaseName("성수 일미락카페", korean.baseName())).isFalse();
		assertThat(plan.sourceSelection().selected()).containsExactly(spaced);
		assertThat(plan.downstreamCalls().extractUrlCalls()).isEqualTo(1);
		assertThat(plan.targetSelection().excluded()).extracting(ExcludedSource::reason)
				.containsExactlyInAnyOrder(ExclusionReason.NAME_MISMATCH,
						ExclusionReason.LIST_PAGE);
		TargetProfile namedBranch = new TargetProfile(new EvaluationContract.Target(
				"성수일미락 성수점", "서울 성동구", null, "식당",
				Instant.parse("2026-09-24T00:00:00Z")), "성수점");
		SearchSource otherBranch = new SearchSource(new EvaluationContract.SourceDocument(
				"other-branch", URI.create("https://ilmilak.example/gangnam"),
				"성수 일미락 강남점", "성수 일미락 강남점 메뉴 6,000원",
				"2026-09-20", 3), PageKind.DETAIL, SourceTier.BRAND,
				SourceCoverage.FULL,
				new ExplicitIdentity("성수 일미락 강남점", "강남점", null));
		assertThat(inferredBranchSuffix("성수 일미락 강남점", namedBranch.baseName()))
				.isEqualTo("강남점");
		assertThat(branchRelation(namedBranch, otherBranch))
				.isEqualTo(BranchRelation.OTHER_BRANCH_REFERENCE);
	}

	private static TargetProfile target() {
		return new TargetProfile(new EvaluationContract.Target("Example Cafe Central",
				"1 Example-ro", null, "Cafe", Instant.parse("2026-09-24T00:00:00Z")),
				"Central");
	}

	private static SearchAcquisition success(List<SearchSource> sources) {
		return new SearchAcquisition(SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
				sources, null, 512);
	}

	private static SearchSource source(String id, int order, String text, String url,
			PageKind pageKind, SourceTier tier, ExplicitIdentity identity) {
		return new SearchSource(new EvaluationContract.SourceDocument(id, URI.create(url),
				"Synthetic source " + id, text, "2026-09-20", order), pageKind, tier,
				SourceCoverage.PARTIAL, identity);
	}

	private static final class SizedInputStream extends InputStream {
		private int remaining;

		private SizedInputStream(int size) { this.remaining = size; }

		@Override
		public int read() {
			if (this.remaining == 0) {
				return -1;
			}
			this.remaining--;
			return 0;
		}

		@Override
		public int read(byte[] value, int offset, int length) {
			if (this.remaining == 0) {
				return -1;
			}
			int count = Math.min(length, this.remaining);
			java.util.Arrays.fill(value, offset, offset + count, (byte) 0);
			this.remaining -= count;
			return count;
		}
	}
}
