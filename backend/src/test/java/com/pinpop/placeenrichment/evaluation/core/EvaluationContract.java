package com.pinpop.placeenrichment.evaluation.core;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Test-classpath-only vocabulary for the place-enrichment evaluation.
 *
 * <p>The types deliberately carry provider observations and Judge decisions without trying to
 * understand Korean prose. Raw values are request-local and every {@code toString()} redacts them.
 */
public final class EvaluationContract {

	public static final int SEARCH_RESULT_CAP = 20;
	public static final int FLASH_SOURCE_CAP = 5;
	public static final int EXTRACT_SOURCE_CAP = 3;
	public static final int JUDGE_EVIDENCE_URL_CAP = 20;
	public static final int CANDIDATE_FACT_CAP = 48;
	public static final int EVIDENCE_PER_FACT_CAP = 3;
	public static final int REFERENCE_FACT_CAP = 64;
	public static final int INPUT_BYTE_CAP = 2_000_000;
	public static final int REQUEST_BYTE_CAP = 2_200_000;
	public static final int RESPONSE_BYTE_CAP = 128 * 1_024;

	private EvaluationContract() {
	}

	public enum Arm { A, B, C }

	public enum Field {
		FEATURE_REVIEW, MENU, PRICE, PARKING, BUSINESS_HOURS
	}

	public enum CandidateOutcome {
		SUCCESS,
		PARTIAL,
		NO_FACTS,
		INPUT_LIMIT,
		OUTPUT_LIMIT,
		TIMEOUT,
		PROVIDER_FAILURE,
		RESPONSE_TOO_LARGE,
		INVALID_JSON,
		SCHEMA_REJECTED,
		MECHANICAL_REJECTION
	}

	public enum FinishReason { STOP, MAX_TOKENS, OTHER }

	public enum JudgeOutcome {
		SUCCESS,
		EVIDENCE_UNAVAILABLE,
		TIMEOUT,
		PROVIDER_FAILURE,
		OUTPUT_LIMIT,
		INPUT_LIMIT,
		RESPONSE_TOO_LARGE,
		INVALID_JSON,
		SCHEMA_REJECTED,
		CONTRACT_REJECTED
	}

	public enum Verdict {
		SUPPORTED,
		CONTRADICTED,
		INSUFFICIENT,
		WRONG_TARGET,
		AMBIGUOUS
	}

	public enum CostLane {
		COMMON,
		A,
		B,
		C,
		JUDGE_EVIDENCE,
		JUDGE
	}

	public record Target(String name, String roadAddress, String lotAddress, String category,
			Instant observedAt) {
		public Target {
			name = bounded(name, "name", 512, false);
			roadAddress = bounded(roadAddress, "roadAddress", 1_024, true);
			lotAddress = bounded(lotAddress, "lotAddress", 1_024, true);
			category = bounded(category, "category", 512, true);
			require(roadAddress != null || lotAddress != null, "one address is required");
			Objects.requireNonNull(observedAt, "observedAt");
		}

		@Override
		public String toString() {
			return "Target[<redacted>]";
		}
	}

	/** A Search, Extract, COMMON, or evaluation-only citation Extract document. */
	public record SourceDocument(String sourceId, URI url, String title, String text,
			String publishedDate, int providerOrder, BigDecimal relevanceScore) {
		public SourceDocument(String sourceId, URI url, String title, String text,
				String publishedDate, int providerOrder) {
			this(sourceId, url, title, text, publishedDate, providerOrder, null);
		}

		public SourceDocument {
			sourceId = token(sourceId, "sourceId", 96);
			Objects.requireNonNull(url, "url");
			require(url.isAbsolute() && url.getHost() != null
					&& ("http".equalsIgnoreCase(url.getScheme())
							|| "https".equalsIgnoreCase(url.getScheme()))
					&& url.getRawUserInfo() == null,
					"source URL must be an absolute HTTP(S) URL without userinfo");
			title = clean(title, "title");
			text = clean(text, "text");
			require(!title.isBlank() || !text.isBlank(), "source must contain title or text");
			publishedDate = publishedDate == null || publishedDate.isBlank()
					? null : bounded(publishedDate, "publishedDate", 64, false);
			require(providerOrder >= 0 && providerOrder < SEARCH_RESULT_CAP,
					"providerOrder is outside the Search cap");
			require(relevanceScore == null || relevanceScore.signum() >= 0
					&& relevanceScore.compareTo(BigDecimal.ONE) <= 0,
					"relevanceScore is outside the provider range");
			require(bytes(title) + bytes(text) <= INPUT_BYTE_CAP,
					"one source exceeds the full-input cap");
		}

		public String searchableText() {
			return this.title + "\n" + this.text;
		}

		@Override
		public String toString() {
			return "SourceDocument[sourceId=" + this.sourceId
					+ ", content=<redacted>, providerOrder=" + this.providerOrder + "]";
		}
	}

