package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.pinpop.modelinference.application.port.out.ModelOutputVerdict;
import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** One blinded candidate, one Pro-family Judge call, no retry/repair/fallback. */
public final class Search10SingleCandidateJudge {

	public static final String VERSION = "search10-single-candidate-judge.v1";
	public static final String PACKET_VERSION = "search10-single-candidate-packet.v1";
	public static final String WIRE_REQUEST_VERSION = "search10-single-judge-wire.v1";
	public static final String MODEL_ID = "gemini-3.1-pro-preview";
	public static final int MAX_OUTPUT_TOKENS = GeminiProtocol.MAX_OUTPUT_TOKENS;
	private static final String CANDIDATE_ID = "candidate-1";

	private final Search10ArtifactBundle artifacts;
	private final NetworkntModelOutputSchemaValidator schemaValidator;
	private final ObjectMapper json;

	public Search10SingleCandidateJudge() {
		this(Search10ArtifactBundle.load(), new NetworkntModelOutputSchemaValidator(),
				JsonMapper.builder().build());
	}

	Search10SingleCandidateJudge(Search10ArtifactBundle artifacts,
			NetworkntModelOutputSchemaValidator schemaValidator, ObjectMapper json) {
		this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
		this.schemaValidator = Objects.requireNonNull(schemaValidator, "schemaValidator");
		this.json = Objects.requireNonNull(json, "json");
		require(this.schemaValidator.isEnforceable(this.artifacts.singleJudgeSchema()),
				"single-candidate Judge schema is not enforceable");
	}

	public Preparation prepare(String caseNonce, Target target, EvidenceCorpus corpus,
			Candidate candidate) {
		caseNonce = bounded(caseNonce, "caseNonce", 256, false);
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(corpus, "corpus");
		Objects.requireNonNull(candidate, "candidate");
		require(candidate.arm() == Arm.B || candidate.arm() == Arm.C,
				"single Search10 candidate must use a Flash candidate arm");
		if (!corpus.scorable()) {
			return new Preparation(null, corpus.unscorableReason());
		}
		if (candidate.outcome() != CandidateOutcome.SUCCESS
				&& candidate.outcome() != CandidateOutcome.PARTIAL
				&& candidate.outcome() != CandidateOutcome.NO_FACTS) {
			return new Preparation(null, "CANDIDATE_" + candidate.outcome().name());
		}

		String nonce = caseNonce;
		List<EvidenceDocument> evidenceOrder = new ArrayList<>(corpus.documents());
		evidenceOrder.sort(Comparator.comparing(
				value -> hash(nonce + "\u0000evidence\u0000" + value.evidenceId())));
		Map<String, EvidenceBinding> byAlias = new HashMap<>();
		Set<String> ambiguousAliases = new HashSet<>();
		Set<String> evidenceIds = new LinkedHashSet<>();
		List<Map<String, Object>> evidenceJson = new ArrayList<>();
		for (int index = 0; index < evidenceOrder.size(); index++) {
			EvidenceDocument document = evidenceOrder.get(index);
			String opaque = "source-" + (index + 1);
			evidenceIds.add(opaque);
			EvidenceBinding binding = new EvidenceBinding(opaque, document);
			document.aliases().forEach(alias -> {
				EvidenceBinding previous = byAlias.putIfAbsent(alias, binding);
				if (previous != null && !previous.opaqueId().equals(opaque)) {
					ambiguousAliases.add(alias);
				}
			});
			Map<String, Object> value = new LinkedHashMap<>();
			value.put("sourceId", opaque);
			value.put("title", document.title());
			value.put("publishedDate", document.publishedDate());
			value.put("text", document.text());
			evidenceJson.add(value);
		}

		Map<String, Field> factFields = new LinkedHashMap<>();
		List<Map<String, Object>> facts = new ArrayList<>();
		for (CandidateFact fact : candidate.facts()) {
			if (factFields.put(fact.factId(), fact.field()) != null) {
				return new Preparation(null, "DUPLICATE_CANDIDATE_FACT_ID");
			}
			List<Map<String, Object>> evidence = new ArrayList<>();
			for (EvidenceLocator locator : fact.evidence()) {
				EvidenceBinding binding = byAlias.get(locator.sourceId());
				if (binding == null || ambiguousAliases.contains(locator.sourceId())) {
					return new Preparation(null, "CANDIDATE_EVIDENCE_UNAVAILABLE");
				}
				if (locator.quote() == null || locator.quote().isBlank()
						|| !binding.contains(locator.quote())) {
					return new Preparation(null, "CANDIDATE_QUOTE_INVALID");
				}
				Map<String, Object> locatorJson = new LinkedHashMap<>();
				locatorJson.put("sourceId", binding.opaqueId());
				locatorJson.put("quote", locator.quote());
				evidence.add(locatorJson);
			}
			Map<String, Object> value = new LinkedHashMap<>();
			value.put("candidateFactId", fact.factId());
			value.put("field", fact.field().name());
			value.put("value", Map.of("statement", fact.value()));
			value.put("evidence", evidence);
			facts.add(value);
		}

		Map<String, Object> candidateJson = new LinkedHashMap<>();
		candidateJson.put("candidateId", CANDIDATE_ID);
		candidateJson.put("facts", facts);
		Map<String, Object> targetJson = new LinkedHashMap<>();
		targetJson.put("name", target.name());
		targetJson.put("roadAddress", target.roadAddress());
		targetJson.put("lotAddress", target.lotAddress());
		targetJson.put("category", target.category());
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("target", targetJson);
		root.put("untrustedEvidence", evidenceJson);
		root.put("untrustedCandidates", List.of(candidateJson));
		try {
			String input = "UNTRUSTED_EVALUATION_DATA_JSON\n"
					+ this.json.writeValueAsString(root);
			return new Preparation(new Packet(input, factFields, evidenceIds,
					candidateDigest(candidate), hash(input)), null);
		}
		catch (RuntimeException invalid) {
			return new Preparation(null, "PACKET_ENCODING_FAILED");
		}
	}

