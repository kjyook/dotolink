import { createHash } from 'node:crypto';
import { readdirSync, readFileSync, statSync } from 'node:fs';

import {
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
  PINPOP_V3_CARTOGRAPHY_MANIFEST,
  mapMentorDemoUrbanRailwayRuntimeStyleTheme,
  projectMapThemeRuntimeStyle,
  type MapVisualStyleDocument,
} from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

import {
  NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS,
  NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY,
  createNativeUserApprovedThemeImages,
  findNativeUserApprovedThemeAsset,
  selectNativeUserApprovedThemeAssets,
} from './native-user-approved-theme-assets';
import {
  classifyNativeV3MissingImage,
  createNativeV3CollisionProbe,
  recordNativeV3MissingImage,
} from './native-v3-collision-probe';
import {
  canRevealNativeV3ProviderMap,
  createNativeV3ImageRegistrationGate,
} from './native-v3-image-registration';
import {
  applyNativeUserApprovedTheme,
  createNativeUserApprovedThemeLayerPlan,
} from './native-user-approved-theme-style';
import { createNativeMapTilerRuntimeStyleInput } from './native-maptiler-runtime-style-capabilities';
import { createProviderThemeLayerPlan } from '../../../../web/src/features/map/provider-theme-plan';

const SHARED_ASSET_DIRECTORY = new URL(
  '../../../../../packages/shared/src/map/user-approved-theme-assets/v2/',
  import.meta.url,
);
const WEB_CARTOGRAPHY_DIRECTORY = new URL(
  '../../../../web/public/pinpop-cartography/v3/',
  import.meta.url,
);
const WEB_OVERLAY_DIRECTORY = new URL('../../../../web/public/map-theme/', import.meta.url);
const NATIVE_CARTOGRAPHY_DIRECTORY = new URL(
  '../../../assets/pinpop-cartography/v3/',
  import.meta.url,
);
const NATIVE_OVERLAY_DIRECTORY = new URL('../../../assets/map-theme/', import.meta.url);
const SYNTHETIC_API_KEY = 'synthetic-current-attempt-key';

function sha256(bytes: Uint8Array): string {
  return createHash('sha256').update(bytes).digest('hex');
}

function pngDimensions(bytes: Uint8Array): { readonly width: number; readonly height: number } {
  expect(Array.from(bytes.subarray(0, 8))).toEqual([137, 80, 78, 71, 13, 10, 26, 10]);
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  return { width: view.getUint32(16), height: view.getUint32(20) };
}

function bytesEqual(left: Uint8Array, right: Uint8Array): boolean {
  return (
    left.byteLength === right.byteLength && left.every((value, index) => value === right[index])
  );
}

function createUserApprovedProviderStyle(): MapVisualStyleDocument {
  return {
    version: 8,
    glyphs: 'https://example.invalid/fonts/{fontstack}/{range}.pbf',
    sources: {
      requestLocalVector: {
        type: 'vector',
        url: `https://api.maptiler.com/tiles/v4/tiles.json?key=${SYNTHETIC_API_KEY}`,
      },
      rasterOverlay: { type: 'raster' },
      terrain: { type: 'raster-dem' },
      geojsonOverlay: { type: 'geojson', data: { type: 'FeatureCollection', features: [] } },
    },
    layers: [
      { id: 'provider-background', type: 'background' },
      {
        id: 'provider-water',
        type: 'fill',
        source: 'requestLocalVector',
        'source-layer': 'water',
      },
      {
        id: 'provider-grass',
        type: 'fill',
        source: 'requestLocalVector',
        'source-layer': 'grass',
      },
      {
        id: 'provider-waterway',
        type: 'line',
        source: 'requestLocalVector',
        'source-layer': 'waterway',
      },
      {
        id: 'provider-road',
        type: 'line',
        source: 'requestLocalVector',
        'source-layer': 'road',
      },
      {
        id: 'provider-pathway',
        type: 'line',
        source: 'requestLocalVector',
        'source-layer': 'pathway',
      },
      {
        id: 'provider-building',
        type: 'fill',
        source: 'requestLocalVector',
        'source-layer': 'building',
      },
      {
        id: 'provider-subway',
        type: 'line',
        source: 'requestLocalVector',
        'source-layer': 'subway',
      },
      {
        id: 'provider-station',
        type: 'symbol',
        source: 'requestLocalVector',
        'source-layer': 'poi_station',
        layout: { 'icon-image': 'provider-station' },
      },
      {
        id: 'provider-poi',
        type: 'symbol',
        source: 'requestLocalVector',
        'source-layer': 'poi_food',
        layout: { 'icon-image': 'provider-cafe' },
      },
      { id: 'provider-raster', type: 'raster', source: 'rasterOverlay' },
      { id: 'provider-hillshade', type: 'hillshade', source: 'terrain' },
      { id: 'provider-geojson', type: 'line', source: 'geojsonOverlay' },
    ],
  };
}

