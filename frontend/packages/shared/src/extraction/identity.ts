/**
 * Latest-request identity for the preview screens. Web and Native keep one
 * tracker in memory; only the token issued by the most recent
 * `beginPreviewRequest` may commit a result, so stale in-flight responses can
 * never overwrite newer state. Mode change, close and new submit invalidate
 * the active token. Pure values only — no storage, no timers.
 */

export interface PreviewRequestTracker {
  readonly nextToken: number;
  readonly activeToken: number | null;
}

export const INITIAL_PREVIEW_REQUEST_TRACKER: PreviewRequestTracker = {
  nextToken: 1,
  activeToken: null,
};

export interface PreviewRequestBegin {
  readonly tracker: PreviewRequestTracker;
  readonly token: number;
}

export function beginPreviewRequest(tracker: PreviewRequestTracker): PreviewRequestBegin {
  const token = tracker.nextToken;
  return {
    token,
    tracker: { nextToken: tracker.nextToken + 1, activeToken: token },
  };
}

/** Invalidates any in-flight request (mode change, close, change URL, new submit). */
export function invalidatePreviewRequests(tracker: PreviewRequestTracker): PreviewRequestTracker {
  return { nextToken: tracker.nextToken, activeToken: null };
}

/** Only the latest issued and still-active token may commit its result. */
export function shouldCommitPreviewResult(tracker: PreviewRequestTracker, token: number): boolean {
  return tracker.activeToken !== null && tracker.activeToken === token;
}
