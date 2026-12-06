import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';

import {
  MENTOR_DEMO_MAP_OVERLAY_PLACEMENT,
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
  MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2,
  type MapThemeCompatibilityReason,
} from '@pinpop/shared';
import type { Map as MapLibreMap } from 'maplibre-gl';
import { describe, expect, it } from 'vitest';

import type { WebProviderRendererFailure } from './provider-map-model';
import {
  attachProviderRenderer,
  reportProviderBootstrapFailure,
  type ProviderRendererActivation,
  type ProviderRendererMap,
} from './provider-renderer';
import {
  createUserApprovedProviderStyle,
  providerLayerIds,
  SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS,
  SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID,
} from './provider-test-fixture';
import type { ProviderThemeLayer } from './provider-theme-plan';
import { SAVED_PLACE_MARKER_ASSET, SAVED_PLACE_MARKER_ASSETS } from './saved-place-marker-asset';
import { WEB_V3_CARTOGRAPHY_ASSET_REGISTRY } from './web-v3-cartography-assets';

const RENDERER_ASSETS = WEB_V3_CARTOGRAPHY_ASSET_REGISTRY.flatMap((entry) =>
  entry.role === 'favorite-marker' ? SAVED_PLACE_MARKER_ASSETS : [entry],
);

const SYNTHETIC_IMAGE = {} as Awaited<ReturnType<ProviderRendererMap['loadImage']>>['data'];

interface FakeMapOptions {
  readonly style?: unknown;
  readonly existingImages?: readonly string[];
  readonly existingSourceIds?: readonly string[];
  readonly sourceLoaded?: unknown;
  readonly runtimeSource?: unknown;
  readonly loadFailureRole?: string | null;
  readonly lateCollisionRole?: string | null;
  readonly addFailureRole?: string | null;
  readonly addErrorEventRole?: string | null;
  readonly addErrorEventRegistersImage?: boolean;
  readonly addLayerFailureId?: string | null;
  readonly addSourceFailure?: boolean;
  readonly suppressFailureId?: string | null;
  readonly emitErrorFromSourceLoad?: boolean;
  readonly emitErrorFromSuppressionId?: string | null;
  readonly mutateBeforeAddFailure?: boolean;
}

