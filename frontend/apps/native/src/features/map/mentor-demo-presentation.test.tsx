import { readFileSync } from 'node:fs';
import { createElement, Fragment, type ReactNode } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

import {
  MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT,
  MENTOR_DEMO_MAP_OVERLAY_PLACEMENT,
  MENTOR_DEMO_MAP_METADATA_PROFILE,
  MENTOR_DEMO_MAP_RASTER_FORMAT,
  validateMentorDemoMapContract,
  validateMentorDemoMapRasterLoad,
  type MentorDemoMapMeasuredRaster,
} from '@pinpop/shared';
import { describe, expect, it, vi } from 'vitest';

vi.mock('react-native', async () => {
  const actual = await import('react-native-web');
  return {
    ...actual,
    AccessibilityInfo: {
      announceForAccessibility: () => undefined,
      sendAccessibilityEvent: () => undefined,
      setAccessibilityFocus: () => undefined,
    },
    InteractionManager: {
      runAfterInteractions: (callback: () => void) => {
        callback();
        return { cancel: () => undefined };
      },
    },
    findNodeHandle: () => 1,
  };
});

vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ bottom: 34, left: 0, right: 0, top: 0 }),
}));

vi.mock('@maplibre/maplibre-react-native', () => ({
  Camera: () => null,
  GeoJSONSource: ({ children }: { readonly children?: ReactNode }) =>
    createElement(Fragment, null, children),
  Images: () => null,
  Layer: () => null,
  Map: ({ children }: { readonly children?: ReactNode }) =>
    createElement('div', { 'data-testid': 'maplibre-map' }, children),
  Marker: ({ children }: { readonly children?: ReactNode }) =>
    createElement(Fragment, null, children),
}));

import {
  MentorDemoPlaceCandidateScreen,
  mentorDemoCandidateBottomPadding,
} from '../place-candidate-selection/mentor-demo-place-candidate-screen';
import { LocalMapCanvas } from './local-map-canvas';
import { createNativeMapPresentation } from './native-map-model';
import {
  INITIAL_NATIVE_MENTOR_DEMO_SELECTION,
  NATIVE_MENTOR_DEMO_MAP_ASSET_MANIFEST,
  NATIVE_MENTOR_DEMO_PINS,
  consumeNativeMentorDemoReturnFocus,
  findNativeMentorDemoPin,
  returnNativeMentorDemoSelectionToMap,
  selectNativeMentorDemoPin,
} from './mentor-demo-presentation';
import candidateScreenSource from '../place-candidate-selection/mentor-demo-place-candidate-screen.tsx?raw';
import localMapCanvasSource from './local-map-canvas.tsx?raw';

const NATIVE_ASSET_DIRECTORY = new URL('../../../assets/', import.meta.url);

function inspectPng(repositoryPath: string): MentorDemoMapMeasuredRaster {
  const bytes = readFileSync(new URL(repositoryPath, NATIVE_ASSET_DIRECTORY));
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const chunkTypes: string[] = [];
  let offset = 8;

  while (offset < bytes.length) {
    const length = view.getUint32(offset);
    chunkTypes.push(String.fromCharCode(...bytes.subarray(offset + 4, offset + 8)));
    offset += 12 + length;
  }

  return {
    repositoryPath,
    fileInspection: { mode: 'lstat-no-follow', entryKind: 'regular-file' },
    format: MENTOR_DEMO_MAP_RASTER_FORMAT,
    encodedBytes: bytes.byteLength,
    pixelWidth: view.getUint32(16),
    pixelHeight: view.getUint32(20),
    frameCount: 1,
    metadataProfile: MENTOR_DEMO_MAP_METADATA_PROFILE,
    pngChunkInventoryComplete: true,
    observedPngChunkTypes: chunkTypes,
    disallowedMetadata: [],
  };
}

