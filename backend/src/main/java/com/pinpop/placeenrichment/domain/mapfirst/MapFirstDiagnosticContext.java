package com.pinpop.placeenrichment.domain.mapfirst;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.LongSupplier;

/** Request-local typed reports. Only bootstrap opens/propagates scopes; no MDC or wire input. */
public final class MapFirstDiagnosticContext {
	private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
	private MapFirstDiagnosticContext() { }
	private static Invocation currentInvocation() {
		Scope scope = CURRENT.get(); return scope == null ? null : scope.invocation;
	}

	public static Scope open(Function<MapFirstDiagnosticEvent, Delivery> sink) {
		return open(sink, Clock.systemUTC(), System::nanoTime);
	}

	/** Diagnostic clocks only; business lease/deadline/wait clocks are not changed. */
	static Scope open(Function<MapFirstDiagnosticEvent, Delivery> sink, Clock clock, LongSupplier monotonic) {
		Invocation invocation = new Invocation(sink, clock, monotonic);
		Scope scope = new Scope(invocation, true);
		report(Stage.INVOCATION, Branch.INVOCATION_OPEN, Outcome.STARTED, Reason.NO_JOB);
		return scope;
	}

	/** Explicit child-thread propagation, never inheritance or a new business invocation. */
	public static Captured capture() { return new Captured(currentInvocation()); }
	public record Captured(Invocation invocation) {
		public Scope attach() { return new Scope(invocation, false); }
	}