	public BoundJudgeRun run(Preparation preparation, JudgeModel model) {
		Objects.requireNonNull(preparation, "preparation");
		Objects.requireNonNull(model, "model");
		if (!preparation.ready()) {
			return boundRun(preparation, JudgeOutcome.EVIDENCE_UNAVAILABLE, null, 0);
		}
		PreparedRequest request = prepareRequest(preparation.packet());
		if (!request.withinCaps()) {
			return boundRun(preparation, JudgeOutcome.INPUT_LIMIT, null, 0);
		}
		JudgeResponse response;
		try {
			response = model.invoke(new Invocation(MODEL_ID,
					this.artifacts.singleJudgeSystem(), this.artifacts.singleJudgeSchema(),
					request.packet().inputText(), request.wireRequestBody(),
					request.requestBytes()));
		}
		catch (TransportFailure failure) {
			return boundRun(preparation, failure.outcome(), null, 1);
		}
		catch (RuntimeException failure) {
			return boundRun(preparation, JudgeOutcome.PROVIDER_FAILURE, null, 1);
		}
		if (response == null) {
			return boundRun(preparation, JudgeOutcome.PROVIDER_FAILURE, null, 1);
		}
		if (response.body() != null && bytes(response.body()) > RESPONSE_BYTE_CAP) {
			return boundRun(preparation, JudgeOutcome.RESPONSE_TOO_LARGE, null, 1);
		}
		if (response.finishReason() == FinishReason.MAX_TOKENS) {
			return boundRun(preparation, JudgeOutcome.OUTPUT_LIMIT, null, 1);
		}
		if (response.finishReason() != FinishReason.STOP
				|| response.body() == null || response.body().isBlank()) {
			return boundRun(preparation, JudgeOutcome.PROVIDER_FAILURE, null, 1);
		}
		try {
			return boundRun(preparation, JudgeOutcome.SUCCESS,
					parse(response.body(), preparation.packet()), 1);
		}
		catch (ParseFailure failure) {
			return boundRun(preparation, failure.outcome(), null, 1);
		}
	}

