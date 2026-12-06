import {
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
  MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2,
  buildMapTilerStyleUrl,
} from '@pinpop/shared';
import { describe, expect, it, vi } from 'vitest';

vi.mock('expo/fetch', () => ({ fetch: vi.fn() }));

import { fetch as mockedExpoFetch } from 'expo/fetch';
import {
  NATIVE_STYLE_ACCEPT_HEADER,
  NATIVE_STYLE_MAX_UTF8_BYTES,
  NATIVE_STYLE_USER_AGENT,
  guardNativeStyleResources,
  isAllowedNativeStyleContentType,
  isAllowedNativeStyleResourceUrl,
  loadNativeMapVisualStyle,
  utf8ByteLength,
  type NativeStyleFetch,
  type NativeStyleFetchResponse,
} from './native-style-resource';

const API_KEY = 'synthetic-current-attempt-key';
const REQUESTED_URL = buildMapTilerStyleUrl(API_KEY) as string;

function resource(path: string, query = `key=${API_KEY}`): string {
  return `https://api.maptiler.com/${path}?${query}`;
}

function validStyle(): Record<string, unknown> {
  return {
    version: 8,
    sprite: resource('synthetic/sprite'),
    glyphs: resource('synthetic/fonts/{fontstack}/{range}.pbf'),
    sources: {
      'synthetic-vector': {
        type: 'vector',
        url: resource('tiles/v4/tiles.json'),
        tiles: [resource('synthetic/tiles/{z}/{x}/{y}.pbf')],
      },
      'synthetic-auxiliary-vector': {
        type: 'vector',
        tiles: [resource('synthetic/auxiliary/{z}/{x}/{y}.pbf')],
      },
      'synthetic-inline': {
        type: 'geojson',
        data: {
          type: 'FeatureCollection',
          features: [],
        },
      },
    },
    layers: [
      {
        id: 'synthetic-background',
        type: 'background',
        paint: { 'background-opacity': 0.8 },
      },
      {
        id: 'synthetic-water',
        type: 'fill',
        source: 'synthetic-vector',
        'source-layer': 'water',
        filter: ['all', ['==', '$type', 'Polygon'], ['in', 'class', 'pond', 'lake']],
      },
      {
        id: 'synthetic-waterway',
        type: 'line',
        source: 'synthetic-vector',
        'source-layer': 'waterway',
        filter: ['all', ['==', '$type', 'LineString'], ['in', 'class', 'stream', 'river']],
      },
      {
        id: 'synthetic-road',
        type: 'line',
        source: 'synthetic-vector',
        'source-layer': 'road',
        filter: ['all', ['==', '$type', 'LineString'], ['in', 'class', 'secondary', 'primary']],
        paint: { 'line-width': 2 },
      },
      {
        id: 'synthetic-road-area',
        type: 'line',
        source: 'synthetic-vector',
        'source-layer': 'pathway',
        filter: ['all', ['==', '$type', 'LineString'], ['in', 'class', 'pedestrian', 'footway']],
      },
      {
        id: 'synthetic-vegetation',
        type: 'fill',
        source: 'synthetic-vector',
        'source-layer': 'vegetation',
      },
      {
        id: 'synthetic-building',
        type: 'fill',
        source: 'synthetic-vector',
        'source-layer': 'building',
      },
      {
        id: 'synthetic-poi',
        type: 'symbol',
        source: 'synthetic-vector',
        'source-layer': 'poi_culture',
        layout: {
          'text-field': ['get', 'name'],
          'icon-image': { type: 'identity', property: 'icon' },
        },
      },
      {
        id: 'synthetic-transit-symbol',
        type: 'symbol',
        source: 'synthetic-vector',
        'source-layer': 'poi_station',
        layout: { 'text-field': ['get', 'name'] },
      },
      {
        id: 'synthetic-transit-line',
        type: 'line',
        source: 'synthetic-vector',
        'source-layer': 'subway',
        filter: ['all', ['==', '$type', 'LineString'], ['in', 'class', 'rail', 'tram']],
      },
      {
        id: 'synthetic-water-label',
        type: 'symbol',
        source: 'synthetic-vector',
        'source-layer': 'water_label',
        layout: { 'text-field': ['get', 'name'], 'text-size': 12 },
      },
    ],
  };
}

function response(
  body: string = JSON.stringify(validStyle()),
  overrides: Partial<NativeStyleFetchResponse> = {},
): NativeStyleFetchResponse {
  return {
    status: 200,
    url: REQUESTED_URL,
    headers: {
      get: (name) => (name.toLowerCase() === 'content-type' ? 'application/json' : null),
    },
    text: async () => body,
    ...overrides,
  };
}