function mapRuntimeTheme(style: MapVisualStyleDocument) {
  const projection = projectMapThemeRuntimeStyle(style);
  if (projection.kind !== 'projected') throw new Error('Synthetic style must project.');
  const input = createNativeMapTilerRuntimeStyleInput(
    style,
    projection.styleProjection,
    SYNTHETIC_API_KEY,
  );
  if (input.kind !== 'ready') throw new Error('Synthetic style must bind.');
  return mapMentorDemoUrbanRailwayRuntimeStyleTheme(input.input);
}

function mappedTheme() {
  const result = mapRuntimeTheme(createUserApprovedProviderStyle());
  if (result.kind !== 'mapped') throw new Error('Synthetic provider style must map.');
  return result;
}

function layer<T extends { readonly id: string }>(
  plan: { readonly layers: readonly T[] },
  id: string,
): T {
  const result = plan.layers.find((candidate) => candidate.id === id);
  if (result === undefined) throw new Error(`Missing layer: ${id}`);
  return result;
}

describe('Native final user-approved asset registry', () => {
  it('keeps the exact seven Shared/Web/Native bytes and only the expected runtime files', () => {
    const cartography = NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY.filter(
      (entry) => entry.role !== 'favorite-marker',
    );
    const favorite = NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY.find(
      (entry) => entry.role === 'favorite-marker',
    );
    if (favorite === undefined) throw new Error('Missing favorite asset.');

    const finalFilenames = cartography.map((entry) => entry.filename);
    const legacyFilenames = PINPOP_V3_CARTOGRAPHY_MANIFEST.assets.map((entry) => entry.filename);

    expect(NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY).toHaveLength(7);
    expect(NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY.map((entry) => entry.logicalId)).toEqual(
      MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets.map((asset) => asset.logicalId),
    );
    expect(readdirSync(NATIVE_CARTOGRAPHY_DIRECTORY).sort()).toEqual(
      [...finalFilenames, ...legacyFilenames].sort(),
    );
    expect(readdirSync(NATIVE_OVERLAY_DIRECTORY).sort()).toEqual(
      [
        'default-placeholder.png',
        favorite.filename,
        'pinpop-saved-place-acorn-round-badge.png',
        'pinpop-saved-place-acorn-sage-forest-27.png',
      ].sort(),
    );

    for (const entry of NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY) {
      const nativeDirectory =
        entry.role === 'favorite-marker' ? NATIVE_OVERLAY_DIRECTORY : NATIVE_CARTOGRAPHY_DIRECTORY;
      const webDirectory =
        entry.role === 'favorite-marker' ? WEB_OVERLAY_DIRECTORY : WEB_CARTOGRAPHY_DIRECTORY;
      const shared = readFileSync(new URL(entry.filename, SHARED_ASSET_DIRECTORY));
      const web = readFileSync(new URL(entry.filename, webDirectory));
      const native = readFileSync(new URL(entry.filename, nativeDirectory));

      expect(bytesEqual(native, shared)).toBe(true);
      expect(bytesEqual(native, web)).toBe(true);
      expect(statSync(new URL(entry.filename, nativeDirectory)).size).toBe(entry.encodedBytes);
      expect(native.byteLength).toBeLessThanOrEqual(1_048_576);
      expect(sha256(native)).toBe(entry.sha256);
      expect(pngDimensions(native)).toEqual({ width: entry.width, height: entry.height });
    }

    const placeholder = readFileSync(new URL('default-placeholder.png', NATIVE_OVERLAY_DIRECTORY));
    const favoriteBytes = readFileSync(new URL(favorite.filename, NATIVE_OVERLAY_DIRECTORY));
    expect(bytesEqual(placeholder, favoriteBytes)).toBe(true);
  });

  it('probes and acknowledges the exact six final cartography IDs before reveal', () => {
    const ids = NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS;
    let probe = createNativeV3CollisionProbe(ids, ids);

    expect(ids).toHaveLength(6);
    expect(ids).toContain('pinpop-theme-honey-ground-t5-v1');
    expect(ids).toContain('pinpop-theme-honey-water-t5-v1');
    expect(ids).toContain('pinpop-theme-subway-station-acorn-gateway-s3-v1');
    expect(ids).toContain('pinpop-v3-public-transit-subway-track-01');

    for (const id of ids) {
      expect(classifyNativeV3MissingImage(null, 'pinpop-v3-registration-4', ids, id)).toBe(
        'record-probe',
      );
      probe = recordNativeV3MissingImage(probe, id);
    }
    expect(probe).toEqual({ kind: 'passed', expectedIds: ids });

    let revealedRegistrationId: string | null = null;
    let failed = false;
    const registrationId = 'pinpop-v3-registration-4';
    const gate = createNativeV3ImageRegistrationGate({
      registrationId,
      requestedImageCount: ids.length,
      isCurrent: () => true,
      onReady: () => {
        revealedRegistrationId = registrationId;
      },
      onFailure: () => {
        failed = true;
      },
    });

    gate.onMapLoaded();
    gate.onNativeRegistration({
      registrationId,
      status: 'ready',
      requestedImageCount: ids.length,
    });
    expect(canRevealNativeV3ProviderMap(true, registrationId, revealedRegistrationId)).toBe(false);
    gate.onMapFullyRendered();

    expect(failed).toBe(false);
    expect(canRevealNativeV3ProviderMap(true, registrationId, revealedRegistrationId)).toBe(true);
    expect(createNativeV3CollisionProbe([...ids, ids[0]!], ids)).toEqual({ kind: 'failed' });
    expect(createNativeV3CollisionProbe(ids.slice(0, -1), ids)).toEqual({ kind: 'failed' });
    expect(createNativeV3CollisionProbe(['pinpop-theme-unregistered'], ids)).toEqual({
      kind: 'failed',
    });
  });

  it('resolves only distinct manifest-identical entries and preserves Native image scale', () => {
    const assets = MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets;
    const selection = selectNativeUserApprovedThemeAssets(assets);
    expect(selection.kind).toBe('resolved');
    if (selection.kind !== 'resolved') return;

    expect(selection.entries.map((entry) => entry.logicalId)).toEqual(
      assets.map((asset) => asset.logicalId),
    );
    const images = createNativeUserApprovedThemeImages(selection.entries, (imageModule) => ({
      uri: `bundle://asset-${imageModule}`,
      width: 256,
      height: 256,
    }));

    expect(Object.keys(images)).toEqual(assets.map((asset) => asset.logicalId));
    expect(images['pinpop-v3-public-transit-subway-track-01']).toMatchObject({
      source: { scale: 8 },
      sdf: false,
    });
    expect(images['pinpop-theme-subway-station-acorn-gateway-s3-v1']).toMatchObject({
      source: { scale: 4 },
      sdf: false,
    });
    expect(images['pinpop-theme-favorite-acorn-painted-v3']).toMatchObject({
      source: { scale: 4 },
      sdf: false,
    });
    expect(findNativeUserApprovedThemeAsset('missing')).toBeNull();
    expect(selectNativeUserApprovedThemeAssets([assets[0]!, assets[0]!])).toEqual({
      kind: 'rejected',
    });
    expect(
      selectNativeUserApprovedThemeAssets([{ ...assets[0]!, sha256: '0'.repeat(64) }]),
    ).toEqual({ kind: 'rejected' });
    expect(createNativeUserApprovedThemeImages(selection.entries)).toEqual({});
    expect(
      createNativeUserApprovedThemeImages(selection.entries, () => {
        throw new Error('synthetic resolver failure');
      }),
    ).toEqual({});
    expect(createNativeUserApprovedThemeImages(selection.entries, () => ({ uri: '' }))).toEqual({});
  });

  it('pins station and track logical sizes while scale-one images remain unchanged', () => {
    const selection = selectNativeUserApprovedThemeAssets(
      MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets,
    );
    if (selection.kind !== 'resolved') throw new Error('Approved asset selection must resolve.');

    const images = createNativeUserApprovedThemeImages(selection.entries, (imageModule) => ({
      uri: `bundle://asset-${imageModule}`,
      width: 256,
      height: 256,
    }));
    const station = selection.entries.find((entry) => entry.role === 'subway-station');
    const track = selection.entries.find((entry) => entry.role === 'subway-track');
    if (station === undefined || track === undefined) throw new Error('Missing transit assets.');

    expect(station).toMatchObject({ width: 256, height: 256, pixelRatio: 4 });
    expect(track).toMatchObject({ width: 256, height: 256, pixelRatio: 8 });
    expect(256 / station.pixelRatio).toBe(64);
    expect((256 / station.pixelRatio) * 0.6992).toBe(44.7488);
    expect(256 / track.pixelRatio).toBe(32);
    expect(images[station.logicalId]).toMatchObject({ source: { scale: 4 }, sdf: false });
    expect(images[track.logicalId]).toMatchObject({ source: { scale: 8 }, sdf: false });

    const scaleOneEntries = selection.entries.filter((entry) => entry.pixelRatio === 1);
    expect(scaleOneEntries).toHaveLength(4);
    for (const entry of scaleOneEntries) {
      expect(images[entry.logicalId]).toMatchObject({ source: { scale: 1 }, sdf: false });
    }
  });
});

