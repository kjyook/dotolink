package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class Search10ExtractContractTest {

	@ParameterizedTest
	@EnumSource(value = FailureKind.class,
			names = {"LOGIN_REQUIRED", "PRIVATE_CONTENT", "POLICY_BLOCKED", "CHALLENGE_REQUIRED"})
	void basicAccessBlockExcludesEvenFactualSearchContentAndNeverRetries(FailureKind failure) {
		SearchSource source = factSource("blocked", 0, "https://blocked.test/cafe",
				"Blocked menu costs 5,000원.");
		assertThat(source.searchCanSeedFacts()).isTrue();
		AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(), transport(new BasicBatch(
						List.of(), List.of(new ProviderFailure(source.document().url(), failure, null))), null));

		assertThat(batch.advancedCalls()).isZero();
		assertThat(batch.sources().getFirst().outcome()).isEqualTo(SourceAcquisitionOutcome.FETCH_FAILED);
		assertThat(batch.sources().getFirst().coverage()).isEqualTo(SourceCoverage.BLOCKED);
		assertThat(batch.sources().getFirst().evidence()).isNull();
		assertThat(batch.usableEvidence()).isEmpty();
	}

	@ParameterizedTest
	@EnumSource(value = FailureKind.class,
			names = {"LOGIN_REQUIRED", "PRIVATE_CONTENT", "POLICY_BLOCKED", "CHALLENGE_REQUIRED"})
	void accessBlockOnAdvancedRetryAlsoDiscardsFactualSearchFallback(FailureKind failure) {
		SearchSource source = factSource("blocked", 0, "https://blocked.test/cafe",
				"Blocked menu costs 5,000원.");
		AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(), transport(new BasicBatch(
						List.of(), List.of(new ProviderFailure(source.document().url(), FailureKind.TIMEOUT, null))),
						AdvancedReply.failed(new ProviderFailure(source.document().url(), failure, null))));

		assertThat(batch.advancedCalls()).isEqualTo(1);
		assertThat(batch.sources().getFirst().coverage()).isEqualTo(SourceCoverage.BLOCKED);
		assertThat(batch.sources().getFirst().attempts()).hasSize(2);
		assertThat(batch.usableEvidence()).isEmpty();
	}

	@ParameterizedTest
	@EnumSource(value = FailureKind.class,
			names = {"LOGIN_REQUIRED", "PRIVATE_CONTENT", "POLICY_BLOCKED", "CHALLENGE_REQUIRED"})
	void contradictoryProviderListsCannotHideAnExplicitAccessBlock(FailureKind failure) {
		SearchSource source = factSource("blocked", 0, "https://blocked.test/cafe",
				"Blocked menu costs 5,000원.");
		AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(), transport(new BasicBatch(
						List.of(result(source, "Blocked menu costs 6,000원.", SourceCoverage.FULL)),
						List.of(new ProviderFailure(source.document().url(), failure, null))), null));

		assertThat(batch.advancedCalls()).isZero();
		assertThat(batch.sources().getFirst().coverage()).isEqualTo(SourceCoverage.BLOCKED);
		assertThat(batch.usableEvidence()).isEmpty();
	}

	@Test
	void blockedSourceDoesNotRemoveOtherExtractOrTransientSearchFallbackEvidence() {
		SearchSource normal = factSource("normal", 0, "https://normal.test/cafe", "Normal menu costs 5,000원.");
		SearchSource blocked = factSource("blocked", 1, "https://blocked.test/cafe", "Blocked menu costs 6,000원.");
		SearchSource fallback = factSource("fallback", 2, "https://fallback.test/cafe", "Fallback menu costs 7,000원.");
		AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(normal, blocked, fallback),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(), transport(new BasicBatch(
						List.of(result(normal, "Normal menu costs 5,000원.", SourceCoverage.FULL)),
						List.of(new ProviderFailure(blocked.document().url(), FailureKind.POLICY_BLOCKED, null),
								new ProviderFailure(fallback.document().url(), FailureKind.TIMEOUT, null))),
						AdvancedReply.failed(new ProviderFailure(fallback.document().url(), FailureKind.SERVER_ERROR, null))));

		assertThat(batch.advancedCalls()).isEqualTo(1);
		assertThat(batch.sources()).extracting(SourceAcquisition::outcome).containsExactly(
				SourceAcquisitionOutcome.EXTRACT_USABLE, SourceAcquisitionOutcome.FETCH_FAILED,
				SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
		assertThat(batch.flashInput().sources()).extracting(EvaluationContract.SourceDocument::sourceId)
				.containsExactly("normal", "fallback");
		assertThat(batch.flashInput().sources()).extracting(EvaluationContract.SourceDocument::text)
				.allSatisfy(text -> assertThat(text).doesNotContain("Blocked menu"));
	}

	@Test
	void basicSuccessPreservesExtractFirstSearchFallbackAndPotentialConflict() {
		SearchSource source = factSource("s-1", 0, "https://source.test/cafe",
				"Menu A costs 5,000원.");
		ProviderResult result = result(source, "Menu A costs 6,000원.", SourceCoverage.FULL);
		ExtractTransport transport = transport(
				new BasicBatch(List.of(result), List.of()), null);

		AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(), transport);

		SourceAcquisition acquired = batch.sources().getFirst();
		assertThat(extractRequest(List.of(source.document().url()), ExtractDepth.BASIC))
				.containsEntry("extract_depth", "basic")
				.containsEntry("format", "markdown")
				.containsEntry("include_usage", true);
		assertThat(acquired.outcome()).isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
		assertThat(acquired.coverage()).isEqualTo(SourceCoverage.FULL);
		assertThat(acquired.attempts()).extracting(Attempt::depth)
				.containsExactly(ExtractDepth.BASIC);
		assertThat(acquired.evidence().layers()).extracting(EvidenceLayer::kind)
				.containsExactly(EvidenceLayerKind.EXTRACT, EvidenceLayerKind.SEARCH);
		assertThat(acquired.evidence().potentialConflict()).isFalse();
		assertThat(batch.flashInput().sources().getFirst().text())
				.contains("[EVIDENCE_LAYER EXTRACT]")
				.contains("TITLE: Extracted menu")
				.contains("Menu A costs 6,000원.")
				.contains("[EVIDENCE_LAYER SEARCH]")
				.contains("TITLE: Example Cafe Central menu")
				.contains("Menu A costs 5,000원.");
		assertThat(batch.basicCalls()).isEqualTo(1);
		assertThat(batch.advancedCalls()).isZero();
	}

	@Test
	void mismatchedReturnedSourceIsExcludedButValidatedSearchFallbackSurvives() {
		SearchSource source = factSource("s-1", 0, "https://source.test/cafe",
				"Menu A costs 5,000원.");
		ProviderResult mismatch = new ProviderResult(source.document().url(),
				URI.create("https://other.test/different"),
				URI.create("https://other.test/different"), null,
				"Different Cafe", "Different Cafe menu costs 9,000원.",
				SourceCoverage.FULL);

		AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
				transport(new BasicBatch(List.of(mismatch), List.of()), null));

		SourceAcquisition acquired = batch.sources().getFirst();
		assertThat(acquired.outcome())
				.isEqualTo(SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
		assertThat(acquired.reason()).isEqualTo("source_mismatch_search_fallback");
		assertThat(acquired.attempts()).extracting(Attempt::outcome)
				.containsExactly(AttemptOutcome.SOURCE_MISMATCH);
		assertThat(acquired.evidence().layers()).extracting(EvidenceLayer::kind)
				.containsExactly(EvidenceLayerKind.SEARCH);
		assertThat(batch.flashInput().sources().getFirst().text())
				.contains("Menu A costs 5,000원.")
				.doesNotContain("Different Cafe");
	}

	@Test
	void matchingReturnedUrlCannotHideACrossHostFinalRedirect() {
		SearchSource source = factSource("s-1", 0, "https://source.test/cafe",
				"Menu A costs 5,000원.");
		ProviderResult redirected = new ProviderResult(source.document().url(),
				source.document().url(), URI.create("https://other.test/different"), null,
				"Different Cafe", "Different Cafe menu costs 9,000원.",
				SourceCoverage.FULL);

		AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
				transport(new BasicBatch(List.of(redirected), List.of()), null));

		SourceAcquisition acquired = batch.sources().getFirst();
		assertThat(acquired.outcome())
				.isEqualTo(SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
		assertThat(acquired.reason()).isEqualTo("source_mismatch_search_fallback");
		assertThat(acquired.attempts()).extracting(Attempt::outcome)
				.containsExactly(AttemptOutcome.SOURCE_MISMATCH);
		assertThat(acquired.evidence().layers()).extracting(EvidenceLayer::kind)
				.containsExactly(EvidenceLayerKind.SEARCH);
		assertThat(batch.flashInput().sources().getFirst().text())
				.contains("Menu A costs 5,000원.")
				.doesNotContain("Different Cafe");
	}

	@Test
	void compactKoreanStoreOnSameHostRedirectRemainsUsableWithoutSearchFactFallback() {
		TargetProfile compactTarget = new TargetProfile(new EvaluationContract.Target(
				"스타벅스강남점", "1 Example-ro", null, "Cafe",
				Instant.parse("2026-09-24T00:00:00Z")), "강남점");
		SearchSource source = new SearchSource(new EvaluationContract.SourceDocument(
				"compact", URI.create("https://brand.test/store"), "스타벅스강남점",
				"스타벅스강남점", "2026-09-20", 0), PageKind.DETAIL,
				SourceTier.BRAND, SourceCoverage.UNKNOWN,
				new ExplicitIdentity("스타벅스강남점", "강남점", null));
		URI redirectedUrl = URI.create("https://brand.test/store/central");
		ProviderResult matching = new ProviderResult(source.document().url(),
				source.document().url(), redirectedUrl, null, "스타벅스강남점",
				"스타벅스강남점은 아메리카노 5,000원", SourceCoverage.FULL);
		ProviderResult otherBranch = new ProviderResult(source.document().url(),
				source.document().url(), redirectedUrl, null, "스타벅스서초점",
				"스타벅스서초점 아메리카노 6,000원", SourceCoverage.FULL);

		assertThat(source.searchCanSeedFacts()).isFalse();
		AcquisitionBatch accepted = new Coordinator().acquire(compactTarget, List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
				transport(new BasicBatch(List.of(matching), List.of()), null));
		assertThat(accepted.sources().getFirst().outcome())
				.isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
		assertThat(accepted.usableEvidence()).singleElement().satisfies(evidence ->
				assertThat(evidence.layers()).extracting(EvidenceLayer::kind)
						.containsExactly(EvidenceLayerKind.EXTRACT));

		AcquisitionBatch rejected = new Coordinator().acquire(compactTarget, List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
				transport(new BasicBatch(List.of(otherBranch), List.of()), null));
		assertThat(rejected.sources().getFirst().outcome())
				.isEqualTo(SourceAcquisitionOutcome.CONTENT_INVALID);
		assertThat(rejected.usableEvidence()).isEmpty();
	}

	@Test
	void ordinaryEnglishBodyProseDoesNotBecomeAnotherBranch() {
		SearchSource source = identityOnlyOfficial("central", 0,
				"https://brand.test/central");
		ProviderResult matching = new ProviderResult(source.document().url(),
				source.document().url(), source.document().url(), null,
				"Example Cafe Central", "Example Cafe offers parking. Menu A costs 5,000원.",
				SourceCoverage.FULL);
		AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
				transport(new BasicBatch(List.of(matching), List.of()), null));

		assertThat(batch.sources().getFirst().outcome())
				.isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
		assertThat(batch.usableEvidence()).singleElement().satisfies(evidence ->
				assertThat(evidence.layers()).extracting(EvidenceLayer::kind)
						.containsExactly(EvidenceLayerKind.EXTRACT));
	}

	@Test
	void otherBranchExtractTitleCannotBorrowTheOriginalSourceRelation() {
		SearchSource source = factSource("central", 0,
				"https://brand.test/central", "Menu A costs 5,000원.");
		for (String title : List.of("Example Cafe West", "Other Cafe Menu")) {
			for (URI effective : List.of(source.document().url(),
					URI.create("https://brand.test/west"))) {
				ProviderResult west = new ProviderResult(source.document().url(),
						source.document().url(), effective, null, title,
						"Example Cafe West Menu B costs 6,000원. Example Cafe Central is nearby.",
						SourceCoverage.FULL);
				AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(source),
						Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
						transport(new BasicBatch(List.of(west), List.of()), null));
				SourceAcquisition acquired = batch.sources().getFirst();

				assertThat(acquired.outcome())
						.isEqualTo(SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
				assertThat(acquired.reason()).isEqualTo("source_mismatch_search_fallback");
				assertThat(acquired.attempts()).extracting(Attempt::outcome)
						.containsExactly(AttemptOutcome.SOURCE_MISMATCH);
				assertThat(acquired.evidence().layers()).extracting(EvidenceLayer::kind)
						.containsExactly(EvidenceLayerKind.SEARCH);
				assertThat(batch.flashInput(target()).sources().getFirst().text())
						.contains("Menu A costs 5,000원.").doesNotContain("Menu B costs 6,000원.");
			}
		}
	}

	@Test
	void genericExtractTitleCannotHideAnotherBranchInBody() {
		SearchSource source = factSource("central", 0,
				"https://brand.test/central", "Menu A costs 5,000원.");
		for (String text : List.of(
				"Example Cafe Home\nExample Cafe West Menu B costs 6,000원.",
				"Example Cafe Home\nExample Cafe West Menu B costs 6,000원. "
						+ "Example Cafe Central is nearby.",
				"Example Cafe Central Menu A costs 5,000원. "
						+ "Example Cafe West Menu B costs 6,000원.")) {
			for (URI effective : List.of(source.document().url(),
					URI.create("https://brand.test/west"))) {
				ProviderResult west = new ProviderResult(source.document().url(),
						source.document().url(), effective, null, "Example Cafe Home",
						text, SourceCoverage.FULL);
				AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(source),
						Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
						transport(new BasicBatch(List.of(west), List.of()), null));
				SourceAcquisition acquired = batch.sources().getFirst();

				assertThat(acquired.outcome())
						.isEqualTo(SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
				assertThat(acquired.reason()).isEqualTo("source_mismatch_search_fallback");
				assertThat(acquired.attempts()).extracting(Attempt::outcome)
						.containsExactly(AttemptOutcome.SOURCE_MISMATCH);
				assertThat(batch.flashInput(target()).sources().getFirst().text())
						.contains("Menu A costs 5,000원.").doesNotContain("Menu B costs 6,000원.");
			}
		}
	}

	@Test
	void rateLimitHonorsRetryAfterAndAllowsOnlyOneAdvancedAttempt() {
		SearchSource retry = factSource("retry", 0, "https://retry.test/cafe",
				"Menu A costs 5,000원.");
		SearchSource blocked = identityOnlyOfficial("blocked", 1,
				"https://blocked.test/cafe");
		ProviderFailure rateLimit = new ProviderFailure(retry.document().url(),
				FailureKind.RATE_LIMIT, Duration.ofSeconds(5));
		ProviderFailure login = new ProviderFailure(blocked.document().url(),
				FailureKind.LOGIN_REQUIRED, null);
		AtomicInteger advancedCalls = new AtomicInteger();
		ExtractTransport transport = new ExtractTransport() {
			@Override
			public BasicBatch basic(List<URI> urls) {
				return new BasicBatch(List.of(), List.of(rateLimit, login));
			}

			@Override
			public AdvancedReply advanced(URI url) {
				advancedCalls.incrementAndGet();
				return AdvancedReply.success(result(retry,
						"Menu A costs 5,000원. 영업시간 09:00.", SourceCoverage.FULL));
			}
		};
		FakeTime time = new FakeTime();

		AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(retry, blocked),
				Instant.parse("2026-09-24T00:00:20Z"), time, transport);

		assertThat(time.waited()).containsExactly(Duration.ofSeconds(5));
		assertThat(advancedCalls).hasValue(1);
		assertThat(batch.advancedCalls()).isEqualTo(1);
		assertThat(batch.sources().get(0).outcome())
				.isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
		assertThat(batch.sources().get(0).attempts()).extracting(Attempt::depth)
				.containsExactly(ExtractDepth.BASIC, ExtractDepth.ADVANCED);
		assertThat(batch.sources().get(1).outcome())
				.isEqualTo(SourceAcquisitionOutcome.FETCH_FAILED);
		assertThat(batch.sources().get(1).coverage()).isEqualTo(SourceCoverage.BLOCKED);
		assertThat(batch.sources().get(1).attempts()).hasSize(1);
	}

	@Test
	void retryIsSkippedWhenRetryAfterDoesNotFitTheRemainingDeadline() {
		SearchSource source = factSource("s-1", 0, "https://source.test/cafe",
				"Menu A costs 5,000원.");
		AtomicInteger advancedCalls = new AtomicInteger();
		ExtractTransport transport = new ExtractTransport() {
			@Override
			public BasicBatch basic(List<URI> urls) {
				return new BasicBatch(List.of(), List.of(new ProviderFailure(
						source.document().url(), FailureKind.RATE_LIMIT,
						Duration.ofSeconds(10))));
			}

			@Override
			public AdvancedReply advanced(URI url) {
				advancedCalls.incrementAndGet();
				throw new AssertionError("Advanced must not run after the deadline gate");
			}
		};

		AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(source),
				Instant.parse("2026-09-24T00:00:05Z"), new FakeTime(), transport);

		assertThat(advancedCalls).hasValue(0);
		assertThat(batch.advancedCalls()).isZero();
		assertThat(batch.sources().getFirst().outcome())
				.isEqualTo(SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
		assertThat(batch.sources().getFirst().reason())
				.isEqualTo("basic_rate_limit_retry_deadline_search_fallback");
	}

	@Test
	void terminalAccessAndContentFailuresNeverStartAdvancedRetry() {
		SearchSource blocked = identityOnlyOfficial("blocked", 0,
				"https://blocked.test/cafe");
		SearchSource boilerplate = identityOnlyOfficial("boilerplate", 1,
				"https://boilerplate.test/cafe");
		ProviderResult invalid = new ProviderResult(boilerplate.document().url(),
				boilerplate.document().url(), boilerplate.document().url(), null,
				"Login", "LOGIN terms privacy cookie menu", SourceCoverage.PARTIAL);
		AtomicInteger advancedCalls = new AtomicInteger();
		ExtractTransport transport = new ExtractTransport() {
			@Override
			public BasicBatch basic(List<URI> urls) {
				return new BasicBatch(List.of(invalid), List.of(new ProviderFailure(
						blocked.document().url(), FailureKind.LOGIN_REQUIRED, null)));
			}

			@Override
			public AdvancedReply advanced(URI url) {
				advancedCalls.incrementAndGet();
				throw new AssertionError("terminal failures must not retry");
			}
		};

		AcquisitionBatch batch = new Coordinator().acquire(target(),
				List.of(blocked, boilerplate), Instant.parse("2026-09-24T00:01:00Z"),
				new FakeTime(), transport);

		assertThat(advancedCalls).hasValue(0);
		assertThat(batch.sources()).extracting(SourceAcquisition::outcome)
				.containsExactly(SourceAcquisitionOutcome.FETCH_FAILED,
						SourceAcquisitionOutcome.CONTENT_INVALID);
		assertThat(batch.sources()).extracting(SourceAcquisition::coverage)
				.containsExactly(SourceCoverage.BLOCKED, SourceCoverage.UNKNOWN);
	}

	@Test
	void bothResultListsForOneUrlFailClosedInsteadOfChoosingOne() {
		SearchSource source = factSource("s-1", 0, "https://source.test/cafe",
				"Menu A costs 5,000원.");
		BasicBatch contradictory = new BasicBatch(
				List.of(result(source, "Menu A costs 5,000원.", SourceCoverage.FULL)),
				List.of(new ProviderFailure(source.document().url(),
						FailureKind.SERVER_ERROR, null)));

		AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
				transport(contradictory, null));

		assertThat(batch.advancedCalls()).isZero();
		assertThat(batch.sources().getFirst().outcome())
				.isEqualTo(SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
		assertThat(batch.sources().getFirst().reason())
				.isEqualTo("provider_result_ownership_invalid_search_fallback");
	}

	@Test
	void layeredInputUsesExistingStrictFlashContractAndValidatesOnlyRawQuotes() {
		SearchSource source = factSource("s-1", 0, "https://source.test/cafe",
				"Menu A costs 5,000원.");
		AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
				transport(new BasicBatch(List.of(result(source,
						"Menu A costs 6,000원.", SourceCoverage.FULL)), List.of()), null));
		AtomicReference<EvaluationCandidateAdapter.Invocation> invocation = new AtomicReference<>();
		EvaluationContract.Candidate candidate = EvaluationCandidateAdapter.search10().run(
				EvaluationContract.Arm.B, target().target(), batch.flashInput(), request -> {
					invocation.set(request);
					return new EvaluationCandidateAdapter.ModelResponse(
							EvaluationContract.FinishReason.STOP,
							"{\"facts\":[{\"field\":\"PRICE\",\"value\":\"Menu A 6,000원\","
									+ "\"evidence\":[{\"sourceId\":\"s-1\","
									+ "\"quote\":\"Menu A costs 6,000원.\"}]}]}");
				});

		assertThat(invocation.get().inputText())
				.contains("[EVIDENCE_LAYER EXTRACT]")
				.contains("[EVIDENCE_LAYER SEARCH]");
		assertThat(invocation.get().systemInstruction())
				.contains("Read EXTRACT before SEARCH")
				.contains("Preserve conflicting alternatives")
				.contains("Never quote EVIDENCE_LAYER");
		EvaluationContract.MechanicalValidation valid = validateCandidate(candidate,
				batch.usableEvidence());
		assertThat(valid.candidate().outcome())
				.isEqualTo(EvaluationContract.CandidateOutcome.SUCCESS);

		EvaluationContract.Candidate markerCitation = new EvaluationContract.Candidate(
				EvaluationContract.Arm.B, EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(new EvaluationContract.CandidateFact("marker",
						EvaluationContract.Field.PRICE, "invalid marker citation",
						List.of(new EvaluationContract.EvidenceLocator("s-1",
								"[EVIDENCE_LAYER EXTRACT]")))), 1);
		EvaluationContract.MechanicalValidation rejected = validateCandidate(markerCitation,
				batch.usableEvidence());
		assertThat(rejected.candidate().outcome())
				.isEqualTo(EvaluationContract.CandidateOutcome.MECHANICAL_REJECTION);
		assertThat(rejected.rejections()).extracting(
				EvaluationContract.MechanicalRejection::reason)
				.containsExactly("QUOTE_NOT_IN_RAW_LAYER");
	}

	@Test
	void referenceOnlySourceCanInformFlashButCannotBecomeTargetFact() {
		SearchSource same = factSource("same", 0, "https://same.test/cafe",
				"Menu A costs 5,000원.");
		SearchSource other = new SearchSource(new EvaluationContract.SourceDocument(
				"other", URI.create("https://other.test/cafe"), "Example Cafe West menu",
				"Example Cafe West. Menu B costs 6,000원.", "2026-09-20", 1),
				PageKind.DETAIL, SourceTier.BRAND, SourceCoverage.PARTIAL,
				new ExplicitIdentity("Example Cafe West", "West", null));
		AcquisitionBatch batch = new Coordinator().acquire(target(), List.of(same, other),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
				transport(new BasicBatch(List.of(result(same, "Menu A costs 5,000원.",
						SourceCoverage.FULL), result(other, "Menu B costs 6,000원.",
						SourceCoverage.FULL)), List.of()), null));
		assertThat(batch.flashInput(target()).sources()).extracting(
				EvaluationContract.SourceDocument::text)
				.anySatisfy(text -> assertThat(text).contains("SOURCE_RELATION SAME_BRANCH"))
				.anySatisfy(text -> assertThat(text).contains(
						"SOURCE_RELATION OTHER_BRANCH_REFERENCE"));
		TargetProfile branchless = new TargetProfile(new EvaluationContract.Target(
				"Example Cafe", "1 Example-ro", null, "Cafe",
				Instant.parse("2026-09-24T00:00:00Z")), null);
		assertThat(batch.flashInput(branchless).sources()).extracting(
				EvaluationContract.SourceDocument::text)
				.anySatisfy(text -> assertThat(text).contains(
						"SOURCE_RELATION TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN"));

		EvaluationContract.Candidate candidate = new EvaluationContract.Candidate(
				EvaluationContract.Arm.C, EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(new EvaluationContract.CandidateFact("same-fact",
						EvaluationContract.Field.PRICE, "5,000원", List.of(
								new EvaluationContract.EvidenceLocator("same",
										"Menu A costs 5,000원."))),
						new EvaluationContract.CandidateFact("reference-fact",
								EvaluationContract.Field.PRICE, "6,000원", List.of(
										new EvaluationContract.EvidenceLocator("other",
												"Menu B costs 6,000원.")))), 1);
		EvaluationContract.MechanicalValidation checked = validateCandidate(candidate,
				batch.usableEvidence(), Set.of("same"));

		assertThat(checked.candidate().facts()).extracting(
				EvaluationContract.CandidateFact::factId).containsExactly("same-fact");
		assertThat(checked.rejections()).extracting(
				EvaluationContract.MechanicalRejection::reason)
				.containsExactly("REFERENCE_ONLY_SOURCE");
	}

	@Test
	void oneFactCannotMergeEvidenceFromTwoKnownBranchesOfBranchlessTarget() {
		LayeredEvidence central = new LayeredEvidence("central",
				URI.create("https://example.test/central"), List.of(new EvidenceLayer(
						EvidenceLayerKind.SEARCH, "Example Cafe Central",
						"영업시간 09:00-18:00", "2026-09-20", SourceCoverage.FULL)), false);
		LayeredEvidence west = new LayeredEvidence("west",
				URI.create("https://example.test/west"), List.of(new EvidenceLayer(
						EvidenceLayerKind.SEARCH, "Example Cafe West",
						"영업시간 10:00-20:00", "2026-09-20", SourceCoverage.FULL)), false);
		EvaluationContract.Candidate candidate = new EvaluationContract.Candidate(
				EvaluationContract.Arm.C, EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(new EvaluationContract.CandidateFact("mixed-hours",
						EvaluationContract.Field.BUSINESS_HOURS, "09:00-20:00", List.of(
								new EvaluationContract.EvidenceLocator("central", "09:00-18:00"),
								new EvaluationContract.EvidenceLocator("west", "10:00-20:00")))), 1);

		EvaluationContract.MechanicalValidation checked = validateCandidate(candidate,
				List.of(central, west), Set.of("central", "west"),
				Map.of("central", "Central", "west", "West"));

		assertThat(checked.candidate().facts()).isEmpty();
		assertThat(checked.rejections()).extracting(
				EvaluationContract.MechanicalRejection::reason)
				.containsExactly("CROSS_BRANCH_EVIDENCE");
	}

	@Test
	void extractDiscoveredBranchesStayDistinctThroughFlashAndCandidateValidation() {
		TargetProfile branchless = new TargetProfile(new EvaluationContract.Target(
				"Example Cafe", "1 Example-ro", null, "Cafe",
				Instant.parse("2026-09-24T00:00:00Z")), null);
		SearchSource central = new SearchSource(new EvaluationContract.SourceDocument(
				"central", URI.create("https://example.test/central"), "Example Cafe Home",
				"Example Cafe menu", "2026-09-20", 0), PageKind.DETAIL,
				SourceTier.BRAND, SourceCoverage.UNKNOWN, ExplicitIdentity.none());
		SearchSource west = new SearchSource(new EvaluationContract.SourceDocument(
				"west", URI.create("https://example.test/west"), "Example Cafe Official",
				"Example Cafe menu", "2026-09-20", 1), PageKind.DETAIL,
				SourceTier.BRAND, SourceCoverage.UNKNOWN, ExplicitIdentity.none());
		ProviderResult centralResult = new ProviderResult(central.document().url(),
				central.document().url(), central.document().url(), null,
				"Example Cafe Central", "Example Cafe Central hours 09:00-18:00.",
				SourceCoverage.FULL);
		ProviderResult westResult = new ProviderResult(west.document().url(),
				west.document().url(), west.document().url(), null,
				"Example Cafe West", "Example Cafe West hours 10:00-20:00.",
				SourceCoverage.FULL);
		AcquisitionBatch batch = new Coordinator().acquire(branchless,
				List.of(central, west), Instant.parse("2026-09-24T00:01:00Z"),
				new FakeTime(), transport(new BasicBatch(
					List.of(centralResult, westResult), List.of()), null));

		assertThat(batch.sources()).extracting(SourceAcquisition::outcome)
				.containsExactly(SourceAcquisitionOutcome.EXTRACT_USABLE,
						SourceAcquisitionOutcome.EXTRACT_USABLE);
		assertThat(batch.sources()).extracting(source -> observedBranch(branchless, source))
				.containsExactly("Central", "West");
		assertThat(batch.sources()).extracting(source -> effectiveBranchRelation(branchless, source))
				.containsOnly(BranchRelation.TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN);
		assertThat(batch.flashInput(branchless).sources()).extracting(
				EvaluationContract.SourceDocument::text)
				.allSatisfy(text -> assertThat(text).contains(
						"SOURCE_RELATION TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN"));
		EvaluationContract.Candidate candidate = new EvaluationContract.Candidate(
				EvaluationContract.Arm.C, EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(new EvaluationContract.CandidateFact("mixed-hours",
						EvaluationContract.Field.BUSINESS_HOURS, "09:00-20:00", List.of(
								new EvaluationContract.EvidenceLocator("central", "09:00-18:00"),
								new EvaluationContract.EvidenceLocator("west", "10:00-20:00")))), 1);
		Map<String, String> branches = Map.of("central",
				observedBranch(branchless, batch.sources().get(0)), "west",
				observedBranch(branchless, batch.sources().get(1)));
		EvaluationContract.MechanicalValidation checked = validateCandidate(candidate,
				batch.usableEvidence(), Set.of("central", "west"), branches);
		assertThat(checked.rejections()).extracting(
				EvaluationContract.MechanicalRejection::reason)
				.containsExactly("CROSS_BRANCH_EVIDENCE");
	}

	@Test
	void extractFirstBranchClassifiesOtherReferenceOrConfirmedTargetBranch() {
		SearchSource source = new SearchSource(new EvaluationContract.SourceDocument(
				"generic", URI.create("https://example.test/store"),
				"Example Cafe Home", "Example Cafe menu is available.",
				"2026-09-20", 0), PageKind.DETAIL, SourceTier.BRAND,
				SourceCoverage.UNKNOWN, ExplicitIdentity.none());
		assertThat(branchRelation(target(), source))
				.isEqualTo(BranchRelation.BRANCH_UNSPECIFIED_REFERENCE);
		ProviderResult westResult = new ProviderResult(source.document().url(),
				source.document().url(), source.document().url(), null,
				"Example Cafe West", "Example Cafe West menu costs 6,000원.",
				SourceCoverage.FULL);
		AcquisitionBatch west = new Coordinator().acquire(target(), List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
				transport(new BasicBatch(List.of(westResult), List.of()), null));
		assertThat(west.sources().getFirst().outcome())
				.isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
		assertThat(effectiveBranchRelation(target(), west.sources().getFirst()))
				.isEqualTo(BranchRelation.OTHER_BRANCH_REFERENCE);
		assertThat(west.flashInput(target()).sources().getFirst().text())
				.contains("SOURCE_RELATION OTHER_BRANCH_REFERENCE");
		EvaluationContract.Candidate westCandidate = new EvaluationContract.Candidate(
				EvaluationContract.Arm.C, EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(new EvaluationContract.CandidateFact("west-price",
						EvaluationContract.Field.PRICE, "6,000원", List.of(
								new EvaluationContract.EvidenceLocator("generic", "6,000원")))), 1);
		EvaluationContract.MechanicalValidation westChecked = validateCandidate(westCandidate,
				west.usableEvidence(), Set.of());
		assertThat(westChecked.rejections()).extracting(
				EvaluationContract.MechanicalRejection::reason)
				.containsExactly("REFERENCE_ONLY_SOURCE");

		ProviderResult centralResult = new ProviderResult(source.document().url(),
				source.document().url(), source.document().url(), null,
				"Example Cafe Central", "Example Cafe Central menu costs 5,000원.",
				SourceCoverage.FULL);
		AcquisitionBatch central = new Coordinator().acquire(target(), List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
				transport(new BasicBatch(List.of(centralResult), List.of()), null));
		assertThat(effectiveBranchRelation(target(), central.sources().getFirst()))
				.isEqualTo(BranchRelation.SAME_BRANCH);
		assertThat(central.flashInput(target()).sources().getFirst().text())
				.contains("SOURCE_RELATION SAME_BRANCH");
		EvaluationContract.Candidate centralCandidate = new EvaluationContract.Candidate(
				EvaluationContract.Arm.C, EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(new EvaluationContract.CandidateFact("central-price",
						EvaluationContract.Field.PRICE, "5,000원", List.of(
								new EvaluationContract.EvidenceLocator("generic", "5,000원")))), 1);
		EvaluationContract.MechanicalValidation centralChecked = validateCandidate(
				centralCandidate, central.usableEvidence(), Set.of("generic"));
		assertThat(centralChecked.candidate().facts()).hasSize(1);
		assertThat(new Search10QualityContract.QualityGate().assess(target(),
				central.sources(), centralChecked, Set.of(), false).contentQualityPassed())
				.isTrue();
	}

	@Test
	void koreanSpacedBranchMustStayCompleteAcrossExtractBinding() {
		TargetProfile target = new TargetProfile(new EvaluationContract.Target(
				"싱카이 인천공항 제1여객터미널점", "1 Example-ro", null, "Restaurant",
				Instant.parse("2026-09-24T00:00:00Z")), "인천공항 제1여객터미널점");
		URI url = URI.create("https://example.test/store");
		SearchSource source = new SearchSource(new EvaluationContract.SourceDocument(
				"t1", url, "싱카이 인천공항 제1여객터미널점",
				"싱카이 인천공항 제1여객터미널점 메뉴", "2026-09-20", 0),
				PageKind.DETAIL, SourceTier.BRAND, SourceCoverage.UNKNOWN,
				new ExplicitIdentity("싱카이 인천공항 제1여객터미널점",
						"인천공항 제1여객터미널점", null));
		ProviderResult matched = new ProviderResult(url, url, url, null,
				"싱카이 인천공항 제1여객터미널점",
				"싱카이 인천공항 제1여객터미널점 메뉴 5,000원.", SourceCoverage.FULL);
		AcquisitionBatch accepted = new Coordinator().acquire(target, List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
				transport(new BasicBatch(List.of(matched), List.of()), null));
		assertThat(accepted.sources().getFirst().outcome())
				.isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
		assertThat(observedBranch(target, accepted.sources().getFirst()))
				.isEqualTo("인천공항 제1여객터미널점");
		assertThat(effectiveBranchRelation(target, accepted.sources().getFirst()))
				.isEqualTo(BranchRelation.SAME_BRANCH);

		ProviderResult other = new ProviderResult(url, url, url, null,
				"싱카이 인천공항 제2여객터미널점",
				"싱카이 인천공항 제2여객터미널점 메뉴 6,000원.", SourceCoverage.FULL);
		AcquisitionBatch rejected = new Coordinator().acquire(target, List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
				transport(new BasicBatch(List.of(other), List.of()), null));
		assertThat(rejected.sources().getFirst().attempts().getFirst().outcome())
				.isEqualTo(AttemptOutcome.SOURCE_MISMATCH);
		assertThat(rejected.sources().getFirst().outcome())
				.isEqualTo(SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
		assertThat(rejected.sources().getFirst().evidence().layers())
				.extracting(EvidenceLayer::kind).containsExactly(EvidenceLayerKind.SEARCH);
	}

	@Test
	void koreanOtherStoreExtractTitleCannotBeBoundByIncidentalTargetMention() {
		TargetProfile target = new TargetProfile(new EvaluationContract.Target(
				"블루보틀 강남점", "1 Example-ro", null, "Cafe",
				Instant.parse("2026-09-24T00:00:00Z")), "강남점");
		URI url = URI.create("https://example.test/store");
		SearchSource source = new SearchSource(new EvaluationContract.SourceDocument(
				"target", url, "블루보틀 강남점",
				"블루보틀 강남점 메뉴", "2026-09-20", 0),
				PageKind.DETAIL, SourceTier.BRAND, SourceCoverage.UNKNOWN,
				new ExplicitIdentity("블루보틀 강남점", "강남점", null));
		ProviderResult other = new ProviderResult(url, url, url, null,
				"스타벅스 강남점",
				"스타벅스 강남점 메뉴 6,000원. 근처에 블루보틀 강남점이 있습니다.",
				SourceCoverage.FULL);

		AcquisitionBatch rejected = new Coordinator().acquire(target, List.of(source),
				Instant.parse("2026-09-24T00:01:00Z"), new FakeTime(),
				transport(new BasicBatch(List.of(other), List.of()), null));
		assertThat(rejected.sources().getFirst().attempts().getFirst().outcome())
				.isEqualTo(AttemptOutcome.SOURCE_MISMATCH);
		assertThat(rejected.sources().getFirst().outcome())
				.isEqualTo(SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
		assertThat(rejected.sources().getFirst().evidence().layers())
				.extracting(EvidenceLayer::kind).containsExactly(EvidenceLayerKind.SEARCH);
	}

	@Test
	void koreanPostpositionAfterBranchDoesNotConcealMixedSource() {
		assertThat(explicitBodyBranchSuffixes(
				"스타벅스강남점으로 이동, 스타벅스서초점은 영업", "스타벅스"))
				.containsExactly("강남점", "서초점");
	}

	@Test
	void koreanReviewRatingWordsAreNotASecondBranchToken() {
		assertThat(inferredBranchSuffixes("블루보틀 평점", "블루보틀")).isEmpty();
		assertThat(inferredBranchSuffixes("블루보틀 별점", "블루보틀")).isEmpty();
		assertThat(inferredBranchSuffixes("블루보틀 후기 평점", "블루보틀")).isEmpty();
		assertThat(inferredBranchSuffixes("블루보틀 강남 평점", "블루보틀")).isEmpty();
		assertThat(explicitBodyBranchSuffixes("블루보틀 평점과 별점이 높습니다.", "블루보틀"))
				.isEmpty();
		assertThat(inferredBranchSuffixes("우래옥 을지로 본점", "우래옥"))
				.containsExactly("을지로 본점");
		assertThat(explicitBodyBranchSuffixes("우래옥 강남 지점에서 식사했습니다.", "우래옥"))
				.containsExactly("강남 지점");
		assertThat(explicitBodyBranchSuffixes(
				"블루보틀 후기 평점. 실제 방문은 블루보틀 강남점에서 했습니다.", "블루보틀"))
				.containsExactly("강남점");
	}

	@Test
	void combinedEvidenceOverTheFullInputCapStopsBeforeFlashInvocation() {
		String searchText = "Example Cafe Central at 1 Example-ro. Menu A costs 5,000원. "
				+ "s".repeat(1_050_000);
		SearchSource source = new SearchSource(new EvaluationContract.SourceDocument(
				"s-1", URI.create("https://source.test/cafe"),
				"Example Cafe Central menu", searchText, "2026-09-20", 0),
				PageKind.DETAIL, SourceTier.BRAND, SourceCoverage.PARTIAL,
				ExplicitIdentity.none());
		LayeredEvidence evidence = new LayeredEvidence("s-1", source.document().url(),
				List.of(new EvidenceLayer(EvidenceLayerKind.EXTRACT, "Extracted menu",
						"Menu A costs 6,000원. " + "e".repeat(1_050_000),
						"2026-09-20", SourceCoverage.FULL),
						new EvidenceLayer(EvidenceLayerKind.SEARCH, source.document().title(),
								source.document().text(), source.document().publishedDate(),
								SourceCoverage.PARTIAL)), true);
		SourceAcquisition acquired = new SourceAcquisition(source,
				SourceAcquisitionOutcome.EXTRACT_USABLE, SourceCoverage.FULL,
				"basic_extract_usable", List.of(new Attempt(ExtractDepth.BASIC,
						AttemptOutcome.SUCCESS, null, Duration.ZERO)), evidence);
		AcquisitionBatch batch = new AcquisitionBatch(List.of(acquired), 1, 0);

		FlashInput input = batch.flashInput();
		AtomicInteger calls = new AtomicInteger();
		EvaluationContract.Candidate candidate = EvaluationCandidateAdapter.search10().run(
				EvaluationContract.Arm.B, target().target(), input, request -> {
					calls.incrementAndGet();
					throw new AssertionError("oversized input must not invoke Flash");
				});

		assertThat(input.outcome()).isEqualTo(FlashInputOutcome.INPUT_LIMIT);
		assertThat(input.sources()).isEmpty();
		assertThat(candidate.outcome())
				.isEqualTo(EvaluationContract.CandidateOutcome.INPUT_LIMIT);
		assertThat(candidate.modelCalls()).isZero();
		assertThat(calls).hasValue(0);
	}

	@Test
	void printableAcquisitionValuesRedactUrlsAndRawContent() {
		String secretUrl = "https://source.test/cafe?access_token=secret-value";
		SearchSource source = factSource("s-1", 0, secretUrl,
				"private-looking raw marker Menu A costs 5,000원.");
		ProviderFailure failure = new ProviderFailure(source.document().url(),
				FailureKind.TIMEOUT, null);
		LayeredEvidence evidence = new LayeredEvidence("s-1", source.document().url(),
				List.of(new EvidenceLayer(EvidenceLayerKind.SEARCH,
						source.document().title(), source.document().text(),
						source.document().publishedDate(), SourceCoverage.PARTIAL)), false);

		assertThat(source.toString())
				.doesNotContain("secret-value", "private-looking raw marker", secretUrl);
		assertThat(failure.toString()).doesNotContain("secret-value", secretUrl);
		assertThat(evidence.toString())
				.doesNotContain("secret-value", "private-looking raw marker", secretUrl);
		assertThat(new BasicBatch(List.of(), List.of(failure)).toString())
				.doesNotContain("secret-value", secretUrl);
	}

	private static ExtractTransport transport(BasicBatch basic, AdvancedReply advanced) {
		return new ExtractTransport() {
			@Override
			public BasicBatch basic(List<URI> urls) { return basic; }

			@Override
			public AdvancedReply advanced(URI url) {
				if (advanced == null) {
					throw new AssertionError("unexpected Advanced call");
				}
				return advanced;
			}
		};
	}

	private static ProviderResult result(SearchSource source, String text,
			SourceCoverage coverage) {
		return new ProviderResult(source.document().url(), source.document().url(),
				source.document().url(), null, "Extracted menu", text, coverage);
	}

	private static SearchSource factSource(String id, int order, String url, String fact) {
		return new SearchSource(new EvaluationContract.SourceDocument(id, URI.create(url),
				"Example Cafe Central menu", "Example Cafe Central at 1 Example-ro. " + fact,
				"2026-09-20", order), PageKind.DETAIL, SourceTier.BRAND,
				SourceCoverage.PARTIAL, ExplicitIdentity.none());
	}

	private static SearchSource identityOnlyOfficial(String id, int order, String url) {
		return new SearchSource(new EvaluationContract.SourceDocument(id, URI.create(url),
				"Example Cafe Central", "Example Cafe Central at 1 Example-ro.",
				"2026-09-20", order), PageKind.DETAIL, SourceTier.OFFICIAL_STORE,
				SourceCoverage.UNKNOWN, ExplicitIdentity.none());
	}

	private static TargetProfile target() {
		return new TargetProfile(new EvaluationContract.Target("Example Cafe Central",
				"1 Example-ro", null, "Cafe", Instant.parse("2026-09-24T00:00:00Z")),
				"Central");
	}

	private static final class FakeTime implements TimeSource {
		private Instant now = Instant.parse("2026-09-24T00:00:00Z");
		private final List<Duration> waited = new ArrayList<>();

		@Override
		public Instant now() { return this.now; }

		@Override
		public void await(Duration duration) {
			this.waited.add(duration);
			this.now = this.now.plus(duration);
		}

		private List<Duration> waited() { return List.copyOf(this.waited); }
	}
}