function transportReturning(
  value: NativeStyleFetchResponse = response(),
): NativeStyleFetch & ReturnType<typeof vi.fn> {
  return vi.fn(async () => value) as NativeStyleFetch & ReturnType<typeof vi.fn>;
}

describe('Native one-fetch Style JSON acquisition (R12-R15 / AC5)', () => {
  it('uses one fixed Shared target and the exact Expo request policy', async () => {
    const transport = transportReturning();
    const controller = new AbortController();
    const result = await loadNativeMapVisualStyle(`  ${API_KEY}  `, controller.signal, transport);

    expect(result.kind).toBe('loaded');
    expect(transport).toHaveBeenCalledTimes(1);
    expect(transport).toHaveBeenCalledWith(REQUESTED_URL, {
      method: 'GET',
      headers: {
        Accept: NATIVE_STYLE_ACCEPT_HEADER,
        'User-Agent': NATIVE_STYLE_USER_AGENT,
      },
      credentials: 'omit',
      redirect: 'error',
      signal: controller.signal,
    });

    const requestHeaders = transport.mock.calls[0]?.[1]?.headers;

    expect(Object.keys(requestHeaders ?? {}).sort()).toEqual(['Accept', 'User-Agent']);
    expect(JSON.stringify(requestHeaders)).not.toMatch(/authorization|cookie|token|secret/i);
  });

  it('patches the synthetic style without exposing transient operations', async () => {
    const result = await loadNativeMapVisualStyle(
      API_KEY,
      new AbortController().signal,
      transportReturning(),
    );

    expect(result.kind).toBe('loaded');

    if (result.kind !== 'loaded') {
      return;
    }

    expect(result).not.toHaveProperty('operations');
    expect(result).not.toHaveProperty('patchedLayerCount');
    expect(
      result.style.layers.find((layer) => layer.id === 'synthetic-background')?.layout,
    ).toEqual({ visibility: 'none' });
    expect(
      result.style.layers.find((layer) => layer.id === 'pinpop-theme-background-pattern')?.paint,
    ).toMatchObject({
      'background-pattern': MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.background.patternAssetId,
    });
    expect(
      result.style.layers.find((layer) => layer.id === 'pinpop-theme-road-ground-primary-pattern')
        ?.paint,
    ).toMatchObject({
      'line-pattern': 'pinpop-v3-road-carriageway-honey-clay-01',
    });
    expect(
      result.style.layers.find((layer) => layer.id === 'pinpop-theme-subway-station')?.layout,
    ).toMatchObject({
      'icon-image': 'pinpop-theme-subway-station-acorn-gateway-s3-v1',
      'text-field': [
        'coalesce',
        ['get', 'name:ko'],
        ['get', 'name_ko'],
        ['get', 'name'],
        ['get', 'name_en'],
        '',
      ],
    });
    const contextualLabels = result.style.layers.filter((layer) =>
      layer.id.startsWith('pinpop-place-label-'),
    );
    expect(contextualLabels).toHaveLength(15);
    const stationIndex = result.style.layers.findIndex(
      (layer) => layer.id === 'pinpop-theme-subway-station',
    );
    expect(result.style.layers[stationIndex - 1]?.id).toBe('pinpop-place-label-poi_food');
    expect(
      contextualLabels.every((layer) => result.style.layers.indexOf(layer) < stationIndex),
    ).toBe(true);
    expect(
      contextualLabels.every((layer) => layer.source === result.style.layers[stationIndex]?.source),
    ).toBe(true);
    const railwayIds = result.style.layers
      .filter((layer) => layer.id.startsWith('pinpop-theme-railway-'))
      .map((layer) => layer.id);
    expect(railwayIds).toEqual([
      'pinpop-theme-railway-shadow',
      'pinpop-theme-railway-casing',
      'pinpop-theme-railway-route-color',
      'pinpop-theme-railway-track',
    ]);
    expect(
      result.style.layers.findIndex((layer) => layer.id === 'pinpop-theme-railway-track') + 1,
    ).toBe(result.style.layers.findIndex((layer) => layer.id === 'pinpop-theme-subway-shadow'));
    const { id: supplementSourceId, ...supplementSource } =
      MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2.source;
    const themedSources = result.style.sources as Record<string, unknown>;
    expect(Object.keys(themedSources).filter((id) => id === supplementSourceId)).toEqual([
      supplementSourceId,
    ]);
    expect(themedSources[supplementSourceId]).toEqual(supplementSource);
    const railwayRouteColour = result.style.layers.find(
      (layer) => layer.id === 'pinpop-theme-railway-route-color',
    );
    expect(railwayRouteColour).not.toHaveProperty('source-layer');
    expect(railwayRouteColour?.source).toBe(supplementSourceId);
    expect((railwayRouteColour?.layout as Record<string, unknown>)['line-sort-key']).toEqual([
      'get',
      'priority',
    ]);
    expect((railwayRouteColour?.paint as Record<string, unknown>)['line-color']).toEqual([
      'get',
      'colour',
    ]);
    expect(result.activeAssets.map((asset) => asset.logicalId).sort()).toEqual(
      MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets
        .filter((asset) => asset.role !== 'favorite-marker')
        .map((asset) => asset.logicalId)
        .sort(),
    );
    expect(result.style.layers.find((layer) => layer.id === 'synthetic-water-label')).toMatchObject(
      {
        layout: { 'text-field': ['get', 'name'], 'text-size': 12, visibility: 'none' },
      },
    );
  });

  it.each([
    [
      'provider namespace image reference',
      (style: Record<string, unknown>) => {
        const water = (style.layers as Record<string, unknown>[]).find(
          (layer) => layer.id === 'synthetic-water',
        );
        water!.paint = { 'fill-pattern': 'pinpop-theme-provider-collision' };
      },
      { kind: 'failed', compatibilityReason: 'IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE' },
    ],
    [
      'dynamic provider image expression',
      (style: Record<string, unknown>) => {
        (style.layers as Record<string, unknown>[]).push({
          id: 'synthetic-unsupported-dynamic',
          type: 'custom',
          layout: { 'icon-image': ['get', 'provider_icon'] },
        });
      },
      { kind: 'failed', compatibilityReason: 'DYNAMIC_IMAGE_POLICY_VIOLATION' },
    ],
    [
      'insufficient core coverage',
      (style: Record<string, unknown>) => {
        style.layers = (style.layers as Record<string, unknown>[]).filter(
          (layer) => layer.id !== 'synthetic-transit-symbol',
        );
      },
      { kind: 'failed', compatibilityReason: 'REQUIRED_SOURCE_LAYER_MISSING' },
    ],
    [
      'probe source namespace collision',
      (style: Record<string, unknown>) => {
        (style.sources as Record<string, unknown>)['pinpop-native-v3-image-probe'] = {
          type: 'geojson',
          data: { type: 'FeatureCollection', features: [] },
        };
      },
      { kind: 'failed', compatibilityReason: 'IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE' },
    ],
    [
      'urban railway source namespace collision',
      (style: Record<string, unknown>) => {
        (style.sources as Record<string, unknown>)[
          MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2.source.id
        ] = {
          type: 'geojson',
          data: { type: 'FeatureCollection', features: [] },
        };
      },
      { kind: 'failed', compatibilityReason: 'THEME_APPLICATION_FAILED' },
    ],
    [
      'probe layer namespace collision',
      (style: Record<string, unknown>) => {
        (style.layers as Record<string, unknown>[]).push({
          id: 'pinpop-native-v3-image-probe-0',
          type: 'circle',
          source: 'synthetic-inline',
        });
      },
      { kind: 'failed', compatibilityReason: 'IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE' },
    ],
  ] as const)('rejects %s before object mount', async (_label, mutate, expected) => {
    const style = validStyle();
    mutate(style);

    const result = await loadNativeMapVisualStyle(
      API_KEY,
      new AbortController().signal,
      transportReturning(response(JSON.stringify(style))),
    );

    expect(result).toEqual(expected);
  });

  it.each([
    ['transport rejection', async () => Promise.reject(new Error('synthetic')), { kind: 'failed' }],
    ['HTTP mismatch', async () => response(undefined, { status: 204 }), { kind: 'failed' }],
    [
      'final URL mismatch',
      async () => response(undefined, { url: `${REQUESTED_URL}&extra=1` }),
      { kind: 'failed' },
    ],
    [
      'missing Content-Type',
      async () => response(undefined, { headers: { get: () => null } }),
      { kind: 'failed' },
    ],
    ['invalid JSON', async () => response('{'), { kind: 'failed' }],
    [
      'patch rejection',
      async () => response(JSON.stringify({ version: 8, sources: {}, layers: [] })),
      { kind: 'failed', compatibilityReason: 'SOURCE_CAPABILITY_MISSING' },
    ],
    [
      'resource rejection',
      async () =>
        response(
          JSON.stringify({
            ...validStyle(),
            glyphs: 'https://unknown.invalid/fonts/{fontstack}/{range}.pbf',
          }),
        ),
      { kind: 'failed' },
    ],
  ] as const)(
    'fails closed on %s with no automatic retry',
    async (_label, createResponse, expected) => {
      const transport = vi.fn(createResponse) as NativeStyleFetch & ReturnType<typeof vi.fn>;
      const result = await loadNativeMapVisualStyle(
        API_KEY,
        new AbortController().signal,
        transport,
      );

      expect(result).toEqual(expected);
      expect(transport).toHaveBeenCalledTimes(1);
    },
  );

  it('checks the post-read UTF-8 byte cap before JSON parse', async () => {
    const oversized = '한'.repeat(Math.floor(NATIVE_STYLE_MAX_UTF8_BYTES / 3) + 1);
    const result = await loadNativeMapVisualStyle(
      API_KEY,
      new AbortController().signal,
      transportReturning(response(oversized)),
    );

    expect(utf8ByteLength(oversized)).toBeGreaterThan(NATIVE_STYLE_MAX_UTF8_BYTES);
    expect(result).toEqual({ kind: 'failed' });
  });

  it('keeps the production Expo transport at zero calls in standard verification', () => {
    expect(mockedExpoFetch).not.toHaveBeenCalled();
  });
});

