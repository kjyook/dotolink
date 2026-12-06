import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname } from 'node:path';
import type { Map } from 'maplibre-gl';
import { describe, expect, it, vi } from 'vitest';

import {
  createWebWalkingRoutePattern,
  WALKING_ROUTE_FOOTPRINT_LAYOUT,
  WALKING_ROUTE_FOOTPRINT_PAINT,
  WALKING_ROUTE_GROUND_PAINT,
  WALKING_ROUTE_PATTERN_ID,
  WALKING_ROUTE_PATTERN_URL,
} from './saved-place-walking-route-art';

const require = createRequire(import.meta.url);
const styleSpec = require(
  require.resolve('@maplibre/maplibre-gl-style-spec', {
    paths: [dirname(require.resolve('maplibre-gl/package.json'))],
  }),
) as { validateStyleMin: (style: unknown) => unknown[] };

function loader() {
  let resolve!: (value: Awaited<ReturnType<Map['loadImage']>>) => void;
  let reject!: (reason: Error) => void;
  const pending = new Promise<Awaited<ReturnType<Map['loadImage']>>>((yes, no) => {
    resolve = yes;
    reject = no;
  });
  let current = true;
  const registered = new Set<string>();
  const addImage = vi.fn((id: string) => registered.add(id));
  const loadImage = vi.fn(() => pending);
  const onChange = vi.fn();
  const pattern = createWebWalkingRoutePattern({
    map: { loadImage, addImage, hasImage: (id: string) => registered.has(id) } as unknown as Pick<
      Map,
      'loadImage' | 'hasImage' | 'addImage'
    >,
    isCurrent: () => current,
    onChange,
  });
  const mutate = (operation: () => void) => {
    operation();
    return true;
  };
  const loaded = {
    data: { width: 32, height: 32, data: new Uint8Array(32 * 32 * 4) },
  } as unknown as Awaited<ReturnType<Map['loadImage']>>;
  return {
    pattern,
    mutate,
    registered,
    addImage,
    loadImage,
    onChange,
    loaded,
    resolve,
    reject,
    dispose: () => (current = false),
  };
}

