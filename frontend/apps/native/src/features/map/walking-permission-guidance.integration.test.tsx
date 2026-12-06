vi.mock('expo-image', () => ({ Image: 'Image' }));
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { NativeAuthContextValue } from '../auth/auth-provider';
import type { NativeSavedPlaceMapHostProps } from './saved-place-map-host';
import { hooks } from './native-sheet-test-support';

const environment = vi.hoisted(() => ({
  observations: vi.fn(async () => 'requestable'),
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
const testLocationUsage = {
  isEnabled: () => true,
  getAvailability: () => 'on' as const,
  subscribe: () => () => undefined,
};
vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  return {
    ...actual,
    useState: (value: unknown) => environment.hooks.useState(value),
    useRef: (value: unknown) => environment.hooks.useRef(value),
    useMemo: (factory: () => unknown, deps: unknown[]) => environment.hooks.useMemo(factory, deps),
    useCallback: (value: unknown, deps: unknown[]) => environment.hooks.useMemo(() => value, deps),
    useEffect: (effect: () => unknown, deps: unknown[]) =>
      environment.hooks.useEffect(effect, deps),
    useLayoutEffect: (effect: () => unknown, deps: unknown[]) =>
      environment.hooks.useEffect(effect, deps),
    useSyncExternalStore: (
      subscribe: (listener: () => void) => () => void,
      snapshot: () => unknown,
    ) => {
      const current = environment.hooks;
      current.useEffect(
        () =>
          subscribe(() => {
            current.dirty = true;
          }),
        [subscribe],
      );
      return snapshot();
    },
  };
});
vi.mock('react-native', async () => ({
  ...(await import('react-native-web')),
  Platform: {
    get OS() {
      return environment.os;
    },
  },
  AppState: {
    get currentState() {
      return environment.state;
    },
    addEventListener: (_: string, listener: (state: string) => void) => {
      environment.listeners.add(listener);
      return { remove: () => environment.listeners.delete(listener) };
    },
  },
  Linking: { addEventListener: () => ({ remove: vi.fn() }), getInitialURL: async () => null },
  PermissionsAndroid: {
    PERMISSIONS: { ACCESS_FINE_LOCATION: 'fine', ACCESS_COARSE_LOCATION: 'coarse' },
    RESULTS: { GRANTED: 'granted' },
    check: async () => false,
    requestMultiple: async () => {
      const granted = await environment.requestPermission();
      return { fine: granted ? 'granted' : 'denied', coarse: granted ? 'granted' : 'denied' };
    },
  },
}));
vi.mock('./native-location-permission-observation', () => ({
  readNativeLocationSettingsPermission: environment.observations,
}));
vi.mock('@maplibre/maplibre-react-native', () => ({
  NetworkManager: {},
  LogManager: {},
  TransformRequestManager: {},
  LocationManager: {
    requestPermissions: environment.requestPermission,
    getCurrentPosition: environment.getPosition,
    addListener: environment.addListener,
    removeListener: environment.removeListener,
  },
}));
vi.mock('react-native-safe-area-context', () => ({
  SafeAreaProvider: 'safe-area',
  useSafeAreaInsets: () => ({ top: 0, bottom: 0, left: 0, right: 0 }),
}));
vi.mock('expo/fetch', () => ({
  fetch: vi.fn(() => {
    throw new Error('No external network in synthetic composition');
  }),
}));
vi.mock('@react-native-async-storage/async-storage', () => ({
  default: {
    getItem: async (key: string) => environment.storage.get(key) ?? null,
    setItem: async (key: string, value: string) => {
      environment.storage.set(key, value);
    },
  },
}));
vi.mock('../auth/auth-platform', () => ({
  createNativeAuthPlatformRuntime: () => environment.runtime,
}));
vi.mock('../../components/ui', () => ({ Button: 'button', Surface: 'surface', Text: 'text' }));
vi.mock('../../components/layout/feature-header', () => ({
  DotoLinkLogo: 'logo',
  FeatureHeader: 'header',
}));
vi.mock('./local-map-canvas', () => ({ LocalMapCanvas: 'canvas' }));
vi.mock('./native-v3-cartography-preview', () => ({ NativeV3CartographyPreview: 'v3-preview' }));
vi.mock('./native-user-location-platform', () => ({
  createNativeUserLocationRuntimePort: () => ({
    inspectPermission: async () => 'requestable',
    inspectPermissionAfterSettings: async () => 'requestable',
    requestPermission: async () => 'requestable',
    hasCurrentFix: async () => false,
    observeFix: () => () => undefined,
    openSettings: async () => undefined,
  }),
}));
vi.mock('./map-place-sheet', () => ({ MapPlaceSheet: 'place-sheet' }));
vi.mock('./saved-place-walking-route-panel', () => ({
  NativeSavedPlaceWalkingRoutePanel: 'route-panel',
}));

import { NativeAuthProvider } from '../auth/index';
import { NativeAuthRuntime } from '../auth/auth-runtime';
import {
  NativeAuthVault,
  NATIVE_AUTH_INSTALL_MARKER_KEY,
  NATIVE_AUTH_INSTALL_MARKER_VALUE,
} from '../auth/auth-vault';
import type { NativeAuthApi } from '../auth/auth-api';
import { MapHomeScreen } from '.';

// Repository-fixed synthetic non-user fixtures, never sampled from a device or service.
const SYNTHETIC_NOW = Date.parse('2026-08-15T07:30:00Z');
const SYNTHETIC_CARD = '10000000-0000-4000-8000-000000000241';
const SYNTHETIC_POSITION = {
  coords: { longitude: 126.978, latitude: 37.5665, accuracy: 12 },
  timestamp: SYNTHETIC_NOW,
};
const SYNTHETIC_ROUTE = {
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
} as const;
const ACCOUNT = {
  schemaVersion: '1',
  state: 'authenticated',
  provider: 'kakao',
  policyAcceptanceRequired: false,
} as const;

function deferred<T>() {
  let resolve: (value: T) => void = () => undefined;
  const promise = new Promise<T>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}
const flush = async () => {
  for (let i = 0; i < 30; i++) await Promise.resolve();
};
const createHooks = () =>
  Object.assign(Object.create(hooks), { cursor: 0, slots: [], effects: [], dirty: false });
let providerHooks = createHooks();
let mapHooks = createHooks();
const onReturnTarget = () => undefined;
const androidLifecycle = {
  ticket: 0,
  state: 'pending' as 'pending' | 'paused' | 'returned' | 'left' | 'unknown',
  begin() {
    this.ticket += 1;
    this.state = 'pending';
    return this.ticket;
  },
  snapshot(id: number) {
    return id === this.ticket ? this.state : 'unknown';
  },
  finish(id: number) {
    if (id === this.ticket) this.ticket = 0;
  },
};

async function fixture(waitForActive = true, placeProfile?: 'NAVER_V1', savedPlaceLibraryRequester?: import('../auth/auth-runtime').NativeAuthRuntimeDependencies['savedPlaceLibraryRequester']) {
  const secure = new Map<string, string>();
  const marker = new Map([[NATIVE_AUTH_INSTALL_MARKER_KEY, NATIVE_AUTH_INSTALL_MARKER_VALUE]]);
  const vault = new NativeAuthVault(
    {
      isAvailable: async () => true,
      read: async (key) => secure.get(key) ?? null,
      write: async (key, value) => {
        secure.set(key, value);
      },
      remove: async (key) => {
        secure.delete(key);
      },
    },
    {
      read: async (key) => marker.get(key) ?? null,
      write: async (key, value) => {
        marker.set(key, value);
      },
    },
  );
  const opaque = 'cGlucG9wLWZpeHR1cmUtYWNjZXNzAAAAAAAAAAAAAAA';
  const tokens = {
    kind: 'session-issued',
    accessToken: `pp_at_v1.${opaque}`,
    refreshToken: `pp_rt_v1.${opaque}`,
    accessExpiresAt: '2026-08-15T07:45:00Z',
    refreshIdleExpiresAt: '2026-08-22T07:30:00Z',
    sessionAbsoluteExpiresAt: '2026-09-14T07:30:00Z',
  } as const;
  await vault.initialize();
  await vault.saveLoginHandoff(
    'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
    'map',
    '2026-08-15T07:30:00Z',
  );
  await vault.saveIssuedSession(tokens, {
    verifier: 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
    signupTicket: null,
  });
  let now = SYNTHETIC_NOW;
  const api = {
    bootstrap: vi.fn(async () => ({
      schemaVersion: '1',
      provider: 'kakao',
      enabled: true,
      channelReady: true,
      policy: {
        termsVersion: '2026-08-01',
        privacyVersion: '2026-08-01',
        termsPath: '/legal/terms/2026-08-01',
        privacyPath: '/legal/privacy/2026-08-01',
      },
    })),
    refresh: vi.fn(async () => tokens),
    me: vi.fn(async () => ACCOUNT),
    logout: vi.fn(async () => undefined),
  };
  const requester = {
    request: vi.fn(async () => ({ kind: 'success', response: SYNTHETIC_ROUTE })),
  };
  const runtime = new NativeAuthRuntime({
    placeProfile,
    savedPlaceLibraryRequester,
    api: api as unknown as NativeAuthApi,
    browser: { openAuthorization: async () => 'opened', openPolicy: async () => undefined },
    crypto: {
      randomBytes: async (size) => new Uint8Array(size),
      sha256: async () => new Uint8Array(32),
    },
    callbackUri: 'https://native.pinpop.example/auth/kakao/native',
    webOrigin: 'https://pinpop.example',
    vault,
    now: () => now,
    savedPlaceWalkingRouteRequester: requester as never,
    savedPlaceRequester: { request: vi.fn() } as never,
    savedPlaceDetailRequester: { request: vi.fn() } as never,
  });
  environment.runtime = runtime;
  const onDirectDirectionsRequested = vi.fn();
  let auth: NativeAuthContextValue;
  let map: NativeSavedPlaceMapHostProps;
  let surfaceActive = true;
  let directions: { generation: number; cardId: string; consumed: boolean } | null = null;
  const takeDirections = (generation: number) => {
    if (!directions || directions.generation !== generation || directions.consumed) return null;
    directions = { ...directions, consumed: true };
    return directions.cardId;
  };
  const render = () => {
    environment.hooks = providerHooks;
    const provider = providerHooks.render(() =>
      NativeAuthProvider({
        children: null,
        onReturnTarget,
        androidWalkingRoutePermissionLifecycle:
          environment.os === 'android' ? androidLifecycle : null,
      }),
    ) as { props: { value: NativeAuthContextValue } };
    auth = provider.props.value;
    environment.hooks = mapHooks;
    const root = mapHooks.render(() =>
      MapHomeScreen({
        onDirectDirectionsRequested,
        active: surfaceActive,
        detailDirectionsIntent: directions,
        takeDetailDirections: takeDirections,
        locationUsage: testLocationUsage,
        savedPlacePort: {
          settled: auth.state.phase !== 'bootstrapping' && auth.state.phase !== 'refreshing',
          authenticated: auth.state.phase === 'authenticated' || auth.state.phase === 'refreshing',
          active: auth.savedPlaceRuntimeActive && surfaceActive,
          principalEpoch: auth.savedPlacePrincipalEpoch,
          currentPrincipalEpoch: auth.currentSavedPlacePrincipalEpoch,
          foreground: auth.savedPlaceForegroundResult,
          walkingRoutePermission: auth.walkingRoutePermission,
          request: auth.requestSavedPlaceMapPreview,
          requestWalkingRoute: auth.requestSavedPlaceWalkingRoute,
        },
      }),
    ) as { props: NativeSavedPlaceMapHostProps };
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
      if (state === 'active' && androidLifecycle.state === 'paused')
        androidLifecycle.state = 'returned';
    }
    environment.state = state;
    environment.listeners.forEach((listener) => listener(state));
    render();
  };
  const start = async () => {
    map.onWalkingRouteRequest!(SYNTHETIC_CARD);
    await flush();
    render();
    expect(map.walkingRouteSnapshot?.disclosureOpen).toBe(true);
    expect(environment.requestPermission).not.toHaveBeenCalled();
    expect(environment.getPosition).not.toHaveBeenCalled();
    map.onWalkingRouteConfirmDisclosure!();
    await flush();
    render();
    expect(environment.requestPermission).toHaveBeenCalledOnce();
  };
  return {
    runtime,
    requester,
    api,
    onDirectDirectionsRequested,
    start,
    emit,
    render,
    refreshTokens: tokens,
    expireAccess: () => {
      now = SYNTHETIC_NOW + 16 * 60_000;
    },
    leaveSurface: () => {
      surfaceActive = false;
      render();
    },
    startDirections: () => {
      directions = { generation: 1, cardId: SYNTHETIC_CARD, consumed: false };
      render();
    },
    get auth() {
      return auth!;
    },
    get map() {
      return map!;
    },
  };
}

