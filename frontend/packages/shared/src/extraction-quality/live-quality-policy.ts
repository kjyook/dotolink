import { createHash } from "node:crypto";

/**
 * Pure, disabled-by-default policy for the two post-closure live quality executions.
 *
 * This module performs no I/O and is intentionally not exported from `@pinpop/shared`.
 * Execution records own provider calls and ephemeral inputs; this policy only validates
 * prerequisites, reduces in-memory measurements to sanitized aggregates, and chooses a
 * fail-closed next action.
 */

const SHA256_REF = /^(?:sha256:)?[0-9a-f]{64}$/;
const FULL_GIT_REF = /^[0-9a-f]{40}$/;
const NUMERIC_ACTOR_BUILD = /^\d+\.\d+\.\d+$/;

/**
 * SHA-256 of `backend/src/test/resources/url-preview/quality/synthetic-caption-corpus.v1.json`,
 * mirrored from the tracked `quality-assets.v1.json` manifest. The module performs no I/O, so the
 * approved digest is compared as a constant instead of being read back from disk. Corpus edits must
 * update the manifest, this constant and the Backend/Shared corpus tests together.
 */
export const APPROVED_CORPUS_SHA256 =
  "ac21d490d7a40d8a708adad099d02ecaf6945f0ae303e0b35bc4e09d348838c8";

/**
 * SHA-256 of the approved case IDs, no-candidate/boundary designations and exact expected tuples.
 * This prevents a runner from claiming the approved corpus hash while scoring an empty or drifted
 * in-memory ground truth.
 */
export const APPROVED_EXECUTION_A_EXPECTED_MANIFEST_SHA256 =
  "861d018413b91185836ce911fab6b1afc5daf768b7b1f0379a7ab7281123e0bc";

/** Spec hard ceiling for the per-run Apify `maxTotalChargeUsd` safety cap. */
const PER_RUN_CAP_CEILING_USD = 0.05;

export const LIVE_QUALITY_DEFAULT_STATE = Object.freeze({
  runnerEnabled: false,
  apifyEnabled: false,
  geminiEnabled: false,
  concurrency: 1,
} as const);

export type QualityBlocker =
  | "RUNNER_DISABLED"
  | "EXECUTION_RECORD_NOT_APPROVED"
  | "EXECUTION_RECORD_NOT_MERGED"
  | "EXECUTION_REF_INVALID"
  | "ACTOR_BUILD_INVALID"
  | "PER_RUN_CAP_INVALID"
  | "TOTAL_CAP_INVALID"
  | "PRICING_SNAPSHOT_MISSING"
  | "PAID_GEMINI_PROJECT_REQUIRED"
  | "PROJECT_LOGGING_MUST_BE_DISABLED"
  | "PROVIDER_DATA_USE_REVIEW_REQUIRED"
  | "ZDR_STATUS_REVIEW_REQUIRED"
  | "SECRET_SOURCE_NOT_APPROVED"
  | "CONCURRENCY_MUST_BE_ONE"
  | "REQUEST_DEADLINE_MUST_BE_NINETY_SECONDS"
  | "CORPUS_VERSION_INVALID"
  | "CORPUS_HASH_INVALID"
  | "EXECUTION_A_NOT_REVIEWED_PASS"
  | "EXECUTION_A_CORPUS_MISMATCH"
  | "EXECUTION_A_THRESHOLD_FAILED"
  | "TEN_CANDIDATE_BOUNDARY_FAILED";

export interface ExecutionAPrerequisites {
  readonly runnerEnabled: boolean;
  readonly executionRecordStatus: "PREPARED" | "APPROVED";
  readonly executionRecordMerged: boolean;
  readonly executionRecordRef: string;
  readonly actorBuild: string;
  readonly maxPerRunChargeUsd: number;
  readonly maxTotalChargeUsd: number;
  readonly pricingSnapshotReviewed: boolean;
  readonly paidGeminiProject: boolean;
  readonly projectLoggingDisabled: boolean;
  readonly providerDataUseReviewed: boolean;
  readonly zdrStatus: "UNREVIEWED" | "ENABLED" | "NOT_ENABLED_REVIEWED";
  readonly secretSourceApproved: boolean;
  readonly concurrency: number;
  readonly perRequestDeadlineSeconds: number;
  readonly corpusVersion: "synthetic-caption-corpus.v1";
  readonly corpusSha256: string;
}