	/** Citation/source locator emitted by a candidate. A has no quote; B/C require one. */
	public record EvidenceLocator(String sourceId, String quote) {
		public EvidenceLocator {
			sourceId = token(sourceId, "sourceId", 96);
			quote = quote == null ? null : bounded(quote, "quote", 4_096, false);
		}

		@Override
		public String toString() {
			return "EvidenceLocator[sourceId=" + this.sourceId + ", quote=<redacted>]";
		}
	}

	/** Value is a short human-readable representation; its meaning is exclusively Judge-owned. */
	public record CandidateFact(String factId, Field field, String value,
			List<EvidenceLocator> evidence) {
		public CandidateFact {
			factId = token(factId, "factId", 96);
			Objects.requireNonNull(field, "field");
			value = bounded(value, "value", 4_096, false);
			evidence = List.copyOf(Objects.requireNonNull(evidence, "evidence"));
			require(!evidence.isEmpty() && evidence.size() <= EVIDENCE_PER_FACT_CAP,
					"fact evidence is outside its cap");
		}

		@Override
		public String toString() {
			return "CandidateFact[factId=" + this.factId + ", field=" + this.field
					+ ", value=<redacted>, evidence=" + this.evidence.size() + "]";
		}
	}

	public record Candidate(Arm arm, CandidateOutcome outcome, List<CandidateFact> facts,
			int modelCalls) {
		public Candidate {
			Objects.requireNonNull(arm, "arm");
			Objects.requireNonNull(outcome, "outcome");
			facts = List.copyOf(Objects.requireNonNull(facts, "facts"));
			require(facts.size() <= CANDIDATE_FACT_CAP, "candidate fact cap exceeded");
			require(modelCalls >= 0 && modelCalls <= 4, "candidate model call cap exceeded");
			require(outcome == CandidateOutcome.SUCCESS || outcome == CandidateOutcome.PARTIAL
					|| outcome == CandidateOutcome.NO_FACTS
					|| facts.isEmpty(), "failed candidate cannot retain facts");
			require(outcome != CandidateOutcome.NO_FACTS || facts.isEmpty(),
					"NO_FACTS candidate must be empty");
		}
	}

	public record MechanicalRejection(String factId, String reason) {
		public MechanicalRejection {
			factId = token(factId, "factId", 96);
			reason = token(reason, "reason", 64);
		}
	}

	public record MechanicalValidation(Candidate candidate,
			List<MechanicalRejection> rejections) {
		public MechanicalValidation {
			Objects.requireNonNull(candidate, "candidate");
			rejections = List.copyOf(Objects.requireNonNull(rejections, "rejections"));
		}
	}

	/** One deduplicated request-local source plus all pre-blinding aliases that point to it. */
	public record EvidenceDocument(String evidenceId, String title, String text,
			String publishedDate, Set<String> aliases) {
		public EvidenceDocument {
			evidenceId = token(evidenceId, "evidenceId", 96);
			title = clean(title, "title");
			text = clean(text, "text");
			publishedDate = publishedDate == null ? null
					: bounded(publishedDate, "publishedDate", 64, false);
			aliases = Set.copyOf(Objects.requireNonNull(aliases, "aliases"));
			require(!aliases.isEmpty(), "evidence aliases are required");
		}

		@Override
		public String toString() {
			return "EvidenceDocument[evidenceId=" + this.evidenceId
					+ ", content=<redacted>, aliases=" + this.aliases.size() + "]";
		}
	}

	public record EvidenceCorpus(boolean scorable, List<EvidenceDocument> documents,
			String unscorableReason) {
		public EvidenceCorpus {
			documents = List.copyOf(Objects.requireNonNull(documents, "documents"));
			unscorableReason = unscorableReason == null ? null
					: token(unscorableReason, "unscorableReason", 64);
			require(scorable == (unscorableReason == null),
					"scorable corpus and reason disagree");
			require(!scorable || !documents.isEmpty(), "scorable corpus cannot be empty");
		}
	}

	public record ReferenceFact(String referenceFactId, Field field, String statement,
			Set<String> evidenceIds) {
		public ReferenceFact {
			referenceFactId = token(referenceFactId, "referenceFactId", 96);
			Objects.requireNonNull(field, "field");
			statement = bounded(statement, "statement", 4_096, false);
			evidenceIds = Set.copyOf(Objects.requireNonNull(evidenceIds, "evidenceIds"));
			require(!evidenceIds.isEmpty(), "reference fact requires evidence");
		}

		@Override
		public String toString() {
			return "ReferenceFact[referenceFactId=" + this.referenceFactId + ", field="
					+ this.field + ", statement=<redacted>, evidence=" + this.evidenceIds.size() + "]";
		}
	}

