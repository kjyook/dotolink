package com.pinpop.extraction.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;

import com.pinpop.extraction.api.ExtractionPreviewRequest;
import com.pinpop.extraction.api.PreviewJson;
import com.pinpop.extraction.api.ProblemCode;
import com.pinpop.extraction.api.ProblemResponse;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Locks Java against the canonical JSON resources shared with the TypeScript suite: every valid
 * fixture deserializes and re-serializes to the identical tree (same keys, same explicit nulls),
 * and every invalid fixture is rejected for the exact invariant it was authored to violate.
 */
class PreviewContractSerializationTest {

	private static final ObjectMapper MAPPER = PreviewJson.canonicalMapper();

	/** Each invalid fixture violates exactly one invariant; its rejection must name that one. */
	private static final Map<String, String> EXPECTED_REJECTION_MESSAGES = Map.ofEntries(
			Map.entry("problem-unknown-status.json", "problem status must be one of 400, 413, 415, 500"),
			Map.entry("request-url-numeric.json", "Cannot coerce Integer value (123)"),
			Map.entry("response-acquisition-status-numeric.json", "Cannot coerce Integer value (3)"),
			Map.entry("response-blocked-without-discriminator.json", "access decision must be NOT_EVALUATED"),
			Map.entry("response-candidate-id-order.json", "candidateId must follow post-validation array order"),
			Map.entry("response-caption-bytelength-fractional.json",
					"must round to a finite IEEE-754 integer in the signed 32-bit range"),
			Map.entry("response-caption-bytelength-mismatch.json", "caption byteLength must equal the UTF-8 byte count"),
			Map.entry("response-cleanup-not-skipped.json", "cleanup FAILED requires extraction SKIPPED"),
			Map.entry("response-coverage-full.json", "not one of the values accepted for Enum class"),
			Map.entry("response-document-key-absent.json", "Missing creator property 'document'"),
			Map.entry("response-eleven-candidates.json", "candidateId must match p-1..p-10"),
			Map.entry("response-evidence-offset-mismatch.json", "evidence must bind the lowest code-point occurrence"),
			Map.entry("response-limit-warning-missing.json", "ten candidates require the CANDIDATE_LIMIT_REACHED warning"),
			Map.entry("response-limit-warning-without-model.json",
					"CANDIDATE_LIMIT_REACHED requires a schema-valid ten-candidate model result"),
			Map.entry("response-missing-required-key.json", "Missing creator property 'requestId'"),
			Map.entry("response-retryable-mismatch.json", "top-level retryable must be"),
			Map.entry("response-reserved-access-reason-current-profile.json",
					"reserved access reason must not be emitted by apify-instagram-caption-v1"),
			Map.entry("response-schema-version-drift.json", "schemaVersion must be instagram-place-preview.v2"),
			Map.entry("response-skipped-reason-mismatch.json",
					"cleanup failure requires extraction to repeat its reasonCode"),
			Map.entry("response-unknown-field.json", "Unrecognized property \"extraField\""),
			Map.entry("response-unsupported-current-profile.json", "UNSUPPORTED is reserved"),
			Map.entry("response-value-without-evidence.json", "field value and evidence must be null together"));

	@TestFactory
	Stream<DynamicTest> validResponseFixturesRoundTripToTheExactCanonicalTree() {
		return ContractFixtures.validResponseFixtures().stream().map(path -> DynamicTest.dynamicTest(
				path.getFileName().toString(),
				() -> {
					String json = ContractFixtures.read(path);
					ExtractionPreviewResponse response = MAPPER.readValue(json, ExtractionPreviewResponse.class);
					JsonNode reserialized = MAPPER.readTree(MAPPER.writeValueAsString(response));
					assertThat(reserialized).isEqualTo(MAPPER.readTree(json));
				}));
	}

	@TestFactory
	Stream<DynamicTest> invalidFixturesAreRejectedForTheirRegisteredReason() {
		return ContractFixtures.invalidFixtures().stream().map(path -> DynamicTest.dynamicTest(
				path.getFileName().toString(),
				() -> {
					String name = path.getFileName().toString();
					String expectedMessage = EXPECTED_REJECTION_MESSAGES.get(name);
					assertThat(expectedMessage).as("registered rejection reason for " + name).isNotNull();
					String json = ContractFixtures.read(path);
					Throwable thrown = catchThrowable(() -> {
						if (name.startsWith("request-")) {
							PreviewJson.requestReader().readValue(json);
						}
						else {
							Class<?> target = name.startsWith("problem-")
									? ProblemResponse.class
									: ExtractionPreviewResponse.class;
							MAPPER.readValue(json, target);
						}
					});
					assertThat(thrown).as("rejection of " + name)
							.isInstanceOf(RuntimeException.class)
							.hasMessageContaining(expectedMessage);
				}));
	}

	@Test
	void ieee754IntegerJsonTokensMatchTheSharedNumberPolicy() {
		JsonNode cases = MAPPER.readTree(
				ContractFixtures.read(ContractFixtures.FIXTURE_DIR.resolve("integer-token-cases.json")));
		for (JsonNode accepted : cases.get("accept")) {
			assertThat(MAPPER.readValue(accepted.get("json").stringValue(), int.class))
					.isEqualTo(accepted.get("expected").intValue());
		}
		for (JsonNode rejected : cases.get("reject")) {
			Throwable thrown =
					catchThrowable(() -> MAPPER.readValue(rejected.get("json").stringValue(), int.class));
			assertThat(thrown)
					.isInstanceOf(RuntimeException.class)
					.hasMessageContaining("must round to a finite IEEE-754 integer in the signed 32-bit range");
		}
	}

