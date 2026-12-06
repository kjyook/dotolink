package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import com.pinpop.modelinference.application.port.out.ModelOutputVerdict;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Executes one primary Flash call and only the documented output-limit recovery. */
public final class EvaluationCandidateAdapter {
	public static final String PARSER_VERSION = "candidate-parser.v3";

	private final EvaluationCandidateProfile profile;
	private final NetworkntModelOutputSchemaValidator schemaValidator;
	private final ObjectMapper json;

	public EvaluationCandidateAdapter() {
		this(new EvaluationCandidateProfile(), new NetworkntModelOutputSchemaValidator(),
				JsonMapper.builder().build());
	}

	public static EvaluationCandidateAdapter search10() {
		return new EvaluationCandidateAdapter(EvaluationCandidateProfile.search10(),
				new NetworkntModelOutputSchemaValidator(), JsonMapper.builder().build());
	}

	public static EvaluationCandidateAdapter mapFirst(MapFirstEnrichmentContract.Context context) {
		return new EvaluationCandidateAdapter(EvaluationCandidateProfile.mapFirst(context),
				new NetworkntModelOutputSchemaValidator(), JsonMapper.builder().build());
	}

	EvaluationCandidateAdapter(EvaluationCandidateProfile profile,
			NetworkntModelOutputSchemaValidator schemaValidator, ObjectMapper json) {
		this.profile = Objects.requireNonNull(profile, "profile");
		this.schemaValidator = Objects.requireNonNull(schemaValidator, "schemaValidator");
		this.json = Objects.requireNonNull(json, "json");
	}

	public Candidate run(Arm arm, Target target, Search10ExtractContract.FlashInput input,
			CandidateModel model) {
		return runSearch10(arm, target, input, model).candidate();
	}

	public Search10Output runSearch10(Arm arm, Target target,
			Search10ExtractContract.FlashInput input, CandidateModel model) {
		require(arm == Arm.B || arm == Arm.C, "Flash candidate adapter only supports B/C");
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(input, "input");
		Objects.requireNonNull(model, "model");
		if (input.outcome() == Search10ExtractContract.FlashInputOutcome.INPUT_LIMIT) {
			return empty(arm, CandidateOutcome.INPUT_LIMIT, 0);
		}
		return runParsed(arm, target, input.sources(), model);
	}

	public Candidate run(Arm arm, Target target, List<SourceDocument> sources,
			CandidateModel model) {
		return runParsed(arm, target, sources, model).candidate();
	}

