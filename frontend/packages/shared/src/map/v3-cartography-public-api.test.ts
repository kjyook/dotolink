import { describe, expect, it } from "vitest";

import {
  PINPOP_V3_CARTOGRAPHY_MANIFEST,
  PINPOP_V3_CARTOGRAPHY_REVISION,
  PINPOP_V3_PLANET_V4_SEMANTIC_RULES,
  mapPinpopV3CartographyTheme,
  placeCardLibraryListClientContract,
  validatePinpopV3CartographyBudget,
  validatePinpopV3CartographyManifest,
} from "../index";
import {
  createSavedPlaceLibraryList,
} from "../saved-place-card-library-list-client";
import type {
  PinpopV3CartographyAsset,
  PinpopV3CartographyManifest,
  PinpopV3CartographySemanticRole,
  PinpopV3CartographyThemeOperation,
  PinpopV3CartographyThemeResult,
} from "../index";

describe("PinPop V3 cartography public API", () => {
  it("re-exports the provider-neutral manifest and pure mapper contract", () => {
    const asset: PinpopV3CartographyAsset =
      PINPOP_V3_CARTOGRAPHY_MANIFEST.assets[0];
    const manifest: PinpopV3CartographyManifest =
      PINPOP_V3_CARTOGRAPHY_MANIFEST;
    const role: PinpopV3CartographySemanticRole = asset.semanticRole;
    const operation: PinpopV3CartographyThemeOperation = {
      layerId: "repository-synthetic",
      semanticRole: role,
      property: "background-pattern",
      assetId: asset.logicalId,
    };
    const result: PinpopV3CartographyThemeResult = mapPinpopV3CartographyTheme({
      version: 8,
      layers: [],
    });

    expect(PINPOP_V3_CARTOGRAPHY_REVISION).toBe("pinpop-v3-cartography/v1");
    expect(manifest.assets).toHaveLength(10);
    expect(PINPOP_V3_PLANET_V4_SEMANTIC_RULES).toHaveLength(14);
    expect(operation.assetId).toBe(asset.logicalId);
    expect(result.kind).toBe("rejected");
    expect(validatePinpopV3CartographyManifest).toBeTypeOf("function");
    expect(validatePinpopV3CartographyBudget).toBeTypeOf("function");
    expect(mapPinpopV3CartographyTheme).toBeTypeOf("function");
  });

  it("keeps V3 map exports and the saved-place client namespace distinct at the root", () => {
    expect(
      placeCardLibraryListClientContract.createSavedPlaceLibraryList,
    ).toBe(createSavedPlaceLibraryList);
    expect(
      placeCardLibraryListClientContract.SAVED_PLACE_LIBRARY_LIST_ENDPOINT,
    ).toBe("/api/v1/saved-place-cards");
    expect(placeCardLibraryListClientContract).not.toHaveProperty(
      "PINPOP_V3_CARTOGRAPHY_REVISION",
    );
    expect(PINPOP_V3_CARTOGRAPHY_MANIFEST).not.toBe(
      placeCardLibraryListClientContract,
    );
  });
});