function createFakeMap({
  style = createUserApprovedProviderStyle(),
  existingImages = [],
  existingSourceIds = [],
  sourceLoaded = true,
  runtimeSource = {
    type: 'vector',
    vectorLayerIds: [...SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS],
  },
  loadFailureRole = null,
  lateCollisionRole = null,
  addFailureRole = null,
  addErrorEventRole = null,
  addErrorEventRegistersImage = false,
  addLayerFailureId = null,
  addSourceFailure = false,
  suppressFailureId = null,
  emitErrorFromSourceLoad = false,
  emitErrorFromSuppressionId = null,
  mutateBeforeAddFailure = false,
}: FakeMapOptions = {}) {
  const listeners = new Map<string, Array<() => void>>();
  const images = new Set(existingImages);
  const sources = new Map<string, unknown>(
    existingSourceIds.map((sourceId) => [sourceId, { type: 'geojson' }]),
  );
  const layers = new Map<string, ProviderThemeLayer>();
  const timeline: string[] = [];
  const imageOptions = new Map<string, unknown>();
  const suppressions: Array<{ layerId: string; value: unknown }> = [];
  const loadedUrls: string[] = [];
  const removedImages: string[] = [];
  const removedLayers: string[] = [];
  const removedSources: string[] = [];
  const layerOrder: string[] = [];
  let removeCount = 0;

  return {
    timeline,
    imageOptions,
    suppressions,
    loadedUrls,
    removedImages,
    removedLayers,
    removedSources,
    layerOrder,
    sources,
    layers,
    get removeCount() {
      return removeCount;
    },
    on(type: 'load' | 'error', listener: () => void) {
      listeners.set(type, [...(listeners.get(type) ?? []), listener]);
      return this;
    },
    listenerCount(type: string) {
      return listeners.get(type)?.length ?? 0;
    },
    emit(type: 'load' | 'error') {
      for (const listener of listeners.get(type) ?? []) listener();
    },
    getStyle() {
      timeline.push('get-style');
      return style;
    },
    isSourceLoaded(sourceId: string) {
      timeline.push(`is-loaded:${sourceId}`);
      if (emitErrorFromSourceLoad) {
        for (const listener of listeners.get('error') ?? []) listener();
      }
      if (sourceLoaded instanceof Error) throw sourceLoaded;
      return sourceLoaded as boolean;
    },
    getSource(sourceId: string) {
      timeline.push(`get-source:${sourceId}`);
      if (sourceId === SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID) {
        if (runtimeSource instanceof Error) throw runtimeSource;
        return runtimeSource;
      }
      return sources.get(sourceId);
    },
    hasImage(id: string) {
      timeline.push(`has-image:${id}`);
      return images.has(id);
    },
    async loadImage(url: string) {
      timeline.push(`load:${url}`);
      loadedUrls.push(url);
      if (loadFailureRole !== null && url.includes(loadFailureRole)) {
        throw new Error('synthetic load failure');
      }
      const entry = RENDERER_ASSETS.find((candidate) => candidate.url === url);
      if (entry?.role === lateCollisionRole) images.add(entry.logicalId);
      return { data: SYNTHETIC_IMAGE };
    },
    addImage(id: string, _image: typeof SYNTHETIC_IMAGE, options?: unknown) {
      timeline.push(`add-image:${id}`);
      const role = RENDERER_ASSETS.find((entry) => entry.logicalId === id)?.role;
      if (role === addFailureRole) {
        if (mutateBeforeAddFailure) images.add(id);
        throw new Error('synthetic addImage failure');
      }
      if (role === addErrorEventRole) {
        if (addErrorEventRegistersImage) images.add(id);
        for (const listener of listeners.get('error') ?? []) listener();
        return this;
      }
      images.add(id);
      imageOptions.set(id, options);
      return this;
    },
    removeImage(id: string) {
      timeline.push(`remove-image:${id}`);
      images.delete(id);
      removedImages.push(id);
    },
    setLayoutProperty(layerId: string, property: string, value: unknown) {
      timeline.push(`layout:${layerId}:${property}`);
      if (layerId === suppressFailureId) throw new Error('synthetic suppression failure');
      suppressions.push({ layerId, value });
      if (layerId === emitErrorFromSuppressionId) {
        for (const listener of listeners.get('error') ?? []) listener();
      }
      return this;
    },
    addSource(id: string, source: Parameters<MapLibreMap['addSource']>[1]) {
      timeline.push(`add-source:${id}`);
      if (addSourceFailure) {
        if (mutateBeforeAddFailure) sources.set(id, source);
        throw new Error('synthetic addSource failure');
      }
      sources.set(id, source);
      return this;
    },
    removeSource(id: string) {
      timeline.push(`remove-source:${id}`);
      sources.delete(id);
      removedSources.push(id);
    },
    addLayer(rawLayer: Parameters<MapLibreMap['addLayer']>[0], beforeId?: string) {
      const layer = rawLayer as ProviderThemeLayer;
      timeline.push(`add-layer:${layer.id}:before:${beforeId ?? '<top>'}`);
      const insertionIndex =
        beforeId === undefined ? layerOrder.length : layerOrder.indexOf(beforeId);
      if (insertionIndex < 0) throw new Error('synthetic missing before layer');
      const insertLayer = () => {
        layers.set(layer.id, layer);
        layerOrder.splice(insertionIndex, 0, layer.id);
      };
      if (layer.id === addLayerFailureId) {
        if (mutateBeforeAddFailure) insertLayer();
        throw new Error('synthetic addLayer failure');
      }
      insertLayer();
      return this;
    },
    removeLayer(id: string) {
      timeline.push(`remove-layer:${id}`);
      layers.delete(id);
      const layerIndex = layerOrder.indexOf(id);
      if (layerIndex >= 0) layerOrder.splice(layerIndex, 1);
      removedLayers.push(id);
    },
    getLayer(id: string) {
      return layers.get(id);
    },
    remove() {
      timeline.push('remove-map');
      removeCount += 1;
    },
  } satisfies ProviderRendererMap & {
    readonly timeline: string[];
    readonly imageOptions: Map<string, unknown>;
    readonly suppressions: Array<{ layerId: string; value: unknown }>;
    readonly loadedUrls: string[];
    readonly removedImages: string[];
    readonly removedLayers: string[];
    readonly removedSources: string[];
    readonly layerOrder: string[];
    readonly sources: Map<string, unknown>;
    readonly layers: Map<string, ProviderThemeLayer>;
    readonly removeCount: number;
    listenerCount(type: string): number;
    emit(type: 'load' | 'error'): void;
  };
}

function attach(
  map: ReturnType<typeof createFakeMap>,
  failOverlay = false,
  version: unknown = () => '5.24.0',
) {
  const events: string[] = [];
  const failures: WebProviderRendererFailure[] = [];
  const compatibilityFailures: Array<MapThemeCompatibilityReason | undefined> = [];
  let activation: ProviderRendererActivation | null = null;
  const handle = attachProviderRenderer(
    map,
    {
      onStyleLoaded: (value) => {
        map.timeline.push('overlay');
        activation = value;
        events.push('overlay');
        if (failOverlay) throw new Error('synthetic overlay failure');
      },
      onProviderReveal: () => {
        map.timeline.push('reveal');
        events.push('reveal');
      },
      onProviderReady: () => {
        map.timeline.push('ready');
        events.push('ready');
      },
      onProviderFailure: (reason, compatibilityReason) => {
        map.timeline.push(`failure:${reason}`);
        failures.push(reason);
        compatibilityFailures.push(compatibilityReason);
        events.push(`failure:${reason}`);
      },
    },
    typeof version === 'function'
      ? (...args: unknown[]) => {
          map.timeline.push('get-version');
          return Reflect.apply(version, undefined, args);
        }
      : version,
  );
  return {
    handle,
    events,
    failures,
    compatibilityFailures,
    get activation() {
      return activation;
    },
  };
}

async function settle(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await new Promise<void>((resolve) => setImmediate(resolve));
}

