import { describe, expect, it } from "vitest";

import * as root from "../index";
import * as subpath from "@pinpop/shared/saved-place-walking-route";

describe("saved-place walking route public API", () => {
  it("publishes an additive subpath without changing the root export surface", () => {
    expect(subpath.SAVED_PLACE_WALKING_ROUTE_ENDPOINT).toBe(
      "/api/v2/saved-place-walking-routes",
    );
    expect(subpath.buildSavedPlaceWalkingRouteRequest).toBeTypeOf("function");
    expect(subpath.reduceSavedPlaceWalkingRouteState).toBeTypeOf("function");
    expect("SAVED_PLACE_WALKING_ROUTE_ENDPOINT" in root).toBe(false);
  });

  it("exports no availability, readiness or preflight projection", () => {
    const forbidden = Object.keys(subpath).filter((name) =>
      /availability|readiness|preflight/iu.test(name),
    );
    expect(forbidden).toEqual([]);
  });
});
