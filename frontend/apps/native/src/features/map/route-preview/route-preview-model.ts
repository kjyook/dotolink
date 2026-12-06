import type { NeutralCoordinate } from '@pinpop/shared';

/** One visit-order stop; a null coordinate keeps its order number but draws no pin. */
export type RoutePreviewStop = Readonly<{ id: string; coordinate: NeutralCoordinate | null }>;
export type RoutePreviewPin = Readonly<{ id: string; order: number; lngLat: [number, number] }>;
export type RoutePreviewBounds = [west: number, south: number, east: number, north: number];

const SINGLE_STOP_SPAN = 0.004;

/** Numbered pins keep each stop's visit order even when stops without a location are skipped. */
export function routePreviewPins(stops: readonly RoutePreviewStop[]): readonly RoutePreviewPin[] {
  return stops.flatMap((stop, index) => stop.coordinate === null ? []
    : [{ id: stop.id, order: index + 1, lngLat: [stop.coordinate.lng, stop.coordinate.lat] as [number, number] }]);
}

/** Bounds around every pin, widened for a lone pin so the camera never zooms to its limit. */
export function routePreviewBounds(pins: readonly RoutePreviewPin[]): RoutePreviewBounds | null {
  if (pins.length === 0) return null;
  const lngs = pins.map(pin => pin.lngLat[0]), lats = pins.map(pin => pin.lngLat[1]);
  const pad = pins.length === 1 ? SINGLE_STOP_SPAN : 0;
  return [Math.min(...lngs) - pad, Math.min(...lats) - pad, Math.max(...lngs) + pad, Math.max(...lats) + pad];
}
