import manifest from '../../../../assets/regional-vector/seoul-forest-manifest-v2.json';
import v1Manifest from '../../../../assets/regional-vector/detail-manifest.json';
import { geometryBounds, intersects, positions, validBounds } from './geometry';
import {
  REGIONAL_BUDGET,
  type Bounds,
  type DetailCollection,
  type DetailGeometry,
  type Position,
} from './model';

export const FOREST_BOUNDS = manifest.bounds as unknown as Bounds;
export const FOREST_SOURCE = 'dotolink-seoul-forest-details-v2';
export const FOREST_IMAGES = {
  grass: 'dotolink-forest-grass-v2',
  light: 'dotolink-forest-canopy-light-v2',
  dark: 'dotolink-forest-canopy-dark-v2',
  shrub: 'dotolink-forest-shrub-v2',
} as const;
export interface ForestFeature {
  readonly type: 'Feature';
  readonly id: string;
  readonly geometry: DetailGeometry;
  readonly properties: {
    readonly osmId: string;
    readonly kind: 'plant' | 'green' | 'lawn' | 'water' | 'roofplane' | 'roofedge' | 'roofgrain';
    readonly colour?: string;
    readonly variant?: number;
    readonly radius?: number;
    readonly sparse?: boolean;
    readonly tone?: number;
  };
}
export interface ForestCollection {
  readonly type: 'FeatureCollection';
  readonly features: readonly ForestFeature[];
}
export const EMPTY_FOREST: ForestCollection = { type: 'FeatureCollection', features: [] };
export const isForestRoof = (f: ForestFeature) => f.properties.kind.startsWith('roof');
export const inForest = (bounds: Bounds) =>
  bounds[0] >= FOREST_BOUNDS[0] &&
  bounds[1] >= FOREST_BOUNDS[1] &&
  bounds[2] <= FOREST_BOUNDS[2] &&
  bounds[3] <= FOREST_BOUNDS[3];