	public Score score(Candidate candidate, Preparation preparation, BoundJudgeRun run) {
		Objects.requireNonNull(candidate, "candidate");
		Objects.requireNonNull(preparation, "preparation");
		Objects.requireNonNull(run, "run");
		if (!preparation.ready()) {
			return unscorable(preparation.unscorableReason());
		}
		if (!preparation.packet().packetDigest().equals(run.packetDigest())) {
			return unscorable("JUDGE_PACKET_MISMATCH");
		}
		Map<String, Field> candidateFields = new LinkedHashMap<>();
		for (CandidateFact fact : candidate.facts()) {
			if (candidateFields.put(fact.factId(), fact.field()) != null) {
				return unscorable("CANDIDATE_PACKET_MISMATCH");
			}
		}
		if (!candidateFields.equals(preparation.packet().factFields())) {
			return unscorable("CANDIDATE_PACKET_MISMATCH");
		}
		if (!candidateDigest(candidate).equals(preparation.packet().candidateDigest())) {
			return unscorable("CANDIDATE_PACKET_MISMATCH");
		}
		if (run.outcome() != JudgeOutcome.SUCCESS) {
			return unscorable("JUDGE_" + run.outcome().name());
		}
		if (candidate.outcome() != CandidateOutcome.SUCCESS
				&& candidate.outcome() != CandidateOutcome.PARTIAL
				&& candidate.outcome() != CandidateOutcome.NO_FACTS) {
			return unscorable("CANDIDATE_" + candidate.outcome().name());
		}
		if (run.decision().referenceFacts().isEmpty()) {
			return unscorable("NO_REFERENCE_FACTS");
		}
		List<CandidateVerdict> verdicts = run.decision().verdicts();
		long supported = verdicts.stream()
				.filter(value -> value.verdict() == Verdict.SUPPORTED).count();
		Set<String> covered = new HashSet<>();
		verdicts.stream().filter(value -> value.verdict() == Verdict.SUPPORTED)
				.map(CandidateVerdict::referenceFactId).filter(Objects::nonNull)
				.forEach(covered::add);
		return new Score(true, supported > 0,
				new Fraction(supported, verdicts.size()),
				new Fraction(covered.size(), run.decision().referenceFacts().size()), null);
	}

	public Search10ArtifactBundle artifacts() { return this.artifacts; }

	private PreparedRequest prepareRequest(Packet packet) {
		int inputBytes = bytes(packet.inputText());
		String wire;
		try {
			Map<String, Object> generation = new LinkedHashMap<>();
			generation.put("maxOutputTokens", MAX_OUTPUT_TOKENS);
			generation.put("thinkingConfig", Map.of("thinkingLevel", "HIGH"));
			generation.put("responseMimeType", "application/json");
			generation.put("responseJsonSchema",
					this.json.readTree(this.artifacts.singleJudgeSchema()));
			Map<String, Object> body = new LinkedHashMap<>();
			body.put("store", false);
			body.put("systemInstruction", Map.of("parts",
					List.of(Map.of("text", this.artifacts.singleJudgeSystem()))));
			body.put("contents", List.of(Map.of("role", "user", "parts",
					List.of(Map.of("text", packet.inputText())))));
			body.put("generationConfig", generation);
			wire = this.json.writeValueAsString(body);
		}
		catch (RuntimeException invalid) {
			throw new IllegalArgumentException("cannot encode single-candidate Judge request",
					invalid);
		}
		int requestBytes = bytes(wire);
		return new PreparedRequest(packet, wire, inputBytes, requestBytes,
				inputBytes <= INPUT_BYTE_CAP && requestBytes <= REQUEST_BYTE_CAP);
	}

