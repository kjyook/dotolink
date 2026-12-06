package com.pinpop.placeenrichment.evaluation.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class EvaluationCandidateAdapterTest {

	@Test
	void completePrimaryJsonIsParsedThenExactQuoteIsMechanicallyValidated() {
		EvaluationContract.SourceDocument source = source("s1", "Menu: Potato Bagel 5500");
		EvaluationContract.Candidate candidate = new EvaluationCandidateAdapter().run(
				EvaluationContract.Arm.B, target(), List.of(source), ignored -> response(
						"MENU", "Potato Bagel", "s1", "Potato Bagel 5500"));

		assertThat(candidate.outcome()).isEqualTo(EvaluationContract.CandidateOutcome.SUCCESS);
		assertThat(candidate.modelCalls()).isEqualTo(1);
		assertThat(candidate.facts()).singleElement().satisfies(fact -> {
			assertThat(fact.factId()).isEqualTo("fact-1");
			assertThat(fact.field()).isEqualTo(EvaluationContract.Field.MENU);
		});
		EvaluationContract.MechanicalValidation accepted = new EvaluationMechanicalValidator()
				.validateSearchCandidate(candidate, List.of(source));
		assertThat(accepted.rejections()).isEmpty();
		assertThat(accepted.candidate().facts()).hasSize(1);
	}

	@Test
	void quoteThatIsNotAnExactSubstringIsRejectedWithoutLanguageRules() {
		EvaluationContract.SourceDocument source = source("s1", "Parking is unavailable");
		EvaluationContract.Candidate candidate = new EvaluationContract.Candidate(
				EvaluationContract.Arm.C, EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(new EvaluationContract.CandidateFact("fact-1",
						EvaluationContract.Field.PARKING, "AVAILABLE",
						List.of(new EvaluationContract.EvidenceLocator("s1",
								"Parking is available")))), 1);

		EvaluationContract.MechanicalValidation validated = new EvaluationMechanicalValidator()
				.validateSearchCandidate(candidate, List.of(source));

		assertThat(validated.candidate().outcome())
				.isEqualTo(EvaluationContract.CandidateOutcome.MECHANICAL_REJECTION);
		assertThat(validated.candidate().facts()).isEmpty();
		assertThat(validated.rejections()).singleElement().satisfies(rejection ->
				assertThat(rejection.reason()).isEqualTo("QUOTE_NOT_EXACT"));
	}

	@Test
	void oneRejectedFactMakesTheMechanicallyFilteredCandidatePartial() {
		EvaluationContract.SourceDocument source = source("s1", "Valid menu quote");
		EvaluationContract.Candidate candidate = new EvaluationContract.Candidate(
				EvaluationContract.Arm.B, EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(
						new EvaluationContract.CandidateFact("fact-1",
								EvaluationContract.Field.MENU, "Valid menu",
								List.of(new EvaluationContract.EvidenceLocator(
										"s1", "Valid menu quote"))),
						new EvaluationContract.CandidateFact("fact-2",
								EvaluationContract.Field.PRICE, "KRW 5500",
								List.of(new EvaluationContract.EvidenceLocator(
										"s1", "Missing price quote")))), 1);

		EvaluationContract.MechanicalValidation validated = new EvaluationMechanicalValidator()
				.validateSearchCandidate(candidate, List.of(source));

		assertThat(validated.candidate().outcome())
				.isEqualTo(EvaluationContract.CandidateOutcome.PARTIAL);
		assertThat(validated.candidate().facts())
				.extracting(EvaluationContract.CandidateFact::factId)
				.containsExactly("fact-1");
		assertThat(validated.rejections()).singleElement().satisfies(rejection -> {
			assertThat(rejection.factId()).isEqualTo("fact-2");
			assertThat(rejection.reason()).isEqualTo("QUOTE_NOT_EXACT");
		});
	}

	@Test
	void byteIdenticalDuplicateFactsAreCountedOnce() {
		String duplicate = """
				{"field":"MENU","value":"Potato Bagel","evidence":[{"sourceId":"s1","quote":"Potato Bagel"}]}
				""".trim();
		String json = "{\"facts\":[" + duplicate + "," + duplicate + "]}";
		EvaluationContract.Candidate candidate = new EvaluationCandidateAdapter().run(
				EvaluationContract.Arm.B, target(), List.of(source("s1", "Potato Bagel")),
				ignored -> new EvaluationCandidateAdapter.ModelResponse(
						EvaluationContract.FinishReason.STOP, json));

		assertThat(candidate.outcome()).isEqualTo(EvaluationContract.CandidateOutcome.SUCCESS);
		assertThat(candidate.facts()).hasSize(1);
	}

	@Test
	void featureAndReviewShareOneSchemaField() {
		EvaluationContract.SourceDocument source = source("s1", "A quoted visit observation");
		EvaluationContract.Candidate accepted = new EvaluationCandidateAdapter().run(
				EvaluationContract.Arm.B, target(), List.of(source), ignored -> response(
						"FEATURE_REVIEW", "A quoted visit observation", "s1",
						"A quoted visit observation"));
		EvaluationContract.Candidate legacySplit = new EvaluationCandidateAdapter().run(
				EvaluationContract.Arm.C, target(), List.of(source), ignored -> response(
						"REVIEW", "A quoted visit observation", "s1",
						"A quoted visit observation"));

		assertThat(accepted.facts()).singleElement().satisfies(fact ->
				assertThat(fact.field()).isEqualTo(EvaluationContract.Field.FEATURE_REVIEW));
		assertThat(legacySplit.outcome())
				.isEqualTo(EvaluationContract.CandidateOutcome.SCHEMA_REJECTED);
	}

	@Test
	void maxTokensAloneUsesThreeBoundedGroupsWithTheSameFullInput() {
		EvaluationContract.SourceDocument source = source("s1", "TAIL-MARKER Menu 5500");
		List<EvaluationCandidateAdapter.Invocation> invocations = new ArrayList<>();
		EvaluationContract.Candidate candidate = new EvaluationCandidateAdapter().run(
				EvaluationContract.Arm.C, target(), List.of(source), invocation -> {
					invocations.add(invocation);
					return switch (invocation.group()) {
						case PRIMARY -> new EvaluationCandidateAdapter.ModelResponse(
								EvaluationContract.FinishReason.MAX_TOKENS, "{");
						case FEATURES_REVIEWS -> response("FEATURE_REVIEW", "Stone interior", "s1", "TAIL-MARKER");
						case MENU_PRICES -> response("PRICE", "Potato Bagel 5500", "s1", "Menu 5500");
						case PARKING_HOURS -> response("PARKING", "Unknown", "s1", "TAIL-MARKER");
					};
				});

		assertThat(candidate.outcome()).isEqualTo(EvaluationContract.CandidateOutcome.SUCCESS);
		assertThat(candidate.modelCalls()).isEqualTo(4);
		assertThat(candidate.facts()).hasSize(3);
		assertThat(invocations).hasSize(4).allSatisfy(invocation ->
				assertThat(invocation.inputText()).contains("TAIL-MARKER"));
		assertThat(invocations).allSatisfy(invocation -> {
			assertThat(invocation.wireRequestBody())
					.contains("TAIL-MARKER")
					.contains("\"thinkingLevel\":\"MINIMAL\"");
			assertThat(invocation.requestBytes())
					.isEqualTo(EvaluationContract.bytes(invocation.wireRequestBody()));
		});
		assertThat(invocations).extracting(EvaluationCandidateAdapter.Invocation::group)
				.containsExactly(EvaluationCandidateProfile.Group.PRIMARY,
						EvaluationCandidateProfile.Group.FEATURES_REVIEWS,
						EvaluationCandidateProfile.Group.MENU_PRICES,
						EvaluationCandidateProfile.Group.PARKING_HOURS);
	}

	@Test
	void search10PrimaryAndRecoveryKeepLocalBoundsButRemoveUnsupportedWireBounds() throws Exception {
		JsonMapper json = JsonMapper.builder().build();
		String strictSchema = Search10ArtifactBundle.load().candidateSchema();
		JsonNode expected = json.readTree(strictSchema);
		removeWireBounds(expected);
		List<EvaluationCandidateAdapter.Invocation> invocations = new ArrayList<>();
		EvaluationContract.Candidate candidate = EvaluationCandidateAdapter.search10().run(
				EvaluationContract.Arm.B, target(), List.of(source("s1", "body")), invocation -> {
					invocations.add(invocation);
					return new EvaluationCandidateAdapter.ModelResponse(
							invocation.group() == EvaluationCandidateProfile.Group.PRIMARY
									? EvaluationContract.FinishReason.MAX_TOKENS
									: EvaluationContract.FinishReason.STOP,
							invocation.group() == EvaluationCandidateProfile.Group.PRIMARY
									? "{" : "{\"facts\":[]}");
				});

		assertThat(candidate.modelCalls()).isEqualTo(4);
		assertThat(invocations).hasSize(4).allSatisfy(invocation -> {
			try {
				assertThat(invocation.responseSchema()).isEqualTo(strictSchema);
				assertThat(json.readTree(invocation.wireRequestBody())
						.path("generationConfig").path("responseJsonSchema")).isEqualTo(expected);
				assertThat(invocation.requestBytes())
						.isEqualTo(EvaluationContract.bytes(invocation.wireRequestBody()));
			}
			catch (Exception failure) { throw new AssertionError(failure); }
		});
		assertThat(Search10ArtifactBundle.load().candidateSchema()).isEqualTo(strictSchema);
		JsonNode w1 = json.readTree(new EvaluationCandidateProfile().prepare(target(),
				List.of(source("s1", "body")), EvaluationCandidateProfile.Group.PRIMARY)
				.wireRequestBody()).path("generationConfig").path("responseJsonSchema");
		assertThat(w1).isEqualTo(json.readTree(EvaluationArtifactBundle.load().candidateSchema()));
	}

	@Test
	void search10PrimaryAndOutputRecoveryPreserveConflictAndOfficialClaimsWithoutExtraCalls() {
		String price = "{\"facts\":[{\"field\":\"PRICE\",\"value\":\"6,000원\","
				+ "\"evidence\":[{\"sourceId\":\"s1\",\"quote\":\"6,000원\"}]}],"
				+ "\"conflicts\":[{\"field\":\"PRICE\",\"subject\":\"메뉴 A\","
				+ "\"alternatives\":[{\"value\":\"6,000원\",\"sourceId\":\"s1\",\"quote\":\"6,000원\"},"
				+ "{\"value\":\"7,000원\",\"sourceId\":\"s2\",\"quote\":\"7,000원\"}]}],"
				+ "\"officialSources\":[{\"sourceId\":\"s1\",\"operatorQuote\":\"상호: 카페\","
				+ "\"businessRegistrationQuote\":\"사업자등록번호: 123-45-67890\"}]}";
		var flashInput = new Search10ExtractContract.FlashInput(
				Search10ExtractContract.FlashInputOutcome.READY,
				List.of(source("s1", "6,000원")));
		AtomicInteger calls = new AtomicInteger();
		var primary = EvaluationCandidateAdapter.search10().runSearch10(
				EvaluationContract.Arm.C, target(), flashInput, ignored -> {
					calls.incrementAndGet();
					return new EvaluationCandidateAdapter.ModelResponse(
							EvaluationContract.FinishReason.STOP, price);
				});
		assertThat(primary.candidate().modelCalls()).isEqualTo(1);
		assertThat(primary.conflicts()).hasSize(1);
		assertThat(primary.officialClaims()).hasSize(1);
		assertThat(calls).hasValue(1);

		calls.set(0);
		var recovered = EvaluationCandidateAdapter.search10().runSearch10(
				EvaluationContract.Arm.C, target(), flashInput, invocation -> {
					calls.incrementAndGet();
					return new EvaluationCandidateAdapter.ModelResponse(
							invocation.group() == EvaluationCandidateProfile.Group.PRIMARY
									? EvaluationContract.FinishReason.MAX_TOKENS
									: EvaluationContract.FinishReason.STOP,
							invocation.group() == EvaluationCandidateProfile.Group.MENU_PRICES
									? price : "{\"facts\":[]}");
				});
		assertThat(recovered.candidate().modelCalls()).isEqualTo(4);
		assertThat(recovered.conflicts()).hasSize(1);
		assertThat(recovered.officialClaims()).hasSize(1);
		assertThat(calls).hasValue(4);
	}

	private static void removeWireBounds(JsonNode node) {
		if (node instanceof ObjectNode object)
			for (String key : List.of("minItems", "maxItems", "minLength", "maxLength"))
				object.remove(key);
		for (JsonNode child : node) removeWireBounds(child);
	}

	@Test
	void search10WireRelaxationDoesNotRelaxLocalOutputValidationOrInputCap() {
		for (EvaluationCandidateAdapter.ModelResponse invalid : List.of(
				response("MENU", "", "s1", "body"),
				response("MENU", "x".repeat(4097), "s1", "body"),
				response("MENU", "valid", "", "body"),
				response("MENU", "valid", "s1", ""),
				new EvaluationCandidateAdapter.ModelResponse(EvaluationContract.FinishReason.STOP,
						"{\"facts\":[{\"field\":\"MENU\",\"value\":\"valid\",\"evidence\":[]}]}"),
				new EvaluationCandidateAdapter.ModelResponse(EvaluationContract.FinishReason.STOP,
						"{\"facts\":[" + String.join(",", java.util.Collections.nCopies(49,
								"{\"field\":\"MENU\",\"value\":\"valid\",\"evidence\":[{\"sourceId\":\"s1\",\"quote\":\"body\"}]}")) + "]}")
		)) {
			assertThat(EvaluationCandidateAdapter.search10().run(EvaluationContract.Arm.B,
					target(), List.of(source("s1", "body")), ignored -> invalid).outcome())
					.isEqualTo(EvaluationContract.CandidateOutcome.SCHEMA_REJECTED);
		}
		EvaluationContract.Candidate wrongSource = EvaluationCandidateAdapter.search10().run(
				EvaluationContract.Arm.B, target(), List.of(source("s1", "body")),
				ignored -> response("MENU", "valid", "s2", "body"));
		assertThat(new EvaluationMechanicalValidator()
				.validateSearchCandidate(wrongSource, List.of(source("s1", "body")))
				.rejections()).singleElement().satisfies(rejection ->
				assertThat(rejection.reason()).isEqualTo("QUOTE_NOT_EXACT"));
		AtomicInteger calls = new AtomicInteger();
		EvaluationContract.Candidate oversized = EvaluationCandidateAdapter.search10().run(
				EvaluationContract.Arm.B, target(),
				List.of(source("s1", "x".repeat(EvaluationContract.INPUT_BYTE_CAP - 64))), invocation -> {
					calls.incrementAndGet();
					return response("MENU", "valid", "s1", "x");
				});
		assertThat(oversized.outcome()).isEqualTo(EvaluationContract.CandidateOutcome.INPUT_LIMIT);
		assertThat(calls).hasValue(0);
	}

	@Test
	void nonOutputFailureNeverStartsRecovery() {
		AtomicInteger calls = new AtomicInteger();
		EvaluationContract.Candidate candidate = new EvaluationCandidateAdapter().run(
				EvaluationContract.Arm.B, target(), List.of(source("s1", "body")), invocation -> {
					calls.incrementAndGet();
					return new EvaluationCandidateAdapter.ModelResponse(
							EvaluationContract.FinishReason.OTHER, null);
				});

		assertThat(candidate.outcome())
				.isEqualTo(EvaluationContract.CandidateOutcome.PROVIDER_FAILURE);
		assertThat(candidate.modelCalls()).isEqualTo(1);
		assertThat(calls).hasValue(1);
	}

	@Test
	void nullResponseIsProviderFailureWithoutRecovery() {
		AtomicInteger calls = new AtomicInteger();
		EvaluationContract.Candidate candidate = new EvaluationCandidateAdapter().run(
				EvaluationContract.Arm.B, target(), List.of(source("s1", "body")), invocation -> {
					calls.incrementAndGet();
					return null;
				});

		assertThat(candidate.outcome())
				.isEqualTo(EvaluationContract.CandidateOutcome.PROVIDER_FAILURE);
		assertThat(candidate.modelCalls()).isEqualTo(1);
		assertThat(calls).hasValue(1);
	}

	@Test
	void oversizedMaxTokensResponseKeepsResponseLimitWithoutRecovery() {
		AtomicInteger calls = new AtomicInteger();
		String oversized = "x".repeat(EvaluationContract.RESPONSE_BYTE_CAP + 1);
		EvaluationContract.Candidate candidate = new EvaluationCandidateAdapter().run(
				EvaluationContract.Arm.C, target(), List.of(source("s1", "body")), invocation -> {
					calls.incrementAndGet();
					return new EvaluationCandidateAdapter.ModelResponse(
							EvaluationContract.FinishReason.MAX_TOKENS, oversized);
				});

		assertThat(candidate.outcome())
				.isEqualTo(EvaluationContract.CandidateOutcome.RESPONSE_TOO_LARGE);
		assertThat(candidate.modelCalls()).isEqualTo(1);
		assertThat(calls).hasValue(1);
	}

	@Test
	void inputLimitStopsBeforeAnyModelCall() {
		String almostCap = "x".repeat(EvaluationContract.INPUT_BYTE_CAP - 64);
		EvaluationContract.SourceDocument source = source("s1", almostCap);
		AtomicInteger calls = new AtomicInteger();

		EvaluationContract.Candidate candidate = new EvaluationCandidateAdapter().run(
				EvaluationContract.Arm.B, target(), List.of(source), invocation -> {
					calls.incrementAndGet();
					return response("MENU", "unused", "s1", "x");
				});

		assertThat(candidate.outcome()).isEqualTo(EvaluationContract.CandidateOutcome.INPUT_LIMIT);
		assertThat(candidate.modelCalls()).isZero();
		assertThat(calls).hasValue(0);
	}

	@Test
	void providerInputLimitStopsThePrimaryCallWithoutRecovery() {
		AtomicInteger calls = new AtomicInteger();
		EvaluationContract.Candidate candidate = new EvaluationCandidateAdapter().run(
				EvaluationContract.Arm.B, target(), List.of(source("s1", "body")), invocation -> {
					calls.incrementAndGet();
					throw new EvaluationCandidateAdapter.TransportFailure(
							EvaluationContract.CandidateOutcome.INPUT_LIMIT);
				});

		assertThat(candidate.outcome()).isEqualTo(EvaluationContract.CandidateOutcome.INPUT_LIMIT);
		assertThat(candidate.modelCalls()).isEqualTo(1);
		assertThat(calls).hasValue(1);
	}

	@Test
	void transportResponseLimitKeepsItsExactTerminalOutcome() {
		AtomicInteger calls = new AtomicInteger();
		EvaluationContract.Candidate candidate = new EvaluationCandidateAdapter().run(
				EvaluationContract.Arm.B, target(), List.of(source("s1", "body")), invocation -> {
					calls.incrementAndGet();
					throw new EvaluationCandidateAdapter.TransportFailure(
							EvaluationContract.CandidateOutcome.RESPONSE_TOO_LARGE);
				});

		assertThat(candidate.outcome())
				.isEqualTo(EvaluationContract.CandidateOutcome.RESPONSE_TOO_LARGE);
		assertThat(candidate.modelCalls()).isEqualTo(1);
		assertThat(calls).hasValue(1);
	}

	@Test
	void providerInputLimitDuringOutputRecoveryStopsTheWholeArm() {
		AtomicInteger calls = new AtomicInteger();
		EvaluationContract.Candidate candidate = new EvaluationCandidateAdapter().run(
				EvaluationContract.Arm.C, target(), List.of(source("s1", "body")), invocation -> {
					int call = calls.incrementAndGet();
					if (call == 1) {
						return new EvaluationCandidateAdapter.ModelResponse(
								EvaluationContract.FinishReason.MAX_TOKENS, "{");
					}
					throw new EvaluationCandidateAdapter.TransportFailure(
							EvaluationContract.CandidateOutcome.INPUT_LIMIT);
				});

		assertThat(candidate.outcome()).isEqualTo(EvaluationContract.CandidateOutcome.INPUT_LIMIT);
		assertThat(candidate.modelCalls()).isEqualTo(2);
		assertThat(calls).hasValue(2);
	}

	@Test
	void aCitationMembershipUsesTheSameMechanicalFactAcceptanceBoundary() {
		EvaluationContract.Candidate candidate = new EvaluationContract.Candidate(
				EvaluationContract.Arm.A, EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(new EvaluationContract.CandidateFact("fact-1",
						EvaluationContract.Field.FEATURE_REVIEW, "Stone interior",
						List.of(new EvaluationContract.EvidenceLocator("research-1", null)))), 0);

		EvaluationMechanicalValidator validator = new EvaluationMechanicalValidator();
		assertThat(validator.validateA(candidate, Set.of("research-1")).rejections()).isEmpty();
		assertThat(validator.validateA(candidate, Set.of("research-2")).rejections())
				.singleElement().satisfies(rejection ->
						assertThat(rejection.reason()).isEqualTo("CITATION_NOT_RETURNED"));
	}

	private static EvaluationCandidateAdapter.ModelResponse response(String field, String value,
			String sourceId, String quote) {
		String json = """
				{"facts":[{"field":"%s","value":"%s","evidence":[{"sourceId":"%s","quote":"%s"}]}]}
				""".formatted(field, value, sourceId, quote).trim();
		return new EvaluationCandidateAdapter.ModelResponse(EvaluationContract.FinishReason.STOP, json);
	}

	private static EvaluationContract.Target target() {
		return new EvaluationContract.Target("Example Cafe", "1 Example-ro", null, "Cafe",
				Instant.parse("2026-09-23T00:00:00Z"));
	}

	private static EvaluationContract.SourceDocument source(String id, String text) {
		return new EvaluationContract.SourceDocument(id, URI.create("https://example.test/" + id),
				"title", text, null, 0);
	}
}
