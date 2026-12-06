import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import * as shared from "../index";
import { parsePlaceCandidateResolutionResponse } from "./parse";
import {
  PLACE_RESOLUTION_ACTIONS,
  PLACE_ROW_STATES,
  RESOLUTION_VIEW_STATES,
  allowedPlaceRowActions,
  allowedResolutionActions,
  projectDeclaredPlaceCountMismatch,
  projectPlaceCandidateResolutionResponse,
  projectPlaceResolutionHero,
  projectPlaceLookupStatus,
  projectPlaceResolutionRow,
  projectResolutionStatus,
  type PlaceRowState,
  type ResponseResolutionViewState,
} from "./projection";
import {
  PLACE_LOOKUP_STATUSES,
  RESOLUTION_STATUSES,
  type PlaceCandidateResolutionResponse,
  type PlaceLookupStatus,
  type ResolutionStatus,
} from "./types";

const FIXTURE_DIR = new URL(
  "../../../../../backend/src/test/resources/place-resolution/contract/",
  import.meta.url,
);

const loadResponse = (name: string): PlaceCandidateResolutionResponse =>
  parsePlaceCandidateResolutionResponse(
    JSON.parse(readFileSync(new URL(name, FIXTURE_DIR), { encoding: "utf8" })),
  );

const ROOT_EXPECTATIONS: Readonly<
  Record<ResolutionStatus, ResponseResolutionViewState>
> = {
  READY: "READY",
  PARTIAL: "PARTIAL",
  SOURCE_INCOMPLETE: "NO_PLACES",
  NO_CANDIDATE: "NO_PLACES",
  DISABLED: "FAILED",
  BUSY: "FAILED",
  SAFETY_BLOCKED: "FAILED",
  INVALID_OUTPUT: "FAILED",
  TIMED_OUT: "FAILED",
  RATE_LIMITED: "FAILED",
  FAILED: "FAILED",
};

const ROW_EXPECTATIONS: Readonly<Record<PlaceLookupStatus, PlaceRowState>> = {
  NOT_STARTED: "LOOKUP_FAILED",
  SOURCE_INCOMPLETE: "UNRESOLVED",
  SINGLE_CANDIDATE: "SINGLE_CANDIDATE",
  AMBIGUOUS: "NEEDS_CHOICE",
  NO_CANDIDATE: "UNRESOLVED",
  TIMED_OUT: "LOOKUP_FAILED",
  RATE_LIMITED: "LOOKUP_FAILED",
  FAILED: "LOOKUP_FAILED",
};

describe("place-resolution closed projection", () => {
  it("maps all 11 root statuses without consulting reasonCode", () => {
    expect(RESOLUTION_STATUSES).toHaveLength(11);
    for (const status of RESOLUTION_STATUSES) {
      expect(projectResolutionStatus(status), status).toBe(
        ROOT_EXPECTATIONS[status],
      );
    }

    const ready = loadResponse("place-resolution-ready-address-hint.json");
    for (const status of RESOLUTION_STATUSES) {
      const first = {
        ...ready,
        status,
        reasonCode: "MIXED_PLACE_RESULTS",
      } as const;
      const second = {
        ...ready,
        status,
        reasonCode: "DECLARED_COUNT_CONFLICT",
      } as const;
      expect(projectPlaceCandidateResolutionResponse(first).state).toBe(
        projectPlaceCandidateResolutionResponse(second).state,
      );
    }
  });

  it("maps all 8 lookup statuses without consulting selection hints", () => {
    expect(PLACE_LOOKUP_STATUSES).toHaveLength(8);
    for (const status of PLACE_LOOKUP_STATUSES) {
      expect(projectPlaceLookupStatus(status), status).toBe(
        ROW_EXPECTATIONS[status],
      );
    }

    const response = loadResponse(
      "place-resolution-ready-ambiguous-two-candidates.json",
    );
    const place = response.places[0]!;
    for (const status of PLACE_LOOKUP_STATUSES) {
      const selected = projectPlaceResolutionRow({
        ...place,
        lookup: {
          ...place.lookup,
          status,
          requiresSelection: true,
          candidates: place.lookup.candidates,
        },
      });
      const unselected = projectPlaceResolutionRow({
        ...place,
        lookup: {
          ...place.lookup,
          status,
          requiresSelection: false,
          candidates: [],
        },
      });
      expect(selected.state, `${status}/requiresSelection=true`).toBe(
        ROW_EXPECTATIONS[status],
      );
      expect(unselected.state, `${status}/requiresSelection=false`).toBe(
        selected.state,
      );
    }
  });

  it("derives PARTIAL count mismatch only for a non-null unequal count", () => {
    const equal = loadResponse(
      "place-resolution-partial-equal-declared-zero-selectable.json",
    );
    const absent = loadResponse(
      "place-resolution-partial-null-declared-zero-selectable.json",
    );
    expect(projectDeclaredPlaceCountMismatch(equal)).toBeNull();
    expect(projectDeclaredPlaceCountMismatch(absent)).toBeNull();

    const unequal = {
      ...equal,
      collectionContext: {
        ...equal.collectionContext!,
        declaredPlaceCount: {
          ...equal.collectionContext!.declaredPlaceCount,
          value: 3,
        },
      },
      reasonCode: "MIXED_PLACE_RESULTS",
    } as const;
    const differentReason = {
      ...unequal,
      reasonCode: "DECLARED_COUNT_SHORTFALL",
    } as const;
    expect(projectDeclaredPlaceCountMismatch(unequal)).toEqual({
      declared: 3,
      extracted: 2,
    });
    expect(projectDeclaredPlaceCountMismatch(differentReason)).toEqual({
      declared: 3,
      extracted: 2,
    });
  });
});

