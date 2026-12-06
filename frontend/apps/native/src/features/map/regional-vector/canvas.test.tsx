import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest';
import type { ReactElement } from 'react';
import { AppState } from 'react-native';
import { elements, hooks, type TestElement } from '../native-sheet-test-support';
import type { RegionalFrame } from './session';
vi.mock('react', async (original) => {
  const runtime = await original<typeof import('react')>();
  const { hooks: h } = await import('../native-sheet-test-support');
  return {
    ...runtime,
    useState: h.useState.bind(h),
    useRef: h.useRef.bind(h),
    useMemo: h.useMemo.bind(h),
    useEffect: h.useEffect.bind(h),
    useLayoutEffect: h.useEffect.bind(h),
    useCallback: (fn: unknown, deps: unknown[]) => h.useMemo(() => fn, deps),
  };
});
vi.mock('react-native', async () => {
  const actual = await import('react-native-web');
  return {
    ...actual,
    View: 'View',
    AppState: { currentState: 'active' },
    AccessibilityInfo: { setAccessibilityFocus: vi.fn() },
    Image: {
      ...actual.Image,
      resolveAssetSource: () => ({ uri: 'bundle://fixture', width: 256, height: 256 }),
    },
    InteractionManager: { runAfterInteractions: () => ({ cancel: vi.fn() }) },
    findNodeHandle: () => 1,
  };
});
vi.mock('@maplibre/maplibre-react-native', () => ({
  Camera: 'Camera',
  Map: 'Map',
  GeoJSONSource: 'Source',
  Images: 'Images',
  Layer: 'Layer',
  Marker: 'Marker',
  UserLocation: 'UserLocation',
}));
import { LocalMapCanvas } from '../local-map-canvas';
import { RegionalArtDecoration } from './art-decoration';
import { RegionalDecoration } from './decoration';
import { rememberRegionalBinding } from './binding';
import type { MapVisualStyleDocument } from '@pinpop/shared';
import { MAP_BASEMAP_ATTEMPT_TIMEOUT_MS } from '@pinpop/shared';
import { createRegionalRetryBudget } from './lifecycle';
import {
  NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY,
  NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS,
} from '../native-user-approved-theme-assets';
import {
  createInitialSavedPlaceWalkingRouteState,
  reduceSavedPlaceWalkingRouteState,
} from '@pinpop/shared/saved-place-walking-route';
const fit = vi.fn(),
  ease = vi.fn();
const initialView = {
  center: [127.041, 37.545] as [number, number],
  zoom: 17.6,
  bearing: 0,
  pitch: 0,
  bounds: [127.03, 37.54, 127.06, 37.55] as [number, number, number, number],
};
const frame: RegionalFrame = {
  epoch: 100,
  artRevision: 0,
  mode: 'enhanced',
  blocked: null,
  initialView,
  cameraIntentId: 1,
  onCameraIntent: vi.fn(),
  attachView: vi.fn(),
  onIdle: vi.fn(),
  onFailure: vi.fn(),
  onStyleReload: vi.fn(),
  onArtFailure: vi.fn(),
  onArtStatus: vi.fn(),
};
function route(previous = createInitialSavedPlaceWalkingRouteState()) {
  let state = reduceSavedPlaceWalkingRouteState(previous, {
    type: 'START',
    cardId: '10000000-0000-4000-8000-000000000241',
  });
  state = reduceSavedPlaceWalkingRouteState(state, {
    type: 'ORIGIN_ACCEPTED',
    generation: state.generation,
    origin: { longitude: 127.04, latitude: 37.54 },
  });
  return reduceSavedPlaceWalkingRouteState(state, {
    type: 'REQUEST_SUCCEEDED',
    generation: state.generation,
    response: {
      schemaVersion: 'pinpop-saved-place-walking-route.v2',
      route: {
        mode: 'WALK',
        distanceMeters: 500,
        durationSeconds: 300,
        geometry: {
          type: 'LineString',
          coordinates: [
            [127.04, 37.54],
            [127.05, 37.55],
          ],
        },
        provider: 'KAKAO_MAP',
        attribution: { displayText: '카카오맵 제공' },
      },
    },
  });
}
beforeEach(() => {
  hooks.reset();
  fit.mockClear();
  ease.mockClear();
  AppState.currentState = 'active';
});
afterEach(() => hooks.reset());