beforeEach(() => {
  (globalThis as { __DEV__?: boolean }).__DEV__ = true;
  vi.stubEnv('EXPO_PUBLIC_PINPOP_API_BASE_URL', 'https://api.pinpop.example');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN', 'https://native.pinpop.example');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN', 'https://pinpop.example');
  vi.spyOn(Date, 'now').mockReturnValue(SYNTHETIC_NOW);
  environment.observations.mockReset().mockResolvedValue('requestable');
  environment.state = 'active';
  environment.os = 'ios';
  environment.storage.clear();
  environment.listeners.clear();
  androidLifecycle.ticket = 0;
  androidLifecycle.state = 'pending';
  environment.getPosition.mockReset().mockImplementation(async () => ({
    ...SYNTHETIC_POSITION,
    timestamp: environment.os === 'ios' ? SYNTHETIC_NOW / 1_000 : SYNTHETIC_NOW,
  }));
  environment.requestPermission.mockReset();
  environment.addListener.mockClear();
  environment.removeListener.mockClear();
  providerHooks = createHooks();
  mapHooks = createHooks();
});
afterEach(() => {
  mapHooks.reset();
  providerHooks.reset();
  vi.restoreAllMocks();
  vi.unstubAllEnvs();
  vi.useRealTimers();
});