describe('Native memory-only mentor map presentation', () => {
  it('validates three repository-synthetic pins and the selected/placeholder raster pair', () => {
    const measuredRasters = NATIVE_MENTOR_DEMO_MAP_ASSET_MANIFEST.assets.map((asset) =>
      inspectPng(asset.repositoryPath),
    );

    expect(
      validateMentorDemoMapContract({
        manifest: NATIVE_MENTOR_DEMO_MAP_ASSET_MANIFEST,
        measuredRasters,
        pins: NATIVE_MENTOR_DEMO_PINS,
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
      validateMentorDemoMapRasterLoad(NATIVE_MENTOR_DEMO_MAP_ASSET_MANIFEST, {
        viewportThumbnailRequests: 0,
        selectedThumbnailRequests: 1,
        prefetchRequests: 0,
        decodedRasters: [
          { assetId: 'mentor-demo-selected-acorn', pixelWidth: 256, pixelHeight: 256 },
        ],
      }),
    ).toEqual({ kind: 'valid', decodedRasterCount: 1, decodedPixels: 65_536 });
  });

  it('keeps selection, explicit return and one-shot focus restoration in memory', () => {
    const first = NATIVE_MENTOR_DEMO_PINS[0]!;
    const candidate = selectNativeMentorDemoPin(first.pinId);
    const returned = returnNativeMentorDemoSelectionToMap(candidate);

    expect(INITIAL_NATIVE_MENTOR_DEMO_SELECTION).toEqual({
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
    expect(consumeNativeMentorDemoReturnFocus(returned)).toEqual({
      kind: 'map',
      selectedPinId: first.pinId,
      returnFocusPinId: null,
    });
    expect(findNativeMentorDemoPin('missing')).toBeNull();
    expect(() => selectNativeMentorDemoPin('missing')).toThrow('Unknown mentor demo pin.');
  });

  it('renders three accessible favorite controls from one decorative acorn module', () => {
    const selected = NATIVE_MENTOR_DEMO_PINS[1]!;
    const markup = renderToStaticMarkup(
      <LocalMapCanvas
        presentation={createNativeMapPresentation('ready')}
        rendererRevision={0}
        favoritePins={NATIVE_MENTOR_DEMO_PINS}
        selectedFavoritePinId={selected.pinId}
        onFavoriteActivate={() => undefined}
        onReady={() => undefined}
        onRendererError={() => undefined}
      />,
    );

    for (const pin of NATIVE_MENTOR_DEMO_PINS) {
      expect(markup).toContain(`data-testid="mentor-demo-favorite-${pin.pinId}"`);
    }
    expect(markup).toContain(`${selected.displayName} 찜한 장소`);
    expect(markup.match(/data-testid="mentor-demo-favorite-image"/g)).toHaveLength(3);
    expect(localMapCanvasSource).toContain('source={NATIVE_MENTOR_DEMO_FAVORITE_MODULE}');
    expect(localMapCanvasSource).toContain('height: 56');
    expect(localMapCanvasSource).toContain('width: 56');
    expect(localMapCanvasSource).toContain('accessible={false}');
    expect(localMapCanvasSource).toContain('accessibilityState={{ selected }}');
    expect(localMapCanvasSource).toContain('.favorite.selectedScale');
    expect(localMapCanvasSource).toContain('.favorite.defaultScale');
    expect(localMapCanvasSource).toContain('setImageFailed(true)');
    expect(localMapCanvasSource).toContain('mentor-demo-favorite-primitive');
    expect(localMapCanvasSource).toContain('AccessibilityInfo.setAccessibilityFocus(target)');
    expect(localMapCanvasSource).toContain('!returnFocusReady || !providerMapRevealed');
  });

  it('uses the Shared final favorite hotspot with a bottom-anchored outer control', () => {
    const { favorite } = MENTOR_DEMO_MAP_OVERLAY_PLACEMENT;
    const markerAnchor = [
      MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.favoriteOuterSize / 2,
      MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.favoriteOuterSize,
    ] as const;

    expect(favorite.outerPosition.left + favorite.logicalHotspot[0]).toBe(markerAnchor[0]);
    expect(favorite.outerPosition.top + favorite.logicalHotspot[1]).toBe(markerAnchor[1]);
    expect(favorite.transformOrigin).toEqual(favorite.logicalHotspot);

    for (const scale of [0.1, 0.48, 0.62, 1, 2.5]) {
      expect([
        favorite.outerPosition.left +
          favorite.transformOrigin[0] +
          (favorite.logicalHotspot[0] - favorite.transformOrigin[0]) * scale,
        favorite.outerPosition.top +
          favorite.transformOrigin[1] +
          (favorite.logicalHotspot[1] - favorite.transformOrigin[1]) * scale,
      ]).toEqual(markerAnchor);
    }

    expect(localMapCanvasSource).toContain('MENTOR_DEMO_MAP_OVERLAY_PLACEMENT');
    expect(localMapCanvasSource).toContain('.favorite.outerPosition.left');
    expect(localMapCanvasSource).toContain('.favorite.outerPosition.top');
    expect(localMapCanvasSource).toContain('.favorite.transformOrigin[0]');
    expect(localMapCanvasSource).toContain('lngLat={pin.anchor}');
    expect(localMapCanvasSource).toContain('.favorite.anchor}');
    expect(localMapCanvasSource).not.toMatch(
      /MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_(?:SELECTION|SEED)|measure|zoom-specific/,
    );
  });

  it('renders the selected candidate and closes image failure through placeholder then primitive', () => {
    const pin = NATIVE_MENTOR_DEMO_PINS[0]!;
    const markup = renderToStaticMarkup(
      <MentorDemoPlaceCandidateScreen pin={pin} onReturnToMap={() => undefined} />,
    );

    expect(markup).toContain('data-testid="mentor-demo-place-candidate"');
    expect(markup).toContain('data-testid="mentor-demo-thumbnail-selected"');
    expect(markup).toContain(pin.displayName);
    expect(markup).toContain('지도로 돌아가기');
    expect(markup).toContain('현재 앱 메모리에만 남으며 저장되지 않습니다.');
    expect(candidateScreenSource).toContain("current === 'selected' ? 'placeholder' : 'primitive'");
    expect(candidateScreenSource).toContain('testID="mentor-demo-thumbnail-primitive"');
    expect(candidateScreenSource).toContain('accessible={false}');
    expect(candidateScreenSource).toContain("sendAccessibilityEvent(headingRef.current, 'focus')");
  });

  it('keeps the candidate return action outside the bottom gesture inset', () => {
    expect(mentorDemoCandidateBottomPadding(0)).toBe(24);
    expect(mentorDemoCandidateBottomPadding(34)).toBe(34);
    expect(candidateScreenSource).toContain('const insets = useSafeAreaInsets();');
    expect(candidateScreenSource).toContain(
      'paddingBottom: mentorDemoCandidateBottomPadding(insets.bottom)',
    );
  });
});
