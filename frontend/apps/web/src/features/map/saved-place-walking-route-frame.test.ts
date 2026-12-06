import { describe, expect, it } from 'vitest';

import {
  resolveSavedPlaceWalkingRouteFrameCoordinates,
  shouldFrameSavedPlaceWalkingRoute,
} from './saved-place-walking-route-frame';

describe('saved-place walking-route framing', () => {
  it('includes the accepted origin when the provider route starts at a snapped road point', () => {
    expect(
      resolveSavedPlaceWalkingRouteFrameCoordinates({ longitude: 126.978, latitude: 37.5665 }, [
        [126.979, 37.567],
        [127.01, 37.575],
      ]),
    ).toEqual([
      [126.978, 37.5665],
      [126.979, 37.567],
      [127.01, 37.575],
    ]);
  });

  it('reframes when the route generation or map instance changes', () => {
    const remoteMap = {};
    const localMap = {};
    const framed = { map: remoteMap, generation: 7 };

    expect(shouldFrameSavedPlaceWalkingRoute(framed, remoteMap, 7)).toBe(false);
    expect(shouldFrameSavedPlaceWalkingRoute(framed, remoteMap, 8)).toBe(true);
    expect(shouldFrameSavedPlaceWalkingRoute(framed, localMap, 7)).toBe(true);
  });
});