describe('user-approved provider renderer lifecycle', () => {
  it('waits for the shared place marker before revealing and registers it once', async () => {
    const map = createFakeMap();
    const originalLoadImage = map.loadImage.bind(map);
    let finishMarker: (() => void) | undefined;
    map.loadImage = (url) =>
      url === SAVED_PLACE_MARKER_ASSET.url
        ? new Promise((resolve) => {
            finishMarker = () => resolve({ data: SYNTHETIC_IMAGE });
          })
        : originalLoadImage(url);
    const result = attach(map);
    map.emit('load');
    await settle();
    expect(result.events).toEqual([]);
    finishMarker!();
    await settle();
    map.emit('load');
    await settle();
    expect(result.events).toEqual(['overlay', 'reveal', 'ready']);
    const id = SAVED_PLACE_MARKER_ASSET.logicalId;
    expect(map.timeline.filter((entry) => entry === `add-image:${id}`)).toHaveLength(1);
    expect(map.timeline.indexOf(`add-image:${id}`)).toBeLessThan(map.timeline.indexOf('overlay'));
  });

  it('keeps the map hidden and cleans up when the shared place marker cannot load', async () => {
    const map = createFakeMap({ loadFailureRole: 'sage-forest' });
    const result = attach(map);
    map.emit('load');
    await settle();
    expect(result.events).toEqual(['failure:RENDERER_FAILURE']);
    expect(map.layers.size).toBe(0);
    expect(map.sources.size).toBe(0);
    expect(map.removeCount).toBe(1);
  });

  it('uses the selected Sage Forest PNG without altering its pixels', () => {
    const bytes = readFileSync(
      new URL('../../../public/map-markers/sage-forest.png', import.meta.url),
    );
    expect(bytes.length).toBe(SAVED_PLACE_MARKER_ASSET.encodedBytes);
    expect(bytes.readUInt32BE(16)).toBe(SAVED_PLACE_MARKER_ASSET.width);
    expect(bytes.readUInt32BE(20)).toBe(SAVED_PLACE_MARKER_ASSET.height);
    expect(createHash('sha256').update(bytes).digest('hex')).toBe(SAVED_PLACE_MARKER_ASSET.sha256);
    expect((SAVED_PLACE_MARKER_ASSET.height / SAVED_PLACE_MARKER_ASSET.pixelRatio) * 0.48).toBe(
      38.4,
    );
  });

  it('installs available place labels before reveal and cleans them on dispose', async () => {
    const map = createFakeMap({
      runtimeSource: {
        type: 'vector',
        vectorLayerIds: [
          ...SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS,
          'poi_food',
          'poi_shopping',
          'road_label',
        ],
      },
    });
    const result = attach(map);
    map.emit('load');
    await settle();
    map.emit('load');
    await settle();
    expect(result.failures).toEqual([]);
    expect(map.layerOrder.filter((id) => id.startsWith('pinpop-place-label-'))).toEqual([
      'pinpop-place-label-road_label',
      'pinpop-place-label-poi_shopping',
      'pinpop-place-label-poi_food',
    ]);
    expect(map.layerOrder.at(-1)).toBe('pinpop-theme-subway-station');
    expect(
      map.timeline.indexOf(
        'add-layer:pinpop-place-label-poi_food:before:pinpop-theme-subway-station',
      ),
    ).toBeLessThan(map.timeline.indexOf('overlay'));
    result.handle.dispose();
    expect(map.removedLayers).toContain('pinpop-place-label-poi_food');
    expect(map.layers.size).toBe(0);
  });

  it('cleans a partially added label before falling back without revealing', async () => {
    const map = createFakeMap({
      runtimeSource: {
        type: 'vector',
        vectorLayerIds: [...SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS, 'poi_food'],
      },
      addLayerFailureId: 'pinpop-place-label-poi_food',
      mutateBeforeAddFailure: true,
    });
    const result = attach(map);
    map.emit('load');
    await settle();
    expect(result.events).toEqual(['failure:RENDERER_FAILURE']);
    expect(map.layers.size).toBe(0);
    expect(map.removedLayers).toContain('pinpop-place-label-poi_food');
  });

  it('registers exactly one load and error listener', () => {
    const map = createFakeMap();
    attach(map);
    expect(map.listenerCount('load')).toBe(1);
    expect(map.listenerCount('error')).toBe(1);
  });

  it('checks the compatibility contract, registers the saved acorn and W8 source, then reveals', async () => {
    const style = createUserApprovedProviderStyle();
    const map = createFakeMap({ style });
    const result = attach(map);

    map.emit('load');
    await settle();

    expect(map.suppressions).toEqual(
      providerLayerIds(style).map((layerId) => ({ layerId, value: 'none' })),
    );
    expect(map.suppressions.map(({ layerId }) => layerId)).toEqual(
      expect.arrayContaining(['provider-raster', 'provider-hillshade', 'provider-geojson']),
    );
    expect(map.loadedUrls).toHaveLength(7);
    expect(map.loadedUrls.filter((url) => url.startsWith('/map-markers/')).sort()).toEqual([
      '/map-markers/sage-forest.png',
    ]);
    expect(map.loadedUrls).toContain(SAVED_PLACE_MARKER_ASSET.url);
    expect(map.loadedUrls).not.toContain('/map-theme/pinpop-favorite-acorn-painted-v3.png');
    expect(map.imageOptions.get('pinpop-v3-road-walkway-biscuit-01')).toEqual({ pixelRatio: 1 });
    expect(map.imageOptions.get('pinpop-v3-public-transit-subway-track-01')).toEqual({
      pixelRatio: 8,
    });
    expect(map.imageOptions.get('pinpop-theme-subway-station-acorn-gateway-s3-v1')).toEqual({
      pixelRatio: 4,
    });
    expect(map.imageOptions.get(SAVED_PLACE_MARKER_ASSET.logicalId)).toEqual({
      pixelRatio: SAVED_PLACE_MARKER_ASSET.pixelRatio,
    });
    expect(map.layers.has('pinpop-theme-pathway-pattern')).toBe(true);
    expect(map.layers.has('pinpop-theme-railway-track')).toBe(true);
    expect(map.layers.has('pinpop-theme-subway-track')).toBe(true);
    const { id: supplementSourceId, ...supplementSourceOptions } =
      MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2.source;
    expect(map.sources.get(supplementSourceId)).toEqual(supplementSourceOptions);
    expect(
      map.timeline.filter((entry) => entry === `add-source:${supplementSourceId}`),
    ).toHaveLength(1);
    expect(result.activation).toMatchObject({
      favorite: { defaultScale: 0.48, selectedScale: 0.62, anchor: 'bottom' },
      favoritePlacement: MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.favorite,
      favoriteAsset: {
        logicalId: SAVED_PLACE_MARKER_ASSET.logicalId,
        url: SAVED_PLACE_MARKER_ASSET.url,
      },
      theme: {
        candidateId: 'pinpop-honey-garden-t5-r3-s3-v8',
        manifestDigest: '5186f27892e728c4c23ee63468a855eebcefa1bbf59c9173e14ac6a8da722fed',
        roadPatterns: '도로 재질 2/2 ON',
        subwayTrackPattern: '지하철 선로 재질 1/1 ON',
      },
    });
    expect(map.timeline.slice(0, 4)).toEqual([
      'get-version',
      'get-style',
      `is-loaded:${SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID}`,
      `get-source:${SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID}`,
    ]);
    const lastSuppression = map.timeline.findLastIndex((entry) => entry.startsWith('layout:'));
    const firstPreflight = map.timeline.findIndex((entry) => entry.startsWith('has-image:'));
    const firstImage = map.timeline.findIndex((entry) => entry.startsWith('load:'));
    const supplementSourceRegistration = map.timeline.indexOf(`add-source:${supplementSourceId}`);
    const firstLayer = map.timeline.findIndex((entry) => entry.startsWith('add-layer:'));
    const lastLayer = map.timeline.findLastIndex((entry) => entry.startsWith('add-layer:'));
    const firstSupplementLayer = map.timeline.findIndex((entry) =>
      entry.startsWith('add-layer:pinpop-theme-railway-'),
    );
    const lastSupplementLayer = map.timeline.findLastIndex((entry) =>
      entry.startsWith('add-layer:pinpop-theme-railway-'),
    );
    const firstSubwayLayer = map.timeline.findIndex((entry) =>
      entry.startsWith('add-layer:pinpop-theme-subway-'),
    );
    const lastSubwayLayer = map.timeline.findLastIndex((entry) =>
      entry.startsWith('add-layer:pinpop-theme-subway-'),
    );
    const firstRemainingLayer = map.timeline.findIndex((entry) =>
      entry.startsWith('add-layer:pinpop-theme-background-base:'),
    );
    const preflightIds = map.timeline
      .slice(firstPreflight, firstImage)
      .filter((entry) => entry.startsWith('has-image:'))
      .map((entry) => entry.slice('has-image:'.length));
    expect(preflightIds.slice(0, RENDERER_ASSETS.length)).toEqual(
      RENDERER_ASSETS.map((entry) => entry.logicalId),
    );
    expect(firstPreflight).toBeGreaterThan(lastSuppression);
    expect(firstImage).toBeGreaterThan(lastSuppression);
    expect(supplementSourceRegistration).toBeGreaterThan(
      map.timeline.findLastIndex((entry) => entry.startsWith('add-image:')),
    );
    expect(supplementSourceRegistration).toBeLessThan(firstLayer);
    expect(firstLayer).toBe(firstSupplementLayer);
    expect(firstSubwayLayer).toBeGreaterThan(lastSupplementLayer);
    expect(firstRemainingLayer).toBeGreaterThan(lastSubwayLayer);
    expect(map.timeline[firstRemainingLayer]).toBe(
      'add-layer:pinpop-theme-background-base:before:pinpop-theme-railway-shadow',
    );
    expect(map.layerOrder.indexOf('pinpop-theme-road-bridge-motorway-highlight')).toBeLessThan(
      map.layerOrder.indexOf('pinpop-theme-railway-shadow'),
    );
    expect(map.layerOrder.indexOf('pinpop-theme-railway-track') + 1).toBe(
      map.layerOrder.indexOf('pinpop-theme-subway-shadow'),
    );
    expect(map.layerOrder.at(-1)).toBe('pinpop-theme-subway-station');
    expect(map.timeline.indexOf('overlay')).toBeGreaterThan(lastLayer);
    expect(map.timeline.indexOf('reveal')).toBeGreaterThan(map.timeline.indexOf('overlay'));
    expect(map.timeline.indexOf('ready')).toBeGreaterThan(map.timeline.indexOf('reveal'));
    expect(result.events).toEqual(['overlay', 'reveal', 'ready']);
  });

  it('rolls back both road images and keeps solid roads when the second add mutates then fails', async () => {
    const map = createFakeMap({
      addFailureRole: 'road-carriageway',
      mutateBeforeAddFailure: true,
    });
    const result = attach(map);

    map.emit('load');
    await settle();

    expect(result.events).toEqual(['overlay', 'reveal', 'ready']);
    expect(result.activation?.theme.roadPatterns).toBe('도로 단색 fallback');
    expect(map.removedImages).toEqual(
      expect.arrayContaining([
        'pinpop-v3-road-walkway-biscuit-01',
        'pinpop-v3-road-carriageway-honey-clay-01',
      ]),
    );
    expect(
      [...map.layers.keys()].some((id) => id.includes('road') && id.endsWith('-pattern')),
    ).toBe(false);
    expect(map.layers.has('pinpop-theme-road-ground-primary-surface')).toBe(true);
  });

  it('fails closed before registration when the exact W8 source ID already exists', async () => {
    const supplementSourceId = MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2.source.id;
    const map = createFakeMap({ existingSourceIds: [supplementSourceId] });
    const result = attach(map);

    map.emit('load');
    await settle();

    expect(result.events).toEqual(['failure:RENDERER_FAILURE']);
    expect(result.compatibilityFailures).toEqual(['THEME_APPLICATION_FAILED']);
    expect(map.timeline).not.toContain(`add-source:${supplementSourceId}`);
    expect(map.loadedUrls).toEqual([]);
    expect(map.timeline).not.toContain('reveal');
    expect(map.removedSources).toEqual([]);
    expect(map.removeCount).toBe(1);
  });

  it('keeps paired solid railway and subway routes when the shared track image cannot load', async () => {
    const map = createFakeMap({ loadFailureRole: 'subway-track' });
    const result = attach(map);

    map.emit('load');
    await settle();

    expect(result.events).toEqual(['overlay', 'reveal', 'ready']);
    expect(result.activation?.theme.subwayTrackPattern).toBe('지하철 선로 단색 fallback');
    expect(map.layers.has('pinpop-theme-railway-route-color')).toBe(true);
    expect(map.layers.has('pinpop-theme-subway-route-color')).toBe(true);
    expect(map.layers.has('pinpop-theme-railway-track')).toBe(false);
    expect(map.layers.has('pinpop-theme-subway-track')).toBe(false);
    expect(map.timeline.filter((entry) => entry.includes('subway-track-01'))).toEqual([
      'has-image:pinpop-v3-public-transit-subway-track-01',
      'has-image:pinpop-v3-public-transit-subway-track-01',
      'load:/pinpop-cartography/v3/pinpop-v3-public-transit-subway-track-01.png',
    ]);
  });

  it('keeps paired solid railway and subway routes when MapLibre emits a synchronous track registration error', async () => {
    const map = createFakeMap({ addErrorEventRole: 'subway-track' });
    const result = attach(map);

    map.emit('load');
    await settle();

    expect(result.events).toEqual(['overlay', 'reveal', 'ready']);
    expect(result.activation?.theme.subwayTrackPattern).toBe('지하철 선로 단색 fallback');
    expect(map.layers.has('pinpop-theme-railway-route-color')).toBe(true);
    expect(map.layers.has('pinpop-theme-subway-route-color')).toBe(true);
    expect(map.layers.has('pinpop-theme-railway-track')).toBe(false);
    expect(map.layers.has('pinpop-theme-subway-track')).toBe(false);
    expect(map.timeline).toContain('add-image:pinpop-v3-public-transit-subway-track-01');
    expect(map.timeline).not.toContain('remove-map');
  });

  it('treats an optional registration error with an occupied image ID as registry-unsafe', async () => {
    const map = createFakeMap({
      addErrorEventRole: 'subway-track',
      addErrorEventRegistersImage: true,
    });
    const result = attach(map);

    map.emit('load');
    await settle();

    expect(result.events).toEqual(['failure:RENDERER_FAILURE']);
    expect(result.compatibilityFailures).toEqual(['IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE']);
    expect(map.timeline).not.toContain('reveal');
    expect(map.removeCount).toBe(1);
  });

  it('keeps a required image transport failure generic while cleaning the attempt', async () => {
    const map = createFakeMap({ loadFailureRole: 'honey-ground' });
    const result = attach(map);

    map.emit('load');
    await settle();

    expect(result.events).toEqual(['failure:RENDERER_FAILURE']);
    expect(result.compatibilityFailures).toEqual([undefined]);
    expect(map.timeline).not.toContain('reveal');
    expect(map.removeCount).toBe(1);
    expect(map.layers.size).toBe(0);
  });

  it.each([
    ['required image registration', { addFailureRole: 'surface-background' }],
    ['provider suppression', { suppressFailureId: 'provider-raster' }],
    ['urban railway source creation', { addSourceFailure: true, mutateBeforeAddFailure: true }],
    [
      'theme layer creation',
      { addLayerFailureId: 'pinpop-theme-building-roof', mutateBeforeAddFailure: true },
    ],
  ] as const)(
    'closes a %s failure before reveal and cleans the attempt',
    async (_label, options) => {
      const map = createFakeMap(options);
      const result = attach(map);

      map.emit('load');
      await settle();

      expect(result.events).toEqual(['failure:RENDERER_FAILURE']);
      expect(result.compatibilityFailures).toEqual(['THEME_APPLICATION_FAILED']);
      expect(map.timeline).not.toContain('reveal');
      expect(map.removeCount).toBe(1);
      expect(map.layers.size).toBe(0);
      expect(map.sources.size).toBe(0);
    },
  );

  it('closes an overlay failure and removes layers, source, images and map in dependency order', async () => {
    const map = createFakeMap();
    const result = attach(map, true);

    map.emit('load');
    await settle();

    expect(result.events).toEqual(['overlay', 'failure:RENDERER_FAILURE']);
    expect(result.compatibilityFailures).toEqual(['THEME_APPLICATION_FAILED']);
    expect(map.removedLayers.length).toBeGreaterThan(0);
    expect(map.removedSources).toEqual(['pinpop-urban-railway-routes-v2']);
    expect(map.removedImages.length).toBeGreaterThan(0);
    expect(map.timeline.findLastIndex((entry) => entry.startsWith('remove-layer:'))).toBeLessThan(
      map.timeline.findIndex((entry) => entry.startsWith('remove-source:')),
    );
    expect(map.timeline.findLastIndex((entry) => entry.startsWith('remove-source:'))).toBeLessThan(
      map.timeline.findIndex((entry) => entry.startsWith('remove-image:')),
    );
    expect(map.timeline.findLastIndex((entry) => entry.startsWith('remove-image:'))).toBeLessThan(
      map.timeline.indexOf('remove-map'),
    );
  });

  it('lets an overlay stop immediately after a re-entrant renderer error', async () => {
    const map = createFakeMap();
    const events: string[] = [];
    const compatibilityFailures: Array<MapThemeCompatibilityReason | undefined> = [];

    attachProviderRenderer(
      map,
      {
        onStyleLoaded: (_activation, runOverlayMutation) => {
          if (
            !runOverlayMutation(() => {
              map.timeline.push('overlay-mutation:first');
              map.emit('error');
            })
          ) {
            return;
          }
          map.timeline.push('overlay-mutation:after-terminal');
        },
        onProviderReveal: () => events.push('reveal'),
        onProviderReady: () => events.push('ready'),
        onProviderFailure: (reason, compatibilityReason) => {
          events.push(`failure:${reason}`);
          compatibilityFailures.push(compatibilityReason);
        },
      },
      () => '5.24.0',
    );

    map.emit('load');
    await settle();

    expect(map.timeline).toContain('overlay-mutation:first');
    expect(map.timeline).not.toContain('overlay-mutation:after-terminal');
    expect(events).toEqual(['failure:RENDERER_FAILURE']);
    expect(compatibilityFailures).toEqual(['THEME_APPLICATION_FAILED']);
    expect(map.removeCount).toBe(1);
  });

  it('owns post-ready overlay mutations inside the same terminal generation', async () => {
    const map = createFakeMap();
    const result = attach(map);
    let mutationCount = 0;

    expect(result.handle.runOverlayMutation(() => (mutationCount += 1))).toBe(false);
    expect(mutationCount).toBe(0);

    map.emit('load');
    await settle();

    expect(result.handle.runOverlayMutation(() => (mutationCount += 1))).toBe(true);
    expect(mutationCount).toBe(1);
    expect(
      result.handle.runOverlayMutation(() => {
        map.timeline.push('post-ready-mutation:error');
        map.emit('error');
      }),
    ).toBe(false);
    expect(result.handle.runOverlayMutation(() => (mutationCount += 1))).toBe(false);

    expect(mutationCount).toBe(1);
    expect(result.events).toEqual(['overlay', 'reveal', 'ready', 'failure:RENDERER_FAILURE']);
    expect(result.compatibilityFailures).toEqual(['THEME_APPLICATION_FAILED']);
    expect(map.removeCount).toBe(1);
  });

  it('maps pre-load error to STYLE_LOAD_FAILED and invalid style to RENDERER_FAILURE', async () => {
    const beforeLoad = createFakeMap();
    const first = attach(beforeLoad);
    beforeLoad.emit('error');
    beforeLoad.emit('load');
    expect(first.events).toEqual(['failure:STYLE_LOAD_FAILED']);
    expect(first.compatibilityFailures).toEqual([undefined]);

    const invalid = createFakeMap({ style: { version: 8, layers: [] } });
    const second = attach(invalid);
    invalid.emit('load');
    await settle();
    expect(second.events).toEqual(['failure:RENDERER_FAILURE']);
    expect(second.compatibilityFailures).toEqual(['STYLE_PROJECTION_INVALID']);
  });

  it('keeps a post-load renderer error generic without fabricating compatibility context', async () => {
    const map = createFakeMap();
    const result = attach(map);

    map.emit('load');
    await settle();
    map.emit('error');

    expect(result.events).toEqual(['overlay', 'reveal', 'ready', 'failure:RENDERER_FAILURE']);
    expect(result.compatibilityFailures).toEqual([undefined]);
    expect(map.removeCount).toBe(1);
  });

  it('preserves the adapter reason when a capability API emits a re-entrant error', async () => {
    const map = createFakeMap({ sourceLoaded: 'not-boolean', emitErrorFromSourceLoad: true });
    const result = attach(map);

    map.emit('load');
    await settle();

    expect(result.events).toEqual(['failure:RENDERER_FAILURE']);
    expect(result.compatibilityFailures).toEqual(['RUNTIME_SOURCE_UNSUPPORTED']);
    expect(map.timeline.some((entry) => entry.startsWith('load:'))).toBe(false);
    expect(map.timeline).not.toContain('reveal');
    expect(map.removeCount).toBe(1);
  });

  it('stops synchronous activation after a renderer error without erasing its stage', async () => {
    const firstSuppression = providerLayerIds(createUserApprovedProviderStyle())[0]!;
    const map = createFakeMap({ emitErrorFromSuppressionId: firstSuppression });
    const result = attach(map);

    map.emit('load');
    await settle();

    expect(result.events).toEqual(['failure:RENDERER_FAILURE']);
    expect(result.compatibilityFailures).toEqual(['THEME_APPLICATION_FAILED']);
    expect(map.timeline.filter((entry) => entry.startsWith('layout:'))).toHaveLength(1);
    expect(map.timeline.some((entry) => entry.startsWith('load:'))).toBe(false);
    expect(map.timeline).not.toContain('reveal');
    expect(map.removeCount).toBe(1);
  });

  it.each([
    ['missing version reader', null],
    ['runtime drift', (): string => '5.24.1'],
    [
      'throwing version reader',
      (): never => {
        throw new Error('private runtime detail');
      },
    ],
  ] as const)('rejects %s before metadata, mutation or reveal', async (_label, version) => {
    const map = createFakeMap();
    const result = attach(map, false, version);

    map.emit('load');
    await settle();

    expect(result.events).toEqual(['failure:RENDERER_FAILURE']);
    expect(result.compatibilityFailures).toEqual(['RUNTIME_SOURCE_UNSUPPORTED']);
    expect(map.timeline).not.toContain('get-style');
    expect(map.timeline.some((entry) => entry.startsWith('is-loaded:'))).toBe(false);
    expect(map.timeline.some((entry) => entry.startsWith('load:'))).toBe(false);
    expect(map.timeline.some((entry) => entry.startsWith('add-layer:'))).toBe(false);
    expect(map.timeline).not.toContain('reveal');
  });

  it.each(RENDERER_ASSETS)(
    'fails the complete registry preflight when $logicalId already exists',
    async (entry) => {
      const map = createFakeMap({ existingImages: [entry.logicalId] });
      const result = attach(map);

      map.emit('load');
      await settle();

      expect(result.events).toEqual(['failure:RENDERER_FAILURE']);
      expect(result.compatibilityFailures).toEqual(['IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE']);
      expect(map.timeline.some((timelineEntry) => timelineEntry.startsWith('load:'))).toBe(false);
      expect(map.timeline).not.toContain('reveal');
    },
  );

  it('treats a late optional image collision as terminal instead of a solid fallback', async () => {
    const map = createFakeMap({ lateCollisionRole: 'road-walkway' });
    const result = attach(map);

    map.emit('load');
    await settle();

    expect(result.events).toEqual(['failure:RENDERER_FAILURE']);
    expect(result.compatibilityFailures).toEqual(['IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE']);
    expect(map.layers.size).toBe(0);
    expect(map.timeline).not.toContain('reveal');
  });

  it('disposes once, drops stale callbacks and reports bootstrap failure with a closed code', () => {
    const map = createFakeMap();
    const result = attach(map);
    result.handle.dispose();
    result.handle.dispose();
    map.emit('load');
    map.emit('error');
    expect(map.removeCount).toBe(1);
    expect(result.events).toEqual([]);

    const failures: WebProviderRendererFailure[] = [];
    reportProviderBootstrapFailure({ onProviderFailure: (reason) => failures.push(reason) });
    expect(failures).toEqual(['STYLE_LOAD_FAILED']);
  });

  it.each(['dispose', 'error'] as const)(
    'does not register required images after a mid-load %s closes the map',
    async (closure) => {
      const map = createFakeMap();
      const deferredLoads: Array<(value: { readonly data: typeof SYNTHETIC_IMAGE }) => void> = [];
      map.loadImage = (url: string) => {
        map.timeline.push(`load:${url}`);
        map.loadedUrls.push(url);
        return new Promise((resolve) => deferredLoads.push(resolve));
      };
      const result = attach(map);

      map.emit('load');
      await Promise.resolve();
      expect(deferredLoads).toHaveLength(4);

      if (closure === 'dispose') result.handle.dispose();
      else map.emit('error');
      for (const resolve of deferredLoads) resolve({ data: SYNTHETIC_IMAGE });
      await settle();

      expect(map.timeline.some((entry) => entry.startsWith('add-image:'))).toBe(false);
      expect(map.removeCount).toBe(1);
      expect(result.events).toEqual(closure === 'dispose' ? [] : ['failure:RENDERER_FAILURE']);
      expect(result.compatibilityFailures).toEqual(closure === 'dispose' ? [] : [undefined]);
    },
  );

  it.each([
    ['required', 'surface-background'],
    ['road optional', 'road-walkway'],
    ['subway optional', 'subway-track'],
  ] as const)(
    'drops stale async completion during the %s image stage',
    async (_stage, deferredRole) => {
      const map = createFakeMap();
      const originalLoadImage = map.loadImage.bind(map);
      const deferredLoads: Array<(value: { readonly data: typeof SYNTHETIC_IMAGE }) => void> = [];
      map.loadImage = (url: string) => {
        const role = RENDERER_ASSETS.find((entry) => entry.url === url)?.role;
        if (role !== deferredRole) return originalLoadImage(url);
        map.timeline.push(`load:${url}`);
        map.loadedUrls.push(url);
        return new Promise((resolve) => deferredLoads.push(resolve));
      };
      const result = attach(map);

      map.emit('load');
      await settle();
      expect(deferredLoads.length).toBeGreaterThan(0);
      const disposeIndex = map.timeline.length;
      result.handle.dispose();
      for (const resolve of deferredLoads) resolve({ data: SYNTHETIC_IMAGE });
      await settle();

      expect(map.timeline.slice(disposeIndex).some((entry) => entry.startsWith('add-image:'))).toBe(
        false,
      );
      expect(map.timeline).not.toContain('reveal');
      expect(map.removeCount).toBe(1);
      expect(result.events).toEqual([]);
    },
  );
});

