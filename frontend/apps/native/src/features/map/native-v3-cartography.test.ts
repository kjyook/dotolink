import { createHash } from 'node:crypto';
import { readFileSync, readdirSync, statSync } from 'node:fs';
import {
  PINPOP_V3_CARTOGRAPHY_MANIFEST,
  type MapVisualStyleDocument,
  type PinpopV3CartographyAsset,
  type PinpopV3CartographyThemeOperation,
} from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

import {
  NATIVE_V3_CARTOGRAPHY_ASSET_REGISTRY,
  createNativeV3CartographyImages,
  selectNativeV3CartographyAssets,
} from './native-v3-cartography-assets';
import {
  NATIVE_V3_COLLISION_PROBE_SOURCE_ID,
  NATIVE_V3_SYMBOL_SCALE,
  applyNativeV3CartographyOperations,
  createNativeV3CartographyLayerStyle,
  hasAvailableNativeV3ProbeNamespace,
  nativeV3ProbeLayerId,
} from './native-v3-cartography-style';
import {
  classifyNativeV3MissingImage,
  createNativeV3CollisionProbe,
  recordNativeV3MissingImage,
} from './native-v3-collision-probe';
import {
  MAPLIBRE_NATIVE_DEFAULT_STYLE_URL,
  NATIVE_V3_DEFAULT_STYLE_REDIRECT_ID,
  NATIVE_V3_EMPTY_STYLE_DATA_URL,
  beginNativeV3DefaultStyleRedirect,
  beginNativeV3ZeroNetworkSession,
} from './native-v3-network-session';

const SHARED_ASSET_DIRECTORY = new URL(
  '../../../../../packages/shared/src/map/cartography-assets/v3/',
  import.meta.url,
);
const WEB_ASSET_DIRECTORY = new URL(
  '../../../../web/public/pinpop-cartography/v3/',
  import.meta.url,
);
const NATIVE_ASSET_DIRECTORY = new URL('../../../assets/pinpop-cartography/v3/', import.meta.url);

function assetUrl(directory: URL, filename: string): URL {
  return new URL(filename, directory);
}

function sha256(bytes: Uint8Array): string {
  return createHash('sha256').update(bytes).digest('hex');
}

function pngDimensions(bytes: Uint8Array): { readonly width: number; readonly height: number } {
  expect(Array.from(bytes.subarray(0, 8))).toEqual([137, 80, 78, 71, 13, 10, 26, 10]);
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);

  return {
    width: view.getUint32(16),
    height: view.getUint32(20),
  };
}

function bytesEqual(left: Uint8Array, right: Uint8Array): boolean {
  return (
    left.byteLength === right.byteLength && left.every((value, index) => value === right[index])
  );
}

function isPowerOfTwo(value: number): boolean {
  return value > 0 && (value & (value - 1)) === 0;
}

function operation(
  layerId: string,
  property: PinpopV3CartographyThemeOperation['property'],
  assetId: string,
): PinpopV3CartographyThemeOperation {
  return {
    layerId,
    semanticRole:
      property === 'background-pattern'
        ? 'surface-background'
        : property === 'fill-pattern'
          ? 'water-area'
          : property === 'line-pattern'
            ? 'road-line'
            : 'poi-symbol',
    property,
    assetId,
  };
}

function syntheticStyle(): MapVisualStyleDocument {
  return {
    version: 8,
    sources: {
      synthetic: { type: 'geojson', data: { type: 'FeatureCollection', features: [] } },
    },
    metadata: { retained: true },
    layers: [
      {
        id: 'background',
        type: 'background',
        paint: { 'background-opacity': 0.7 },
      },
      {
        id: 'water',
        type: 'fill',
        source: 'synthetic',
        paint: { 'fill-opacity': 0.8 },
      },
      {
        id: 'road',
        type: 'line',
        source: 'synthetic',
        paint: { 'line-width': 4 },
      },
      {
        id: 'poi',
        type: 'symbol',
        source: 'synthetic',
        layout: {
          'text-field': ['get', 'name'],
          'icon-size': ['interpolate', ['linear'], ['zoom'], 10, 0.2, 16, 0.4],
        },
      },
      {
        id: 'provider-label',
        type: 'symbol',
        source: 'synthetic',
        layout: { 'text-field': ['get', 'name'], 'text-size': 12 },
      },
    ],
  };
}

