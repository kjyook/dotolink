package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter.KeywordMerge;

/** Whole-field supplementation and evidence-preserving keyword integration, not semantic scoring. */
public final class MapFirstEnrichmentContract {
	public static final String VERSION = "map-first-enrichment.v2";
	public static final String SEARCH_VERSION = "map-first-search-request.v1";
	public static final int KEYWORD_CAP = 16;
	public static final Set<Field> OBJECTIVE_FIELDS = Set.of(Field.MENU, Field.PRICE,
			Field.PARKING, Field.BUSINESS_HOURS);
	private MapFirstEnrichmentContract() { }
	public enum Stage { MAP, WEB }
	public enum DiagnosticStatus { MATCHED, DIFFERENT, RESPONSE_QUERY_MISSING }

	public static MechanicalValidation validateMap(KakaoMapEvidence.Capture capture, Candidate candidate) {
		Objects.requireNonNull(capture); Objects.requireNonNull(candidate);
		if (!successful(candidate)) return new MechanicalValidation(candidate, List.of());
		List<CandidateFact> accepted = new ArrayList<>();
		List<MechanicalRejection> rejected = new ArrayList<>();
		int keywords = 0;
		for (CandidateFact fact : candidate.facts()) {
			boolean valid = fact.evidence().stream().allMatch(locator -> capture.supports(fact.field(), locator));
			if (fact.field() == Field.FEATURE_REVIEW && (++keywords > KEYWORD_CAP || fact.value().length() > 120))
				valid = false;
			if (valid) accepted.add(new CandidateFact("map-" + fact.factId(), fact.field(), fact.value(), fact.evidence()));
			else rejected.add(new MechanicalRejection(fact.factId(), "MAP_BLOCK_EVIDENCE_REJECTED"));
		}
		CandidateOutcome outcome = rejected.isEmpty() ? accepted.isEmpty() ? CandidateOutcome.NO_FACTS
				: candidate.outcome() : accepted.isEmpty() ? CandidateOutcome.MECHANICAL_REJECTION : CandidateOutcome.PARTIAL;
		return new MechanicalValidation(new Candidate(candidate.arm(), outcome, accepted,
				candidate.modelCalls()), rejected);
	}

	/** A populated field is not necessarily complete or correct; this is only the supplement mask. */
	public static Set<Field> missingFields(Candidate mechanicallyValidatedMap) {
		EnumSet<Field> missing = EnumSet.copyOf(OBJECTIVE_FIELDS);
		for (CandidateFact fact : mechanicallyValidatedMap.facts()) missing.remove(fact.field());
		return Set.copyOf(missing);
	}

	public static Context mapContext(KakaoMapEvidence.Capture capture) {
		return new Context(Stage.MAP, OBJECTIVE_FIELDS, List.of(), capture);
	}
	public static Context webContext(Candidate map, KakaoMapEvidence.Capture capture) {
		return new Context(Stage.WEB, missingFields(map), map.facts(), capture);
	}

	public record Context(Stage stage, Set<Field> missingFields, List<CandidateFact> mapFacts,
			KakaoMapEvidence.Capture capture) {
		public Context {
			Objects.requireNonNull(stage); Objects.requireNonNull(capture);
			missingFields = Set.copyOf(missingFields); mapFacts = List.copyOf(mapFacts);
			require(OBJECTIVE_FIELDS.containsAll(missingFields), "invalid supplement field");
		}
		public Map<String, Object> input() {
			List<Map<String, Object>> original = new ArrayList<>();
			for (CandidateFact fact : mapFacts) original.add(Map.of("factId", fact.factId(),
					"field", fact.field().name(), "value", fact.value(), "evidence", fact.evidence().stream()
							.map(locator -> Map.of("sourceId", locator.sourceId(), "quote", locator.quote())).toList()));
			return Map.of("stage", stage.name(), "missingFields", missingFields.stream().sorted()
					.map(Enum::name).toList(), "mapFacts", original, "mapProvenance", Map.of(
							"collectionOutcome", capture.outcome().name(), "coverage", capture.coverage().name(),
							"parentSourceUrl", capture.url().toASCIIString(), "blocks", capture.blocks().stream()
									.map(block -> Map.of("ordinal", block.ordinal(), "kind", block.kind().name())).toList()));
		}
		@Override public String toString() { return "Context[stage=" + stage + ", missingFields="
				+ missingFields + ", mapFacts=<redacted>]"; }
	}