describe('Native exact JSON media allowlist (R12 / AC5)', () => {
  it.each([
    'application/json',
    'APPLICATION/JSON',
    ' application/json ',
    '\tapplication/json\t',
    'application/json;charset=utf-8',
    'application/json ; charset = UTF-8',
    'application/json; charset="utf-8"',
  ])('accepts %j', (value) => {
    expect(isAllowedNativeStyleContentType(value)).toBe(true);
  });

  it.each([
    null,
    '',
    ' \t ',
    'application/geo+json',
    'text/json',
    'application/json; charset=latin1',
    'application/json; profile=x',
    'application/json; charset=utf-8; charset=utf-8',
    'application/json, application/json',
    'application/json\n',
    'application/json\u0000',
    'application/json\u007f',
  ])('rejects %j', (value) => {
    expect(isAllowedNativeStyleContentType(value)).toBe(false);
  });
});

describe('Native raw resource URL parser (R14 / AC5)', () => {
  it.each([
    ['no query', 'https://api.maptiler.com/resource'],
    ['explicit 443', 'https://api.maptiler.com:443/resource'],
    ['case-insensitive host', 'https://API.MAPTILER.COM/resource'],
    ['path @', 'https://api.maptiler.com/a@b/resource'],
    ['query @', 'https://api.maptiler.com/resource?name=a@b'],
    ['empty name/value pair', 'https://api.maptiler.com/resource?='],
    ['name without equals', 'https://api.maptiler.com/resource?name'],
    ['name with empty value', 'https://api.maptiler.com/resource?name='],
    ['encoded key name', `https://api.maptiler.com/resource?%6b%65%79=${API_KEY}`],
    ['template path', resource('tiles/{z}/{x}/{y}.pbf')],
  ])('accepts %s without normalizing it', (_label, value) => {
    expect(isAllowedNativeStyleResourceUrl(value, API_KEY)).toBe(true);
  });

  it.each([
    ['uppercase scheme', 'HTTPS://api.maptiler.com/resource'],
    ['http', 'http://api.maptiler.com/resource'],
    ['space', 'https://api.maptiler.com/a b'],
    ['control', 'https://api.maptiler.com/a\u001fb'],
    ['DEL', 'https://api.maptiler.com/a\u007fb'],
    ['backslash', 'https://api.maptiler.com/a\\b'],
    ['fragment', 'https://api.maptiler.com/a#b'],
    ['authority userinfo', 'https://user@api.maptiler.com/resource'],
    ['trailing-dot host', 'https://api.maptiler.com./resource'],
    ['percent host', 'https://api%2emaptiler.com/resource'],
    ['IPv4', 'https://127.0.0.1/resource'],
    ['IPv6', 'https://[::1]/resource'],
    ['unknown host', 'https://example.com/resource'],
    ['default port spelling', 'https://api.maptiler.com:0443/resource'],
    ['nondefault port', 'https://api.maptiler.com:8443/resource'],
    ['missing path', 'https://api.maptiler.com'],
    ['bare query', 'https://api.maptiler.com/resource?'],
    ['leading ampersand', 'https://api.maptiler.com/resource?&name=x'],
    ['trailing ampersand', 'https://api.maptiler.com/resource?name=x&'],
    ['consecutive ampersand', 'https://api.maptiler.com/resource?name=x&&other=y'],
    ['malformed name escape', 'https://api.maptiler.com/resource?%zz=x'],
    ['malformed value escape', 'https://api.maptiler.com/resource?name=%zz'],
    ['duplicate key', resource('resource', `key=${API_KEY}&key=${API_KEY}`)],
    ['mismatched key', resource('resource', 'key=other')],
  ])('rejects %s', (_label, value) => {
    expect(isAllowedNativeStyleResourceUrl(value, API_KEY)).toBe(false);
  });

  it('decodes plus as space only for query comparison', () => {
    expect(isAllowedNativeStyleResourceUrl('https://api.maptiler.com/r?key=a+b', 'a b')).toBe(true);
    expect(isAllowedNativeStyleResourceUrl('https://api.maptiler.com/r?key=a+b', 'a+b')).toBe(
      false,
    );
  });
});

