import type { PreviewViewState } from "./projection";
import type { ExtractionPreviewResponse } from "./types";

/**
 * Closed action policy of the preview. These five actions are the entire
 * capability surface: there is no edit, add, select, confirm, save, manual
 * entry or session restore. `RETRY` is gated only by the explicit top-level
 * `retryable` flag, never by diagnostic codes; `OPEN_SOURCE` requires a
 * committed response whose validated `normalizedUrl` is the source.
 */

export const PREVIEW_ACTIONS = [
  "SUBMIT_URL",
  "RETRY",
  "CHANGE_URL",
  "OPEN_SOURCE",
  "CLOSE",
] as const;
export type PreviewAction = (typeof PREVIEW_ACTIONS)[number];

export function allowedPreviewActions(
  state: PreviewViewState,
  response: ExtractionPreviewResponse | null,
): readonly PreviewAction[] {
  switch (state) {
    case "EMPTY":
      return ["SUBMIT_URL", "CLOSE"];
    case "LOADING":
      // A new submit while in flight aborts the previous request and
      // invalidates its latest-request identity; close aborts as well.
      return ["SUBMIT_URL", "CLOSE"];
    case "SOURCE_FAILED":
    case "CLEANUP_FAILED":
    case "EXTRACTION_FAILED":
    case "NO_CANDIDATE":
    case "READY": {
      const actions: PreviewAction[] = ["SUBMIT_URL"];
      if (response !== null && response.retryable) {
        actions.push("RETRY");
      }
      actions.push("CHANGE_URL");
      if (response !== null) {
        actions.push("OPEN_SOURCE");
      }
      actions.push("CLOSE");
      return actions;
    }
  }
}