	private Search10Output runParsed(Arm arm, Target target, List<SourceDocument> sources,
			CandidateModel model) {
		require(arm == Arm.B || arm == Arm.C, "Flash candidate adapter only supports B/C");
		Objects.requireNonNull(model, "model");
		EvaluationCandidateProfile.PreparedInput primary = this.profile.prepare(
				target, sources, EvaluationCandidateProfile.Group.PRIMARY);
		if (!primary.withinCaps()) {
			return empty(arm, CandidateOutcome.INPUT_LIMIT, 0);
		}
		int calls = 1;
		ModelResponse response;
		try {
			response = model.invoke(invocation(primary));
		}
		catch (TransportFailure failure) {
			return empty(arm, failure.outcome(), calls);
		}
		catch (RuntimeException failure) {
			return empty(arm, CandidateOutcome.PROVIDER_FAILURE, calls);
		}
		CandidateOutcome envelopeFailure = envelopeFailure(response);
		if (envelopeFailure == null) {
			try {
				Parsed parsed = parse(response.body(), primary.group());
				return output(arm, parsed, calls);
			}
			catch (ParseFailure failure) {
				return empty(arm, failure.outcome(), calls);
			}
		}
		if (envelopeFailure != CandidateOutcome.OUTPUT_LIMIT) {
			return empty(arm, envelopeFailure, calls);
		}

		List<CandidateFact> recovered = new ArrayList<>();
		List<ConflictClaim> conflicts = new ArrayList<>();
		List<OfficialClaim> officialClaims = new ArrayList<>();
		List<KeywordMerge> keywordMerges = new ArrayList<>();
		for (EvaluationCandidateProfile.Group group : List.of(
				EvaluationCandidateProfile.Group.FEATURES_REVIEWS,
				EvaluationCandidateProfile.Group.MENU_PRICES,
				EvaluationCandidateProfile.Group.PARKING_HOURS)) {
			EvaluationCandidateProfile.PreparedInput input = this.profile.prepare(target, sources, group);
			if (!input.withinCaps()) {
				return empty(arm, CandidateOutcome.INPUT_LIMIT, calls);
			}
			calls++;
			try {
				ModelResponse groupResponse = model.invoke(invocation(input));
				CandidateOutcome failure = envelopeFailure(groupResponse);
				if (failure != null) {
					return empty(arm, failure, calls);
				}
				Parsed parsed = parse(groupResponse.body(), group);
				recovered.addAll(parsed.facts());
				conflicts.addAll(parsed.conflicts());
				officialClaims.addAll(parsed.officialClaims());
				keywordMerges.addAll(parsed.keywordMerges());
			}
			catch (TransportFailure failure) {
				return empty(arm, failure.outcome(), calls);
			}
			catch (ParseFailure failure) {
				return empty(arm, failure.outcome(), calls);
			}
			catch (RuntimeException failure) {
				return empty(arm, CandidateOutcome.PROVIDER_FAILURE, calls);
			}
		}
		if (recovered.size() > CANDIDATE_FACT_CAP) {
			return empty(arm, CandidateOutcome.SCHEMA_REJECTED, calls);
		}
		return output(arm, new Parsed(recovered, conflicts, officialClaims, keywordMerges), calls);
	}

	private Invocation invocation(EvaluationCandidateProfile.PreparedInput input) {
		return new Invocation(EvaluationCandidateProfile.MODEL_ID, input.group(),
				this.profile.candidateSystem(),
				this.profile.candidateSchema(), input.inputText(),
				input.wireRequestBody(), input.requestBytes());
	}

	private Candidate candidate(Arm arm, List<CandidateFact> rawFacts, int calls) {
		List<CandidateFact> facts = new ArrayList<>();
		int ordinal = 1;
		for (CandidateFact fact : rawFacts) {
			facts.add(new CandidateFact("fact-" + ordinal++, fact.field(), fact.value(),
					fact.evidence()));
		}
		return new Candidate(arm, facts.isEmpty() ? CandidateOutcome.NO_FACTS
				: CandidateOutcome.SUCCESS, facts, calls);
	}

	private static Candidate failed(Arm arm, CandidateOutcome outcome, int calls) {
		return new Candidate(arm, outcome, List.of(), calls);
	}

	private static Search10Output empty(Arm arm, CandidateOutcome outcome, int calls) {
		return new Search10Output(failed(arm, outcome, calls), List.of(), List.of());
	}

	private Search10Output output(Arm arm, Parsed parsed, int calls) {
		return new Search10Output(candidate(arm, parsed.facts(), calls), parsed.conflicts(),
				parsed.officialClaims(), parsed.keywordMerges());
	}

	private CandidateOutcome envelopeFailure(ModelResponse response) {
		if (response == null) {
			return CandidateOutcome.PROVIDER_FAILURE;
		}
		if (response.body() != null && bytes(response.body()) > RESPONSE_BYTE_CAP) {
			return CandidateOutcome.RESPONSE_TOO_LARGE;
		}
		return switch (response.finishReason()) {
			case STOP -> response.body() == null || response.body().isBlank()
					? CandidateOutcome.INVALID_JSON : null;
			case MAX_TOKENS -> CandidateOutcome.OUTPUT_LIMIT;
			case OTHER -> CandidateOutcome.PROVIDER_FAILURE;
		};
	}