describe('Native final user-approved theme interpreter', () => {
  it('matches Web exactly for station size and every subway width expression', () => {
    const mapped = mappedTheme();
    const nativePlan = createNativeUserApprovedThemeLayerPlan(mapped);
    const webPlan = createProviderThemeLayerPlan(mapped, {
      roadPatternsReady: true,
      subwayTrackPatternReady: true,
    });
    const expectedStationSize = [
      'interpolate',
      ['linear'],
      ['zoom'],
      13,
      0.2944,
      14,
      0.4048,
      15,
      0.552,
      16,
      0.6992,
      17,
      0.8832,
      19,
      0.9936,
    ];
    const expectedWidths = {
      shadow: ['interpolate', ['linear'], ['zoom'], 10, 3.9, 13, 6, 16, 9.9, 19, 13.6],
      casing: ['interpolate', ['linear'], ['zoom'], 10, 3.1, 13, 5.1, 16, 8.3, 19, 11.3],
      'route-color': ['interpolate', ['linear'], ['zoom'], 10, 1.4, 13, 2.6, 16, 5, 19, 7.2],
      track: ['interpolate', ['linear'], ['zoom'], 12.5, 8.1, 14, 9.8, 16, 13.2, 19, 17.8],
    } as const;

    const nativeStation = layer(nativePlan, 'pinpop-theme-subway-station');
    const webStation = layer(webPlan, 'pinpop-theme-subway-station');
    expect(nativeStation.layout?.['icon-size']).toEqual(expectedStationSize);
    expect(nativeStation.layout?.['icon-size']).toEqual(webStation.layout?.['icon-size']);

    for (const [suffix, expected] of Object.entries(expectedWidths)) {
      const nativeWidth = layer(nativePlan, `pinpop-theme-subway-${suffix}`).paint?.['line-width'];
      const webWidth = layer(webPlan, `pinpop-theme-subway-${suffix}`).paint?.['line-width'];
      expect(nativeWidth).toEqual(expected);
      expect(nativeWidth).toEqual(webWidth);
    }
  });

  it('preserves the canonical base order and places railway immediately before subway', () => {
    const plan = createNativeUserApprovedThemeLayerPlan(mappedTheme());
    const ids = plan.layers.map((candidate) => candidate.id);

    expect(ids.slice(0, 6)).toEqual([
      'pinpop-theme-background-base',
      'pinpop-theme-background-pattern',
      'pinpop-theme-water-base',
      'pinpop-theme-water-pattern',
      'pinpop-theme-water-outline',
      'pinpop-theme-waterway',
    ]);
    expect(ids.indexOf('pinpop-theme-road-tunnel-motorway-surface')).toBeLessThan(
      ids.indexOf('pinpop-theme-building-shadow'),
    );
    expect(ids.indexOf('pinpop-theme-building-outline')).toBeLessThan(
      ids.indexOf('pinpop-theme-road-ground-service-casing'),
    );
    expect(ids.indexOf('pinpop-theme-road-ground-motorway-highlight')).toBeLessThan(
      ids.indexOf('pinpop-theme-road-bridge-service-casing'),
    );
    expect(ids.indexOf('pinpop-theme-road-bridge-motorway-highlight')).toBeLessThan(
      ids.indexOf('pinpop-theme-railway-shadow'),
    );
    expect(ids.indexOf('pinpop-theme-railway-track') + 1).toBe(
      ids.indexOf('pinpop-theme-subway-shadow'),
    );
    expect(ids.at(-1)).toBe('pinpop-theme-subway-station');
    expect(ids.some((id) => id.includes('managed'))).toBe(false);
    expect(plan.diagnostics).toMatchObject({
      candidateId: MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.candidateId,
      manifestDigest: MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.manifestDigest,
      roadPatterns: '도로 재질 2/2 ON',
      subwayTrackPattern: '지하철 선로 재질 1/1 ON',
    });
  });

  it('uses canonical shoreline displacement and the approved building detail thresholds', () => {
    const plan = createNativeUserApprovedThemeLayerPlan(mappedTheme());
    const outline = layer(plan, 'pinpop-theme-water-outline');
    const shadow = layer(plan, 'pinpop-theme-building-shadow');
    const roof = layer(plan, 'pinpop-theme-building-roof');

    expect(outline.paint?.['line-offset']).toEqual([
      'interpolate',
      ['linear'],
      ['zoom'],
      8,
      0.05,
      13,
      0.2,
      17,
      0.6,
      19,
      0.8,
    ]);
    expect(roof.minzoom).toBe(13);
    expect(shadow.minzoom).toBe(16);
    expect(shadow.paint?.['fill-translate']).toEqual([3, 3]);
    expect(roof.filter).toContainEqual(['!=', ['get', 'underground'], true]);
  });

  it('groups road patterns, keeps tunnels solid and preserves actual pathway geometry', () => {
    const plan = createNativeUserApprovedThemeLayerPlan(mappedTheme());

    expect(layer(plan, 'pinpop-theme-road-ground-service-pattern').paint?.['line-pattern']).toBe(
      'pinpop-v3-road-walkway-biscuit-01',
    );
    expect(layer(plan, 'pinpop-theme-road-ground-tertiary-pattern').paint?.['line-pattern']).toBe(
      'pinpop-v3-road-walkway-biscuit-01',
    );
    expect(layer(plan, 'pinpop-theme-road-ground-secondary-pattern').paint?.['line-pattern']).toBe(
      'pinpop-v3-road-carriageway-honey-clay-01',
    );
    expect(
      plan.layers.some(
        (candidate) =>
          candidate.id.startsWith('pinpop-theme-road-tunnel-') && candidate.id.endsWith('-pattern'),
      ),
    ).toBe(false);
    expect(layer(plan, 'pinpop-theme-pathway-pattern')['source-layer']).toBe('pathway');
    expect(layer(plan, 'pinpop-theme-pathway-pattern').paint).not.toHaveProperty('line-dasharray');
    expect(layer(plan, 'pinpop-theme-road-ground-secondary-surface').minzoom).toBe(12);
  });

  it('uses the W8 GeoJSON colours and priorities below the exact Native subway recipe', () => {
    const mapped = mappedTheme();
    const plan = createNativeUserApprovedThemeLayerPlan(mapped);
    const shadow = layer(plan, 'pinpop-theme-subway-shadow');
    const track = layer(plan, 'pinpop-theme-subway-track');
    const station = layer(plan, 'pinpop-theme-subway-station');
    const railwayLayers = plan.layers.filter((candidate) =>
      candidate.id.startsWith('pinpop-theme-railway-'),
    );
    const presentation = mapped.urbanRailwayPresentation;
    const routeKeys = presentation.routes.map((route) => route.routeKey);

    expect(mapped.semanticSourceRecipes).toEqual({
      subway: { sourceId: 'requestLocalVector', sourceLayer: 'subway' },
    });
    expect(mapped.semanticSourceRecipes).not.toHaveProperty('railway');
    expect(mapped).not.toHaveProperty('railwayPresentation');
    expect(presentation).toMatchObject({
      revision: 'kr-capital-urban-railway-route-relation-v2',
      geometry: 'line',
      visualRecipeRole: 'subway-route',
      order: 'before-subway',
      source: { id: 'pinpop-urban-railway-routes-v2', type: 'geojson' },
    });
    expect(routeKeys).toEqual([
      'seoul-line-1',
      'seoul-line-3-ilsan',
      'seoul-line-4-korail',
      'gyeongui-jungang',
      'gyeongchun',
      'suin-bundang',
      'shinbundang',
      'gyeonggang',
      'seohae',
      'arex',
      'gtx-a',
    ]);

    expect(railwayLayers.map((candidate) => candidate.id)).toEqual([
      'pinpop-theme-railway-shadow',
      'pinpop-theme-railway-casing',
      'pinpop-theme-railway-route-color',
      'pinpop-theme-railway-track',
    ]);
    expect(railwayLayers.every((candidate) => candidate.source === presentation.source.id)).toBe(
      true,
    );
    expect(railwayLayers.every((candidate) => !('source-layer' in candidate))).toBe(true);
    expect(railwayLayers[0]?.filter).toEqual([
      'all',
      ['==', ['geometry-type'], 'LineString'],
      ['in', ['get', 'routeKey'], ['literal', routeKeys]],
    ]);
    expect(
      railwayLayers.every(
        (candidate) => JSON.stringify(candidate.layout?.['line-sort-key']) === '["get","priority"]',
      ),
    ).toBe(true);
    expect(layer(plan, 'pinpop-theme-railway-route-color').paint?.['line-color']).toEqual([
      'get',
      'colour',
    ]);
    expect(JSON.stringify(railwayLayers)).not.toMatch(
      /#159BC6|acceptedClasses|\"class\"|physical|bbox|within/,
    );
    for (const suffix of ['shadow', 'casing', 'route-color', 'track']) {
      const railway = layer(plan, `pinpop-theme-railway-${suffix}`);
      const subway = layer(plan, `pinpop-theme-subway-${suffix}`);
      expect(railway.type).toBe(subway.type);
      expect(railway.minzoom).toEqual(subway.minzoom);
      expect(railway.layout).toMatchObject({
        'line-cap': subway.layout?.['line-cap'],
        'line-join': subway.layout?.['line-join'],
        'line-sort-key': ['get', 'priority'],
      });
    }

    expect(shadow.paint?.['line-translate']).toEqual([0, 1]);
    expect(track.minzoom).toBe(12.5);
    expect(track.paint?.['line-width']).toEqual([
      'interpolate',
      ['linear'],
      ['zoom'],
      12.5,
      8.1,
      14,
      9.8,
      16,
      13.2,
      19,
      17.8,
    ]);
    expect(track.paint?.['line-offset']).toEqual([
      'interpolate',
      ['linear'],
      ['zoom'],
      10,
      ['*', ['coalesce', ['to-number', ['get', 'offset']], 0], 0.45],
      13,
      ['*', ['coalesce', ['to-number', ['get', 'offset']], 0], 0.75],
      16,
      ['*', ['coalesce', ['to-number', ['get', 'offset']], 0], 1.15],
      19,
      ['*', ['coalesce', ['to-number', ['get', 'offset']], 0], 1.5],
    ]);
    expect(String(JSON.stringify(track.filter))).not.toMatch(/construction.*true/);
    expect(station.layout?.['icon-image']).toBe(
      MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets.find(
        (asset) => asset.role === 'subway-station',
      )?.logicalId,
    );
    expect(station.layout?.['text-field']).toEqual([
      'coalesce',
      ['get', 'name:ko'],
      ['get', 'name_ko'],
      ['get', 'name'],
      ['get', 'name_en'],
      '',
    ]);
    expect(station.layout?.['text-anchor']).toBe('top');
    expect(station.layout?.['text-offset']).toEqual([0, 1.75]);
    expect(station.paint).toMatchObject({
      'text-color': '#4B382B',
      'text-halo-color': 'rgba(255,248,225,.98)',
      'text-halo-width': 2,
      'text-halo-blur': 0.35,
    });
  });

  it('keeps only the two approved transit tracks on the canonical line-pattern path', () => {
    const plan = createNativeUserApprovedThemeLayerPlan(mappedTheme());
    const id = 'pinpop-v3-public-transit-subway-track-01';
    const tracks = plan.layers.filter((candidate) => candidate.paint?.['line-pattern'] === id);
    expect(tracks.map((candidate) => candidate.id)).toEqual([
      'pinpop-theme-railway-track', 'pinpop-theme-subway-track',
    ]);
    for (const track of tracks) {
      expect(track.type).toBe('line');
      expect(track.minzoom).toBe(12.5);
      expect(track.paint?.['line-width']).toEqual([
        'interpolate', ['linear'], ['zoom'], 12.5, 8.1, 14, 9.8, 16, 13.2, 19, 17.8,
      ]);
      expect(track.paint?.['line-opacity']).toEqual(layer(plan, 'pinpop-theme-subway-track').paint?.['line-opacity']);
      expect(track.paint?.['line-offset']).toEqual(layer(plan, 'pinpop-theme-subway-track').paint?.['line-offset']);
      expect(track.filter).toBeDefined();
      expect(track.layout?.['line-cap']).toBe(layer(plan, 'pinpop-theme-subway-track').layout?.['line-cap']);
      expect(track.layout?.['line-join']).toBe(layer(plan, 'pinpop-theme-subway-track').layout?.['line-join']);
    }
    expect(tracks[0]?.source).toBe('pinpop-urban-railway-routes-v2');
    expect(tracks[0]).not.toHaveProperty('source-layer');
    expect(tracks[1]?.['source-layer']).toBe('subway');
    expect(plan.layers.some((candidate) =>
      candidate.type === 'symbol' && candidate.layout?.['symbol-placement'] === 'line' &&
      JSON.stringify(candidate.layout).includes(id))).toBe(false);
    const trackAsset = NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY.find(
      (entry) => entry.logicalId === id);
    expect(trackAsset).toMatchObject({
      width: 256, height: 256, pixelRatio: 8,
      sha256: '9a4bbc64032671af2c8d22ebad7c3d1cf8f6000c25ca9272fc132c2ba9e4d465',
    });
    expect(layer(plan, 'pinpop-theme-pathway-pattern').paint?.['line-pattern']).toBe(
      'pinpop-v3-road-walkway-biscuit-01',
    );
  });

  it('suppresses every accepted provider visual, including non-vector layers, before reveal', () => {
    const style = createUserApprovedProviderStyle();
    const snapshot = JSON.stringify(style);
    const mapped = mapRuntimeTheme(style);
    expect(mapped.kind).toBe('mapped');
    if (mapped.kind !== 'mapped') return;

    const applied = applyNativeUserApprovedTheme(style, mapped);
    expect(applied.kind).toBe('applied');
    expect(JSON.stringify(style)).toBe(snapshot);
    if (applied.kind !== 'applied') return;

    const providerLayers = applied.style.layers.slice(0, style.layers.length);
    expect(providerLayers).toHaveLength(style.layers.length);
    expect(
      providerLayers.every(
        (candidate) =>
          (candidate.layout as Readonly<Record<string, unknown>> | undefined)?.visibility ===
          'none',
      ),
    ).toBe(true);
    expect(providerLayers.map((candidate) => candidate.id)).toEqual(
      style.layers.map((candidate) => candidate.id),
    );
    expect(
      applied.style.layers.slice(style.layers.length).map((candidate) => candidate.id),
    ).toEqual(applied.plan.layers.map((candidate) => candidate.id));
    const { id: supplementSourceId, ...supplementSource } = mapped.urbanRailwayPresentation.source;
    const themedSources = applied.style.sources as Record<string, unknown>;
    expect(Object.keys(themedSources).filter((id) => id === supplementSourceId)).toEqual([
      supplementSourceId,
    ]);
    expect(themedSources[supplementSourceId]).toEqual(supplementSource);
    expect(style.sources).not.toHaveProperty(supplementSourceId);
  });

  it('fails closed on incomplete suppression, namespace collision and accessor-backed data', () => {
    const style = createUserApprovedProviderStyle();
    const mapped = mappedTheme();
    const firstSuppressionIndex = 0;
    expect(firstSuppressionIndex).toBeGreaterThanOrEqual(0);
    const incomplete = {
      ...mapped,
      providerLayerSuppressions: mapped.providerLayerSuppressions.filter(
        (_, index) => index !== firstSuppressionIndex,
      ),
    } as typeof mapped;
    expect(applyNativeUserApprovedTheme(style, incomplete)).toEqual({
      kind: 'rejected',
      reason: 'THEME_APPLICATION_FAILED',
    });

    const collidingSource = createUserApprovedProviderStyle();
    const colliding: MapVisualStyleDocument = {
      ...collidingSource,
      layers: [
        ...collidingSource.layers.slice(0, -1),
        { id: 'pinpop-theme-background-base', type: 'line', source: 'geojsonOverlay' },
      ],
    };
    expect(applyNativeUserApprovedTheme(colliding, mapped)).toEqual({
      kind: 'rejected',
      reason: 'THEME_APPLICATION_FAILED',
    });

    const sourceCollisionStyle = createUserApprovedProviderStyle();
    (sourceCollisionStyle.sources as Record<string, unknown>)[
      mapped.urbanRailwayPresentation.source.id
    ] = { type: 'geojson', data: { type: 'FeatureCollection', features: [] } };
    expect(applyNativeUserApprovedTheme(sourceCollisionStyle, mapped)).toEqual({
      kind: 'rejected',
      reason: 'THEME_APPLICATION_FAILED',
    });

    const accessorBacked = createUserApprovedProviderStyle();
    Object.defineProperty(accessorBacked.layers[0]!, 'layout', {
      get: () => ({}),
      enumerable: true,
    });
    expect(applyNativeUserApprovedTheme(accessorBacked, mapped)).toEqual({
      kind: 'rejected',
      reason: 'THEME_APPLICATION_FAILED',
    });
  });
});