describe('Native V3 bundled asset registry', () => {
  it('keeps the Native inventory byte-identical to Shared and Web', () => {
    const expectedFilenames = PINPOP_V3_CARTOGRAPHY_MANIFEST.assets
      .map((asset) => asset.filename)
      .sort();
    const expectedFilenameSet = new Set<string>(expectedFilenames);

    expect(
      readdirSync(NATIVE_ASSET_DIRECTORY)
        .filter((filename) => expectedFilenameSet.has(filename))
        .sort(),
    ).toEqual(expectedFilenames);
    expect(NATIVE_V3_CARTOGRAPHY_ASSET_REGISTRY).toHaveLength(expectedFilenames.length);

    for (const asset of PINPOP_V3_CARTOGRAPHY_MANIFEST.assets) {
      const shared = readFileSync(assetUrl(SHARED_ASSET_DIRECTORY, asset.filename));
      const web = readFileSync(assetUrl(WEB_ASSET_DIRECTORY, asset.filename));
      const native = readFileSync(assetUrl(NATIVE_ASSET_DIRECTORY, asset.filename));
      const dimensions = pngDimensions(native);

      expect(bytesEqual(native, shared)).toBe(true);
      expect(bytesEqual(native, web)).toBe(true);
      expect(statSync(assetUrl(NATIVE_ASSET_DIRECTORY, asset.filename)).size).toBe(
        asset.encodedBytes,
      );
      expect(sha256(native)).toBe(asset.sha256);
      expect(dimensions).toEqual({ width: asset.width, height: asset.height });
      expect(dimensions.width).toBe(dimensions.height);
      expect(isPowerOfTwo(dimensions.width)).toBe(true);
      expect(dimensions.width).toBeLessThanOrEqual(512);
    }
  });

  it('selects only a distinct manifest-matching subset', () => {
    const subset = PINPOP_V3_CARTOGRAPHY_MANIFEST.assets.slice(0, 2);
    const selected = selectNativeV3CartographyAssets(subset);

    expect(selected.kind).toBe('resolved');

    if (selected.kind !== 'resolved') {
      return;
    }

    expect(selected.entries.map((entry) => entry.logicalId)).toEqual(
      subset.map((asset) => asset.logicalId),
    );
    expect(Object.keys(createNativeV3CartographyImages(selected.entries))).toEqual(
      subset.map((asset) => asset.logicalId),
    );
    expect(
      selectNativeV3CartographyAssets([subset[0]!, subset[0]!] as PinpopV3CartographyAsset[]),
    ).toEqual({ kind: 'rejected' });
    expect(
      selectNativeV3CartographyAssets([
        { ...subset[0]!, sha256: '0'.repeat(64) },
      ] as PinpopV3CartographyAsset[]),
    ).toEqual({ kind: 'rejected' });
  });
});