	public record CandidateVerdict(String candidateId, String candidateFactId,
			String referenceFactId, Verdict verdict, String reason) {
		public CandidateVerdict {
			candidateId = token(candidateId, "candidateId", 96);
			candidateFactId = token(candidateFactId, "candidateFactId", 96);
			referenceFactId = referenceFactId == null ? null
					: token(referenceFactId, "referenceFactId", 96);
			Objects.requireNonNull(verdict, "verdict");
			reason = bounded(reason, "reason", 1_024, false);
		}

		@Override
		public String toString() {
			return "CandidateVerdict[candidateId=" + this.candidateId
					+ ", candidateFactId=" + this.candidateFactId
					+ ", referenceFactId=" + this.referenceFactId
					+ ", verdict=" + this.verdict + ", reason=<redacted>]";
		}
	}

	public record JudgeDecision(List<ReferenceFact> referenceFacts,
			List<CandidateVerdict> verdicts) {
		public JudgeDecision {
			referenceFacts = List.copyOf(Objects.requireNonNull(referenceFacts, "referenceFacts"));
			verdicts = List.copyOf(Objects.requireNonNull(verdicts, "verdicts"));
			require(referenceFacts.size() <= REFERENCE_FACT_CAP,
					"reference fact cap exceeded");
		}
	}

	public record JudgeRun(JudgeOutcome outcome, JudgeDecision decision, int modelCalls) {
		public JudgeRun {
			Objects.requireNonNull(outcome, "outcome");
			require(modelCalls >= 0 && modelCalls <= 1, "Judge call cap exceeded");
			require((outcome == JudgeOutcome.SUCCESS) == (decision != null),
					"Judge outcome and decision disagree");
		}
	}

	public record Fraction(long numerator, long denominator) {
		public Fraction {
			require(numerator >= 0 && denominator >= 0 && numerator <= denominator,
					"invalid fraction");
		}

		public Optional<BigDecimal> decimal() {
			return denominator == 0 ? Optional.empty()
					: Optional.of(BigDecimal.valueOf(numerator)
							.divide(BigDecimal.valueOf(denominator), 9,
									java.math.RoundingMode.HALF_UP));
		}
	}

	public record ArmScore(Arm arm, boolean scorable, boolean usable,
			Fraction precision, Fraction coverage, String unscorableReason) {
		public ArmScore {
			Objects.requireNonNull(arm, "arm");
			Objects.requireNonNull(precision, "precision");
			Objects.requireNonNull(coverage, "coverage");
			unscorableReason = unscorableReason == null ? null
					: token(unscorableReason, "unscorableReason", 64);
			require(scorable == (unscorableReason == null),
					"score state and reason disagree");
			require(scorable || !usable, "unscorable arm cannot be usable");
		}
	}

	public record CostSnapshot(Map<CostLane, Optional<BigDecimal>> usdByLane) {
		public CostSnapshot {
			Objects.requireNonNull(usdByLane, "usdByLane");
			var copy = new java.util.EnumMap<CostLane, Optional<BigDecimal>>(CostLane.class);
			for (CostLane lane : CostLane.values()) {
				Optional<BigDecimal> value = Objects.requireNonNull(
						usdByLane.getOrDefault(lane, Optional.empty()), "lane value");
				value.ifPresent(amount -> require(amount.signum() >= 0 && amount.scale() <= 9,
						"USD amount must be non-negative with at most nine decimals"));
				copy.put(lane, value.map(BigDecimal::stripTrailingZeros));
			}
			usdByLane = Map.copyOf(copy);
		}
	}

	static String token(String value, String name, int maxBytes) {
		String bounded = bounded(value, name, maxBytes, false);
		require(bounded.matches("[A-Za-z0-9._:-]+"), name + " is not a closed token");
		return bounded;
	}

	static String bounded(String value, String name, int maxBytes, boolean nullable) {
		if (value == null) {
			require(nullable, name + " is required");
			return null;
		}
		require(!value.isBlank(), name + " must not be blank");
		require(bytes(value) <= maxBytes, name + " exceeds its byte cap");
		return value;
	}

	static String clean(String value, String name) {
		Objects.requireNonNull(value, name);
		String cleaned = value.replace("\r\n", "\n").replace('\r', '\n')
				.replace("\u0000", "").strip();
		require(bytes(cleaned) <= INPUT_BYTE_CAP, name + " exceeds its byte cap");
		return cleaned;
	}

	static int bytes(String value) {
		return value.getBytes(StandardCharsets.UTF_8).length;
	}

	static void require(boolean condition, String message) {
		if (!condition) {
			throw new IllegalArgumentException(message);
		}
	}
}
