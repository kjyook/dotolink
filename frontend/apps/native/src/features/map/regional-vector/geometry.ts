import type { Bounds, DetailGeometry, Position } from './model';

export function positions(geometry: DetailGeometry): readonly Position[] {
  switch (geometry.type) {
    case 'Point':
      return [geometry.coordinates];
    case 'LineString':
      return geometry.coordinates;
    case 'Polygon':
    case 'MultiLineString':
      return geometry.coordinates.flat();
  }
}
export function geometryBounds(geometry: DetailGeometry): Bounds {
  const points = positions(geometry);
  return [
    Math.min(...points.map((p) => p[0])),
    Math.min(...points.map((p) => p[1])),
    Math.max(...points.map((p) => p[0])),
    Math.max(...points.map((p) => p[1])),
  ];
}
export function intersects(a: Bounds, b: Bounds): boolean {
  return a[0] <= b[2] && a[2] >= b[0] && a[1] <= b[3] && a[3] >= b[1];
}
export function validBounds(b: Bounds): boolean {
  return (
    b.length === 4 &&
    b.every(Number.isFinite) &&
    b[0] <= b[2] &&
    b[1] <= b[3] &&
    b[0] >= -180 &&
    b[2] <= 180 &&
    b[1] >= -85 &&
    b[3] <= 85
  );
}
export function pointInRing(p: Position, ring: readonly Position[]): boolean {
  let inside = false;
  for (let i = 0, j = ring.length - 1; i < ring.length; j = i++) {
    const a = ring[i]!,
      b = ring[j]!;
    if (
      a[1] > p[1] !== b[1] > p[1] &&
      p[0] < ((b[0] - a[0]) * (p[1] - a[1])) / (b[1] - a[1]) + a[0]
    )
      inside = !inside;
  }
  return inside;
}
export function pointInPolygon(p: Position, rings: readonly (readonly Position[])[]): boolean {
  return (
    rings.length > 0 && pointInRing(p, rings[0]!) && !rings.slice(1).some((r) => pointInRing(p, r))
  );
}