it('observes admitted direct map directions without double-counting a detail handoff', async () => {
  const subject = await fixture();
  await flush();
  subject.render();
  subject.startDirections();
  await flush();
  subject.render();
  expect(subject.map.walkingRouteSnapshot?.disclosureOpen).toBe(true);
  expect(subject.onDirectDirectionsRequested).not.toHaveBeenCalled();
  subject.map.onWalkingRouteCancelDisclosure!();
  subject.map.onWalkingRouteRequest!(SYNTHETIC_CARD);
  await flush();
  expect(subject.onDirectDirectionsRequested).toHaveBeenCalledExactlyOnceWith();
});

it('does not observe a direct map request after the map loses its active owner', async () => {
  const subject = await fixture();
  subject.leaveSurface();
  subject.map.onWalkingRouteRequest!(SYNTHETIC_CARD);
  await flush();
  expect(subject.onDirectDirectionsRequested).not.toHaveBeenCalled();
  expect(subject.map.walkingRouteSnapshot?.disclosureOpen).toBe(false);
});

it.each([false, true])(
  'keeps the explicit walking permission request when disclosure closes before inactive=%s',
  async (delayedInactive) => {
    const permission = deferred<boolean>();
    environment.requestPermission.mockReturnValue(permission.promise);
    const subject = await fixture();
    await flush();
    subject.render();
    subject.startDirections();
    await flush();
    subject.render();
    expect(subject.map.walkingRouteSnapshot?.disclosureOpen).toBe(true);
    expect(subject.map.walkingRouteSnapshot?.disclosureStorageFailed).toBe(false);
    subject.map.onLocationCoveredChange!(true);
    subject.render();
    await flush();
    subject.render();
    subject.map.onWalkingRouteConfirmDisclosure!();
    await flush();
    subject.render();
    expect(environment.requestPermission).toHaveBeenCalledOnce();
    expect(subject.map.walkingRouteSnapshot?.route.phase).toBe('ACQUIRING');
    if (!delayedInactive) subject.emit('inactive');
    subject.map.onLocationCoveredChange!(false);
    subject.render();
    await flush();
    subject.render();
    expect(subject.map.walkingRouteSnapshot?.route.phase).toBe('ACQUIRING');
    if (delayedInactive) subject.emit('inactive');
    environment.observations.mockResolvedValue('granted');
    permission.resolve(true);
    await flush();
    subject.render();
    subject.emit('active');
    await flush();
    subject.render();
    expect(subject.requester.request).toHaveBeenCalledOnce();
    expect(subject.map.walkingRouteSnapshot?.route.phase).toBe('READY');
  },
);