	public static String jobTrace(UUID job) {
		if (job == null || job.version() != 4 || job.variant() != 2) return "NOT_BOUND";
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
					("pinpop.place-enrichment.trace.v1\0" + job).getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException unavailable) { return "NOT_BOUND"; }
	}

	public static void bindJob(UUID alreadyReadJob, int attempt, int callOrdinal) {
		Invocation invocation = currentInvocation();
		if (invocation == null || invocation.legacyExcluded) return;
		String trace = jobTrace(alreadyReadJob);
		if (trace.equals("NOT_BOUND") ){
			report(Stage.INVOCATION, Branch.JOB_BIND, Outcome.UNKNOWN, Reason.INVALID_JOB_TRACE);
			return;
		}
		if (!invocation.jobTrace.equals("NOT_BOUND") && !invocation.jobTrace.equals(trace)) {
			report(Stage.INVOCATION, Branch.JOB_BIND, Outcome.GAP, Reason.CONTEXT_MISMATCH);
			return;
		}
		invocation.jobTrace = trace;
		invocation.attempt = attempt;
		invocation.callOrdinal = callOrdinal;
		report(Stage.INVOCATION, Branch.JOB_BIND, Outcome.PASSED, Reason.JOB_BOUND);
	}

	public static void ordinal(int callOrdinal) {
		Invocation invocation = currentInvocation();
		if (invocation != null && !invocation.legacyExcluded) invocation.callOrdinal = callOrdinal;
	}

	/** The profile comes only from an existing Job read, not a wire value or an extra query. */
	public static void observeJobProfile(int enrichmentVersion) {
		Invocation invocation = currentInvocation();
		if (invocation != null && enrichmentVersion == 1) invocation.legacyExcluded = true;
	}

	public static void unexpected(Branch boundary) {
		Invocation invocation = currentInvocation();
		if (invocation != null) report(invocation.lastStage, boundary, Outcome.THROWN, Reason.UNEXPECTED_INTERNAL);
	}

	/** Identity is retained only in the live bounded invocation; only its ordinal leaves it. */
	public static int sourceOrdinal(String identity) {
		Invocation invocation = currentInvocation();
		return invocation == null ? -1 : invocation.ordinal(invocation.sources, identity, 12);
	}

	public static int factOrdinal(String identity, String sourceIdentity) {
		Invocation invocation = currentInvocation();
		return invocation == null || identity == null ? -1
				: invocation.ordinal(invocation.facts, new FactIdentity(sourceIdentity, identity), 128);
	}
	private record FactIdentity(String sourceIdentity, String identity) { }

	public static void fieldAssessment(java.util.List<MapFirstTypes.CandidateFact> input,
			java.util.List<MapFirstTypes.CandidateFact> retained) {
		try {
			for (MapFirstTypes.Field field : MapFirstTypes.Field.values()) {
				int before = (int) input.stream().filter(fact -> fact.field() == field).count();
				int after = (int) retained.stream().filter(fact -> fact.field() == field).count();
				report(Stage.POLICY, Branch.CANDIDATE_FIELD_RESULT,
						after > 0 ? Outcome.PASSED : before > 0 ? Outcome.REJECTED : Outcome.SKIPPED,
						after > 0 ? Reason.FIELD_ACCEPTED : before > 0 ? Reason.FIELD_REJECTED : Reason.CANDIDATE_ABSENT,
						field(field), SourceKind.NONE, Block.NONE, Coverage.NONE, -1, -1, before, after, 0, after > 0);
			}
			for (MapFirstTypes.CandidateFact fact : retained) {
				String source = fact.evidence().getFirst().sourceId();
				report(Stage.EVIDENCE, Branch.FACT_ACCEPT, Outcome.PASSED, Reason.FIELD_ACCEPTED, field(fact.field()),
						MapFirstEvidenceSet.isMap(source) ? SourceKind.KAKAO_MAP : SourceKind.GENERAL_WEB,
						Block.NONE, Coverage.NONE, sourceOrdinal(source), factOrdinal(fact.factId(), source),
						fact.evidence().size(), 1, MapFirstTypes.bytes(fact.value()), true);
			}
		}
		catch (RuntimeException unavailable) { report(Stage.POLICY, Branch.DIAGNOSTIC_GAP, Outcome.GAP, Reason.INVALID_DIAGNOSTIC); }
	}

	public static void factRejected(Branch boundary, MapFirstTypes.CandidateFact fact, String literal) {
		try {
			if (fact == null) { report(Stage.EVIDENCE, Branch.DIAGNOSTIC_GAP, Outcome.GAP, Reason.INVALID_DIAGNOSTIC); return; }
			String source = fact.evidence().isEmpty() ? null : fact.evidence().getFirst().sourceId();
			report(Stage.EVIDENCE, boundary, Outcome.REJECTED, mechanicalReason(literal),
					field(fact.field()), source == null ? SourceKind.NONE : MapFirstEvidenceSet.isMap(source)
							? SourceKind.KAKAO_MAP : SourceKind.GENERAL_WEB, Block.NONE, Coverage.NONE, sourceOrdinal(source),
					factOrdinal(fact.factId(), source), fact.evidence().size(), 0,
					Math.min(32 * 1_024 * 1_024, MapFirstTypes.bytes(fact.value())), true);
		}
		catch (RuntimeException unavailable) { report(Stage.EVIDENCE, Branch.DIAGNOSTIC_GAP, Outcome.GAP, Reason.INVALID_DIAGNOSTIC); }
	}

	/** The merge operation was rejected; the original keyword may still be retained. */
	public static void keywordMergeRejected(MapFirstTypes.CandidateFact fact, Reason reason, int evidenceCount) {
		try {
			String source = fact.evidence().getFirst().sourceId();
			report(Stage.CURATION, Branch.KEYWORD_MERGE, Outcome.REJECTED, reason,
					Field.FEATURE_REVIEW, MapFirstEvidenceSet.isMap(source) ? SourceKind.KAKAO_MAP : SourceKind.GENERAL_WEB,
					Block.NONE, Coverage.NONE, sourceOrdinal(source), factOrdinal(fact.factId(), source),
					evidenceCount, 0, 0, true);
		}
		catch (RuntimeException unavailable) { report(Stage.CURATION, Branch.DIAGNOSTIC_GAP, Outcome.GAP, Reason.INVALID_DIAGNOSTIC); }
	}

	public static void sourceReport(Stage stage, Branch branch, Outcome outcome, Reason reason,
			String identity, MapFirstSourceSelection.SourceCoverage coverage, int inputs, int outputs, int bytes, boolean present) {
		try {
			report(stage, branch, outcome, reason, Field.NONE,
					identity == null ? SourceKind.NONE : MapFirstEvidenceSet.isMap(identity) ? SourceKind.KAKAO_MAP : SourceKind.GENERAL_WEB,
					Block.NONE, coverage(coverage), sourceOrdinal(identity), -1, inputs, outputs, bytes, present);
		}
		catch (RuntimeException unavailable) { report(stage, Branch.DIAGNOSTIC_GAP, Outcome.GAP, Reason.INVALID_DIAGNOSTIC); }
	}

	public static Reason selectionReason(MapFirstSourceSelection.ExclusionReason exclusion) {
		return switch (exclusion ){
			case LIST_PAGE -> Reason.LIST_PAGE; case EXPLICIT_OTHER_TARGET -> Reason.EXPLICIT_OTHER_TARGET;
			case NAME_MISMATCH -> Reason.NAME_MISMATCH; case ADDRESS_MISMATCH -> Reason.ADDRESS_MISMATCH;
			case NOT_SELECTABLE -> Reason.NOT_SELECTABLE; case DUPLICATE_URL -> Reason.DUPLICATE_URL;
			case DUPLICATE_BODY -> Reason.DUPLICATE_BODY;
			case ADDITIONAL_SOURCE_NOT_NEEDED -> Reason.ADDITIONAL_SOURCE_NOT_NEEDED; case CAP_REACHED -> Reason.CAP_REACHED;
		};
	}

	public static Reason acquisitionReason(String literal) {
		return switch (literal == null ? "" : literal) {
			case "policy_evidence_view" -> Reason.POLICY_EVIDENCE_VIEW;
			case "basic_extract_usable", "advanced_extract_usable" -> Reason.EXTRACT_USABLE;
			case "basic_requested_url_mismatch", "advanced_requested_url_mismatch" -> Reason.REQUESTED_URL_MISMATCH;
			case "extract_address_mismatch" -> Reason.EXTRACT_ADDRESS_MISMATCH;
			case "source_mismatch" -> Reason.SOURCE_MISMATCH;
			case "extract_content_invalid" -> Reason.EXTRACT_CONTENT_INVALID;
			case "extract_failed" -> Reason.FETCH_FAILED;
			case "basic_requested_url_mismatch_search_fallback", "advanced_requested_url_mismatch_search_fallback",
					"source_mismatch_search_fallback", "extract_content_invalid_search_fallback", "extract_failed_search_fallback" -> Reason.SEARCH_FALLBACK;
			default -> { report(Stage.EXTRACTION, Branch.DIAGNOSTIC_GAP, Outcome.GAP, Reason.UNCLASSIFIED_REASON); yield Reason.UNCLASSIFIED_REASON; }
		};
	}

	public static Reason extractionFailure(MapFirstEvidence.FailureKind failure) {
		return switch (failure ){
			case TIMEOUT -> Reason.TIMEOUT; case SERVER_ERROR -> Reason.TAVILY_SERVER_ERROR;
			case RATE_LIMIT -> Reason.RATE_LIMITED; case LOGIN_REQUIRED -> Reason.LOGIN_REQUIRED;
			case PRIVATE_CONTENT -> Reason.PRIVATE_CONTENT; case POLICY_BLOCKED -> Reason.POLICY_BLOCKED;
			case CHALLENGE_REQUIRED -> Reason.CHALLENGE_REQUIRED; case RESPONSE_TOO_LARGE -> Reason.RESPONSE_TOO_LARGE;
			case UNSUPPORTED_CONTENT_TYPE -> Reason.UNSUPPORTED_CONTENT_TYPE; case PROVIDER_ERROR -> Reason.INVALID_OUTPUT;
		};
	}

	public static void captureResult(KakaoMapEvidence.Capture capture) {
		try { captureResultSafely(capture); }
		catch (RuntimeException unavailable) { report(Stage.CAPTURE, Branch.DIAGNOSTIC_GAP, Outcome.GAP, Reason.ENCODE_REJECTED); }
	}

	private static void captureResultSafely(KakaoMapEvidence.Capture capture) {
		report(Stage.CAPTURE, Branch.CAPTURE_RESULT,
				capture.usable() ? Outcome.PASSED : capture.hardStop() ? Outcome.REJECTED : Outcome.SKIPPED,
				captureReason(capture.outcome()), Field.NONE, SourceKind.KAKAO_MAP, Block.NONE,
				coverage(capture.coverage()), -1, -1, capture.blocks().size(), 0, 0, capture.usable());
		for (KakaoMapEvidence.Block block : capture.blocks()) {
			boolean retained = block.kind() == KakaoMapEvidence.Kind.BASIC
					|| block.kind() == KakaoMapEvidence.Kind.REVIEW || block.kind() == KakaoMapEvidence.Kind.REVIEW_SUMMARY;
			report(Stage.CAPTURE, Branch.CAPTURE_BLOCK, retained && block.hasUsableBody() ? Outcome.PASSED : Outcome.SKIPPED,
					block.hasUsableBody() ? Reason.USABLE : block.hasBody() ? Reason.SHELL_ONLY : Reason.EMPTY,
					Field.NONE, SourceKind.KAKAO_MAP, Block.valueOf(block.kind().name()), coverage(capture.coverage()),
					-1, -1, 1, retained && block.hasUsableBody() ? 1 : 0,
					Math.min(32 * 1_024 * 1_024, MapFirstTypes.bytes(block.rawText())), block.hasBody());
		}
	}

	public static Field field(MapFirstTypes.Field field) {
		if (field == null) return Field.NONE;
		return switch (field ){
			case MENU -> Field.MENU; case PRICE -> Field.PRICE; case PARKING -> Field.PARKING;
			case BUSINESS_HOURS -> Field.BUSINESS_HOURS; case FEATURE_REVIEW -> Field.FEATURE_REVIEW;
		};
	}

	public static Reason captureReason(KakaoMapEvidence.Outcome outcome) {
		return switch (outcome ){
			case USABLE -> Reason.USABLE; case FETCH_FAILED -> Reason.FETCH_FAILED;
			case EMPTY -> Reason.EMPTY; case SHELL_ONLY -> Reason.SHELL_ONLY;
			case UNRECOGNIZED -> Reason.UNRECOGNIZED; case CONTENT_INVALID -> Reason.CONTENT_INVALID;
			case ACCESS_BLOCKED -> Reason.ACCESS_BLOCKED;
		};
	}

	public static Coverage coverage(MapFirstSourceSelection.SourceCoverage coverage) {
		return switch (coverage ){
			case FULL -> Coverage.FULL; case PARTIAL -> Coverage.PARTIAL;
			case UNKNOWN -> Coverage.UNKNOWN; case BLOCKED -> Coverage.BLOCKED;
		};
	}










	public static void report(Stage stage, Branch branch, Outcome outcome, Reason reason) {
		report(stage, branch, outcome, reason, Field.NONE, SourceKind.NONE, Block.NONE,
				Coverage.NONE, -1, -1, 0, 0, 0, false);
	}

	public static void report(Stage stage, Branch branch, Outcome outcome, Reason reason,
			Field field, SourceKind sourceKind, Block block, Coverage coverage,
			int sourceOrdinal, int factOrdinal, int inputCount, int outputCount,
			int byteCount, boolean present) {
		Invocation invocation = currentInvocation();
		if (invocation == null) return;
		invocation.report(stage, branch, outcome, reason, field, sourceKind, block, coverage,
				sourceOrdinal, factOrdinal, inputCount, outputCount, byteCount, present);
	}

	/** Unknown application strings are never retained or printed. */
	public static Reason mechanicalReason(String sourceLiteral) {
		return switch (sourceLiteral == null ? "" : sourceLiteral) {
			case "DUPLICATE_FACT_ID" -> Reason.DUPLICATE_FACT_ID;
			case "REFERENCE_ONLY_SOURCE" -> Reason.REFERENCE_ONLY_SOURCE;
			case "CROSS_BRANCH_EVIDENCE" -> Reason.CROSS_BRANCH_EVIDENCE;
			case "QUOTE_NOT_IN_RAW_LAYER" -> Reason.QUOTE_NOT_IN_RAW_LAYER;
			case "FIELD_EVIDENCE_REJECTED" -> Reason.FIELD_EVIDENCE_REJECTED;
			case "KEYWORD_BYTE_LIMIT" -> Reason.KEYWORD_BYTE_LIMIT;
			case "MAP_FIELD_LOCKED" -> Reason.MAP_FIELD_LOCKED;
			case "PRICE_PATTERN_REJECTED" -> Reason.PRICE_PATTERN_REJECTED;
			case "HOURS_PATTERN_REJECTED" -> Reason.HOURS_PATTERN_REJECTED;
			case "MENU_CAP" -> Reason.MENU_CAP;
			case "MENU_DUPLICATE" -> Reason.MENU_DUPLICATE;
			case "KEYWORD_COUNT_LIMIT" -> Reason.KEYWORD_COUNT_LIMIT;
			case "FACT_CAP" -> Reason.FACT_CAP;
			default -> {
				report(Stage.EVIDENCE, Branch.DIAGNOSTIC_GAP, Outcome.GAP, Reason.UNCLASSIFIED_REASON);
				yield Reason.UNCLASSIFIED_REASON;
			}
		};
	}

	public static void conflictDecision(MapFirstTypes.ConflictClaim claim, MapFirstConflictPolicy.ConflictStatus status,
			String selectedSource, String literal) {
		try {
			Reason reason = switch (literal == null ? "" : literal) {
				case "invalid_conflict_evidence" -> Reason.INVALID_CONFLICT_EVIDENCE;
				case "single_alternative_warning" -> Reason.SINGLETON;
				case "candidate_not_usable" -> Reason.CANDIDATE_NOT_USABLE;
				case "candidate_fact_cap" -> Reason.CANDIDATE_FACT_CAP;
				case "parking_clause_ambiguous" -> Reason.PARKING_CLAUSE_AMBIGUOUS;
				case "selected_value_not_retained" -> Reason.SELECTED_VALUE_NOT_RETAINED;
				case "priority_source_internally_conflicted" -> Reason.PRIORITY_SOURCE_INTERNALLY_CONFLICTED;
				case "equivalent_values_not_conflict" -> Reason.EQUIVALENT;
				case "official_priority" -> Reason.OFFICIAL_PRIORITY; case "latest_priority" -> Reason.LATEST_PRIORITY;
				case "score_priority" -> Reason.SCORE_PRIORITY; case "provider_order_priority" -> Reason.PROVIDER_ORDER_PRIORITY;
				default -> { report(Stage.CONFLICT, Branch.DIAGNOSTIC_GAP, Outcome.GAP, Reason.UNCLASSIFIED_REASON); yield Reason.UNCLASSIFIED_REASON; }
			};
			report(Stage.CONFLICT, Branch.CONFLICT_DECISION, status.resolved() ? Outcome.PASSED : Outcome.REJECTED,
					reason, field(claim.field()), selectedSource == null ? SourceKind.NONE : MapFirstEvidenceSet.isMap(selectedSource)
							? SourceKind.KAKAO_MAP : SourceKind.GENERAL_WEB, Block.NONE, Coverage.NONE,
					sourceOrdinal(selectedSource), -1, claim.alternatives().size(), selectedSource == null ? 0 : 1, 0, selectedSource != null);
		}
		catch (RuntimeException unavailable) { report(Stage.CONFLICT, Branch.DIAGNOSTIC_GAP, Outcome.GAP, Reason.INVALID_DIAGNOSTIC); }
	}

	/** Only the provider port's closed enum names are accepted, never exception text. */
	public static Reason providerReason(String literal) {
		return switch (literal == null ? "" : literal) {
			case "TIMEOUT" -> Reason.TIMEOUT; case "RATE_LIMITED" -> Reason.RATE_LIMITED;
			case "TRANSPORT_FAILED" -> Reason.TRANSPORT_FAILED; case "INVALID_OUTPUT" -> Reason.INVALID_OUTPUT;
			case "INPUT_LIMIT" -> Reason.INPUT_LIMIT; case "RESPONSE_TOO_LARGE" -> Reason.RESPONSE_TOO_LARGE;
			case "DISABLED" -> Reason.DISABLED; case "MISCONFIGURED" -> Reason.MISCONFIGURED;
			case "ACCESS_BLOCKED" -> Reason.ACCESS_BLOCKED; case "SAFETY_BLOCKED" -> Reason.SAFETY_BLOCKED;
			case "CANCELLED" -> Reason.CANCELLED; case "CALLER_CANCELLED" -> Reason.CALLER_CANCELLED;
			case "DEADLINE" -> Reason.DEADLINE; case "LEASE_LOST" -> Reason.LEASE_LOST;
			case "TAVILY_SERVER_ERROR" -> Reason.TAVILY_SERVER_ERROR;
			case "TAVILY_CLIENT_ERROR" -> Reason.TAVILY_CLIENT_ERROR;
			case "RETRY_AFTER_OUT_OF_POLICY" -> Reason.RETRY_AFTER_OUT_OF_POLICY;
			default -> { report(Stage.MODEL, Branch.DIAGNOSTIC_GAP, Outcome.GAP, Reason.UNCLASSIFIED_REASON); yield Reason.UNCLASSIFIED_REASON; }
		};
	}

	public static final class Scope implements AutoCloseable {
		private final Invocation invocation;
		private final Scope previous;
		private final Thread thread = Thread.currentThread();
		private final boolean owner;
		private boolean closed;
		private Scope(Invocation invocation, boolean owner) {
			this.previous = CURRENT.get(); this.invocation = invocation; this.owner = owner;
			CURRENT.set(this);
		}
		@Override public void close() {
			if (closed )return;
			if (thread != Thread.currentThread() || CURRENT.get() != this) return;
			closed = true;
			try { if (owner && invocation != null) invocation.finish(); }
			finally { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
		}
	}

	public static final class Invocation {
		private final Function<MapFirstDiagnosticEvent, Delivery> sink;
		private final Clock clock;
		private final LongSupplier monotonic;
		private final String trace = UUID.randomUUID().toString();
		private final long started;
		private final AtomicLong sequence = new AtomicLong();
		private final AtomicLong dropped = new AtomicLong();
		private volatile String jobTrace = "NOT_BOUND";
		private volatile int attempt = -1;
		private volatile int callOrdinal = -1;
		private volatile Stage lastStage = Stage.INVOCATION;
		private volatile Outcome terminal = Outcome.UNKNOWN;
		private volatile boolean finished;
		private volatile boolean legacyExcluded;
		private boolean legacyPoison;
		private final java.util.Map<String, Integer> sources = new java.util.LinkedHashMap<>();
		private final java.util.Map<FactIdentity, Integer> facts = new java.util.LinkedHashMap<>();
		private Invocation(Function<MapFirstDiagnosticEvent, Delivery> sink, Clock clock, LongSupplier monotonic) {
			this.sink = sink; this.clock = clock; this.monotonic = monotonic; this.started = monotonic.getAsLong();
		}
		private synchronized <T> int ordinal(java.util.Map<T, Integer> ordinals, T identity, int capacity) {
			if (identity == null || legacyExcluded) return -1;
			Integer existing = ordinals.get(identity);
			if (existing != null) return existing;
			if (ordinals.size() >= capacity || finished) return -1;
			int next = ordinals.size();
			ordinals.put(identity, next);
			return next;
		}
		private synchronized void report(Stage stage, Branch branch, Outcome outcome, Reason reason,
				Field field, SourceKind sourceKind, Block block, Coverage coverage,
				int sourceOrdinal, int factOrdinal, int inputs, int outputs, int bytes, boolean present) {
			if (legacyExcluded) {
				// Keep an explicit unbound poison/reject boundary, but never legacy business results.
				if (reason == Reason.POISON) legacyPoison = true;
				else if (!legacyPoison || stage != Stage.DELIVERY
						|| (branch != Branch.DELIVERY_INTENT && branch != Branch.DELIVERY_RETURN)
						|| (outcome != Outcome.REJECT && reason != Reason.CHANNEL_IO_FAILURE)) return;
			}
			if (finished ){
				// A propagated callback after END must invalidate read-back completeness,
				// not silently disappear behind a previously emitted successful marker.
				drop();
				try {
					long next = sequence.incrementAndGet();
					MapFirstDiagnosticEvent gap = new MapFirstDiagnosticEvent(Kind.GAP,
							jobTrace, trace, next, next, next, 1, clock.millis(), elapsed(), attempt,
							callOrdinal, stage, branch, Outcome.GAP,
							Reason.AFTER_INVOCATION_END, Field.NONE, SourceKind.NONE, Block.NONE,
							Coverage.NONE, -1, -1, 0, 0, 0, false, 0, 0, 0);
					if (sink != null) sink.apply(gap);
				}
				catch (RuntimeException unavailable) { /* No sink acknowledgement: UNKNOWN. */ }
				return;
			}
			if (sequenceLimited(stage, branch) )return;
			long next = sequence.incrementAndGet();
			lastStage = stage;
			if (reason == Reason.ACTUAL_ACK_RETURNED || reason == Reason.ACTUAL_NACK_RETURNED
					|| reason == Reason.ACTUAL_REJECT_RETURNED || reason == Reason.QUERY_RESPONSE_RETURNED)
				terminal = outcome;
			try {
				MapFirstDiagnosticEvent event = new MapFirstDiagnosticEvent(Kind.DECISION,
						jobTrace, trace, next, next, next, 1, clock.millis(), elapsed(), attempt,
						callOrdinal, stage, branch, outcome, reason, field, sourceKind, block,
						coverage, sourceOrdinal, factOrdinal, inputs, outputs, bytes, present, 0, 0, 0);
				Delivery delivery = sink == null ? null : sink.apply(event);
				if (delivery == null || delivery == Delivery.DROPPED) drop();
			}
			catch (RuntimeException observationFailure) { drop(); }
		}
		private boolean sequenceLimited(Stage stage, Branch branch) {
			// Reserve one position for an explicit gap and the final position for END.
			// This limits diagnostics only; the already evaluated business value is unchanged.
			if (sequence.get() < COUNT_CAP - 2) return false;
			drop();
			if (sequence.get() == COUNT_CAP - 2) {
				long next = sequence.incrementAndGet();
				lastStage = stage;
				try {
					MapFirstDiagnosticEvent gap = new MapFirstDiagnosticEvent(Kind.GAP,
							jobTrace, trace, next, next, next, 1, clock.millis(), elapsed(), attempt,
							callOrdinal, stage, branch, Outcome.GAP, Reason.SEQUENCE_LIMIT,
							Field.NONE, SourceKind.NONE, Block.NONE, Coverage.NONE, -1, -1,
							0, 0, 0, false, 0, 0, 0);
					if (sink != null) sink.apply(gap);
				}
				catch (RuntimeException unavailable) { /* Gap unconfirmed: UNKNOWN, never COMPLETE. */ }
			}
			return true;
		}
		private void drop() { dropped.updateAndGet(value -> Math.min(COUNT_CAP, value + 1)); }
		private long elapsed() { return Math.min(86_400_000L, Math.max(0, (monotonic.getAsLong() - started) / 1_000_000)); }
		private synchronized void finish() {
			if (finished )return;
			finished = true;
			sources.clear(); facts.clear();
			long expected = sequence.get();
			try {
				long next = sequence.incrementAndGet();
				MapFirstDiagnosticEvent marker = new MapFirstDiagnosticEvent(Kind.INVOCATION_END,
						jobTrace, trace, next, next, next, 1, clock.millis(), elapsed(), attempt,
						callOrdinal, lastStage, Branch.INVOCATION_CLOSE, terminal,
						Reason.MARKER_UNCONFIRMED, Field.NONE, SourceKind.NONE, Block.NONE,
						Coverage.NONE, -1, -1, 0, 0, 0, false, expected, 0, dropped.get());
				Delivery delivery = sink == null ? null : sink.apply(marker);
				if (delivery == null || delivery == Delivery.DROPPED) drop();
			}
			catch (RuntimeException observationFailure) { drop(); }
		}
	}
}
