import { parseExtractionJob } from "./parse";
import { ExtractionJobContractViolation, type ExtractionJob } from "./types";

export const EXTRACTION_PROGRESS_STAGES = [
  "QUEUED",
  "COLLECTING_SOURCE",
  "ORGANIZING_PLACES",
  "CHECKING_LOCATIONS",
  "COMPLETE",
  "UNKNOWN",
  "TERMINAL",
] as const;
export type ExtractionProgressStage =
  (typeof EXTRACTION_PROGRESS_STAGES)[number];
export type ExtractionJobProgress = Readonly<{
  schemaVersion: "extraction-job-progress.v1";
  job: ExtractionJob;
  stage: ExtractionProgressStage;
}>;

export function legacyExtractionProgress(
  job: ExtractionJob,
): ExtractionJobProgress {
  return {
    schemaVersion: "extraction-job-progress.v1",
    job,
    stage:
      job.status === "QUEUED"
        ? "QUEUED"
        : job.status === "PROCESSING"
          ? "UNKNOWN"
          : job.status === "READY"
            ? "COMPLETE"
            : "TERMINAL",
  };
}

/** Only the opt-in wrapper and the unchanged, exact legacy response are accepted. */
export function parseExtractionJobProgress(
  value: unknown,
): ExtractionJobProgress {
  if (
    typeof value === "object" &&
    value !== null &&
    !Array.isArray(value) &&
    "schemaVersion" in value &&
    value.schemaVersion === "extraction-job.v1"
  ) {
    return legacyExtractionProgress(parseExtractionJob(value));
  }
  const fail = (): never => {
    throw new ExtractionJobContractViolation(
      "$",
      "invalid extraction progress",
    );
  };
  if (typeof value !== "object" || value === null || Array.isArray(value))
    return fail();
  const record = value as Record<string, unknown>;
  if (
    Object.keys(record).length !== 3 ||
    !Object.hasOwn(record, "schemaVersion") ||
    !Object.hasOwn(record, "job") ||
    !Object.hasOwn(record, "stage") ||
    record.schemaVersion !== "extraction-job-progress.v1"
  )
    return fail();
  const job = parseExtractionJob(record.job);
  const stage = record.stage as ExtractionProgressStage;
  const allowed =
    job.status === "QUEUED"
      ? ["QUEUED"]
      : job.status === "PROCESSING"
        ? [
            "UNKNOWN",
            "COLLECTING_SOURCE",
            "ORGANIZING_PLACES",
            "CHECKING_LOCATIONS",
          ]
        : job.status === "READY"
          ? ["COMPLETE"]
          : ["TERMINAL"];
  if (!allowed.includes(stage)) return fail();
  return { schemaVersion: "extraction-job-progress.v1", job, stage };
}
