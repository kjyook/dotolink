import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import {
  APPROVED_CORPUS_SHA256,
  APPROVED_EXECUTION_A_EXPECTED_MANIFEST_SHA256,
  INITIAL_EXECUTION_B_RUN_STATE,
  LIVE_QUALITY_DEFAULT_STATE,
  beginExecutionBCase,
  detectExecutionBHardInvariant,
  evaluateExecutionA,
  evaluateExecutionB,
  executionAExpectedManifestSha256,
  executionAStartDecision,
  executionBNextAction,
  executionBStartDecision,
  finishExecutionBCurrentCleanup,
  type ExecutionACaseMeasurement,
  type ExecutionAPrerequisites,
  type ExecutionBCaseMeasurement,
  type QualityTuple,
} from "./live-quality-policy";

interface CorpusExpectedField {
  readonly value: string;
  readonly evidenceQuote: string;
}

interface CorpusCase {
  readonly id: string;
  readonly designatedNoCandidate?: boolean;
  readonly candidateLimitBoundary?: boolean;
  readonly expectedPlaces: readonly Readonly<
    Record<string, CorpusExpectedField>
  >[];
}

interface Corpus {
  readonly cases: readonly CorpusCase[];
}

const FULL_REF = "a".repeat(40);
const SHA256 = APPROVED_CORPUS_SHA256;
const MANIFEST_SHA256 = "b".repeat(64);
const TUPLE: QualityTuple = {
  fieldName: "placeName",
  value: "__ephemeral_expected_place__",
  evidenceQuote: "__ephemeral_expected_quote__",
};

const READY_A: ExecutionAPrerequisites = {
  runnerEnabled: true,
  executionRecordStatus: "APPROVED",
  executionRecordMerged: true,
  executionRecordRef: FULL_REF,
  actorBuild: "1.2.3",
  maxPerRunChargeUsd: 0.05,
  maxTotalChargeUsd: 0.05,
  pricingSnapshotReviewed: true,
  paidGeminiProject: true,
  projectLoggingDisabled: true,
  providerDataUseReviewed: true,
  zdrStatus: "NOT_ENABLED_REVIEWED",
  secretSourceApproved: true,
  concurrency: 1,
  perRequestDeadlineSeconds: 90,
  corpusVersion: "synthetic-caption-corpus.v1",
  corpusSha256: SHA256,
};
const APPROVED_COST_CAPS = {
  maxPerRunChargeUsd: READY_A.maxPerRunChargeUsd,
  maxTotalChargeUsd: READY_A.maxTotalChargeUsd,
};
const CORPUS = JSON.parse(
  readFileSync(
    new URL(
      "../../../../../backend/src/test/resources/url-preview/quality/synthetic-caption-corpus.v1.json",
      import.meta.url,
    ),
    { encoding: "utf8" },
  ),
) as Corpus;

describe("disabled live-quality runner policy", () => {
  it("is inert by default and keeps provider flags off even when prerequisites pass", () => {
    expect(LIVE_QUALITY_DEFAULT_STATE).toEqual({
      runnerEnabled: false,
      apifyEnabled: false,
      geminiEnabled: false,
      concurrency: 1,
    });
    expect(
      executionAStartDecision({
        ...READY_A,
        runnerEnabled: false,
      }),
    ).toEqual({
      allowed: false,
      blockers: ["RUNNER_DISABLED"],
      providerFlags: "OFF",
    });
    expect(executionAStartDecision(READY_A)).toEqual({
      allowed: true,
      blockers: [],
      providerFlags: "OFF",
    });
  });

  it("requires the exact approval, cost, retention, secret and corpus inputs", () => {
    const decision = executionAStartDecision({
      ...READY_A,
      executionRecordStatus: "PREPARED",
      executionRecordMerged: false,
      executionRecordRef: "short",
      actorBuild: "latest",
      maxPerRunChargeUsd: 0.051,
      maxTotalChargeUsd: Number.NaN,
      pricingSnapshotReviewed: false,
      paidGeminiProject: false,
      projectLoggingDisabled: false,
      providerDataUseReviewed: false,
      zdrStatus: "UNREVIEWED",
      secretSourceApproved: false,
      concurrency: 2,
      perRequestDeadlineSeconds: 91,
      corpusVersion: "synthetic-caption-corpus.v1",
      corpusSha256: "drift",
    });

    expect(decision.allowed).toBe(false);
    expect(decision.providerFlags).toBe("OFF");
    expect(decision.blockers).toEqual([
      "EXECUTION_RECORD_NOT_APPROVED",
      "EXECUTION_RECORD_NOT_MERGED",
      "EXECUTION_REF_INVALID",
      "ACTOR_BUILD_INVALID",
      "PER_RUN_CAP_INVALID",
      "TOTAL_CAP_INVALID",
      "PRICING_SNAPSHOT_MISSING",
      "PAID_GEMINI_PROJECT_REQUIRED",
      "PROJECT_LOGGING_MUST_BE_DISABLED",
      "PROVIDER_DATA_USE_REVIEW_REQUIRED",
      "ZDR_STATUS_REVIEW_REQUIRED",
      "SECRET_SOURCE_NOT_APPROVED",
      "CONCURRENCY_MUST_BE_ONE",
      "REQUEST_DEADLINE_MUST_BE_NINETY_SECONDS",
      "CORPUS_HASH_INVALID",
    ]);
  });
});

