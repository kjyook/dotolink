import { describe, expect, it } from "vitest";

import * as publicMapApi from "./index";
import {
  MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT,
  MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_BOUNDS,
  MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SEED,
  MENTOR_DEMO_MAP_OVERLAY_PLACEMENT,
  deriveMapOverlayPlacement,
  validateMapOverlayCalibrationSelection,
} from "./mentor-demo-map-overlay-calibration";
import { MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SELECTION } from "./mentor-demo-map-overlay-calibration-selection";
import { MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE } from "./user-approved-map-theme";

function selection(favorite: readonly [number, number], squirrel = favorite) {
  return { favorite, squirrel };
}

function cloneJson<T>(value: T): T {
  return JSON.parse(JSON.stringify(value)) as T;
}

describe("mentor demo map overlay calibration", () => {
  it("publishes immutable bounds and derives the current deeply frozen placement", () => {
    expect(MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT).toEqual({
      width: 256,
      height: 256,
      pixelRatio: 4,
      favoriteOuterSize: 56,
    });
    expect(MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_BOUNDS).toEqual({
      x: [112, 144],
      y: [216, 248],
    });
    expect(MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SEED).toEqual({
      favorite: [128, 232],
      squirrel: [128, 232],
    });
    expect(
      validateMapOverlayCalibrationSelection(
        MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SELECTION,
      ),
    ).toMatchObject({
      kind: "valid",
      selection: MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SELECTION,
    });
    expect(MENTOR_DEMO_MAP_OVERLAY_PLACEMENT).toEqual(
      deriveMapOverlayPlacement(MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SELECTION),
    );
    expect(MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.favorite.assetHotspot).toEqual(
      MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SELECTION.favorite,
    );
    expect(MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.squirrel.assetHotspot).toEqual(
      MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SELECTION.squirrel,
    );

    expect(Object.isFrozen(MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT)).toBe(true);
    expect(Object.isFrozen(MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_BOUNDS)).toBe(
      true,
    );
    expect(Object.isFrozen(MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SEED)).toBe(
      true,
    );
    expect(Object.isFrozen(MENTOR_DEMO_MAP_OVERLAY_PLACEMENT)).toBe(true);
    expect(
      Object.isFrozen(MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.favorite),
    ).toBe(true);
    expect(
      Object.isFrozen(MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.favorite.assetHotspot),
    ).toBe(true);
    expect(
      Object.isFrozen(MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.squirrel),
    ).toBe(true);
    expect(
      Object.isFrozen(MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.squirrel.iconOffset),
    ).toBe(true);
  });

  it("keeps the raw selection and seed out of the public map barrel", () => {
    expect(
      "MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SELECTION" in publicMapApi,
    ).toBe(false);
    expect("MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SEED" in publicMapApi).toBe(
      false,
    );
  });

  it.each([
    [112, 216],
    [144, 248],
    [128, 232],
  ] as const)("accepts inclusive integer hotspot %s,%s", (x, y) => {
    expect(
      validateMapOverlayCalibrationSelection(selection([x, y])),
    ).toMatchObject({ kind: "valid" });
  });

  it.each([
    [111, 232],
    [145, 232],
    [128, 215],
    [128, 249],
    [128.5, 232],
    [128, Number.NaN],
    [Number.POSITIVE_INFINITY, 232],
  ] as const)("rejects out-of-contract hotspot %s,%s", (x, y) => {
    expect(
      validateMapOverlayCalibrationSelection(selection([x, y])),
    ).toEqual({
      kind: "rejected",
      reason: "INVALID_OVERLAY_CALIBRATION_SELECTION",
    });
  });

  it("rejects malformed, accessor and symbol-bearing selections without invoking accessors", () => {
    let getterCalls = 0;
    const accessorSelection = Object.defineProperty(
      { squirrel: [128, 232] },
      "favorite",
      {
        enumerable: true,
        get() {
          getterCalls += 1;
          return [128, 232];
        },
      },
    );
    const accessorTuple = [128, 232];
    Object.defineProperty(accessorTuple, "0", {
      enumerable: true,
      get() {
        getterCalls += 1;
        return 128;
      },
    });

    for (const value of [
      null,
      [128, 232],
      { favorite: [128, 232] },
      { favorite: [128, 232], squirrel: [128, 232], extra: true },
      { favorite: [128, 232, 240], squirrel: [128, 232] },
      accessorSelection,
      { favorite: accessorTuple, squirrel: [128, 232] },
      Object.assign(
        { favorite: [128, 232], squirrel: [128, 232] },
        { [Symbol("unsafe")]: true },
      ),
    ]) {
      expect(validateMapOverlayCalibrationSelection(value)).toMatchObject({
        kind: "rejected",
      });
    }

    expect(getterCalls).toBe(0);
  });

  it("derives independent favorite and squirrel placement without mutating input", () => {
    const input = selection([112, 216], [144, 248]);
    const before = cloneJson(input);
    const placement = deriveMapOverlayPlacement(input);

    expect(input).toEqual(before);
    expect(placement).toEqual({
      favorite: {
        assetHotspot: [112, 216],
        logicalHotspot: [28, 54],
        outerPosition: { left: 0, top: 2 },
        transformOrigin: [28, 54],
      },
      squirrel: {
        assetHotspot: [144, 248],
        logicalHotspot: [36, 62],
        iconOffset: [-4, 2],
      },
    });
  });

  it.each([0.01, 0.48, 0.62, 1, 1.75, 8])(
    "keeps both authored contact points fixed for positive scale %s",
    (scale) => {
      const placement = deriveMapOverlayPlacement(
        selection([120, 224], [136, 240]),
      );

      expect(placement).not.toBeNull();
      const favorite = placement!.favorite;
      const squirrel = placement!.squirrel;

      expect(
        (favorite.outerPosition.left +
          favorite.transformOrigin[0] -
          28) *
          scale,
      ).toBe(0);
      expect(
        (favorite.outerPosition.top +
          favorite.transformOrigin[1] -
          56) *
          scale,
      ).toBe(0);
      expect(
        (-32 + squirrel.iconOffset[0] + squirrel.assetHotspot[0] / 4) *
          scale,
      ).toBe(0);
      expect(
        (-64 + squirrel.iconOffset[1] + squirrel.assetHotspot[1] / 4) *
          scale,
      ).toBe(0);
    },
  );

  it("does not alter the approved candidate identity or manifest contract", () => {
    expect(MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.candidateId).toBe(
      "pinpop-honey-garden-t5-r3-s3-v8",
    );
    expect(MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.favorite.pixelRatio).toBe(
      4,
    );
    expect(MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.manifestDigest).toBe(
      "5186f27892e728c4c23ee63468a855eebcefa1bbf59c9173e14ac6a8da722fed",
    );
    expect(
      Object.prototype.hasOwnProperty.call(
        MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.favorite,
        "coordinateHotspot",
      ),
    ).toBe(false);
  });
});
