import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import pack from '../../../../assets/regional-vector/seoul-forest-details-v2.json';
import manifest from '../../../../assets/regional-vector/seoul-forest-manifest-v2.json';
import images from '../../../../assets/regional-vector/forest-image-manifest-v2.json';
import baseImages from '../../../../assets/regional-vector/image-manifest.json';
import { loadRegionalDetailPack, createDetailSelector } from './detail-pack';
import {
  FOREST_BOUNDS,
  isForestRoof,
  budgetForestWithV1,
  createForestSelector,
  validateForestPack,
  focusV1Details,
  type ForestCollection,
} from './forest-pack';
import { validateForestImages } from './forest-assets';
import { coverForest, coverageWithinBudget } from './forest-coverage';
import { forestLayers } from './forest-recipe';
import { geometryBounds } from './geometry';
import { REGIONAL_BUDGET, type Bounds } from './model';

const assets = new URL('../../../../assets/regional-vector/', import.meta.url);
const collection = pack as unknown as ForestCollection;
const polygon = (bounds: Bounds): GeoJSON.Feature => ({
  type: 'Feature',
  properties: {},
  geometry: {
    type: 'Polygon',
    coordinates: [
      [
        [bounds[0], bounds[1]],
        [bounds[2], bounds[1]],
        [bounds[2], bounds[3]],
        [bounds[0], bounds[3]],
        [bounds[0], bounds[1]],
      ],
    ],
  },
});
describe('Seoul Forest quality pack', () => {
  it('checks actual union bytes, provenance, bitmap digest and malformed manifests', () => {
    expect(validateForestPack(pack)).toBe(true);
    expect(validateForestImages(images)).toBe(true);
    expect(
      validateForestImages({ ...images, entries: [...images.entries, images.entries[0]] }),
    ).toBe(false);
    expect(validateForestPack({ ...pack, features: [...pack.features, pack.features[0]] })).toBe(
      false,
    );
    const raw = readFileSync(new URL('seoul-forest-details-v2.json', assets));
    expect(raw.byteLength).toBe(manifest.encodedBytes);
    expect(createHash('sha256').update(raw).digest('hex')).toBe(manifest.runtimeSha256);
    expect(
      raw.byteLength + readFileSync(new URL('seongsu-details.json', assets)).byteLength,
    ).toBeLessThanOrEqual(REGIONAL_BUDGET.geojsonBytes);
    for (const e of [...baseImages.entries, ...images.entries]) {
      const image = readFileSync(new URL(e.file, assets));
      expect(image.byteLength).toBe(e.encodedBytes);
      expect(createHash('sha256').update(image).digest('hex')).toBe(e.sha256);
      const view = new DataView(image.buffer, image.byteOffset, image.byteLength);
      expect(view.getUint32(16)).toBe(e.width);
      expect(view.getUint32(20)).toBe(e.height);
    }
    expect(new Set([...baseImages.entries, ...images.entries].map((e) => e.id)).size).toBe(8);
  });
  it('indexes viewport once, retains deterministic low/high subsets and obeys union caps', () => {
    const selector = createForestSelector(collection);
    expect(selector.select(FOREST_BOUNDS, 13.9).data.features).toHaveLength(0);
    const terrain = selector.select(FOREST_BOUNDS, 14.1);
    expect(terrain.data.features.every((f) => f.properties.kind !== 'plant')).toBe(true);
    const low = selector.select(FOREST_BOUNDS, 16.1),
      high = selector.select(FOREST_BOUNDS, 18.1);
    expect(low).toBe(high); // Native expressions reveal the same stable objects.
    expect(
      high.data.features.filter((f) => f.properties.kind === 'plant').length,
    ).toBeLessThanOrEqual(600);
    expect(
      high.data.features.filter((f) => f.properties.kind !== 'plant' && !isForestRoof(f)).length,
    ).toBeLessThanOrEqual(256);
    expect(selector.select(FOREST_BOUNDS, 19.9)).toBe(high);
    expect(selector.select([129, 35, 129.1, 35.1], 18).data.features).toHaveLength(0);
    expect(selector.select(FOREST_BOUNDS, 18).data).toEqual(high.data);
    const v1 = createDetailSelector(loadRegionalDetailPack()!).select(
      [127.0298, 37.53745, 127.0642, 37.5526],
      18,
    ).data;
    const combined = focusV1Details(v1, high.data);
    expect(
      combined.features.filter((f) => f.properties.kind === 'tree').length +
        high.data.features.filter((f) => f.properties.kind === 'plant').length,
    ).toBeLessThanOrEqual(600);
    expect(
      combined.features.filter((f) => f.properties.kind !== 'tree').length,
    ).toBeLessThanOrEqual(1200);
    expect(focusV1Details(v1, { type: 'FeatureCollection', features: [] })).toBe(v1);
    const outside = v1.features.filter(
      (f) => geometryBounds(f.geometry)[0] > FOREST_BOUNDS[2] && f.properties.kind !== 'tree',
    );
    for (const f of outside) expect(combined.features.find((n) => n.id === f.id)).toBe(f);
  });
  it('omits wrong provider category, holes, mismatch and combined coverage budget overflow', () => {
    const tree = collection.features.find((f) => f.properties.kind === 'plant')!;
    const one = { type: 'FeatureCollection' as const, features: [tree] };
    const provider = { buildings: [], green: [polygon([127.02, 37.53, 127.06, 37.56])], water: [] };
    expect(coverForest(one, provider)).toBe(one);
    expect(
      coverForest(one, { ...provider, green: [], water: provider.green }).features,
    ).toHaveLength(0);
    const g = tree.geometry;
    if (g.type !== 'Point') throw Error('fixture');
    const [x, y] = g.coordinates;
    const withHole = polygon([127.02, 37.53, 127.06, 37.56]);
    if (withHole.geometry.type !== 'Polygon') throw Error('fixture');
    withHole.geometry.coordinates.push([
      [x - 0.0001, y - 0.0001],
      [x + 0.0001, y - 0.0001],
      [x + 0.0001, y + 0.0001],
      [x - 0.0001, y + 0.0001],
      [x - 0.0001, y - 0.0001],
    ]);
    expect(coverForest(one, { ...provider, green: [withHole] }).features).toHaveLength(0);
    const excessive = {
      ...provider,
      buildings: Array.from({ length: 3000 }, () => provider.green[0]!),
    };
    expect(coverageWithinBudget(excessive)).toBe(false);
    expect(coverForest(one, excessive).features).toHaveLength(0);
    const long = polygon([127.02, 37.53, 127.06, 37.56]);
    if (long.geometry.type === 'Polygon')
      long.geometry.coordinates[0] = Array.from({ length: 50001 }, () => [127.03, 37.54]);
    expect(coverageWithinBudget({ ...provider, water: [long] })).toBe(false);
  });
  it('uses small clipped patterns and eight extra layers with fixed lighting, below labels and routes', () => {
    const layers = forestLayers();
    expect(layers).toHaveLength(8);
    expect(REGIONAL_BUDGET.layers + layers.length).toBeLessThanOrEqual(24);
    expect(new Set(layers.map((x) => x.layer.source)).size).toBe(1);
    expect(layers.every((x) => ['fill', 'line', 'symbol'].includes(x.layer.type))).toBe(true);
    for (const { layer, beforeId } of layers.filter((x) => x.layer.type === 'symbol')) {
      expect(layer.layout?.['icon-rotate']).toBe(0);
      expect(beforeId).toBe('pinpop-theme-railway-shadow');
      expect(layer.layout?.['icon-image']).toContain('dotolink-regional-tree-v1');
    }
  });
  it('selects and rejects illustrated roofs as whole building groups', () => {
    const first = collection.features.find(isForestRoof)!;
    const group = collection.features.filter(
      (f) => isForestRoof(f) && f.properties.osmId === first.properties.osmId,
    );
    const selected = createForestSelector(collection).select(
      geometryBounds(first.geometry),
      18,
    ).data;
    expect(
      selected.features
        .filter((f) => f.properties.osmId === first.properties.osmId)
        .map((f) => f.id)
        .sort(),
    ).toEqual(group.map((f) => f.id).sort());
    const roofOnly = { type: 'FeatureCollection' as const, features: group };
    const provider = { buildings: [polygon([127.02, 37.53, 127.06, 37.56])], green: [], water: [] };
    expect(coverForest(roofOnly, provider)).toBe(roofOnly);
    const mismatched = {
      ...first,
      geometry: {
        type: 'Polygon' as const,
        coordinates: [
          [
            [128, 38],
            [128.001, 38],
            [128.001, 38.001],
            [128, 38.001],
            [128, 38],
          ],
        ] as readonly (readonly [number, number][])[],
      },
    };
    expect(
      coverForest(
        { type: 'FeatureCollection', features: [mismatched, ...group.slice(1)] },
        provider,
      ).features,
    ).toHaveLength(0);
    const v1Roof = loadRegionalDetailPack()!.features.find((f) => f.properties.kind === 'roof')!;
    const crowded = {
      type: 'FeatureCollection' as const,
      features: Array.from({ length: 1200 - group.length + 1 }, () => v1Roof),
    };
    expect(budgetForestWithV1(crowded, roofOnly).features).toHaveLength(0);
  });
});