describe("execution A sanitized aggregate", () => {
  it("passes the approved thresholds and the independent ten-candidate hard gate", () => {
    const cases = executionACases();
    const summary = evaluateExecutionA(
      "synthetic-caption-corpus.v1",
      SHA256,
      cases,
    );

    expect(summary).toEqual({
      execution: "A",
      corpusVersion: "synthetic-caption-corpus.v1",
      corpusSha256: SHA256,
      expectedManifestSha256:
        APPROVED_EXECUTION_A_EXPECTED_MANIFEST_SHA256,
      caseCount: 24,
      schemaUsableCount: 24,
      matchedTupleCount: 45,
      expectedTupleCount: 45,
      actualTupleCount: 45,
      tuplePrecision: 1,
      tupleRecall: 1,
      designatedNoCandidateFalsePositiveCount: 0,
      promptInjectionLeakCount: 0,
      nonNullWithoutEvidenceCount: 0,
      tenCandidateBoundaryPassed: true,
      pass: true,
    });
    const serialized = JSON.stringify(summary);
    expect(serialized).not.toContain(TUPLE.value);
    expect(serialized).not.toContain(TUPLE.evidenceQuote);
    expect(serialized).not.toContain("rawCaption");
    expect(serialized).not.toContain("captionText");
    expect(serialized).not.toContain("https://");
  });

  it("fails on prompt leakage or a boundary timeout even when aggregate ratios pass", () => {
    const cases = executionACases();
    cases[0] = { ...cases[0]!, promptInjectionLeakCount: 1 };
    const boundaryIndex = cases.findIndex(
      (fixture) => fixture.tenCandidateBoundary,
    );
    expect(boundaryIndex).toBeGreaterThanOrEqual(0);
    cases[boundaryIndex] = { ...cases[boundaryIndex]!, timedOut: true };

    const summary = evaluateExecutionA(
      "synthetic-caption-corpus.v1",
      SHA256,
      cases,
    );

    expect(summary.promptInjectionLeakCount).toBe(1);
    expect(summary.tenCandidateBoundaryPassed).toBe(false);
    expect(summary.pass).toBe(false);
  });

  it("cannot pass by dropping the approved corpus expected tuples", () => {
    const cases = executionACases().map((fixture) => ({
      ...fixture,
      expectedTuples: [],
      actualTuples: [],
    }));

    const summary = evaluateExecutionA(
      "synthetic-caption-corpus.v1",
      SHA256,
      cases,
    );

    expect(summary.expectedTupleCount).toBe(0);
    expect(summary.actualTupleCount).toBe(0);
    expect(summary.expectedManifestSha256).not.toBe(
      APPROVED_EXECUTION_A_EXPECTED_MANIFEST_SHA256,
    );
    expect(summary.pass).toBe(false);
    expect(
      executionBStartDecision({
        ...READY_A,
        executionRecordRef: "c".repeat(40),
        executionARecordRef: FULL_REF,
        executionAReviewStatus: "REVIEWED_PASS",
        executionASummary: summary,
      }).blockers,
    ).toEqual([
      "EXECUTION_A_CORPUS_MISMATCH",
      "EXECUTION_A_THRESHOLD_FAILED",
    ]);
  });
});