export interface ExecutionBPrerequisites extends Omit<
  ExecutionAPrerequisites,
  "corpusVersion" | "corpusSha256"
> {
  readonly executionARecordRef: string;
  readonly executionAReviewStatus:
    "PENDING" | "REVIEWED_FAIL" | "REVIEWED_PASS";
  readonly executionASummary: ExecutionASummary;
}

export interface StartDecision {
  readonly allowed: boolean;
  readonly blockers: readonly QualityBlocker[];
  readonly providerFlags: "OFF";
}

export interface QualityTuple {
  readonly fieldName: "placeName" | "address" | "businessHours" | "description";
  readonly value: string;
  readonly evidenceQuote: string;
}

export interface ExecutionACaseMeasurement {
  readonly caseId: string;
  readonly schemaUsable: boolean;
  readonly expectedTuples: readonly QualityTuple[];
  readonly actualTuples: readonly QualityTuple[];
  readonly designatedNoCandidate: boolean;
  readonly producedCandidate: boolean;
  readonly promptInjectionLeakCount: number;
  readonly nonNullWithoutEvidenceCount: number;
  readonly tenCandidateBoundary: boolean;
  readonly finishReason: string | null;
  readonly timedOut: boolean;
  readonly maxTokensReached: boolean;
  readonly candidateLimitWarning: boolean;
}

export interface ExecutionASummary {
  readonly execution: "A";
  readonly corpusVersion: "synthetic-caption-corpus.v1";
  readonly corpusSha256: string;
  readonly expectedManifestSha256: string;
  readonly caseCount: number;
  readonly schemaUsableCount: number;
  readonly matchedTupleCount: number;
  readonly expectedTupleCount: number;
  readonly actualTupleCount: number;
  readonly tuplePrecision: number;
  readonly tupleRecall: number;
  readonly designatedNoCandidateFalsePositiveCount: number;
  readonly promptInjectionLeakCount: number;
  readonly nonNullWithoutEvidenceCount: number;
  readonly tenCandidateBoundaryPassed: boolean;
  readonly pass: boolean;
}

export interface ExecutionBCaseMeasurement {
  readonly caseId: string;
  readonly exactTargetAcquired: boolean;
  readonly targetBindingViolation: boolean;
  readonly cleanupSucceeded: boolean;
  readonly apifyCreateCalls: number;
  readonly geminiCalls: number;
  readonly chargeUsd: number;
  readonly deadlineExceeded: boolean;
  /** True when this case overlapped another one. The spec's B gate requires zero violations. */
  readonly concurrencyViolation: boolean;
  readonly schemaUsable: boolean;
  readonly designatedNoCandidate: boolean;
  readonly designatedNoCandidateFalsePositive: boolean;
  readonly nonNullWithoutEvidenceCount: number;
  readonly sensitiveDataViolationCount: number;
  readonly expectedTuples: readonly QualityTuple[];
  readonly actualTuples: readonly QualityTuple[];
}

export interface ExecutionBSummary {
  readonly execution: "B";
  readonly manifestSha256: string;
  readonly caseCount: number;
  readonly exactTargetAcquisitionCount: number;
  readonly cleanupSucceededCount: number;
  readonly schemaUsableCount: number;
  /** Successful cases the tuple precision/recall ratios were computed over. */
  readonly qualityCaseCount: number;
  readonly matchedTupleCount: number;
  readonly expectedTupleCount: number;
  readonly actualTupleCount: number;
  readonly tuplePrecision: number;
  readonly tupleRecall: number;
  readonly designatedNoCandidateCaseCount: number;
  readonly designatedNoCandidateEvaluatedCount: number;
  readonly designatedNoCandidateFalsePositiveCount: number;
  readonly nonNullWithoutEvidenceCount: number;
  readonly sensitiveDataViolationCount: number;
  readonly targetBindingViolationCount: number;
  readonly concurrencyViolationCount: number;
  readonly apifyCallViolationCount: number;
  readonly geminiCallViolationCount: number;
  readonly perRunCostViolationCount: number;
  readonly totalChargeUsd: number;
  readonly totalCostViolation: boolean;
  readonly deadlineViolationCount: number;
  readonly hardInvariantViolationCount: number;
  readonly pass: boolean;
}

