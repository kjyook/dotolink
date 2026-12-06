import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { hooks, elements } from '../native-sheet-test-support';
vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  const { hooks } = await import('../native-sheet-test-support');
  return { ...actual, useState: hooks.useState.bind(hooks), useMemo: hooks.useMemo.bind(hooks), useEffect: hooks.useEffect.bind(hooks), useRef: hooks.useRef.bind(hooks) };
});
const native = vi.hoisted(() => ({ state: 'active', listeners: new Set<(state: string) => void>() }));
vi.mock('react-native', () => ({
  View: 'view', Image: { resolveAssetSource: () => ({ uri: 'asset://theme', width: 1, height: 1 }) },
  StyleSheet: { create: (x: unknown) => x, absoluteFill: {} },
  AppState: { get currentState() { return native.state; }, addEventListener: (_: string, fn: (s: string) => void) => { native.listeners.add(fn); return { remove: () => native.listeners.delete(fn) }; } },
}));
vi.mock('@maplibre/maplibre-react-native', () => ({ Map: 'maplibre-map', Camera: 'map-camera', GeoJSONSource: 'geojson-source', Layer: 'map-layer', Marker: 'map-marker', Images: 'map-images' }));
vi.mock('@pinpop/design-system/native', () => ({ nativePlaceCandidateTokens: { cta: '#6b4a35', onCta: '#fff', surface: '#fff', textPrimary: '#3b2a1f', textSecondary: '#7a6a5e', disabledSurface: '#eee' } }));
vi.mock('../../../components/ui', () => ({ Text: 'text' }));
vi.mock('../../../components/ui/loading-skeleton', () => ({ SkeletonBlock: 'skeleton', useSkeletonMotion: () => null }));
const provider = vi.hoisted(() => ({ resolution: { kind: 'provider' } as { kind: string }, calls: [] as Array<{ providerRevision: number; resolution: unknown; onStyleFailure: () => void; onAttemptTimeout: () => void }>,
  resource: null as null | { style: object; activeAssets: readonly { logicalId: string }[] }, terminate: vi.fn(), complete: vi.fn(),
  themeImages: { 'pinpop-theme': { uri: 'asset://theme' } } as Record<string, unknown> }));
vi.mock('../basemap-env', () => ({ readNativeBasemapConfig: () => provider.resolution }));
vi.mock('../native-provider-style', () => ({ useNativeProviderStyle: (input: (typeof provider.calls)[number]) => {
  provider.calls.push(input);
  return { resource: input.providerRevision > 0 ? provider.resource : null, terminateAttempt: provider.terminate, completeAttempt: provider.complete };
} }));
vi.mock('../native-user-approved-theme-assets', () => ({ createNativeUserApprovedThemeImages: () => provider.themeImages }));
import { RoutePreviewCanvas, RoutePreviewMap, RoutePreviewProviderMap } from './route-preview-map';
import { routePreviewBounds, routePreviewPins } from './route-preview-model';

const at = (lat: number, lng: number, kind: 'NAVER_POI' | 'ADDRESS_GEOCODE' = 'NAVER_POI') => ({ lat, lng, kind });
const stops = [{ id: 'a', coordinate: at(37.5, 127) }, { id: 'b', coordinate: null }, { id: 'c', coordinate: at(37.52, 127.03, 'ADDRESS_GEOCODE') }];
const pins = routePreviewPins(stops);
const ready = () => { provider.resource = { style: { version: 8, sources: { maptiler: {} }, layers: [] }, activeAssets: [{ logicalId: 'pinpop-theme' }] }; };
const providerMap = () => hooks.render(() => RoutePreviewProviderMap({ pins, skipped: 1, selectedId: 'c', height: 200 }));
const canvasOf = (tree: unknown) => elements(tree, el => el.type === RoutePreviewCanvas)[0]!;
const renderCanvas = (tree: unknown) => RoutePreviewCanvas(canvasOf(tree).props as Parameters<typeof RoutePreviewCanvas>[0]);
const map = (tree: unknown) => elements(tree, el => el.type === 'maplibre-map')[0]!;
beforeEach(() => { hooks.reset(); provider.calls.length = 0; provider.resource = null; provider.themeImages = { 'pinpop-theme': { uri: 'asset://theme' } }; provider.resolution = { kind: 'provider' }; native.state = 'active'; vi.clearAllMocks(); });
afterEach(() => hooks.reset());

