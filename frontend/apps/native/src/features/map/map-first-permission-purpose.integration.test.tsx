import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { hooks, elements, type TestElement } from './native-sheet-test-support';
const state = vi.hoisted(() => ({
  frame: null as any,
  foreground: 'active',
  rationaleAcknowledged: true,
  appListeners: new Set<(value: string) => void>(),
  fixes: new Set<(value: unknown) => void>(),
  readPermission: vi.fn(() => 'granted'),
  readSettingsPermission: vi.fn<() => unknown>(() => 'granted'),
  getPosition: vi.fn(() => new Promise(() => undefined)),
  requestPermission: vi.fn(),
  settings: vi.fn(),
  easeTo: vi.fn(),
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
    getCurrentPosition: state.getPosition,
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
  vi.clearAllMocks();
  state.settings.mockReset().mockResolvedValue(undefined);
  state.readSettingsPermission.mockReset();
  state.foreground = 'active';
  state.rationaleAcknowledged = true;
  state.readPermission.mockReturnValue('granted');
  state.readSettingsPermission.mockReturnValue('granted');
});
afterEach(() => {
  frames.splice(0).forEach((h) => h.reset());
  state.fixes.clear();
  state.appListeners.clear();
  vi.clearAllTimers();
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
  const presentationBusy = vi.fn();
  let props: any = {
    onPresentationBusyChange: presentationBusy,
    active: true,
    mapEntryEpoch: 1,
    locationUsage: usage,
    locationNoticeBudget: createNativeLocationNoticeBudget(),
    locationEntry: { owner: {}, epoch: 1, admission },
  };
  let host: TestElement, contentNode: TestElement, tree: unknown, notice: TestElement;
  const pump = () => {
    state.frame = home;
    const homeTree = home.render(() => MapHomeScreen(props));
    host = elements(homeTree, (n) => n.type === 'host')[0]!;

    contentNode = host.props.children(
      undefined,
      vi.fn(),
      false,
      undefined,
      vi.fn(),
      undefined,
      { loading: false, failed: false, onRetry: vi.fn() },
      undefined,
      vi.fn(),
      vi.fn(),
    );
    notice = contentNode.props.locationEntryNotice;
    state.frame = content;
    const root = content.render(() => (contentNode.type as any)(contentNode.props));
    const node = elements(root, (n) => n.type === LocalMapCanvas)[0]!;
    state.frame = canvas;
    const inner = LocalMapCanvas(node.props as any) as any;
    tree = canvas.render(() => inner.type(inner.props));
    elements(tree, (n) => n.type === 'Camera')[0]!.props.ref.current = { easeTo: state.easeTo };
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
    presentationBusy,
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
it('preserves first-use purpose acknowledgment when the guidance read precedes OS inactive', async () => {
  const inactive = true;
  state.rationaleAcknowledged = false;
  state.readPermission.mockReturnValue('not-determined');
  state.readSettingsPermission.mockReturnValue('not-determined');
  state.requestPermission.mockResolvedValue(true);
  const s = await setup();
  const controls = () =>
    s.host.props.children(
      undefined,
      vi.fn(),
      false,
      undefined,
      vi.fn(),
      undefined,
      { loading: false },
      undefined,
    ).props;
  s.ready();
  await flush();
  s.pump();
  controls().onUserLocationControl();
  await flush();
  s.pump();
  expect(controls().userLocationSnapshot.phase).toBe('entry-solicitation-visible');
  let granted!: (value: boolean) => void;
  state.requestPermission.mockReturnValueOnce(
    new Promise((done) => {
      granted = done;
    }),
  );
  controls().onUserLocationPrimaryAction();
  await flush();
  s.pump();
  await flush();
  s.pump();
  expect(state.requestPermission).toHaveBeenCalledOnce();
  if (inactive) {
    state.foreground = 'inactive';
    state.appListeners.forEach((listener) => listener('inactive'));
    s.pump();
  }
  state.readPermission.mockReturnValue('granted');
  state.readSettingsPermission.mockReturnValue('granted');
  granted(true);
  if (inactive) {
    state.foreground = 'active';
    state.appListeners.forEach((listener) => listener('active'));
  }
  await flush();
  s.pump();
  emit();
  await flush();
  s.pump();
  expect(state.easeTo).toHaveBeenCalledOnce();
});

const setForeground = (subject: Awaited<ReturnType<typeof setup>>, value: string) => {
  state.foreground = value;
  state.appListeners.forEach((listener) => listener(value));
  subject.pump();
};
const expectNoSettingsAcquisition = () => {
  expect(state.requestPermission).not.toHaveBeenCalled();
  expect(state.getPosition).not.toHaveBeenCalled();
  expect(state.easeTo).not.toHaveBeenCalled();
};

it.each([
  ['on', 'granted', null, 'granted'],
  ['off', 'granted', 'app-off', 'granted'],
  ['off', 'denied', 'app-off', 'denied-settings-required'],
  ['on', 'denied', 'denied', 'denied-settings-required'],
  ['on', 'restricted', 'restricted', 'restricted-settings-required'],
  ['on', 'services-disabled', 'services-disabled', 'services-disabled'],
  ['on', 'not-determined', null, 'requestable'],
  ['on', 'unavailable', null, 'indeterminate'],
  ['on', 'malformed', null, 'indeterminate'],
  ['loading', 'granted', null, 'indeterminate'],
  ['unknown', 'denied', null, 'indeterminate'],
] as const)(
  'production map preserves usage=%s / OS=%s without false denial',
  async (usage, permission, kind, observation) => {
    state.readSettingsPermission.mockReturnValue(permission);
    const s = await setup('blocked', usage);
    expect(s.notice.type).toBe(NativeLocationEntryNoticeView);
    expect(s.notice.props.snapshot).toMatchObject({ kind, permission: observation });
    expect(state.settings).not.toHaveBeenCalled();
    if (usage === 'loading' || usage === 'unknown') {
      expect(state.readSettingsPermission).not.toHaveBeenCalled();
    }
    expectNoSettingsAcquisition();
  },
);

it.each(['throw', 'reject', 'timeout'] as const)(
  'production observer %s stays unknown rather than denied',
  async (failure) => {
    state.readSettingsPermission.mockImplementation(() => {
      if (failure === 'throw') throw Error('synthetic observer');
      if (failure === 'reject') return Promise.reject(Error('synthetic observer'));
      return new Promise(() => undefined);
    });
    const s = await setup('blocked');
    if (failure === 'timeout') await vi.advanceTimersByTimeAsync(5_000);
    await flush();
    s.pump();
    expect(s.notice.props.snapshot).toMatchObject({ kind: null, permission: 'indeterminate' });
    expectNoSettingsAcquisition();
  },
);

it.each(['throw', 'reject'] as const)(
  'actual map Settings opener handles %s and explicit retry without preference writes',
  async (failure) => {
    state.readSettingsPermission.mockReturnValue('denied');
    state.settings.mockImplementationOnce(() => {
      if (failure === 'throw') throw Error('synthetic Settings');
      return Promise.reject(Error('synthetic Settings'));
    });
    const s = await setup('blocked');
    const preference = s.usage.getSnapshot();
    const primary = s.notice.props.onPrimaryAction;
    primary();
    primary();
    await flush();
    s.pump();
    expect(state.settings).toHaveBeenCalledOnce();
    expect(s.notice.props.snapshot).toMatchObject({
      kind: 'denied',
      settingsError: true,
      settingsBusy: false,
    });
    expect(s.usage.getSnapshot()).toBe(preference);
    s.notice.props.onPrimaryAction();
    await flush();
    s.pump();
    expect(state.settings).toHaveBeenCalledTimes(2);
    expect(s.notice.props.snapshot).toMatchObject({ kind: null, settingsError: false });
    expect(s.usage.getSnapshot()).toBe(preference);
    expectNoSettingsAcquisition();
  },
);

it.each([
  ['denied', 'denied', 'denied-settings-required'],
  ['denied', 'granted', 'granted'],
  ['granted', 'denied', 'denied-settings-required'],
  ['granted', 'granted', 'granted'],
] as const)(
  'actual Settings round trip %s -> %s reads again without a new entry or acquisition',
  async (before, after, expected) => {
    state.readSettingsPermission.mockReturnValue(before);
    const s = await setup('blocked');
    const epoch = s.entry.epoch;
    const preference = s.usage.getSnapshot();
    s.notice.props.onManualSettings();
    s.notice.props.onManualSettings();
    await flush();
    expect(state.settings).toHaveBeenCalledOnce();
    const previousReads = state.readSettingsPermission.mock.calls.length;
    setForeground(s, 'background');
    state.readSettingsPermission.mockReturnValue(after);
    setForeground(s, 'active');
    await flush();
    s.pump();
    expect(state.readSettingsPermission.mock.calls.length).toBeGreaterThan(previousReads);
    expect(s.notice.props.snapshot).toMatchObject({ kind: null, permission: expected });
    expect(s.entry.epoch).toBe(epoch);
    expect(s.usage.getSnapshot()).toBe(preference);
    expectNoSettingsAcquisition();
  },
);

it('discards an old Settings rejection after foreground return and keeps the new grant', async () => {
  let reject!: (error: Error) => void;
  state.settings.mockReturnValueOnce(
    new Promise<void>((_yes, no) => {
      reject = no;
    }),
  );
  state.readSettingsPermission.mockReturnValue('denied');
  const s = await setup('blocked');
  s.notice.props.onPrimaryAction();
  await flush();
  setForeground(s, 'background');
  state.readSettingsPermission.mockReturnValue('granted');
  setForeground(s, 'active');
  await flush();
  reject(Error('old Settings attempt'));
  await flush();
  s.pump();
  expect(s.notice.props.snapshot).toMatchObject({
    kind: null,
    permission: 'granted',
    settingsError: false,
  });
  expect(state.settings).toHaveBeenCalledOnce();
  expectNoSettingsAcquisition();
});

it.each(['background', 'dispose', 'principal', 'entry'] as const)(
  'does not dispatch a queued production Settings action after %s',
  async (boundary) => {
    state.readSettingsPermission.mockReturnValue('denied');
    const s = await setup('blocked');
    s.notice.props.onPrimaryAction();
    if (boundary === 'background') setForeground(s, 'background');
    else if (boundary === 'principal')
      s.update({ savedPlacePort: { principalEpoch: 2, settled: true, authenticated: false } });
    else if (boundary === 'entry')
      s.update({ locationEntry: { ...s.entry, epoch: 2 }, mapEntryEpoch: 2 });
    else frames.forEach((frame) => frame.reset());
    await flush();
    expect(state.settings).not.toHaveBeenCalled();
    expectNoSettingsAcquisition();
  },
);

it.each(['principal', 'entry', 'background'] as const)(
  'discards a pending Settings failure after the production %s boundary',
  async (boundary) => {
    let reject!: (error: Error) => void;
    state.settings.mockReturnValueOnce(
      new Promise<void>((_resolve, no) => {
        reject = no;
      }),
    );
    state.readSettingsPermission.mockReturnValue('denied');
    const s = await setup('blocked');
    s.notice.props.onPrimaryAction();
    await flush();
    expect(state.settings).toHaveBeenCalledOnce();
    state.readSettingsPermission.mockReturnValue('granted');
    if (boundary === 'principal')
      s.update({ savedPlacePort: { principalEpoch: 2, settled: true, authenticated: false } });
    if (boundary === 'entry')
      s.update({ locationEntry: { ...s.entry, epoch: 2 }, mapEntryEpoch: 2 });
    if (boundary === 'background') setForeground(s, 'background');
    await flush();
    reject(Error('obsolete Settings failure'));
    await flush();
    s.pump();
    expect(s.notice.props.snapshot).toMatchObject({
      kind: null,
      settingsBusy: false,
      settingsError: false,
    });
    expect(state.settings).toHaveBeenCalledOnce();
    expectNoSettingsAcquisition();
  },
);

it.each([
  ['granted', 'denied', 'denied-settings-required'],
  ['denied', 'granted', 'granted'],
] as const)(
  'discards stale %s after current %s observation in the production map',
  async (stale, current, expected) => {
    const s = await setup('blocked');
    let resolve!: (value: string) => void;
    state.readSettingsPermission.mockReturnValueOnce(
      new Promise<string>((yes) => {
        resolve = yes;
      }),
    );
    s.notice.props.onReadRetry();
    await flush();
    expect(resolve).toBeTypeOf('function');
    setForeground(s, 'background');
    state.readSettingsPermission.mockReturnValue(current);
    setForeground(s, 'active');
    await flush();
    s.pump();
    const currentSnapshot = s.notice.props.snapshot;
    expect(currentSnapshot.permission).toBe(expected);
    resolve(stale);
    await flush();
    s.pump();
    expect(s.notice.props.snapshot).toBe(currentSnapshot);
    expectNoSettingsAcquisition();
  },
);

it.each(['resolve', 'reject'] as const)(
  'does not revive an unmounted map when pending Settings %s completes',
  async (completion) => {
    let resolve!: () => void;
    let reject!: (error: Error) => void;
    state.settings.mockReturnValueOnce(
      new Promise<void>((yes, no) => {
        resolve = yes;
        reject = no;
      }),
    );
    state.readSettingsPermission.mockReturnValue('denied');
    const s = await setup('blocked');
    const preference = s.usage.getSnapshot();
    const oldManualSettings = s.notice.props.onManualSettings;
    s.notice.props.onPrimaryAction();
    await flush();
    expect(state.settings).toHaveBeenCalledOnce();
    frames.forEach((frame) => frame.reset());
    if (completion === 'resolve') resolve();
    else reject(Error('disposed Settings failure'));
    await flush();
    expect(frames.every((frame) => !frame.dirty && frame.slots.length === 0)).toBe(true);
    expect(state.appListeners.size).toBe(0);
    expect(state.fixes.size).toBe(0);
    oldManualSettings();
    await flush();
    expect(state.settings).toHaveBeenCalledOnce();
    expect(s.usage.getSnapshot()).toBe(preference);
    s.remountHome();
    await flush();
    s.pump();
    expect(s.notice.props.snapshot).toMatchObject({
      kind: null,
      permission: 'denied-settings-required',
      settingsBusy: false,
      settingsError: false,
    });
    expectNoSettingsAcquisition();
  },
);

it.each(['off', 'denied'] as const)('reports the existing %s modal until its native dismissal completes without requesting permission', async mode => {
  state.readSettingsPermission.mockReturnValue(mode === 'off' ? 'granted' : 'denied');
  const s = await setup('enabled', mode === 'off' ? 'off' : 'on');
  expect(s.notice.props.snapshot.kind).toBe(mode === 'off' ? 'app-off' : 'denied');
  expect(s.presentationBusy).toHaveBeenLastCalledWith(true);
  // The view's lifecycle port latches a requested native presentation.
  s.notice.props.onPresentationBusyChange(true); s.pump();
  s.notice.props.onDismiss(); s.pump();
  expect(s.notice.props.snapshot.kind).toBeNull(); expect(s.presentationBusy).toHaveBeenLastCalledWith(true);
  s.notice.props.onPresentationBusyChange(false); s.pump();
  expect(s.presentationBusy).toHaveBeenLastCalledWith(false);
  expect(state.requestPermission).not.toHaveBeenCalled(); expect(state.settings).not.toHaveBeenCalled();
});
it('reports a pending read which can later present denied guidance, then yields on a granted result', async () => {
  let resolve!: (value: string) => void;
  state.readSettingsPermission.mockReturnValue(new Promise<string>(done => { resolve = done; }));
  const s = await setup(); expect(s.notice.props.snapshot.permission).toBe('checking');
  expect(s.presentationBusy).toHaveBeenLastCalledWith(true);
  resolve('granted'); await flush(); s.pump();
  expect(s.notice.props.snapshot.kind).toBeNull(); expect(s.presentationBusy).toHaveBeenLastCalledWith(false);
  expect(state.requestPermission).not.toHaveBeenCalled();
});
it('aggregates existing purpose-disclosure occupancy without making a permission decision', async () => {
  const s = await setup();
  const content = s.host.props.children(undefined, vi.fn(), false, undefined, vi.fn(), undefined,
    { loading: false, failed: false, onRetry: vi.fn() }, undefined, vi.fn(), vi.fn());
  expect(content.props.onLocationPresentationBusyChange).toBeTypeOf('function');
  content.props.onLocationPresentationBusyChange(true); s.pump();
  expect(s.presentationBusy).toHaveBeenLastCalledWith(true);
  content.props.onLocationPresentationBusyChange(false); s.pump();
  expect(s.presentationBusy).toHaveBeenLastCalledWith(false);
  expect(state.requestPermission).not.toHaveBeenCalled(); expect(state.settings).not.toHaveBeenCalled();
});

it('does not retain a cancelled permission read as modal occupancy after early app-OFF dismissal', async () => {
  state.readSettingsPermission.mockReturnValue(new Promise(() => {}));
  const s = await setup('enabled', 'off');
  expect(s.notice.props.snapshot.kind).toBe('app-off'); expect(s.presentationBusy).toHaveBeenLastCalledWith(true);
  s.notice.props.onPresentationBusyChange(true); s.pump();
  s.notice.props.onDismiss(); s.pump(); expect(s.presentationBusy).toHaveBeenLastCalledWith(true);
  s.notice.props.onPresentationBusyChange(false); s.pump();
  expect(s.presentationBusy).toHaveBeenLastCalledWith(false); expect(state.requestPermission).not.toHaveBeenCalled();
});