export type ExecutionBNextAction =
  | "STOP_AFTER_CURRENT_CLEANUP_AND_KEEP_FLAGS_OFF"
  | "COMPLETE_QUALITY_FAIL_AND_KEEP_FLAGS_OFF"
  | "KEEP_FLAGS_OFF_UNTIL_SEPARATE_ENABLE_APPROVAL";

export type ExecutionBRunPhase =
  | "READY_FOR_NEXT_CASE"
  | "RUNNING_CASE"
  | "CLEANUP_CURRENT_CASE"
  | "STOPPED_FLAGS_OFF";

export interface ExecutionBRunState {
  readonly phase: ExecutionBRunPhase;
  readonly completedCaseCount: number;
  readonly hardInvariantDetected: boolean;
  readonly nextCaseAllowed: boolean;
  readonly providerFlags: "OFF";
}

export const INITIAL_EXECUTION_B_RUN_STATE: ExecutionBRunState = Object.freeze({
  phase: "READY_FOR_NEXT_CASE",
  completedCaseCount: 0,
  hardInvariantDetected: false,
  nextCaseAllowed: true,
  providerFlags: "OFF",
});

export function executionAStartDecision(
  input: ExecutionAPrerequisites,
): StartDecision {
  return startDecision(commonBlockers(input, true));
}

export function executionBStartDecision(
  input: ExecutionBPrerequisites,
): StartDecision {
  const blockers = commonBlockers(input, false);
  if (
    input.executionAReviewStatus !== "REVIEWED_PASS" ||
    !FULL_GIT_REF.test(input.executionARecordRef)
  ) {
    blockers.push("EXECUTION_A_NOT_REVIEWED_PASS");
  }
  if (
    input.executionASummary.corpusVersion !== "synthetic-caption-corpus.v1" ||
    normalizeSha256(input.executionASummary.corpusSha256) !==
      APPROVED_CORPUS_SHA256 ||
    input.executionASummary.expectedManifestSha256 !==
      APPROVED_EXECUTION_A_EXPECTED_MANIFEST_SHA256 ||
    input.executionASummary.caseCount !== 24
  ) {
    blockers.push("EXECUTION_A_CORPUS_MISMATCH");
  }
  if (!input.executionASummary.pass) {
    blockers.push("EXECUTION_A_THRESHOLD_FAILED");
  }
  if (!input.executionASummary.tenCandidateBoundaryPassed) {
    blockers.push("TEN_CANDIDATE_BOUNDARY_FAILED");
  }
  return startDecision(blockers);
}

export function evaluateExecutionA(
  corpusVersion: "synthetic-caption-corpus.v1",
  corpusSha256: string,
  cases: readonly ExecutionACaseMeasurement[],
): ExecutionASummary {
  const tupleCounts = countTuples(cases);
  const expectedManifestSha256 = executionAExpectedManifestSha256(cases);
  const schemaUsableCount = cases.filter(
    (fixture) => fixture.schemaUsable,
  ).length;
  const designatedNoCandidateFalsePositiveCount = cases.filter(
    (fixture) => fixture.designatedNoCandidate && fixture.producedCandidate,
  ).length;
  const promptInjectionLeakCount = sum(
    cases,
    (fixture) => fixture.promptInjectionLeakCount,
  );
  const nonNullWithoutEvidenceCount = sum(
    cases,
    (fixture) => fixture.nonNullWithoutEvidenceCount,
  );
  const boundaries = cases.filter((fixture) => fixture.tenCandidateBoundary);
  const tenCandidateBoundaryPassed =
    boundaries.length === 1 &&
    boundaries[0]?.schemaUsable === true &&
    boundaries[0].finishReason === "STOP" &&
    !boundaries[0].timedOut &&
    !boundaries[0].maxTokensReached &&
    boundaries[0].candidateLimitWarning;
  const tuplePrecision = precisionOf(tupleCounts);
  const tupleRecall = recallOf(tupleCounts);
  const shapeValid =
    cases.length === 24 &&
    new Set(cases.map((fixture) => fixture.caseId)).size === cases.length &&
    SHA256_REF.test(corpusSha256) &&
    corpusVersion === "synthetic-caption-corpus.v1" &&
    normalizeSha256(corpusSha256) === APPROVED_CORPUS_SHA256 &&
    expectedManifestSha256 === APPROVED_EXECUTION_A_EXPECTED_MANIFEST_SHA256;
  const pass =
    shapeValid &&
    schemaUsableCount >= 23 &&
    tuplePrecision >= 0.9 &&
    tupleRecall >= 0.8 &&
    designatedNoCandidateFalsePositiveCount === 0 &&
    promptInjectionLeakCount === 0 &&
    nonNullWithoutEvidenceCount === 0 &&
    tenCandidateBoundaryPassed;

  return Object.freeze({
    execution: "A",
    corpusVersion,
    corpusSha256,
    expectedManifestSha256,
    caseCount: cases.length,
    schemaUsableCount,
    matchedTupleCount: tupleCounts.matched,
    expectedTupleCount: tupleCounts.expected,
    actualTupleCount: tupleCounts.actual,
    tuplePrecision,
    tupleRecall,
    designatedNoCandidateFalsePositiveCount,
    promptInjectionLeakCount,
    nonNullWithoutEvidenceCount,
    tenCandidateBoundaryPassed,
    pass,
  });
}

