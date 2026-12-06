import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import { allowedPreviewActions } from "./actions";
import { parseExtractionPreviewResponse } from "./parse";
import {
  projectPreviewResponse,
  projectStageStatuses,
  type TerminalPreviewViewState,
} from "./projection";
import {
  ACQUISITION_STATUSES,
  CLEANUP_STATUSES,
  EXTRACTION_STATUSES,
  type AcquisitionStatus,
  type ExtractionStatus,
} from "./types";

const FIXTURE_DIR = new URL(
  "../../../../../backend/src/test/resources/url-preview/contract/",
  import.meta.url,
);

const loadResponse = (name: string) =>
  parseExtractionPreviewResponse(
    JSON.parse(readFileSync(new URL(name, FIXTURE_DIR), { encoding: "utf8" })),
  );

const SOURCE_FAILED_ACQUISITION: readonly AcquisitionStatus[] = [
  "UNSUPPORTED",
  "DISABLED",
  "BUSY",
  "TIMED_OUT",
  "RATE_LIMITED",
  "FAILED",
];
const EXTRACTION_FAILED: readonly ExtractionStatus[] = [
  "DISABLED",
  "TIMED_OUT",
  "RATE_LIMITED",
  "FAILED",
  "SAFETY_BLOCKED",
  "INVALID_OUTPUT",
];
const NO_CANDIDATE: readonly ExtractionStatus[] = ["NO_CANDIDATE", "SKIPPED"];
const READY: readonly ExtractionStatus[] = ["SUCCEEDED", "PARTIAL"];

describe("exhaustive stage projection", () => {
  it("maps every one of the 8x3x11 status tuples through the priority ladder", () => {
    let combos = 0;
    for (const acquisition of ACQUISITION_STATUSES) {
      for (const cleanup of CLEANUP_STATUSES) {
        for (const extraction of EXTRACTION_STATUSES) {
          combos += 1;
          const state = projectStageStatuses({ acquisition, cleanup, extraction });
          let expected: TerminalPreviewViewState;
          if (cleanup === "FAILED") {
            expected = "CLEANUP_FAILED";
          } else if (SOURCE_FAILED_ACQUISITION.includes(acquisition)) {
            expected = "SOURCE_FAILED";
          } else if (EXTRACTION_FAILED.includes(extraction)) {
            expected = "EXTRACTION_FAILED";
          } else if (NO_CANDIDATE.includes(extraction)) {
            expected = "NO_CANDIDATE";
          } else if (READY.includes(extraction)) {
            expected = "READY";
          } else {
            // extraction NOT_STARTED past the earlier rungs: out-of-contract, fail closed
            expected = "EXTRACTION_FAILED";
          }
          expect(state, `${acquisition}/${cleanup}/${extraction}`).toBe(expected);
        }
      }
    }
    expect(combos).toBe(8 * 3 * 11);
  });

  it("applies the ladder priority in order", () => {
    expect(
      projectStageStatuses({ acquisition: "FAILED", cleanup: "FAILED", extraction: "FAILED" }),
    ).toBe("CLEANUP_FAILED");
    expect(
      projectStageStatuses({ acquisition: "FAILED", cleanup: "SUCCEEDED", extraction: "FAILED" }),
    ).toBe("SOURCE_FAILED");
    expect(
      projectStageStatuses({ acquisition: "SUCCEEDED", cleanup: "SUCCEEDED", extraction: "FAILED" }),
    ).toBe("EXTRACTION_FAILED");
    expect(
      projectStageStatuses({ acquisition: "SUCCEEDED", cleanup: "SUCCEEDED", extraction: "SKIPPED" }),
    ).toBe("NO_CANDIDATE");
    expect(
      projectStageStatuses({ acquisition: "SUCCEEDED", cleanup: "SUCCEEDED", extraction: "PARTIAL" }),
    ).toBe("READY");
  });

  it("fails closed for the out-of-contract NOT_STARTED residual", () => {
    expect(
      projectStageStatuses({ acquisition: "SUCCEEDED", cleanup: "SUCCEEDED", extraction: "NOT_STARTED" }),
    ).toBe("EXTRACTION_FAILED");
  });
});

describe("fixture projection", () => {
  const expectations: readonly [string, TerminalPreviewViewState][] = [
    ["preview-response-ready-one-candidate.json", "READY"],
    ["preview-response-ready-five-candidates.json", "READY"],
    ["preview-response-ready-ten-candidates.json", "READY"],
    ["preview-response-partial-evidence-mismatch.json", "READY"],
    ["preview-response-source-disabled.json", "SOURCE_FAILED"],
    ["preview-response-busy.json", "SOURCE_FAILED"],
    ["preview-response-cleanup-failed.json", "CLEANUP_FAILED"],
    ["preview-response-no-candidate-caption-missing.json", "NO_CANDIDATE"],
    ["preview-response-no-candidate-empty.json", "NO_CANDIDATE"],
    ["preview-response-extraction-timed-out.json", "EXTRACTION_FAILED"],
  ];

  it.each(expectations)("%s projects to %s", (name, expected) => {
    expect(projectPreviewResponse(loadResponse(name))).toBe(expected);
  });

  it("keeps CANDIDATE_LIMIT_REACHED out of status and action decisions", () => {
    const limited = loadResponse("preview-response-ready-ten-candidates.json");
    const unlimited = loadResponse("preview-response-ready-five-candidates.json");
    expect(limited.extraction.warningCodes).toContain("CANDIDATE_LIMIT_REACHED");
    expect(unlimited.extraction.warningCodes).not.toContain("CANDIDATE_LIMIT_REACHED");
    expect(projectPreviewResponse(limited)).toBe(projectPreviewResponse(unlimited));
    expect(allowedPreviewActions("READY", limited)).toEqual(allowedPreviewActions("READY", unlimited));
  });

  it("keeps unknown diagnostic codes out of projection and actions", () => {
    const fixture = JSON.parse(
      readFileSync(new URL("preview-response-busy.json", FIXTURE_DIR), { encoding: "utf8" }),
    ) as { acquisition: { reasonCode: string } };
    const known = parseExtractionPreviewResponse(fixture);
    fixture.acquisition.reasonCode = "FUTURE_ADDITIVE_DIAGNOSTIC";
    const unknown = parseExtractionPreviewResponse(fixture);
    expect(projectPreviewResponse(unknown)).toBe(projectPreviewResponse(known));
    const state = projectPreviewResponse(unknown);
    expect(allowedPreviewActions(state, unknown)).toEqual(allowedPreviewActions(state, known));
  });
});