function walkingRouteCanvas() {
  const failure = vi.fn();
  const rendererError = vi.fn();
  const top = LocalMapCanvas({
    product: true,
    presentation: {
      scenario: 'empty',
      status: 'empty',
      title: '',
      message: '',
      footprints: { type: 'FeatureCollection', features: [] },
      markers: [],
    },
    rendererRevision: 1,
    onReady: vi.fn(),
    onRendererError: rendererError,
    walkingRouteState: route(),
    onWalkingRouteRenderFailure: failure,
  }) as TestElement;
  const props = { ...top.props };
  const render = () => hooks.render(() => (top.type as (props: unknown) => unknown)(props));
  const sprite = (tree: unknown) =>
    elements(
      tree,
      (n) =>
        n.type === 'Images' &&
        n.props.registrationId?.startsWith('pinpop-walking-route-footprints-1'),
    )[0]!;
  const acknowledge = (image: TestElement) =>
    image.props.onImageRegistration({
      nativeEvent: {
        registrationId: image.props.registrationId,
        requestedImageCount: 1,
        status: 'ready',
      },
    });
  return { top: { ...top, props }, render, sprite, acknowledge, failure, rendererError };
}

describe('walking route footprint registration lifecycle', () => {
  it('keeps one registered sprite through clear and the next route', () => {
    const f = walkingRouteCanvas();
    let tree = f.render();
    const images = f.sprite(tree).props.images;
    f.acknowledge(f.sprite(tree));
    tree = f.render();
    expect(
      elements(tree, (n) => n.props.id === 'pinpop-native-saved-place-walking-route-main'),
    ).toHaveLength(1);
    f.top.props.walkingRouteState = createInitialSavedPlaceWalkingRouteState();
    tree = f.render();
    expect(
      elements(tree, (n) => n.props.id === 'pinpop-native-saved-place-walking-route'),
    ).toHaveLength(0);
    expect(f.sprite(tree).props.images).toBe(images);
    f.top.props.walkingRouteState = route();
    tree = f.render();
    expect(
      elements(tree, (n) => n.props.id === 'pinpop-native-saved-place-walking-route-main'),
    ).toHaveLength(1);
    expect(f.failure).not.toHaveBeenCalled();
  });

  it('isolates missing route artwork from the basemap and reports once per route', () => {
    const f = walkingRouteCanvas();
    let tree = f.render();
    f.acknowledge(f.sprite(tree));
    tree = f.render();
    const sprite = f.sprite(tree);
    sprite.props.onImageMissing({ nativeEvent: { image: 'unrelated' } });
    f.render();
    expect(f.failure).not.toHaveBeenCalled();
    sprite.props.onImageMissing({ nativeEvent: { image: 'pinpop-walking-route-footprints' } });
    tree = f.render();
    f.render();
    expect(f.failure).toHaveBeenCalledTimes(1);
    expect(f.rendererError).not.toHaveBeenCalled();
    expect(elements(tree, (n) => n.type === 'Map')).toHaveLength(1);
    expect(
      elements(tree, (n) => n.props.id === 'pinpop-native-saved-place-walking-route'),
    ).toHaveLength(1); // Accepted-origin symbols must retain their valid source.
    expect(
      elements(tree, (n) => n.props.id === 'pinpop-native-saved-place-walking-route-casing'),
    ).toHaveLength(0);
    expect(
      elements(tree, (n) => n.props.id === 'pinpop-native-saved-place-walking-route-main'),
    ).toHaveLength(0);
  });

  it('rejects a late native acknowledgement after its registration timeout', () => {
    vi.useFakeTimers();
    try {
      const f = walkingRouteCanvas();
      const sprite = f.sprite(f.render());
      vi.advanceTimersByTime(MAP_BASEMAP_ATTEMPT_TIMEOUT_MS);
      let tree = f.render();
      expect(f.failure).toHaveBeenCalledTimes(1);
      f.acknowledge(sprite);
      tree = f.render();
      expect(
        elements(tree, (n) => n.props.id === 'pinpop-native-saved-place-walking-route-main'),
      ).toHaveLength(0);
      expect(f.rendererError).not.toHaveBeenCalled();
    } finally {
      hooks.reset();
      vi.useRealTimers();
    }
  });

  it('ignores an acknowledgement after canvas disposal', () => {
    const f = walkingRouteCanvas();
    const sprite = f.sprite(f.render());
    hooks.reset();
    f.acknowledge(sprite);
    expect(hooks.dirty).toBe(false);
    expect(f.failure).not.toHaveBeenCalled();
  });

  it('recovers on a new route after missing artwork without re-registering successful images', () => {
    const f = walkingRouteCanvas();
    let tree = f.render();
    const old = f.sprite(tree);
    old.props.onImageMissing({ nativeEvent: { image: Object.keys(old.props.images)[0] } });
    f.render();
    f.render();
    expect(f.failure).toHaveBeenCalledTimes(1);
    expect(f.sprite(f.render()).props.registrationId).toBe(old.props.registrationId);

    f.top.props.walkingRouteState = route(f.top.props.walkingRouteState);
    tree = f.render();
    const retry = f.sprite(tree);
    expect(retry.props.registrationId).not.toBe(old.props.registrationId);
    expect(Object.keys(retry.props.images)).not.toEqual(Object.keys(old.props.images));
    f.acknowledge(old);
    old.props.onImageMissing({ nativeEvent: { image: Object.keys(old.props.images)[0] } });
    tree = f.render();
    expect(
      elements(tree, (n) => n.props.id === 'pinpop-native-saved-place-walking-route-main'),
    ).toHaveLength(0);
    expect(f.failure).toHaveBeenCalledTimes(1);
    f.acknowledge(retry);
    tree = f.render();
    expect(
      elements(tree, (n) => n.props.id === 'pinpop-native-saved-place-walking-route-main')[0]!
        .props.layout['icon-image'],
    ).toBe(Object.keys(retry.props.images)[0]);
    f.top.props.walkingRouteState = createInitialSavedPlaceWalkingRouteState();
    f.render();
    f.top.props.walkingRouteState = route();
    tree = f.render();
    expect(f.sprite(tree).props.images).toBe(retry.props.images);
    expect(f.sprite(tree).props.registrationId).toBe(retry.props.registrationId);
    expect(f.rendererError).not.toHaveBeenCalled();
  });

  it('re-arms a timed-out registration for the next route and ignores its old acknowledgement', () => {
    vi.useFakeTimers();
    try {
      const f = walkingRouteCanvas();
      const initialTree = f.render();
      // Isolate the footprint timeout from the independent squirrel deadline.
      f.acknowledge(
        elements(
          initialTree,
          (n) => n.type === 'Images' && n.props.registrationId === 'pinpop-user-location-squirrel-1',
        )[0]!,
      );
      const old = f.sprite(f.render());
      vi.advanceTimersByTime(MAP_BASEMAP_ATTEMPT_TIMEOUT_MS);
      f.render();
      expect(f.failure).toHaveBeenCalledTimes(1);
      f.top.props.walkingRouteState = route(f.top.props.walkingRouteState);
      let tree = f.render();
      const retry = f.sprite(tree);
      expect(retry.props.registrationId).not.toBe(old.props.registrationId);
      f.acknowledge(old);
      tree = f.render();
      expect(
        elements(tree, (n) => n.props.id === 'pinpop-native-saved-place-walking-route-main'),
      ).toHaveLength(0);
      f.acknowledge(retry);
      tree = f.render();
      vi.advanceTimersByTime(MAP_BASEMAP_ATTEMPT_TIMEOUT_MS);
      expect(
        elements(tree, (n) => n.props.id === 'pinpop-native-saved-place-walking-route-main'),
      ).toHaveLength(1);
      expect(f.failure).toHaveBeenCalledTimes(1);
    } finally {
      hooks.reset();
      vi.useRealTimers();
    }
  });
});

