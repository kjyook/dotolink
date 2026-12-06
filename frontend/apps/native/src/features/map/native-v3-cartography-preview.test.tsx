import { describe, expect, it, vi } from 'vitest';

vi.mock('react-native', async () => {
  const runtime = await import('react-native-web');
  const image = runtime.Image as unknown as Record<string, unknown>;
  Object.defineProperty(image, 'resolveAssetSource', {
    configurable: true,
    value: (imageModule: number) => ({ uri: `bundle://asset-${imageModule}` }),
  });
  return { ...runtime, Image: runtime.Image };
});

vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 0, bottom: 0, left: 0, right: 0 }),
}));

const providerCalls = vi.hoisted(() => ({ config: 0, key: 0, styleHook: 0 }));

vi.mock('./basemap-env', () => ({
  readNativeBasemapConfig: () => {
    providerCalls.config += 1;
    throw new Error('provider config must not run in the preview path');
  },
  readNativeMapTilerApiKey: () => {
    providerCalls.key += 1;
    throw new Error('provider key must not run in the preview path');
  },
}));

vi.mock('./native-provider-style', () => ({
  useNativeProviderStyle: () => {
    providerCalls.styleHook += 1;
    throw new Error('provider style hook must not run in the preview path');
  },
}));

const rendererCalls = vi.hoisted(() => ({
  images: [] as Record<string, unknown>[],
  layers: [] as Record<string, unknown>[],
  maps: [] as Record<string, unknown>[],
  markers: [] as Record<string, unknown>[],
  network: [] as boolean[],
  sources: [] as Record<string, unknown>[],
  transforms: [] as Record<string, unknown>[],
}));

vi.mock('@maplibre/maplibre-react-native', async () => {
  const React = await import('react');
  const capture = (collection: Record<string, unknown>[], name: string) =>
    function RendererDouble(props: Record<string, unknown>) {
      collection.push(props);
      return React.createElement('div', { 'data-mlrn': name }, props.children as React.ReactNode);
    };
  const passthrough = (name: string) =>
    function RendererDouble(props: Record<string, unknown>) {
      return React.createElement('div', { 'data-mlrn': name }, props.children as React.ReactNode);
    };

  return {
    Camera: passthrough('camera'),
    GeoJSONSource: capture(rendererCalls.sources, 'source'),
    Images: capture(rendererCalls.images, 'images'),
    Layer: capture(rendererCalls.layers, 'layer'),
    Map: capture(rendererCalls.maps, 'map'),
    Marker: capture(rendererCalls.markers, 'marker'),
    NetworkManager: {
      setConnected: (connected: boolean) => rendererCalls.network.push(connected),
    },
    TransformRequestManager: {
      addUrlTransform: (options: Record<string, unknown>) => {
        rendererCalls.transforms.push(options);
        return String(options.id);
      },
      removeUrlTransform: (id: string) => rendererCalls.transforms.push({ remove: id }),
    },
  };
});

import {
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
  type MapVisualStyleDocument,
} from '@pinpop/shared';
import { renderToStaticMarkup } from 'react-dom/server';

import { MapValidationScreen } from './map-validation-screen';
import featurePublicEntrySource from './index.ts?raw';
import localMapCanvasSource from './local-map-canvas.tsx?raw';
import { NATIVE_MENTOR_DEMO_PINS } from './mentor-demo-presentation';
import { NATIVE_USER_LOCATION_SQUIRREL_MANIFEST } from './native-user-location-asset';
import {
  NativeV3CartographyPreview,
  requestNativeV3PreviewZoom16,
} from './native-v3-cartography-preview';
import previewSource from './native-v3-cartography-preview.tsx?raw';
import screenSource from './map-validation-screen.tsx?raw';

function resetCalls(): void {
  providerCalls.config = 0;
  providerCalls.key = 0;
  providerCalls.styleHook = 0;
  rendererCalls.images.length = 0;
  rendererCalls.layers.length = 0;
  rendererCalls.maps.length = 0;
  rendererCalls.markers.length = 0;
  rendererCalls.network.length = 0;
  rendererCalls.sources.length = 0;
  rendererCalls.transforms.length = 0;
}

