vi.mock('expo-image', () => ({ Image: 'Image' }));
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { NativeAuthContextValue } from '../auth-provider';
import type { NativeSavedPlaceMapHostProps } from '../../map/saved-place-map-host';
import { hooks } from '../../map/native-sheet-test-support';

const environment = vi.hoisted(() => ({
  hooks: null as any,
  runtime: null as any,
  state: 'active' as string | null,
  os: 'ios',
  listeners: new Set<(state: string) => void>(),
  storage: new Map<string, string>(),
  requestPermission: vi.fn<() => Promise<boolean>>(),
  getPosition: vi.fn<() => Promise<unknown>>(),
  addListener: vi.fn(),
  removeListener: vi.fn(),
}));
vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  return {
    ...actual,
    useState: (value: unknown) => environment.hooks.useState(value),
    useRef: (value: unknown) => environment.hooks.useRef(value),
    useMemo: (factory: () => unknown, deps: unknown[]) => environment.hooks.useMemo(factory, deps),
    useCallback: (value: unknown, deps: unknown[]) => environment.hooks.useMemo(() => value, deps),
    useEffect: (effect: () => unknown, deps: unknown[]) => environment.hooks.useEffect(effect, deps),
    useLayoutEffect: (effect: () => unknown, deps: unknown[]) => environment.hooks.useEffect(effect, deps),
    useSyncExternalStore: (subscribe: (listener: () => void) => () => void, snapshot: () => unknown) => {
      const current = environment.hooks;
      current.useEffect(() => subscribe(() => { current.dirty = true; }), [subscribe]);
      return snapshot();
    },
  };
});
vi.mock('react-native', async () => ({
  ...await import('react-native-web'),
  Platform: { get OS() { return environment.os; } },
  AppState: {
    get currentState() { return environment.state; },
    addEventListener: (_: string, listener: (state: string) => void) => {
      environment.listeners.add(listener);
      return { remove: () => environment.listeners.delete(listener) };
    },
  },
  Linking: { addEventListener: () => ({ remove: vi.fn() }), getInitialURL: async () => null },
  PermissionsAndroid: {
    PERMISSIONS: { ACCESS_FINE_LOCATION: 'fine', ACCESS_COARSE_LOCATION: 'coarse' },
    RESULTS: { GRANTED: 'granted' }, check: async () => false,
    requestMultiple: async () => {
      const granted = await environment.requestPermission();
      return { fine: granted ? 'granted' : 'denied', coarse: granted ? 'granted' : 'denied' };
    },
  },
}));
vi.mock('@maplibre/maplibre-react-native', () => ({
  NetworkManager: {}, LogManager: {}, TransformRequestManager: {},
  LocationManager: {
    requestPermissions: environment.requestPermission,
    getCurrentPosition: environment.getPosition,
    addListener: environment.addListener,
    removeListener: environment.removeListener,
  },
}));
vi.mock('react-native-safe-area-context', () => ({
  SafeAreaProvider: 'safe-area', useSafeAreaInsets: () => ({ top: 0, bottom: 0, left: 0, right: 0 }),
}));
vi.mock('expo/fetch', () => ({ fetch: vi.fn(() => { throw new Error('No external network in synthetic composition'); }) }));
vi.mock('@react-native-async-storage/async-storage', () => ({ default: {
  getItem: async (key: string) => environment.storage.get(key) ?? null,
  setItem: async (key: string, value: string) => { environment.storage.set(key, value); },
} }));
vi.mock('../auth-platform', () => ({ createNativeAuthPlatformRuntime: () => environment.runtime }));
vi.mock('../../../components/ui', () => ({ Button: 'button', Surface: 'surface', Text: 'text' }));
vi.mock('../../../components/layout/feature-header', () => ({ DotoLinkLogo: 'logo', FeatureHeader: 'header' }));
vi.mock('../../map/local-map-canvas', () => ({ LocalMapCanvas: 'canvas' }));
vi.mock('../../map/native-v3-cartography-preview', () => ({ NativeV3CartographyPreview: 'v3-preview' }));
vi.mock('../../map/native-user-location-platform', () => ({ createNativeUserLocationRuntimePort: () => ({
  inspectPermission: async () => 'requestable',
  inspectPermissionAfterSettings: async () => 'requestable',
  requestPermission: async () => 'requestable',
  hasCurrentFix: async () => false,
  observeFix: () => () => undefined,
  openSettings: async () => undefined,
}) }));
vi.mock('../../map/map-place-sheet', () => ({ MapPlaceSheet: 'place-sheet' }));
vi.mock('../../map/saved-place-walking-route-panel', () => ({ NativeSavedPlaceWalkingRoutePanel: 'route-panel' }));

