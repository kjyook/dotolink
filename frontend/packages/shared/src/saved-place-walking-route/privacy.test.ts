import { describe, expect, it } from "vitest";

import {
  SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_SEMANTICS,
  SAVED_PLACE_WALKING_ROUTE_OBSERVATION_FIELDS,
  SAVED_PLACE_WALKING_ROUTE_RETENTION_DENYLIST,
  SavedPlaceWalkingRouteContractViolation,
  assertSavedPlaceWalkingRouteObservationFields,
  isSavedPlaceWalkingRouteRetentionDeniedField,
} from "./index";

describe("saved-place walking route privacy boundary", () => {
  it("keeps disclosure semantics distinct from an external zero-retention claim", () => {
    expect(SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_SEMANTICS).toEqual({
      version: "pinpop-saved-place-walking-route-disclosure.v2",
      shownBeforeLocationRead: true,
      routingCoordinateTransfer: ["PINPOP_BACKEND", "ROUTE_PROVIDER"],
      remoteBasemapRouteDerivedResourceRequestsMayOccur: true,
      rawCoordinateOrGeometryDirectBasemapTransfer: false,
      pinpopRetention: "NO_NEW_RETENTION",
      externalProviderRetention: "NOT_PROMISED",
      confirmationStorage: "LOCAL_VERSION_MARKER_ONLY",
    });
  });

  it("enumerates every route-session field forbidden from retained evidence", () => {
    expect(SAVED_PLACE_WALKING_ROUTE_RETENTION_DENYLIST).toEqual([
      "rawFix",
      "origin",
      "routingOnlyDestination",
      "routeGeometry",
      "requestSideCardIdCopy",
      "distanceMeters",
      "durationSeconds",
      "providerRawResponse",
      "credentialValue",
    ]);
    for (const field of SAVED_PLACE_WALKING_ROUTE_RETENTION_DENYLIST) {
      expect(isSavedPlaceWalkingRouteRetentionDeniedField(field)).toBe(true);
    }
  });

  it("accepts only the approved low-cardinality observation schema", () => {
    expect(
      assertSavedPlaceWalkingRouteObservationFields(
        SAVED_PLACE_WALKING_ROUTE_OBSERVATION_FIELDS,
      ),
    ).toEqual(SAVED_PLACE_WALKING_ROUTE_OBSERVATION_FIELDS);
    for (const forbidden of [
      "origin",
      "cardId",
      "geometry",
      "distanceMeters",
      "rawMessage",
      "authorization",
    ]) {
      expect(() =>
        assertSavedPlaceWalkingRouteObservationFields([forbidden]),
      ).toThrowError(SavedPlaceWalkingRouteContractViolation);
    }
    expect(() =>
      assertSavedPlaceWalkingRouteObservationFields(["provider", "provider"]),
    ).toThrowError(/duplicates/u);
  });
});
