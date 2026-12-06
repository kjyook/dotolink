package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.pinpop.modelinference.application.port.out.ModelOutputVerdict;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** One-shot Judge adapter: no retry, output recovery, JSON repair, or provider fallback. */
public final class EvaluationJudgeAdapter {
	public static final String PARSER_VERSION = "judge-parser.v3";

	private final EvaluationJudgeProfile profile;
	private final NetworkntModelOutputSchemaValidator schemaValidator;
	private final ObjectMapper json;

	public EvaluationJudgeAdapter() {
		this(new EvaluationJudgeProfile(), new NetworkntModelOutputSchemaValidator(),
				JsonMapper.builder().build());
	}

	EvaluationJudgeAdapter(EvaluationJudgeProfile profile,
			NetworkntModelOutputSchemaValidator schemaValidator, ObjectMapper json) {
		this.profile = Objects.requireNonNull(profile, "profile");
		this.schemaValidator = Objects.requireNonNull(schemaValidator, "schemaValidator");
		this.json = Objects.requireNonNull(json, "json");
	}

	public JudgeRun run(EvaluationJudgePacketFactory.Preparation preparation, JudgeModel model) {
		Objects.requireNonNull(preparation, "preparation");
		Objects.requireNonNull(model, "model");
		if (!preparation.ready()) {
			return new JudgeRun(JudgeOutcome.EVIDENCE_UNAVAILABLE, null, 0);
		}
		EvaluationJudgeProfile.PreparedJudge prepared = this.profile.prepare(preparation.packet());
		if (!prepared.withinCaps()) {
			return new JudgeRun(JudgeOutcome.INPUT_LIMIT, null, 0);
		}
		JudgeResponse response;
		try {
			response = model.invoke(new Invocation(EvaluationJudgeProfile.MODEL_ID,
					this.profile.artifacts().judgeSystem(), this.profile.artifacts().judgeSchema(),
					prepared.packet().inputText(), prepared.wireRequestBody(),
					prepared.requestBytes()));
		}
		catch (TransportFailure failure) {
			return new JudgeRun(failure.outcome(), null, 1);
		}
		catch (RuntimeException failure) {
			return new JudgeRun(JudgeOutcome.PROVIDER_FAILURE, null, 1);
		}
		if (response == null) {
			return new JudgeRun(JudgeOutcome.PROVIDER_FAILURE, null, 1);
		}
		if (response.body() != null && bytes(response.body()) > RESPONSE_BYTE_CAP) {
			return new JudgeRun(JudgeOutcome.RESPONSE_TOO_LARGE, null, 1);
		}
		if (response.finishReason() == FinishReason.MAX_TOKENS) {
			return new JudgeRun(JudgeOutcome.OUTPUT_LIMIT, null, 1);
		}
		if (response.finishReason() != FinishReason.STOP
				|| response.body() == null || response.body().isBlank()) {
			return new JudgeRun(JudgeOutcome.PROVIDER_FAILURE, null, 1);
		}
		try {
			return new JudgeRun(JudgeOutcome.SUCCESS,
					parse(response.body(), prepared.packet()), 1);
		}
		catch (ParseFailure failure) {
			return new JudgeRun(failure.outcome(), null, 1);
		}
	}

