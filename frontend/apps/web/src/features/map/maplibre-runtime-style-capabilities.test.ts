import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';

import {
  MAP_THEME_RUNTIME_STYLE_LIMITS,
  MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS,
  mapMentorDemoUrbanRailwayRuntimeStyleTheme,
} from '@pinpop/shared';
import { getVersion as getInstalledMapLibreVersion } from 'maplibre-gl';
import { describe, expect, it } from 'vitest';

import {
  createWebMapLibreRuntimeStyleInput,
  WEB_MAPLIBRE_DECLARED_SPECIFIER,
  WEB_MAPLIBRE_SUPPORTED_RUNTIME_VERSION,
  type WebMapLibreRuntimeStyleMap,
} from './maplibre-runtime-style-capabilities';
import {
  createUserApprovedProviderStyle,
  SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS,
  SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID,
} from './provider-test-fixture';

const requireFromTest = createRequire(import.meta.url);

interface AdapterMapOptions {
  readonly style?: unknown;
  readonly loaded?: boolean | ((sourceId: string) => unknown);
  readonly sources?: Readonly<Record<string, unknown>>;
}

function completeRuntimeSource(
  sourceLayers: readonly string[] = SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS,
) {
  return {
    type: 'vector',
    vectorLayerIds: [...sourceLayers],
  };
}

function createAdapterMap({
  style = createUserApprovedProviderStyle(),
  loaded = true,
  sources = {
    [SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID]: completeRuntimeSource(),
  },
}: AdapterMapOptions = {}) {
  const timeline: string[] = [];

  return {
    timeline,
    getStyle() {
      timeline.push('get-style');
      return style;
    },
    isSourceLoaded(sourceId: string) {
      timeline.push(`is-loaded:${sourceId}`);
      return (typeof loaded === 'function' ? loaded(sourceId) : loaded) as boolean;
    },
    getSource(sourceId: string) {
      timeline.push(`get-source:${sourceId}`);
      return sources[sourceId];
    },
  } satisfies WebMapLibreRuntimeStyleMap & { readonly timeline: string[] };
}

function adapt(
  map: ReturnType<typeof createAdapterMap>,
  version: unknown = () => WEB_MAPLIBRE_SUPPORTED_RUNTIME_VERSION,
) {
  const timeline = map.timeline;
  const versionReader =
    typeof version === 'function'
      ? (...args: unknown[]) => {
          timeline.push('get-version');
          return Reflect.apply(version, undefined, args);
        }
      : version;

  return createWebMapLibreRuntimeStyleInput(map, versionReader);
}

function styleWithVectorSources(sourceIds: readonly string[]): Record<string, unknown> {
  const style = createUserApprovedProviderStyle();
  const sources = { ...(style.sources as Record<string, unknown>) };

  for (const sourceId of sourceIds) {
    sources[sourceId] = { type: 'vector' };
  }

  return {
    ...style,
    sources,
  };
}

function mappedResult(
  map: ReturnType<typeof createAdapterMap>,
  version: unknown = () => WEB_MAPLIBRE_SUPPORTED_RUNTIME_VERSION,
) {
  const adapterResult = adapt(map, version);

  if (adapterResult.kind !== 'ready') {
    return adapterResult;
  }

  return mapMentorDemoUrbanRailwayRuntimeStyleTheme(adapterResult.input);
}