export function validateForestPack(value: unknown): value is ForestCollection {
  if (!value || typeof value !== 'object') return false;
  const pack = value as ForestCollection;
  if (
    pack.type !== 'FeatureCollection' ||
    !Array.isArray(pack.features) ||
    pack.features.length + v1Manifest.featureCount > REGIONAL_BUDGET.features
  )
    return false;
  try {
    const ids = new Set<string>();
    let coordinates = v1Manifest.coordinateCount;
    for (const f of pack.features) {
      const p = f.properties;
      if (
        f.type !== 'Feature' ||
        typeof f.id !== 'string' ||
        ids.has(f.id) ||
        !p ||
        !/^(way|relation)\/\d+$/.test(p.osmId) ||
        !f.id.startsWith(p.osmId + '/')
      )
        return false;
      ids.add(f.id);
      if (p.kind === 'plant') {
        if (
          f.geometry.type !== 'Point' ||
          !Number.isInteger(p.variant) ||
          p.variant! < 0 ||
          p.variant! > 3 ||
          !Number.isFinite(p.radius) ||
          p.radius! < 3 ||
          p.radius! > 9 ||
          typeof p.sparse !== 'boolean'
        )
          return false;
      } else if (
        p.kind === 'green' ||
        p.kind === 'lawn' ||
        p.kind === 'water' ||
        p.kind === 'roofplane'
      ) {
        if (
          f.geometry.type !== 'Polygon' ||
          !f.geometry.coordinates.length ||
          f.geometry.coordinates.some(
            (r: readonly Position[]) =>
              r.length < 4 || r[0]![0] !== r.at(-1)![0] || r[0]![1] !== r.at(-1)![1],
          )
        )
          return false;
        if (p.kind === 'green' && ![0, 1, 2].includes(p.tone!)) return false;
        if (p.kind === 'roofplane' && !/^#[0-9A-F]{6}$/.test(p.colour ?? '')) return false;
      } else if (p.kind === 'roofedge' || p.kind === 'roofgrain') {
        if (
          f.geometry.type !== 'MultiLineString' ||
          !f.geometry.coordinates.length ||
          f.geometry.coordinates.some((line: readonly Position[]) => line.length < 2)
        )
          return false;
      } else return false;
      const points = positions(f.geometry);
      if (
        points.some((p) => p.length !== 2 || !p.every(Number.isFinite)) ||
        !inForest(geometryBounds(f.geometry))
      )
        return false;
      coordinates += points.length;
    }
    return (
      coordinates <= REGIONAL_BUDGET.coordinates &&
      JSON.stringify(pack).length + v1Manifest.encodedBytes <= REGIONAL_BUDGET.geojsonBytes
    );
  } catch {
    return false;
  }
}
export function loadForestPack(): ForestCollection | null {
  try {
    const pack: unknown = require('../../../../assets/regional-vector/seoul-forest-details-v2.json');
    return validateForestPack(pack) ? pack : null;
  } catch {
    return null;
  }
}

/** Index once; only an idle selection touches features. No clipping in JS. */
export function createForestSelector(pack: ForestCollection) {
  const grid = new Map<string, ForestFeature[]>();
  const bounds = new Map<string, Bounds>();
  const roofs = new Map<string, ForestFeature[]>();
  const cell = (x: number, y: number) => [Math.floor(x * 500), Math.floor(y * 500)] as const;
  if (validateForestPack(pack))
    for (const f of pack.features) {
      const b = geometryBounds(f.geometry);
      bounds.set(f.id, b);
      if (isForestRoof(f)) {
        const group = roofs.get(f.properties.osmId) ?? [];
        group.push(f);
        roofs.set(f.properties.osmId, group);
      }
      const [x0, y0] = cell(b[0], b[1]),
        [x1, y1] = cell(b[2], b[3]);
      for (let x = x0; x <= x1; x++)
        for (let y = y0; y <= y1; y++) {
          const key = `${x}:${y}`;
          const bucket = grid.get(key) ?? [];
          bucket.push(f);
          grid.set(key, bucket);
        }
    }
  let previous = { key: '', data: EMPTY_FOREST };
  return {
    select(view: Bounds, zoom: number) {
      if (
        !validBounds(view) ||
        !Number.isFinite(zoom) ||
        zoom < 14 ||
        !intersects(view, FOREST_BOUNDS)
      )
        return (previous = { key: '', data: EMPTY_FOREST });
      const [x0, y0] = cell(
        Math.max(view[0], FOREST_BOUNDS[0]),
        Math.max(view[1], FOREST_BOUNDS[1]),
      );
      const [x1, y1] = cell(
        Math.min(view[2], FOREST_BOUNDS[2]),
        Math.min(view[3], FOREST_BOUNDS[3]),
      );
      const found = new Map<string, ForestFeature>();
      for (let x = x0; x <= x1; x++)
        for (let y = y0; y <= y1; y++)
          for (const f of grid.get(`${x}:${y}`) ?? [])
            if (intersects(view, bounds.get(f.id)!)) found.set(f.id, f);
      const all = [...found.values()].sort((a, b) => a.id.localeCompare(b.id));
      // Include high LOD subset early; native opacity controls its entrance.
      // Sparse first ensures the low-density set survives the high-density cap.
      const plants =
        zoom >= 16
          ? all
              .filter((f) => f.properties.kind === 'plant')
              .sort(
                (a, b) =>
                  Number(b.properties.sparse) - Number(a.properties.sparse) ||
                  a.id.localeCompare(b.id),
              )
              .slice(0, REGIONAL_BUDGET.activePlants)
          : [];
      const landscape = all
        .filter((f) => f.properties.kind !== 'plant' && !isForestRoof(f))
        .slice(0, 256);
      const roofFeatures: ForestFeature[] = [];
      if (zoom >= 16)
        for (const id of [
          ...new Set(all.filter(isForestRoof).map((f) => f.properties.osmId)),
        ].sort()) {
          const group = roofs.get(id)!;
          if (roofFeatures.length + group.length <= REGIONAL_BUDGET.activeRoofs)
            roofFeatures.push(...group);
        }
      const features = [...landscape, ...plants, ...roofFeatures];
      const key = features.map((f) => f.id).join('|');
      if (key === previous.key) return previous;
      return (previous = { key, data: { type: 'FeatureCollection', features } });
    },
    clear() {
      previous = { key: '', data: EMPTY_FOREST };
    },
  };
}

/** Decorative roofs replace only the inner treatment, never the provider
 * footprint. The generated style makes no claim about actual roof material.
 */
export function focusV1Details(v1: DetailCollection, forest: ForestCollection): DetailCollection {
  if (!forest.features.length) return v1;
  const plants = forest.features.filter((f) => f.properties.kind === 'plant').length;
  const illustrated = new Set(forest.features.filter(isForestRoof).map((f) => f.properties.osmId));
  let keptPlants = 0;
  const features = v1.features.flatMap((f) => {
    const focus = inForest(geometryBounds(f.geometry));
    if (f.properties.kind === 'tree') {
      if (focus || keptPlants >= REGIONAL_BUDGET.activePlants - plants) return [];
      keptPlants++;
      return [f];
    }
    if (!focus) return [f];
    if (f.properties.kind === 'ridge') return [];
    const colours = ['#D6C7A7', '#E2D4B5', '#BBA98A', '#B87D5F', '#D1B997', '#BD8F70'];
    return [
      {
        ...f,
        properties: {
          ...f.properties,
          quality: true,
          illustrated: illustrated.has(f.properties.osmId),
          colour: colours[f.properties.priority % colours.length]!,
        },
      },
    ];
  });
  return { type: 'FeatureCollection', features };
}

/** Reserve existing outside-focus plants first at a mixed viewport boundary. */
export function budgetForestWithV1(
  v1: DetailCollection,
  forest: ForestCollection,
): ForestCollection {
  const outside = v1.features.filter(
    (f) => f.properties.kind === 'tree' && !inForest(geometryBounds(f.geometry)),
  ).length;
  let plants = 0;
  const v1Roofs = v1.features.filter(
    (f) =>
      f.properties.kind !== 'tree' &&
      (!inForest(geometryBounds(f.geometry)) || f.properties.kind !== 'ridge'),
  ).length;
  const roofGroups = new Map<string, ForestFeature[]>();
  for (const f of forest.features.filter(isForestRoof)) {
    const group = roofGroups.get(f.properties.osmId) ?? [];
    group.push(f);
    roofGroups.set(f.properties.osmId, group);
  }
  let remaining = REGIONAL_BUDGET.activeRoofs - v1Roofs;
  const allowed = new Set<string>();
  for (const [id, group] of roofGroups)
    if (group.length <= remaining) {
      allowed.add(id);
      remaining -= group.length;
    }
  const features = forest.features.filter((f) =>
    f.properties.kind === 'plant'
      ? ++plants <= REGIONAL_BUDGET.activePlants - outside
      : !isForestRoof(f) || allowed.has(f.properties.osmId),
  );
  return features.length === forest.features.length
    ? forest
    : { type: 'FeatureCollection', features };
}