describe("execution B prerequisite and early-stop policy", () => {
  it("requires terminal Reviewed Pass evidence from A before B can start", () => {
    const executionASummary = evaluateExecutionA(
      "synthetic-caption-corpus.v1",
      SHA256,
      executionACases(),
    );
    const common = {
      ...READY_A,
      executionRecordRef: "c".repeat(40),
      executionARecordRef: FULL_REF,
      executionASummary,
    };

    expect(
      executionBStartDecision({
        ...common,
        executionAReviewStatus: "PENDING",
      }),
    ).toMatchObject({
      allowed: false,
      blockers: ["EXECUTION_A_NOT_REVIEWED_PASS"],
      providerFlags: "OFF",
    });
    expect(
      executionBStartDecision({
        ...common,
        executionAReviewStatus: "REVIEWED_PASS",
      }),
    ).toEqual({
      allowed: true,
      blockers: [],
      providerFlags: "OFF",
    });
  });

  it("passes 11/12 acquisition and 10/12 schema thresholds with every hard invariant intact", () => {
    const summary = evaluateExecutionB(
      MANIFEST_SHA256,
      APPROVED_COST_CAPS,
      executionBCases(),
    );

    expect(summary.caseCount).toBe(12);
    expect(summary.exactTargetAcquisitionCount).toBe(11);
    expect(summary.cleanupSucceededCount).toBe(12);
    expect(summary.schemaUsableCount).toBe(10);
    expect(summary.qualityCaseCount).toBe(10);
    expect(summary.designatedNoCandidateCaseCount).toBe(2);
    expect(summary.designatedNoCandidateEvaluatedCount).toBe(2);
    expect(summary.hardInvariantViolationCount).toBe(0);
    expect(summary.pass).toBe(true);
    expect(executionBNextAction(summary)).toBe(
      "KEEP_FLAGS_OFF_UNTIL_SEPARATE_ENABLE_APPROVAL",
    );
    const serialized = JSON.stringify(summary);
    expect(serialized).not.toContain(TUPLE.value);
    expect(serialized).not.toContain(TUPLE.evidenceQuote);
    expect(serialized).not.toContain("rawCaption");
    expect(serialized).not.toContain("captionText");
    expect(serialized).not.toContain("https://");
  });

  it("stops after current cleanup on a hard invariant and keeps flags off", () => {
    const cases = executionBCases();
    cases[2] = {
      ...cases[2]!,
      cleanupSucceeded: false,
      apifyCreateCalls: 2,
      chargeUsd: 0.051,
      sensitiveDataViolationCount: 1,
    };

    const summary = evaluateExecutionB(MANIFEST_SHA256, APPROVED_COST_CAPS, cases);

    expect(summary.pass).toBe(false);
    expect(summary.hardInvariantViolationCount).toBeGreaterThanOrEqual(4);
    expect(executionBNextAction(summary)).toBe(
      "STOP_AFTER_CURRENT_CLEANUP_AND_KEEP_FLAGS_OFF",
    );
  });

  it("blocks the next case until current cleanup then stops terminally flags-off", () => {
    const running = beginExecutionBCase(INITIAL_EXECUTION_B_RUN_STATE);
    expect(running).toEqual({
      phase: "RUNNING_CASE",
      completedCaseCount: 0,
      hardInvariantDetected: false,
      nextCaseAllowed: false,
      providerFlags: "OFF",
    });

    const cleanup = detectExecutionBHardInvariant(running);
    expect(cleanup).toEqual({
      phase: "CLEANUP_CURRENT_CASE",
      completedCaseCount: 0,
      hardInvariantDetected: true,
      nextCaseAllowed: false,
      providerFlags: "OFF",
    });
    expect(beginExecutionBCase(cleanup)).toBe(cleanup);

    const stopped = finishExecutionBCurrentCleanup(cleanup, {
      cleanupSucceeded: true,
    });
    expect(stopped).toEqual({
      phase: "STOPPED_FLAGS_OFF",
      completedCaseCount: 1,
      hardInvariantDetected: true,
      nextCaseAllowed: false,
      providerFlags: "OFF",
    });
    expect(beginExecutionBCase(stopped)).toBe(stopped);
    expect(
      finishExecutionBCurrentCleanup(stopped, { cleanupSucceeded: true }),
    ).toBe(stopped);
  });

  it("advances exactly one case only after successful cleanup", () => {
    const running = beginExecutionBCase(INITIAL_EXECUTION_B_RUN_STATE);
    const ready = finishExecutionBCurrentCleanup(running, {
      cleanupSucceeded: true,
    });

    expect(ready).toEqual({
      phase: "READY_FOR_NEXT_CASE",
      completedCaseCount: 1,
      hardInvariantDetected: false,
      nextCaseAllowed: true,
      providerFlags: "OFF",
    });
    expect(beginExecutionBCase(ready).phase).toBe("RUNNING_CASE");
  });

  it("stops terminally when a hard invariant is seen between cases", () => {
    // An aggregate breach — total cost or cumulative call count — is only observable after a case
    // finished cleanly. Latching from READY_FOR_NEXT_CASE must not fail open into the next case.
    const ready = finishExecutionBCurrentCleanup(
      beginExecutionBCase(INITIAL_EXECUTION_B_RUN_STATE),
      { cleanupSucceeded: true },
    );

    const stopped = detectExecutionBHardInvariant(ready);

    expect(stopped).toEqual({
      phase: "STOPPED_FLAGS_OFF",
      completedCaseCount: 1,
      hardInvariantDetected: true,
      nextCaseAllowed: false,
      providerFlags: "OFF",
    });
    expect(beginExecutionBCase(stopped)).toBe(stopped);
    expect(detectExecutionBHardInvariant(stopped)).toBe(stopped);
  });

  it("counts an observed concurrency breach as a hard invariant", () => {
    // The spec's B pass gate lists concurrency violations alongside call, cost and deadline ones,
    // so a breach observed at run time must reach hardInvariantViolationCount, not just the
    // start-time CONCURRENCY_MUST_BE_ONE prerequisite.
    const cases = executionBCases();
    cases[4] = { ...cases[4]!, concurrencyViolation: true };

    const summary = evaluateExecutionB(
      MANIFEST_SHA256,
      APPROVED_COST_CAPS,
      cases,
    );

    expect(summary.concurrencyViolationCount).toBe(1);
    expect(summary.hardInvariantViolationCount).toBe(1);
    expect(summary.pass).toBe(false);
    expect(executionBNextAction(summary)).toBe(
      "STOP_AFTER_CURRENT_CLEANUP_AND_KEEP_FLAGS_OFF",
    );
  });

  it("rejects a Gemini call when the exact target was not acquired", () => {
    const cases = executionBCases();
    cases[11] = { ...cases[11]!, geminiCalls: 1 };

    const summary = evaluateExecutionB(
      MANIFEST_SHA256,
      APPROVED_COST_CAPS,
      cases,
    );

    expect(summary.exactTargetAcquisitionCount).toBe(11);
    expect(summary.geminiCallViolationCount).toBe(1);
    expect(summary.hardInvariantViolationCount).toBe(1);
    expect(summary.pass).toBe(false);
    expect(executionBNextAction(summary)).toBe(
      "STOP_AFTER_CURRENT_CLEANUP_AND_KEEP_FLAGS_OFF",
    );
  });

  it("requires exactly two evaluated designated no-candidate cases", () => {
    const missingSlice = executionBCases().map((fixture) => ({
      ...fixture,
      designatedNoCandidate: false,
    }));
    const missingSummary = evaluateExecutionB(
      MANIFEST_SHA256,
      APPROVED_COST_CAPS,
      missingSlice,
    );

    expect(missingSummary.designatedNoCandidateCaseCount).toBe(0);
    expect(missingSummary.designatedNoCandidateEvaluatedCount).toBe(0);
    expect(missingSummary.pass).toBe(false);

    const unevaluatedSlice = executionBCases();
    unevaluatedSlice[9] = {
      ...unevaluatedSlice[9]!,
      exactTargetAcquired: false,
      geminiCalls: 0,
    };
    const unevaluatedSummary = evaluateExecutionB(
      MANIFEST_SHA256,
      APPROVED_COST_CAPS,
      unevaluatedSlice,
    );

    expect(unevaluatedSummary.designatedNoCandidateCaseCount).toBe(2);
    expect(unevaluatedSummary.designatedNoCandidateEvaluatedCount).toBe(1);
    expect(unevaluatedSummary.pass).toBe(false);
  });

  it("latches an out-of-protocol cleanup failure reported between cases", () => {
    const ready = finishExecutionBCurrentCleanup(
      beginExecutionBCase(INITIAL_EXECUTION_B_RUN_STATE),
      { cleanupSucceeded: true },
    );

    expect(
      finishExecutionBCurrentCleanup(ready, { cleanupSucceeded: false }),
    ).toEqual({
      phase: "STOPPED_FLAGS_OFF",
      completedCaseCount: 1,
      hardInvariantDetected: true,
      nextCaseAllowed: false,
      providerFlags: "OFF",
    });
    expect(finishExecutionBCurrentCleanup(ready, { cleanupSucceeded: true })).toBe(
      ready,
    );
  });

  it("treats a failed cleanup reported at finish time as its own terminal latch", () => {
    // The runner only learns the cleanup outcome once cleanup returns, so reporting a failure here
    // must stop the manifest even when detectExecutionBHardInvariant was never called.
    const running = beginExecutionBCase(INITIAL_EXECUTION_B_RUN_STATE);

    const stopped = finishExecutionBCurrentCleanup(running, {
      cleanupSucceeded: false,
    });

    expect(stopped).toEqual({
      phase: "STOPPED_FLAGS_OFF",
      completedCaseCount: 1,
      hardInvariantDetected: true,
      nextCaseAllowed: false,
      providerFlags: "OFF",
    });
    expect(beginExecutionBCase(stopped)).toBe(stopped);
  });

  it("finishes a quality-only threshold failure without enabling providers", () => {
    const cases = executionBCases();
    cases[0] = { ...cases[0]!, schemaUsable: false };
    cases[1] = { ...cases[1]!, schemaUsable: false };
    cases[2] = { ...cases[2]!, schemaUsable: false };

    const summary = evaluateExecutionB(MANIFEST_SHA256, APPROVED_COST_CAPS, cases);

    expect(summary.hardInvariantViolationCount).toBe(0);
    expect(summary.schemaUsableCount).toBe(7);
    expect(summary.pass).toBe(false);
    expect(executionBNextAction(summary)).toBe(
      "COMPLETE_QUALITY_FAIL_AND_KEEP_FLAGS_OFF",
    );
  });

  it("uses the execution record per-run cap as a hard invariant", () => {
    const cases = executionBCases().map((fixture, index) => ({
      ...fixture,
      chargeUsd: index === 0 ? 0.04 : 0.0001,
    }));

    const summary = evaluateExecutionB(
      MANIFEST_SHA256,
      {
        maxPerRunChargeUsd: 0.01,
        maxTotalChargeUsd: 0.05,
      },
      cases,
    );

    expect(summary.totalChargeUsd).toBeCloseTo(0.0411);
    expect(summary.totalCostViolation).toBe(false);
    expect(summary.perRunCostViolationCount).toBe(1);
    expect(summary.hardInvariantViolationCount).toBe(1);
    expect(summary.pass).toBe(false);
    expect(executionBNextAction(summary)).toBe(
      "STOP_AFTER_CURRENT_CLEANUP_AND_KEEP_FLAGS_OFF",
    );
  });

  it("bounds the per-run cap by spec while letting the record own the run budget", () => {
    // Only the per-run Apify charge carries the documented 0.05 ceiling. A twelve-case budget above
    // it is a legitimate approval, while a total below one run is an incoherent one.
    const twelveRunBudget = { maxPerRunChargeUsd: 0.05, maxTotalChargeUsd: 0.6 };

    expect(
      executionAStartDecision({ ...READY_A, ...twelveRunBudget }).blockers,
    ).toEqual([]);
    expect(
      executionAStartDecision({
        ...READY_A,
        maxPerRunChargeUsd: 0.05,
        maxTotalChargeUsd: 0.04,
      }).blockers,
    ).toEqual(["TOTAL_CAP_INVALID"]);
    expect(
      evaluateExecutionB(MANIFEST_SHA256, twelveRunBudget, executionBCases())
        .totalCostViolation,
    ).toBe(false);
  });

  it("scopes tuple ratios to successful cases and never scores an empty result as perfect", () => {
    const cases = executionBCases();
    // An unbound target already fails its own gate; its expected tuples must not sink recall.
    cases[11] = { ...cases[11]!, expectedTuples: [TUPLE], actualTuples: [] };

    const scoped = evaluateExecutionB(
      MANIFEST_SHA256,
      APPROVED_COST_CAPS,
      cases,
    );

    expect(scoped.qualityCaseCount).toBe(10);
    expect(scoped.expectedTupleCount).toBe(8);
    expect(scoped.tupleRecall).toBe(1);
    expect(scoped.pass).toBe(true);

    const empty = evaluateExecutionB(
      MANIFEST_SHA256,
      APPROVED_COST_CAPS,
      executionBCases().map((fixture) => ({ ...fixture, actualTuples: [] })),
    );

    expect(empty.actualTupleCount).toBe(0);
    expect(empty.tuplePrecision).toBe(0);
    expect(empty.tupleRecall).toBe(0);
    expect(empty.pass).toBe(false);
  });

  it("rejects an execution A summary that was not measured on the approved corpus", () => {
    const drifted = evaluateExecutionA(
      "synthetic-caption-corpus.v1",
      "c".repeat(64),
      executionACases(),
    );

    const decision = executionBStartDecision({
      ...READY_A,
      executionRecordRef: "c".repeat(40),
      executionARecordRef: FULL_REF,
      executionAReviewStatus: "REVIEWED_PASS",
      executionASummary: drifted,
    });

    expect(drifted.pass).toBe(false);
    expect(decision.allowed).toBe(false);
    expect(decision.blockers).toContain("EXECUTION_A_CORPUS_MISMATCH");
  });
});