describe('Web MapLibre runtime style capability adapter', () => {
  it('binds manifest, lock resolution, public runtime version and provenance to exact 5.24.0', () => {
    const manifest = JSON.parse(
      readFileSync(new URL('../../../package.json', import.meta.url), 'utf8'),
    ) as { readonly dependencies: Readonly<Record<string, string>> };
    const lockfile = readFileSync(
      new URL('../../../../../../pnpm-lock.yaml', import.meta.url),
      'utf8',
    );
    const installedManifest = JSON.parse(
      readFileSync(requireFromTest.resolve('maplibre-gl/package.json'), 'utf8'),
    ) as { readonly version: string };
    const result = adapt(createAdapterMap());

    expect(WEB_MAPLIBRE_DECLARED_SPECIFIER).toBe('^5.24.0');
    expect(manifest.dependencies['maplibre-gl']).toBe(WEB_MAPLIBRE_DECLARED_SPECIFIER);
    expect(lockfile).toMatch(
      /frontend\/apps\/web:[\s\S]*?maplibre-gl:\n\s+specifier: \^5\.24\.0\n\s+version: 5\.24\.0/,
    );
    expect(installedManifest.version).toBe(WEB_MAPLIBRE_SUPPORTED_RUNTIME_VERSION);
    expect(getInstalledMapLibreVersion()).toBe(WEB_MAPLIBRE_SUPPORTED_RUNTIME_VERSION);
    expect(result.kind).toBe('ready');

    if (result.kind !== 'ready') return;

    expect(result.input.vectorSourceCapabilities).toEqual([
      {
        sourceId: SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID,
        sourceType: 'vector',
        status: 'COMPLETE',
        sourceLayers: SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS,
        provenance: {
          kind: 'RUNTIME_METADATA',
          authority: 'maplibre-gl.Source.vectorLayerIds',
          sdkName: 'maplibre-gl',
          sdkVersion: '5.24.0',
          adapterRevision: 'vector-layer-ids-v1',
        },
      },
    ]);
  });

  it('uses the existing load-time call order and accepts vector sources without url or tiles', () => {
    const transportProbe = { calls: 0 };
    const style: Record<string, unknown> = {
      ...createUserApprovedProviderStyle(),
      ignoredTransport: () => {
        transportProbe.calls += 1;
      },
    };
    const map = createAdapterMap({ style });

    expect(adapt(map)).toMatchObject({ kind: 'ready' });
    expect(map.timeline).toEqual([
      'get-version',
      'get-style',
      `is-loaded:${SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID}`,
      `get-source:${SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID}`,
    ]);
    expect(transportProbe.calls).toBe(0);
    expect(
      (style.sources as Record<string, unknown>)[SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID],
    ).not.toHaveProperty('url');
    expect(
      (style.sources as Record<string, unknown>)[SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID],
    ).not.toHaveProperty('tiles');
  });

  it.each([
    ['unloaded', false, completeRuntimeSource()],
    ['metadata absent', true, { type: 'vector' }],
    ['metadata valid-empty', true, { type: 'vector', vectorLayerIds: [] }],
  ] as const)(
    'maps %s runtime metadata to provenance-free UNAVAILABLE',
    (_label, loaded, source) => {
      const map = createAdapterMap({
        loaded,
        sources: { [SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID]: source },
      });
      const result = adapt(map);

      expect(result).toMatchObject({
        kind: 'ready',
        input: {
          vectorSourceCapabilities: [
            {
              sourceId: SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID,
              sourceType: 'vector',
              status: 'UNAVAILABLE',
              sourceLayers: [],
            },
          ],
        },
      });
      expect(JSON.stringify(result)).not.toContain('provenance');
      expect(map.timeline.filter((entry) => entry.startsWith('is-loaded:'))).toHaveLength(1);
      expect(map.timeline.filter((entry) => entry.startsWith('get-source:'))).toHaveLength(
        loaded ? 1 : 0,
      );
    },
  );

  it.each([
    ['missing version reader', null],
    ['wrong version', (): string => '5.24.1'],
    [
      'throwing version reader',
      (): never => {
        throw new Error('private runtime detail');
      },
    ],
  ] as const)('fails closed on %s before style or metadata access', (_label, version) => {
    const map = createAdapterMap();
    const result = adapt(map, version);

    expect(result).toEqual({ kind: 'rejected', reason: 'RUNTIME_SOURCE_UNSUPPORTED' });
    expect(map.timeline.filter((entry) => entry !== 'get-version')).toEqual([]);
  });

  it('preserves bounded projection reasons without reading source metadata', () => {
    const invalid = createAdapterMap({ style: { version: 8, layers: [] } });
    const oversized = createAdapterMap({
      style: {
        version: 8,
        sources: {},
        layers: Array.from({ length: MAP_THEME_RUNTIME_STYLE_LIMITS.layers + 1 }, (_, index) => ({
          id: `layer-${index}`,
          type: 'background',
        })),
      },
    });

    expect(adapt(invalid)).toEqual({ kind: 'rejected', reason: 'STYLE_PROJECTION_INVALID' });
    expect(adapt(oversized)).toEqual({
      kind: 'rejected',
      reason: 'STYLE_PROJECTION_LIMIT_EXCEEDED',
    });
    expect(invalid.timeline.some((entry) => entry.startsWith('is-loaded:'))).toBe(false);
    expect(oversized.timeline.some((entry) => entry.startsWith('is-loaded:'))).toBe(false);
  });

  it('rejects runtime API failures and invalid present metadata without exposing raw context', () => {
    const getterCalls = { type: 0, metadata: 0 };
    const accessorType = {};
    Object.defineProperty(accessorType, 'type', {
      enumerable: true,
      get() {
        getterCalls.type += 1;
        return 'vector';
      },
    });
    const accessorMetadata = { type: 'vector' };
    Object.defineProperty(accessorMetadata, 'vectorLayerIds', {
      enumerable: true,
      get() {
        getterCalls.metadata += 1;
        return [...SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS];
      },
    });
    const sparse = [...SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS];
    delete sparse[2];
    const withSymbol = [...SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS];
    (withSymbol as unknown as Record<symbol, unknown>)[Symbol('private')] = 'private';
    const cases: Array<readonly [string, boolean | ((sourceId: string) => unknown), unknown]> = [
      ['non-boolean loaded result', () => 'true', completeRuntimeSource()],
      [
        'throwing loaded API',
        () => {
          throw new Error('private loaded detail');
        },
        completeRuntimeSource(),
      ],
      ['missing source', true, undefined],
      ['missing type', true, { vectorLayerIds: [...SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS] }],
      [
        'wrong type',
        true,
        { type: 'raster', vectorLayerIds: [...SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS] },
      ],
      ['accessor type', true, accessorType],
      ['accessor metadata', true, accessorMetadata],
      ['non-array metadata', true, { type: 'vector', vectorLayerIds: 'water' }],
      ['sparse metadata', true, { type: 'vector', vectorLayerIds: sparse }],
      ['non-string metadata', true, { type: 'vector', vectorLayerIds: ['water', 1] }],
      ['duplicate metadata', true, { type: 'vector', vectorLayerIds: ['water', 'water'] }],
      ['symbol metadata', true, { type: 'vector', vectorLayerIds: withSymbol }],
      [
        'oversized metadata',
        true,
        {
          type: 'vector',
          vectorLayerIds: Array.from(
            { length: MAP_THEME_RUNTIME_STYLE_LIMITS.sourceLayersPerCapability + 1 },
            (_, index) => `source-layer-${index}`,
          ),
        },
      ],
    ];

    for (const [_label, loaded, source] of cases) {
      const map = createAdapterMap({
        loaded,
        sources: { [SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID]: source },
      });
      const result = adapt(map);

      expect(result, _label).toEqual({
        kind: 'rejected',
        reason: 'RUNTIME_SOURCE_UNSUPPORTED',
      });
      expect(JSON.stringify(result), _label).not.toMatch(/private|water|source-layer/);
    }

    const throwingSource = createAdapterMap();
    throwingSource.getSource = () => {
      throw new Error('private source detail');
    };
    expect(adapt(throwingSource)).toEqual({
      kind: 'rejected',
      reason: 'RUNTIME_SOURCE_UNSUPPORTED',
    });
    const throwingStyle = createAdapterMap();
    throwingStyle.getStyle = () => {
      throw new Error('private style detail');
    };
    expect(adapt(throwingStyle)).toEqual({
      kind: 'rejected',
      reason: 'RUNTIME_SOURCE_UNSUPPORTED',
    });
    expect(getterCalls).toEqual({ type: 0, metadata: 0 });
  });

  it('projects a deterministic 160-layer fixture while ignoring large unselected context', () => {
    let transportCalls = 0;
    const auxiliarySource = 'syntheticRuntimeAuxiliary';
    const base = createUserApprovedProviderStyle();
    const seedLayers = base.layers as Record<string, unknown>[];
    const style = {
      ...base,
      sources: {
        ...(base.sources as Record<string, unknown>),
        [auxiliarySource]: { type: 'vector' },
      },
      layers: [
        ...seedLayers,
        ...Array.from({ length: 160 - seedLayers.length }, (_, index) => ({
          id: `synthetic-runtime-layer-${index}`,
          type: index % 2 === 0 ? 'fill' : 'line',
          source: SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID,
          'source-layer': index % 2 === 0 ? 'landuse' : 'road',
          metadata: Array.from({ length: 180 }, (_, ignored) => ({ ignored })),
        })),
      ],
      metadata: Array.from({ length: 22_500 }, (_, ignored) => ({ ignored })),
      transport: () => {
        transportCalls += 1;
      },
    };
    const map = createAdapterMap({
      style,
      loaded: (sourceId) => sourceId === SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID,
      sources: {
        [SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID]: completeRuntimeSource(),
        [auxiliarySource]: { type: 'vector' },
      },
    });
    const adapterResult = adapt(map);

    expect(adapterResult).toMatchObject({
      kind: 'ready',
      input: {
        vectorSourceCapabilities: [
          { sourceId: SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID, status: 'COMPLETE' },
          {
            sourceId: auxiliarySource,
            status: 'UNAVAILABLE',
            sourceLayers: [],
          },
        ],
      },
    });

    if (adapterResult.kind !== 'ready') return;

    expect(adapterResult.input.styleProjection.providerLayers).toHaveLength(160);
    expect(adapterResult.input.styleProjection.vectorSources).toHaveLength(2);
    const result = mapMentorDemoUrbanRailwayRuntimeStyleTheme(adapterResult.input);

    expect(result).toMatchObject({
      kind: 'mapped',
      semanticSourceRecipes: {
        subway: { sourceId: SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID, sourceLayer: 'subway' },
      },
      urbanRailwayPresentation: {
        source: { id: 'pinpop-urban-railway-routes-v2', type: 'geojson' },
      },
    });
    expect(result).not.toHaveProperty('railwayPresentation');
    expect(
      (style.layers as Record<string, unknown>[]).some(
        (layer) => layer['source-layer'] === 'subway',
      ),
    ).toBe(false);
    expect(transportCalls).toBe(0);
    expect(map.timeline.filter((entry) => entry === `is-loaded:${auxiliarySource}`)).toHaveLength(
      1,
    );
    expect(map.timeline).not.toContain(`get-source:${auxiliarySource}`);
  });

  it.each(MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS)(
    'fails closed when runtime capability omits required %s',
    (omitted) => {
      const sourceLayers = SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS.filter((entry) => entry !== omitted);
      const result = mappedResult(
        createAdapterMap({
          sources: {
            [SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID]: completeRuntimeSource(sourceLayers),
          },
        }),
      );

      expect(result).toMatchObject({ kind: 'rejected', reason: 'REQUIRED_SOURCE_LAYER_MISSING' });
    },
  );

  it('maps the W8 successor without a Planet railway capability', () => {
    expect(SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS).not.toContain('railway');
    expect(mappedResult(createAdapterMap())).toMatchObject({
      kind: 'mapped',
      semanticSourceRecipes: {
        subway: { sourceId: SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID, sourceLayer: 'subway' },
      },
      urbanRailwayPresentation: {
        source: { id: 'pinpop-urban-railway-routes-v2', type: 'geojson' },
      },
    });
  });

  it('selects exactly one eligible source, ignores auxiliary gaps and keeps pathway optional', () => {
    const auxiliarySource = 'syntheticAuxiliary';
    const twoSourceStyle = styleWithVectorSources([
      SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID,
      auxiliarySource,
    ]);
    const ambiguous = mappedResult(
      createAdapterMap({
        style: twoSourceStyle,
        sources: {
          [SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID]: completeRuntimeSource(),
          [auxiliarySource]: completeRuntimeSource(),
        },
      }),
    );
    const auxiliaryMissingWaterway = mappedResult(
      createAdapterMap({
        style: twoSourceStyle,
        sources: {
          [SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID]: completeRuntimeSource(
            MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS,
          ),
          [auxiliarySource]: completeRuntimeSource(
            MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS.filter(
              (entry) => entry !== 'waterway',
            ),
          ),
        },
      }),
    );
    const auxiliaryUnavailable = mappedResult(
      createAdapterMap({
        style: twoSourceStyle,
        loaded: (sourceId) => sourceId === SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID,
        sources: {
          [SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID]: completeRuntimeSource(),
          [auxiliarySource]: completeRuntimeSource(),
        },
      }),
    );
    const noComplete = mappedResult(createAdapterMap({ loaded: false }));

    expect(ambiguous).toMatchObject({ kind: 'rejected', reason: 'SOURCE_CAPABILITY_AMBIGUOUS' });
    expect(auxiliaryMissingWaterway).toMatchObject({ kind: 'mapped' });
    expect(auxiliaryUnavailable).toMatchObject({ kind: 'mapped' });
    expect(noComplete).toMatchObject({ kind: 'rejected', reason: 'SOURCE_CAPABILITY_MISSING' });

    if (auxiliaryMissingWaterway.kind !== 'mapped') return;

    const road = auxiliaryMissingWaterway.operations.find(
      (operation) => operation.kind === 'theme-recipe' && operation.semanticRole === 'road-network',
    );
    expect(road).toMatchObject({
      sourceId: SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID,
      matchedSourceLayers: ['road'],
    });
  });

  it('accepts suppressible dynamic images and rejects unknown dynamic or literal collisions', () => {
    expect(mappedResult(createAdapterMap())).toMatchObject({ kind: 'mapped' });

    const ready = adapt(createAdapterMap());
    const literalCollisionStyle = createUserApprovedProviderStyle();
    const collisionLayer = (literalCollisionStyle.layers as Record<string, unknown>[]).find(
      (layer) => layer.id === 'provider-poi',
    )!;
    collisionLayer.layout = { 'icon-image': 'pinpop-theme-favorite-acorn-painted-v3' };

    expect(ready.kind).toBe('ready');
    if (ready.kind !== 'ready') return;

    expect(
      mapMentorDemoUrbanRailwayRuntimeStyleTheme({
        ...ready.input,
        styleProjection: {
          ...ready.input.styleProjection,
          providerLayers: [
            {
              id: 'unknown-dynamic',
              type: 'future-layer',
              imageReferences: [{ property: 'icon-image', kind: 'dynamic' }],
            },
          ],
        },
      }),
    ).toMatchObject({ kind: 'rejected', reason: 'DYNAMIC_IMAGE_POLICY_VIOLATION' });
    expect(mappedResult(createAdapterMap({ style: literalCollisionStyle }))).toMatchObject({
      kind: 'rejected',
      reason: 'IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE',
    });
  });
});
