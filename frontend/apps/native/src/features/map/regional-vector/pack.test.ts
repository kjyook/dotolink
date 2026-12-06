import { describe, expect, it } from 'vitest';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import {
  createDetailSelector,
  validateDetailPack,
  REGIONAL_DETAIL_MANIFEST as manifest,
} from './detail-pack';
import { positions } from './geometry';
import { REGIONAL_BUDGET, type DetailCollection, type Bounds } from './model';

const assetRoot = new URL('../../../../assets/regional-vector/', import.meta.url);
const raw = readFileSync(new URL('seongsu-details.json', assetRoot));
const data: DetailCollection = JSON.parse(raw.toString());
const digest = (bytes: Uint8Array) => createHash('sha256').update(bytes).digest('hex');
const bounds = manifest.bounds as unknown as Bounds;
describe('regional vector pack', () => {
  it('binds the offline database, generator and runtime bytes to exact provenance', () => {
    expect(digest(raw)).toBe(manifest.runtimeSha256);
    expect(digest(readFileSync(new URL('source/seongsu-input.json', assetRoot)))).toBe(
      manifest.snapshotSha256,
    );
    expect(digest(readFileSync(new URL('./generator/generate.py', import.meta.url)))).toBe(
      manifest.generatorSha256,
    );
    expect(raw.length).toBe(manifest.encodedBytes);
    expect(manifest.coordinateCount).toBe(
      data.features.reduce((n, f) => n + positions(f.geometry).length, 0),
    );
    expect(manifest.coordinateCount).toBeGreaterThan(10000);
    expect(manifest.featureCount).toBe(data.features.length);
    expect(validateDetailPack(data)).toBe(true);
  });
  it('bounds whole-region and world requests, preserving baseline geometry outside this pack', () => {
    const selector = createDetailSelector(data);
    const full = selector.select([-180, -85, 180, 85], 19);
    expect(full.plants).toBeLessThanOrEqual(REGIONAL_BUDGET.activePlants);
    expect(full.roofs).toBeLessThanOrEqual(REGIONAL_BUDGET.activeRoofs);
    expect(full.data.features.length).toBeLessThanOrEqual(1800);
    expect(selector.select([129, 35, 130, 36], 18).data.features).toHaveLength(0);
    expect(selector.select(bounds, 13).data.features).toHaveLength(0);
    expect(selector.select([NaN, 0, 1, 1], 18).data.features).toHaveLength(0);
    expect(selector.select([180, 0, -180, 1], 18).data.features).toHaveLength(0);
  });
  it('keeps IDs, coordinates and object identity through fractional zoom and repeated idle', () => {
    const selector = createDetailSelector(data);
    const viewport: Bounds = [127.039, 37.543, 127.044, 37.548];
    const a = selector.select(viewport, 16.6);
    expect(a.plants).toBeGreaterThan(0);
    for (const zoom of [17, 17.9, 18.1, 19]) expect(selector.select(viewport, zoom)).toBe(a);
    const sparse = a.data.features.filter(
      (f) => f.properties.kind === 'tree' && f.properties.sparse,
    );
    expect(sparse.every((f) => a.data.features.includes(f))).toBe(true);
    selector.clear();
    expect(selector.select(viewport, 18).data).toEqual(a.data);
  });
  it('rejects malformed, duplicate, overflow and out-of-region geometry', () => {
    const tree = data.features.find((f) => f.properties.kind === 'tree')!;
    expect(
      validateDetailPack({
        type: 'FeatureCollection',
        features: [{ ...tree, properties: { ...tree.properties, rotation: NaN } }],
      }),
    ).toBe(false);

    for (const bad of [
      null,
      {},
      { ...data, features: Array(8001).fill(data.features[0]) },
      { ...data, features: [data.features[0], data.features[0]] },
      {
        ...data,
        features: [{ ...data.features[0], geometry: { type: 'Point', coordinates: [NaN, 37] } }],
      },
      {
        ...data,
        features: [
          { ...data.features[0], properties: { ...data.features[0]!.properties, kind: 'unknown' } },
        ],
      },
    ])
      expect(validateDetailPack(bad)).toBe(false);
    expect(
      createDetailSelector({ type: 'FeatureCollection', features: [] }).select(bounds, 18).data
        .features,
    ).toHaveLength(0);
  });
  it('indexes cross-cell polygons in every intersected cell', () => {
    const f = data.features.find(
      (f) =>
        f.geometry.type === 'Polygon' &&
        new Set(
          positions(f.geometry).map((p) =>
            Math.floor(((p[0] - manifest.origin[0]!) * manifest.metersPerDegree[0]!) / 160),
          ),
        ).size > 1,
    )!;
    expect(f).toBeDefined();
    const selector = createDetailSelector({ type: 'FeatureCollection', features: [f] });
    for (const p of positions(f.geometry))
      expect(
        selector.select([p[0] - 0.00001, p[1] - 0.00001, p[0] + 0.00001, p[1] + 0.00001], 18).data
          .features,
      ).toContain(f);
  });
});