import { NativeAuthProvider } from '../index';
import { NativeAuthRuntime } from '../auth-runtime';
import { NativeAuthVault, NATIVE_AUTH_INSTALL_MARKER_KEY, NATIVE_AUTH_INSTALL_MARKER_VALUE } from '../auth-vault';
import type { NativeAuthApi } from '../auth-api';
import { MapHomeScreen } from '../../map';

// Repository-fixed synthetic non-user fixtures, never sampled from a device or service.
const SYNTHETIC_NOW = Date.parse('2026-08-15T07:30:00Z');
const SYNTHETIC_CARD = '10000000-0000-4000-8000-000000000241';
const SYNTHETIC_POSITION = { coords: { longitude: 126.978, latitude: 37.5665, accuracy: 12 }, timestamp: SYNTHETIC_NOW };
const SYNTHETIC_ROUTE = {
  schemaVersion: 'pinpop-saved-place-walking-route.v2',
  route: { mode: 'WALK', distanceMeters: 1420, durationSeconds: 1020,
    geometry: { type: 'LineString', coordinates: [[126.978, 37.5665], [126.984, 37.571]] },
    provider: 'KAKAO_MAP', attribution: { displayText: '카카오맵 제공' } },
} as const;
const ACCOUNT = { schemaVersion: '1', state: 'authenticated', provider: 'kakao', policyAcceptanceRequired: false } as const;

function deferred<T>() {
  let resolve: (value: T) => void = () => undefined;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}
const flush = async () => { for (let i = 0; i < 30; i++) await Promise.resolve(); };
const createHooks = () => Object.assign(Object.create(hooks), { cursor: 0, slots: [], effects: [], dirty: false });
let providerHooks = createHooks();
let mapHooks = createHooks();
const onReturnTarget = () => undefined;
const androidLifecycle = {
  ticket: 0,
  state: 'pending' as 'pending' | 'paused' | 'returned' | 'left' | 'unknown',
  begin() { this.ticket += 1; this.state = 'pending'; return this.ticket; },
  snapshot(id: number) { return id === this.ticket ? this.state : 'unknown'; },
  finish(id: number) { if (id === this.ticket) this.ticket = 0; },
};

