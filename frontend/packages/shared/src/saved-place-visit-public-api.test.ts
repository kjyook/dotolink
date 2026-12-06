import { describe, expect, it } from "vitest";

import { savedPlaceVisitContract } from "./index";
import * as subpathContract from "./saved-place-visit";

describe("saved-place visit public API", () => {
  it("exposes the exact subpath contract through the root namespace", () => {
    expect(savedPlaceVisitContract.parseSavedPlaceVisitCardId).toBe(
      subpathContract.parseSavedPlaceVisitCardId,
    );
    expect(savedPlaceVisitContract.parseSavedPlaceVisitPlanResponse).toBe(
      subpathContract.parseSavedPlaceVisitPlanResponse,
    );
    expect(savedPlaceVisitContract.SAVED_PLACE_VISIT_STATE_SCHEMA_VERSION).toBe(
      "pinpop-saved-place-visit-state.v1",
    );
    expect(savedPlaceVisitContract).not.toHaveProperty("SavedPlaceVisitPlan");
  });
});
