import type { ExtractionJob } from "./types";

export const EXTRACTION_FAST_POLL_WINDOW_MS = 5 * 60_000;
export const EXTRACTION_FAST_POLL_INTERVAL_MS = 5_000;
export const EXTRACTION_SLOW_POLL_INTERVAL_MS = 30_000;

export interface ExtractionServerClockAnchor {
  readonly serverTimeMs: number;
  readonly monotonicReceiptMs: number;
}

export type ExtractionPollDecision =
  | { readonly kind: "STOP_TERMINAL" }
  | { readonly kind: "FINAL_READ_NOW" }
  | { readonly kind: "WAIT"; readonly delayMs: number };

export function estimateExtractionServerNow(
  anchor: ExtractionServerClockAnchor,
  monotonicNowMs: number,
): number | null {
  if (
    !Number.isSafeInteger(anchor.serverTimeMs) ||
    !Number.isFinite(anchor.monotonicReceiptMs) || anchor.monotonicReceiptMs < 0 ||
    !Number.isFinite(monotonicNowMs) || monotonicNowMs < 0
  ) {
    return null;
  }
  const elapsed = monotonicNowMs - anchor.monotonicReceiptMs;
  if (!Number.isFinite(elapsed) || elapsed < 0 || elapsed > Number.MAX_SAFE_INTEGER) return null;
  // performance.now() has fractional milliseconds. Round elapsed down so the
  // mapping never declares a deadline passed ahead of the monotonic clock.
  const estimate = anchor.serverTimeMs + Math.floor(elapsed);
  return Number.isSafeInteger(estimate) ? estimate : null;
}

export function decideExtractionPoll(
  job: ExtractionJob,
  estimatedServerNowMs: number,
  finalReadCompleted: boolean,
): ExtractionPollDecision {
  if (job.status !== "QUEUED" && job.status !== "PROCESSING") {
    return { kind: "STOP_TERMINAL" };
  }
  const createdAt = Date.parse(job.createdAt);
  const deadline = Date.parse(job.processingDeadlineAt);
  if (
    !Number.isSafeInteger(createdAt) ||
    !Number.isSafeInteger(deadline) ||
    deadline < createdAt ||
    !Number.isSafeInteger(estimatedServerNowMs) ||
    estimatedServerNowMs >= deadline
  ) {
    return finalReadCompleted
      ? { kind: "STOP_TERMINAL" }
      : { kind: "FINAL_READ_NOW" };
  }
  const fastBoundary = createdAt + EXTRACTION_FAST_POLL_WINDOW_MS;
  const interval =
    estimatedServerNowMs < fastBoundary
      ? EXTRACTION_FAST_POLL_INTERVAL_MS
      : EXTRACTION_SLOW_POLL_INTERVAL_MS;
  return {
    kind: "WAIT",
    delayMs: Math.min(interval, deadline - estimatedServerNowMs),
  };
}

export class ExtractionRequestCoalescer<T> {
  private current: Promise<T> | null = null;

  run(request: () => Promise<T>): Promise<T> {
    if (this.current !== null) return this.current;
    const current = Promise.resolve().then(request);
    this.current = current;
    current
      .finally(() => {
        if (this.current === current) this.current = null;
      })
      .catch(() => undefined);
    return current;
  }
}
