package com.pinpop.placeenrichment.domain.mapfirst;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** Request-local values; semantic accuracy remains a source-review decision. */
public final class MapFirstTypes {
	public static final String PROFILE = "map-first-completion.v1";
	public static final int SEARCH_RESULT_CAP = 20;
	public static final int CANDIDATE_FACT_CAP = 48;
	public static final int EVIDENCE_PER_FACT_CAP = 3;
	public static final int INPUT_BYTE_CAP = 2_000_000;
	public static final int REQUEST_BYTE_CAP = 2_200_000;
	public static final int RESPONSE_BYTE_CAP = 128 * 1_024;
	public static final int KEYWORD_BYTE_CAP = 64;
	public static final int KEYWORD_CAP = 16;
	private MapFirstTypes() { }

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

	/** A bounded request-local source, not a persistent raw document. */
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

	/** Source-linked quote; a missing quote never passes evidence validation. */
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

	/** The model supplies meaning; Backend checks boundaries, evidence and size. */
	public record CandidateFact(String factId, Field field, String value,
			List<EvidenceLocator> evidence) {
		public CandidateFact {
			factId = token(factId, "factId", 96);
			Objects.requireNonNull(field, "field");
			if (field == Field.FEATURE_REVIEW) {
				Objects.requireNonNull(value, "keyword value");
				require(bytes(value) <= 4_096, "keyword value exceeds wire cap");
			}
			else value = bounded(value, "value", 4_096, false);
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

	public record Candidate(CandidateOutcome outcome, List<CandidateFact> facts) {
		public Candidate {
			Objects.requireNonNull(outcome, "outcome");
			facts = List.copyOf(Objects.requireNonNull(facts, "facts"));
			require(facts.size() <= CANDIDATE_FACT_CAP, "candidate fact cap exceeded");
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


	public record ModelOutput(Candidate candidate, List<ConflictClaim> conflicts,
			List<OfficialClaim> officialClaims, List<KeywordMerge> keywordMerges) {
		public ModelOutput {
			Objects.requireNonNull(candidate);
			conflicts = List.copyOf(conflicts);
			officialClaims = List.copyOf(officialClaims);
			keywordMerges = List.copyOf(keywordMerges);
			require(conflicts.size() <= 16 && officialClaims.size() <= 3 && keywordMerges.size() <= KEYWORD_CAP,
					"model metadata cap exceeded");
			require(conflicts.stream().allMatch(claim -> claim.alternatives().size() <= 3), "wire conflict cap exceeded");
		}
		public static ModelOutput empty() {
			return new ModelOutput(new Candidate(CandidateOutcome.NO_FACTS, List.of()), List.of(), List.of(), List.of());
		}
		@Override public String toString() { return "ModelOutput[<redacted>]"; }
	}
	public record ConflictClaim(Field field, String subject, List<ConflictAlternative> alternatives) {
		public ConflictClaim {
			Objects.requireNonNull(field);
			subject = bounded(subject, "conflict subject", 4096, false);
			alternatives = List.copyOf(alternatives);
			require(!alternatives.isEmpty() && alternatives.size() <= 48, "coalesced conflict alternatives outside cap");
		}
		@Override public String toString() { return "ConflictClaim[field=" + field + ", <redacted>]"; }
	}
	public record ConflictAlternative(String value, EvidenceLocator evidence) {
		public ConflictAlternative {
			Objects.requireNonNull(value, "conflict value");
			require(bytes(value) <= 4096, "conflict value exceeds wire cap");
			Objects.requireNonNull(evidence);
		}
		@Override public String toString() { return "ConflictAlternative[<redacted>]"; }
	}
	public record OfficialClaim(String sourceId, String operatorQuote, String businessRegistrationQuote) {
		public OfficialClaim {
			sourceId = token(sourceId, "official source", 96);
			operatorQuote = bounded(operatorQuote, "operator quote", 4096, false);
			businessRegistrationQuote = bounded(businessRegistrationQuote, "registration quote", 4096, false);
		}
		@Override public String toString() { return "OfficialClaim[<redacted>]"; }
	}
	public record KeywordMerge(String outputValue, List<String> inputFactIds) {
		public KeywordMerge {
			outputValue = bounded(outputValue, "keyword output", 4096, false);
			inputFactIds = List.copyOf(inputFactIds);
			require(!inputFactIds.isEmpty() && inputFactIds.size() <= KEYWORD_CAP, "keyword merge cap exceeded");
			for (String id : inputFactIds) token(id, "keyword input", 96);
		}
		@Override public String toString() { return "KeywordMerge[<redacted>]"; }
	}
	public static String token(String value, String name, int maxBytes) {
		String bounded = bounded(value, name, maxBytes, false);
		require(bounded.matches("[A-Za-z0-9._:-]+"), name + " is not a closed token");
		return bounded;
	}

	public static String bounded(String value, String name, int maxBytes, boolean nullable) {
		if (value == null) {
			require(nullable, name + " is required");
			return null;
		}
		require(!value.isBlank(), name + " must not be blank");
		require(bytes(value) <= maxBytes, name + " exceeds its byte cap");
		return value;
	}

	public static String clean(String value, String name) {
		Objects.requireNonNull(value, name);
		String cleaned = value.replace("\r\n", "\n").replace('\r', '\n')
				.replace("\u0000", "").strip();
		require(bytes(cleaned) <= INPUT_BYTE_CAP, name + " exceeds its byte cap");
		return cleaned;
	}

	public static int bytes(String value) {
		return value.getBytes(StandardCharsets.UTF_8).length;
	}

	public static void require(boolean condition, String message) {
		if (!condition) {
			throw new IllegalArgumentException(message);
		}
	}
}
