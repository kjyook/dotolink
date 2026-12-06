import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import { allowedPreviewActions, PREVIEW_ACTIONS } from "./actions";
import { parseExtractionPreviewResponse } from "./parse";
import { projectPreviewResponse } from "./projection";

const FIXTURE_DIR = new URL(
  "../../../../../backend/src/test/resources/url-preview/contract/",
  import.meta.url,
);

const loadResponse = (name: string) =>
  parseExtractionPreviewResponse(
    JSON.parse(readFileSync(new URL(name, FIXTURE_DIR), { encoding: "utf8" })),
  );

interface MutableRetryResponse {
  readonly acquisition: {
    status: string;
    reasonCode: string | null;
    retryable: boolean;
  };
  readonly extraction: {
    status: string;
    reasonCode: string | null;
    retryable: boolean;
  };
  retryable: boolean;
}

const loadMutableResponse = (name: string): MutableRetryResponse =>
  JSON.parse(
    readFileSync(new URL(name, FIXTURE_DIR), { encoding: "utf8" }),
  ) as MutableRetryResponse;

describe("preview action policy", () => {
  it("exposes exactly the five approved actions and nothing mutating", () => {
    expect(PREVIEW_ACTIONS).toEqual(["SUBMIT_URL", "RETRY", "CHANGE_URL", "OPEN_SOURCE", "CLOSE"]);
    const forbidden = /EDIT|ADD|SELECT|CONFIRM|SAVE|MANUAL|RESTORE|STORE/;
    for (const action of PREVIEW_ACTIONS) {
      expect(action).not.toMatch(forbidden);
    }
  });

  it("keeps client-local states on submit and close only", () => {
    expect(allowedPreviewActions("EMPTY", null)).toEqual(["SUBMIT_URL", "CLOSE"]);
    expect(allowedPreviewActions("LOADING", null)).toEqual(["SUBMIT_URL", "CLOSE"]);
  });

  it("gates RETRY on the explicit retryable flag alone", () => {
    const busy = loadResponse("preview-response-busy.json");
    expect(busy.retryable).toBe(true);
    expect(allowedPreviewActions(projectPreviewResponse(busy), busy)).toEqual([
      "SUBMIT_URL",
      "RETRY",
      "CHANGE_URL",
      "OPEN_SOURCE",
      "CLOSE",
    ]);

    const disabled = loadResponse("preview-response-source-disabled.json");
    expect(disabled.retryable).toBe(false);
    expect(allowedPreviewActions(projectPreviewResponse(disabled), disabled)).toEqual([
      "SUBMIT_URL",
      "CHANGE_URL",
      "OPEN_SOURCE",
      "CLOSE",
    ]);

    const timedOut = loadResponse("preview-response-extraction-timed-out.json");
    expect(allowedPreviewActions(projectPreviewResponse(timedOut), timedOut)).toContain("RETRY");
  });

  it("never offers RETRY after a failed cleanup", () => {
    const cleanupFailed = loadResponse("preview-response-cleanup-failed.json");
    expect(cleanupFailed.retryable).toBe(false);
    const actions = allowedPreviewActions(projectPreviewResponse(cleanupFailed), cleanupFailed);
    expect(actions).not.toContain("RETRY");
    expect(actions).toContain("OPEN_SOURCE");
  });

  it("allows FAILED retry only for UPSTREAM_UNAVAILABLE", () => {
    for (const [fixtureName, stage] of [
      ["preview-response-busy.json", "acquisition"],
      ["preview-response-extraction-timed-out.json", "extraction"],
    ] as const) {
      const internalError = loadMutableResponse(fixtureName);
      internalError[stage].status = "FAILED";
      internalError[stage].reasonCode = "INTERNAL_ERROR";
      internalError[stage].retryable = true;
      internalError.retryable = true;
      expect(() => parseExtractionPreviewResponse(internalError)).toThrow(
        /requires retryable false/,
      );

      const upstreamWithoutRetry = loadMutableResponse(fixtureName);
      upstreamWithoutRetry[stage].status = "FAILED";
      upstreamWithoutRetry[stage].reasonCode = "UPSTREAM_UNAVAILABLE";
      upstreamWithoutRetry[stage].retryable = false;
      upstreamWithoutRetry.retryable = false;
      expect(() => parseExtractionPreviewResponse(upstreamWithoutRetry)).toThrow(
        /requires retryable true/,
      );

      const retryableUpstream = loadMutableResponse(fixtureName);
      retryableUpstream[stage].status = "FAILED";
      retryableUpstream[stage].reasonCode = "UPSTREAM_UNAVAILABLE";
      retryableUpstream[stage].retryable = true;
      retryableUpstream.retryable = true;
      const parsed = parseExtractionPreviewResponse(retryableUpstream);
      expect(allowedPreviewActions(projectPreviewResponse(parsed), parsed)).toContain("RETRY");
    }
  });

  it("requires a committed response for OPEN_SOURCE", () => {
    expect(allowedPreviewActions("READY", null)).toEqual(["SUBMIT_URL", "CHANGE_URL", "CLOSE"]);
    const ready = loadResponse("preview-response-ready-one-candidate.json");
    expect(allowedPreviewActions("READY", ready)).toContain("OPEN_SOURCE");
  });

  it("always stays inside the closed action union", () => {
    const states = [
      "EMPTY",
      "LOADING",
      "SOURCE_FAILED",
      "CLEANUP_FAILED",
      "EXTRACTION_FAILED",
      "NO_CANDIDATE",
      "READY",
    ] as const;
    const ready = loadResponse("preview-response-ready-one-candidate.json");
    for (const state of states) {
      for (const response of [null, ready]) {
        for (const action of allowedPreviewActions(state, response)) {
          expect(PREVIEW_ACTIONS).toContain(action);
        }
      }
    }
  });
});