it.each([
  { mode: 'baseline', race: false, readFailure: '' },
  { mode: 'geometry', race: false, readFailure: '' },
  { mode: 'illustrated', race: false, readFailure: '' },
  { mode: 'illustrated', race: false, readFailure: 'throw' },
  { mode: 'illustrated', race: false, readFailure: 'reject' },
  { mode: 'illustrated', race: true, readFailure: '' },
] as const)(
  'keeps the core gate and initializes $mode viewport, newer idle: $race, read: $readFailure',
  async ({ mode, race, readFailure }) => {
    const remoteStyle: MapVisualStyleDocument = {
      version: 8,
      sources: { provider: { type: 'vector' } },
      layers: [
        { id: 'pinpop-theme-background-base', type: 'background' },
        { id: 'pinpop-theme-water-base', type: 'fill', source: 'provider', 'source-layer': 'water' },
        { id: 'pinpop-theme-building-roof', type: 'fill', source: 'provider', 'source-layer': 'building' },
        { id: 'labels', type: 'symbol' },
      ],
    };
    rememberRegionalBinding(remoteStyle, {
      sourceId: 'provider',
      sourceLayers: ['building', 'road', 'water', 'grass'],
    });
    const ready = vi.fn();
    const assets = NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS.map((id) =>
      NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY.find((asset) => asset.logicalId === id)!,
    );
    const top = LocalMapCanvas({
      product: true,
      presentation: {
        scenario: 'empty',
        status: 'empty',
        title: '',
        message: '',
        footprints: { type: 'FeatureCollection', features: [] },
        markers: [],
      },
      rendererRevision: 1,
      onReady: vi.fn(),
      onRendererError: vi.fn(),
      onProviderReady: ready,
      remoteStyle,
      remoteV3Assets: assets,
      regionalPilot: {
        mode,
        retry: 0,
        retryBudget: createRegionalRetryBudget(),
        cameraIntent: { id: 1, center: [127.0414, 37.545], zoom: 17.2 },
      },
    });
    const currentFrame = { ...frame, mode, initialView: undefined };
    let inner = top.props.children(currentFrame) as TestElement;
    const render = () => {
      for (let i = 0; i < 10; i++) {
        hooks.cursor = 0;
        hooks.dirty = false;
        const tree = (inner.type as (props: unknown) => unknown)(inner.props);
        for (const node of elements(tree, (n) => Boolean(n.props.ref)))
          node.props.ref.current =
            node.type === 'Camera'
              ? { fitBounds: fit, easeTo: ease }
              : {
                  getViewState: () => {
                    if (readFailure === 'throw') throw new Error('native view not available');
                    if (readFailure === 'reject')
                      return Promise.reject(new Error('retired native view'));
                    return Promise.resolve(initialView);
                  },
                };
        hooks.effects.splice(0).forEach((effect) => effect());
        if (!hooks.dirty) return tree;
      }
      throw new Error('unstable canvas');
    };
    const probe = (tree: unknown) =>
      elements(tree, (n) => n.props.id === 'pinpop-native-v3-image-probe')[0]!.props.data;
    let tree = render();
    const baseStyle = elements(tree, (n) => n.type === 'Map')[0]!.props.mapStyle;
    if (mode === 'geometry' || mode === 'illustrated') {
      expect(baseStyle.layers.find((l: { id: string }) => l.id === 'pinpop-theme-background-base').paint)
        .toEqual({ 'background-color': '#F2F2EB' });
      expect(baseStyle.sources).toBe(remoteStyle.sources);
    }
    expect(elements(tree, (n) => n.type === RegionalArtDecoration)).toHaveLength(0);
    expect(probe(tree).features[0].geometry.coordinates).toEqual([127.0414, 37.545]);
    const moved = { ...initialView, center: [129.0595, 35.1578] };
    if (mode === 'baseline') {
      elements(tree, (n) => n.type === 'Map')[0]!.props.onRegionDidChange({ nativeEvent: moved });
      tree = render();
      expect(probe(tree).features[0].geometry.coordinates).toEqual(moved.center);
    }
    const imageProbe = elements(tree, (n) => n.type === 'Images')[0]!;
    for (const asset of assets)
      imageProbe.props.onImageMissing({ nativeEvent: { image: asset.logicalId } });
    tree = render();
    const batch = elements(tree, (n) => n.type === 'Images')[0]!;
    const mapNode = elements(tree, (n) => n.type === 'Map')[0]!;
    batch.props.onImageRegistration({
      nativeEvent: {
        registrationId: batch.props.registrationId,
        status: 'ready',
        requestedImageCount: assets.length,
      },
    });
    mapNode.props.onDidFinishLoadingMap();
    mapNode.props.onDidFinishRenderingMapFully();
    tree = render();
    expect(ready).toHaveBeenCalledTimes(1);
    expect(elements(tree, (n) => n.type === RegionalArtDecoration)).toHaveLength(
      mode === 'illustrated' ? 1 : 0,
    );
    expect(elements(tree, (n) => n.props.id === 'pinpop-native-v3-image-probe')).toHaveLength(0);
    if (mode === 'illustrated') {
      const failure = vi.mocked(frame.onArtFailure!);
      const prior = failure.mock.calls.length;
      const artwork = elements(tree, (n) => n.type === RegionalArtDecoration)[0]!;
      for (const status of ['preparing', 'off'] as const) {
        artwork.props.onStatus(status);
        elements(tree, (n) => n.type === 'Map')[0]!.props.onDidFailLoadingMap();
        expect(failure).toHaveBeenCalledTimes(prior);
      }
      artwork.props.onStatus('mounted', 'busan-seomyeon-jeonpo');
      expect(frame.onArtStatus).toHaveBeenLastCalledWith('mounted', 'busan-seomyeon-jeonpo');
      elements(tree, (n) => n.type === 'Map')[0]!.props.onDidFailLoadingMap();
      expect(failure).toHaveBeenCalledTimes(prior + 1);
      expect(failure).toHaveBeenLastCalledWith('busan-seomyeon-jeonpo');
      expect(elements(render(), (n) => n.type === 'Map')[0]!.props.mapStyle).toBe(baseStyle);
      expect(ready).toHaveBeenCalledTimes(1);
      expect(elements(tree, (n) => n.type === RegionalDecoration)).toHaveLength(0);
      const bridge = elements(tree, (n) => n.type === RegionalArtDecoration)[0]!.props.idle;
      expect(bridge.last).toBeUndefined(); // No initial native region event.
      if (race) mapNode.props.onRegionDidChange({ nativeEvent: moved });
      for (let flush = 0; flush < 6; flush++) await Promise.resolve();
      if (race || readFailure) {
        if (readFailure) mapNode.props.onRegionDidChange({ nativeEvent: moved });
        // Art demand consumes settled region changes even if native full-render
        // was already emitted and no later full-render event ever arrives.
        expect(bridge.last).toEqual(moved);
      }
      expect(bridge.last).toEqual(race || readFailure ? moved : initialView);
      expect(frame.onIdle).toHaveBeenCalledWith(race || readFailure ? moved : initialView);
    }

    if (mode === 'geometry') {
      const originalMap = elements(tree, (n) => n.type === 'Map')[0]!;
      const originalCamera = elements(tree, (n) => n.type === 'Camera')[0]!;
      const cameraCalls = ease.mock.calls.length;
      for (const nextMode of ['illustrated', 'geometry', 'illustrated'] as const) {
        inner = top.props.children({ ...currentFrame, mode: nextMode }) as TestElement;
        tree = render();
        const currentMap = elements(tree, (n) => n.type === 'Map')[0]!;
        expect(currentMap.props.mapStyle).toBe(originalMap.props.mapStyle);
        expect((currentMap as ReactElement).key).toBe((originalMap as ReactElement).key);
        expect(elements(tree, (n) => n.props.id === 'pinpop-native-v3-image-probe')).toHaveLength(
          0,
        );
        expect(elements(tree, (n) => n.type === RegionalArtDecoration)).toHaveLength(
          nextMode === 'illustrated' ? 1 : 0,
        );
        expect(elements(tree, (n) => n.type === 'Camera')[0]!.props.initialViewState).toEqual(
          originalCamera.props.initialViewState,
        );
        expect(ready).toHaveBeenCalledTimes(1);
        expect(ease).toHaveBeenCalledTimes(cameraCalls);
      }
    }
    hooks.reset();
    inner = top.props.children({ ...currentFrame, initialView }) as TestElement;
    expect(probe(render()).features[0].geometry.coordinates).toEqual(initialView.center);
  },
);
it('retains a panned camera with READY route, route layers, saved-place boundary and pending new region intent', () => {
  const pilot = {
    mode: 'enhanced' as const,
    retry: 0,
    retryBudget: createRegionalRetryBudget(),
    cameraIntent: { id: 2, center: [129.05, 35.16] as [number, number], zoom: 17 },
  };
  const top = LocalMapCanvas({
    product: true,
    presentation: {
      scenario: 'empty',
      status: 'empty',
      title: '',
      message: '',
      footprints: { type: 'FeatureCollection', features: [] },
      markers: [],
    },
    rendererRevision: 1,
    onReady: vi.fn(),
    onRendererError: vi.fn(),
    regionalPilot: pilot,
    walkingRouteState: route(),
    walkingRouteCameraPadding: { top: 40, right: 20, bottom: 160, left: 20 },
  });
  const inner = top.props.children(frame) as TestElement;
  function render() {
    for (let i = 0; i < 10; i++) {
      hooks.cursor = 0;
      hooks.dirty = false;
      const tree = (inner.type as (props: unknown) => unknown)(inner.props);
      for (const node of elements(tree, (n) => Boolean(n.props.ref)))
        node.props.ref.current =
          node.type === 'Camera'
            ? { fitBounds: fit, easeTo: ease }
            : { getViewState: async () => initialView };
      hooks.effects.splice(0).forEach((effect) => effect());
      if (!hooks.dirty) return tree;
    }
    throw new Error('unstable canvas');
  }
  let tree = render();
  elements(tree, (n) => n.type === 'View' && Boolean(n.props.onLayout))[0]!.props.onLayout({
    nativeEvent: { layout: { width: 390, height: 800 } },
  });
  tree = render();
  expect(fit).not.toHaveBeenCalled();
  expect(ease).toHaveBeenCalledWith({ center: [129.05, 35.16], zoom: 17, duration: 0 });
  expect(elements(tree, (n) => n.type === 'Camera')[0]!.props.initialViewState).toEqual(
    initialView,
  );
  expect(elements(tree, (n) => n.type === 'Layer').map((n) => n.props.id)).not.toContain(
    'pinpop-native-saved-place-walking-route-main',
  );
  const routeImages = elements(
    tree,
    (n) => n.type === 'Images' && n.props.registrationId === 'pinpop-walking-route-footprints-100',
  )[0]!;
  routeImages.props.onImageRegistration({
    nativeEvent: {
      registrationId: 'pinpop-walking-route-footprints-100',
      requestedImageCount: 1,
      status: 'ready',
    },
  });
  tree = render();
  expect(elements(tree, (n) => n.type === 'Layer').map((n) => n.props.id)).toContain(
    'pinpop-native-saved-place-walking-route-main',
  );
  const saved = elements(
    tree,
    (n) => typeof n.type === 'function' && n.type.name === 'SavedPlaceMapLayers',
  )[0]!;
  expect(saved.props.zoom.current).toBe(17.6);
  expect(saved.props.camera.current.fitBounds).toBe(fit);
});


