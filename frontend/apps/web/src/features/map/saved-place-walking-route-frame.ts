import type {
  SavedPlaceWalkingRouteCoordinate,
  SavedPlaceWalkingRoutePosition,
} from '@pinpop/shared/saved-place-walking-route';

export interface SavedPlaceWalkingRouteFrameIdentity<TMap> {
  readonly map: TMap;
  readonly generation: number;
}

export function shouldFrameSavedPlaceWalkingRoute<TMap>(
  framed: SavedPlaceWalkingRouteFrameIdentity<TMap> | null,
  map: TMap,
  generation: number,
): boolean {
  return framed === null || framed.map !== map || framed.generation !== generation;
}

export function resolveSavedPlaceWalkingRouteFrameCoordinates(
  origin: SavedPlaceWalkingRoutePosition | null,
  routeCoordinates: readonly SavedPlaceWalkingRouteCoordinate[],
): readonly SavedPlaceWalkingRouteCoordinate[] {
  if (origin === null) return routeCoordinates;
  return [[origin.longitude, origin.latitude], ...routeCoordinates];
}