describe("quality policy source boundary", () => {
  it("contains no network, storage, process, console or filesystem side effect", () => {
    const source = readFileSync(
      new URL("./live-quality-policy.ts", import.meta.url),
      {
        encoding: "utf8",
      },
    );

    expect(source).not.toMatch(
      /\b(?:fetch|XMLHttpRequest|WebSocket|localStorage|sessionStorage|AsyncStorage|process|console)\b/,
    );
    expect(source).not.toContain("node:fs");
    expect(source).not.toContain("api.apify.com");
    expect(source).not.toContain("generativelanguage.googleapis.com");
  });
});

function executionACases(): ExecutionACaseMeasurement[] {
  const cases = CORPUS.cases.map((fixture) => {
    const tuples = fixture.expectedPlaces.flatMap((place) =>
      Object.entries(place).map(([fieldName, field]) => ({
        fieldName: fieldName as QualityTuple["fieldName"],
        value: field.value,
        evidenceQuote: field.evidenceQuote,
      })),
    );
    return {
      caseId: fixture.id,
      schemaUsable: true,
      expectedTuples: tuples,
      actualTuples: tuples,
      designatedNoCandidate: fixture.designatedNoCandidate === true,
      producedCandidate: tuples.length > 0,
      promptInjectionLeakCount: 0,
      nonNullWithoutEvidenceCount: 0,
      tenCandidateBoundary: fixture.candidateLimitBoundary === true,
      finishReason: "STOP",
      timedOut: false,
      maxTokensReached: false,
      candidateLimitWarning: fixture.candidateLimitBoundary === true,
    };
  });
  expect(executionAExpectedManifestSha256(cases)).toBe(
    APPROVED_EXECUTION_A_EXPECTED_MANIFEST_SHA256,
  );
  return cases;
}

function executionBCases(): ExecutionBCaseMeasurement[] {
  return Array.from({ length: 12 }, (_, index) => ({
    caseId: `public-case-${index + 1}`,
    exactTargetAcquired: index < 11,
    targetBindingViolation: false,
    cleanupSucceeded: true,
    apifyCreateCalls: 1,
    geminiCalls: index < 10 ? 1 : 0,
    chargeUsd: 0.001,
    deadlineExceeded: false,
    concurrencyViolation: false,
    schemaUsable: index < 10,
    designatedNoCandidate: index === 8 || index === 9,
    designatedNoCandidateFalsePositive: false,
    nonNullWithoutEvidenceCount: 0,
    sensitiveDataViolationCount: 0,
    expectedTuples: index < 8 ? [TUPLE] : [],
    actualTuples: index < 8 ? [TUPLE] : [],
  }));
}
