import { describe, expect, it } from "vitest";

import * as shared from "./index";
import * as subpath from "@pinpop/shared/saved-place-map-preview";

describe("saved-place map preview public API", () => {
  it("publishes one root namespace and the exact package subpath", () => {
    expect(shared.savedPlaceMapPreviewContract.buildSavedPlaceMapPreviewRequest)
      .toBe(subpath.buildSavedPlaceMapPreviewRequest);
    expect(shared.savedPlaceMapPreviewContract.createSavedPlaceMapPreviewController)
      .toBe(subpath.createSavedPlaceMapPreviewController);
    expect(shared.savedPlaceMapPreviewContract.SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION)
      .toBe("pinpop-saved-place-map-preview.v1");
    expect("buildSavedPlaceMapPreviewRequest" in shared).toBe(false);
    expect(shared.savedPlaceMapPreviewContract.parseSavedPlaceMapPreviewV2Response)
      .toBe(subpath.parseSavedPlaceMapPreviewV2Response);
    expect(shared.savedPlaceMapPreviewContract.createSavedPlaceMapPreviewV2Controller)
      .toBe(subpath.createSavedPlaceMapPreviewV2Controller);
    expect(shared.savedPlaceMapPreviewContract.buildSavedPlaceMapPreviewV2Request)
      .toBe(subpath.buildSavedPlaceMapPreviewV2Request);
    expect(subpath.SAVED_PLACE_MAP_PREVIEW_V2_SCHEMA_VERSION)
      .toBe("pinpop-saved-place-map-preview.v2");
  });
});
