package com.pinpop.placeresolution.application.port.out.diagnostics;

import java.util.List;
import java.util.Map;

import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult;

/** Optional diagnostics; adapters own private storage and approved sanitized logging. */
public interface PlaceExtractionDiagnostics extends AutoCloseable {

	PlaceExtractionDiagnostics NONE = (extraction, contractDigest) -> Capture.NONE;

	Capture open(SourceContextSnapshot.Extraction extraction, byte[] contractDigest);

    /** Internal numeric totals, separate from the public final-pass candidate counters. */
    default void namedSearchAttempts(int attempts, int observed) { }

	@Override
	default void close() { }

	enum SchemaVerdict { CONFORMS, SCHEMA_MISMATCH, MALFORMED_JSON, NOT_EVALUATED }

	interface Capture {
		Capture NONE = new Capture() { };
		default void namedLookupPass(NamedLookupPass pass) { }
		default void sourceCaption(String caption) { }
		default void observe(String json, SchemaVerdict verdict) { }
		default void modelCompleted(String outcome) { }
		default void mapping(String outcome, SourceContextSnapshot snapshot, List<Decision> decisions,
				Omission omission) { }
		default void cache(SourceContextCacheResult result) { }
		default boolean enabled() { return false; }
		/** Server-generated correlation only; never derived from caption or provider data. */
		default String diagnosticId() { return null; }
	}

    enum NamedQueryBasis { ADDRESS_ADMIN, EXPLICIT_CITY, NAME_ONLY }
    enum NamedRejectionReason { NAME_MISMATCH, ADDRESS_CONFLICT, ADDRESS_TIER_MISMATCH,
        ADDRESS_UNVERIFIABLE, MALFORMED_DOCUMENT, DUPLICATE_IDENTITY, INVALID_PLACE_URL, CANDIDATE_LIMIT }
    record NamedLookupPass(int entryOrdinal, int passOrdinal, NamedQueryBasis queryBasis,
            int observed, int retained, Map<NamedRejectionReason,Integer> rejectionCounts) {
        public static final String POLICY_VERSION = "naver-source-named-v2-city-branch";
        public NamedLookupPass {
            java.util.Objects.requireNonNull(queryBasis);
            rejectionCounts = Map.copyOf(rejectionCounts);
            if (entryOrdinal < 0 || entryOrdinal > 9 || passOrdinal < 1 || passOrdinal > 2
                    || observed < 0 || observed > 5 || retained < 0 || retained > observed
                    || rejectionCounts.values().stream().anyMatch(n -> n < 0 || n > 5)
                    || rejectionCounts.values().stream().mapToInt(Integer::intValue).sum() + retained != observed)
                throw new IllegalArgumentException("invalid named lookup diagnostic");
        }
        public String branchPolicy() { return "NOT_APPLIED"; }
    }

	record Decision(Integer modelPlaceIndex, String acceptedPlaceId, String fieldPath,
			Outcome outcome, Reason reason) {
		public Decision {
			if (modelPlaceIndex != null && (modelPlaceIndex < 0 || modelPlaceIndex > 9)) {
				throw new IllegalArgumentException("invalid diagnostic index");
			}
			if (acceptedPlaceId != null && !acceptedPlaceId.matches("pc-(?:[1-9]|10)")) {
				throw new IllegalArgumentException("invalid diagnostic place id");
			}
			if (fieldPath == null || !fieldPath.matches("(?:/(?:collectionContext|sourcePresentation|sharedPlaceClaims|places|nonCandidateMentions|placeName|branchHint|regionHint|addressHint|contextHint|entryEvidenceQuote|summary|keywords|mentionedItems|businessHours|attribution|title|tags|collectionRegionText|declaredPlaceCount|[0-9]{1,3}))*")) {
				throw new IllegalArgumentException("invalid diagnostic field path");
			}
			java.util.Objects.requireNonNull(outcome);
			java.util.Objects.requireNonNull(reason);
		}
	}

	enum Outcome { ACCEPTED, DROPPED, REPLACED, NOT_STATED }
	enum Reason { NONE, MODEL_NOT_STATED, SCHEMA_INVALID, EVIDENCE_NOT_FOUND, OUTSIDE_ENTRY,
		AMBIGUOUS_ATTRIBUTION, NON_DESCRIPTIVE_TEXT, IDENTITY_INVALID, FORMER_NAME,
		INCIDENTAL_FUTURE_PLACE, DUPLICATE, CAP_EXCEEDED }
	enum Omission { MALFORMED_JSON, DUPLICATE_KEY, DEPTH_LIMIT, SIZE_LIMIT, REDACTION_FAILED,
		UNKNOWN_FIELDS, NO_MODEL_OUTPUT, MODEL_STAGE_FAILED, MAPPING_FAILED }
}