	@Test
	void precisionLossFixturesPassThroughBothPublicParsers() {
		ProblemResponse problem = MAPPER.readValue(
				ContractFixtures.read(
						ContractFixtures.FIXTURE_DIR.resolve("precision-problem-status-rounded.json")),
				ProblemResponse.class);
		assertThat(problem.status()).isEqualTo(400);

		ExtractionPreviewResponse response = MAPPER.readValue(
				ContractFixtures.read(
						ContractFixtures.FIXTURE_DIR.resolve("precision-response-bytelength-underflow.json")),
				ExtractionPreviewResponse.class);
		assertThat(response.document().caption().byteLength()).isZero();
	}

	@Test
	void everyInvalidFixtureRegistersItsExpectedRejectionReason() {
		assertThat(ContractFixtures.invalidFixtures())
				.extracting(path -> path.getFileName().toString())
				.containsExactlyInAnyOrderElementsOf(EXPECTED_REJECTION_MESSAGES.keySet());
	}

	@TestFactory
	Stream<DynamicTest> problemFixturesRoundTripAndKeepKnownCodeStatuses() {
		return ContractFixtures.problemFixtures().stream().map(path -> DynamicTest.dynamicTest(
				path.getFileName().toString(),
				() -> {
					String json = ContractFixtures.read(path);
					ProblemResponse problem = MAPPER.readValue(json, ProblemResponse.class);
					assertThat(problem.type()).isEqualTo("about:blank");
					assertThat(ProblemCode.valueOf(problem.code()).httpStatus()).isEqualTo(problem.status());
					JsonNode reserialized = MAPPER.readTree(MAPPER.writeValueAsString(problem));
					assertThat(reserialized).isEqualTo(MAPPER.readTree(json));
				}));
	}

	@Test
	void requestFixtureBindsTheSingleUrlProperty() {
		String json = ContractFixtures.read(ContractFixtures.FIXTURE_DIR.resolve("preview-request.json"));
		ExtractionPreviewRequest request = PreviewJson.requestReader().readValue(json);
		assertThat(request.url()).startsWith("https://www.instagram.com/p/DLxk2AbcDe/");
		assertThat(MAPPER.readTree(MAPPER.writeValueAsString(request))).isEqualTo(MAPPER.readTree(json));
	}

	@Test
	void missingRequestUrlReachesTheSemanticUrlRequiredMapping() {
		ExtractionPreviewRequest request = PreviewJson.requestReader().readValue("{}");
		assertThat(request.url()).isNull();
		assertThat(InstagramUrlValidation.validate(request.url()))
				.isEqualTo(new InstagramUrlValidation.Invalid(PreviewInputFailure.URL_REQUIRED));

		Throwable unknownField =
				catchThrowable(() -> PreviewJson.requestReader().readValue("{\"extra\":\"value\"}"));
		assertThat(unknownField).isInstanceOf(RuntimeException.class)
				.hasMessageContaining("Unrecognized property");
	}

	@Test
	void nullableDocumentStaysAnExplicitNullKey() {
		Path disabled = ContractFixtures.FIXTURE_DIR.resolve("preview-response-source-disabled.json");
		ExtractionPreviewResponse response =
				MAPPER.readValue(ContractFixtures.read(disabled), ExtractionPreviewResponse.class);
		assertThat(response.document()).isNull();
		JsonNode reserialized = MAPPER.readTree(MAPPER.writeValueAsString(response));
		assertThat(reserialized.has("document")).isTrue();
		assertThat(reserialized.get("document").isNull()).isTrue();
	}

	@Test
	void tenCandidateFixtureKeepsSourceOrderIdsAndLimitWarning() {
		Path ten = ContractFixtures.FIXTURE_DIR.resolve("preview-response-ready-ten-candidates.json");
		ExtractionPreviewResponse response =
				MAPPER.readValue(ContractFixtures.read(ten), ExtractionPreviewResponse.class);
		assertThat(response.places()).hasSize(10);
		for (int index = 0; index < 10; index++) {
			assertThat(response.places().get(index).candidateId()).isEqualTo("p-" + (index + 1));
		}
		assertThat(response.extraction().warningCodes())
				.containsExactly(PreviewContract.WARNING_CANDIDATE_LIMIT_REACHED);
		assertThat(response.retryable()).isFalse();
	}

	@Test
	void emojiFixtureBindsEvidenceAtCodePointOffsetsNotUtf16Units() {
		Path ten = ContractFixtures.FIXTURE_DIR.resolve("preview-response-ready-ten-candidates.json");
		ExtractionPreviewResponse response =
				MAPPER.readValue(ContractFixtures.read(ten), ExtractionPreviewResponse.class);
		String caption = response.document().caption().text();
		assertThat(caption.length()).isGreaterThan(EvidenceOffsets.codePointLength(caption));

		Evidence repeated = response.places().get(0).placeName().evidence();
		assertThat(repeated.quote()).isEqualTo("카페 무브먼트");
		assertThat(EvidenceOffsets.lowestOccurrenceStart(caption, repeated.quote()))
				.hasValue(repeated.startCodePoint());
		assertThat(EvidenceOffsets.codePointSlice(caption, repeated.startCodePoint(), repeated.endCodePoint()))
				.isEqualTo(repeated.quote());

		Evidence emojiQuote = response.places().get(0).description().evidence();
		assertThat(emojiQuote.quote()).endsWith("💛");
		assertThat(EvidenceOffsets.codePointSlice(caption, emojiQuote.startCodePoint(), emojiQuote.endCodePoint()))
				.isEqualTo(emojiQuote.quote());
	}
}
