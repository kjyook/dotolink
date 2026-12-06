import type { DetailCollection, DetailGeometry, Position } from './model';
import { geometryBounds, pointInPolygon, positions } from './geometry';

type Polygon = readonly (readonly Position[])[];
const cross = (a: Position, b: Position, c: Position) =>
  (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
function crosses(a: Position, b: Position, c: Position, d: Position) {
  const onSegment = (p: Position, x: Position, y: Position) =>
    Math.abs(cross(x, y, p)) <= 1e-14 &&
    p[0] >= Math.min(x[0], y[0]) - 1e-12 &&
    p[0] <= Math.max(x[0], y[0]) + 1e-12 &&
    p[1] >= Math.min(x[1], y[1]) - 1e-12 &&
    p[1] <= Math.max(x[1], y[1]) + 1e-12;
  return (
    onSegment(c, a, b) ||
    onSegment(d, a, b) ||
    onSegment(a, c, d) ||
    onSegment(b, c, d) ||
    (cross(a, b, c) * cross(a, b, d) < 0 && cross(c, d, a) * cross(c, d, b) < 0)
  );
}
/** Conservative containment: omit unmatched details; never alter provider fills.
 * A courtyard, concavity or tile-clipped outline may omit a roof. Coordinates
 * and IDs of accepted details are kept exactly as generated.
 */
export function isRoofCovered(
  feature: { readonly geometry: DetailGeometry },
  polygon: Polygon,
): boolean {
  if (feature.geometry.type === 'Point' || !polygon[0]?.length) return false;
  const points = positions(feature.geometry);
  if (points.some((p) => !pointInPolygon(p, polygon))) return false;
  const lines =
    feature.geometry.type === 'Polygon' || feature.geometry.type === 'MultiLineString'
      ? feature.geometry.coordinates
      : [feature.geometry.coordinates];
  for (const line of lines)
    for (let i = 1; i < line.length; i++) {
      const a = line[i - 1]!,
        b = line[i]!;
      if (!pointInPolygon([(a[0] + b[0]) / 2, (a[1] + b[1]) / 2], polygon)) return false;
      for (const ring of polygon)
        for (let j = 1; j < ring.length; j++)
          if (crosses(a, b, ring[j - 1]!, ring[j]!)) return false;
    }
  if (
    feature.geometry.type === 'Polygon' &&
    polygon
      .slice(1)
      .some((h) =>
        h.some((p) =>
          pointInPolygon(
            p,
            feature.geometry.type === 'Polygon' ? feature.geometry.coordinates : [],
          ),
        ),
      )
  )
    return false;
  return true;
}

/** Bounded current viewport query only, never a durable provider copy. */
export function retainCoveredDetails(
  details: DetailCollection,
  provider: readonly GeoJSON.Feature[],
): DetailCollection {
  const polygons: { rings: Polygon; bounds: readonly number[] }[] = [];
  let coordinates = 0;
  if (provider.length <= 3000)
    for (const feature of provider) {
      const geometry = feature.geometry;
      const parts =
        geometry.type === 'Polygon'
          ? [geometry.coordinates]
          : geometry.type === 'MultiPolygon'
            ? geometry.coordinates
            : [];
      for (const part of parts) {
        const rings = part as unknown as Polygon;
        coordinates += rings.reduce((sum, ring) => sum + ring.length, 0);
        if (coordinates > 50000) break;
        if (
          rings.length &&
          rings.every(
            (r) => r.length >= 4 && r.every((p) => p.length === 2 && p.every(Number.isFinite)),
          )
        )
          polygons.push({ rings, bounds: geometryBounds({ type: 'Polygon', coordinates: rings }) });
      }
      if (coordinates > 50000) break;
    }
  const valid = coordinates <= 50000 ? polygons : [];
  const features = details.features.filter((feature) => {
    if (feature.properties.kind === 'tree') return true;
    const b = geometryBounds(feature.geometry);
    return valid.some(
      ({ rings, bounds: r }) =>
        r[0]! <= b[0] &&
        r[1]! <= b[1] &&
        r[2]! >= b[2] &&
        r[3]! >= b[3] &&
        isRoofCovered(feature, rings),
    );
  });
  return features.length === details.features.length
    ? details
    : { type: 'FeatureCollection', features };
}