describe("place-resolution response view model", () => {
  it("projects only the source link and validated preview into the hero boundary", () => {
    const response = loadResponse("place-resolution-ready-address-hint.json");
    const hero = projectPlaceResolutionHero(response);

    expect(hero).toEqual({
      sourceUrl: response.input.normalizedUrl,
      previewImageUrl: response.document?.previewImageUrl,
    });
    expect(Object.keys(hero).sort()).toEqual(
      ["previewImageUrl", "sourceUrl"].sort(),
    );
    expect(hero).not.toHaveProperty("saveProof");

    const componentBoundaryInput = {
      ...response,
      document: {
        ...response.document!,
        previewImageUrl: "https://cdninstagram.com.evil.invalid/preview.jpg",
      },
    } as PlaceCandidateResolutionResponse;
    expect(projectPlaceResolutionHero(componentBoundaryInput)).toEqual({
      sourceUrl: response.input.normalizedUrl,
      previewImageUrl: null,
    });
  });

  it("keeps the caption spelling as the row title and Kakao spelling inside candidates", () => {
    const response = loadResponse(
      "place-resolution-ready-ambiguous-two-candidates.json",
    );
    const place = response.places[0]!;
    const captionAndProviderDiffer = {
      ...place,
      placeName: { ...place.placeName, value: "북극의 열대어" },
      lookup: {
        ...place.lookup,
        candidates: [
          { ...place.lookup.candidates[0]!, placeName: "북극의열대어" },
          ...place.lookup.candidates.slice(1),
        ],
      },
    };
    const row = projectPlaceResolutionRow(captionAndProviderDiffer);
    expect(row.captionPlaceName).toBe("북극의 열대어");
    expect(row.candidates[0]?.providerPlaceName).toBe("북극의열대어");
  });

  it("preserves non-empty NO_PLACES rows as unresolved captions and address hints", () => {
    const response = loadResponse(
      "place-resolution-no-candidate-unresolved-rows.json",
    );
    const model = projectPlaceCandidateResolutionResponse(response);
    expect(model.state).toBe("NO_PLACES");
    expect(model.rows).toHaveLength(response.places.length);
    expect(model.rows.map((row) => row.captionPlaceName)).toEqual(
      response.places.map((place) => place.placeName.value),
    );
    expect(model.rows.map((row) => row.addressHint)).toEqual(
      response.places.map((place) => place.addressHint.value),
    );
    for (const row of model.rows) {
      expect(row.state).toBe("UNRESOLVED");
      expect(row.candidates).toEqual([]);
      expect(allowedPlaceRowActions(row.state, row.retryable)).toEqual([]);
    }
  });

  it("removes rows only for FAILED root states", () => {
    const response = loadResponse("place-resolution-ready-address-hint.json");
    const failed = {
      ...response,
      status: "FAILED",
      reasonCode: "UPSTREAM_UNAVAILABLE",
      retryable: true,
    } as const;
    expect(projectPlaceCandidateResolutionResponse(response).rows).toHaveLength(
      1,
    );
    expect(projectPlaceCandidateResolutionResponse(failed).rows).toEqual([]);
  });

  it("projects an exact display-only key allowlist while the parsed response retains diagnostics", () => {
    const response = loadResponse(
      "place-resolution-ready-verified-region.json",
    );
    const model = projectPlaceCandidateResolutionResponse(response);
    const row = model.rows[0]!;
    const candidate = row.candidates[0]!;

    expect(Object.keys(model).sort()).toEqual(
      ["countMismatch", "retryable", "rows", "state"].sort(),
    );
    expect(Object.keys(row).sort()).toEqual(
      [
        "addressHint",
        "candidates",
        "captionPlaceName",
        "placeContextId",
        "retryable",
        "state",
      ].sort(),
    );
    expect(Object.keys(candidate).sort()).toEqual(
      [
        "candidateId",
        "categoryName",
        "displayAddress",
        "isRegionVerified",
        "latitude",
        "longitude",
        "placeUrl",
        "provider",
        "providerPlaceName",
      ].sort(),
    );
    expect(candidate.isRegionVerified).toBe(true);
    expect(candidate.displayAddress).toBe(
      response.places[0]!.lookup.candidates[0]!.roadAddressName ??
        response.places[0]!.lookup.candidates[0]!.addressName,
    );

    expect(response.processingPolicy).toBeTypeOf("string");
    expect(response.access.policyVersion).toBeTypeOf("string");
    expect(response.document?.coverage.channels).toBeDefined();
    expect(response.document?.provenance).toBeDefined();
    expect(response.acquisition.warningCodes).toBeDefined();
    expect(response.cleanup.warningCodes).toBeDefined();
    expect(response.contextExtraction.warningCodes).toBeDefined();
    expect(response.places[0]!.placeName.evidence?.quote).toBeTypeOf("string");
    expect(response.places[0]!.lookup.rejectionReasonCounts).toBeDefined();
    expect(response.places[0]!.lookup.regionPolicyVersion).toBeTypeOf("string");
    expect(response.places[0]!.lookup.requiresSelection).toBe(true);
    expect(response.places[0]!.effectiveRegion?.policyVersion).toBeTypeOf(
      "string",
    );
  });
});