function withDevelopmentRuntime<T>(run: () => T, enabled = true): T {
  const previous = Object.getOwnPropertyDescriptor(globalThis, '__DEV__');

  Object.defineProperty(globalThis, '__DEV__', {
    value: enabled,
    configurable: true,
  });

  try {
    return run();
  } finally {
    if (previous === undefined) {
      Reflect.deleteProperty(globalThis, '__DEV__');
    } else {
      Object.defineProperty(globalThis, '__DEV__', previous);
    }
  }
}

describe('Native zero-network V3 validation preview', () => {
  it('starts at a development-only chooser without touching provider inputs', () => {
    resetCalls();

    const markup = withDevelopmentRuntime(() => renderToStaticMarkup(<MapValidationScreen />));

    expect(markup).toContain('map-validation-mode-chooser');
    expect(markup).toContain('V3 지도 미리보기');
    expect(markup).toContain('현재 위치 다람쥐 미리보기');
    expect(markup).toContain('기존 Map Lab');
    expect(providerCalls).toEqual({ config: 0, key: 0, styleHook: 0 });
    expect(rendererCalls.maps).toHaveLength(0);
    expect(rendererCalls.transforms).toEqual([]);
  });

  it('shows the exact app-local squirrel over the approved map without a real location request', () => {
    resetCalls();

    const markup = renderToStaticMarkup(
      <NativeV3CartographyPreview showSyntheticUserLocation onExit={() => undefined} />,
    );

    expect(markup).toContain('현재 위치 다람쥐 미리보기');
    expect(markup).toContain('다람쥐 asset 실패 fixture');
    expect(markup).toContain('Provider 요청과 실제 위치 요청은 만들지 않습니다.');
    expect(providerCalls).toEqual({ config: 0, key: 0, styleHook: 0 });
    expect(rendererCalls.maps).toHaveLength(1);
    expect(rendererCalls.images).toHaveLength(2);
    expect(Object.keys(rendererCalls.images[1]?.images as Record<string, unknown>)).toEqual([
      NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.logicalId,
    ]);
    expect(rendererCalls.images[1]?.registrationId).toBe('pinpop-user-location-squirrel-0');
    expect(previewSource).toContain('NATIVE_USER_LOCATION_SQUIRREL_LAYER_LAYOUT');
    expect(previewSource).toContain('PREVIEW_USER_LOCATION_FIXTURE');
    expect(previewSource).not.toContain('transform: [{ scale: 0.72 }]');
    expect(previewSource).not.toContain('<UserLocation');
  });

  it('offers exact favorite fixtures only in development and feeds the existing selection path', () => {
    resetCalls();

    const developmentMarkup = withDevelopmentRuntime(() =>
      renderToStaticMarkup(<NativeV3CartographyPreview onExit={() => undefined} />),
    );

    expect(developmentMarkup).toContain('기본 fixture');
    expect(developmentMarkup).toContain('선택 fixture');
    expect(developmentMarkup).toContain('Zoom 16');
    expect(previewSource).toContain(
      "const PREVIEW_SELECTED_FAVORITE_PIN_ID = 'synthetic-seoul-cafe-01';",
    );
    expect(previewSource).toContain('onPress={() => setSelectedFavoritePinId(null)}');
    expect(previewSource).toContain(
      'onPress={() => setSelectedFavoritePinId(PREVIEW_SELECTED_FAVORITE_PIN_ID)}',
    );
    expect(previewSource).toContain('selectedFavoritePinId={selectedFavoritePinId}');
    expect(previewSource).toContain('onFavoriteActivate={setSelectedFavoritePinId}');
    expect(previewSource).toContain('selected={selectedFavoritePinId === pin.pinId}');
    expect(previewSource).toContain('onActivate={() => onFavoriteActivate(pin.pinId)}');
    expect(providerCalls).toEqual({ config: 0, key: 0, styleHook: 0 });

    resetCalls();

    const productionMarkup = withDevelopmentRuntime(
      () => renderToStaticMarkup(<NativeV3CartographyPreview onExit={() => undefined} />),
      false,
    );

    expect(productionMarkup).not.toContain('기본 fixture');
    expect(productionMarkup).not.toContain('선택 fixture');
    expect(productionMarkup).not.toContain('Zoom 16');
    expect(providerCalls).toEqual({ config: 0, key: 0, styleHook: 0 });
    expect(previewSource).not.toMatch(
      /fetch\s*\(|LocationManager|createNativeUserLocationRuntimePort/,
    );
    expect(featurePublicEntrySource).not.toContain('NativeV3CartographyPreview');
  });

  it('requests exact zoom 16 through the public CameraRef without changing initial camera state', () => {
    const zoomTo = vi.fn();
    const camera = { zoomTo };

    requestNativeV3PreviewZoom16(camera);
    requestNativeV3PreviewZoom16(camera);
    requestNativeV3PreviewZoom16(null);

    expect(zoomTo).toHaveBeenCalledTimes(2);
    expect(zoomTo).toHaveBeenNthCalledWith(1, 16, { duration: 0 });
    expect(zoomTo).toHaveBeenNthCalledWith(2, 16, { duration: 0 });
    expect(previewSource).toContain('label="Zoom 16"');
    expect(previewSource).toContain(
      'onPress={() => requestNativeV3PreviewZoom16(cameraRef.current)}',
    );
    expect(previewSource).toContain('camera?.zoomTo(16, { duration: 0 });');
    expect(previewSource).toContain(
      'initialViewState={{ ...createNativeMapInitialViewState(), zoom: 13.5 }}',
    );
    expect(featurePublicEntrySource).not.toContain('requestNativeV3PreviewZoom16');
  });

  it('mounts only a local object style, bundled Images and semantic fixture layers', () => {
    resetCalls();

    const markup = renderToStaticMarkup(<NativeV3CartographyPreview onExit={() => undefined} />);

    expect(markup).toContain('native-v3-cartography-preview');
    expect(markup).toContain('Zoom 13.50');
    expect(markup).toContain('Provider 요청과 실제 위치 요청은 만들지 않습니다.');
    expect(markup.match(/data-testid="mentor-demo-favorite-image"/g)).toHaveLength(3);
    expect(providerCalls).toEqual({ config: 0, key: 0, styleHook: 0 });
    expect(rendererCalls.maps).toHaveLength(1);
    expect(rendererCalls.markers).toHaveLength(3);
    expect(rendererCalls.images).toHaveLength(1);
    expect(rendererCalls.markers.map((marker) => marker.lngLat)).toEqual(
      NATIVE_MENTOR_DEMO_PINS.map((pin) => pin.anchor),
    );
    expect(rendererCalls.markers.map((marker) => marker.anchor)).toEqual(
      NATIVE_MENTOR_DEMO_PINS.map(() => MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.favorite.anchor),
    );
    expect(localMapCanvasSource).toContain(
      'MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.favorite.defaultScale',
    );
    expect(localMapCanvasSource).toContain(
      'MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.favorite.selectedScale',
    );
    expect(localMapCanvasSource).toContain(
      'MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.favorite.outerPosition.left',
    );
    expect(localMapCanvasSource).toContain(
      'MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.favorite.outerPosition.top',
    );
    expect(localMapCanvasSource).toContain(
      'MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.favorite.transformOrigin[0]',
    );
    expect(localMapCanvasSource).toContain('onPress={onActivate}');

    const mapStyle = rendererCalls.maps[0]?.mapStyle as MapVisualStyleDocument;
    expect(mapStyle.version).toBe(8);
    expect(mapStyle.sources).toEqual({});
    expect(mapStyle).not.toHaveProperty('sprite');
    expect(mapStyle).not.toHaveProperty('glyphs');

    const imageIds = Object.keys(rendererCalls.images[0]?.images as Record<string, unknown>).sort();
    const expectedImageIds = MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets
      .filter((asset) => asset.role !== 'favorite-marker')
      .map((asset) => asset.logicalId)
      .sort();
    expect(imageIds).toEqual(expectedImageIds);
    expect(rendererCalls.images[0]?.registrationId).toBe('pinpop-v3-registration-0');
    expect(rendererCalls.images[0]?.onImageRegistration).toEqual(expect.any(Function));
    expect(rendererCalls.maps[0]?.onDidFinishLoadingStyle).toEqual(expect.any(Function));
    expect(rendererCalls.maps[0]?.onDidFinishRenderingFrame).toEqual(expect.any(Function));
    expect(rendererCalls.maps[0]?.onDidFinishRenderingFrameFully).toEqual(expect.any(Function));
    expect(rendererCalls.maps[0]?.onRegionIsChanging).toEqual(expect.any(Function));
    expect(rendererCalls.maps[0]?.onRegionDidChange).toEqual(expect.any(Function));

    const layerIds = rendererCalls.layers.map((layer) => layer.id);
    expect(layerIds).toEqual(
      expect.arrayContaining([
        'preview-pinpop-theme-background-base',
        'preview-pinpop-theme-background-pattern',
        'preview-pinpop-theme-water-pattern',
        'preview-pinpop-theme-building-roof',
        'preview-pinpop-theme-road-ground-primary-pattern',
        'preview-pinpop-theme-pathway-pattern',
        'pinpop-theme-railway-track',
        'pinpop-theme-subway-track',
        'preview-pinpop-theme-subway-station',
      ]),
    );

    const orderedLayerIds = [
      'preview-pinpop-theme-background-base',
      'preview-pinpop-theme-water-pattern',
      'preview-pinpop-theme-building-roof',
      'preview-pinpop-theme-road-ground-primary-pattern',
      'pinpop-theme-railway-track',
      'pinpop-theme-subway-track',
      'preview-pinpop-theme-subway-station',
    ];
    for (let index = 1; index < orderedLayerIds.length; index += 1) {
      expect(layerIds.indexOf(orderedLayerIds[index]!)).toBeGreaterThan(
        layerIds.indexOf(orderedLayerIds[index - 1]!),
      );
    }

    for (let index = 1; index < rendererCalls.layers.length; index += 1) {
      expect(rendererCalls.layers[index]?.afterId).toBe(rendererCalls.layers[index - 1]?.id);
    }
    expect(rendererCalls.layers[0]?.afterId).toBeUndefined();
    for (const id of ['pinpop-theme-railway-track', 'pinpop-theme-subway-track']) {
      const track = rendererCalls.layers.find((candidate) => candidate.id === id);
      expect(track?.type).toBe('line');
      expect((track?.paint as Record<string, unknown>)['line-pattern']).toBe(
        'pinpop-v3-public-transit-subway-track-01',
      );
      expect((track?.paint as Record<string, unknown>)['line-width']).toEqual([
        'interpolate', ['linear'], ['zoom'], 12.5, 8.1, 14, 9.8, 16, 13.2, 19, 17.8,
      ]);
    }
    expect(layerIds).not.toContain('preview-pinpop-theme-railway-track');
    expect(layerIds).not.toContain('preview-pinpop-theme-subway-track');

    const stationLayout = rendererCalls.layers.find(
      (layer) => layer.id === 'preview-pinpop-theme-subway-station',
    )?.layout as Record<string, unknown>;
    expect(stationLayout['icon-image']).toBe('pinpop-theme-subway-station-acorn-gateway-s3-v1');
    expect(stationLayout['icon-size']).toEqual([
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
    ]);
    expect((256 / 4) * 0.6992).toBe(44.7488);
    expect(stationLayout['icon-padding']).toEqual([6, 6, 6, 6]);
    expect(stationLayout).not.toHaveProperty('text-field');
    expect(layerIds).not.toContain('pinpop-native-v3-preview-poi');
  });

  it('contains every required local geometry and closes image failure to local fallback', () => {
    resetCalls();
    renderToStaticMarkup(<NativeV3CartographyPreview onExit={() => undefined} />);

    const fixtureSource = rendererCalls.sources.find(
      (source) => source.id === 'pinpop-native-v3-preview-fixture',
    );
    const features = (fixtureSource?.data as GeoJSON.FeatureCollection).features;
    const fixtureNames = features.map((feature) => feature.properties?.fixture);
    const subway = features.find((feature) => feature.properties?.fixture === 'rail');
    const railway = features.find((feature) => feature.properties?.fixture === 'railway');
    const railwayRouteColourLayer = rendererCalls.layers.find(
      (layer) => layer.id === 'preview-pinpop-theme-railway-route-color',
    );
    const park = features.find(
      (feature) => feature.properties?.fixture === 'park-converged-to-land',
    );
    const tunnel = features.find((feature) => feature.properties?.fixture === 'cross-junction');
    const bridge = features.find((feature) => feature.properties?.fixture === 'roundabout');

    expect(fixtureNames).toEqual(
      expect.arrayContaining([
        'lake',
        'park-converged-to-land',
        'building-west',
        'straight',
        'curve',
        't-junction',
        'cross-junction',
        'roundabout',
        'footway',
        'stream',
        'suppressed-poi',
        'station',
        'rail',
        'railway',
        'subway-curve',
        'subway-cross-a',
        'subway-cross-b',
        'subway-offset-0',
        'subway-offset-4',
        'railway-curve',
      ]),
    );
    expect(subway?.properties).toMatchObject({ colour: '#2F6BB2', offset: 1 });
    expect(railway?.properties).toMatchObject({
      previewSourceLayer: 'railway',
      class: 'rail',
      routeKey: 'seoul-line-1',
      colour: '#004A85',
      priority: 10,
    });
    const transitFixtures = features.filter((feature) =>
      ['subway', 'railway'].includes(String(feature.properties?.previewSourceLayer)));
    expect(transitFixtures.map((feature) => feature.properties?.offset)).toEqual(
      expect.arrayContaining([0, 1, 2, 3, 4]),
    );
    expect(transitFixtures.every((feature) => feature.geometry.type === 'LineString')).toBe(true);
    const seam = transitFixtures.find((feature) => feature.properties?.fixture === 'rail');
    expect((seam?.geometry as GeoJSON.LineString).coordinates[1]![0]! -
      (seam?.geometry as GeoJSON.LineString).coordinates[0]![0]!).toBeGreaterThan(0.02);
    expect(previewSource).toContain("id === 'pinpop-theme-subway-track'");
    expect(previewSource).toContain("id === 'pinpop-theme-railway-track'");
    expect(JSON.stringify(railwayRouteColourLayer?.filter)).toContain('seoul-line-1');
    expect((railwayRouteColourLayer?.layout as Record<string, unknown>)['line-sort-key']).toEqual([
      'get',
      'priority',
    ]);
    expect((railwayRouteColourLayer?.paint as Record<string, unknown>)['line-color']).toEqual([
      'get',
      'colour',
    ]);
    expect(park?.properties).toMatchObject({ previewSourceLayer: 'grass' });
    expect(tunnel?.properties).toMatchObject({ brunnel: 'tunnel' });
    expect(bridge?.properties).toMatchObject({ brunnel: 'bridge' });
    expect(previewSource).toContain('onImageMissing={onFailure}');
    expect(previewSource).toContain('projectMapThemeRuntimeStyle(PREVIEW_SYNTHETIC_STYLE)');
    expect(previewSource).toContain('mapMentorDemoUrbanRailwayRuntimeStyleTheme({');
    expect(previewSource).toContain('applyNativeUserApprovedTheme(');
    expect(previewSource).not.toContain('PINPOP_V3_CARTOGRAPHY_ROLE_ASSET_IDS');
    expect(previewSource).toContain('DEVELOPMENT_INVALID_IMAGE_SOURCE');
    expect(previewSource).toContain('<Text textRole="label">Local fallback</Text>');
    expect(previewSource).not.toMatch(/fetch\s*\(/);
  });

  it('keeps the preview control out of the product MapHomeScreen body', () => {
    const productExport = screenSource.slice(screenSource.indexOf('export function MapHomeScreen'));

    expect(productExport).not.toContain('NativeV3CartographyPreview');
    expect(productExport).not.toContain('V3 지도 미리보기');
    expect(productExport).not.toContain('기본 fixture');
    expect(productExport).not.toContain('선택 fixture');
    expect(featurePublicEntrySource).not.toContain('NativeV3CartographyPreview');
  });

  it('acquires native offline mode before selecting the preview', () => {
    const beginIndex = screenSource.indexOf(
      'const result = beginNativeV3ZeroNetworkSession(NetworkManager);',
    );
    const selectIndex = screenSource.indexOf('setMode(nextMode);', beginIndex);

    expect(beginIndex).toBeGreaterThan(-1);
    expect(selectIndex).toBeGreaterThan(beginIndex);
    expect(screenSource).toContain('previewNetworkSessionRef.current?.release();');
    expect(screenSource).toContain('acquireNativeV3PreviewDefaultStyleRedirect()');
  });
});
