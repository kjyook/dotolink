import { isRoofCovered } from './coverage';
import { geometryBounds } from './geometry';
import { EMPTY_FOREST, isForestRoof, type ForestCollection } from './forest-pack';
import type { DetailGeometry, Position } from './model';

export interface RegionalCoverage {
  readonly buildings: readonly GeoJSON.Feature[];
  readonly green: readonly GeoJSON.Feature[];
  readonly water: readonly GeoJSON.Feature[];
}
export function coverageWithinBudget(provider: RegionalCoverage): boolean {
  const all = [...provider.buildings, ...provider.green, ...provider.water];
  if (all.length > 3000) return false;
  let coordinates = 0;
  const count = (value: unknown): boolean => {
    if (!Array.isArray(value)) return false;
    if (typeof value[0] === 'number') {
      coordinates++;
      return value.length === 2 && value.every(Number.isFinite) && coordinates <= 50000;
    }
    return value.every(count);
  };
  return all.every(
    (f) => f?.geometry && 'coordinates' in f.geometry && count(f.geometry.coordinates),
  );
}
/** Accept only full containment; no merging or clipping provider geometry. */
export function coverForest(pack: ForestCollection, provider: RegionalCoverage): ForestCollection {
  if (!coverageWithinBudget(provider)) return EMPTY_FOREST;
  const prepare = (features: readonly GeoJSON.Feature[]) =>
    features.flatMap((f) => {
      const g = f.geometry;
      const parts =
        g.type === 'Polygon' ? [g.coordinates] : g.type === 'MultiPolygon' ? g.coordinates : [];
      return parts.flatMap((part) => {
        const rings = part as unknown as readonly (readonly Position[])[];
        if (!rings.length || rings.some((r) => r.length < 4)) return [];
        return [{ rings, bounds: geometryBounds({ type: 'Polygon', coordinates: rings }) }];
      });
    });
  const green = prepare(provider.green),
    water = prepare(provider.water),
    buildings = prepare(provider.buildings);
  const features = pack.features.filter((f) => {
    let geometry: DetailGeometry = f.geometry;
    if (f.properties.kind === 'plant' && geometry.type === 'Point') {
      const [x, y] = geometry.coordinates;
      // Bounding square is conservative even between the sampled directions.
      const dx = f.properties.radius! / 88262.8422773353,
        dy = f.properties.radius! / 111320;
      geometry = {
        type: 'Polygon',
        coordinates: [
          [
            [x - dx, y - dy],
            [x + dx, y - dy],
            [x + dx, y + dy],
            [x - dx, y + dy],
            [x - dx, y - dy],
          ],
        ],
      };
    }
    const b = geometryBounds(geometry);
    return (f.properties.kind === 'water' ? water : isForestRoof(f) ? buildings : green).some(
      ({ rings, bounds: r }) =>
        r[0] <= b[0] &&
        r[1] <= b[1] &&
        r[2] >= b[2] &&
        r[3] >= b[3] &&
        isRoofCovered({ geometry }, rings),
    );
  });
  // Omit the whole building group if any face or line misses provider coverage.
  const accepted = new Set(features.map((f) => f.id));
  const rejectedRoofs = new Set(
    pack.features
      .filter((f) => isForestRoof(f) && !accepted.has(f.id))
      .map((f) => f.properties.osmId),
  );
  const complete = features.filter(
    (f) => !isForestRoof(f) || !rejectedRoofs.has(f.properties.osmId),
  );
  return complete.length === pack.features.length
    ? pack
    : { type: 'FeatureCollection', features: complete };
}