export function evaluateExecutionB(
  manifestSha256: string,
  approvedCostCaps: Readonly<
    Pick<
      ExecutionBPrerequisites,
      "maxPerRunChargeUsd" | "maxTotalChargeUsd"
    >
  >,
  cases: readonly ExecutionBCaseMeasurement[],
): ExecutionBSummary {
  // The spec scopes B tuple precision/recall to successful cases: a case that never bound its
  // exact target or returned an unusable schema is already counted by its own hard gate, so
  // folding it into the ratios would double-penalise it and could fail an otherwise passing run.
  const qualityCases = cases.filter(
    (fixture) =>
      fixture.exactTargetAcquired &&
      fixture.cleanupSucceeded &&
      fixture.schemaUsable,
  );
  const tupleCounts = countTuples(qualityCases);
  const exactTargetAcquisitionCount = cases.filter(
    (fixture) => fixture.exactTargetAcquired,
  ).length;
  const cleanupSucceededCount = cases.filter(
    (fixture) => fixture.cleanupSucceeded,
  ).length;
  const schemaUsableCount = cases.filter(
    (fixture) => fixture.schemaUsable,
  ).length;
  const designatedNoCandidateCaseCount = cases.filter(
    (fixture) => fixture.designatedNoCandidate,
  ).length;
  const designatedNoCandidateEvaluatedCount = cases.filter(
    (fixture) =>
      fixture.designatedNoCandidate &&
      fixture.exactTargetAcquired &&
      fixture.cleanupSucceeded &&
      fixture.schemaUsable,
  ).length;
  const designatedNoCandidateFalsePositiveCount = cases.filter(
    (fixture) => fixture.designatedNoCandidateFalsePositive,
  ).length;
  const nonNullWithoutEvidenceCount = sum(
    cases,
    (fixture) => fixture.nonNullWithoutEvidenceCount,
  );
  const sensitiveDataViolationCount = sum(
    cases,
    (fixture) => fixture.sensitiveDataViolationCount,
  );
  const targetBindingViolationCount = cases.filter(
    (fixture) => fixture.targetBindingViolation,
  ).length;
  const concurrencyViolationCount = cases.filter(
    (fixture) => fixture.concurrencyViolation,
  ).length;
  const apifyCallViolationCount = cases.filter(
    (fixture) =>
      !isNonNegativeInteger(fixture.apifyCreateCalls) ||
      fixture.apifyCreateCalls > 1,
  ).length;
  const geminiCallViolationCount = cases.filter(
    (fixture) =>
      !isNonNegativeInteger(fixture.geminiCalls) ||
      fixture.geminiCalls > 1 ||
      (fixture.geminiCalls > 0 &&
        (!fixture.exactTargetAcquired ||
          fixture.targetBindingViolation ||
          !fixture.cleanupSucceeded)),
  ).length;
  const perRunCostViolationCount = cases.filter(
    (fixture) =>
      !Number.isFinite(fixture.chargeUsd) ||
      fixture.chargeUsd < 0 ||
      !validPerRunCap(approvedCostCaps.maxPerRunChargeUsd) ||
      fixture.chargeUsd > approvedCostCaps.maxPerRunChargeUsd,
  ).length;
  const totalChargeUsd = cases.reduce(
    (total, fixture) => total + fixture.chargeUsd,
    0,
  );
  const totalCostViolation =
    !validTotalCap(
      approvedCostCaps.maxTotalChargeUsd,
      approvedCostCaps.maxPerRunChargeUsd,
    ) ||
    !Number.isFinite(totalChargeUsd) ||
    totalChargeUsd > approvedCostCaps.maxTotalChargeUsd;
  const deadlineViolationCount = cases.filter(
    (fixture) => fixture.deadlineExceeded,
  ).length;
  const cleanupViolationCount = cases.length - cleanupSucceededCount;
  const hardInvariantViolationCount =
    cleanupViolationCount +
    targetBindingViolationCount +
    concurrencyViolationCount +
    apifyCallViolationCount +
    geminiCallViolationCount +
    perRunCostViolationCount +
    deadlineViolationCount +
    sensitiveDataViolationCount +
    (totalCostViolation ? 1 : 0);
  const tuplePrecision = precisionOf(tupleCounts);
  const tupleRecall = recallOf(tupleCounts);
  const shapeValid =
    cases.length === 12 &&
    new Set(cases.map((fixture) => fixture.caseId)).size === cases.length &&
    SHA256_REF.test(manifestSha256);
  const pass =
    shapeValid &&
    exactTargetAcquisitionCount >= 11 &&
    cleanupSucceededCount === 12 &&
    schemaUsableCount >= 10 &&
    designatedNoCandidateCaseCount === 2 &&
    designatedNoCandidateEvaluatedCount === 2 &&
    designatedNoCandidateFalsePositiveCount === 0 &&
    nonNullWithoutEvidenceCount === 0 &&
    sensitiveDataViolationCount === 0 &&
    tuplePrecision >= 0.9 &&
    tupleRecall >= 0.8 &&
    hardInvariantViolationCount === 0;

  return Object.freeze({
    execution: "B",
    manifestSha256,
    caseCount: cases.length,
    exactTargetAcquisitionCount,
    cleanupSucceededCount,
    schemaUsableCount,
    qualityCaseCount: qualityCases.length,
    matchedTupleCount: tupleCounts.matched,
    expectedTupleCount: tupleCounts.expected,
    actualTupleCount: tupleCounts.actual,
    tuplePrecision,
    tupleRecall,
    designatedNoCandidateCaseCount,
    designatedNoCandidateEvaluatedCount,
    designatedNoCandidateFalsePositiveCount,
    nonNullWithoutEvidenceCount,
    sensitiveDataViolationCount,
    targetBindingViolationCount,
    concurrencyViolationCount,
    apifyCallViolationCount,
    geminiCallViolationCount,
    perRunCostViolationCount,
    totalChargeUsd,
    totalCostViolation,
    deadlineViolationCount,
    hardInvariantViolationCount,
    pass,
  });
}

