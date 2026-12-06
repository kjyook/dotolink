export interface NativeSavedPlaceWalkingRouteOverlayLayout {
  readonly panelHeight: number;
  readonly sheetHeight: number;
}

export interface NativeSavedPlaceWalkingRouteCameraPadding {
  readonly top: number;
  readonly right: number;
  readonly bottom: number;
  readonly left: number;
}

interface NativeSavedPlaceWalkingRouteSafeAreaInsets {
  readonly top: number;
  readonly right: number;
  readonly bottom: number;
  readonly left: number;
}

const ROUTE_OVERLAY_GAP = 12;
const ROUTE_HORIZONTAL_PADDING = 44;
const ROUTE_MIN_VISIBLE_SPAN = 180;

/** Check the exact inset requested from fitBounds, not the overlay's host-relative position. */
export function hasNativeSavedPlaceWalkingRouteFrameSpace(
  viewport: Readonly<{ width: number; height: number }>,
  padding: NativeSavedPlaceWalkingRouteCameraPadding,
): boolean {
  return (
    viewport.width >= padding.left + padding.right + ROUTE_MIN_VISIBLE_SPAN &&
    hasNativeSavedPlaceWalkingRouteVerticalFrameSpace(viewport, padding)
  );
}

export function hasNativeSavedPlaceWalkingRouteVerticalFrameSpace(
  viewport: Readonly<{ height: number }>,
  padding: NativeSavedPlaceWalkingRouteCameraPadding,
): boolean {
  return viewport.height >= padding.top + padding.bottom + ROUTE_MIN_VISIBLE_SPAN;
}

export function hasNativeSavedPlaceWalkingRouteCameraRoom(
  viewport: Readonly<{ width: number; height: number }>,
  padding: NativeSavedPlaceWalkingRouteCameraPadding,
): boolean {
  return (
    viewport.width > padding.left + padding.right &&
    viewport.height > padding.top + padding.bottom
  );
}

/** Limit the scrollable panel, not the camera inset, so route endpoints stay outside it. */
export function getNativeSavedPlaceWalkingRoutePanelMaxHeight(
  viewportHeight: number | null,
  safeAreaTop: number,
): number | undefined {
  if (viewportHeight === null || !Number.isFinite(viewportHeight) || viewportHeight <= 0)
    return undefined;
  const visibleMapSpan = Math.min(ROUTE_MIN_VISIBLE_SPAN, viewportHeight / 2);
  const preferred = viewportHeight - visibleMapSpan - safeAreaTop - ROUTE_OVERLAY_GAP * 3;
  const cameraRoom = viewportHeight - safeAreaTop - ROUTE_OVERLAY_GAP * 3 - 1;
  return Math.max(0, Math.min(cameraRoom, Math.max(96, preferred)));
}

export function getNativeSavedPlaceWalkingRouteFrameKey(
  rendererRevision: number,
  generation: number,
  viewport: Readonly<{ width: number; height: number }>,
  padding: NativeSavedPlaceWalkingRouteCameraPadding,
  listFocusIntentId: number | null,
): string {
  return JSON.stringify([
    rendererRevision,
    generation,
    viewport.width,
    viewport.height,
    padding.top,
    padding.right,
    padding.bottom,
    padding.left,
    listFocusIntentId,
  ]);
}

export function createNativeSavedPlaceWalkingRouteCameraPadding(
  layout: NativeSavedPlaceWalkingRouteOverlayLayout,
  insets: NativeSavedPlaceWalkingRouteSafeAreaInsets,
): NativeSavedPlaceWalkingRouteCameraPadding {
  return Object.freeze({
    top: insets.top + ROUTE_OVERLAY_GAP + layout.panelHeight + ROUTE_OVERLAY_GAP,
    right: insets.right + ROUTE_HORIZONTAL_PADDING,
    bottom: layout.sheetHeight + ROUTE_OVERLAY_GAP,
    left: insets.left + ROUTE_HORIZONTAL_PADDING,
  });
}
