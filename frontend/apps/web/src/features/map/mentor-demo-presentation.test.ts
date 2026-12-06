import { lstatSync, readFileSync } from 'node:fs';

import {
  MENTOR_DEMO_MAP_METADATA_PROFILE,
  MENTOR_DEMO_MAP_RASTER_FORMAT,
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
  validateMentorDemoMapContract,
  validateMentorDemoMapRasterLoad,
  type MentorDemoMapMeasuredRaster,
} from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

import {
  INITIAL_WEB_MENTOR_DEMO_SELECTION,
  WEB_MENTOR_DEMO_FAVORITE_FILENAME,
  WEB_MENTOR_DEMO_MAP_ASSET_MANIFEST,
  WEB_MENTOR_DEMO_PINS,
  WEB_MENTOR_DEMO_PLACEHOLDER_FILENAME,
  consumeWebMentorDemoReturnFocus,
  findWebMentorDemoPin,
  returnWebMentorDemoSelectionToMap,
  selectWebMentorDemoPin,
  webMentorDemoAssetUrl,
} from './mentor-demo-presentation';

const PUBLIC_DIRECTORY = new URL('../../../public/', import.meta.url);
const LOCAL_MAP_CANVAS_SOURCE = readFileSync(
  new URL('./local-map-canvas.tsx', import.meta.url),
  'utf8',
);

function inspectPng(repositoryPath: string): MentorDemoMapMeasuredRaster {
  const file = new URL(repositoryPath, PUBLIC_DIRECTORY);
  const stat = lstatSync(file);
  const bytes = readFileSync(file);
  const chunkTypes: string[] = [];
  let offset = 8;

  if (!stat.isFile() || stat.isSymbolicLink()) {
    throw new Error(`Expected a regular non-symlink raster: ${repositoryPath}`);
  }

  while (offset < bytes.length) {
    const length = bytes.readUInt32BE(offset);
    chunkTypes.push(bytes.subarray(offset + 4, offset + 8).toString('ascii'));
    offset += 12 + length;
  }

  return {
    repositoryPath,
    fileInspection: { mode: 'lstat-no-follow', entryKind: 'regular-file' },
    format: MENTOR_DEMO_MAP_RASTER_FORMAT,
    encodedBytes: bytes.byteLength,
    pixelWidth: bytes.readUInt32BE(16),
    pixelHeight: bytes.readUInt32BE(20),
    frameCount: 1,
    metadataProfile: MENTOR_DEMO_MAP_METADATA_PROFILE,
    pngChunkInventoryComplete: true,
    observedPngChunkTypes: chunkTypes,
    disallowedMetadata: [],
  };
}