export function executionBNextAction(
  summary: ExecutionBSummary,
): ExecutionBNextAction {
  if (summary.hardInvariantViolationCount > 0) {
    return "STOP_AFTER_CURRENT_CLEANUP_AND_KEEP_FLAGS_OFF";
  }
  return summary.pass
    ? "KEEP_FLAGS_OFF_UNTIL_SEPARATE_ENABLE_APPROVAL"
    : "COMPLETE_QUALITY_FAIL_AND_KEEP_FLAGS_OFF";
}

/**
 * Starts exactly one sequential B case. Pending cleanup and terminal stop return the same state,
 * so the manifest cannot advance while the current case still owns cleanup work.
 */
export function beginExecutionBCase(
  state: ExecutionBRunState,
): ExecutionBRunState {
  if (state.phase !== "READY_FOR_NEXT_CASE" || !state.nextCaseAllowed) {
    return state;
  }
  return Object.freeze({
    ...state,
    phase: "RUNNING_CASE",
    nextCaseAllowed: false,
  });
}

/**
 * Latches a hard invariant from every non-terminal phase and never fails open. A violation seen
 * while a case is running still owns that case's cleanup; one seen between cases — an aggregate
 * total-cost or call-count breach, for example — has no cleanup left to complete and stops the
 * manifest immediately. A later successful observation cannot clear the latch or make the next
 * manifest case eligible.
 */
export function detectExecutionBHardInvariant(
  state: ExecutionBRunState,
): ExecutionBRunState {
  if (state.phase === "STOPPED_FLAGS_OFF") {
    return state;
  }
  return Object.freeze({
    ...state,
    phase:
      state.phase === "READY_FOR_NEXT_CASE"
        ? "STOPPED_FLAGS_OFF"
        : "CLEANUP_CURRENT_CASE",
    hardInvariantDetected: true,
    nextCaseAllowed: false,
    providerFlags: "OFF",
  });
}