	private Parsed parse(String body, EvaluationCandidateProfile.Group group) {
		ModelOutputVerdict schema = this.schemaValidator.validate(
				this.profile.candidateSchema(), body);
		if (schema == ModelOutputVerdict.MALFORMED_JSON) {
			throw new ParseFailure(CandidateOutcome.INVALID_JSON);
		}
		if (schema != ModelOutputVerdict.CONFORMS) {
			throw new ParseFailure(CandidateOutcome.SCHEMA_REJECTED);
		}
		try {
			JsonNode root = this.json.readTree(body);
			List<CandidateFact> facts = new ArrayList<>();
			Set<String> exactDuplicates = new HashSet<>();
			for (JsonNode node : root.get("facts")) {
				Field field = Field.valueOf(node.get("field").stringValue());
				if (!group.allowedFields().contains(field)) {
					throw new ParseFailure(CandidateOutcome.SCHEMA_REJECTED);
				}
				String value = node.get("value").stringValue();
				List<EvidenceLocator> evidence = new ArrayList<>();
				for (JsonNode locator : node.get("evidence")) {
					evidence.add(new EvidenceLocator(locator.get("sourceId").stringValue(),
							locator.get("quote").stringValue()));
				}
				String duplicateKey = field + "\u0000" + value + "\u0000"
						+ evidence.stream()
								.map(locator -> locator.sourceId() + "\u0001" + locator.quote())
								.collect(java.util.stream.Collectors.joining("\u0002"));
				if (!exactDuplicates.add(duplicateKey)
						&& !(this.profile.isSearch10Profile() && field == Field.MENU)) {
					continue;
				}
				facts.add(new CandidateFact("parsed-" + (facts.size() + 1), field, value, evidence));
			}
			List<ConflictClaim> conflicts = new ArrayList<>();
			JsonNode conflictNodes = root.get("conflicts");
			if (conflictNodes != null) for (JsonNode node : conflictNodes) {
				Field field = Field.valueOf(node.get("field").stringValue());
				if (!group.allowedFields().contains(field))
					throw new ParseFailure(CandidateOutcome.SCHEMA_REJECTED);
				List<ConflictAlternative> alternatives = new ArrayList<>();
				for (JsonNode alternative : node.get("alternatives"))
					alternatives.add(new ConflictAlternative(alternative.get("value").stringValue(),
							new EvidenceLocator(alternative.get("sourceId").stringValue(),
									alternative.get("quote").stringValue())));
				conflicts.add(new ConflictClaim(field, node.get("subject").stringValue(),
						alternatives));
			}
			List<OfficialClaim> official = new ArrayList<>();
			JsonNode officialNodes = root.get("officialSources");
			if (officialNodes != null) for (JsonNode node : officialNodes)
				official.add(new OfficialClaim(node.get("sourceId").stringValue(),
						node.get("operatorQuote").stringValue(),
						node.get("businessRegistrationQuote").stringValue()));
			List<KeywordMerge> merges = new ArrayList<>();
			JsonNode mergeNodes = root.get("keywordMerges");
			if (mergeNodes != null) for (JsonNode node : mergeNodes) {
				if (!group.allowedFields().contains(Field.FEATURE_REVIEW))
					throw new ParseFailure(CandidateOutcome.SCHEMA_REJECTED);
				List<String> ids = new ArrayList<>();
				for (JsonNode id : node.get("inputFactIds")) ids.add(id.stringValue());
				merges.add(new KeywordMerge(node.get("outputValue").stringValue(), ids));
			}
			return new Parsed(facts, conflicts, official, merges);
		}
		catch (ParseFailure failure) {
			throw failure;
		}
		catch (RuntimeException invalid) {
			throw new ParseFailure(CandidateOutcome.SCHEMA_REJECTED);
		}
	}

	private record Parsed(List<CandidateFact> facts, List<ConflictClaim> conflicts,
			List<OfficialClaim> officialClaims, List<KeywordMerge> keywordMerges) { }

