import {
  SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
  SAVED_PLACE_WALKING_ROUTE_OBSERVATION_FIELDS,
  SAVED_PLACE_WALKING_ROUTE_RETENTION_DENYLIST,
  type SavedPlaceWalkingRouteDisclosureSemantics,
  type SavedPlaceWalkingRouteObservationField,
} from "./types";
import { SavedPlaceWalkingRouteContractViolation } from "./contract";

export const SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_SEMANTICS = Object.freeze({
  version: SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
  shownBeforeLocationRead: true,
  routingCoordinateTransfer: Object.freeze([
    "PINPOP_BACKEND",
    "ROUTE_PROVIDER",
  ]) as readonly ["PINPOP_BACKEND", "ROUTE_PROVIDER"],
  remoteBasemapRouteDerivedResourceRequestsMayOccur: true,
  rawCoordinateOrGeometryDirectBasemapTransfer: false,
  pinpopRetention: "NO_NEW_RETENTION",
  externalProviderRetention: "NOT_PROMISED",
  confirmationStorage: "LOCAL_VERSION_MARKER_ONLY",
}) satisfies SavedPlaceWalkingRouteDisclosureSemantics;

export const isSavedPlaceWalkingRouteObservationField = (
  value: unknown,
): value is SavedPlaceWalkingRouteObservationField =>
  typeof value === "string" &&
  SAVED_PLACE_WALKING_ROUTE_OBSERVATION_FIELDS.includes(
    value as SavedPlaceWalkingRouteObservationField,
  );

/**
 * Fails closed for telemetry schemas: only the low-cardinality field names in
 * the approved allowlist may be registered. Values remain adapter-owned and
 * must never carry identifiers, coordinates, geometry or raw messages.
 */
export const assertSavedPlaceWalkingRouteObservationFields = (
  values: readonly unknown[],
): readonly SavedPlaceWalkingRouteObservationField[] => {
  if (!Array.isArray(values)) {
    throw new SavedPlaceWalkingRouteContractViolation(
      "observation fields must be an array",
    );
  }
  const fields = values.map((value) => {
    if (!isSavedPlaceWalkingRouteObservationField(value)) {
      throw new SavedPlaceWalkingRouteContractViolation(
        "observation field is outside the approved low-cardinality allowlist",
      );
    }
    return value;
  });
  if (new Set(fields).size !== fields.length) {
    throw new SavedPlaceWalkingRouteContractViolation(
      "observation fields must not contain duplicates",
    );
  }
  return Object.freeze(fields);
};

export const isSavedPlaceWalkingRouteRetentionDeniedField = (
  value: unknown,
): boolean =>
  typeof value === "string" &&
  SAVED_PLACE_WALKING_ROUTE_RETENTION_DENYLIST.includes(
    value as (typeof SAVED_PLACE_WALKING_ROUTE_RETENTION_DENYLIST)[number],
  );
