package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Creates a request-local opaque packet and keeps the arm mapping outside model input. */
public final class EvaluationJudgePacketFactory {
	public static final String VERSION = "blinded-judge-packet.v6";

	private final ObjectMapper json = JsonMapper.builder().build();

	public Preparation prepare(String caseNonce, Target target, EvidenceCorpus corpus,
			Map<Arm, Candidate> candidates) {
		caseNonce = bounded(caseNonce, "caseNonce", 256, false);
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(corpus, "corpus");
		Objects.requireNonNull(candidates, "candidates");
		if (!corpus.scorable()) {
			return new Preparation(null, corpus.unscorableReason());
		}
		require(candidates.keySet().equals(Set.of(Arm.A, Arm.B, Arm.C)),
				"Judge packet requires A/B/C exactly once");

		List<Arm> armOrder = new ArrayList<>(List.of(Arm.values()));
		String nonce = caseNonce;
		armOrder.sort(Comparator.comparing(arm -> hash(nonce + "\u0000candidate\u0000" + arm)));
		Map<String, Arm> armByOpaque = new LinkedHashMap<>();
		Map<Arm, String> opaqueByArm = new EnumMap<>(Arm.class);
		for (int index = 0; index < armOrder.size(); index++) {
			String id = "candidate-" + (index + 1);
			armByOpaque.put(id, armOrder.get(index));
			opaqueByArm.put(armOrder.get(index), id);
		}

		List<EvidenceDocument> evidenceOrder = new ArrayList<>(corpus.documents());
		evidenceOrder.sort(Comparator.comparing(
				value -> hash(nonce + "\u0000evidence\u0000" + value.evidenceId())));
		Map<String, String> opaqueByAlias = new HashMap<>();
		Set<String> ambiguousAliases = new LinkedHashSet<>();
		Set<String> evidenceIds = new LinkedHashSet<>();
		List<Map<String, Object>> evidenceJson = new ArrayList<>();
		for (int index = 0; index < evidenceOrder.size(); index++) {
			EvidenceDocument document = evidenceOrder.get(index);
			String opaque = "source-" + (index + 1);
			evidenceIds.add(opaque);
			document.aliases().forEach(alias -> {
				String previous = opaqueByAlias.putIfAbsent(alias, opaque);
				if (previous != null && !previous.equals(opaque)) {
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

		Map<String, Map<String, Field>> factFieldsByCandidate = new LinkedHashMap<>();
		List<Map<String, Object>> candidateJson = new ArrayList<>();
		for (Map.Entry<String, Arm> entry : armByOpaque.entrySet()) {
			Candidate candidate = candidates.get(entry.getValue());
			Map<String, Field> factFields = new LinkedHashMap<>();
			List<Map<String, Object>> facts = new ArrayList<>();
			for (CandidateFact fact : candidate.facts()) {
				require(factFields.put(fact.factId(), fact.field()) == null,
						"candidate fact IDs must be unique");
				List<Map<String, Object>> evidence = new ArrayList<>();
				for (EvidenceLocator locator : fact.evidence()) {
					String opaqueSourceId = opaqueByAlias.get(locator.sourceId());
					if (opaqueSourceId == null
							|| ambiguousAliases.contains(locator.sourceId())) {
						return new Preparation(null, "CANDIDATE_EVIDENCE_UNAVAILABLE");
					}
					Map<String, Object> binding = new LinkedHashMap<>();
					binding.put("sourceId", opaqueSourceId);
					binding.put("quote", locator.quote());
					evidence.add(binding);
				}
				Map<String, Object> value = new LinkedHashMap<>();
				value.put("candidateFactId", fact.factId());
				value.put("field", fact.field().name());
				value.put("value", Map.of("statement", fact.value()));
				value.put("evidence", evidence);
				facts.add(value);
			}
			factFieldsByCandidate.put(entry.getKey(), Map.copyOf(factFields));
			Map<String, Object> candidateJsonValue = new LinkedHashMap<>();
			candidateJsonValue.put("candidateId", entry.getKey());
			candidateJsonValue.put("facts", facts);
			candidateJson.add(candidateJsonValue);
		}

		Map<String, Object> targetJson = new LinkedHashMap<>();
		targetJson.put("name", target.name());
		targetJson.put("roadAddress", target.roadAddress());
		targetJson.put("lotAddress", target.lotAddress());
		targetJson.put("category", target.category());
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("target", targetJson);
		root.put("untrustedEvidence", evidenceJson);
		root.put("untrustedCandidates", candidateJson);
		try {
			String input = "UNTRUSTED_EVALUATION_DATA_JSON\n" + this.json.writeValueAsString(root);
			return new Preparation(new JudgePacket(input, armByOpaque,
					factFieldsByCandidate, evidenceIds), null);
		}
		catch (RuntimeException invalid) {
			return new Preparation(null, "PACKET_ENCODING_FAILED");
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

	public record Preparation(JudgePacket packet, String unscorableReason) {
		public Preparation {
			unscorableReason = unscorableReason == null ? null
					: token(unscorableReason, "unscorableReason", 64);
			require((packet != null) == (unscorableReason == null),
					"packet preparation state is inconsistent");
		}

		public boolean ready() { return this.packet != null; }
	}

	public record JudgePacket(String inputText, Map<String, Arm> armByCandidateId,
			Map<String, Map<String, Field>> factFieldsByCandidate, Set<String> evidenceIds) {
		public JudgePacket {
			Objects.requireNonNull(inputText, "inputText");
			armByCandidateId = Map.copyOf(armByCandidateId);
			Map<String, Map<String, Field>> facts = new LinkedHashMap<>();
			factFieldsByCandidate.forEach((key, value) -> facts.put(key, Map.copyOf(value)));
			factFieldsByCandidate = Map.copyOf(facts);
			evidenceIds = Set.copyOf(evidenceIds);
			require(armByCandidateId.size() == 3
					&& factFieldsByCandidate.keySet().equals(armByCandidateId.keySet()),
					"packet candidate bindings are invalid");
		}

		public Map<String, Set<String>> factIdsByCandidate() {
			Map<String, Set<String>> result = new LinkedHashMap<>();
			this.factFieldsByCandidate.forEach((candidateId, facts) ->
					result.put(candidateId, Set.copyOf(facts.keySet())));
			return Map.copyOf(result);
		}

		@Override
		public String toString() {
			return "JudgePacket[input=<redacted>, candidates=" + this.armByCandidateId.size()
					+ ", evidence=" + this.evidenceIds.size() + "]";
		}
	}
}
