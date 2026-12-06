import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest';
import { hooks, elements } from './native-sheet-test-support';
import { createNativeSavedPlaceDirectionsNavigation } from '../../app/saved-place-directions-navigation';
import { SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION } from '@pinpop/shared/saved-place-walking-route';
vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  const { hooks } = await import('./native-sheet-test-support');
  return {
    ...actual,
    useState: hooks.useState.bind(hooks),
    useRef: hooks.useRef.bind(hooks),
    useMemo: hooks.useMemo.bind(hooks),
    useCallback: (fn: unknown, deps: unknown[]) => hooks.useMemo(() => fn, deps),
    useEffect: hooks.useEffect.bind(hooks),
    useLayoutEffect: hooks.useEffect.bind(hooks),
    useSyncExternalStore: (subscribe: (fn: () => void) => () => void, snapshot: () => unknown) => {
      hooks.useEffect(
        () =>
          subscribe(() => {
            hooks.dirty = true;
          }),
        [subscribe],
      );
      return snapshot();
    },
  };
});
const native = vi.hoisted(() => ({
  platform: 'ios',
  state: 'active',
  listeners: new Set<(state: string) => void>(),
}));
vi.mock('react-native', () => ({
  View: 'view',
  Pressable: 'button',
  ScrollView: 'scroll',
  Image: 'image',
  Platform: {
    get OS() {
      return native.platform;
    },
  },
  StyleSheet: { create: (x: unknown) => x, absoluteFillObject: {} },
  AppState: {
    get currentState() {
      return native.state;
    },
    addEventListener: (_: string, fn: (s: string) => void) => {
      native.listeners.add(fn);
      return { remove: () => native.listeners.delete(fn) };
    },
  },
  BackHandler: { addEventListener: () => ({ remove: vi.fn() }) },
  AccessibilityInfo: { setAccessibilityFocus: vi.fn() },
  findNodeHandle: () => 1,
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 44, bottom: 34, left: 0, right: 0 }),
}));
vi.mock('@maplibre/maplibre-react-native', () => ({}));
vi.mock('../../components/ui', () => ({ Button: 'button', Surface: 'surface', Text: 'text' }));
vi.mock('../../components/layout/feature-header', () => ({
  DotoLinkLogo: 'logo',
  FeatureHeader: 'header',
}));
vi.mock('./regional-vector/controls', () => ({
  regionalPilotEnabled: () => false,
  useRegionalPilot: vi.fn(),
  RegionalMapAttribution: 'attribution',
  RegionalPilotControls: 'regional',
}));
vi.mock('./local-map-canvas', () => ({ LocalMapCanvas: 'canvas' }));
vi.mock('./native-v3-cartography-preview', () => ({ NativeV3CartographyPreview: 'preview' }));
vi.mock('./native-provider-style', () => ({ useNativeProviderStyle: vi.fn() }));
vi.mock('./basemap-bootstrap', () => ({ acquireNativeV3PreviewDefaultStyleRedirect: vi.fn() }));
vi.mock('./native-user-location-platform', () => ({
  createNativeUserLocationRuntimePort: () => ({
    inspectPermission: vi.fn(async () => 'granted'),
    readRationaleAcknowledgment: vi.fn(async () => true),
  }),
}));
const ports = vi.hoisted(() => ({
  observations: vi.fn(async () => 'granted'),
  runtimes: [] as any[],
  acquire: vi.fn(
    async () => ({ kind: 'success', position: { longitude: 126.978, latitude: 37.5665 } }) as const,
  ),
}));
vi.mock('./native-location-permission-observation', () => ({
  readNativeLocationSettingsPermission: ports.observations,
}));
vi.mock('./saved-place-walking-route-platform', async () => {
  const { createNativeSavedPlaceWalkingRouteRuntime } =
    await import('./saved-place-walking-route-runtime');
  return {
    createNativeSavedPlaceWalkingRoutePlatformRuntime: (request: any, lifecycle: any) => {
      const runtime = createNativeSavedPlaceWalkingRouteRuntime({
        request,
        ...lifecycle,
        origin: ports,
        storage: {
          getItem: async () => SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
          setItem: vi.fn(),
        },
      });
      ports.runtimes.push(runtime);
      return runtime;
    },
  };
});
vi.mock('./map-home-loading', () => ({
  MapHomeLoading: 'loading',
  MapHomeLoadFailure: 'failure',
  MapHomeNotice: 'notice',
  MapHomeReloadControl: 'reload',
}));
vi.mock('./native-user-location-presentation', async (original) => ({
  ...(await original<typeof import('./native-user-location-presentation')>()),
  NativeUserLocationPresentation: 'location',
}));
vi.mock('./map-home-svg', () => ({ MapHomeSvg: 'svg' }));
vi.mock('./map-place-sheet', () => ({ MapPlaceSheet: 'sheet' }));
vi.mock('./saved-place-walking-route-panel', () => ({
  NativeSavedPlaceWalkingRoutePanel: 'route-panel',
}));
import { MapHomeScreen } from './map-validation-screen';
import type { NativeSavedPlaceMapPort } from './saved-place-map-host';
const cardId = '10000000-0000-4000-8000-000000000149';
const flush = async () => {
  for (let i = 0; i < 30; i++) await Promise.resolve();
};
beforeEach(() => {
  hooks.reset();
  native.state = 'active';
  native.listeners.clear();
  vi.clearAllMocks();
  ports.runtimes.length = 0;
  ports.observations.mockResolvedValue('granted');
  ports.acquire.mockResolvedValue({
    kind: 'success',
    position: { longitude: 126.978, latitude: 37.5665 },
  });
});
afterEach(() => hooks.reset());
function setup(enabled = true) {
  const context = {
    route: 'archive',
    principalEpoch: 7 as number | null,
    foreground: true,
    rootActive: true,
  };
  const navigation = createNativeSavedPlaceDirectionsNavigation(() => context);
  navigation.admit(cardId, 7);
  context.route = 'map';
  navigation.contextChanged();
  let release!: (value: any) => void;
  const collection = new Promise<any>((yes) => {
    release = yes;
  });
  const request = vi.fn(
    async (_id: string, _origin: unknown, _signal: AbortSignal) =>
      ({ kind: 'auth-handoff' }) as const,
  );
  const settings = vi.fn();
  const permission = {
    currentPrincipalEpoch: () => context.principalEpoch,
    begin: (signal: AbortSignal) => ({
      signal,
      currentPrincipalEpoch: () => context.principalEpoch,
      requestPermission: (fn: () => Promise<boolean>) => fn(),
      canRetainIntent: () => false,
      timedOut: () => false,
      release: vi.fn(),
    }),
  };
  const port: NativeSavedPlaceMapPort = {
    active: true,
    authenticated: true,
    settled: true,
    principalEpoch: 7,
    currentPrincipalEpoch: () => context.principalEpoch,
    foreground: null,
    walkingRoutePermission: permission,
    request: vi.fn(() => collection),
    requestWalkingRoute: request,
  };
  const props = {
    savedPlacePort: port,
    active: true,
    locationUsage: { isEnabled: () => enabled, subscribe: () => () => undefined },
    takeDetailDirections: navigation.take,
    onDetailDirectionsDiscard: navigation.clear,
    onOpenLocationSettings: settings,
  };
  const render = () =>
    hooks.render(() => {
      const root = MapHomeScreen({ ...props, detailDirectionsIntent: navigation.snapshot() });
      return typeof root.type === 'function' ? root.type(root.props) : root;
    });
  return { context, navigation, props, request, settings, render, release, port };
}
describe('production Native MapHomeScreen + saved-place host with injected synthetic ports', () => {
  it.each(['ios', 'android'])(
    '%s consumes before a collection exists, and duplicate renders never reacquire or POST',
    async (platform) => {
      native.platform = platform;
      const s = setup();
      s.render();
      hooks.replayEffects();
      await flush();
      s.render();
      s.render();
      expect(ports.acquire).toHaveBeenCalledOnce();
      expect(s.request).toHaveBeenCalledOnce();
      expect(s.request.mock.calls[0]?.[0]).toBe(cardId);
      s.release({ kind: 'failure', reason: 'TRANSPORT' });
      await flush();
      s.render();
      expect(ports.acquire).toHaveBeenCalledOnce();
      expect(s.request).toHaveBeenCalledOnce();
    },
  );
  it('OFF/unknown consumes and opens settings with no origin/POST; ON does not recover that generation', async () => {
    const s = setup(false);
    s.render();
    await flush();
    expect(s.settings).toHaveBeenCalledOnce();
    expect(s.navigation.snapshot()).toBeNull();
    s.props.locationUsage.isEnabled = () => true;
    s.render();
    await flush();
    expect(ports.acquire).not.toHaveBeenCalled();
    expect(s.request).not.toHaveBeenCalled();
  });
  it('inactive map/principal/background before consumption produces no location/POST and recovery does not replay', async () => {
    const s = setup();
    s.props.active = false;
    s.context.rootActive = false;
    s.navigation.contextChanged();
    s.render();
    Object.assign(s.context, { rootActive: true, foreground: true });
    s.props.active = true;
    s.render();
    await flush();
    expect(ports.acquire).not.toHaveBeenCalled();
    expect(s.request).not.toHaveBeenCalled();
    expect(elements(s.render(), (n) => n.type === 'sheet')).toHaveLength(0);
  });
});