	public static Map<String, Object> searchRequest(Target target, Set<Field> missing) {
		require(OBJECTIVE_FIELDS.containsAll(missing), "invalid supplement field");
		List<String> terms = new ArrayList<>();
		for (Field field : missing.stream().sorted().toList()) terms.add(switch (field) {
			case MENU -> "메뉴"; case PRICE -> "가격"; case PARKING -> "주차";
			case BUSINESS_HOURS -> "영업시간"; default -> throw new IllegalArgumentException("invalid field");
		});
		String address = target.roadAddress() == null ? target.lotAddress() : target.roadAddress();
		String query = target.name() + " " + address + " " + String.join(" ", terms) + " 분위기 맛 특징 방문 후기";
		Map<String, Object> request = new LinkedHashMap<>();
		request.put("query", query.strip()); request.put("search_depth", "basic");
		request.put("topic", "general"); request.put("max_results", 10);
		request.put("include_answer", false); request.put("include_raw_content", missing.isEmpty() ? false : "markdown");
		request.put("include_images", false); request.put("include_favicon", false);
		request.put("include_usage", true); request.put("include_published_date", true);
		request.put("auto_parameters", false);
		return Map.copyOf(request);
	}

	/** Only an opt-in private bundle may serialize these values. Normal rendering is redacted. */
	public record SearchDiagnostic(Map<String, Object> requested, String responseQuery, String requestId) {
		private static final Set<String> ALLOWED = Set.of("query", "search_depth", "topic", "max_results",
				"include_answer", "include_raw_content", "include_images", "include_favicon",
				"include_usage", "include_published_date", "auto_parameters");
		public SearchDiagnostic {
			requested = Map.copyOf(requested);
			require(ALLOWED.equals(requested.keySet()), "diagnostic requires allowlisted Search options");
			for (Object value : requested.values()) require(value instanceof String
					|| value instanceof Boolean || value instanceof Integer, "invalid diagnostic option type");
			require(requested.get("query") instanceof String, "diagnostic query must be a string");
			responseQuery = responseQuery == null ? null : bounded(responseQuery, "responseQuery", 4096, true);
			requestId = requestId == null ? null : bounded(requestId, "requestId", 256, true);
		}
		public DiagnosticStatus status() { return responseQuery == null || responseQuery.isBlank()
				? DiagnosticStatus.RESPONSE_QUERY_MISSING : responseQuery.equals(requested.get("query"))
				? DiagnosticStatus.MATCHED : DiagnosticStatus.DIFFERENT; }
		@Override public String toString() { return "SearchDiagnostic[status=" + status()
				+ ", requestIdPresent=" + (requestId != null) + ", wire=<redacted>]"; }
	}

