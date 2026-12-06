import {
  MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS,
  mapMentorDemoUrbanRailwayRuntimeStyleTheme,
  projectMapThemeRuntimeStyle,
  type MapThemeRuntimeStyleInput,
  type MapThemeStyleProjection,
  type MapVisualStyleDocument,
} from '@pinpop/shared';
import { describe, expect, it, vi } from 'vitest';

import adapterSource from './native-maptiler-runtime-style-capabilities.ts?raw';
import {
  NATIVE_MAPTILER_PLANET_V4_BINDING_ANCHORS,
  NATIVE_MAPTILER_PLANET_V4_PROVENANCE,
  NATIVE_MAPTILER_PLANET_V4_SCHEMA_PROFILE_REVISION,
  NATIVE_MAPTILER_PLANET_V4_SOURCE_LAYERS,
  NATIVE_MAPTILER_PLANET_V4_SOURCE_TARGET,
  createNativeMapTilerRuntimeStyleInput,
  isExactNativeMapTilerPlanetV4SourceUrl,
} from './native-maptiler-runtime-style-capabilities';

const API_KEY = 'synthetic-current-attempt-key';
const PRIMARY_SOURCE_ID = 'synthetic-primary-vector';
const AUXILIARY_SOURCE_ID = 'synthetic-auxiliary-vector';

function identityUrl(apiKey = API_KEY): string {
  return `${NATIVE_MAPTILER_PLANET_V4_SOURCE_TARGET}?key=${encodeURIComponent(apiKey)}`;
}

function anchorLayer(
  sourceLayer: string,
  source = PRIMARY_SOURCE_ID,
): MapVisualStyleDocument['layers'][number] {
  return {
    id: `synthetic-${sourceLayer}-${source}`,
    type: sourceLayer === 'poi_station' ? 'symbol' : sourceLayer === 'water' ? 'fill' : 'line',
    source,
    'source-layer': sourceLayer,
    ...(sourceLayer === 'poi_station'
      ? { layout: { 'icon-image': { type: 'identity', property: 'icon' } } }
      : {}),
  };
}

function compatibleStyle(): MapVisualStyleDocument {
  return {
    version: 8,
    sources: {
      [PRIMARY_SOURCE_ID]: { type: 'vector', url: identityUrl() },
      [AUXILIARY_SOURCE_ID]: {
        type: 'vector',
        tiles: [
          'https://api.maptiler.com/synthetic/{z}/{x}/{y}.pbf?key=synthetic-current-attempt-key',
        ],
      },
      'synthetic-local': {
        type: 'geojson',
        data: { type: 'FeatureCollection', features: [] },
      },
    },
    layers: [
      { id: 'synthetic-background', type: 'background' },
      ...NATIVE_MAPTILER_PLANET_V4_BINDING_ANCHORS.map((sourceLayer) => anchorLayer(sourceLayer)),
      {
        id: 'synthetic-provider-poi',
        type: 'symbol',
        source: PRIMARY_SOURCE_ID,
        'source-layer': 'poi_food',
        layout: { 'icon-image': { type: 'identity', property: 'icon' } },
      },
      { id: 'synthetic-raster', type: 'raster', source: 'synthetic-local' },
    ],
  };
}

function project(style: MapVisualStyleDocument): MapThemeStyleProjection {
  const result = projectMapThemeRuntimeStyle(style);
  if (result.kind !== 'projected') throw new Error(`projection failed: ${result.reason}`);
  return result.styleProjection;
}

function bind(style: MapVisualStyleDocument, normalizedApiKey = API_KEY) {
  return createNativeMapTilerRuntimeStyleInput(style, project(style), normalizedApiKey);
}

function setSourceUrl(style: MapVisualStyleDocument, sourceId: string, value: unknown): void {
  const sources = style.sources as Record<string, Record<string, unknown>>;
  sources[sourceId]!.url = value;
}