it.each(['denied-settings-required', 'indeterminate'])(
  'production notice revokes in-flight and READY route authority on late %s',
  async (permission) => {
    for (const stage of ['acquiring', 'requesting', 'ready']) {
      hooks.reset();
      let observed!: (value: any) => void;
      ports.observations.mockReturnValueOnce(
        new Promise((yes) => {
          observed = yes;
        }),
      );
      let acquired!: (value: any) => void;
      if (stage === 'acquiring')
        ports.acquire.mockReturnValueOnce(
          new Promise((yes) => {
            acquired = yes;
          }),
        );
      const s = setup();
      Object.assign(s.props.locationUsage, { getAvailability: () => 'on' });
      let completed!: (value: any) => void;
      const response = {
        schemaVersion: 'pinpop-saved-place-walking-route.v2',
        route: {
          mode: 'WALK',
          distanceMeters: 1420,
          durationSeconds: 1020,
          geometry: {
            type: 'LineString',
            coordinates: [
              [126.978, 37.5665],
              [126.984, 37.571],
            ],
          },
          provider: 'KAKAO_MAP',
          attribution: { displayText: '카카오맵 제공' },
        },
      };
      s.request.mockImplementationOnce(
        () =>
          new Promise((yes) => {
            completed = yes;
          }),
      );
      s.render();
      await flush();
      const runtime = ports.runtimes.at(-1)!;
      if (stage === 'ready') {
        completed({ kind: 'success', response });
        await flush();
      }
      expect(runtime.snapshot().route.phase).toBe(
        stage === 'acquiring' ? 'ACQUIRING' : stage === 'ready' ? 'READY' : 'REQUESTING',
      );
      const signal = s.request.mock.calls[0]?.[2];
      observed(permission);
      await flush();
      s.render();
      expect(runtime.snapshot().route).toMatchObject({
        phase: 'IDLE',
        origin: null,
        response: null,
      });
      if (stage === 'requesting') expect(signal?.aborted).toBe(true);
      if (stage === 'acquiring')
        acquired({ kind: 'success', position: { longitude: 126.978, latitude: 37.5665 } });
      else if (stage === 'requesting') completed({ kind: 'success', response });
      await flush();
      s.render();
      expect(runtime.snapshot().route).toMatchObject({
        phase: 'IDLE',
        origin: null,
        response: null,
      });
      expect(s.request).toHaveBeenCalledTimes(stage === 'acquiring' ? 0 : 1);
      hooks.reset();
    }
  },
);