describe('Native V3 semantic operation interpreter', () => {
  it('patches only selected image properties and preserves provider labels/data', () => {
    const style = syntheticStyle();
    const originalSnapshot = JSON.stringify(style);
    const operations = [
      operation('background', 'background-pattern', 'pinpop-v3-surface'),
      operation('water', 'fill-pattern', 'pinpop-v3-water'),
      operation('road', 'line-pattern', 'pinpop-v3-road'),
      operation('poi', 'icon-image', 'pinpop-v3-poi'),
    ];
    const result = applyNativeV3CartographyOperations(style, operations);

    expect(result.kind).toBe('applied');
    expect(JSON.stringify(style)).toBe(originalSnapshot);

    if (result.kind !== 'applied') {
      return;
    }

    expect(result.style).not.toBe(style);
    expect(result.style.metadata).toBe(style.metadata);
    expect(result.style.layers.find((layer) => layer.id === 'background')?.paint).toEqual({
      'background-opacity': 0.7,
      'background-pattern': 'pinpop-v3-surface',
    });
    expect(result.style.layers.find((layer) => layer.id === 'water')?.paint).toEqual({
      'fill-opacity': 0.8,
      'fill-pattern': 'pinpop-v3-water',
    });
    expect(result.style.layers.find((layer) => layer.id === 'road')?.paint).toEqual({
      'line-width': 4,
      'line-pattern': 'pinpop-v3-road',
    });
    expect(result.style.layers.find((layer) => layer.id === 'poi')?.layout).toEqual({
      'text-field': ['get', 'name'],
      'icon-image': 'pinpop-v3-poi',
      'icon-size': NATIVE_V3_SYMBOL_SCALE,
    });
    expect(result.style.layers.find((layer) => layer.id === 'provider-label')).toBe(
      style.layers.find((layer) => layer.id === 'provider-label'),
    );
  });

  it('rejects missing targets, duplicate properties and wrong layer kinds', () => {
    const style = syntheticStyle();

    expect(
      applyNativeV3CartographyOperations(style, [
        operation('missing', 'fill-pattern', 'pinpop-v3-water'),
      ]),
    ).toEqual({ kind: 'rejected' });
    expect(
      applyNativeV3CartographyOperations(style, [
        operation('water', 'fill-pattern', 'pinpop-v3-water-a'),
        operation('water', 'fill-pattern', 'pinpop-v3-water-b'),
      ]),
    ).toEqual({ kind: 'rejected' });
    expect(
      applyNativeV3CartographyOperations(style, [
        operation('road', 'fill-pattern', 'pinpop-v3-water'),
      ]),
    ).toEqual({ kind: 'rejected' });
  });

  it('uses the same style-spec property interpreter for preview layers', () => {
    expect(
      createNativeV3CartographyLayerStyle({
        property: 'line-pattern',
        assetId: 'pinpop-v3-road',
      }),
    ).toEqual({ paint: { 'line-pattern': 'pinpop-v3-road' } });
    expect(
      createNativeV3CartographyLayerStyle({
        property: 'icon-image',
        assetId: 'pinpop-v3-poi',
      }),
    ).toEqual({
      layout: { 'icon-image': 'pinpop-v3-poi', 'icon-size': NATIVE_V3_SYMBOL_SCALE },
    });
  });

  it('rejects provider source/layer IDs that shadow the local collision probe', () => {
    const style = syntheticStyle();

    expect(hasAvailableNativeV3ProbeNamespace(style, 2)).toBe(true);
    expect(
      hasAvailableNativeV3ProbeNamespace(
        {
          ...style,
          sources: {
            ...(style.sources as Record<string, unknown>),
            [NATIVE_V3_COLLISION_PROBE_SOURCE_ID]: {},
          },
        },
        2,
      ),
    ).toBe(false);
    expect(
      hasAvailableNativeV3ProbeNamespace(
        {
          ...style,
          layers: [...style.layers, { id: nativeV3ProbeLayerId(1), type: 'symbol' }],
        },
        2,
      ),
    ).toBe(false);
  });
});

