import { validateSavedPlaceWalkingRouteResponse } from "./contract";
import {
  type SavedPlaceWalkingRouteContractLimits,
  type SavedPlaceWalkingRouteCoordinate,
  type SavedPlaceWalkingRouteGeoJsonFeatureCollection,
  type SavedPlaceWalkingRouteResponse,
} from "./types";

/**
 * Projects only the validated geometry required by a map source. Route metrics,
 * provider fields, card identifiers and the origin never enter GeoJSON
 * properties, which keeps renderer inspection from becoming a metadata channel.
 */
export const projectSavedPlaceWalkingRouteGeoJson = (
  response: SavedPlaceWalkingRouteResponse,
  limits: Partial<SavedPlaceWalkingRouteContractLimits> = {},
): SavedPlaceWalkingRouteGeoJsonFeatureCollection => {
  const validated = validateSavedPlaceWalkingRouteResponse(response, limits);
  const coordinates = validated.route.geometry.coordinates.map(
    (position) =>
      Object.freeze([...position]) as SavedPlaceWalkingRouteCoordinate,
  );
  return Object.freeze({
    type: "FeatureCollection",
    features: Object.freeze([
      Object.freeze({
        type: "Feature",
        geometry: Object.freeze({
          type: "LineString",
          coordinates: Object.freeze(coordinates),
        }),
        properties: Object.freeze({}),
      }),
    ]) as readonly [
      Readonly<{
        type: "Feature";
        geometry: Readonly<{
          type: "LineString";
          coordinates: readonly SavedPlaceWalkingRouteCoordinate[];
        }>;
        properties: Readonly<Record<never, never>>;
      }>,
    ],
  });
};