function cameraReadFixture() {
  vi.mocked(frame.attachView).mockClear();
  const remoteStyle: MapVisualStyleDocument = {
    version: 8, sources: { provider: { type: 'vector' } },
    layers: [{ id: 'labels', type: 'symbol' }],
  };
  rememberRegionalBinding(remoteStyle, {
    sourceId: 'provider', sourceLayers: ['building', 'road', 'water', 'grass'],
  });
  const assets = NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS.map((id) =>
    NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY.find((asset) => asset.logicalId === id)!,
  );
  const top = LocalMapCanvas({
    product: true,
    presentation: {
      scenario: 'empty', status: 'empty', title: '', message: '',
      footprints: { type: 'FeatureCollection', features: [] }, markers: [],
    },
    rendererRevision: 1, onReady: vi.fn(), onRendererError: vi.fn(),
    onProviderReady: vi.fn(), onProviderFailure: vi.fn(), remoteStyle, remoteV3Assets: assets,
    regionalPilot: { mode: 'illustrated', retry: 0, retryBudget: createRegionalRetryBudget() },
  });
  const inner = top.props.children({ ...frame, mode: 'illustrated', initialView: undefined }) as TestElement;
  const readNative = vi.fn(async () => initialView);
  const render = () => {
    for (let i = 0; i < 10; i++) {
      hooks.cursor = 0; hooks.dirty = false;
      const tree = (inner.type as (props: unknown) => unknown)(inner.props);
      for (const node of elements(tree, (n) => Boolean(n.props.ref))) {
        node.props.ref.current = node.type === 'Camera'
          ? { fitBounds: fit, easeTo: ease } : { getViewState: readNative };
      }
      hooks.effects.splice(0).forEach((effect) => effect());
      if (!hooks.dirty) return tree;
    }
    throw new Error('unstable canvas');
  };
  let tree = render();
  const reader = vi.mocked(frame.attachView).mock.calls.at(-1)![0]!;
  const mapNode = () => elements(tree, (n) => n.type === 'Map')[0]!;
  const ready = () => {
    const probe = elements(tree, (n) => n.type === 'Images')[0]!;
    for (const asset of assets) probe.props.onImageMissing({ nativeEvent: { image: asset.logicalId } });
    tree = render();
    const batch = elements(tree, (n) => n.type === 'Images')[0]!;
    batch.props.onImageRegistration({ nativeEvent: {
      registrationId: batch.props.registrationId, status: 'ready', requestedImageCount: assets.length,
    } });
    mapNode().props.onDidFinishLoadingStyle();
    mapNode().props.onDidFinishLoadingMap();
    mapNode().props.onDidFinishRenderingMapFully();
    tree = render();
  };
  return { reader, readNative, ready, mapNode, render, tree: () => tree };
}