it('publishes cold-start, changed and revoked place epochs from the real runtime subscription without a foreground round trip', async () => {
  const wire = (await import('../../../../../packages/shared/src/saved-place-card-library-list-client/neutral-wire.fixture.json')).default;
  const epochB = '10000000-0000-4000-8000-000000000099';
  const requester = {requestList: vi.fn().mockResolvedValueOnce({kind: 'success', value: wire})
    .mockResolvedValueOnce({kind: 'success', value: {...wire, dataEpoch: epochB}})
    .mockResolvedValueOnce({kind: 'problem', problem: {code: 'PLACE_CAPABILITY_UNAVAILABLE', status: 503, retryable: false}})};
  const subject = await fixture(true, 'NAVER_V1', requester as never);
  subject.api.refresh.mockClear();
  expect(subject.auth.placeDataEpoch).toBeNull();
  const owner = subject.auth.notificationPrincipalEpoch;
  const initialInteraction = subject.auth.placeInteractionEpoch!;
  const signal = new AbortController().signal;
  await subject.auth.requestSavedPlaceLibrary({limit: 20}, false, signal); subject.render();
  expect(subject.auth.placeDataEpoch).toBe(wire.dataEpoch);
  expect(subject.auth.placeInteractionEpoch).toBe(initialInteraction);
  await subject.auth.requestSavedPlaceLibrary({limit: 20}, false, signal); subject.render();
  expect(subject.auth.placeDataEpoch).toBe(epochB);
  expect(subject.auth.placeInteractionEpoch).toBeGreaterThan(initialInteraction);
  await subject.auth.requestSavedPlaceLibrary({limit: 20}, false, signal); subject.render();
  expect(subject.auth.placeDataEpoch).toBeNull();
  expect(subject.auth.state.phase).toBe('authenticated');
  expect(subject.auth.notificationPrincipalEpoch).toBe(owner);
  expect(subject.api.refresh).not.toHaveBeenCalled();
  expect(subject.api.logout).not.toHaveBeenCalled();
});
