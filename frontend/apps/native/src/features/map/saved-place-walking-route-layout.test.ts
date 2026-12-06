import { describe, expect, it } from 'vitest';

import {
  createNativeSavedPlaceWalkingRouteCameraPadding,
  getNativeSavedPlaceWalkingRouteFrameKey,
  getNativeSavedPlaceWalkingRoutePanelMaxHeight,
  hasNativeSavedPlaceWalkingRouteCameraRoom,
  hasNativeSavedPlaceWalkingRouteFrameSpace,
  hasNativeSavedPlaceWalkingRouteVerticalFrameSpace,
} from './saved-place-walking-route-layout';

describe('Native saved-place walking-route layout', () => {
  it('frames from measured panel and sheet heights instead of fixed overlay guesses', () => {
    expect(
      createNativeSavedPlaceWalkingRouteCameraPadding(
        { panelHeight: 176, sheetHeight: 574 },
        { top: 44, right: 3, bottom: 34, left: 5 },
      ),
    ).toEqual({
      top: 244,
      right: 47,
      bottom: 586,
      left: 49,
    });
  });

  it('requires visible map space around the route after overlay insets', () => {
    const viewport = { width: 402, height: 400 };
    const panelAndSheet = { top: 170, right: 44, bottom: 220, left: 44 };
    expect(hasNativeSavedPlaceWalkingRouteFrameSpace(viewport, panelAndSheet)).toBe(false);
    expect(
      hasNativeSavedPlaceWalkingRouteFrameSpace(viewport, {
        ...panelAndSheet,
        bottom: 12,
      }),
    ).toBe(true);
    expect(
      hasNativeSavedPlaceWalkingRouteFrameSpace({ width: 0, height: 0 }, panelAndSheet),
    ).toBe(false);
    expect(hasNativeSavedPlaceWalkingRouteVerticalFrameSpace(viewport, panelAndSheet)).toBe(false);
  });

  it('caps the scrollable panel to preserve room without reducing the measured camera inset', () => {
    expect(getNativeSavedPlaceWalkingRoutePanelMaxHeight(null, 44)).toBeUndefined();
    expect(getNativeSavedPlaceWalkingRoutePanelMaxHeight(400, 44)).toBe(140);
    expect(getNativeSavedPlaceWalkingRoutePanelMaxHeight(250, 44)).toBe(96);
    const viewport = { width: 390, height: 400 };
    const padding = createNativeSavedPlaceWalkingRouteCameraPadding(
      { panelHeight: 140, sheetHeight: 0 },
      { top: 44, right: 0, bottom: 0, left: 0 },
    );
    expect(padding).toEqual({ top: 208, right: 44, bottom: 12, left: 44 });
    expect(hasNativeSavedPlaceWalkingRouteFrameSpace(viewport, padding)).toBe(true);
    expect(hasNativeSavedPlaceWalkingRouteCameraRoom(viewport, padding)).toBe(true);
    expect(
      hasNativeSavedPlaceWalkingRouteCameraRoom(viewport, { ...padding, top: 400 }),
    ).toBe(false);
  });

  it('reconsiders the same route when its sheet or viewport changes', () => {
    const viewport = { width: 390, height: 652 };
    const padding = { top: 208, right: 44, bottom: 12, left: 44 };
    const original = getNativeSavedPlaceWalkingRouteFrameKey(4, 7, viewport, padding, null);
    expect(getNativeSavedPlaceWalkingRouteFrameKey(4, 7, viewport, padding, null)).toBe(original);
    expect(
      getNativeSavedPlaceWalkingRouteFrameKey(4, 7, viewport, { ...padding, bottom: 220 }, 1),
    ).not.toBe(original);
    expect(
      getNativeSavedPlaceWalkingRouteFrameKey(4, 7, { ...viewport, height: 600 }, padding, null),
    ).not.toBe(original);
    expect(
      getNativeSavedPlaceWalkingRouteFrameKey(4, 7, viewport, padding, 1),
    ).not.toBe(original);
  });
});