describe("place-resolution conditional action allowlist", () => {
  const none = { retryable: false, selectablePlaceCount: 0 };

  it("exports the exact closed state and action vocabularies", () => {
    expect(RESOLUTION_VIEW_STATES).toEqual([
      "URL_ENTRY_MODAL",
      "LOADING",
      "READY",
      "PARTIAL",
      "NO_PLACES",
      "FAILED",
    ]);
    expect(PLACE_ROW_STATES).toHaveLength(4);
    expect(PLACE_RESOLUTION_ACTIONS).toHaveLength(10);
    expect(PLACE_RESOLUTION_ACTIONS).toContain("RETURN_TO_PRIMARY");
    expect(PLACE_RESOLUTION_ACTIONS).not.toContain("RETURN_TO_MAP");
    expect(shared.allowedResolutionActions).toBe(allowedResolutionActions);
  });

  it("returns the exact actions for local and terminal screen states", () => {
    expect(allowedResolutionActions("URL_ENTRY_MODAL", none)).toEqual([
      "SUBMIT_URL",
      "DISMISS_MODAL",
    ]);
    expect(allowedResolutionActions("LOADING", none)).toEqual([
      "CANCEL_REQUEST",
    ]);
    expect(allowedResolutionActions("READY", none)).toEqual([
      "OPEN_URL_MODAL",
      "RETURN_TO_PRIMARY",
      "SELECT_CANDIDATE",
      "DESELECT_CANDIDATE",
      "COMMIT_SELECTIONS",
      "OPEN_PROVIDER_LINK",
    ]);
    expect(allowedResolutionActions("NO_PLACES", none)).toEqual([
      "OPEN_URL_MODAL",
      "RETURN_TO_PRIMARY",
    ]);
    expect(
      allowedResolutionActions("FAILED", {
        retryable: true,
        selectablePlaceCount: 9,
      }),
    ).toEqual(["OPEN_URL_MODAL", "RETURN_TO_PRIMARY", "RETRY"]);
  });

  it("withholds candidate and commit actions from zero-selectable PARTIAL", () => {
    const zero = allowedResolutionActions("PARTIAL", none);
    expect(zero).toEqual(["OPEN_URL_MODAL", "RETURN_TO_PRIMARY"]);
    expect(zero).not.toContain("SELECT_CANDIDATE");
    expect(zero).not.toContain("COMMIT_SELECTIONS");

    expect(
      allowedResolutionActions("PARTIAL", {
        retryable: true,
        selectablePlaceCount: 1,
      }),
    ).toEqual([
      "OPEN_URL_MODAL",
      "RETURN_TO_PRIMARY",
      "RETRY",
      "SELECT_CANDIDATE",
      "DESELECT_CANDIDATE",
      "COMMIT_SELECTIONS",
      "OPEN_PROVIDER_LINK",
    ]);
  });

  it("gates row retry only on the typed flag", () => {
    expect(allowedPlaceRowActions("SINGLE_CANDIDATE", false)).toEqual([
      "SELECT_CANDIDATE",
      "DESELECT_CANDIDATE",
      "OPEN_PROVIDER_LINK",
    ]);
    expect(allowedPlaceRowActions("NEEDS_CHOICE", true)).toEqual([
      "SELECT_CANDIDATE",
      "DESELECT_CANDIDATE",
      "OPEN_PROVIDER_LINK",
    ]);
    expect(allowedPlaceRowActions("UNRESOLVED", true)).toEqual([]);
    expect(allowedPlaceRowActions("LOOKUP_FAILED", false)).toEqual([]);
    expect(allowedPlaceRowActions("LOOKUP_FAILED", true)).toEqual(["RETRY"]);
  });
});