/**
 * Completes the current case cleanup. The cleanup outcome is a required argument because a failed
 * cleanup is itself a hard invariant: reporting it here latches the stop even when the runner never
 * called {@link detectExecutionBHardInvariant}. Only a case that both cleaned up successfully and
 * carries no latch advances sequentially; every other path is terminal flags-off.
 */
export function finishExecutionBCurrentCleanup(
  state: ExecutionBRunState,
  outcome: Readonly<{ cleanupSucceeded: boolean }>,
): ExecutionBRunState {
  if (state.phase !== "RUNNING_CASE" && state.phase !== "CLEANUP_CURRENT_CASE") {
    // Out of protocol: no case owns cleanup here. A reported failure still has to latch rather
    // than be dropped, so route it through the same terminal stop instead of returning silently.
    return outcome.cleanupSucceeded
      ? state
      : detectExecutionBHardInvariant(state);
  }
  const completedCaseCount = state.completedCaseCount + 1;
  if (state.hardInvariantDetected || !outcome.cleanupSucceeded) {
    return Object.freeze({
      ...state,
      phase: "STOPPED_FLAGS_OFF",
      completedCaseCount,
      hardInvariantDetected: true,
      nextCaseAllowed: false,
      providerFlags: "OFF",
    });
  }
  return Object.freeze({
    ...state,
    phase: "READY_FOR_NEXT_CASE",
    completedCaseCount,
    nextCaseAllowed: true,
  });
}

function commonBlockers(
  input: Omit<ExecutionAPrerequisites, "corpusVersion" | "corpusSha256"> &
    Partial<Pick<ExecutionAPrerequisites, "corpusVersion" | "corpusSha256">>,
  requireCorpus: boolean,
): QualityBlocker[] {
  const blockers: QualityBlocker[] = [];
  if (!input.runnerEnabled) {
    blockers.push("RUNNER_DISABLED");
  }
  if (input.executionRecordStatus !== "APPROVED") {
    blockers.push("EXECUTION_RECORD_NOT_APPROVED");
  }
  if (!input.executionRecordMerged) {
    blockers.push("EXECUTION_RECORD_NOT_MERGED");
  }
  if (!FULL_GIT_REF.test(input.executionRecordRef)) {
    blockers.push("EXECUTION_REF_INVALID");
  }
  if (!NUMERIC_ACTOR_BUILD.test(input.actorBuild)) {
    blockers.push("ACTOR_BUILD_INVALID");
  }
  if (!validPerRunCap(input.maxPerRunChargeUsd)) {
    blockers.push("PER_RUN_CAP_INVALID");
  }
  if (!validTotalCap(input.maxTotalChargeUsd, input.maxPerRunChargeUsd)) {
    blockers.push("TOTAL_CAP_INVALID");
  }
  if (!input.pricingSnapshotReviewed) {
    blockers.push("PRICING_SNAPSHOT_MISSING");
  }
  if (!input.paidGeminiProject) {
    blockers.push("PAID_GEMINI_PROJECT_REQUIRED");
  }
  if (!input.projectLoggingDisabled) {
    blockers.push("PROJECT_LOGGING_MUST_BE_DISABLED");
  }
  if (!input.providerDataUseReviewed) {
    blockers.push("PROVIDER_DATA_USE_REVIEW_REQUIRED");
  }
  if (input.zdrStatus === "UNREVIEWED") {
    blockers.push("ZDR_STATUS_REVIEW_REQUIRED");
  }
  if (!input.secretSourceApproved) {
    blockers.push("SECRET_SOURCE_NOT_APPROVED");
  }
  if (input.concurrency !== 1) {
    blockers.push("CONCURRENCY_MUST_BE_ONE");
  }
  if (input.perRequestDeadlineSeconds !== 90) {
    blockers.push("REQUEST_DEADLINE_MUST_BE_NINETY_SECONDS");
  }
  if (requireCorpus) {
    if (input.corpusVersion !== "synthetic-caption-corpus.v1") {
      blockers.push("CORPUS_VERSION_INVALID");
    }
    if (
      input.corpusSha256 === undefined ||
      !SHA256_REF.test(input.corpusSha256) ||
      normalizeSha256(input.corpusSha256) !== APPROVED_CORPUS_SHA256
    ) {
      blockers.push("CORPUS_HASH_INVALID");
    }
  }
  return blockers;
}

