import {
  projectSavedPlaceWalkingRouteGeoJson,
  type SavedPlaceWalkingRouteState,
} from '@pinpop/shared/saved-place-walking-route';

export const NATIVE_SAVED_PLACE_WALKING_ROUTE_SOURCE_ID = 'pinpop-native-saved-place-walking-route';
export const NATIVE_SAVED_PLACE_WALKING_ROUTE_CASING_LAYER_ID =
  'pinpop-native-saved-place-walking-route-casing';
export const NATIVE_SAVED_PLACE_WALKING_ROUTE_MAIN_LAYER_ID =
  'pinpop-native-saved-place-walking-route-main';
export const NATIVE_SAVED_PLACE_WALKING_ROUTE_SQUIRREL_LAYER_ID =
  'pinpop-native-saved-place-walking-route-squirrel';

/**
 * The renderer source contains geometry only: one validated route line and the
 * accepted one-shot origin point. Card identity, metrics and provider metadata
 * never enter the map source.
 */
export function projectNativeSavedPlaceWalkingRouteGeoJson(
  state: SavedPlaceWalkingRouteState,
): GeoJSON.FeatureCollection | null {
  const features: GeoJSON.Feature[] = [];
  if (state.routeVisible && state.response !== null) {
    const route = projectSavedPlaceWalkingRouteGeoJson(state.response);
    features.push(route.features[0] as unknown as GeoJSON.Feature);
  }
  if (state.squirrelVisible && state.origin !== null) {
    features.push({
      type: 'Feature',
      properties: {},
      geometry: {
        type: 'Point',
        coordinates: [state.origin.longitude, state.origin.latitude],
      },
    });
  }
  return features.length === 0 ? null : { type: 'FeatureCollection', features };
}