describe('Web memory-only mentor map presentation', () => {
  it('validates the three repository-synthetic pins and bounded thumbnail/placeholder files', () => {
    const measuredRasters = WEB_MENTOR_DEMO_MAP_ASSET_MANIFEST.assets.map((asset) =>
      inspectPng(asset.repositoryPath),
    );

    expect(
      validateMentorDemoMapContract({
        manifest: WEB_MENTOR_DEMO_MAP_ASSET_MANIFEST,
        measuredRasters,
        pins: WEB_MENTOR_DEMO_PINS,
      }),
    ).toEqual({
      kind: 'valid',
      stats: {
        pinCount: 3,
        rasterFileCount: 2,
        thumbnailCount: 1,
        encodedBytes: measuredRasters.reduce((sum, raster) => sum + raster.encodedBytes, 0),
        placeholderAssetId: 'mentor-demo-default-placeholder',
      },
    });
    expect(
      validateMentorDemoMapRasterLoad(WEB_MENTOR_DEMO_MAP_ASSET_MANIFEST, {
        viewportThumbnailRequests: 0,
        selectedThumbnailRequests: 1,
        prefetchRequests: 0,
        decodedRasters: [
          {
            assetId: 'mentor-demo-selected-acorn',
            pixelWidth: 256,
            pixelHeight: 256,
          },
        ],
      }),
    ).toEqual({ kind: 'valid', decodedRasterCount: 1, decodedPixels: 65_536 });
  });

  it('keeps selection, explicit return and one-shot focus restoration in memory', () => {
    const first = WEB_MENTOR_DEMO_PINS[0]!;
    const candidate = selectWebMentorDemoPin(first.pinId);
    const returned = returnWebMentorDemoSelectionToMap(candidate);

    expect(INITIAL_WEB_MENTOR_DEMO_SELECTION).toEqual({
      kind: 'map',
      selectedPinId: null,
      returnFocusPinId: null,
    });
    expect(candidate).toEqual({
      kind: 'candidate',
      selectedPinId: first.pinId,
      returnFocusPinId: first.pinId,
    });
    expect(returned).toEqual({
      kind: 'map',
      selectedPinId: first.pinId,
      returnFocusPinId: first.pinId,
    });
    expect(consumeWebMentorDemoReturnFocus(returned)).toEqual({
      kind: 'map',
      selectedPinId: first.pinId,
      returnFocusPinId: null,
    });
    expect(findWebMentorDemoPin('missing')).toBeNull();
  });

  it('uses only same-origin map-theme URLs and does not prefetch viewport thumbnails', () => {
    expect(webMentorDemoAssetUrl(WEB_MENTOR_DEMO_FAVORITE_FILENAME)).toBe(
      '/map-theme/pinpop-favorite-acorn-painted-v3.png',
    );
    expect(webMentorDemoAssetUrl(WEB_MENTOR_DEMO_PLACEHOLDER_FILENAME)).toBe(
      '/map-theme/default-placeholder.png',
    );
  });

  it('renders saved acorns through one GeoJSON source and MapLibre layers', () => {
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain(
      "export const SAVED_PLACE_MAP_SOURCE_ID = 'pinpop-saved-place-map-preview'",
    );
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("type: 'geojson'");
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("type: 'circle'");
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("type: 'symbol'");
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("'icon-image': favoriteAsset.logicalId");
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain(
      "export const SAVED_PLACE_MAP_LABEL_LAYER_ID = 'pinpop-saved-place-map-preview-label'",
    );
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain(
      "export const SAVED_PLACE_MAP_CLUSTER_LAYER_ID = 'pinpop-saved-place-map-preview-cluster'",
    );
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("'pinpop-saved-place-map-preview-cluster-count'");
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain('export const SAVED_PLACE_MAP_LABEL_MIN_ZOOM = 17');
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain('export const SAVED_PLACE_MAP_PIN_MIN_ZOOM = 15');
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain(
      'export const SAVED_PLACE_MAP_CLUSTER_MAX_ZOOM = SAVED_PLACE_MAP_PIN_MIN_ZOOM - 1',
    );
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain('cluster: true');
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain('clusterMaxZoom: SAVED_PLACE_MAP_CLUSTER_MAX_ZOOM');
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain('clusterRadius: SAVED_PLACE_MAP_CLUSTER_RADIUS');
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain('maxzoom: SAVED_PLACE_MAP_PIN_MIN_ZOOM');
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("['get', 'point_count_abbreviated']");
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("'circle-color': SAVED_PLACE_MAP_CLUSTER_FILL");
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain(
      "'circle-stroke-color': SAVED_PLACE_MAP_CLUSTER_OUTLINE",
    );
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("'text-color': SAVED_PLACE_MAP_CLUSTER_TEXT");
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain(
      'const SAVED_PLACE_MAP_CLUSTER_FILL = lightTokens.color.categoryCafeFill',
    );
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain(
      'const SAVED_PLACE_MAP_CLUSTER_OUTLINE = lightTokens.color.categoryCafeInk',
    );
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain(
      'const SAVED_PLACE_MAP_CLUSTER_TEXT = lightTokens.color.categoryCafeInk',
    );
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("'1'");
    expect(LOCAL_MAP_CANVAS_SOURCE).not.toContain("'1개'");
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain('.getClusterExpansionZoom(clusterId)');
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain('overlayMap.easeTo({');
    expect(LOCAL_MAP_CANVAS_SOURCE.match(/minzoom: SAVED_PLACE_MAP_PIN_MIN_ZOOM/g)).toHaveLength(2);
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain(
      "'text-field': createSavedPlaceLabelExpression(collection)",
    );
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("'text-anchor': 'center'");
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("'text-offset': [0, -3.45]");
    expect(LOCAL_MAP_CANVAS_SOURCE).not.toContain("'BAKERY'");
    expect(LOCAL_MAP_CANVAS_SOURCE).not.toContain('SAVED_PLACE_MAP_BAKERY_CATEGORY');
    expect(LOCAL_MAP_CANVAS_SOURCE).not.toContain('createFavoriteMarkerElement');
  });

  it('keeps validation DOM markers out of the saved product overlay branch', () => {
    const validationStart = LOCAL_MAP_CANVAS_SOURCE.indexOf("if (overlayMode === 'validation') {");
    const savedStart = LOCAL_MAP_CANVAS_SOURCE.indexOf(
      'const registerSavedLayers =',
      validationStart,
    );
    const savedEnd = LOCAL_MAP_CANVAS_SOURCE.indexOf('syncSavedOverlayRef.current =', savedStart);
    const validationBranch = LOCAL_MAP_CANVAS_SOURCE.slice(validationStart, savedStart);
    const savedBranch = LOCAL_MAP_CANVAS_SOURCE.slice(savedStart, savedEnd);

    expect(validationBranch).toContain('new maplibre.Marker');
    expect(savedBranch).not.toContain('new maplibre.Marker');
    expect(savedBranch).not.toContain('primitive-fallback');
    expect(savedBranch).not.toMatch(/getBoundingClientRect|markerIndex|index \* 56/);
  });

  it('uses the approved acorn scale and anchor without zoom-specific compensation', () => {
    expect(MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.favorite).toMatchObject({
      anchor: 'bottom',
      defaultScale: 0.48,
      allowOverlap: true,
      ignorePlacement: true,
    });
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("'icon-size': favorite.defaultScale");
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("'icon-anchor': favorite.anchor");
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("'icon-allow-overlap': favorite.allowOverlap");
    expect(LOCAL_MAP_CANVAS_SOURCE).toContain("'icon-ignore-placement': favorite.ignorePlacement");
    expect(LOCAL_MAP_CANVAS_SOURCE).not.toMatch(
      /MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_(?:SELECTION|SEED)|getZoom|zoom-specific|measureText|getBoundingClientRect/,
    );
  });
});