	public record Search10Output(Candidate candidate, List<ConflictClaim> conflicts,
			List<OfficialClaim> officialClaims, List<KeywordMerge> keywordMerges) {
		public Search10Output(Candidate candidate, List<ConflictClaim> conflicts, List<OfficialClaim> officialClaims) {
			this(candidate, conflicts, officialClaims, List.of());
		}
		public Search10Output {
			Objects.requireNonNull(candidate);
			conflicts = List.copyOf(conflicts);
			officialClaims = List.copyOf(officialClaims);
			keywordMerges = List.copyOf(keywordMerges);
		}
	}

	public record KeywordMerge(String outputValue, List<String> inputFactIds) {
		public KeywordMerge {
			outputValue = bounded(outputValue, "keyword output", 480, false);
			inputFactIds = List.copyOf(inputFactIds);
			require(!inputFactIds.isEmpty() && inputFactIds.size() <= MapFirstEnrichmentContract.KEYWORD_CAP,
					"keyword merge input cap exceeded");
			for (String id : inputFactIds) token(id, "keyword input ID", 96);
		}
		@Override public String toString() { return "KeywordMerge[<redacted>]"; }
	}

	public record ConflictClaim(Field field, String subject,
			List<ConflictAlternative> alternatives) {
		public ConflictClaim { alternatives = List.copyOf(alternatives); }
		@Override public String toString() { return "ConflictClaim[field=" + field + ", <redacted>]"; }
	}

	public record ConflictAlternative(String value, EvidenceLocator evidence) {
		@Override public String toString() { return "ConflictAlternative[<redacted>]"; }
	}

	public record OfficialClaim(String sourceId, String operatorQuote,
			String businessRegistrationQuote) {
		@Override public String toString() { return "OfficialClaim[<redacted>]"; }
	}

	@FunctionalInterface
	public interface CandidateModel {
		ModelResponse invoke(Invocation invocation);
	}

	public record Invocation(String modelId, EvaluationCandidateProfile.Group group,
			String systemInstruction, String responseSchema, String inputText,
			String wireRequestBody, int requestBytes) {
		public Invocation {
			Objects.requireNonNull(modelId, "modelId");
			Objects.requireNonNull(group, "group");
			Objects.requireNonNull(systemInstruction, "systemInstruction");
			Objects.requireNonNull(responseSchema, "responseSchema");
			Objects.requireNonNull(inputText, "inputText");
			Objects.requireNonNull(wireRequestBody, "wireRequestBody");
			require(requestBytes == bytes(wireRequestBody), "request byte count is not exact");
		}

		@Override
		public String toString() {
			return "Invocation[modelId=" + this.modelId + ", group=" + this.group
					+ ", payload=<redacted>, requestBytes=" + this.requestBytes + "]";
		}
	}

	public record ModelResponse(FinishReason finishReason, String body) {
		public ModelResponse {
			Objects.requireNonNull(finishReason, "finishReason");
		}

		@Override
		public String toString() {
			return "ModelResponse[finishReason=" + this.finishReason + ", body=<redacted>]";
		}
	}

	public static final class TransportFailure extends RuntimeException {
		private final CandidateOutcome outcome;

		public TransportFailure(CandidateOutcome outcome) {
			super("candidate transport failed");
			require(outcome == CandidateOutcome.INPUT_LIMIT
					|| outcome == CandidateOutcome.RESPONSE_TOO_LARGE
					|| outcome == CandidateOutcome.TIMEOUT
					|| outcome == CandidateOutcome.PROVIDER_FAILURE,
					"invalid transport failure outcome");
			this.outcome = outcome;
		}

		CandidateOutcome outcome() { return this.outcome; }
	}

	private static final class ParseFailure extends RuntimeException {
		private final CandidateOutcome outcome;

		private ParseFailure(CandidateOutcome outcome) { this.outcome = outcome; }
		private CandidateOutcome outcome() { return this.outcome; }
	}
}