describe('provider renderer production wiring', () => {
  const canvasSource = readFileSync(new URL('./local-map-canvas.tsx', import.meta.url), 'utf8');
  const screenSource = readFileSync(
    new URL('./map-validation-screen.tsx', import.meta.url),
    'utf8',
  );
  const adapterSource = readFileSync(new URL('./provider-renderer.ts', import.meta.url), 'utf8');
  const capabilitySource = readFileSync(
    new URL('./maplibre-runtime-style-capabilities.ts', import.meta.url),
    'utf8',
  );

  it('uses the adapter from LocalMapCanvas and keeps provider cartography hidden until reveal', () => {
    expect(canvasSource).toContain('providerHandle = attachProviderRenderer(');
    expect(canvasSource).toContain('maplibre.getVersion');
    expect(canvasSource).toContain("cartographyElement.style.visibility = 'visible';");
    expect(canvasSource).toContain(
      "cartographyElement.style.visibility = providerMode ? 'hidden' : 'visible';",
    );
    expect(canvasSource).toContain('providerHandle.dispose();');
    expect(canvasSource).toContain('onProviderFailure: (reason, compatibilityReason) =>');
    expect(canvasSource).toContain('onProviderFailure?.(reason, compatibilityReason)');
    expect(canvasSource).toContain('runProviderOverlayMutation?: ProviderOverlayMutationRunner');
    expect(canvasSource).toContain('syncWebMapFootprints(map, presentation, runOverlayMutation)');
    expect(canvasSource.match(/runOverlayMutation\(\(\) =>/g)?.length).toBeGreaterThan(10);
    expect(canvasSource).toContain('providerHandle?.runOverlayMutation(operation) === true');
    expect(adapterSource).toContain('runCurrentOverlayMutation(generation, operation)');
    expect(screenSource).toContain('compatibilityReason?: MapThemeCompatibilityReason');
    expect(screenSource).toContain('void compatibilityReason;');
  });

  it('never reads, forwards, logs or fetches a raw provider error/key', () => {
    expect(adapterSource).not.toMatch(/event\.error|\.message|console\.|fetch\s*\(/);
    expect(adapterSource).toContain('createWebMapLibreRuntimeStyleInput(map, getMapLibreVersion)');
    expect(adapterSource).toContain(
      'mapMentorDemoUrbanRailwayRuntimeStyleTheme(runtimeInput.input)',
    );
    expect(adapterSource).not.toContain('mapMentorDemoUserApprovedTheme');
    expect(adapterSource).not.toContain('mapPinpopV3CartographyTheme');
    expect(capabilitySource).not.toMatch(/console\.|fetch\s*\(|\.url\b|\.tiles\b/);
  });

  it('keeps readiness to one load listener without polling, transport or a second timer', () => {
    expect(adapterSource).not.toMatch(/sourcedata|setInterval|setTimeout|fetch\s*\(/);
    expect(adapterSource.match(/map\.on\('load'/g)).toHaveLength(1);
  });

  it('binds runtime evidence to the exact Shared final identity', () => {
    expect(MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE).toMatchObject({
      candidateId: 'pinpop-honey-garden-t5-r3-s3-v8',
      manifestRevision: 'pinpop-honey-garden-assets-v2',
      previewHarnessRevision: 'map-theme-preview-v9',
    });
  });
});
