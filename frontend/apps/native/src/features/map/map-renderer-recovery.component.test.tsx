import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { elements, hooks, type TestElement } from './native-sheet-test-support';

vi.mock('react', async (original) => {
  const runtime = await original<typeof import('react')>();
  const { hooks: h } = await import('./native-sheet-test-support');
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
      resolveAssetSource: (source: number) => ({
        uri: `bundle://${source}`,
        width: 256,
        height: 256,
      }),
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

import { LocalMapCanvas, NativeUserLocationSquirrelLayer } from './local-map-canvas';
import { NATIVE_USER_LOCATION_SQUIRREL_MANIFEST as squirrel } from './native-user-location-asset';
import {
  NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY,
  NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS,
} from './native-user-approved-theme-assets';
import { MAP_BASEMAP_ATTEMPT_TIMEOUT_MS } from '@pinpop/shared';
import { SAVED_PLACE_MARKER_MODULE } from './saved-place-marker-asset';
import { SavedPlaceMapLayers } from './saved-place-map-layers';

beforeEach(() => {
  hooks.reset();
  vi.useFakeTimers();
});
afterEach(() => {
  hooks.reset();
  vi.useRealTimers();
});
const presentation = {
  scenario: 'empty',
  status: 'empty',
  title: '',
  message: '',
  footprints: { type: 'FeatureCollection', features: [] },
  markers: [],
} as const;
const baseProps = {
  product: true,
  presentation,
  rendererRevision: 100,
  onReady: vi.fn(),
  onRendererError: vi.fn(),
  userLocationEnabled: true,
  userLocationMounted: true,
};
it('focuses once with Reduced Motion and renders one 56px original cream badge instead of the matching saved marker', () => {
  const saved = '19500000-0000-4000-8000-000000000001';
  const snapshot = {
    selected: { kind: 'KAKAO_PLACE', longitude: 128.6, latitude: 35.8 },
    selectionRevision: 1,
    savedCardId: saved,
  };
  const props = {
    ...baseProps,
    searchSnapshot: snapshot,
    savedPlaceCollection: {
      geoJson: {
        type: 'FeatureCollection',
        features: [{ properties: { cardId: saved } }, { properties: { cardId: 'other' } }],
      },
    },
  };
  let tree = render({ ...props, searchSnapshot: { ...snapshot, selected: null } });
  const easeTo = vi.fn();
  const ref = elements(tree, (n) => n.type === 'Camera')[0]!.props.ref;
  let camera: unknown;
  Object.defineProperty(ref, 'current', {
    configurable: true,
    get: () => camera,
    set: (value) => {
      camera = { ...value, easeTo };
    },
  });
  elements(tree, (n) => n.type === 'Map')[0]!.props.onDidFinishRenderingMapFully();
  tree = render(props);
  expect(easeTo).toHaveBeenCalledExactlyOnceWith({
    center: [128.6, 35.8],
    zoom: 17,
    duration: 0,
    padding: { top: 100, bottom: 210, left: 24, right: 24 },
  });
  const pins = elements(tree, (n) => n.props.testID === 'map-search-acorn-pin');
  expect(pins).toHaveLength(1);
  expect(pins[0]!.props.children.props).toMatchObject({
    source: SAVED_PLACE_MARKER_MODULE,
    style: { width: 56, height: 56 },
  });
  const layers = elements(tree, (n) => n.type === SavedPlaceMapLayers)[0]!;
  expect(layers.props.collection.geoJson.features).toEqual([{ properties: { cardId: 'other' } }]);
  render(props);
  expect(easeTo).toHaveBeenCalledOnce();
  tree = render({ ...props, searchSnapshot: { ...snapshot, selected: null } });
  expect(elements(tree, (n) => n.props.testID === 'map-search-acorn-pin')).toHaveLength(0);
});
function render(props: any) {
  const inner = LocalMapCanvas(props) as unknown as TestElement;
  return hooks.render(() => (inner.type as (props: unknown) => unknown)(inner.props));
}
function imageNode(tree: unknown, squirrelOnly = true) {
  return elements(
    tree,
    (n) =>
      n.type === 'Images' &&
      (!squirrelOnly || Object.hasOwn(n.props.images, squirrel.asset.logicalId)),
  )[0]!;
}
function ack(node: TestElement, status: 'ready' | 'failed') {
  node.props.onImageRegistration({
    nativeEvent: {
      registrationId: node.props.registrationId,
      requestedImageCount: Object.keys(node.props.images).length,
      status,
    },
  });
}
function locationMounted(tree: unknown) {
  return elements(tree, (n) => n.type === NativeUserLocationSquirrelLayer)[0]!.props.mounted;
}

it('registers distinct appearances without iOS namespace collisions and retains location during a pending or failed swap', () => {
  const atlas = new Set<string>(),
    registrations = new Set<string>();
  const register = (tree: unknown, status: 'ready' | 'failed' = 'ready') => {
    for (const node of elements(tree, (n) => n.type === 'Images')) {
      if (registrations.has(node.props.registrationId)) continue;
      registrations.add(node.props.registrationId);
      const names = Object.keys(node.props.images);
      expect(names.some((name) => atlas.has(name))).toBe(false);
      names.forEach((name) => atlas.add(name));
      ack(node, status);
    }
  };
  const loadingProps = { ...baseProps, userLocationAvatar: null };
  let tree = render(loadingProps);
  register(tree);
  tree = render(loadingProps);
  expect(locationMounted(tree)).toBe(true);
  expect(elements(tree, (n) => n.type === NativeUserLocationSquirrelLayer)[0]!.props).toMatchObject({
    generic: false,
    imageId: squirrel.asset.logicalId,
  });
  const customProps = {
    ...baseProps,
    userLocationAvatar: {
      id: 'avatar.chestnut.cloud-bunny',
      source: { uri: 'file:///cache/avatar.chestnut.cloud-bunny.webp' },
      width: 512,
      height: 512,
      pixelRatio: 8,
    },
  };
  tree = render(customProps);
  expect(locationMounted(tree)).toBe(true);
  expect(elements(tree, (n) => n.type === NativeUserLocationSquirrelLayer)[0]!.props).toMatchObject({
    generic: false,
    imageId: squirrel.asset.logicalId,
  });
  register(tree);
  tree = render(customProps);
  expect(
    elements(tree, (n) => n.type === NativeUserLocationSquirrelLayer)[0]!.props.imageId,
  ).toContain('avatar.chestnut.cloud-bunny');
  const next = {
    ...customProps,
    userLocationAvatar: { ...customProps.userLocationAvatar, id: 'avatar.blueberry.none' },
  };
  tree = render(next);
  register(tree, 'failed');
  tree = render(next);
  expect(locationMounted(tree)).toBe(true);
  expect(
    elements(tree, (n) => n.type === NativeUserLocationSquirrelLayer)[0]!.props.imageId,
  ).toContain('avatar.chestnut.cloud-bunny');
  tree = render({ ...next, userLocationAvatar: null, userLocationContextKey: 'successor' });
  expect(elements(tree, (n) => n.type === NativeUserLocationSquirrelLayer)[0]!.props.imageId).toBe(
    squirrel.asset.logicalId,
  );
});

function provider() {
  const ready = vi.fn(),
    failed = vi.fn(),
    preparing = vi.fn();
  const assets = NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS.map((id) =>
    NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY.find((asset) => asset.logicalId === id)!,
  );
  const props = {
    ...baseProps,
    userLocationEnabled: false,
    remoteStyle: { version: 8, sources: {}, layers: [] },
    remoteV3Assets: assets,
    onProviderReady: ready,
    onProviderFailure: failed,
    onProviderPreparing: preparing,
  };
  const prepare = () => {
    let tree = render(props);
    const probe = imageNode(tree, false);
    assets.forEach((asset) =>
      probe.props.onImageMissing({ nativeEvent: { image: asset.logicalId } }),
    );
    tree = render(props);
    const batch = imageNode(tree, false);
    const map = elements(tree, (n) => n.type === 'Map')[0]!;
    return { tree, batch, map };
  };
  return { props, ready, failed, preparing, prepare };
}
it('bounds a replacement renderer even after the initial provider was ready', () => {
  const { props, ready, failed, preparing, prepare } = provider();
  let current = prepare();
  ack(current.batch, 'ready');
  current.map.props.onDidFinishLoadingMap();
  current.map.props.onDidFinishRenderingMapFully();
  render(props);
  expect(ready).toHaveBeenCalledTimes(1);
  hooks.reset();
  current = prepare();
  expect(preparing).toHaveBeenCalledTimes(2);
  current.map.props.onDidFinishLoadingMap();
  current.map.props.onDidFinishRenderingMapFully();
  ack(current.batch, 'ready');
  vi.advanceTimersByTime(MAP_BASEMAP_ATTEMPT_TIMEOUT_MS - 1);
  expect(failed).not.toHaveBeenCalled();
  vi.advanceTimersByTime(1);
  expect(failed).toHaveBeenCalledExactlyOnceWith('STYLE_LOAD_FAILED');
  current.map.props.onDidFinishRenderingMapFully();
  expect(ready).toHaveBeenCalledTimes(1);
});
it('accepts a fully rendered frame after bitmap acknowledgement, then cancels the bound', () => {
  const { props, ready, failed, prepare } = provider();
  const current = prepare();
  current.map.props.onDidFinishLoadingMap();
  current.map.props.onDidFinishRenderingMapFully();
  ack(current.batch, 'ready');
  expect(ready).not.toHaveBeenCalled();
  current.map.props.onDidFinishRenderingFrameFully();
  render(props);
  expect(ready).toHaveBeenCalledTimes(1);
  vi.advanceTimersByTime(60_000);
  expect(failed).not.toHaveBeenCalled();
});
