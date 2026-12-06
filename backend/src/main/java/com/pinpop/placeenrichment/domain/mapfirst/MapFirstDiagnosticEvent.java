package com.pinpop.placeenrichment.domain.mapfirst;

import java.util.Objects;
import java.util.regex.Pattern;

/** Closed diagnostic projection. No source, value, quote, exception or business identifier. */
public record MapFirstDiagnosticEvent(Kind kind, String jobTrace, String invocationTrace,
		long sequence, long firstSequence, long lastSequence, long count, long eventTimeMillis,
		long durationMillis, int attempt, int callOrdinal, Stage stage, Branch branch,
		Outcome outcome, Reason reason, Field field, SourceKind sourceKind, Block block,
		Coverage coverage, int sourceOrdinal, int factOrdinal, int inputCount, int outputCount,
		int byteCount, boolean present, long expected, long emitted, long dropped) {

	public static final String SCHEMA = "map-first-diagnostic.v1";
	public static final String POLICY = "map-first-completion.v1";
	public static final int EVENT_BYTE_CAP = 1_024;
	public static final int QUEUE_CAP = 2_048;
	public static final long COUNT_CAP = 1_000_000L;
	private static final Pattern JOB_TRACE = Pattern.compile("[0-9a-f]{64}|NOT_BOUND");
	private static final Pattern INVOCATION_TRACE = Pattern.compile(
			"[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");

	public enum Kind { DECISION, INVOCATION_END, GAP }
	public enum Stage {
		INVOCATION, CAPTURE, SEARCH, SELECTION, EXTRACTION, MODEL, FEATURE_PARSE,
		EVIDENCE, POLICY, CONFLICT, CURATION, SNAPSHOT, CLAIM, TRANSACTION,
		PUBLISH, CONSUMER, RECONCILIATION, DELIVERY, QUERY, PROJECTION, SINK
	}
	public enum Outcome {
		STARTED, PASSED, REJECTED, SKIPPED, TRUE, FALSE, RETURNED, THROWN,
		HOLD, ACK, NACK, REJECT, READY, PARTIAL, FAILED, UNKNOWN,
		EMITTED_LOCAL, GAP
	}
	public enum Reason {
		NONE, NO_JOB, JOB_BOUND, INVALID_JOB_TRACE, CONTEXT_MISMATCH,
		UNEXPECTED_INTERNAL, CANDIDATE_COMPLETE, CANDIDATE_INCOMPLETE, CANDIDATE_EMPTY, HARD_STOP,
		REQUEST_STARTED, CANDIDATE_ABSENT, FIELD_ACCEPTED, FIELD_REJECTED, KEYWORD_ONLY,
		CITATION_BINDING_MISSING,
		SNAPSHOT_BUILT, REQUEST_DECODED, READINESS_PASSED, WORKER_RETURNED, RECONCILIATION_RETURNED,
		PUBLISH_WAIT_TIMEOUT, PUBLISH_WAIT_INTERRUPTED, PUBLISH_WAIT_FAILED, RESOURCES_CLOSED, RESOURCE_CLOSE_FAILED,
		USABLE, FETCH_FAILED, EMPTY, SHELL_ONLY, UNRECOGNIZED, CONTENT_INVALID,
		ACCESS_BLOCKED, INPUT_LIMIT, MAP_NOT_USABLE, MAP_COMPLETE, NO_SELECTED_SOURCE,
		NO_MODEL_DOCUMENT, SOURCE_MISMATCH, HTTP_SUCCEEDED, NATIVE_USAGE_UNKNOWN,
		GENERIC_SCHEMA_PASSED, GENERIC_SCHEMA_REJECTED, GENERIC_JSON_REJECTED, FEATURE_PARSE_PASSED,
		FEATURE_MALFORMED_REJECTED, FEATURE_FIELD_REJECTED, FEATURE_CITATION_REJECTED, FEATURE_BOUND_REJECTED,
		DUPLICATE_FACT_ID, REFERENCE_ONLY_SOURCE, CROSS_BRANCH_EVIDENCE,
		QUOTE_NOT_IN_RAW_LAYER, FIELD_EVIDENCE_REJECTED, KEYWORD_BYTE_LIMIT,
		MAP_FIELD_LOCKED, PRICE_PATTERN_REJECTED, HOURS_PATTERN_REJECTED,
		INVALID_CONFLICT_EVIDENCE, SINGLETON, OFFICIAL_PRIORITY, LATEST_PRIORITY,
		SCORE_PRIORITY, PROVIDER_ORDER_PRIORITY, EQUIVALENT, UNRESOLVED,
		MENU_DUPLICATE, MENU_CAP, KEYWORD_CAP, KEYWORD_COUNT_LIMIT, FACT_CAP, NO_LOSSLESS_PROJECTION,
		KEYWORD_MERGE_INPUT_MISSING, KEYWORD_MERGE_EVIDENCE_CAP, CALL_RESERVED, CALL_LIMIT,
		FENCE_REJECTED, TRANSACTION_RETURNED, DATABASE_FAILURE,
		PUBLISH_CONFIRMED, PUBLISH_UNCONFIRMED, ACTUAL_ACK_RETURNED,
		ACTUAL_NACK_RETURNED, ACTUAL_REJECT_RETURNED, CHANNEL_IO_FAILURE,
		ACTIVE_CLAIM, NOT_DUE, EXPIRED_LEASE, RETRY_PENDING,
		RETRY_PUBLISHED, RETRY_MARK_FALSE, RETRY_MARK_DATABASE_FAILURE,
		REREAD_FAILED, MISSING_JOB, TERMINAL_ADVANCED, TERMINAL_DUPLICATE, RECONSUME,
		RETRY_STATE_ADVANCED, FINAL_WRITE_UNCONFIRMED,
		POISON, READINESS_DOWN, NO_SNAPSHOT, LEGACY_PROJECTION, MAP_FIRST_PROJECTION,
		ENCODE_REJECTED, QUEUE_OVERFLOW, WRITE_FAILED, AFTER_INVOCATION_END,
		UNCLASSIFIED_REASON, SEQUENCE_LIMIT, MARKER_UNCONFIRMED,
		DATABASE_NOT_READY, RABBIT_NOT_READY, TOPOLOGY_NOT_READY, PROVIDER_NOT_READY,
		PUBLISH_NACK, PUBLISH_RETURNED, PUBLISH_TIMEOUT, PUBLISH_UNKNOWN,
		NATIVE_SUCCEEDED, NATIVE_FAILED, NATIVE_TIMED_OUT, NATIVE_CANCELLED, NATIVE_RATE_LIMITED,
		TIMEOUT, RATE_LIMITED, TRANSPORT_FAILED, INVALID_OUTPUT, RESPONSE_TOO_LARGE,
		DISABLED, MISCONFIGURED, SAFETY_BLOCKED, CANCELLED, CALLER_CANCELLED, DEADLINE, LEASE_LOST,
		TAVILY_SERVER_ERROR, TAVILY_CLIENT_ERROR, RETRY_AFTER_OUT_OF_POLICY, QUERY_UNAVAILABLE, QUERY_RESPONSE_RETURNED,
		LIST_PAGE, EXPLICIT_OTHER_TARGET, NAME_MISMATCH, ADDRESS_MISMATCH, NOT_SELECTABLE,
		DUPLICATE_URL, DUPLICATE_BODY, ADDITIONAL_SOURCE_NOT_NEEDED, CAP_REACHED, SELECTED,
		NAME_MATCHED, WRONG_TARGET, NO_NAME_MATCH, NOT_RUN, SEARCH_SUCCEEDED, SEARCH_FAILED,
		SEARCH_ONLY_USABLE, EXTRACT_USABLE, POLICY_EVIDENCE_VIEW, REQUESTED_URL_MISMATCH,
		EXTRACT_ADDRESS_MISMATCH, EXTRACT_CONTENT_INVALID, SEARCH_FALLBACK, BASIC, ADVANCED,
		LOGIN_REQUIRED, PRIVATE_CONTENT, POLICY_BLOCKED, CHALLENGE_REQUIRED, UNSUPPORTED_CONTENT_TYPE,
		IDENTITY_UNQUALIFIED, NAME_UNOBSERVABLE, BRANCH_UNOBSERVABLE, QUOTE_ABSENT,
		CANDIDATE_NOT_USABLE, CANDIDATE_FACT_CAP, PARKING_CLAUSE_AMBIGUOUS, SELECTED_VALUE_NOT_RETAINED,
		PRIORITY_SOURCE_INTERNALLY_CONFLICTED, INVALID_DIAGNOSTIC, REQUIRED_VALUE_MISSING, REQUIRED_VALUE_PRESENT
	}
	public enum Branch {
		INVOCATION_OPEN, JOB_BIND, INVOCATION_CLOSE, DIAGNOSTIC_GAP, MAP_CAPTURE,
		MAP_MODEL, WEB_SEARCH, SOURCE_SELECT, SELECT_RECOVERY, SOURCE_ACQUIRE,
		WEB_MODEL, CANDIDATE_VALIDATE, CANDIDATE_FIELD_RESULT, FACT_ACCEPT, SNAPSHOT_BUILD,
		MODEL_SCHEMA, TAVILY_HTTP, CONSUMER_DECIDE, CONSUMER_WORKER, CONSUMER_PERSIST,
		RETRY_PUBLISH, RETRY_MARK, RETRY_REREAD, FINAL_REREAD, RECONCILE,
		DELIVERY_DECODE, DELIVERY_READINESS, DELIVERY_INTENT, DELIVERY_RETURN, QUERY_READ,
		QUERY_METADATA, QUERY_PROJECTION, PUBLISH_CALLBACK, PUBLISH_WAIT, PUBLISH_CLEANUP,
		ENRICH_RECOVERY_INVALID, ENRICH_PROVIDER_FAILURE, ENRICH_UNEXPECTED, GENERATE_CANDIDATE_OUTCOME, CAPTURE_RESULT,
		CAPTURE_BLOCK, CANDIDATE_FACT_REJECTION, CURATION_FACT_REJECTION, MERGE_FIELD_LOCK, TRANSACTION_BEGIN,
		TRANSACTION_NORMAL_RETURN, TRANSACTION_FAILURE, SNAPSHOT_BEGIN, SNAPSHOT_RETURN, TAVILY_ROW_INVALID,
		TAVILY_BODY_PARSE, TAVILY_USAGE, MODEL_NATIVE_RESULT, MODEL_GENERIC_RESULT, MODEL_FEATURE_RESULT, MODEL_SELECTION_FEATURE_RESULT,
		QUERY_OWNER, QUERY_USE_CASE, QUERY_DECODE, QUERY_SELECTOR, QUERY_RESPONSE,
		SEARCH_RESULT, TARGET_RESULT, SOURCE_EXCLUDED, SOURCE_SELECTED, SOURCE_ACQUISITION,
		BASIC_ATTEMPT, ADVANCED_ATTEMPT, EVIDENCE_VIEW, SOURCE_LAYER, SELECTION_QUALIFICATION,
		CONFLICT_DECISION, MENU_CURATION, KEYWORD_MERGE, CALL_RESERVATION, CANDIDATE_COMPLETENESS,
        DESCRIPTION_GENERATION
	}
	public enum Field { NONE, MENU, PRICE, PARKING, BUSINESS_HOURS, FEATURE_REVIEW }
	public enum SourceKind { NONE, KAKAO_MAP, GENERAL_WEB }
	public enum Block { NONE, BASIC, REVIEW, REVIEW_SUMMARY, CONTAINER, OMITTED, UNKNOWN }
	public enum Coverage { NONE, FULL, PARTIAL, UNKNOWN, BLOCKED }
	public enum Delivery { QUEUED_LOCAL, EMITTED_LOCAL, DROPPED }

	public MapFirstDiagnosticEvent {
		Objects.requireNonNull(kind); Objects.requireNonNull(stage); Objects.requireNonNull(branch);
		Objects.requireNonNull(outcome); Objects.requireNonNull(reason); Objects.requireNonNull(field);
		Objects.requireNonNull(sourceKind); Objects.requireNonNull(block); Objects.requireNonNull(coverage);
		if (jobTrace == null || !JOB_TRACE.matcher(jobTrace).matches()
				|| invocationTrace == null || !INVOCATION_TRACE.matcher(invocationTrace).matches())
			throw new IllegalArgumentException("invalid diagnostic trace");
		bounded(sequence, 1, COUNT_CAP); bounded(firstSequence, 1, sequence);
		bounded(lastSequence, firstSequence, sequence); bounded(count, 1, COUNT_CAP);
		if (count > lastSequence - firstSequence + 1)
			throw new IllegalArgumentException("diagnostic sequence span");
		bounded(eventTimeMillis, 1, 253_402_300_799_999L);
		bounded(durationMillis, 0, 86_400_000L);
		bounded(attempt, -1, 3); bounded(callOrdinal, -1, 320);
		bounded(sourceOrdinal, -1, 11); bounded(factOrdinal, -1, 127);
		bounded(inputCount, 0, COUNT_CAP); bounded(outputCount, 0, COUNT_CAP);
		bounded(byteCount, 0, 32 * 1_024 * 1_024L);
		bounded(expected, 0, COUNT_CAP); bounded(emitted, 0, COUNT_CAP); bounded(dropped, 0, COUNT_CAP);
	}

	private static void bounded(long value, long minimum, long maximum) {
		if (value < minimum || value > maximum) throw new IllegalArgumentException("diagnostic bound");
	}

	public MapFirstDiagnosticEvent totals(long actualEmitted, long actualDropped) {
		return new MapFirstDiagnosticEvent(kind, jobTrace, invocationTrace, sequence, firstSequence,
				lastSequence, count, eventTimeMillis, durationMillis, attempt, callOrdinal, stage,
				branch, outcome, reason, field, sourceKind, block, coverage, sourceOrdinal,
				factOrdinal, inputCount, outputCount, byteCount, present, expected,
				actualEmitted, actualDropped);
	}

	public MapFirstDiagnosticEvent aggregate(MapFirstDiagnosticEvent later) {
		if (outcome != Outcome.HOLD || later.outcome != Outcome.HOLD
				|| !invocationTrace.equals(later.invocationTrace) || stage != later.stage
				|| branch != later.branch || reason != later.reason)
			throw new IllegalArgumentException("different HOLD key");
		return new MapFirstDiagnosticEvent(kind, jobTrace, invocationTrace, later.sequence,
				firstSequence, later.lastSequence, Math.addExact(count, later.count),
				later.eventTimeMillis, later.durationMillis, attempt, callOrdinal, stage, branch,
				outcome, reason, field, sourceKind, block, coverage, sourceOrdinal, factOrdinal,
				inputCount, outputCount, byteCount, present, 0, 0, 0);
	}
}