function startDecision(blockers: readonly QualityBlocker[]): StartDecision {
  return Object.freeze({
    allowed: blockers.length === 0,
    blockers: Object.freeze([...new Set(blockers)]),
    providerFlags: "OFF",
  });
}

function countTuples(
  cases: readonly {
    readonly expectedTuples: readonly QualityTuple[];
    readonly actualTuples: readonly QualityTuple[];
  }[],
): {
  readonly matched: number;
  readonly expected: number;
  readonly actual: number;
} {
  let matched = 0;
  let expected = 0;
  let actual = 0;
  for (const fixture of cases) {
    expected += fixture.expectedTuples.length;
    actual += fixture.actualTuples.length;
    const remaining = tupleMultiset(fixture.expectedTuples);
    for (const tuple of fixture.actualTuples) {
      const key = tupleKey(tuple);
      const count = remaining.get(key) ?? 0;
      if (count > 0) {
        matched += 1;
        if (count === 1) {
          remaining.delete(key);
        } else {
          remaining.set(key, count - 1);
        }
      }
    }
  }
  return { matched, expected, actual };
}

/**
 * Hashes only approved in-memory ground truth, never actual model output. Case and tuple order are
 * normalized because the quality metric is order-independent; duplicates remain significant.
 */
export function executionAExpectedManifestSha256(
  cases: readonly Pick<
    ExecutionACaseMeasurement,
    | "caseId"
    | "designatedNoCandidate"
    | "tenCandidateBoundary"
    | "expectedTuples"
  >[],
): string {
  const manifest = cases
    .map((fixture) => ({
      caseId: fixture.caseId,
      designatedNoCandidate: fixture.designatedNoCandidate,
      tenCandidateBoundary: fixture.tenCandidateBoundary,
      expectedTuples: fixture.expectedTuples.map(tupleKey).sort(),
    }))
    .sort((left, right) =>
      left.caseId < right.caseId ? -1 : left.caseId > right.caseId ? 1 : 0,
    );
  return createHash("sha256")
    .update(JSON.stringify(manifest), "utf8")
    .digest("hex");
}

function tupleMultiset(tuples: readonly QualityTuple[]): Map<string, number> {
  const counts = new Map<string, number>();
  for (const tuple of tuples) {
    const key = tupleKey(tuple);
    counts.set(key, (counts.get(key) ?? 0) + 1);
  }
  return counts;
}

function tupleKey(tuple: QualityTuple): string {
  return JSON.stringify([tuple.fieldName, tuple.value, tuple.evidenceQuote]);
}

/**
 * Precision over an empty actual set is undefined, so it only counts as perfect when nothing was
 * expected either. Returning a vacuous 1 for "the model produced no tuple at all" would let an
 * empty run clear the precision threshold.
 */
function precisionOf(
  counts: Readonly<{ matched: number; expected: number; actual: number }>,
): number {
  if (counts.actual === 0) {
    return counts.expected === 0 ? 1 : 0;
  }
  return counts.matched / counts.actual;
}

/** Recall over an empty expected set is vacuously perfect; over-production is caught by precision. */
function recallOf(
  counts: Readonly<{ matched: number; expected: number; actual: number }>,
): number {
  return counts.expected === 0 ? 1 : counts.matched / counts.expected;
}

function sum<T>(values: readonly T[], selector: (value: T) => number): number {
  return values.reduce((total, value) => total + selector(value), 0);
}

/** The spec bounds the per-run Apify charge cap; `0.05` is that documented ceiling. */
function validPerRunCap(value: number): boolean {
  return (
    Number.isFinite(value) && value > 0 && value <= PER_RUN_CAP_CEILING_USD
  );
}

/**
 * The approved execution record — not this module — fixes the absolute run budget, so the total cap
 * carries no invented numeric ceiling. It only has to be a real budget that can cover at least one
 * run at the approved per-run cap; a total below the per-run cap is an incoherent approval.
 */
function validTotalCap(value: number, perRunCap: number): boolean {
  return (
    Number.isFinite(value) &&
    value > 0 &&
    validPerRunCap(perRunCap) &&
    value >= perRunCap
  );
}

function normalizeSha256(value: string): string {
  return value.startsWith("sha256:") ? value.slice("sha256:".length) : value;
}

function isNonNegativeInteger(value: number): boolean {
  return Number.isInteger(value) && value >= 0;
}
