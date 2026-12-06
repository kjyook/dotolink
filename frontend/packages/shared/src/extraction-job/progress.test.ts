import { describe, expect, it } from "vitest";
import {
  EXTRACTION_PROGRESS_STAGES,
  parseExtractionJobProgress,
} from "./progress";

const job = {
  schemaVersion: "extraction-job.v1",
  jobId: "8d959f5c-e07b-45ca-a549-0818e653639a",
  revision: 1,
  notificationRevision: 1,
  status: "PROCESSING",
  createdAt: "2026-09-15T00:00:00Z",
  processingDeadlineAt: "2026-09-15T00:15:00Z",
  expiresAt: "2026-09-16T00:00:00Z",
  completedAt: null,
  failureCode: null,
  retryable: false,
  candidateCount: null,
  dismissed: false,
};
const wrap = (stage: string, value = job) => ({
  schemaVersion: "extraction-job-progress.v1",
  job: value,
  stage,
});
describe("strict progress compatibility", () => {
  it("projects an old server without inventing a checkpoint", () => {
    expect(parseExtractionJobProgress(job)).toEqual(wrap("UNKNOWN"));
    expect(() =>
      parseExtractionJobProgress({ ...job, stage: "UNKNOWN" }),
    ).toThrow();
  });
  it.each([
    "QUEUED",
    "PROCESSING",
    "READY",
    "NO_CANDIDATE",
    "FAILED",
    "EXPIRED",
  ])("closes every stage combination for %s", (status) => {
    const terminal = !["QUEUED", "PROCESSING"].includes(status);
    const value = {
      ...job,
      status,
      revision: terminal ? 2 : 1,
      notificationRevision: terminal ? 2 : 1,
      completedAt:
        terminal && status !== "EXPIRED" ? "2026-09-15T00:01:00Z" : null,
      failureCode: status === "FAILED" ? "INFRASTRUCTURE_UNAVAILABLE" : null,
      retryable: status === "FAILED",
      candidateCount: status === "READY" ? 1 : null,
    };
    const allowed =
      status === "PROCESSING"
        ? [
            "UNKNOWN",
            "COLLECTING_SOURCE",
            "ORGANIZING_PLACES",
            "CHECKING_LOCATIONS",
          ]
        : [
            status === "QUEUED"
              ? "QUEUED"
              : status === "READY"
                ? "COMPLETE"
                : "TERMINAL",
          ];
    for (const stage of EXTRACTION_PROGRESS_STAGES) {
      if (allowed.includes(stage))
        expect(
          parseExtractionJobProgress(wrap(stage, value as typeof job)).stage,
        ).toBe(stage);
      else
        expect(() =>
          parseExtractionJobProgress(wrap(stage, value as typeof job)),
        ).toThrow();
    }
  });
  it.each([
    null,
    [],
    {},
    { ...wrap("UNKNOWN"), extra: true },
    { ...wrap("UNKNOWN"), schemaVersion: "v2" },
    wrap("NEW_STAGE"),
    wrap("UNKNOWN", { ...job, extra: true } as typeof job),
  ])("rejects malformed contract %#", (value) => {
    expect(() => parseExtractionJobProgress(value)).toThrow();
  });
});
