import type { AcquisitionStatus, CleanupStatus, ExtractionPreviewResponse, ExtractionStatus } from "./types";

/**
 * Pure client view-state projection. `EMPTY` and `LOADING` are client-local;
 * a committed response always projects through the exhaustive priority ladder
 * `CLEANUP_FAILED > SOURCE_FAILED > EXTRACTION_FAILED > NO_CANDIDATE > READY`.
 * Diagnostic code strings never participate — statuses only.
 */

export const PREVIEW_VIEW_STATES = [
  "EMPTY",
  "LOADING",
  "SOURCE_FAILED",
  "CLEANUP_FAILED",
  "EXTRACTION_FAILED",
  "NO_CANDIDATE",
  "READY",
] as const;
export type PreviewViewState = (typeof PREVIEW_VIEW_STATES)[number];
export type TerminalPreviewViewState = Exclude<PreviewViewState, "EMPTY" | "LOADING">;

export interface PreviewStageStatuses {
  readonly acquisition: AcquisitionStatus;
  readonly cleanup: CleanupStatus;
  readonly extraction: ExtractionStatus;
}

const SOURCE_FAILED_ACQUISITION_STATUSES: readonly AcquisitionStatus[] = [
  "UNSUPPORTED",
  "DISABLED",
  "BUSY",
  "TIMED_OUT",
  "RATE_LIMITED",
  "FAILED",
];

const EXTRACTION_FAILED_STATUSES: readonly ExtractionStatus[] = [
  "DISABLED",
  "TIMED_OUT",
  "RATE_LIMITED",
  "FAILED",
  "SAFETY_BLOCKED",
  "INVALID_OUTPUT",
];

const NO_CANDIDATE_STATUSES: readonly ExtractionStatus[] = ["NO_CANDIDATE", "SKIPPED"];

const READY_STATUSES: readonly ExtractionStatus[] = ["SUCCEEDED", "PARTIAL"];

export function projectStageStatuses(stages: PreviewStageStatuses): TerminalPreviewViewState {
  if (stages.cleanup === "FAILED") {
    return "CLEANUP_FAILED";
  }
  if (SOURCE_FAILED_ACQUISITION_STATUSES.includes(stages.acquisition)) {
    return "SOURCE_FAILED";
  }
  if (EXTRACTION_FAILED_STATUSES.includes(stages.extraction)) {
    return "EXTRACTION_FAILED";
  }
  if (NO_CANDIDATE_STATUSES.includes(stages.extraction)) {
    return "NO_CANDIDATE";
  }
  if (READY_STATUSES.includes(stages.extraction)) {
    return "READY";
  }
  // Only extraction NOT_STARTED after a non-failed acquisition reaches here — a
  // tuple outside the approved table. Fail closed to the failure rung instead of
  // claiming an empty or successful post.
  return "EXTRACTION_FAILED";
}

export function projectPreviewResponse(response: ExtractionPreviewResponse): TerminalPreviewViewState {
  return projectStageStatuses({
    acquisition: response.acquisition.status,
    cleanup: response.cleanup.status,
    extraction: response.extraction.status,
  });
}
