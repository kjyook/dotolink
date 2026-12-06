import { describe, expect, it } from "vitest";

import {
  beginPreviewRequest,
  INITIAL_PREVIEW_REQUEST_TRACKER,
  invalidatePreviewRequests,
  shouldCommitPreviewResult,
} from "./identity";

describe("latest-request identity", () => {
  it("lets only the latest issued token commit", () => {
    const first = beginPreviewRequest(INITIAL_PREVIEW_REQUEST_TRACKER);
    expect(shouldCommitPreviewResult(first.tracker, first.token)).toBe(true);

    const second = beginPreviewRequest(first.tracker);
    expect(shouldCommitPreviewResult(second.tracker, first.token)).toBe(false);
    expect(shouldCommitPreviewResult(second.tracker, second.token)).toBe(true);
  });

  it("blocks every stale token after invalidation (close, mode change, new submit)", () => {
    const begun = beginPreviewRequest(INITIAL_PREVIEW_REQUEST_TRACKER);
    const invalidated = invalidatePreviewRequests(begun.tracker);
    expect(shouldCommitPreviewResult(invalidated, begun.token)).toBe(false);

    const resumed = beginPreviewRequest(invalidated);
    expect(resumed.token).not.toBe(begun.token);
    expect(shouldCommitPreviewResult(resumed.tracker, begun.token)).toBe(false);
    expect(shouldCommitPreviewResult(resumed.tracker, resumed.token)).toBe(true);
  });

  it("never reuses a token and stays pure", () => {
    const initial = INITIAL_PREVIEW_REQUEST_TRACKER;
    const first = beginPreviewRequest(initial);
    const second = beginPreviewRequest(first.tracker);
    const third = beginPreviewRequest(second.tracker);
    expect(new Set([first.token, second.token, third.token]).size).toBe(3);
    expect(initial).toEqual({ nextToken: 1, activeToken: null });
  });
});