it('does not query the native camera before readiness or after a loading failure', async () => {
  const f = cameraReadFixture();
  await expect(f.reader()).rejects.toThrow('native-camera-not-ready');
  f.mapNode().props.onDidFailLoadingMap();
  await expect(f.reader()).rejects.toThrow('native-camera-not-ready');
  expect(f.readNative).not.toHaveBeenCalled();
});

it.each(['reload', 'background', 'unmount'] as const)(
  'does not issue deferred viewport sampling after %s',
  async (retirement) => {
    const f = cameraReadFixture();
    f.ready(); // Post-ready camera sampling is scheduled but has not run.
    if (retirement === 'reload') f.mapNode().props.onWillStartLoadingMap();
    if (retirement === 'background') AppState.currentState = 'background';
    if (retirement === 'unmount') hooks.reset();
    for (let i = 0; i < 6; i++) await Promise.resolve();
    await expect(f.reader()).rejects.toThrow('native-camera-not-ready');
    expect(f.readNative).not.toHaveBeenCalled();
  },
);

it('keeps one initial viewport read after the actual registration/load/render gate', async () => {
  const f = cameraReadFixture();
  f.ready();
  for (let i = 0; i < 6; i++) await Promise.resolve();
  expect(f.readNative).toHaveBeenCalledTimes(1);
  const art = elements(f.tree(), (n) => n.type === RegionalArtDecoration)[0]!;
  expect(art.props.idle.last).toEqual(initialView);
});
