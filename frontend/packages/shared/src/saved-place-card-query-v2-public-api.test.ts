import { describe, expect, it } from "vitest";

import * as shared from "./index";
import * as librarySubpath from "@pinpop/shared/saved-place-card-query-v2";

describe("saved-place library v2 public API", () => {
  it("publishes one root namespace and the exact package subpath", () => {
    expect(shared.placeCardLibraryQueryV2Contract.buildSavedPlaceCardLibraryQueryV2)
      .toBe(librarySubpath.buildSavedPlaceCardLibraryQueryV2);
    expect(shared.placeCardLibraryQueryV2Contract.parseSavedPlaceCardLibraryListV2Response)
      .toBe(librarySubpath.parseSavedPlaceCardLibraryListV2Response);
    expect("buildSavedPlaceCardLibraryQueryV2" in shared).toBe(false);
    expect(shared.placeCardQueryContract).toBeDefined();
  });
});