describe('Native MapTiler Planet v4 approved-schema binding', () => {
  it('binds one exact identity source and makes every auxiliary vector source unavailable', () => {
    const style = compatibleStyle();
    const result = bind(style);

    expect(result.kind).toBe('ready');
    if (result.kind !== 'ready') return;

    expect(result.input.vectorSourceCapabilities).toEqual([
      {
        sourceId: PRIMARY_SOURCE_ID,
        sourceType: 'vector',
        status: 'COMPLETE',
        sourceLayers: NATIVE_MAPTILER_PLANET_V4_SOURCE_LAYERS,
        provenance: NATIVE_MAPTILER_PLANET_V4_PROVENANCE,
      },
      {
        sourceId: AUXILIARY_SOURCE_ID,
        sourceType: 'vector',
        status: 'UNAVAILABLE',
        sourceLayers: [],
      },
    ]);
    expect(result.input.vectorSourceCapabilities[1]).not.toHaveProperty('provenance');
    expect(NATIVE_MAPTILER_PLANET_V4_SCHEMA_PROFILE_REVISION).toBe('maptiler-planet-v4-schema-v1');
    expect(result.input.styleProjection).not.toHaveProperty('sources');
    expect(JSON.stringify(result)).not.toContain(API_KEY);
    expect(JSON.stringify(result)).not.toContain('/tiles/v4/tiles.json');
    expect(Object.isFrozen(result)).toBe(true);
    expect(Object.isFrozen(result.input.vectorSourceCapabilities)).toBe(true);
  });

  it('maps the W8 successor without provider railway or subway rendering layers', () => {
    const result = bind(compatibleStyle());
    expect(result.kind).toBe('ready');
    if (result.kind !== 'ready') return;

    expect(
      result.input.styleProjection.providerLayers.some(
        (layer) => layer.sourceLayer === 'subway' || layer.sourceLayer === 'railway',
      ),
    ).toBe(false);
    const mapped = mapMentorDemoUrbanRailwayRuntimeStyleTheme(result.input);
    expect(mapped.kind).toBe('mapped');
    if (mapped.kind !== 'mapped') return;

    expect(mapped.semanticSourceRecipes).toEqual({
      subway: { sourceId: PRIMARY_SOURCE_ID, sourceLayer: 'subway' },
    });
    expect(mapped.semanticSourceRecipes).not.toHaveProperty('railway');
    expect(mapped.semanticSourceRecipes.subway).not.toHaveProperty('filter');
    expect(mapped.urbanRailwayPresentation).toMatchObject({
      revision: 'kr-capital-urban-railway-route-relation-v2',
      source: { id: 'pinpop-urban-railway-routes-v2', type: 'geojson' },
    });
  });

  it('accepts only the exact lowercase target and one raw-name key pair', () => {
    const encodedKey = 'synthetic key/+value';
    expect(isExactNativeMapTilerPlanetV4SourceUrl(identityUrl(encodedKey), encodedKey)).toBe(true);

    const rejectedUrls = [
      'HTTPS://api.maptiler.com/tiles/v4/tiles.json?key=synthetic-current-attempt-key',
      'https://API.MAPTILER.COM/tiles/v4/tiles.json?key=synthetic-current-attempt-key',
      'https://api.maptiler.com:443/tiles/v4/tiles.json?key=synthetic-current-attempt-key',
      'https://user@api.maptiler.com/tiles/v4/tiles.json?key=synthetic-current-attempt-key',
      'https://api.maptiler.com/tiles/v4/tiles.json#x?key=synthetic-current-attempt-key',
      'https://api.maptiler.com/tiles/v4/tiles.json?key=synthetic-current-attempt-key#x',
      'https://api.maptiler.com/tiles/v4/tiles.json?key=synthetic\\current',
      'https://api.maptiler.com/tiles/v4/tiles.json?key=synthetic current',
      'https://api.maptiler.com/tiles/%76%34/tiles.json?key=synthetic-current-attempt-key',
      'https://example.com/tiles/v4/tiles.json?key=synthetic-current-attempt-key',
      'https://api.maptiler.com/tiles/v3/tiles.json?key=synthetic-current-attempt-key',
      'https://api.maptiler.com/tiles/v4/tiles.json',
      'https://api.maptiler.com/tiles/v4/tiles.json?%6bey=synthetic-current-attempt-key',
      'https://api.maptiler.com/tiles/v4/tiles.json?key=synthetic-current-attempt-key&x=1',
      'https://api.maptiler.com/tiles/v4/tiles.json?x=1&key=synthetic-current-attempt-key',
      'https://api.maptiler.com/tiles/v4/tiles.json?key=synthetic-current-attempt-key&key=synthetic-current-attempt-key',
      'https://api.maptiler.com/tiles/v4/tiles.json?key=other',
      'https://api.maptiler.com/tiles/v4/tiles.json?key=%zz',
    ];

    for (const url of rejectedUrls) {
      expect(isExactNativeMapTilerPlanetV4SourceUrl(url, API_KEY), url).toBe(false);
      const style = compatibleStyle();
      setSourceUrl(style, PRIMARY_SOURCE_ID, url);
      expect(bind(style)).toEqual({ kind: 'rejected', reason: 'SOURCE_CAPABILITY_MISSING' });
    }
  });

  it('classifies malformed, accessor and non-string source representations as unsupported', () => {
    const mutations: Array<
      (style: MapVisualStyleDocument, projection: MapThemeStyleProjection) => void
    > = [
      (style) => {
        Object.defineProperty(style.sources as object, PRIMARY_SOURCE_ID, {
          enumerable: true,
          get: () => ({ type: 'vector', url: identityUrl() }),
        });
      },
      (style) => {
        (style.sources as Record<string, unknown>)[PRIMARY_SOURCE_ID] = null;
      },
      (style) => {
        Object.defineProperty(
          (style.sources as Record<string, object>)[PRIMARY_SOURCE_ID]!,
          'url',
          { enumerable: true, get: () => identityUrl() },
        );
      },
      (style) => setSourceUrl(style, PRIMARY_SOURCE_ID, 42),
      (style) => {
        Object.defineProperty(style, 'sources', {
          enumerable: true,
          get: () => ({}),
        });
      },
    ];

    for (const mutate of mutations) {
      const style = compatibleStyle();
      const projection = project(style);
      mutate(style, projection);
      expect(createNativeMapTilerRuntimeStyleInput(style, projection, API_KEY)).toEqual({
        kind: 'rejected',
        reason: 'RUNTIME_SOURCE_UNSUPPORTED',
      });
    }
  });

  it('distinguishes zero and multiple exact identity sources', () => {
    const missing = compatibleStyle();
    setSourceUrl(missing, PRIMARY_SOURCE_ID, 'https://api.maptiler.com/tiles/v3/tiles.json?key=x');
    expect(bind(missing)).toEqual({
      kind: 'rejected',
      reason: 'SOURCE_CAPABILITY_MISSING',
    });

    const ambiguous = compatibleStyle();
    setSourceUrl(ambiguous, AUXILIARY_SOURCE_ID, identityUrl());
    expect(bind(ambiguous)).toEqual({
      kind: 'rejected',
      reason: 'SOURCE_CAPABILITY_AMBIGUOUS',
    });
  });

  it.each(NATIVE_MAPTILER_PLANET_V4_BINDING_ANCHORS)(
    'rejects a missing %s identity anchor',
    (anchor) => {
      const style = compatibleStyle();
      (style as { layers: MapVisualStyleDocument['layers'] }).layers = style.layers.filter(
        (layer) => layer['source-layer'] !== anchor,
      );
      expect(bind(style)).toEqual({
        kind: 'rejected',
        reason: 'REQUIRED_SOURCE_LAYER_MISSING',
      });
    },
  );

  it.each(NATIVE_MAPTILER_PLANET_V4_BINDING_ANCHORS)(
    'rejects a distributed %s anchor even when the identity source also has one',
    (anchor) => {
      const style = compatibleStyle();
      (style as { layers: MapVisualStyleDocument['layers'] }).layers = [
        ...style.layers,
        anchorLayer(anchor, AUXILIARY_SOURCE_ID) as MapVisualStyleDocument['layers'][number],
      ];
      expect(bind(style)).toEqual({
        kind: 'rejected',
        reason: 'REQUIRED_SOURCE_LAYER_MISSING',
      });
    },
  );

  it.each(MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS)(
    'keeps Shared fail-closed when the bound profile is missing required %s capability',
    (missingLayer) => {
      const bound = bind(compatibleStyle());
      expect(bound.kind).toBe('ready');
      if (bound.kind !== 'ready') return;

      const input: MapThemeRuntimeStyleInput = {
        ...bound.input,
        vectorSourceCapabilities: bound.input.vectorSourceCapabilities.map((capability) =>
          capability.status === 'COMPLETE'
            ? {
                ...capability,
                sourceLayers: capability.sourceLayers.filter(
                  (sourceLayer) => sourceLayer !== missingLayer,
                ) as [string, ...string[]],
              }
            : capability,
        ),
      };

      expect(mapMentorDemoUrbanRailwayRuntimeStyleTheme(input)).toMatchObject({
        kind: 'rejected',
        reason: 'REQUIRED_SOURCE_LAYER_MISSING',
      });
    },
  );

  it('handles 160 projected layers and over 20,000 ignored nodes without transport', () => {
    const style = compatibleStyle();
    const filler = Array.from({ length: 160 - style.layers.length }, (_, index) => ({
      id: `synthetic-filler-${index}`,
      type: 'line',
      source: PRIMARY_SOURCE_ID,
      'source-layer': 'road',
      metadata: Array.from({ length: 140 }, (__, nestedIndex) => ({ nestedIndex })),
    }));
    (style as { layers: MapVisualStyleDocument['layers'] }).layers = [
      ...style.layers,
      ...(filler as MapVisualStyleDocument['layers'][number][]),
    ];
    const transport = vi.fn();

    const result = bind(style);

    expect(result.kind).toBe('ready');
    if (result.kind !== 'ready') return;
    expect(result.input.styleProjection.providerLayers).toHaveLength(160);
    expect(mapMentorDemoUrbanRailwayRuntimeStyleTheme(result.input).kind).toBe('mapped');
    expect(transport).not.toHaveBeenCalled();
    expect(adapterSource).not.toMatch(/\bfetch\s*\(/);
    expect(adapterSource).not.toContain('new URL(');
    expect(adapterSource).not.toContain('URLSearchParams');
  });
});