describe('Native direct Style JSON resource guard (R14 / AC5)', () => {
  it('returns the exact guarded object reference', () => {
    const style = validStyle() as never;

    expect(guardNativeStyleResources(style, API_KEY)).toBe(style);
  });

  it.each([
    [
      'sprite string',
      (style: Record<string, unknown>): void => {
        style.sprite = 'https://bad.invalid/x';
      },
    ],
    [
      'sprite array',
      (style: Record<string, unknown>): void => {
        style.sprite = [{ url: 'https://bad.invalid/x' }];
      },
    ],
    [
      'glyphs',
      (style: Record<string, unknown>): void => {
        style.glyphs = 'https://bad.invalid/x';
      },
    ],
    [
      'source url',
      (style: Record<string, unknown>): void => {
        (style.sources as Record<string, Record<string, unknown>>)['synthetic-vector']!.url =
          'https://bad.invalid/x';
      },
    ],
    [
      'source tiles',
      (style: Record<string, unknown>): void => {
        (style.sources as Record<string, Record<string, unknown>>)['synthetic-vector']!.tiles = [
          'https://bad.invalid/x',
        ];
      },
    ],
    [
      'source string data',
      (style: Record<string, unknown>): void => {
        (style.sources as Record<string, unknown>)['synthetic-inline'] = {
          type: 'geojson',
          data: 'https://bad.invalid/x',
        };
      },
    ],
  ] as const)('rejects an invalid %s location', (_label, mutate) => {
    const style = validStyle();
    mutate(style);

    expect(guardNativeStyleResources(style as never, API_KEY)).toBeNull();
  });

  it('rejects top-level font-faces and video sources', () => {
    const fontFaces = { ...validStyle(), 'font-faces': [] };
    const video = validStyle();
    (video.sources as Record<string, unknown>)['synthetic-video'] = {
      type: 'video',
      urls: [resource('video.mp4')],
    };

    expect(guardNativeStyleResources(fontFaces as never, API_KEY)).toBeNull();
    expect(guardNativeStyleResources(video as never, API_KEY)).toBeNull();
  });

  it.each([
    ['sprite', 42],
    ['glyphs', []],
    ['sources', []],
  ])('rejects invalid %s field shape', (key, value) => {
    expect(
      guardNativeStyleResources({ ...validStyle(), [key]: value } as never, API_KEY),
    ).toBeNull();
  });

  it('preserves inert prototype-named own data without polluting prototypes', async () => {
    const payload = JSON.parse(JSON.stringify(validStyle())) as Record<string, unknown>;
    const payloadSources = payload.sources as Record<string, unknown>;
    const payloadLayers = payload.layers as Record<string, unknown>[];

    Object.defineProperty(payload, '__proto__', {
      value: { polluted: true },
      enumerable: true,
    });
    Object.defineProperty(payloadSources, '__proto__', {
      value: {
        type: 'geojson',
        data: { type: 'FeatureCollection', features: [] },
      },
      enumerable: true,
    });
    Object.defineProperty(payloadSources, 'constructor', {
      value: {
        type: 'geojson',
        data: { prototype: { safe: true } },
      },
      enumerable: true,
    });
    Object.defineProperty(payloadLayers[0]!, '__proto__', {
      value: { polluted: true },
      enumerable: true,
    });
    Object.defineProperty(payload, 'constructor', {
      value: { prototype: { polluted: true } },
      enumerable: true,
    });
    const result = await loadNativeMapVisualStyle(
      API_KEY,
      new AbortController().signal,
      transportReturning(response(JSON.stringify(payload))),
    );

    expect(result.kind).toBe('loaded');
    expect(({} as { polluted?: boolean }).polluted).toBeUndefined();

    if (result.kind === 'loaded') {
      expect(Object.prototype.hasOwnProperty.call(result.style, '__proto__')).toBe(true);
      expect(
        Object.prototype.hasOwnProperty.call(result.style.sources as object, '__proto__'),
      ).toBe(true);
    }
  });
});
