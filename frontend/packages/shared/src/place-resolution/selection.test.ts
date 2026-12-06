import { readFileSync } from "node:fs";
import { describe, expect, expectTypeOf, it, vi } from "vitest";

import * as shared from "../index";
import { parsePlaceCandidateResolutionResponse } from "./parse";
import { projectPlaceCandidateResolutionResponse } from "./projection";
import {
  buildPlaceCommitment,
  createInitialCandidateChoices,
  deriveCandidateChoiceCounts,
  toggleCandidateChoice,
  type CommitPlaceSelections,
  type PlaceSelectionCommitment,
} from "./selection";
import type { PlaceCandidateResolutionResponse } from "./types";

const FIXTURE_DIR = new URL(
  "../../../../../backend/src/test/resources/place-resolution/contract/",
  import.meta.url,
);

const loadResponse = (name: string): PlaceCandidateResolutionResponse =>
  parsePlaceCandidateResolutionResponse(
    JSON.parse(
      readFileSync(new URL(name, FIXTURE_DIR), { encoding: "utf8" }),
    ),
  );

describe("place selection operations", () => {
  it("preselects SINGLE_CANDIDATE and leaves NEEDS_CHOICE unselected", () => {
    const single = projectPlaceCandidateResolutionResponse(
      loadResponse("place-resolution-ready-address-hint.json"),
    );
    const ambiguous = projectPlaceCandidateResolutionResponse(
      loadResponse("place-resolution-ready-ambiguous-two-candidates.json"),
    );
    expect(createInitialCandidateChoices(single.rows)).toEqual({
      "pc-1": "kc-1-1",
    });
    expect(createInitialCandidateChoices(ambiguous.rows)).toEqual({
      "pc-1": null,
    });
  });

  it("toggles a candidate off and on and replaces it with another candidate", () => {
    const model = projectPlaceCandidateResolutionResponse(
      loadResponse("place-resolution-ready-ambiguous-two-candidates.json"),
    );
    const empty = createInitialCandidateChoices(model.rows);
    const selectedFirst = toggleCandidateChoice(
      model.rows,
      empty,
      "pc-1",
      "kc-1-1",
    );
    expect(selectedFirst).toEqual({ "pc-1": "kc-1-1" });

    const deselected = toggleCandidateChoice(
      model.rows,
      selectedFirst,
      "pc-1",
      "kc-1-1",
    );
    expect(deselected).toEqual({ "pc-1": null });

    const reselected = toggleCandidateChoice(
      model.rows,
      deselected,
      "pc-1",
      "kc-1-1",
    );
    const replaced = toggleCandidateChoice(
      model.rows,
      reselected,
      "pc-1",
      "kc-1-2",
    );
    expect(replaced).toEqual({ "pc-1": "kc-1-2" });
  });

  it("allows the SINGLE_CANDIDATE suggestion to be cleared", () => {
    const model = projectPlaceCandidateResolutionResponse(
      loadResponse("place-resolution-ready-address-hint.json"),
    );
    const initial = createInitialCandidateChoices(model.rows);
    expect(
      toggleCandidateChoice(
        model.rows,
        initial,
        "pc-1",
        "kc-1-1",
      ),
    ).toEqual({ "pc-1": null });
  });

  it("ignores unknown candidates and non-selectable rows", () => {
    const model = projectPlaceCandidateResolutionResponse(
      loadResponse("place-resolution-no-candidate-unresolved-rows.json"),
    );
    const initial = createInitialCandidateChoices(model.rows);
    expect(
      toggleCandidateChoice(
        model.rows,
        initial,
        "pc-1",
        "kc-1-1",
      ),
    ).toBe(initial);
    expect(
      toggleCandidateChoice(
        model.rows,
        initial,
        "missing",
        "kc-1-1",
      ),
    ).toBe(initial);
  });

  it("derives selected M and selectable N from row states", () => {
    const response = loadResponse(
      "place-resolution-partial-mixed-results.json",
    );
    const model = projectPlaceCandidateResolutionResponse(response);
    const initial = createInitialCandidateChoices(model.rows);
    expect(initial).toEqual({ "pc-1": "kc-1-1", "pc-2": null });
    expect(deriveCandidateChoiceCounts(model.rows, initial)).toEqual({
      selected: 1,
      selectable: 1,
    });
    expect(
      deriveCandidateChoiceCounts(model.rows, { ...initial, "pc-1": null }),
    ).toEqual({ selected: 0, selectable: 1 });
    expect(
      deriveCandidateChoiceCounts(model.rows, {
        ...initial,
        "pc-1": "unknown",
        "pc-2": "kc-2-1",
      }),
    ).toEqual({ selected: 0, selectable: 1 });
  });
});

