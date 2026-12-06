import { createElement } from 'react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import {
  hooks,
  elements,
  frames as animationFrames,
  type TestElement,
} from './native-sheet-test-support';
const state = vi.hoisted(() => ({
  frame: null as any,
  listControl: null as any,
  savedCollection: null as any,
  savedFocus: undefined as any,
  mapCovered: false,
  recentInteraction: undefined as any,
  foreground: 'active',
  rationaleAcknowledged: true,
  appListeners: new Set<(value: string) => void>(),
  fixes: new Set<(value: unknown) => void>(),
  readPermission: vi.fn(() => 'granted'),
  readSettingsPermission: vi.fn(() => 'granted'),
  requestPermission: vi.fn(),
  settings: vi.fn(),
  easeTo: vi.fn(),
  flyTo: vi.fn(),
  dismissKeyboard: vi.fn(),
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: (v: unknown) => state.frame.useState(v),
  useRef: (v: unknown) => state.frame.useRef(v),
  useMemo: (fn: () => unknown, deps: unknown[]) => state.frame.useMemo(fn, deps),
  useCallback: (fn: unknown, deps: unknown[]) => state.frame.useMemo(() => fn, deps),
  useEffect: (fn: () => void, deps: unknown[]) => state.frame.useEffect(fn, deps),
  useLayoutEffect: (fn: () => void, deps: unknown[]) => state.frame.useEffect(fn, deps),
  useSyncExternalStore: (subscribe: any, snapshot: any) => {
    const frame = state.frame;
    frame.useEffect(
      () =>
        subscribe(() => {
          frame.dirty = true;
        }),
      [subscribe],
    );
    return snapshot();
  },
}));
vi.mock('react-native', async () => {
  const actual = await import('react-native-web');
  return {
    ...actual,
    View: 'View',
    Pressable: 'button',
    ScrollView: 'scroll',
    Platform: { OS: 'ios' },
    PermissionsAndroid: {
      PERMISSIONS: {},
      RESULTS: {},
      check: vi.fn(),
      requestMultiple: state.requestPermission,
    },
    Linking: { openSettings: state.settings },
    Keyboard: { dismiss: state.dismissKeyboard },
    AppState: {
      get currentState() {
        return state.foreground;
      },
      addEventListener: (_: unknown, fn: any) => {
        state.appListeners.add(fn);
        return { remove: () => state.appListeners.delete(fn) };
      },
    },
    AccessibilityInfo: {
      setAccessibilityFocus: vi.fn(),
      announceForAccessibility: vi.fn(),
      isReduceMotionEnabled: async () => false,
      addEventListener: () => ({ remove: vi.fn() }),
    },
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
vi.mock('expo', () => ({
  requireOptionalNativeModule: () => ({
    readForegroundAuthorization: state.readPermission,
    readForegroundLocationStatus: state.readSettingsPermission,
  }),
}));
vi.mock('@maplibre/maplibre-react-native', () => ({
  Camera: 'Camera',
  Map: 'Map',
  GeoJSONSource: 'Source',
  Images: 'Images',
  Layer: 'Layer',
  Marker: 'Marker',
  UserLocation: 'UserLocation',
  LocationManager: {
    requestPermissions: state.requestPermission,
    getCurrentPosition: () => new Promise(() => undefined),
    addListener: (fn: any) => state.fixes.add(fn),
    removeListener: (fn: any) => state.fixes.delete(fn),
  },
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 44, bottom: 34, left: 0, right: 0 }),
}));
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
vi.mock('./native-v3-cartography-preview', () => ({ NativeV3CartographyPreview: 'preview' }));
vi.mock('./native-location-rationale', () => ({
  createNativeLocationRationaleStore: () => ({
    read: async () => state.rationaleAcknowledged,
    remember: async () => true,
  }),
}));
vi.mock('./saved-place-map-host', () => ({ NativeSavedPlaceMapHost: 'host' }));
vi.mock('./basemap-bootstrap', () => ({ acquireNativeV3PreviewDefaultStyleRedirect: vi.fn() }));
vi.mock('./basemap-env', async () => {
  const { resolveMapBasemapConfig } = await import('@pinpop/shared');
  return {
    readNativeBasemapConfig: () =>
      resolveMapBasemapConfig({
        rawMode: 'maptiler',
        publicApiKey: 'synthetic-test',
        providerRequestsAllowed: true,
      }),
  };
});
vi.mock('./native-provider-style', async () => {
  const assets = await import('./native-user-approved-theme-assets');
  const activeAssets = assets.NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS.map((id) =>
    assets.NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY.find((asset) => asset.logicalId === id)!,
  );
  const resource = {
    providerRevision: 1,
    style: { version: 8, sources: {}, layers: [] },
    activeAssets,
  };
  return {
    useNativeProviderStyle: () => ({
      resource,
      terminateAttempt: vi.fn(),
      completeAttempt: vi.fn(),
    }),
  };
});
import { NativeLocationEntryNoticeView } from './native-location-entry-notice-view';
import { createNativeLocationNoticeBudget } from './native-location-entry-notice';
import { NativeMapSearchSession, type NativeMapSearchPort } from './map-search-controller';
import { MapSearchView } from './map-search-view';
import { MapHomeScreen } from './map-validation-screen';
import { LocalMapCanvas } from './local-map-canvas';
import { createNativeLocationUsageStore } from '../app-settings/location-usage-store';
import { NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS } from './native-user-approved-theme-assets';
import { getNativeMapEntryLocationFocus } from './native-map-entry-location-focus';
const flush = async () => {
  await vi.dynamicImportSettled();
  for (let i = 0; i < 40; i++) await Promise.resolve();
};
const frames: (typeof hooks)[] = [];
const frame = () => {
  const h = { ...hooks, slots: [], effects: [], cursor: 0, dirty: false };
  frames.push(h);
  return h;
};
beforeEach(() => {
  vi.useFakeTimers();
  vi.stubGlobal('requestAnimationFrame', animationFrames.request.bind(animationFrames));
  vi.stubGlobal('cancelAnimationFrame', animationFrames.cancel.bind(animationFrames));
  animationFrames.pending.clear();
  vi.clearAllMocks();
  state.requestPermission.mockReset();
  state.foreground = 'active';
  state.savedCollection = null;
  state.savedFocus = undefined;
  state.mapCovered = false;
  state.recentInteraction = undefined;
  state.rationaleAcknowledged = true;
  state.readPermission.mockReturnValue('granted');
  state.readSettingsPermission.mockReturnValue('granted');
});
afterEach(() => {
  frames.splice(0).forEach((h) => h.reset());
  state.fixes.clear();
  state.appListeners.clear();
  vi.clearAllTimers();
  animationFrames.pending.clear();
  vi.unstubAllGlobals();
  vi.useRealTimers();
});
async function setup(
  admission: 'pending' | 'enabled' | 'blocked' = 'enabled',
  initialUsage: 'on' | 'off' | 'unknown' | 'loading' = 'on',
) {
  const home = frame(),
    content = frame(),
    canvas = frame();
  let settleInitialUsage!: (value: string | null) => void;
  const initialRead = new Promise<string | null>((yes) => {
    settleInitialUsage = yes;
  });
  const usage = createNativeLocationUsageStore({
    getItem: async () => {
      if (initialUsage === 'loading') return initialRead;
      if (initialUsage === 'unknown') throw Error('synthetic storage failure');
      return initialUsage === 'off' ? 'disabled' : null;
    },
    setItem: async () => undefined,
  });
  const initialization = usage.initialize();
  if (initialUsage !== 'loading') await initialization;
  let props: any = {
    active: true,
    mapEntryEpoch: 1,
    locationUsage: usage,
    locationNoticeBudget: createNativeLocationNoticeBudget(),
    locationEntry: { owner: {}, epoch: 1, admission },
  };
  let host: TestElement,
    contentNode: TestElement,
    tree: unknown,
    notice: TestElement,
    contentTree: unknown;
  const pump = () => {
    state.frame = home;
    const homeTree = home.render(() => MapHomeScreen(props));
    host = elements(homeTree, (n) => n.type === 'host')[0]!;

    contentNode = host.props.children(
      state.savedCollection,
      vi.fn(),
      state.mapCovered,
      undefined,
      vi.fn(),
      undefined,
      { loading: false, failed: false, onRetry: vi.fn() },
      state.savedFocus,
      vi.fn(),
      vi.fn(),
      state.listControl,
      state.recentInteraction,
    );
    notice = contentNode.props.locationEntryNotice;
    state.frame = content;
    const root = content.render(() => (contentNode.type as any)(contentNode.props));
    contentTree = root;
    const node = elements(root, (n) => n.type === LocalMapCanvas)[0]!;
    state.frame = canvas;
    const inner = LocalMapCanvas(node.props as any) as any;
    tree = canvas.render(() => inner.type(inner.props));
    elements(tree, (n) => n.type === 'Camera')[0]!.props.ref.current = {
      easeTo: state.easeTo,
      flyTo: state.flyTo,
    };
    return tree;
  };
  const ready = () => {
    let tree = pump();
    const probe = elements(tree, (n) => n.type === 'Images' && n.props.onImageMissing)[0]!;
    NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS.forEach((image) =>
      probe.props.onImageMissing({ nativeEvent: { image } }),
    );
    tree = pump();
    const batch = elements(
      tree,
      (n) =>
        n.type === 'Images' &&
        Object.keys(n.props.images).some((id) =>
          NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS.includes(id as any),
        ),
    )[0]!;
    const map = elements(tree, (n) => n.type === 'Map')[0]!;
    map.props.onDidFinishLoadingMap();
    map.props.onDidFinishRenderingMapFully();
    expect(state.readPermission).not.toHaveBeenCalled();
    batch.props.onImageRegistration({
      nativeEvent: {
        registrationId: batch.props.registrationId,
        requestedImageCount: Object.keys(batch.props.images).length,
        status: 'ready',
      },
    });
    pump();
    expect(state.readPermission).not.toHaveBeenCalled();
    map.props.onDidFinishRenderingFrameFully();
    pump();
    pump();
  };
  pump();
  await flush();
  pump();
  return {
    pump,
    ready,
    get notice() {
      return notice;
    },
    get host() {
      return host;
    },
    get tree() {
      return tree;
    },
    get contentTree() {
      return contentTree;
    },
    update: (next: any) => {
      props = { ...props, ...next };
      pump();
    },
    usage,
    settleInitialUsage: async (value: string | null) => {
      settleInitialUsage(value);
      await initialization;
    },
    remountHome: () => {
      home.reset();
      content.reset();
      canvas.reset();
      pump();
    },
    remountRenderer: () => {
      canvas.reset();
      pump();
    },
    runtime: getNativeMapEntryLocationFocus(props.locationEntry.owner),
    entry: props.locationEntry,
  };
}
const emit = () =>
  state.fixes.forEach((fn) =>
    fn({ timestamp: Date.now() / 1000, coords: { longitude: 127.1, latitude: 37.6 } }),
  );
it('connects production MapHome/session/canvas: current ACK + subsequent full frame, readonly grant, center-only once', async () => {
  const s = await setup();
  s.ready();
  await flush();
  expect(state.readPermission).toHaveBeenCalledOnce();
  emit();
  await flush();
  expect(state.easeTo).toHaveBeenCalledExactlyOnceWith({ center: [127.1, 37.6], duration: 200 });
  emit();
  await flush();
  s.pump();
  expect(state.easeTo).toHaveBeenCalledOnce();
  expect(state.requestPermission).not.toHaveBeenCalled();
  expect(state.settings).not.toHaveBeenCalled();
});
it('restores the production squirrel after a secondary return without camera movement or a new entry intent', async () => {
  const s = await setup();
  const marker = () => elements(s.contentTree, n => n.type === LocalMapCanvas)[0]!.props;
  s.ready(); await flush(); emit(); await flush(); s.pump();
  expect(marker().userLocationMounted).toBe(true);
  state.easeTo.mockClear(); state.flyTo.mockClear();
  const entry = s.entry;
  s.update({ active: false, secondaryPageCovered: true });
  await flush(); s.pump();
  expect(marker().userLocationMounted).toBe(false);
  // Notifications can change the product activity epoch, but not this logical entry.
  s.update({ active: true, secondaryPageCovered: false, mapEntryEpoch: 2 });
  await flush(); s.pump(); emit(); await flush(); s.pump();
  expect(s.entry).toBe(entry);
  expect(marker().userLocationMounted).toBe(true);
  expect(state.easeTo).not.toHaveBeenCalled();
  expect(state.flyTo).not.toHaveBeenCalled();
  expect(state.requestPermission).not.toHaveBeenCalled();
  expect(state.settings).not.toHaveBeenCalled();
});
it('restores the default zoom on an explicit GPS action after entry focus preserved the current zoom', async () => {
  state.requestPermission.mockResolvedValue(true);
  const s = await setup();
  s.ready();
  await flush();
  emit();
  await flush();
  expect(state.easeTo).toHaveBeenCalledExactlyOnceWith({ center: [127.1, 37.6], duration: 200 });
  state.easeTo.mockClear();
  elements(s.tree, (n) => n.type === 'Map')[0]!.props.onRegionWillChange({
    nativeEvent: { userInteraction: true },
  });
  s.host.props
    .children(
      undefined,
      vi.fn(),
      false,
      undefined,
      vi.fn(),
      undefined,
      { loading: false },
      undefined,
    )
    .props.onUserLocationControl();
  await flush();
  s.pump();
  emit();
  await flush();
  s.pump();
  emit();
  await flush();
  expect(state.easeTo).toHaveBeenCalledExactlyOnceWith({
    center: [127.1, 37.6],
    zoom: 16,
    duration: 200,
  });
});
it.each(['gesture', 'location', 'pin', 'route', 'background', 'covered', 'off', 'renderer'])(
  'keeps a late fix from overwriting %s and never replays on same-entry recovery',
  async (reason) => {
    const s = await setup();
    s.ready();
    await flush();
    expect(state.readPermission).toHaveBeenCalledOnce();
    if (reason === 'gesture')
      elements(s.tree, (n) => n.type === 'Map')[0]!.props.onRegionWillChange({
        nativeEvent: { userInteraction: true },
      });
    if (reason === 'location')
      s.host.props
        .children(
          undefined,
          vi.fn(),
          false,
          undefined,
          vi.fn(),
          undefined,
          { loading: false },
          undefined,
        )
        .props.onUserLocationControl();
    if (reason === 'pin')
      s.host.props
        .children(
          undefined,
          vi.fn(),
          false,
          undefined,
          vi.fn(),
          undefined,
          { loading: false },
          undefined,
        )
        .props.onSavedPlaceSelect('synthetic-card');
    if (reason === 'route') s.host.props.onWalkingRouteRequest('synthetic-card');
    if (reason === 'background') {
      state.foreground = 'background';
      state.appListeners.forEach((fn) => fn('background'));
      state.foreground = 'active';
      state.savedCollection = null;
      state.savedFocus = undefined;
      state.mapCovered = false;
      state.recentInteraction = undefined;
      state.appListeners.forEach((fn) => fn('active'));
    }
    if (reason === 'covered') {
      s.host.props.onLocationCoveredChange(true);
      s.host.props.onLocationCoveredChange(false);
    }
    if (reason === 'off') {
      await s.usage.setEnabled(false);
      await s.usage.setEnabled(true);
      s.update({ locationEntry: { ...s.entry, admission: 'blocked' } });
      s.update({ locationEntry: s.entry });
    }
    if (reason === 'renderer') {
      s.remountRenderer();
    }
    emit();
    await flush();
    s.pump();
    emit();
    await flush();
    // Explicit GPS owns its own request; deny its OS request so it cannot masquerade as entry focus.
    expect(state.easeTo).not.toHaveBeenCalled();
  },
);
it('waits for successful initial preference', async () => {
  const s = await setup('pending');
  s.ready();
  await flush();
  expect(state.readPermission).not.toHaveBeenCalled();
  s.update({ locationEntry: { ...s.entry, admission: 'enabled' } });
  await flush();
  emit();
  await flush();
  expect(state.easeTo).toHaveBeenCalledOnce();
});
it('bounds permission plus fix to eight seconds without automatic failure UI or another attempt', async () => {
  state.readPermission.mockReturnValue(new Promise(() => undefined) as any);
  const s = await setup();
  s.ready();
  await flush();
  vi.advanceTimersByTime(8_000);
  state.readPermission.mockReturnValue('granted');
  emit();
  await flush();
  s.pump();
  expect(state.easeTo).not.toHaveBeenCalled();
  expect(state.requestPermission).not.toHaveBeenCalled();
});

it('does not treat programmatic camera callbacks as gestures', async () => {
  const s = await setup();
  s.ready();
  await flush();
  elements(s.tree, (n) => n.type === 'Map')[0]!.props.onRegionIsChanging({
    nativeEvent: { userInteraction: false },
  });
  emit();
  await flush();
  expect(state.easeTo).toHaveBeenCalledOnce();
});
it('does not revive OFF admission in the same entry', async () => {
  const s = await setup('blocked');
  s.ready();
  await flush();
  s.update({ locationEntry: { ...s.entry, admission: 'enabled' } });
  await flush();
  expect(state.readPermission).not.toHaveBeenCalled();
});
it.each(['not-determined', 'denied', 'restricted', 'unavailable'])(
  'fails closed on %s with no OS request, fix listener or camera',
  async (status) => {
    state.readPermission.mockReturnValue(status);
    const s = await setup();
    s.ready();
    await flush();
    emit();
    await flush();
    expect(state.readPermission).toHaveBeenCalledOnce();
    expect(state.easeTo).not.toHaveBeenCalled();
    expect(state.requestPermission).not.toHaveBeenCalled();
    expect(state.fixes.size).toBe(0);
  },
);
it('waits for a replacement current renderer before issuing the first intent', async () => {
  const s = await setup();
  s.remountRenderer();
  s.ready();
  await flush();
  emit();
  await flush();
  expect(state.easeTo).toHaveBeenCalledOnce();
  expect(state.readPermission).toHaveBeenCalledTimes(2);
});
it('removes the pending adapter listener at the fix deadline and disposes the session in background', async () => {
  const s = await setup();
  s.ready();
  await flush();
  expect(state.fixes.size).toBe(2); // shared SDK session + bounded one-shot
  vi.advanceTimersByTime(8_000);
  expect(state.fixes.size).toBe(1);
  state.foreground = 'background';
  state.appListeners.forEach((fn) => fn('background'));
  expect(state.fixes.size).toBe(0);
  emit();
  await flush();
  expect(state.easeTo).not.toHaveBeenCalled();
});

it.each(['denied', 'restricted', 'services-disabled'])(
  'production host guides confirmed OS %s once per logical entry without acquisition',
  async (status) => {
    state.readSettingsPermission.mockReturnValue(status);
    const s = await setup();
    await flush();
    s.pump();
    expect(s.notice.props.snapshot.kind).toBe(status === 'services-disabled' ? status : status);
    s.notice.props.onDismiss();
    s.pump();
    s.ready();
    await flush();
    emit();
    await flush();
    s.pump();
    expect(state.requestPermission).not.toHaveBeenCalled();
    expect(state.easeTo).not.toHaveBeenCalled();
    expect(state.fixes.size).toBe(0);
    state.foreground = 'background';
    state.appListeners.forEach((fn) => fn('background'));
    state.foreground = 'active';
    state.savedCollection = null;
    state.savedFocus = undefined;
    state.mapCovered = false;
    state.recentInteraction = undefined;
    state.appListeners.forEach((fn) => fn('active'));
    s.pump();
    await flush();
    s.pump();
    expect(s.notice.props.snapshot.kind).toBeNull();
    s.remountHome();
    await flush();
    s.pump();
    expect(s.notice.props.snapshot.kind).toBeNull();
    s.update({ locationEntry: { ...s.entry, epoch: 2 }, mapEntryEpoch: 2 });
    await flush();
    s.pump();
    expect(s.notice.props.snapshot.kind).toBe(status);
  },
);
it('production host distinguishes failed preference read from a confirmed OFF and prioritizes app settings', async () => {
  const unknown = await setup('blocked', 'unknown');
  await flush();
  unknown.pump();
  expect(unknown.notice.props.active).toBe(false);
  expect(unknown.notice.props.snapshot.kind).toBeNull();
  expect(state.readSettingsPermission).not.toHaveBeenCalled();
  state.readSettingsPermission.mockReturnValue('denied');
  const off = await setup('blocked', 'off');
  await flush();
  off.pump();
  expect(off.notice.props.snapshot.kind).toBe('app-off');
  const openApp = vi.fn();
  off.update({ onOpenLocationSettings: openApp });
  off.notice.props.onPrimaryAction();
  off.pump();
  expect(openApp).toHaveBeenCalledOnce();
  expect(state.settings).not.toHaveBeenCalled();
  expect(state.requestPermission).not.toHaveBeenCalled();
  await off.usage.setEnabled(true);
  off.pump();
  await flush();
  emit();
  await flush();
  expect(state.easeTo).not.toHaveBeenCalled();
});
it('production host defers covered guidance and rejects late OS results from a background entry', async () => {
  let resolve!: (v: string) => void;
  state.readSettingsPermission.mockReturnValue(
    new Promise((done) => {
      resolve = done;
    }) as any,
  );
  const s = await setup();
  state.foreground = 'background';
  state.appListeners.forEach((fn) => fn('background'));
  resolve('denied');
  await flush();
  s.pump();
  expect(s.notice.props.snapshot.kind).toBeNull();
  state.readSettingsPermission.mockReturnValue('denied');
  state.foreground = 'active';
  state.savedCollection = null;
  state.savedFocus = undefined;
  state.mapCovered = false;
  state.recentInteraction = undefined;
  state.appListeners.forEach((fn) => fn('active'));
  s.pump();
  await flush();
  s.pump();
  expect(s.notice.props.snapshot.kind).toBe('denied');
  s.notice.props.onDismiss();
  s.host.props.onLocationCoveredChange(true);
  s.pump();
  s.update({ locationEntry: { ...s.entry, epoch: 2 }, mapEntryEpoch: 2 });
  await flush();
  s.pump();
  expect(s.notice.props.snapshot.kind).toBeNull();
  s.host.props.onLocationCoveredChange(false);
  s.pump();
  await flush();
  s.pump();
  expect(s.notice.props.snapshot.kind).toBe('denied');
  expect(state.requestPermission).not.toHaveBeenCalled();
  expect(state.easeTo).not.toHaveBeenCalled();
});
it('production host Settings return and read retry cannot create an entry-focus intent', async () => {
  state.readSettingsPermission.mockReturnValue('denied');
  const s = await setup();
  await flush();
  s.pump();
  s.notice.props.onPrimaryAction();
  await flush();
  s.pump();
  expect(state.settings).toHaveBeenCalledOnce();
  state.readSettingsPermission.mockReturnValue('granted');
  s.notice.props.onReadRetry();
  await flush();
  s.pump();
  s.ready();
  await flush();
  emit();
  await flush();
  s.pump();
  expect(state.easeTo).not.toHaveBeenCalled();
  expect(state.requestPermission).not.toHaveBeenCalled();
  s.update({ locationEntry: { ...s.entry, epoch: 2 }, mapEntryEpoch: 2 });
  await flush();
  emit();
  await flush();
  expect(state.easeTo).toHaveBeenCalledOnce();
});

it.each(['denied', 'restricted', 'services-disabled', 'unavailable', 'unknown', 'requestable'])(
  'clears accepted entry location authority after a delayed %s observation',
  async (status) => {
    let resolve!: (value: string) => void;
    state.readSettingsPermission.mockReturnValueOnce('granted').mockReturnValueOnce(
      new Promise((done) => {
        resolve = done;
      }) as any,
    );
    const s = await setup();
    expect(s.notice.props.snapshot.permission).toBe('checking');
    s.ready();
    await flush();
    expect(state.fixes.size).toBe(2);
    const lateListeners = [...state.fixes];
    resolve(status);
    await flush();
    s.pump();
    expect(state.fixes.size).toBe(0);
    expect(elements(s.tree, (n) => n.type === 'UserLocation')).toHaveLength(0);
    lateListeners.forEach((fn) =>
      fn({ timestamp: Date.now() / 1000, coords: { longitude: 127.1, latitude: 37.6 } }),
    );
    await flush();
    s.pump();
    expect(state.easeTo).not.toHaveBeenCalled();
    state.readSettingsPermission.mockReturnValue('granted');
    s.notice.props.onReadRetry();
    await flush();
    s.pump();
    expect(state.fixes.size).toBe(0);
    expect(state.easeTo).not.toHaveBeenCalled();
    expect(state.requestPermission).not.toHaveBeenCalled();
  },
);

it.each([null, 'enabled', 'disabled'])(
  'waits for real initial preference settlement %s without cancelling an eligible first entry',
  async (value) => {
    const s = await setup('pending', 'loading');
    s.ready();
    await flush();
    expect(state.readPermission).not.toHaveBeenCalled();
    expect(state.fixes.size).toBe(0);
    await s.settleInitialUsage(value);
    s.update({
      locationEntry: { ...s.entry, admission: value === 'disabled' ? 'blocked' : 'enabled' },
    });
    await flush();
    emit();
    await flush();
    expect(state.easeTo).toHaveBeenCalledTimes(value === 'disabled' ? 0 : 1);
    emit();
    await flush();
    expect(state.easeTo).toHaveBeenCalledTimes(value === 'disabled' ? 0 : 1);
    expect(state.requestPermission).not.toHaveBeenCalled();
  },
);

it.each(['not-determined', 'denied', 'unavailable'])(
  'ignores an older entry observation %s after a newer explicit permission action',
  async (status) => {
    state.requestPermission.mockResolvedValue(true);
    let observed!: (value: string) => void;
    state.readSettingsPermission.mockReturnValueOnce('not-determined').mockReturnValueOnce(
      new Promise((done) => {
        observed = done;
      }) as any,
    );
    state.readPermission.mockReturnValue('not-determined');
    const s = await setup();
    s.ready();
    await flush();
    s.pump();
    expect(s.notice.props.snapshot.permission).toBe('checking');
    let granted!: (value: boolean) => void;
    state.requestPermission.mockReturnValueOnce(
      new Promise((done) => {
        granted = done;
      }),
    );
    s.host.props
      .children(
        undefined,
        vi.fn(),
        false,
        undefined,
        vi.fn(),
        undefined,
        { loading: false },
        undefined,
      )
      .props.onUserLocationControl();
    await flush();
    s.pump();
    expect(state.requestPermission).toHaveBeenCalledOnce();
    observed(status);
    await flush();
    s.pump();
    state.readSettingsPermission.mockReturnValue('granted');
    state.readPermission.mockReturnValue('granted');
    granted(true);
    await flush();
    s.pump();
    emit();
    await flush();
    s.pump();
    expect(state.easeTo).toHaveBeenCalledOnce();
  },
);

it('dismisses keyboard from the actual map touch surface while leaving native map gestures and camera handlers intact', async () => {
  const s = await setup();
  s.ready();
  await flush();
  const surface = elements(s.tree, (n) => typeof n.props.onTouchStart === 'function')[0]!;
  expect(surface).toBeDefined();
  surface.props.onTouchStart();
  expect(state.dismissKeyboard).toHaveBeenCalledOnce();
  expect(surface.props.onStartShouldSetResponder).toBeUndefined();
  elements(s.tree, (n) => n.type === 'Map')[0]!.props.onRegionWillChange({
    nativeEvent: { userInteraction: true },
  });
  emit();
  await flush();
  expect(state.easeTo).not.toHaveBeenCalled();
});
it('places search in the same map frame after GPS and list controls, and drops stale selection before a new entry can acquire location', async () => {
  const port: NativeMapSearchPort = {
    epoch: () => 1,
    now: () => Date.now(),
    key: vi.fn(),
    changed: vi.fn(),
    save: vi.fn(),
    search: vi.fn(async () => ({
      kind: 'success' as const,
      value: {
        schemaVersion: 'pinpop-map-place-search.v1' as const,
        searchId: '00000000-0000-4000-8000-000000000001',
        status: 'FOUND' as const,
        selectionProof: null,
        expiresAt: null,
        results: [
          {
            kind: 'ADDRESS' as const,
            resultId: 'map:00000000-0000-4000-8000-000000000001:address:0',
            displayName: '가상 주소',
            addressName: '가상 주소',
            longitude: 127,
            latitude: 37,
          },
        ],
      },
    })),
  };
  const search = new NativeMapSearchSession(1, port);
  search.activate(true);
  const s = await setup();
  state.listControl = createElement('button', { testID: 'map-home-list-control' });
  s.update({
    searchSession: search,
    savedPlacePort: {
      settled: true,
      authenticated: true,
      active: true,
      principalEpoch: 1,
      currentPrincipalEpoch: () => 1,
      foreground: null,
      request: vi.fn(),
    },
  });
  search.input('가상 주소');
  await search.search();
  search.select(search.results()[0]!.resultId);
  s.pump();
  const frame = elements(
    s.contentTree,
    (n) => n.props.accessibilityLabel === '저장한 장소 지도',
  )[0]!;
  const searchNode = elements(frame, (n) => n.type === MapSearchView)[0]!;
  const children = frame.props.children.flat(Infinity).filter(Boolean);
  expect(children.indexOf(searchNode)).toBeGreaterThan(
    children.findIndex((n: any) => n.props?.onLocationControl),
  );
  expect(children.indexOf(searchNode)).toBeGreaterThan(
    children.findIndex((n: any) => n.props?.testID === 'map-home-list-control'),
  );
  expect(s.host.props.renderListControlInMap).toBe(true);
  s.update({ active: false });
  expect(search.snapshot().selected).toBeNull();
  s.remountRenderer();
  s.update({ active: true, locationEntry: { ...s.entry, epoch: 2 }, mapEntryEpoch: 2 });
  s.ready();
  await flush();
  emit();
  await flush();
  s.pump();
  expect(state.readPermission).toHaveBeenCalled();
  expect(state.requestPermission).not.toHaveBeenCalled();
  expect(state.easeTo).toHaveBeenCalledOnce();
  expect(state.easeTo.mock.calls[0]![0].center).toEqual([127.1, 37.6]);
  expect(
    elements(s.contentTree, (n) => n.type === LocalMapCanvas)[0]!.props.userLocationMounted,
  ).toBe(true);
  search.dispose();
  state.listControl = null;
});

it('focuses a current saved pin after final native layout and cancels pending focus on deactivation', async () => {
  const { buildSavedPlaceMapPreviewV2Collection } =
    await import('@pinpop/shared/saved-place-map-preview');
  const id = '10000000-0000-4000-8000-000000000001';
  const s = await setup();
  s.ready();
  await flush();
  const surface = elements(s.tree, (n) => typeof n.props.onLayout === 'function')[0]!;
  surface.props.onLayout({ nativeEvent: { layout: { width: 390, height: 700 } } });
  state.savedCollection = buildSavedPlaceMapPreviewV2Collection([
    {
      cardId: id,
      displayName: '가상 장소',
      displayAddress: '서울',
      longitude: '126.978000000000000',
      latitude: '37.566500000000000',
      libraryCategory: 'CAFE',
      displayCategoryLabel: '카페',
      displayKeywords: [],
    },
  ]);
  state.mapCovered = true;
  state.savedFocus = {
    intent: { id: 1, cardId: id, principalEpoch: 7, traversalGeneration: 1 },
    summaryHeight: 280,
    isCurrent: () => true,
  };
  s.pump();
  s.pump();
  expect(state.flyTo).not.toHaveBeenCalled();
  // Footer removal changes the native map's size after the summary measurement.
  // That next layout must cancel the old scheduled stop and use the final frame.
  animationFrames.tick();
  surface.props.onLayout({ nativeEvent: { layout: { width: 390, height: 807 } } });
  s.pump();
  animationFrames.tick();
  expect(state.flyTo).not.toHaveBeenCalled();
  animationFrames.tick();
  expect(state.flyTo).toHaveBeenCalledOnce();
  expect(state.flyTo.mock.calls[0]![0]).toMatchObject({
    center: [126.978, 37.5665],
    zoom: 17,
    duration: 850,
  });
  const map = elements(s.tree, (n) => n.type === 'Map')[0]!;
  expect(map.props.contentInset).toMatchObject({ bottom: 296 });
  emit();
  await flush();
  s.pump();
  expect(state.flyTo).toHaveBeenCalledOnce();
  state.savedFocus = {
    ...state.savedFocus,
    intent: { ...state.savedFocus.intent, id: 2 },
  };
  s.pump();
  animationFrames.tick();
  s.update({ active: false });
  animationFrames.flush();
  s.update({ active: true });
  animationFrames.flush();
  expect(state.flyTo).toHaveBeenCalledOnce();
  state.savedFocus = {
    ...state.savedFocus,
    intent: { ...state.savedFocus.intent, id: 3 },
    isCurrent: () => false,
  };
  s.pump();
  animationFrames.flush();
  expect(state.flyTo).toHaveBeenCalledOnce();
});
it('forwards map touch/release/cancel without acquiring its native pan responder', async () => {
  const changed = vi.fn();
  state.recentInteraction = { height: 182, onMapTouchChange: changed };
  const s = await setup();
  s.ready();
  await flush();
  const surface = elements(s.tree, (n) => typeof n.props.onTouchStart === 'function')[0]!;
  surface.props.onTouchStart();
  surface.props.onTouchEnd({ nativeEvent: { touches: [{}] } });
  expect(changed.mock.calls).toEqual([[true]]);
  surface.props.onTouchEnd({ nativeEvent: { touches: [] } });
  surface.props.onTouchStart();
  surface.props.onTouchCancel();
  expect(changed.mock.calls).toEqual([[true], [false], [true], [false]]);
  expect(surface.props.onMoveShouldSetResponder).toBeUndefined();
});

it('keeps the expanded recent drawer interactive through its actual map frame ancestor', async () => {
  state.mapCovered = true;
  state.listControl = createElement('button', { testID: 'recent-list-child' } as any);
  const s = await setup();
  s.ready();
  await flush();
  const root = elements(s.contentTree, (n) => n.props.testID === 'map-home-screen')[0]!;
  expect(root.props.pointerEvents).toBe('box-none');
  expect(root.props.accessibilityElementsHidden).not.toBe(true);
  expect(elements(root, (n) => n.props.testID === 'recent-list-child')).toHaveLength(1);
  state.listControl = null;
});
it('keeps explicit GPS above a nonmodal native sheet while covered guidance and entry focus stay cancelled', async () => {
  const s = await setup();
  s.ready(); await flush(); s.pump();
  state.easeTo.mockClear(); state.flyTo.mockClear(); state.requestPermission.mockClear();
  state.mapCovered = true;
  state.recentInteraction = { height: 330, allowsMapControls: true, onMapTouchChange: vi.fn() };
  s.host.props.onLocationCoveredChange(true, true);
  s.pump();
  const control = () => elements(s.contentTree, n => typeof n.props.controlBottomOffset === 'number')[0]!;
  expect(control().props.active).toBe(true);
  expect(control().props.controlBottomOffset).toBe(330);
  expect(s.notice.props.active).toBe(false);
  state.recentInteraction.height = 150; s.pump();
  expect(control().props.controlBottomOffset).toBe(150);
  expect(state.requestPermission).not.toHaveBeenCalled();
  expect(state.easeTo).not.toHaveBeenCalled(); expect(state.flyTo).not.toHaveBeenCalled();
  state.requestPermission.mockResolvedValue(true);
  control().props.onLocationControl(); await flush(); s.pump(); emit(); await flush(); s.pump(); emit(); await flush();
  expect(state.easeTo).toHaveBeenCalledOnce();
  state.recentInteraction.allowsMapControls = false;
  s.host.props.onLocationCoveredChange(true, false); s.pump();
  expect(control().props.active).toBe(false);
});