describe('walking route footprint artwork', () => {
  it('narrows the zoom-scaled soil path without changing footprint size or spacing', () => {
    expect(WALKING_ROUTE_GROUND_PAINT?.['line-width']).toEqual([
      'interpolate',
      ['linear'],
      ['zoom'],
      10,
      8,
      16,
      14,
    ]);
    expect(WALKING_ROUTE_FOOTPRINT_LAYOUT?.['icon-size']).toEqual([
      'interpolate',
      ['linear'],
      ['zoom'],
      10,
      0.5,
      16,
      1,
    ]);
    expect(WALKING_ROUTE_FOOTPRINT_LAYOUT?.['symbol-spacing']).toEqual([
      'interpolate',
      ['linear'],
      ['zoom'],
      10,
      16,
      16,
      32,
    ]);
  });

  it('uses matching transparent 2x icons in both apps and preserves the original footprint shape', () => {
    const bytes = readFileSync(
      new URL('../../../public/map-routes/walking-footprints.png', import.meta.url),
    );
    const nativeBytes = readFileSync(
      new URL('../../../../native/assets/walking-route/walking-footprints.png', import.meta.url),
    );
    expect(bytes.equals(nativeBytes)).toBe(true);
    expect([bytes.readUInt32BE(16), bytes.readUInt32BE(20), bytes[25]]).toEqual([32, 32, 6]);
    const svg = readFileSync(
      new URL('../../../../native/assets/walking-route/walking-footprints.svg', import.meta.url),
      'utf8',
    );
    const original = JSON.parse(
      readFileSync(
        new URL('../../../../native/assets/squirrel-progress/footprints.json', import.meta.url),
        'utf8',
      ),
    ) as { filled: string[] };
    const ellipses = (text: string) =>
      [...text.matchAll(/cx="([^"]+)" cy="([^"]+)" rx="([^"]+)" ry="([^"]+)"/g)].map((match) =>
        match.slice(1),
      );
    expect(ellipses(svg)).toEqual(ellipses(original.filled[0]!));
    expect(svg).toContain('fill="#2C8A7B"');
    expect(svg.match(/<use /g)).toHaveLength(1);
  });

  it('places proportion-preserving icons above the rounded soil background without blocking pins', () => {
    expect(WALKING_ROUTE_GROUND_PAINT?.['line-color']).toBe('#CFB897');
    expect(WALKING_ROUTE_FOOTPRINT_LAYOUT?.['icon-image']).toBe(WALKING_ROUTE_PATTERN_ID);
    expect(WALKING_ROUTE_FOOTPRINT_LAYOUT?.['symbol-placement']).toBe('line');
    expect(WALKING_ROUTE_FOOTPRINT_LAYOUT?.['icon-ignore-placement']).toBe(true);
    expect(WALKING_ROUTE_FOOTPRINT_PAINT?.['icon-opacity']).toBe(1);
    expect(
      styleSpec.validateStyleMin({
        version: 8,
        sources: { route: { type: 'geojson', data: { type: 'FeatureCollection', features: [] } } },
        layers: [
          {
            id: 'route-ground',
            type: 'line',
            source: 'route',
            layout: { 'line-cap': 'round', 'line-join': 'round' },
            paint: WALKING_ROUTE_GROUND_PAINT,
          },
          {
            id: 'route-footprints',
            type: 'symbol',
            source: 'route',
            layout: WALKING_ROUTE_FOOTPRINT_LAYOUT,
            paint: WALKING_ROUTE_FOOTPRINT_PAINT,
          },
        ],
      }),
    ).toEqual([]);
  });

  it('loads once, registers at 2x, and reuses bytes after a style replacement', async () => {
    const f = loader();
    expect(f.pattern.prepare(f.mutate, 1)).toBe(false);
    expect(f.pattern.prepare(f.mutate, 1)).toBe(false);
    expect(f.loadImage).toHaveBeenCalledExactlyOnceWith(WALKING_ROUTE_PATTERN_URL);
    f.resolve(f.loaded);
    await Promise.resolve();
    expect(f.onChange).toHaveBeenCalledTimes(1);
    expect(f.addImage).not.toHaveBeenCalled();
    expect(f.pattern.prepare(f.mutate, 1)).toBe(true);
    expect(f.addImage).toHaveBeenCalledWith(WALKING_ROUTE_PATTERN_ID, f.loaded.data, {
      pixelRatio: 2,
    });
    expect(f.pattern.prepare(f.mutate, 2)).toBe(true);
    expect(f.addImage).toHaveBeenCalledTimes(1);
    f.registered.clear();
    expect(f.pattern.prepare(f.mutate, 2)).toBe(true);
    expect(f.addImage).toHaveBeenCalledTimes(2);
    expect(f.loadImage).toHaveBeenCalledTimes(1);
  });

  it('only resyncs current state when a route is cleared or replaced during loading', async () => {
    const f = loader();
    let route: string | null = 'old';
    const synced: (string | null)[] = [];
    f.onChange.mockImplementation(() => synced.push(route));
    f.pattern.prepare(f.mutate, 1);
    route = null;
    f.resolve(f.loaded);
    await Promise.resolve();
    expect(synced).toEqual([null]);
    expect(f.addImage).not.toHaveBeenCalled();
    route = 'new';
    expect(f.pattern.prepare(f.mutate, 2)).toBe(true);
  });

  it.each(['resolve', 'reject'] as const)('ignores late %s after map disposal', async (outcome) => {
    const f = loader();
    f.pattern.prepare(f.mutate, 1);
    f.dispose();
    if (outcome === 'resolve') f.resolve(f.loaded);
    else f.reject(new Error('load failed'));
    await Promise.resolve();
    expect(f.onChange).not.toHaveBeenCalled();
    expect(f.pattern.prepare(f.mutate, 1)).toBe(false);
    expect(f.addImage).not.toHaveBeenCalled();
  });

  it('hands an image-load failure to the existing route-only failure path', async () => {
    const f = loader();
    f.pattern.prepare(f.mutate, 1);
    f.reject(new Error('load failed'));
    await Promise.resolve();
    expect(f.onChange).toHaveBeenCalledTimes(1);
    expect(() => f.pattern.prepare(f.mutate, 1)).toThrow('Walking route artwork unavailable');
    expect(f.loadImage).toHaveBeenCalledTimes(1);
  });

  it('retries only for a new route generation and caches the recovered image', async () => {
    const f = loader();
    f.pattern.prepare(f.mutate, 1);
    f.reject(new Error('temporary failure'));
    await Promise.resolve();
    expect(() => f.pattern.prepare(f.mutate, 1)).toThrow('Walking route artwork unavailable');
    expect(() => f.pattern.prepare(f.mutate, 1)).toThrow('Walking route artwork unavailable');
    expect(f.loadImage).toHaveBeenCalledTimes(1);

    f.loadImage.mockResolvedValueOnce(f.loaded);
    expect(f.pattern.prepare(f.mutate, 2)).toBe(false);
    await Promise.resolve();
    expect(f.pattern.prepare(f.mutate, 2)).toBe(true);
    expect(f.pattern.prepare(f.mutate, 3)).toBe(true);
    expect(f.loadImage).toHaveBeenCalledTimes(2);
    expect(f.addImage).toHaveBeenCalledTimes(1);
  });

  it('does not automatically retry a pending request shared by a newer route', async () => {
    const f = loader();
    f.pattern.prepare(f.mutate, 1);
    f.pattern.prepare(f.mutate, 2);
    f.reject(new Error('temporary failure'));
    await Promise.resolve();
    expect(() => f.pattern.prepare(f.mutate, 2)).toThrow('Walking route artwork unavailable');
    expect(f.loadImage).toHaveBeenCalledTimes(1);
    f.loadImage.mockResolvedValueOnce(f.loaded);
    expect(f.pattern.prepare(f.mutate, 3)).toBe(false);
    await Promise.resolve();
    expect(f.pattern.prepare(f.mutate, 3)).toBe(true);
  });

  it('blocks repeated failures within each generation without poisoning future routes', async () => {
    const f = loader();
    f.pattern.prepare(f.mutate, 1);
    f.reject(new Error('first failure'));
    await Promise.resolve();
    f.loadImage.mockRejectedValueOnce(new Error('second failure'));
    f.pattern.prepare(f.mutate, 2);
    await Promise.resolve();
    expect(() => f.pattern.prepare(f.mutate, 2)).toThrow('Walking route artwork unavailable');
    expect(() => f.pattern.prepare(f.mutate, 2)).toThrow('Walking route artwork unavailable');
    expect(f.loadImage).toHaveBeenCalledTimes(2);
    f.loadImage.mockResolvedValueOnce(f.loaded);
    f.pattern.prepare(f.mutate, 3);
    await Promise.resolve();
    expect(f.pattern.prepare(f.mutate, 3)).toBe(true);
    expect(f.loadImage).toHaveBeenCalledTimes(3);
  });
});