describe("place selection commitment", () => {
  it("includes selected rows only and preserves response order", () => {
    const response = loadResponse(
      "place-resolution-partial-mixed-results.json",
    );
    const model = projectPlaceCandidateResolutionResponse(response);
    const commitment = buildPlaceCommitment(
      response,
      createInitialCandidateChoices(model.rows),
    );
    expect(commitment.selections).toHaveLength(1);
    expect(commitment.selections[0]?.placeContextId).toBe("pc-1");
    expect(commitment.selections.some((entry) => entry.placeContextId === "pc-2"))
      .toBe(false);
  });

  it("excludes unselected, unresolved and lookup-failed rows", () => {
    const unresolved = loadResponse(
      "place-resolution-no-candidate-unresolved-rows.json",
    );
    const failed = loadResponse(
      "place-resolution-partial-lookup-failed.json",
    );
    expect(
      buildPlaceCommitment(unresolved, {
        "pc-1": "kc-1-1",
        "pc-2": "kc-2-1",
      }).selections,
    ).toEqual([]);
    const failedCommitment = buildPlaceCommitment(failed, {
      "pc-1": "kc-1-1",
      "pc-2": "kc-2-1",
    });
    expect(failedCommitment.selections.map((entry) => entry.placeContextId)).toEqual([
      "pc-1",
    ]);
    expect(
      failedCommitment.selections.some(
        (entry) => entry.placeContextId === "pc-2",
      ),
    ).toBe(false);

    const ambiguous = loadResponse(
      "place-resolution-ready-ambiguous-two-candidates.json",
    );
    expect(buildPlaceCommitment(ambiguous, {}).selections).toEqual(
      [],
    );
  });

  it("uses the exact payload key allowlist and excludes projection diagnostics", () => {
    const response = loadResponse(
      "place-resolution-ready-verified-region.json",
    );
    const model = projectPlaceCandidateResolutionResponse(response);
    const commitment = buildPlaceCommitment(
      response,
      createInitialCandidateChoices(model.rows),
    );
    expect(Object.keys(commitment).sort()).toEqual(
      ["normalizedUrl", "requestId", "selections"].sort(),
    );
    expect(Object.keys(commitment.selections[0]!).sort()).toEqual(
      [
        "addressName",
        "candidateId",
        "captionPlaceName",
        "latitude",
        "longitude",
        "placeContextId",
        "placeUrl",
        "provider",
        "providerPlaceId",
        "providerPlaceName",
        "regionMatch",
        "roadAddressName",
      ].sort(),
    );
    expect(commitment.selections[0]?.longitude).toBeTypeOf("number");
    expect(commitment.selections[0]?.latitude).toBeTypeOf("number");
    expect(commitment).not.toHaveProperty("processingPolicy");
    expect(commitment.selections[0]).not.toHaveProperty("requiresSelection");
    expect(commitment.selections[0]).not.toHaveProperty("evidence");
    expect(commitment.selections[0]).not.toHaveProperty("effectiveRegion");
    expect(commitment.selections[0]).not.toHaveProperty("regionStatus");
  });

  it("exports a synchronous void sink contract", () => {
    const sink: CommitPlaceSelections = vi.fn(
      (_commitment: PlaceSelectionCommitment): void => undefined,
    );
    const commitment: PlaceSelectionCommitment = {
      requestId: "request",
      normalizedUrl: "https://www.instagram.com/p/Abcde12345/",
      selections: [],
    };
    expect(sink(commitment)).toBeUndefined();
    expectTypeOf<ReturnType<CommitPlaceSelections>>().toEqualTypeOf<void>();
    expect(shared.buildPlaceCommitment).toBe(buildPlaceCommitment);
  });
});
