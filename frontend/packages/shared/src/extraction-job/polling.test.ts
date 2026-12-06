import { describe, expect, it } from "vitest";

import {
  EXTRACTION_FAST_POLL_INTERVAL_MS,
  EXTRACTION_SLOW_POLL_INTERVAL_MS,
  decideExtractionPoll,
  estimateExtractionServerNow,
  type ExtractionJob,
} from ".";

const createdAt = "2026-09-15T00:00:00Z";
const createdAtMs = Date.parse(createdAt);

function job(status: ExtractionJob["status"] = "PROCESSING"): ExtractionJob {
  return {
    schemaVersion: "extraction-job.v1",
    jobId: "8d959f5c-e07b-45ca-a549-0818e653639a",
    status,
    revision: 1,
    notificationRevision: 1,
    createdAt,
    processingDeadlineAt: "2026-09-15T00:15:00Z",
    expiresAt: "2026-09-16T00:00:00Z",
    completedAt: status === "READY" ? "2026-09-15T00:01:00Z" : null,
    failureCode: null,
    retryable: false,
    candidateCount: status === "READY" ? 1 : null,
    dismissed: false,
  };
}

describe("extraction polling", () => {
  it("accepts real fractional monotonic timestamps without resetting the server anchor", () => {
    expect(estimateExtractionServerNow(
      { serverTimeMs: createdAtMs, monotonicReceiptMs: 1234.125 }, 6234.625,
    )).toBe(createdAtMs + 5000);
    expect(estimateExtractionServerNow(
      { serverTimeMs: createdAtMs, monotonicReceiptMs: -1 }, 2,
    )).toBeNull();
  });
  it("uses the accepted-at five minute boundary and never resets the deadline", () => {
    expect(
      decideExtractionPoll(job(), createdAtMs + 4 * 60_000 + 59_999, false),
    ).toEqual({
      kind: "WAIT",
      delayMs: EXTRACTION_FAST_POLL_INTERVAL_MS,
    });
    expect(
      decideExtractionPoll(job(), createdAtMs + 5 * 60_000, false),
    ).toEqual({
      kind: "WAIT",
      delayMs: EXTRACTION_SLOW_POLL_INTERVAL_MS,
    });
    expect(
      decideExtractionPoll(job(), createdAtMs + 15 * 60_000, false),
    ).toEqual({
      kind: "FINAL_READ_NOW",
    });
    expect(
      decideExtractionPoll(job(), createdAtMs + 15 * 60_000, true),
    ).toEqual({
      kind: "STOP_TERMINAL",
    });
  });

  it("stops terminal jobs and rejects a regressed monotonic clock", () => {
    expect(decideExtractionPoll(job("READY"), createdAtMs, false)).toEqual({
      kind: "STOP_TERMINAL",
    });
    expect(
      estimateExtractionServerNow(
        { serverTimeMs: createdAtMs, monotonicReceiptMs: 200 },
        199,
      ),
    ).toBeNull();
    expect(
      estimateExtractionServerNow(
        { serverTimeMs: createdAtMs, monotonicReceiptMs: 200 },
        1_200,
      ),
    ).toBe(createdAtMs + 1_000);
  });

  it("clips the next tick to the accepted deadline", () => {
    expect(
      decideExtractionPoll(job(), createdAtMs + 14 * 60_000 + 59_000, false),
    ).toEqual({ kind: "WAIT", delayMs: 1_000 });
  });

  it("uses the same server timestamps when first opened or remounted after ten minutes", () => {
    const accepted = job();
    expect(decideExtractionPoll(accepted, createdAtMs + 10 * 60_000, false)).toEqual({
      kind: "WAIT",
      delayMs: EXTRACTION_SLOW_POLL_INTERVAL_MS,
    });
    expect(decideExtractionPoll({ ...accepted }, createdAtMs + 10 * 60_000, false)).toEqual({
      kind: "WAIT",
      delayMs: EXTRACTION_SLOW_POLL_INTERVAL_MS,
    });
  });

  it("fails closed for malformed anchors, discontinuities, and unsafe arithmetic", () => {
    expect(
      estimateExtractionServerNow(
        { serverTimeMs: Number.NaN, monotonicReceiptMs: 1 },
        2,
      ),
    ).toBeNull();
    expect(
      estimateExtractionServerNow(
        { serverTimeMs: createdAtMs, monotonicReceiptMs: Number.POSITIVE_INFINITY },
        2,
      ),
    ).toBeNull();
    expect(
      estimateExtractionServerNow(
        { serverTimeMs: Number.MAX_SAFE_INTEGER, monotonicReceiptMs: 1 },
        2,
      ),
    ).toBeNull();
  });

  it("does not derive a new schedule from malformed job timestamps", () => {
    expect(
      decideExtractionPoll(
        { ...job(), createdAt: "not-a-time" },
        createdAtMs,
        false,
      ),
    ).toEqual({ kind: "FINAL_READ_NOW" });
    expect(
      decideExtractionPoll(
        { ...job(), processingDeadlineAt: "not-a-time" },
        createdAtMs,
        true,
      ),
    ).toEqual({ kind: "STOP_TERMINAL" });
  });

  it("coalesces overlapping reads and releases the slot after success or failure", async () => {
    const { ExtractionRequestCoalescer } = await import(".");
    const coalescer = new ExtractionRequestCoalescer<number>();
    let resolveFirst: ((value: number) => void) | undefined;
    const first = coalescer.run(
      () =>
        new Promise<number>((resolve) => {
          resolveFirst = resolve;
        }),
    );
    const duplicate = coalescer.run(async () => 2);
    expect(duplicate).toBe(first);
    await Promise.resolve();
    resolveFirst?.(1);
    await expect(first).resolves.toBe(1);
    await expect(coalescer.run(async () => 3)).resolves.toBe(3);

    await expect(
      coalescer.run(async () => {
        throw new Error("network");
      }),
    ).rejects.toThrow("network");
    await expect(coalescer.run(async () => 4)).resolves.toBe(4);
  });
});