	/** Both inputs must already have passed their raw quote and target/source eligibility checks. */
	public static Merge merge(Candidate map, Candidate web, List<KeywordMerge> keywordMerges) {
		Set<Field> missing = missingFields(map);
		List<CandidateFact> facts = new ArrayList<>(map.facts().stream()
				.filter(fact -> fact.field() != Field.FEATURE_REVIEW).toList());
		List<CandidateFact> oldKeywords = map.facts().stream().filter(fact -> fact.field() == Field.FEATURE_REVIEW).toList();
		List<CandidateFact> newKeywords = new ArrayList<>();
		int lockedAttempts = 0;
		boolean rejectedKeyword = false;
		for (CandidateFact fact : web.facts()) {
			CandidateFact renamed = new CandidateFact("web-" + fact.factId(), fact.field(), fact.value(), fact.evidence());
			if (fact.field() == Field.FEATURE_REVIEW) {
				if (fact.value().length() <= 120) newKeywords.add(renamed);
				else rejectedKeyword = true;
			}
			else if (missing.contains(fact.field())) facts.add(renamed);
			else lockedAttempts++;
		}
		Map<String, CandidateFact> old = new LinkedHashMap<>();
		for (CandidateFact keyword : oldKeywords) old.put(keyword.factId(), keyword);
		Set<String> absorbed = new LinkedHashSet<>();
		List<CandidateFact> keywords = new ArrayList<>();
		int rejectedMerges = 0;
		for (CandidateFact keyword : newKeywords) {
			List<String> inputs = keywordMerges.stream().filter(merge -> merge.outputValue().equals(keyword.value()))
					.flatMap(merge -> merge.inputFactIds().stream()).distinct().toList();
			LinkedHashSet<EvidenceLocator> union = new LinkedHashSet<>(keyword.evidence());
			boolean valid = inputs.stream().allMatch(old::containsKey);
			if (valid) for (String id : inputs) union.addAll(old.get(id).evidence());
			if (valid && union.size() <= EVIDENCE_PER_FACT_CAP) {
				keywords.add(new CandidateFact(keyword.factId(), keyword.field(), keyword.value(), List.copyOf(union)));
				absorbed.addAll(inputs);
			}
			else { keywords.add(keyword); rejectedMerges++; }
		}
		for (CandidateFact keyword : oldKeywords) if (!absorbed.contains(keyword.factId())) keywords.add(keyword);
		// Exact duplicates need no model judgement. Never drop a fourth independent locator.
		List<CandidateFact> distinct = new ArrayList<>();
		for (CandidateFact keyword : keywords) {
			int same = -1;
			for (int i = 0; i < distinct.size(); i++)
				if (distinct.get(i).value().equals(keyword.value())) { same = i; break; }
			if (same < 0) { distinct.add(keyword); continue; }
			CandidateFact previous = distinct.get(same);
			LinkedHashSet<EvidenceLocator> union = new LinkedHashSet<>(previous.evidence());
			union.addAll(keyword.evidence());
			if (union.size() <= EVIDENCE_PER_FACT_CAP)
				distinct.set(same, new CandidateFact(previous.factId(), previous.field(),
						previous.value(), List.copyOf(union)));
			else { distinct.add(keyword); rejectedMerges++; }
		}
		keywords = distinct;
		// Keyword fallback must not discard accepted objective supplements. Keep map evidence within the total cap.
		boolean overflow = keywords.size() > KEYWORD_CAP || facts.size() + keywords.size() > CANDIDATE_FACT_CAP;
		boolean limited = rejectedKeyword || overflow;
		if (overflow) keywords = oldKeywords;
		if (facts.size() + keywords.size() > CANDIDATE_FACT_CAP)
			facts = new ArrayList<>(facts.subList(0, CANDIDATE_FACT_CAP - keywords.size()));
		facts.addAll(keywords);
		CandidateOutcome outcome = facts.isEmpty() && !successful(web) ? web.outcome()
				: !successful(map) || !successful(web) || map.outcome() == CandidateOutcome.PARTIAL
						|| web.outcome() == CandidateOutcome.PARTIAL || rejectedMerges > 0 || limited
				? CandidateOutcome.PARTIAL : facts.isEmpty() ? CandidateOutcome.NO_FACTS : CandidateOutcome.SUCCESS;
		// This is a deterministic projection, not another model invocation. Stage call counts remain explicit.
		return new Merge(new Candidate(Arm.C, outcome, facts, 0), missing, lockedAttempts,
				rejectedMerges, limited, map.modelCalls(), web.modelCalls());
	}

	private static boolean successful(Candidate candidate) { return candidate.outcome() == CandidateOutcome.SUCCESS
				|| candidate.outcome() == CandidateOutcome.PARTIAL || candidate.outcome() == CandidateOutcome.NO_FACTS; }
	public record Merge(Candidate projection, Set<Field> initialMissing, int ignoredLockedFacts,
			int rejectedKeywordMerges, boolean projectionLimited, int mapModelCalls, int webModelCalls) {
		public Merge { initialMissing = Set.copyOf(initialMissing); }
	}
}
