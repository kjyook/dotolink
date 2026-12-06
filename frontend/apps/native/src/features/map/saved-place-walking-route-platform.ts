import type { NativeLocationUsageGate } from './location-usage-gate';
import AsyncStorage from '@react-native-async-storage/async-storage';

import { createNativeSavedPlaceWalkingRouteOriginPort } from './saved-place-walking-route-origin';
import {
  createNativeSavedPlaceWalkingRouteRuntime,
  type NativeSavedPlaceWalkingRouteRequestResult,
  type NativeSavedPlaceWalkingRouteRuntime,
} from './saved-place-walking-route-runtime';
import type { SavedPlaceWalkingRoutePosition } from '@pinpop/shared/saved-place-walking-route';
import type { NativeMapWalkingRoutePermissionPort } from './walking-route-permission/permission-port';

export function createNativeSavedPlaceWalkingRoutePlatformRuntime(
  request: (
    cardId: string,
    origin: SavedPlaceWalkingRoutePosition,
    signal: AbortSignal,
  ) => Promise<NativeSavedPlaceWalkingRouteRequestResult>,
  lifecycle?: Readonly<{
    locationUsage?: NativeLocationUsageGate;
    currentPrincipalEpoch: () => number | null;
    permission: () => NativeMapWalkingRoutePermissionPort | null;
  }>,
): NativeSavedPlaceWalkingRouteRuntime {
  return createNativeSavedPlaceWalkingRouteRuntime({
    storage: {
      getItem: (key) => AsyncStorage.getItem(key),
      setItem: (key, value) => AsyncStorage.setItem(key, value),
    },
    origin: createNativeSavedPlaceWalkingRouteOriginPort(),
    request,
    ...lifecycle,
  });
}