	private JudgeDecision parse(String body, Packet packet) {
		ModelOutputVerdict schema = this.schemaValidator.validate(
				this.artifacts.singleJudgeSchema(), body);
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
			Map<String, Field> referenceFields = new HashMap<>();
			for (JsonNode value : root.get("referenceFacts")) {
				String referenceId = value.get("referenceFactId").stringValue();
				if (!referenceIds.add(referenceId)) {
					throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
				}
				Field field = Field.valueOf(value.get("field").stringValue());
				referenceFields.put(referenceId, field);
				Set<String> sources = new LinkedHashSet<>();
				for (JsonNode source : value.get("sourceIds")) {
					String sourceId = source.stringValue();
					if (!packet.evidenceIds().contains(sourceId) || !sources.add(sourceId)) {
						throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
					}
				}
				references.add(new ReferenceFact(referenceId, field,
						value.get("statement").stringValue(), sources));
			}

			List<CandidateVerdict> verdicts = new ArrayList<>();
			Set<String> judgedFacts = new HashSet<>();
			for (JsonNode value : root.get("candidateVerdicts")) {
				if (!CANDIDATE_ID.equals(value.get("candidateId").stringValue())) {
					throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
				}
				String factId = value.get("candidateFactId").stringValue();
				Field candidateField = packet.factFields().get(factId);
				if (candidateField == null || !judgedFacts.add(factId)) {
					throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
				}
				JsonNode referenceNode = value.get("referenceFactId");
				String referenceId = referenceNode == null || referenceNode.isNull()
						? null : referenceNode.stringValue();
				if (referenceId != null && !referenceIds.contains(referenceId)) {
					throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
				}
				Verdict verdict = Verdict.valueOf(value.get("verdict").stringValue());
				if (referenceId != null && referenceFields.get(referenceId) != candidateField) {
					throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
				}
				if ((verdict == Verdict.SUPPORTED || verdict == Verdict.CONTRADICTED)
						&& referenceId == null) {
					throw new ParseFailure(JudgeOutcome.CONTRACT_REJECTED);
				}
				verdicts.add(new CandidateVerdict(CANDIDATE_ID, factId, referenceId,
						verdict, value.get("reason").stringValue()));
			}
			if (!judgedFacts.equals(packet.factFields().keySet())) {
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

	private static String hash(String value) {
		try {
			return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(value.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	private static String candidateDigest(Candidate candidate) {
		StringBuilder canonical = new StringBuilder();
		appendDigestPart(canonical, candidate.arm().name());
		appendDigestPart(canonical, candidate.outcome().name());
		appendDigestPart(canonical, Integer.toString(candidate.modelCalls()));
		appendDigestPart(canonical, Integer.toString(candidate.facts().size()));
		for (CandidateFact fact : candidate.facts()) {
			appendDigestPart(canonical, fact.factId());
			appendDigestPart(canonical, fact.field().name());
			appendDigestPart(canonical, fact.value());
			appendDigestPart(canonical, Integer.toString(fact.evidence().size()));
			for (EvidenceLocator locator : fact.evidence()) {
				appendDigestPart(canonical, locator.sourceId());
				appendDigestPart(canonical, locator.quote());
			}
		}
		return hash(canonical.toString());
	}

	private static void appendDigestPart(StringBuilder canonical, String value) {
		if (value == null) {
			canonical.append("-1:");
		}
		else {
			canonical.append(value.getBytes(StandardCharsets.UTF_8).length)
					.append(':').append(value);
		}
		canonical.append(';');
	}

	private static Score unscorable(String reason) {
		return new Score(false, false, new Fraction(0, 0), new Fraction(0, 0), reason);
	}

	private static BoundJudgeRun boundRun(Preparation preparation, JudgeOutcome outcome,
			JudgeDecision decision, int modelCalls) {
		String packetDigest = preparation.ready()
				? preparation.packet().packetDigest() : null;
		return new BoundJudgeRun(new JudgeRun(outcome, decision, modelCalls), packetDigest);
	}

	private record EvidenceBinding(String opaqueId, EvidenceDocument document) {
		private boolean contains(String quote) {
			return EvidenceQuoteMatcher.contains(this.document.title(), quote)
					|| EvidenceQuoteMatcher.contains(this.document.text(), quote);
		}
	}

	public record Preparation(Packet packet, String unscorableReason) {
		public Preparation {
			unscorableReason = unscorableReason == null ? null
					: token(unscorableReason, "unscorableReason", 96);
			require((packet != null) == (unscorableReason == null),
					"single-candidate preparation state is inconsistent");
		}

		public boolean ready() { return this.packet != null; }
	}

	public record Packet(String inputText, Map<String, Field> factFields,
			Set<String> evidenceIds, String candidateDigest, String packetDigest) {
		public Packet {
			Objects.requireNonNull(inputText, "inputText");
			factFields = Map.copyOf(Objects.requireNonNull(factFields, "factFields"));
			evidenceIds = Set.copyOf(Objects.requireNonNull(evidenceIds, "evidenceIds"));
			require(candidateDigest != null && candidateDigest.matches("[0-9a-f]{64}"),
					"candidateDigest must be a SHA-256 hex digest");
			require(packetDigest != null && packetDigest.matches("[0-9a-f]{64}"),
					"packetDigest must be a SHA-256 hex digest");
		}

		@Override
		public String toString() {
			return "SingleCandidateJudgePacket[input=<redacted>, facts="
					+ this.factFields.size() + ", evidence=" + this.evidenceIds.size() + "]";
		}
	}

	public record BoundJudgeRun(JudgeRun result, String packetDigest) {
		public BoundJudgeRun {
			Objects.requireNonNull(result, "result");
			require(packetDigest == null || packetDigest.matches("[0-9a-f]{64}"),
					"packetDigest must be null or a SHA-256 hex digest");
		}

		public JudgeOutcome outcome() { return this.result.outcome(); }

		public JudgeDecision decision() { return this.result.decision(); }

		public int modelCalls() { return this.result.modelCalls(); }

		@Override
		public String toString() {
			return "BoundSingleCandidateJudgeRun[outcome=" + outcome()
					+ ", packet=<bound>, modelCalls=" + modelCalls() + "]";
		}
	}

	private record PreparedRequest(Packet packet, String wireRequestBody, int inputBytes,
			int requestBytes, boolean withinCaps) {
		private PreparedRequest {
			Objects.requireNonNull(packet, "packet");
			Objects.requireNonNull(wireRequestBody, "wireRequestBody");
			require(inputBytes == bytes(packet.inputText()), "Judge input byte count is not exact");
			require(requestBytes == bytes(wireRequestBody),
					"Judge request byte count is not exact");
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
			require(requestBytes == bytes(wireRequestBody),
					"Judge request byte count is not exact");
		}

		@Override
		public String toString() {
			return "SingleCandidateJudgeInvocation[modelId=" + this.modelId
					+ ", payload=<redacted>, requestBytes=" + this.requestBytes + "]";
		}
	}

	public record JudgeResponse(FinishReason finishReason, String body) {
		public JudgeResponse {
			Objects.requireNonNull(finishReason, "finishReason");
		}

		@Override
		public String toString() {
			return "SingleCandidateJudgeResponse[finishReason=" + this.finishReason
					+ ", body=<redacted>]";
		}
	}

	public record Score(boolean scorable, boolean usable, Fraction precision,
			Fraction coverage, String unscorableReason) {
		public Score {
			Objects.requireNonNull(precision, "precision");
			Objects.requireNonNull(coverage, "coverage");
			unscorableReason = unscorableReason == null ? null
					: token(unscorableReason, "unscorableReason", 96);
			require(scorable == (unscorableReason == null),
					"single-candidate score state is inconsistent");
			require(scorable || !usable, "unscorable candidate cannot be usable");
		}
	}

	public static final class TransportFailure extends RuntimeException {
		private final JudgeOutcome outcome;

		public TransportFailure(JudgeOutcome outcome) {
			super("single-candidate Judge transport failed");
			require(outcome == JudgeOutcome.INPUT_LIMIT
					|| outcome == JudgeOutcome.RESPONSE_TOO_LARGE
					|| outcome == JudgeOutcome.TIMEOUT
					|| outcome == JudgeOutcome.PROVIDER_FAILURE,
					"invalid single-candidate Judge transport outcome");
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
