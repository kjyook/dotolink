import { describe, expect, it } from 'vitest';
import {
  createInitialSavedPlaceWalkingRouteState,
  reduceSavedPlaceWalkingRouteState,
} from '@pinpop/shared/saved-place-walking-route';

import {
  NATIVE_SAVED_PLACE_WALKING_ROUTE_CASING_LAYER_ID,
  NATIVE_SAVED_PLACE_WALKING_ROUTE_MAIN_LAYER_ID,
  NATIVE_SAVED_PLACE_WALKING_ROUTE_SOURCE_ID,
  NATIVE_SAVED_PLACE_WALKING_ROUTE_SQUIRREL_LAYER_ID,
  projectNativeSavedPlaceWalkingRouteGeoJson,
} from './saved-place-walking-route-renderer';
import source from './local-map-canvas.tsx?raw';

// Repository-fixed synthetic non-user fixture; never derived from runtime or actual user data.
const SYNTHETIC_NON_USER_CARD_ID = '10000000-0000-4000-8000-000000000241';
const SYNTHETIC_NON_USER_ORIGIN = { longitude: 126.978, latitude: 37.5665 } as const;

function requesting() {
  const started = reduceSavedPlaceWalkingRouteState(createInitialSavedPlaceWalkingRouteState(), {
    type: 'START',
    cardId: SYNTHETIC_NON_USER_CARD_ID,
  });
  return reduceSavedPlaceWalkingRouteState(started, {
    type: 'ORIGIN_ACCEPTED',
    generation: started.generation,
    origin: SYNTHETIC_NON_USER_ORIGIN,
  });
}

function ready() {
  const state = requesting();
  return reduceSavedPlaceWalkingRouteState(state, {
    type: 'REQUEST_SUCCEEDED',
    generation: state.generation,
    response: {
      schemaVersion: 'pinpop-saved-place-walking-route.v2',
      route: {
        mode: 'WALK',
        distanceMeters: 1_420,
        durationSeconds: 1_020,
        geometry: {
          type: 'LineString',
          coordinates: [
            [126.978, 37.5665],
            [126.984, 37.571],
          ],
        },
        provider: 'KAKAO_MAP',
        attribution: { displayText: '카카오맵 제공' },
      },
    },
  });
}

describe('Native saved-place walking-route renderer', () => {
  it('uses one memory-only GeoJSON source for accepted origin and validated route geometry', () => {
    expect(projectNativeSavedPlaceWalkingRouteGeoJson(requesting())).toEqual({
      type: 'FeatureCollection',
      features: [
        {
          type: 'Feature',
          properties: {},
          geometry: { type: 'Point', coordinates: [126.978, 37.5665] },
        },
      ],
    });
    const projected = projectNativeSavedPlaceWalkingRouteGeoJson(ready());
    expect(projected?.features).toHaveLength(2);
    expect(projected?.features[0]?.geometry.type).toBe('LineString');
    expect(projected?.features[1]?.geometry.type).toBe('Point');
    expect(JSON.stringify(projected)).not.toContain(SYNTHETIC_NON_USER_CARD_ID);
    expect(JSON.stringify(projected)).not.toMatch(/distance|duration|provider|attribution/i);
  });

  it('declares casing/main below saved pins and the accepted-origin squirrel above them', () => {
    const routeSource = source.indexOf(`id={NATIVE_SAVED_PLACE_WALKING_ROUTE_SOURCE_ID}`);
    const casing = source.indexOf(`id={NATIVE_SAVED_PLACE_WALKING_ROUTE_CASING_LAYER_ID}`);
    const main = source.indexOf(`id={NATIVE_SAVED_PLACE_WALKING_ROUTE_MAIN_LAYER_ID}`);
    const savedPins = source.indexOf('<SavedPlaceMapLayers');
    const routeSquirrel = source.indexOf(`id={NATIVE_SAVED_PLACE_WALKING_ROUTE_SQUIRREL_LAYER_ID}`);
    const generalSquirrel = source.lastIndexOf('<NativeUserLocationSquirrelLayer');

    expect([routeSource, casing, main, savedPins, routeSquirrel, generalSquirrel]).not.toContain(
      -1,
    );
    expect(routeSource).toBeLessThan(casing);
    expect(casing).toBeLessThan(main);
    expect(main).toBeLessThan(savedPins);
    expect(savedPins).toBeLessThan(routeSquirrel);
    expect(routeSquirrel).toBeLessThan(generalSquirrel);
    expect(source).toContain('paint={NATIVE_WALKING_ROUTE_GROUND_PAINT}');
    expect(source).toContain('paint={NATIVE_WALKING_ROUTE_FOOTPRINT_PAINT}');
    expect(source).toContain("'line-cap': 'round'");
    expect(source).toContain("'line-join': 'round'");
    expect(source).toContain('activeCamera.fitBounds');
    expect(source).toContain('duration: reduceMotion ? 0 : 600');
    expect(source).toContain('if (framedWalkingRoute.current === frameKey) return;');
    expect(source).toContain('savedPlaceListFocus?.intent?.id ?? null');
    expect(source).toContain('onCameraMoved: invalidateWalkingRouteFrame');
    expect(source).toContain('contentInset={mapContentInset}');
    expect(source).toContain('padding: walkingRouteCameraPadding');
    expect(source).toContain('const hasFrameSpace = hasNativeSavedPlaceWalkingRouteFrameSpace(');
    expect(source).toContain('hasNativeSavedPlaceWalkingRouteCameraRoom(viewport, walkingRouteCameraPadding)');
    expect(source).toContain('framedWalkingRoute.current = null;');
    expect(source).toContain("walkingRouteState?.phase === 'ACQUIRING'");
    expect(source).toContain("walkingRouteState?.phase === 'REQUESTING'");
    expect(source).toContain("walkingRouteState?.phase === 'READY'");
    expect(source).toContain('? EMPTY_NATIVE_SAVED_PLACE_MAP_INSET');
    expect(source).toContain('framedWalkingRoute.current = frameKey;');
    expect(source).toContain('walkingRouteCameraPadding === null');
    expect(source).not.toContain(
      'walkingRouteCameraPadding = { top: 88, right: 44, bottom: 300, left: 44 }',
    );
    expect(source).toContain(
      "if (!walkingRouteProjection.failed || walkingRouteState?.phase !== 'READY') return;",
    );
    expect(source).toContain(
      "if (!routeSquirrelRequested || !squirrelFailed || walkingRouteState?.phase !== 'READY') return;",
    );
    expect(source).not.toContain('followUserLocation');
    expect(NATIVE_SAVED_PLACE_WALKING_ROUTE_SOURCE_ID).toBe(
      'pinpop-native-saved-place-walking-route',
    );
    expect(NATIVE_SAVED_PLACE_WALKING_ROUTE_CASING_LAYER_ID).not.toBe(
      NATIVE_SAVED_PLACE_WALKING_ROUTE_MAIN_LAYER_ID,
    );
    expect(NATIVE_SAVED_PLACE_WALKING_ROUTE_SQUIRREL_LAYER_ID).not.toBe(
      NATIVE_SAVED_PLACE_WALKING_ROUTE_MAIN_LAYER_ID,
    );
  });
});
