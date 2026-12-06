import { describe, expect, it } from 'vitest';
import { createRegionalRecipe, regionalLod, BUILDING_COLOUR_EXPRESSION, zoomFade } from './recipe';
import { REGIONAL_PALETTE, REGIONAL_BUDGET, REGIONAL_IMAGES } from './model';
import type { NativeUserApprovedThemeLayer as Layer } from '../native-user-approved-theme-style';
const original: Layer[] = [
  { id: 'pinpop-theme-background-base', type: 'background' },
  { id: 'pinpop-theme-background-pattern', type: 'background' },
  { id: 'pinpop-theme-water-base', type: 'fill', source: 'approved', 'source-layer': 'water' },
  { id: 'pinpop-theme-water-pattern', type: 'fill', source: 'approved', 'source-layer': 'water' },
  {
    id: 'pinpop-theme-road-tunnel-major-casing',
    type: 'line',
    source: 'approved',
    'source-layer': 'road',
    filter: ['==', ['get', 'brunnel'], 'tunnel'],
  },
  {
    id: 'pinpop-theme-building-roof',
    type: 'fill',
    source: 'approved',
    'source-layer': 'building',
    filter: ['!=', ['get', 'underground'], true],
  },
  {
    id: 'pinpop-theme-building-outline',
    type: 'line',
    source: 'approved',
    'source-layer': 'building',
  },
  {
    id: 'pinpop-theme-road-ground-major-surface',
    type: 'line',
    source: 'approved',
    'source-layer': 'road',
    filter: ['!=', ['get', 'brunnel'], 'tunnel'],
    paint: { 'line-width': 3 },
  },
  {
    id: 'pinpop-theme-road-bridge-major-casing',
    type: 'line',
    source: 'approved',
    'source-layer': 'road',
    filter: ['==', ['get', 'brunnel'], 'bridge'],
  },
  { id: 'pinpop-theme-railway-shadow', type: 'line' },
  { id: 'label', type: 'symbol' },
];
const binding = {
  sourceId: 'approved',
  sourceLayers: [
    'water',
    'road',
    'building',
    'grass',
    'forest',
    'wood',
    'vegetation',
    'landuse',
    'landcover',
  ],
};
describe('regional common recipe', () => {
  it('retains baseline identity, source binding, original filters and road/label order', () => {
    expect(createRegionalRecipe(original, binding, 'baseline', false, false)).toBe(original);
    const result = createRegionalRecipe(original, binding, 'enhanced', true, true);
    expect(
      result.find((r) => r.id === 'dotolink-regional-background-texture')?.paint,
    ).toMatchObject({
      'background-pattern': REGIONAL_IMAGES.paper,
      'background-opacity': zoomFade(15, 16.5, 1),
    });
    expect(result.find((r) => r.id === 'pinpop-theme-background-pattern')?.layout).toMatchObject({
      visibility: 'none',
    });
    expect(result.find((r) => r.id === 'dotolink-regional-water-texture')?.paint).toMatchObject({
      'fill-pattern': REGIONAL_IMAGES.water,
    });
    for (const l of original) {
      const found = result.find((r) => r.id === l.id)!;
      expect(found.source).toBe(l.source);
      expect(found['source-layer']).toBe(l['source-layer']);
      expect(found.filter).toEqual(l.filter);
    }
    expect(result.filter((r) => original.some((l) => l.id === r.id)).map((r) => r.id)).toEqual(
      original.map((l) => l.id),
    );
    expect(result.length - original.length).toBeLessThanOrEqual(REGIONAL_BUDGET.layers);
    expect(result.find((r) => r.id === 'dotolink-regional-landcover')?.filter).toContainEqual([
      '==',
      ['typeof', ['get', 'class']],
      'string',
    ]);
    expect(result.find((r) => r.id === 'pinpop-theme-road-ground-major-surface')?.paint).toEqual({
      'line-width': 3,
      'line-color': REGIONAL_PALETTE.road,
    });
    expect(result.findIndex((r) => r.id === 'dotolink-regional-roof-face')).toBeLessThan(
      result.findIndex((r) => r.id.includes('road-ground')),
    );
    expect(result.findIndex((r) => r.id === 'dotolink-regional-roof-face')).toBeLessThan(
      result.findIndex((r) => r.id === 'dotolink-regional-roof-grain'),
    );
    expect(result.findIndex((r) => r.id === 'dotolink-regional-roof-grain')).toBeLessThan(
      result.findIndex((r) => r.id === 'pinpop-theme-building-outline'),
    );
    expect(result.findIndex((r) => r.id === 'dotolink-regional-tree-sparse')).toBeLessThan(
      result.findIndex((r) => r.id === 'pinpop-theme-railway-shadow'),
    );
    expect(original[0]!.paint).toBeUndefined();
  });
  it('uses guarded categories, stable colours and interpolated LOD without provider-ID seeds', () => {
    expect(BUILDING_COLOUR_EXPRESSION).toContainEqual([
      '==',
      ['typeof', ['get', 'class']],
      'string',
    ]);
    expect(BUILDING_COLOUR_EXPRESSION.at(-1)).toBe(REGIONAL_PALETTE.cream);
    const result = createRegionalRecipe(original, binding, 'enhanced', true, true);
    expect(JSON.stringify(result)).not.toMatch(/\["id"\]|random/);
    expect([12.9, 13, 14.9, 15.1, 16.4, 16.6, 17.9, 18.1].map(regionalLod)).toEqual([
      'overview',
      'blocks',
      'blocks',
      'materials',
      'materials',
      'neighborhood',
      'neighborhood',
      'detail',
    ]);
    for (const id of [
      'dotolink-regional-tree-sparse',
      'dotolink-regional-tree-dense',
      'dotolink-regional-ridge',
    ])
      expect(JSON.stringify(result.find((l) => l.id === id)?.paint)).toContain('interpolate');
  });
  it('does not install unregistered image references; optional green is capability-bound', () => {
    const result = createRegionalRecipe(
      original,
      { ...binding, sourceLayers: ['water', 'road', 'building'] },
      'geometry',
      false,
      false,
    );
    expect(result.some((l) => l.id.startsWith('dotolink-regional'))).toBe(false);
    const visible = result.filter((l) => l.layout?.visibility !== 'none');
    expect(JSON.stringify(visible)).not.toContain(REGIONAL_IMAGES.tree);
    expect(JSON.stringify(visible)).not.toContain(REGIONAL_IMAGES.paper);
    expect(() =>
      createRegionalRecipe(original, { ...binding, sourceLayers: [] }, 'enhanced', true, true),
    ).toThrow('CAPABILITY_MISSING');
    expect(() =>
      createRegionalRecipe(
        [...original, { id: 'dotolink-regional-grass', type: 'fill' }],
        binding,
        'enhanced',
        true,
        true,
      ),
    ).toThrow('NAMESPACE_COLLISION');
  });

  it('keeps paths, transit lines and station names without illustrated transit assets in both modes', () => {
    const pathway: Layer = {
      id: 'pinpop-theme-pathway-surface', type: 'line', source: 'approved',
      'source-layer': 'pathway', minzoom: 13,
      filter: ['!=', ['get', 'access'], 'no'],
      paint: { 'line-color': '#E9CA8B', 'line-width': 2, 'line-opacity': 0.8 },
    };
    const texture: Layer = {
      ...pathway, id: 'pinpop-theme-pathway-pattern',
      paint: { 'line-pattern': 'old-walkway', 'line-width': 2 },
    };
    const tracks: Layer[] = ['railway', 'subway'].map((kind) => ({
      id: `pinpop-theme-${kind}-track`, type: 'line',
      paint: { 'line-pattern': 'subway-track', 'line-opacity': 1 },
    }));
    const transit: Layer = {
      id: 'pinpop-theme-subway-route-color', type: 'line',
      paint: { 'line-color': ['get', 'colour'], 'line-opacity': 1 },
    };
    const station: Layer = {
      id: 'pinpop-theme-subway-station', type: 'symbol',
      source: 'approved', 'source-layer': 'poi_station',
      filter: ['==', ['get', 'class'], 'subway'],
      layout: {
        'icon-image': 'station-building', 'icon-size': 0.5, 'icon-padding': 4,
        'text-field': ['get', 'name'], 'text-anchor': 'top', 'text-offset': [0, 2],
      },
      paint: { 'icon-opacity': 1, 'text-color': '#554C3C', 'text-opacity': 1 },
    };
    const input = [...original.slice(0, -1), pathway, texture, ...tracks, transit, station, original.at(-1)!];
    const before = JSON.stringify(input);
    const result = createRegionalRecipe(input, binding, 'geometry', false, false);
    expect(createRegionalRecipe(input, binding, 'illustrated', false, false)).toEqual(result);
    expect(result.find((l) => l.id === pathway.id)).toEqual({
      ...pathway, paint: { ...pathway.paint, 'line-color': '#FFFFFA' },
    });
    expect(result.find((l) => l.id === texture.id)?.layout?.visibility).toBe('none');
    expect(result.find((l) => l.id === texture.id)?.paint).not.toHaveProperty('line-pattern');
    expect(result.find((l) => l.id === transit.id)).toEqual(transit);
    for (const track of tracks) {
      const layer = result.find((l) => l.id === track.id)!;
      expect(layer.layout?.visibility).toBe('none');
      expect(layer.paint).not.toHaveProperty('line-pattern');
    }
    const stationLabel = result.find((l) => l.id === station.id)!;
    expect(stationLabel.source).toBe(station.source);
    expect(stationLabel.filter).toEqual(station.filter);
    expect(stationLabel.layout).toEqual({
      'text-field': ['get', 'name'], 'text-anchor': 'center', 'text-offset': [0, 0],
    });
    expect(stationLabel.paint).toEqual({ 'text-color': '#554C3C', 'text-opacity': 1 });
    expect(result.find((l) => l.id === 'pinpop-theme-building-outline')?.layout?.visibility)
      .toBe('none');
    expect(result.findIndex((l) => l.id === 'dotolink-regional-grass'))
      .toBeLessThan(result.findIndex((l) => l.id === 'pinpop-theme-water-base'));
    expect(result.filter((l) => input.some((r) => r.id === l.id)).map((l) => l.id))
      .toEqual(input.map((l) => l.id));
    expect(JSON.stringify(input)).toBe(before);
  });
});