describe('Native V3 supported-API collision probe', () => {
  const ids = ['pinpop-v3-water', 'pinpop-v3-road', 'pinpop-v3-poi'] as const;
  const registrationId = 'pinpop-v3-registration-7';

  it('passes only after every active ID receives a positive missing signal', () => {
    let state = createNativeV3CollisionProbe(ids, ids);

    state = recordNativeV3MissingImage(state, ids[1]);
    state = recordNativeV3MissingImage(state, ids[1]);
    expect(state).toMatchObject({ kind: 'probing', confirmedMissingIds: [ids[1]] });

    state = recordNativeV3MissingImage(state, ids[0]);
    expect(state.kind).toBe('probing');

    state = recordNativeV3MissingImage(state, ids[2]);
    expect(state).toEqual({ kind: 'passed', expectedIds: ids });
  });

  it('leaves a colliding ID pending for the existing attempt timeout', () => {
    let state = createNativeV3CollisionProbe(ids, ids);

    state = recordNativeV3MissingImage(state, ids[0]);
    state = recordNativeV3MissingImage(state, ids[2]);

    expect(state).toEqual({
      kind: 'probing',
      expectedIds: ids,
      confirmedMissingIds: [ids[0], ids[2]],
    });
  });

  it('ignores unrelated provider misses before and after the probe passes', () => {
    const probing = createNativeV3CollisionProbe(ids, ids);
    expect(recordNativeV3MissingImage(probing, 'provider-missing-icon')).toBe(probing);

    let passed = probing;
    for (const id of ids) {
      passed = recordNativeV3MissingImage(passed, id);
    }
    expect(passed.kind).toBe('passed');
    expect(recordNativeV3MissingImage(passed, 'provider-late-pan-icon')).toBe(passed);
    expect(recordNativeV3MissingImage(passed, ids[0])).toBe(passed);
  });

  it('keeps a batched terminal duplicate owned by the probe phase', () => {
    let state = createNativeV3CollisionProbe(ids, ids);

    for (const id of ids) {
      expect(classifyNativeV3MissingImage(null, registrationId, ids, id)).toBe('record-probe');
      state = recordNativeV3MissingImage(state, id);
    }

    expect(state.kind).toBe('passed');
    expect(classifyNativeV3MissingImage(null, registrationId, ids, ids[2])).toBe('record-probe');
    expect(recordNativeV3MissingImage(state, ids[2])).toBe(state);
  });

  it('fails only a current committed active batch missing an expected ID', () => {
    expect(classifyNativeV3MissingImage(registrationId, registrationId, ids, ids[0])).toBe(
      'fail-active',
    );
    expect(
      classifyNativeV3MissingImage(registrationId, 'pinpop-v3-registration-8', ids, ids[0]),
    ).toBe('ignore');
    expect(classifyNativeV3MissingImage(registrationId, null, ids, ids[0])).toBe('ignore');
    expect(classifyNativeV3MissingImage(registrationId, registrationId, ids, 'provider-icon')).toBe(
      'ignore',
    );
  });

  it('fails closed on an invalid probe inventory', () => {
    expect(createNativeV3CollisionProbe([], ids)).toEqual({ kind: 'failed' });
    expect(createNativeV3CollisionProbe([ids[0], ids[0]], ids)).toEqual({ kind: 'failed' });
    expect(createNativeV3CollisionProbe(['pinpop-theme-unregistered'], ids)).toEqual({
      kind: 'failed',
    });
  });
});

describe('Native V3 zero-network preview session', () => {
  it('redirects only MapLibre native default style to an inline empty style', () => {
    const additions: Record<string, unknown>[] = [];
    const removals: string[] = [];
    const result = beginNativeV3DefaultStyleRedirect({
      addUrlTransform: (options) => {
        additions.push(options);
        return options.id;
      },
      removeUrlTransform: (id) => removals.push(id),
    });

    expect(result.kind).toBe('started');
    expect(additions).toEqual([
      {
        id: NATIVE_V3_DEFAULT_STYLE_REDIRECT_ID,
        match: '^https://demotiles\\.maplibre\\.org/style\\.json$',
        find: '^https://demotiles\\.maplibre\\.org/style\\.json$',
        replace: NATIVE_V3_EMPTY_STYLE_DATA_URL,
      },
    ]);
    expect(MAPLIBRE_NATIVE_DEFAULT_STYLE_URL).toBe('https://demotiles.maplibre.org/style.json');

    if (result.kind !== 'started') {
      return;
    }

    result.session.release();
    result.session.release();
    expect(removals).toEqual([NATIVE_V3_DEFAULT_STYLE_REDIRECT_ID]);
  });

  it('disables the native resource loader before mount and restores it once', () => {
    const connectivity: boolean[] = [];
    const result = beginNativeV3ZeroNetworkSession({
      setConnected: (connected) => connectivity.push(connected),
    });

    expect(result.kind).toBe('started');
    expect(connectivity).toEqual([false]);

    if (result.kind !== 'started') {
      return;
    }

    result.session.release();
    result.session.release();
    expect(connectivity).toEqual([false, true]);
  });

  it('does not start when the native resource loader rejects offline mode', () => {
    expect(
      beginNativeV3ZeroNetworkSession({
        setConnected: () => {
          throw new Error('sanitized test failure');
        },
      }),
    ).toEqual({ kind: 'rejected' });
  });
});