it('numbers pins by visit order, skips stops without a location and bounds every pin', () => {
  expect(pins.map(pin => [pin.id, pin.order, pin.lngLat])).toEqual([['a', 1, [127, 37.5]], ['c', 3, [127.03, 37.52]]]);
  expect(routePreviewBounds(pins)).toEqual([127, 37.5, 127.03, 37.52]);
  const lone = routePreviewBounds(routePreviewPins([stops[0]!]))!;
  expect(lone[2] - lone[0]).toBeGreaterThan(0);
  expect(routePreviewBounds([])).toBeNull();
});

it('mounts nothing without a located stop or in the background, so no provider attempt starts', () => {
  expect(hooks.render(() => RoutePreviewMap({ stops: [{ id: 'x', coordinate: null }] }))).toBeNull();
  hooks.reset(); native.state = 'background';
  expect(hooks.render(() => RoutePreviewMap({ stops }))).toBeNull();
  expect(provider.calls).toHaveLength(0);
});

it('holds the map space with a skeleton until the style arrives, then shows the map and the skipped-place line', () => {
  const loading = providerMap();
  expect(elements(loading, el => typeof el.type === 'function' && el.type.name === 'RoutePreviewSkeleton')).toHaveLength(1);
  expect(elements(loading, el => el.type === RoutePreviewCanvas)).toHaveLength(0);
  expect(elements(loading, el => el.props.testID === 'route-preview-skipped')).toHaveLength(0);
  ready(); const tree = providerMap();
  expect(elements(tree, el => el.props.testID === 'route-preview-map')[0]!.props.accessibilityLabel).toBe('동선 지도, 2곳, 위치 없는 장소 1곳 제외');
  expect(elements(tree, el => el.props.testID === 'route-preview-skipped')).toHaveLength(1);
  const attempts = provider.calls.filter(call => call.providerRevision === 1);
  expect(new Set(attempts.map(call => call.resolution)).size).toBe(1);
  const canvas = renderCanvas(tree);
  expect((map(canvas).props.mapStyle as { sources: object }).sources).toHaveProperty('maptiler');
  expect(map(canvas).props).toMatchObject({ dragPan: false, touchZoom: false, attribution: false, logo: false });
  (map(canvas).props.onDidFinishLoadingMap as () => void)();
  expect(provider.complete).toHaveBeenCalledOnce();
  expect(elements(canvas, el => el.type === 'geojson-source')).toHaveLength(1);
  expect(elements(canvas, el => el.props.testID === 'route-preview-pin-3')[0]!.props.style).toEqual(expect.arrayContaining([expect.objectContaining({ width: 34 })]));
});

it.each(['onStyleFailure', 'onAttemptTimeout'] as const)('hides the map after %s and never asks again', (event) => {
  providerMap();
  provider.calls.at(-1)![event]();
  expect(providerMap()).toBeNull();
  expect(provider.calls.at(-1)!.providerRevision).toBe(0);
});

it('hides the map when the remote map fails to load or a PinPop theme image is missing, but ignores other sprite misses', () => {
  ready();
  const missing = (image: string) => (elements(renderCanvas(providerMap()), el => el.type === 'map-images')[0]!.props.onImageMissing as (event: unknown) => void)({ nativeEvent: { image } });
  missing('provider-shield');
  expect(provider.terminate).not.toHaveBeenCalled();
  expect(providerMap()).not.toBeNull();
  missing('pinpop-theme');
  expect(provider.terminate).toHaveBeenCalledOnce();
  expect(providerMap()).toBeNull();
  hooks.reset(); vi.clearAllMocks(); ready();
  (map(renderCanvas(providerMap())).props.onDidFailLoadingMap as () => void)();
  expect(provider.terminate).toHaveBeenCalledOnce();
  expect(providerMap()).toBeNull();
});

it('hides the map when its theme images cannot be created', () => {
  ready(); provider.themeImages = {};
  expect(providerMap()).toBeNull();
  expect(provider.terminate).toHaveBeenCalledOnce();
});

it('shows nothing and starts no provider attempt for debug, local mode or a missing key resolution', () => {
  provider.resolution = { kind: 'local' };
  expect(providerMap()).toBeNull();
  expect(provider.calls.every(call => call.providerRevision === 0)).toBe(true);
});