async function fixture(waitForActive = true) {
  const secure = new Map<string, string>();
  const marker = new Map([[NATIVE_AUTH_INSTALL_MARKER_KEY, NATIVE_AUTH_INSTALL_MARKER_VALUE]]);
  const vault = new NativeAuthVault({
    isAvailable: async () => true,
    read: async (key) => secure.get(key) ?? null,
    write: async (key, value) => { secure.set(key, value); },
    remove: async (key) => { secure.delete(key); },
  }, {
    read: async (key) => marker.get(key) ?? null,
    write: async (key, value) => { marker.set(key, value); },
  });
  const opaque = 'cGlucG9wLWZpeHR1cmUtYWNjZXNzAAAAAAAAAAAAAAA';
  const tokens = {
    kind: 'session-issued', accessToken: `pp_at_v1.${opaque}`, refreshToken: `pp_rt_v1.${opaque}`,
    accessExpiresAt: '2026-08-15T07:45:00Z', refreshIdleExpiresAt: '2026-08-22T07:30:00Z', sessionAbsoluteExpiresAt: '2026-09-14T07:30:00Z',
  } as const;
  await vault.initialize();
  await vault.saveLoginHandoff('AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA', 'map', '2026-08-15T07:30:00Z');
  await vault.saveIssuedSession(tokens, { verifier: 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA', signupTicket: null });
  let now = SYNTHETIC_NOW;
  const api = {
    bootstrap: vi.fn(async () => ({ schemaVersion: '1', provider: 'kakao', enabled: true, channelReady: true,
      policy: { termsVersion: '2026-08-01', privacyVersion: '2026-08-01', termsPath: '/legal/terms/2026-08-01', privacyPath: '/legal/privacy/2026-08-01' } })),
    refresh: vi.fn(async () => tokens), me: vi.fn(async () => ACCOUNT), logout: vi.fn(async () => undefined),
  };
  const requester = { request: vi.fn(async () => ({ kind: 'success', response: SYNTHETIC_ROUTE })) };
  const runtime = new NativeAuthRuntime({
    api: api as unknown as NativeAuthApi,
    browser: { openAuthorization: async () => 'opened', openPolicy: async () => undefined },
    crypto: { randomBytes: async (size) => new Uint8Array(size), sha256: async () => new Uint8Array(32) },
    callbackUri: 'https://native.pinpop.example/auth/kakao/native', webOrigin: 'https://pinpop.example',
    vault, now: () => now, savedPlaceWalkingRouteRequester: requester as never,
    savedPlaceRequester: { request: vi.fn() } as never,
    savedPlaceDetailRequester: { request: vi.fn() } as never,
  });
  environment.runtime = runtime;
  let auth: NativeAuthContextValue;
  let map: NativeSavedPlaceMapHostProps;
  let surfaceActive = true;
  const render = () => {
    environment.hooks = providerHooks;
    const provider = providerHooks.render(() => NativeAuthProvider({
      children: null,
      onReturnTarget,
      androidWalkingRoutePermissionLifecycle: environment.os === 'android' ? androidLifecycle : null,
    })) as { props: { value: NativeAuthContextValue } };
    auth = provider.props.value;
    environment.hooks = mapHooks;
    const root = mapHooks.render(() => MapHomeScreen({ active: surfaceActive, savedPlacePort: {
      settled: auth.state.phase !== 'bootstrapping' && auth.state.phase !== 'refreshing',
      authenticated: auth.state.phase === 'authenticated' || auth.state.phase === 'refreshing',
      active: auth.savedPlaceRuntimeActive && surfaceActive, principalEpoch: auth.savedPlacePrincipalEpoch,
      currentPrincipalEpoch: auth.currentSavedPlacePrincipalEpoch, foreground: auth.savedPlaceForegroundResult,
      walkingRoutePermission: auth.walkingRoutePermission,
      request: auth.requestSavedPlaceMapPreview, requestWalkingRoute: auth.requestSavedPlaceWalkingRoute,
    } })) as { props: NativeSavedPlaceMapHostProps };
    map = root.props;
    return map;
  };
  render();
  await vi.waitFor(() => {
    render();
    expect(auth.state.phase).toBe('authenticated');
    if (waitForActive) expect(auth.savedPlaceRuntimeActive).toBe(true);
  });
  const emit = (state: string) => {
    if (environment.os === 'android' && androidLifecycle.ticket !== 0) {
      if (state === 'inactive') androidLifecycle.state = 'paused';
      if (state === 'active' && androidLifecycle.state === 'paused') androidLifecycle.state = 'returned';
    }
    environment.state = state;
    environment.listeners.forEach((listener) => listener(state));
    render();
  };
  const start = async () => {
    map.onWalkingRouteRequest!(SYNTHETIC_CARD);
    await flush(); render();
    expect(map.walkingRouteSnapshot?.disclosureOpen).toBe(true);
    expect(environment.requestPermission).not.toHaveBeenCalled();
    expect(environment.getPosition).not.toHaveBeenCalled();
    map.onWalkingRouteConfirmDisclosure!();
    await flush(); render();
    expect(environment.requestPermission).toHaveBeenCalledOnce();
  };
  return { runtime, requester, api, start, emit, render, refreshTokens: tokens,
    expireAccess: () => { now = SYNTHETIC_NOW + 16 * 60_000; },
    leaveSurface: () => { surfaceActive = false; render(); },
    get auth() { return auth!; }, get map() { return map!; },
  };
}

beforeEach(() => {
  (globalThis as { __DEV__?: boolean }).__DEV__ = true;
  vi.stubEnv('EXPO_PUBLIC_PINPOP_API_BASE_URL', 'https://api.pinpop.example');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN', 'https://native.pinpop.example');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN', 'https://pinpop.example');
  vi.spyOn(Date, 'now').mockReturnValue(SYNTHETIC_NOW);
  environment.state = 'active'; environment.os = 'ios'; environment.storage.clear(); environment.listeners.clear();
  androidLifecycle.ticket = 0; androidLifecycle.state = 'pending';
  environment.getPosition.mockReset().mockImplementation(async () => ({
    ...SYNTHETIC_POSITION,
    timestamp: environment.os === 'ios' ? SYNTHETIC_NOW / 1_000 : SYNTHETIC_NOW,
  }));
  environment.requestPermission.mockReset(); environment.addListener.mockClear(); environment.removeListener.mockClear();
  providerHooks = createHooks(); mapHooks = createHooks();
});
afterEach(() => { mapHooks.reset(); providerHooks.reset(); vi.restoreAllMocks(); vi.unstubAllEnvs(); vi.useRealTimers(); });

describe('production Auth provider + Map public composition permission recovery', () => {
  it('continues the Android permission dialog background exactly once after active and SAME', async () => {
    environment.os = 'android';
    const permission = deferred<boolean>(); environment.requestPermission.mockReturnValue(permission.promise);
    const subject = await fixture(); await subject.start();
    subject.emit('inactive'); subject.emit('background');
    permission.resolve(true);
    await flush(); subject.render();
    expect(environment.getPosition).not.toHaveBeenCalled();
    expect(subject.requester.request).not.toHaveBeenCalled();
    subject.emit('active'); await flush(); subject.render();
    expect(subject.requester.request).toHaveBeenCalledOnce();
    expect(subject.map.walkingRouteSnapshot?.route).toMatchObject({
      phase: 'READY', squirrelVisible: true, routeVisible: true,
      response: SYNTHETIC_ROUTE,
    });
    subject.map.onWalkingRouteClear!(); subject.render();
    expect(subject.map.walkingRouteSnapshot?.route).toMatchObject({ phase: 'IDLE', origin: null, response: null });
  });

  it('drops Android Home during a permission dialog before a late result can acquire or POST', async () => {
    environment.os = 'android';
    const permission = deferred<boolean>(); environment.requestPermission.mockReturnValue(permission.promise);
    const subject = await fixture(); await subject.start();
    subject.emit('inactive'); subject.emit('background');
    androidLifecycle.state = 'left';
    permission.resolve(true);
    subject.emit('active'); await flush(); subject.render();
    expect(environment.getPosition).not.toHaveBeenCalled();
    expect(subject.requester.request).not.toHaveBeenCalled();
    expect(subject.map.walkingRouteSnapshot?.route.phase).toBe('IDLE');
  });

  it.each(['ios', 'android'])('arms the first real active after an unknown cold-launch state (%s)', async (os) => {
    environment.os = os;
    environment.state = null;
    environment.requestPermission.mockResolvedValue(true);
    const subject = await fixture(false);
    expect(subject.auth.savedPlaceRuntimeActive).toBe(false);
    expect(subject.auth.walkingRoutePermission.currentPrincipalEpoch()).toBeNull();
    subject.map.onWalkingRouteRequest!(SYNTHETIC_CARD);
    await flush(); subject.render();
    expect(environment.requestPermission).not.toHaveBeenCalled();
    expect(environment.getPosition).not.toHaveBeenCalled();
    expect(subject.requester.request).not.toHaveBeenCalled();

    const refresh = deferred<typeof subject.refreshTokens>();
    subject.expireAccess(); subject.api.refresh.mockReturnValueOnce(refresh.promise);
    subject.emit('active'); await flush(); subject.render();
    expect(subject.auth.walkingRoutePermission.currentPrincipalEpoch()).toBeNull();
    expect(environment.getPosition).not.toHaveBeenCalled();
    expect(subject.requester.request).not.toHaveBeenCalled();
    refresh.resolve(subject.refreshTokens);
    await flush(); subject.render();
    expect(subject.auth.savedPlaceRuntimeActive).toBe(true);
    expect(subject.auth.walkingRoutePermission.currentPrincipalEpoch()).not.toBeNull();
    subject.emit('active');
    await subject.start(); await flush(); subject.render();
    expect(subject.requester.request).toHaveBeenCalledOnce();
    expect(subject.map.walkingRouteSnapshot?.route.phase).toBe('READY');
    subject.map.onWalkingRouteClear!(); subject.render();
  });

  it.each(['ios', 'android'])('purges a READY route when same-session refresh removes current authority (%s)', async (os) => {
    environment.os = os;
    environment.requestPermission.mockResolvedValue(true);
    const subject = await fixture();
    await subject.start(); await flush(); subject.render();
    expect(subject.map.walkingRouteSnapshot?.route.phase).toBe('READY');
    const previousPort = subject.map.port;
    const refresh = deferred<typeof subject.refreshTokens>();
    subject.expireAccess(); subject.api.refresh.mockReturnValueOnce(refresh.promise);
    const recovery = subject.runtime.onForeground();
    await flush(); subject.render();
    expect(subject.auth.state.phase).toBe('refreshing');
    expect(subject.map.port).toMatchObject({
      active: previousPort?.active, authenticated: previousPort?.authenticated,
      principalEpoch: previousPort?.principalEpoch,
    });
    expect(subject.auth.walkingRoutePermission.currentPrincipalEpoch()).toBeNull();
    expect(subject.map.walkingRouteSnapshot?.route).toMatchObject({ phase: 'IDLE', origin: null, response: null });
    refresh.resolve(subject.refreshTokens);
    await recovery; await flush(); subject.render();
    expect(subject.auth.state.phase).toBe('authenticated');
    expect(subject.map.walkingRouteSnapshot?.route).toMatchObject({ phase: 'IDLE', origin: null, response: null });
    expect(subject.requester.request).toHaveBeenCalledOnce();
  });

  it.each([
    ['ios', 'grant-first'], ['ios', 'auth-first'], ['android', 'grant-first'], ['android', 'auth-first'],
  ])('continues one first-use intent after genuine invalidation and SAME (%s, %s)', async (os, order) => {
    environment.os = os;
    const permission = deferred<boolean>(); environment.requestPermission.mockReturnValue(permission.promise);
    const subject = await fixture(); await subject.start();
    const epoch = subject.runtime.getSavedPlacePrincipalEpoch();
    const refresh = deferred<any>();
    subject.expireAccess(); subject.api.refresh.mockReturnValueOnce(refresh.promise);
    subject.emit('inactive');
    expect(subject.auth.savedPlaceRuntimeActive).toBe(false);
    expect(subject.runtime.getWalkingRoutePermissionPrincipalEpoch()).toBeNull();
    expect(subject.runtime.getSavedPlacePrincipalEpoch()).toBeGreaterThan(epoch);
    expect(subject.map.walkingRouteSnapshot?.route.origin).toBeNull();
    if (order === 'grant-first') permission.resolve(true);
    await flush();
    expect(environment.getPosition).not.toHaveBeenCalled(); expect(subject.requester.request).not.toHaveBeenCalled();
    subject.emit('active'); await flush(); subject.render();
    expect(subject.auth.savedPlaceRuntimeActive).toBe(false);
    expect(subject.requester.request).not.toHaveBeenCalled();
    refresh.resolve(await subject.api.refresh.mock.results[0]!.value);
    await flush(); subject.render();
    if (order === 'auth-first') {
      expect(environment.getPosition).not.toHaveBeenCalled();
      expect(subject.requester.request).not.toHaveBeenCalled();
      permission.resolve(true);
    }
    await flush(); subject.render();
    expect(subject.auth.savedPlaceForegroundResult?.outcome).toBe('SAME');
    expect(subject.requester.request).toHaveBeenCalledOnce();
    expect(subject.map.walkingRouteSnapshot?.route.phase).toBe('READY');
    expect(subject.map.walkingRouteSnapshot?.route.response).toEqual(SYNTHETIC_ROUTE);
    subject.map.onWalkingRouteClear!(); subject.render();
    expect(subject.map.walkingRouteSnapshot?.route).toMatchObject({ phase: 'IDLE', origin: null, response: null });
    expect(environment.removeListener).toHaveBeenCalledOnce();
  });

  it('reports denial after revalidation, keeps the marker and reads no fix', async () => {
    const permission = deferred<boolean>(); environment.requestPermission.mockReturnValue(permission.promise);
    const subject = await fixture(); await subject.start();
    subject.emit('inactive'); permission.resolve(false); subject.emit('active');
    await flush(); subject.render();
    expect(subject.map.walkingRouteSnapshot?.route.failure).toMatchObject({ kind: 'LOCAL', reason: 'PERMISSION_DENIED' });
    expect(environment.getPosition).not.toHaveBeenCalled(); expect(subject.requester.request).not.toHaveBeenCalled();
    subject.map.onWalkingRouteRequest!(SYNTHETIC_CARD); await flush(); subject.render();
    expect(subject.map.walkingRouteSnapshot?.disclosureOpen).toBe(false);
    subject.map.onWalkingRouteClear!();
  });

  it.each(['background', 'logout', 'clear', 'surface', 'unmount', 'destination'])('never resumes a revoked %s intent from a late grant', async (reason) => {
    const permission = deferred<boolean>(); environment.requestPermission.mockReturnValue(permission.promise);
    const subject = await fixture(); await subject.start(); subject.emit('inactive');
    if (reason === 'background') subject.emit('background');
    if (reason === 'logout') await subject.runtime.clearLocalSession();
    if (reason === 'clear') subject.map.onWalkingRouteClear!();
    if (reason === 'surface') subject.leaveSurface();
    if (reason === 'unmount') mapHooks.reset();
    if (reason === 'destination') subject.map.onWalkingRouteDestinationChange!('10000000-0000-4000-8000-000000000242');
    permission.resolve(true); subject.emit('active'); await flush(); subject.render();
    expect(environment.getPosition).not.toHaveBeenCalled(); expect(subject.requester.request).not.toHaveBeenCalled();
    expect(subject.map.walkingRouteSnapshot?.route.phase).toBe('IDLE');
  });

  it('purges an established route on ordinary inactive and rejects a late POST result', async () => {
    environment.requestPermission.mockResolvedValue(true);
    const subject = await fixture();
    const response = deferred<any>(); subject.requester.request.mockReturnValueOnce(response.promise);
    await subject.start(); await flush(); subject.render();
    expect(subject.map.walkingRouteSnapshot?.route.phase).toBe('REQUESTING');
    subject.emit('inactive');
    response.resolve({ kind: 'success', response: SYNTHETIC_ROUTE });
    subject.emit('active'); await flush(); subject.render();
    expect(subject.map.walkingRouteSnapshot?.route).toMatchObject({ phase: 'IDLE', origin: null, response: null });
    expect(subject.requester.request).toHaveBeenCalledOnce();
  });
});