	private JudgeDecision parse(String body, EvaluationJudgePacketFactory.JudgePacket packet) {
		ModelOutputVerdict schema = this.schemaValidator.validate(
				this.profile.artifacts().judgeSchema(), body);
		if (schema == ModelOutputVerdict.MALFORMED_JSON) {
			throw new ParseFailure(JudgeOutcome.INVALID_JSON);
		}
		if (schema != ModelOutputVerdict.CONFORMS) {
			throw new ParseFailure(JudgeOutcome.SCHEMA_REJECTED);
		}
		try {
			JsonNode root = this.json.readTree(body);
			List<ReferenceFact> references = new ArrayList<>();
			Set<String> referenceIds = new LinkedHashSet<>();
			Map<String, Field> referenceFields = new LinkedHashMap<>();
			for (JsonNode value : root.get("referenceFacts")) {
				String referenceId = value.get("referenceFactId").stringValue();
				if (!referenceIds.add(referenceId)) {
					throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
				}
				Field referenceField = Field.valueOf(value.get("field").stringValue());
				referenceFields.put(referenceId, referenceField);
				Set<String> sourceIds = new LinkedHashSet<>();
				for (JsonNode source : value.get("sourceIds")) {
					String sourceId = source.stringValue();
					if (!packet.evidenceIds().contains(sourceId) || !sourceIds.add(sourceId)) {
						throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
					}
				}
				references.add(new ReferenceFact(referenceId,
						referenceField,
						value.get("statement").stringValue(), sourceIds));
			}

			List<CandidateVerdict> verdicts = new ArrayList<>();
			Set<String> judgedFacts = new HashSet<>();
			for (JsonNode value : root.get("candidateVerdicts")) {
				String candidateId = value.get("candidateId").stringValue();
				String factId = value.get("candidateFactId").stringValue();
				Map<String, Field> allowedFacts =
						packet.factFieldsByCandidate().get(candidateId);
				Field candidateField = allowedFacts == null ? null : allowedFacts.get(factId);
				if (candidateField == null
						|| !judgedFacts.add(candidateId + "\u0000" + factId)) {
					throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
				}
				JsonNode referenceNode = value.get("referenceFactId");
				String referenceId = referenceNode == null || referenceNode.isNull()
						? null : referenceNode.stringValue();
				if (referenceId != null && !referenceIds.contains(referenceId)) {
					throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
				}
				Verdict verdict = Verdict.valueOf(value.get("verdict").stringValue());
				if (referenceId != null
						&& referenceFields.get(referenceId) != candidateField) {
					throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
				}
				if ((verdict == Verdict.SUPPORTED || verdict == Verdict.CONTRADICTED)
						&& referenceId == null) {
					throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
				}
				verdicts.add(new CandidateVerdict(candidateId, factId, referenceId, verdict,
						value.get("reason").stringValue()));
			}
			Set<String> expectedFacts = new HashSet<>();
			packet.factIdsByCandidate().forEach((candidateId, facts) -> facts.forEach(
					factId -> expectedFacts.add(candidateId + "\u0000" + factId)));
			if (!judgedFacts.equals(expectedFacts)) {
				throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
			}
			return new JudgeDecision(references, verdicts);
		}
		catch (ParseFailure failure) {
			throw failure;
		}
		catch (RuntimeException invalid) {
			throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
		}
	}

	@FunctionalInterface
	public interface JudgeModel {
		JudgeResponse invoke(Invocation invocation);
	}

	public record Invocation(String modelId, String systemInstruction, String responseSchema,
			String inputText, String wireRequestBody, int requestBytes) {
		public Invocation {
			Objects.requireNonNull(modelId, "modelId");
			Objects.requireNonNull(systemInstruction, "systemInstruction");
			Objects.requireNonNull(responseSchema, "responseSchema");
			Objects.requireNonNull(inputText, "inputText");
			Objects.requireNonNull(wireRequestBody, "wireRequestBody");
			require(requestBytes == bytes(wireRequestBody), "request byte count is not exact");
		}

		@Override
		public String toString() {
			return "JudgeInvocation[modelId=" + this.modelId
					+ ", payload=<redacted>, requestBytes=" + this.requestBytes + "]";
		}
	}

	public record JudgeResponse(FinishReason finishReason, String body) {
		public JudgeResponse {
			Objects.requireNonNull(finishReason, "finishReason");
		}

		@Override
		public String toString() {
			return "JudgeResponse[finishReason=" + this.finishReason + ", body=<redacted>]";
		}
	}

	public static final class TransportFailure extends RuntimeException {
		private final JudgeOutcome outcome;

		public TransportFailure(JudgeOutcome outcome) {
			super("Judge transport failed");
			require(outcome == JudgeOutcome.INPUT_LIMIT
					|| outcome == JudgeOutcome.RESPONSE_TOO_LARGE
					|| outcome == JudgeOutcome.TIMEOUT
					|| outcome == JudgeOutcome.PROVIDER_FAILURE,
					"invalid Judge transport outcome");
			this.outcome = outcome;
		}

		JudgeOutcome outcome() { return this.outcome; }
	}

	private static final class ParseFailure extends RuntimeException {
		private final JudgeOutcome outcome;

		private ParseFailure(JudgeOutcome outcome) { this.outcome = outcome; }
		private JudgeOutcome outcome() { return this.outcome; }
	}
}
