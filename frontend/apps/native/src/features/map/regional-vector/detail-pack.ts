import manifest from '../../../../assets/regional-vector/detail-manifest.json';
import { geometryBounds, intersects, positions, validBounds } from './geometry';
import {
  EMPTY_DETAILS,
  REGIONAL_BUDGET,
  REGIONAL_REVISION,
  type Bounds,
  type DetailCollection,
  type DetailFeature,
  type Position,
} from './model';

export { manifest as REGIONAL_DETAIL_MANIFEST };
export function validateDetailPack(value: unknown): value is DetailCollection {
  if (!value || typeof value !== 'object') return false;
  const pack = value as DetailCollection;
  if (
    pack.type !== 'FeatureCollection' ||
    !Array.isArray(pack.features) ||
    pack.features.length > REGIONAL_BUDGET.features
  )
    return false;
  let count = 0;
  const ids = new Set<string>();
  try {
    for (const f of pack.features) {
      const p = f.properties;
      if (
        f.type !== 'Feature' ||
        !p ||
        f.id !== p.id ||
        typeof f.id !== 'string' ||
        ids.has(f.id) ||
        !/^(way|relation)\/\d+$/.test(p.osmId) ||
        !/^-?\d+:-?\d+$/.test(p.cell) ||
        !Number.isInteger(p.priority) ||
        p.priority < 0
      )
        return false;
      ids.add(f.id);
      if (p.kind === 'tree') {
        if (
          f.geometry.type !== 'Point' ||
          typeof p.sparse !== 'boolean' ||
          p.canopyRadiusMeters !== 4.8 ||
          typeof p.rotation !== 'number' ||
          !Number.isFinite(p.rotation) ||
          p.rotation < 0 ||
          p.rotation >= 360
        )
          return false;
      } else if (p.kind === 'roof') {
        if (
          f.geometry.type !== 'Polygon' ||
          !['#BC795B', '#D8C8AA'].includes(p.colour ?? '') ||
          f.geometry.coordinates.length === 0 ||
          f.geometry.coordinates.some(
            (r: readonly Position[]) =>
              r.length < 4 || r[0]![0] !== r.at(-1)![0] || r[0]![1] !== r.at(-1)![1],
          )
        )
          return false;
      } else if (
        p.kind !== 'ridge' ||
        f.geometry.type !== 'LineString' ||
        f.geometry.coordinates.length < 2
      )
        return false;
      const points = positions(f.geometry);
      if (
        points.some(
          (c) =>
            c.length !== 2 ||
            !c.every(Number.isFinite) ||
            c[0] < manifest.bounds[0]! ||
            c[0] > manifest.bounds[2]! ||
            c[1] < manifest.bounds[1]! ||
            c[1] > manifest.bounds[3]!,
        )
      )
        return false;
      count += points.length;
    }
    // All generated keys/values are ASCII. This is also a conservative UTF-8 bound
    // for malformed input containing non-ASCII text, without a browser TextEncoder.
    const text = JSON.stringify(value);
    const byteBound = text.length + [...text].filter((c) => c.charCodeAt(0) > 127).length * 3;
    return count <= REGIONAL_BUDGET.coordinates && byteBound <= REGIONAL_BUDGET.geojsonBytes;
  } catch {
    return false;
  }
}

export interface DetailSelection {
  readonly key: string;
  readonly data: DetailCollection;
  readonly plants: number;
  readonly roofs: number;
}
const EMPTY_SELECTION: DetailSelection = Object.freeze({
  key: 'empty',
  data: EMPTY_DETAILS,
  plants: 0,
  roofs: 0,
});

/** Fixed world-grid index constructed once, never per camera event. */
export function createDetailSelector(pack: DetailCollection) {
  const grid = new Map<string, DetailFeature[]>();
  const boxes = new Map<string, Bounds>();
  const metricCell = (lng: number, lat: number): readonly [number, number] => [
    Math.floor(((lng - manifest.origin[0]!) * manifest.metersPerDegree[0]!) / manifest.cellMeters),
    Math.floor(((lat - manifest.origin[1]!) * manifest.metersPerDegree[1]!) / manifest.cellMeters),
  ];
  if (validateDetailPack(pack))
    for (const f of pack.features) {
      const b = geometryBounds(f.geometry);
      boxes.set(f.id, b);
      const [x0, y0] = metricCell(b[0], b[1]),
        [x1, y1] = metricCell(b[2], b[3]);
      for (let x = x0; x <= x1; x++)
        for (let y = y0; y <= y1; y++) {
          const key = `${x}:${y}`;
          const group = grid.get(key) ?? [];
          group.push(f);
          grid.set(key, group);
        }
    }
  let previous = EMPTY_SELECTION;
  return {
    /** Call only on idle. Same ID set returns the very same object/GeoJSON. */
    select(bounds: Bounds, zoom: number): DetailSelection {
      if (
        !Number.isFinite(zoom) ||
        zoom < 16.5 ||
        !validBounds(bounds) ||
        !intersects(bounds, manifest.bounds as unknown as Bounds) ||
        grid.size === 0
      )
        return (previous = EMPTY_SELECTION);
      // Clamp before enumeration: a world viewport must not enumerate a world grid.
      const [x0, y0] = metricCell(
        Math.max(bounds[0], manifest.bounds[0]!),
        Math.max(bounds[1], manifest.bounds[1]!),
      );
      const [x1, y1] = metricCell(
        Math.min(bounds[2], manifest.bounds[2]!),
        Math.min(bounds[3], manifest.bounds[3]!),
      );
      const candidates = new Map<string, DetailFeature>();
      for (let x = x0; x <= x1; x++)
        for (let y = y0; y <= y1; y++)
          for (const f of grid.get(`${x}:${y}`) ?? []) {
            if (intersects(bounds, boxes.get(f.id)!)) candidates.set(f.id, f);
          }
      const order = (a: DetailFeature, b: DetailFeature) =>
        a.properties.priority - b.properties.priority || a.id.localeCompare(b.id);
      const plants = [...candidates.values()]
        .filter((f) => f.properties.kind === 'tree')
        .sort((a, b) => Number(b.properties.sparse) - Number(a.properties.sparse) || order(a, b))
        .slice(0, REGIONAL_BUDGET.activePlants);
      const roofs = [...candidates.values()]
        .filter((f) => f.properties.kind !== 'tree')
        .sort(
          (a, b) =>
            Number(a.properties.kind === 'ridge') - Number(b.properties.kind === 'ridge') ||
            order(a, b),
        )
        .slice(0, REGIONAL_BUDGET.activeRoofs);
      const features = [...roofs, ...plants].sort((a, b) => a.id.localeCompare(b.id));
      const key = features.length
        ? `${REGIONAL_REVISION}:${features.map((f) => f.id).join('|')}`
        : 'empty';
      if (key === previous.key) return previous;
      previous = {
        key,
        data: { type: 'FeatureCollection', features },
        plants: plants.length,
        roofs: roofs.length,
      };
      return previous;
    },
    clear() {
      previous = EMPTY_SELECTION;
      return previous;
    },
  };
}

/** Literal require lets Metro bundle the pack without parsing it on baseline entry. */
export function loadRegionalDetailPack(): DetailCollection | null {
  const data: unknown = require('../../../../assets/regional-vector/seongsu-details.json');
  return validateDetailPack(data) ? data : null;
}
