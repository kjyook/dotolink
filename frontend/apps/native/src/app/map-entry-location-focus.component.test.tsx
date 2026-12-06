vi.mock('../components/ui/feedback-motion', () => ({ FeedbackMotionProvider: ({ children }: any) => children }));
import { nativeAuthShowsBack } from '../features/auth/native-auth-back';
vi.mock('expo-image', () => ({ Image: 'Image' }));
vi.mock('../features/product-analytics', () => ({
  mountProductAnalytics: () => () => {},
  productAnalytics: { track: vi.fn() },
}));
vi.mock('./native-page-stack', () => import('./native-page-stack.test-support'));
import type { MentorDemoMapPinPresentation } from '@pinpop/shared';
import type { AnyExtractionJobSelection } from '@pinpop/shared/extraction-job';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { Linking } from 'react-native';
import { productAnalytics } from '../features/product-analytics';

import type { SharePreviewController } from '../features/share-intent/share-preview-controller';
import { nativeMentorDemoMapSession } from '../features/../app/mentor-demo-map-session';
import { readyExtractionSelection } from '../features/extraction-jobs/extraction-job.test-fixtures';

const TEST_PIN: MentorDemoMapPinPresentation = {
  schemaVersion: 1,
  pinId: 'mentor-share-interruption-fixture',
  displayName: '공유 중단 후보',
  origin: 'repository-synthetic',
  markerKind: 'platform-primitive',
  anchor: [127.05671, 37.54449],
  thumbnailAssetId: 'mentor-demo-selected-acorn',
};

const hooks = vi.hoisted(() => {
  (globalThis as { __DEV__?: boolean }).__DEV__ = true;
  delete process.env.EXPO_PUBLIC_PINPOP_DEV_VALIDATION_SURFACE;
  delete process.env.EXPO_PUBLIC_PINPOP_SHARE_TUTORIAL_REVIEW;
  process.env.EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED = '1';

  interface EffectSlot {
    cleanup?: () => void;
    deps?: readonly unknown[];
  }

  interface MemoSlot {
    deps?: readonly unknown[];
    value: unknown;
  }

  const runtime = {
    effectIndex: 0,
    effectSlots: [] as EffectSlot[],
    memoIndex: 0,
    memoSlots: [] as MemoSlot[],
    shareController: undefined as SharePreviewController | undefined,
    stateIndex: 0,
    stateSlots: [] as unknown[],
    beginRender() {
      runtime.effectIndex = 0;
      runtime.memoIndex = 0;
      runtime.stateIndex = 0;
    },
    reset() {
      runtime.effectSlots.forEach((effect) => effect.cleanup?.());
      runtime.effectSlots = [];
      runtime.memoSlots = [];
      runtime.shareController = undefined;
      runtime.stateSlots = [];
      runtime.beginRender();
    },
    useCallback<T>(callback: T): T {
      return callback;
    },
    useEffect(effect: () => void | (() => void), deps?: readonly unknown[]) {
      const index = runtime.effectIndex++;
      const previous = runtime.effectSlots[index];
      const unchanged =
        previous?.deps !== undefined &&
        deps !== undefined &&
        previous.deps.length === deps.length &&
        previous.deps.every((value, dependencyIndex) => value === deps[dependencyIndex]);
      if (unchanged) return;
      previous?.cleanup?.();
      const cleanup = effect();
      runtime.effectSlots[index] = {
        cleanup: typeof cleanup === 'function' ? cleanup : undefined,
        deps,
      };
    },
    useMemo<T>(factory: () => T, deps?: readonly unknown[]): T {
      const index = runtime.memoIndex++;
      const previous = runtime.memoSlots[index];
      const unchanged =
        previous?.deps !== undefined &&
        deps !== undefined &&
        previous.deps.length === deps.length &&
        previous.deps.every((value, dependencyIndex) => value === deps[dependencyIndex]);
      if (unchanged) return previous.value as T;
      const value = factory();
      runtime.memoSlots[index] = { deps, value };
      return value;
    },
    useState<T>(initialValue: T | (() => T)) {
      const index = runtime.stateIndex++;
      if (!(index in runtime.stateSlots)) {
        runtime.stateSlots[index] =
          typeof initialValue === 'function' ? (initialValue as () => T)() : initialValue;
      }
      const setValue = (nextValue: T | ((previous: T) => T)) => {
        const previous = runtime.stateSlots[index] as T;
        runtime.stateSlots[index] =
          typeof nextValue === 'function' ? (nextValue as (value: T) => T)(previous) : nextValue;
      };
      return [runtime.stateSlots[index] as T, setValue] as const;
    },
  };

  return runtime;
});
const nativeWalkingRouteRequest = vi.hoisted(() => vi.fn());
const walkingRoutePermission = vi.hoisted(() => ({
  begin: vi.fn(),
  currentPrincipalEpoch: vi.fn(),
}));

const keyboardHarness = vi.hoisted(() => ({visible: false}));
vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    useLayoutEffect: hooks.useEffect,
    useCallback: hooks.useCallback,
    useEffect: hooks.useEffect,
    useMemo: hooks.useMemo,
    useState: hooks.useState,
    useSyncExternalStore: (_: unknown, snapshot: () => unknown) => snapshot(),
  };
});

vi.mock('react-native', () => ({
  AccessibilityInfo: { setAccessibilityFocus: vi.fn() },
  AppState: { currentState: 'active', addEventListener: vi.fn(() => ({ remove: vi.fn() })) },
  BackHandler: {
    addEventListener: vi.fn(() => ({ remove: vi.fn() })),
  },
  InteractionManager: {
    runAfterInteractions: (task: () => void) => {
      task();
      return { cancel: vi.fn() };
    },
  },
  Linking: {
    addEventListener: vi.fn(),
    getInitialURL: vi.fn(),
    openSettings: vi.fn(async () => undefined),
  },
  Pressable: 'mock-pressable',
  StatusBar: 'mock-status-bar',
  Platform: { OS: 'ios' },
  StyleSheet: { create: (styles: unknown) => styles },
  View: 'mock-view',
  findNodeHandle: vi.fn(() => 1),
}));

vi.mock('react-native-safe-area-context', () => ({
  SafeAreaProvider: 'mock-safe-area-provider',
  useSafeAreaInsets: () => ({ bottom: 0, left: 0, right: 0, top: 0 }),
}));

vi.mock('@pinpop/design-system/native', () => ({
  nativePlaceCandidateTokens: {},
  nativeLightTokens: {
    color: { borderSubtle: '#ddd', canvas: '#fff' },
    spacing: { lg: 24, md: 16, sm: 8 },
  },
}));
vi.mock('expo-crypto', () => ({
  randomUUID: () => '19500000-0000-4000-8000-000000000002',
}));

vi.mock('../features/../../global.css', () => ({}));
vi.mock('@tanstack/react-query', () => ({
  QueryClient: class MockQueryClient {},
  QueryClientProvider: 'mock-query-provider',
}));
vi.mock('../features/../app/app-error-boundary', () => ({
  AppErrorBoundary: 'mock-error-boundary',
}));
vi.mock('../features/../components/layout/bottom-navigation', () => ({
  BottomNavigation: 'mock-bottom-navigation',
}));
vi.mock('../features/../components/layout/use-software-keyboard-visible', () => ({
  useSoftwareKeyboardVisible: () => keyboardHarness.visible,
}));
vi.mock('../features/../components/ui', () => ({
  Button: 'mock-button',
  Surface: 'mock-surface',
  Text: 'mock-text',
}));
const archiveHarness = vi.hoisted(() => ({
  controllers: [] as Array<{ invalidate: ReturnType<typeof vi.fn> }>,
}));
const visitSampleHarness = vi.hoisted(() => ({
  acquire: Object.assign(
    vi.fn(async () => ({ kind: 'failure' as const, reason: 'app-off' })),
    { isPermissionPromptPending: vi.fn(() => false) },
  ),
}));
vi.mock('../features/archive', () => ({
  ArchiveScreen: 'mock-archive',
  NativeArchiveListController: class MockArchiveController {
    readonly items: unknown[] = [];
    snapshot = () => ({items: this.items});
    subscribe = () => () => {};
    constructor() {
      archiveHarness.controllers.push(this);
    }
    readonly dispose = vi.fn();
    readonly invalidate = vi.fn();
    readonly updatePort = vi.fn();
  },
}));
const homeHarness = vi.hoisted(() => ({
  auth: {} as Record<string, unknown>,
  controllers: [] as Array<{
    epoch: number;
    port: any;
    refresh: ReturnType<typeof vi.fn>;
    refreshActivity: ReturnType<typeof vi.fn>;
    activate: ReturnType<typeof vi.fn>;
  }>,
}));
vi.mock('../features/community-village', () => ({
  CommunityVillageScene: 'mock-community-village',
  VillageLinkEntry: 'mock-village-link-entry',
  villageLinkForBuilding: (index: number) => (index === 1 ? 'announcements' : index === 4 ? 'shop' : null),
}));
vi.mock('../features/my-home', () => ({
  NativeBrandSquirrel: 'mock-brand-squirrel',
  useNativeMyHomeMapAvatar: () => null,
  NativeMyHomeFeature: 'mock-my-home',
  myHomeEnabled: (value: unknown) => value === '1',
  NativeMyHomeController: class {
    readonly refresh = vi.fn();
    readonly refreshActivity = vi.fn();
    readonly activate = vi.fn();
    readonly dispose = vi.fn();
    constructor(
      readonly epoch: number,
      public port: any,
    ) {
      homeHarness.controllers.push(this);
    }
    updatePort(port: any) {
      this.port = port;
    }
  },
}));
vi.mock('../features/saved-place-card-detail', async () => ({
  NativeLocationVisitSession: (
    await import('../features/saved-place-card-detail/location-visit-controller')
  ).NativeLocationVisitSession,
  SavedPlacePinSummary: 'mock-pin-summary',
  SavedPlaceCardDetailFeature: 'mock-card-detail',
  SavedPlaceMapDetailPreview: 'mock-map-detail',
  NativeVisitRecordSession: class {
    dispose = vi.fn();
    updatePort = vi.fn();
    pause = vi.fn();
  },
}));
vi.mock('../features/auth', () => ({
  NativeAuthProvider: 'mock-auth-provider',
  NativeAuthSurface: 'mock-auth-surface',
  nativeAuthShowsBack: (state: any, residual = false) => nativeAuthShowsBack(state, residual),
  useNativeAuth: () => ({
    cancelWithdrawalConfirmation: vi.fn(() => true),
    confirmSavedPlaceSession: vi.fn(async () => 'completed' as const),
    login: vi.fn(async () => undefined),
    prepareSavedPlacePolicyConsent: vi.fn(async () => true),
    refreshSavedPlaceSession: vi.fn(async () => 'completed' as const),
    reloadSavedPlaceSession: vi.fn(async () => 'completed' as const),
    requestSavedPlaceWalkingRoute: nativeWalkingRouteRequest,
    walkingRoutePermission,
    requestSavedPlaceLibraryList: vi.fn(),
    savedPlaceLibraryAuthMode: 'login',
    savedPlacePrincipalEpoch: 1,
    notificationPrincipalEpoch: 7,
    principalBindingEpoch: 12,
    state: { phase: 'anonymous', notice: 'none' },
    ...homeHarness.auth,
  }),
}));
// These scenarios start after the separately tested one-second app entry.
vi.mock('../features/app-launch', () => ({
  AppLaunchPresentation: ({ children }: { children: unknown }) => children,
}));
vi.mock('../features/map', async () => ({
  NativeMapSearchSession: (await import('../features/map/map-search-controller'))
    .NativeMapSearchSession,
  createNativeVisitSampleAdapter: () => visitSampleHarness.acquire,
  readNativeForegroundLocationPermission: settingsHarness.readLocation,
  MapHomeScreen: 'mock-map-home',
  MapValidationScreen: 'mock-map-validation',
}));
vi.mock('../features/execution-queue', async () => ({
  ExecutionQueueScreen: 'mock-execution-queue',
  nativeDayRecommendationAvailable: (await import('../features/execution-queue/day-recommendation-availability')).nativeDayRecommendationAvailable,
}));
const extractionHarness = vi.hoisted(() => ({
  onResultReady: undefined as
    ((selection: AnyExtractionJobSelection, onDisplayed: () => void) => void) | undefined,
  openResolvedJob: vi.fn(),
  notificationOptions: undefined as
    | {
        onResolved(id: string): void;
        onUnavailable(): void;
        principalEpoch: number;
        bindingEpoch: number;
      }
    | undefined,
}));
vi.mock('../features/extraction-jobs', () => ({
  ExtractionHomeFeed: 'mock-extraction-home-feed',
  ExtractionNotificationScreen: 'mock-notification-screen',
  useExtractionBannerDismissal: () => ({ closed: new Set(), close: vi.fn() }),
  ExtractionNotificationBell: 'mock-extraction-bell',
  ExtractionNotificationSettings: 'mock-extraction-settings',
  useExtractionQueue: (options: {
    onResultReady: (selection: AnyExtractionJobSelection, onDisplayed: () => void) => void;
  }) => {
    extractionHarness.onResultReady = options.onResultReady;
    return {
      state: { kind: 'ready', items: [], nextCursor: null },
      resultState: { kind: 'closed' },
      notificationItems: [],
      notificationError: false,
      notificationSummary: null,
      refresh: vi.fn(),
      loadMore: vi.fn(),
      openResult: vi.fn(),
      closeResult: vi.fn(),
      openNotification: vi.fn(),
      openResolvedJob: extractionHarness.openResolvedJob,
      retry: vi.fn(),
      dismiss: vi.fn(),
    };
  },
  useNativeNotificationRegistration: () => ({
    status: 'unavailable',
    deviceRegistrationId: null,
    enable: vi.fn(),
    disable: vi.fn(),
  }),
  useNativeShareGrantRegistration: () => 'idle',
}));
vi.mock('../features/notifications', () => ({
  useExtractionNotificationPresentation: vi.fn(),
  useExtractionNotificationResponses: (options: {
    onResolved(id: string): void;
    onUnavailable(): void;
    principalEpoch: number;
    bindingEpoch: number;
  }) => {
    extractionHarness.notificationOptions = options;
  },
}));
vi.mock('../features/my-info', () => ({ MyInfoScreen: 'mock-my-info' }));
vi.mock('../features/place-candidate-selection', () => ({
  MentorDemoPlaceCandidateScreen: 'mock-mentor-candidate',
  PlaceCandidateSelectionApp: 'mock-place-candidate-selection',
  PlaceCandidateTutorialPreview: 'mock-place-candidate-tutorial-preview',
}));
vi.mock('../features/share-tutorial', () => ({
  ShareTutorialReviewHarness: 'mock-share-tutorial-review',
  ShareTutorialScreen: 'mock-share-tutorial',
}));
vi.mock('../features/url-preview/url-preview-screen', () => ({
  UrlPreviewScreen: 'mock-url-preview',
}));
vi.mock('../features/share-intent/expo-sharing-port', () => ({
  consumeSharedPayloads: vi.fn(),
  expoSharingPort: {},
}));
vi.mock('../features/share-intent/share-entry', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../features/share-intent/share-entry')>();
  return {
    ...actual,
    startShareEntryRuntime: vi.fn(
      ({ controller }: { controller: SharePreviewController; enabled: boolean }) => {
        hooks.shareController = controller;
        return { stop: vi.fn() };
      },
    ),
  };
});

// Production App; only the external feature/native boundaries are doubled.
const settingsHarness = vi.hoisted(() => ({
  store: null as any,
  readLocation: vi.fn(async () => 'indeterminate'),
}));
vi.mock('../features/app-settings', () => ({
  NativeAppSettingsScreen: 'mock-app-settings',
  createInstalledLocationUsageStore: () => settingsHarness.store,
  readInstalledPushPermission: vi.fn(async () => 'authorized'),
}));
import { createNativeLocationUsageStore } from '../features/app-settings/location-usage-store';
import * as native from 'react-native';
import App from '../features/../../App';

interface TestElement {
  readonly props: Readonly<Record<string, unknown>>;
  readonly type: unknown;
}

function isTestElement(value: unknown): value is TestElement {
  return typeof value === 'object' && value !== null && 'type' in value && 'props' in value;
}

function expand(node: unknown): unknown {
  if (Array.isArray(node)) return node.map(expand);
  if (!isTestElement(node)) return node;
  if (typeof node.type === 'function') return expand(node.type(node.props));
  return { ...node, props: { ...node.props, children: expand(node.props.children) } };
}

function findElements(root: unknown, type: unknown): TestElement[] {
  const matches: TestElement[] = [];
  const visit = (node: unknown): void => {
    if (Array.isArray(node)) {
      node.forEach(visit);
      return;
    }
    if (!isTestElement(node)) return;
    if (node.type === type) matches.push(node);
    visit(node.props.children);
  };
  visit(root);
  return matches;
}

function findOne(root: unknown, type: unknown): TestElement {
  const matches = findElements(root, type);
  expect(matches).toHaveLength(1);
  return matches[0]!;
}

function renderRoot(): TestElement {
  hooks.beginRender();
  return expand(App()) as TestElement;
}

describe('production App map entry/location preference composition', () => {
  beforeEach(() => {
    hooks.reset();
    vi.clearAllMocks();
    homeHarness.auth = {};
    keyboardHarness.visible = false;
    delete process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED;
    delete process.env.EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED;
    delete process.env.EXPO_PUBLIC_PINPOP_LOCATION_VISITS_ENABLED;
    delete process.env.EXPO_PUBLIC_PINPOP_SAVED_PLACE_COURSES_ENABLED;
    archiveHarness.controllers = [];
    homeHarness.controllers = [];
    settingsHarness.store = createNativeLocationUsageStore({
      getItem: async () => null,
      setItem: async () => undefined,
    });
  });
  const map = () => findOne(renderRoot(), 'mock-map-home');
  const nav = (route: string) => {
    const root = renderRoot();
    (findOne(root, 'mock-bottom-navigation').props.onSelect as (r: string) => void)(route);
    return renderRoot();
  };
  const returnHome = (root: any) => {
    const navigation = findOne(root, 'mock-bottom-navigation');
    expect(navigation.props.onExtractionAction).toBeUndefined();
    (navigation.props.onHomeAction as () => void)();
    return renderRoot();
  };
  it('opens the active community village with the bundled squirrel renderer and returns home', () => {
    let root = nav('community');
    const village = findOne(root, 'mock-community-village');
    expect(village.props).toMatchObject({ active: true, squirrelRenderer: 'mock-brand-squirrel' });
    // The playground wires building taps; nothing opens until a building is pressed.
    expect(typeof village.props.onBuildingPress).toBe('function');
    expect(findElements(root, 'mock-view').find(n => n.props.testID === 'community-placeholder')).toBeUndefined();
    expect(findElements(root, 'mock-text').map(n => n.props.children)).not.toContain('11월 3주차 공개 예정');
    expect(findElements(root, 'mock-map-home')).toHaveLength(0);
    expect(findOne(root, 'mock-bottom-navigation').props.selectedRoute).toBe('community');
    root = returnHome(root);
    expect(findOne(root, 'mock-map-home')).toBeDefined();
    expect(findElements(root, 'mock-community-village')).toHaveLength(0);
  });
  it.each([
    ['1', '1', true],
    ['true', '1', false],
    ['1', undefined, false],
  ] as const)('routes 마을회관 to the board (community %s, My Home %s) before the playground', (community, myHome, opens) => {
    process.env.EXPO_PUBLIC_PINPOP_COMMUNITY_ENABLED = community;
    if (myHome) process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED = myHome;
    try {
      const root = nav('community');
      const press = findOne(root, 'mock-community-village').props.onBuildingPress as (index: number) => boolean;
      expect(press(0)).toBe(opens);
      // Other buildings keep their playground behavior; the playground sheet still needs My Home.
      expect(press(3)).toBe(myHome === '1');
      expect(homeHarness.auth.requestCommunity).toBeUndefined();
      // 랭킹 (top right) now opens the weekly league sheet; 명예의 전당 only glows.
      expect(press(5)).toBe(false);
    } finally {
      delete process.env.EXPO_PUBLIC_PINPOP_COMMUNITY_ENABLED;
    }
  });
  it.each([undefined, '0', 'true'] as const)(
    'keeps the queue placeholder with course flag %s and returns to the existing map via the home action',
    (flag) => {
      if (flag !== undefined) process.env.EXPO_PUBLIC_PINPOP_SAVED_PLACE_COURSES_ENABLED = flag;
      let root = nav('queue');
      const placeholder = findElements(root, 'mock-view').find(n => n.props.testID === 'queue-placeholder');
      expect(placeholder).toBeDefined();
      expect(findElements(placeholder, 'mock-text').map(n => n.props.children)).toEqual(['개발 예정입니다']);
      expect(findElements(root, 'mock-execution-queue')).toHaveLength(0);
      expect(findElements(root, 'mock-community-village')).toHaveLength(0);
      expect(findOne(root, 'mock-bottom-navigation').props.selectedRoute).toBe('queue');
      root = returnHome(root);
      expect(findOne(root, 'mock-map-home')).toBeDefined();
      expect(findElements(root, 'mock-view').find(n => n.props.testID === 'queue-placeholder')).toBeUndefined();
    },
  );
  it('lets the map root own its footer reservation so a pushed full detail fills the window', () => {
    process.env.EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED = '1';
    const root = renderRoot();
    expect(findElements(root, 'mock-view').find(n => n.props.testID === 'map-footer-layout-reservation')).toBeUndefined();
    const mirror = expand(findOne(root, 'mock-map-home').props.navigationFooter);
    expect(findElements(mirror, 'mock-bottom-navigation')).toHaveLength(1);
    expect(findElements(mirror, 'mock-view').find(n => n.props.testID === 'primary-navigation')!.props.accessibilityElementsHidden).toBe(false);
  });
  it('connects admitted direct map directions to the payload-free product event', () => {
    const track = vi.mocked(productAnalytics.track);
    track.mockClear();
    (map().props.onDirectDirectionsRequested as () => void)();
    expect(track).toHaveBeenCalledExactlyOnceWith({ name: 'directions_requested' });
  });
  it('provides the same visible footer behind a summary before dismissal completes', () => {
    process.env.EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED = '1';
    let root = renderRoot();
    const navigation = () => findElements(expand(findOne(root, 'mock-map-home').props.navigationFooter), 'mock-view').find(n => n.props.testID === 'primary-navigation')!;
    const before = navigation();
    (findOne(root, 'mock-map-home').props.onSheetOpenChange as (open: boolean) => void)(true);
    root = renderRoot();
    expect(navigation().type).toBe(before.type);
    expect(navigation().props.pointerEvents).toBe('auto');
    expect(navigation().props.accessibilityElementsHidden).toBe(false);
    expect(navigation().props.style).toContainEqual({ zIndex: 0, opacity: 1 });
    (findOne(root, 'mock-map-home').props.onSheetOpenChange as (open: boolean) => void)(false);
    root = renderRoot();
    expect(navigation().props.pointerEvents).toBe('auto');
    expect(navigation().props.style).toContainEqual({ zIndex: 0, opacity: 1 });
  });
  it('restores the map-owned footer even if the global keyboard hide event arrives late', () => {
    process.env.EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED = '1';
    keyboardHarness.visible = true;
    const root = renderRoot();
    const footer = expand(findOne(root, 'mock-map-home').props.navigationFooter);
    const nav = findElements(footer, 'mock-view').find(n => n.props.testID === 'primary-navigation')!;
    expect(nav.props.pointerEvents).toBe('auto');
    expect(nav.props.style).toContainEqual({zIndex: 0, opacity: 1});
  });
  it('passes initial pending then enabled to the same first entry, and counts only primary navigation', async () => {
    const first = map().props.locationEntry as any;
    expect(first).toMatchObject({ epoch: 1, admission: 'pending' });
    await settingsHarness.store.initialize();
    for (let i = 0; i < 10; i++) await Promise.resolve();
    expect(map().props.locationEntry).toMatchObject({
      epoch: 1,
      admission: 'enabled',
      owner: first.owner,
    });
    nav('archive');
    nav('map');
    expect(map().props.locationEntry).toMatchObject({ epoch: 2, owner: first.owner });
    expect(map().props.locationEntry).toMatchObject({ epoch: 2 });
  });
  it('invalidates synchronously on settings opening, preserves the same epoch after settings return', async () => {
    await settingsHarness.store.initialize();
    const first = map();
    const entry = first.props.locationEntry as any;
    const invalidated = vi.fn();
    entry.owner.subscribeInvalidation(invalidated);
    (first.props.onOpenLocationSettings as () => void)();
    expect(invalidated).toHaveBeenCalledOnce();
    const covered = map();
    expect(covered.props.active).toBe(false);
    expect(covered.props.locationEntry).toMatchObject({ epoch: 1 });
    const screen = findOne(renderRoot(), 'mock-app-settings');
    (screen.props.onClose as () => void)();
    expect(map().props.locationEntry).toMatchObject({ epoch: 1 });
  });
  it('uses blocked admission for OFF, saving and errors, while ON cannot create an entry', async () => {
    await settingsHarness.store.initialize();
    const invalidated = vi.fn();
    (map().props.locationEntry as any).owner.subscribeInvalidation(invalidated);
    const saving = settingsHarness.store.setEnabled(false);
    expect(invalidated).toHaveBeenCalledOnce();
    await saving;
    expect(map().props.locationEntry).toMatchObject({ epoch: 1, admission: 'blocked' });
    await settingsHarness.store.setEnabled(true);
    expect(map().props.locationEntry).toMatchObject({ epoch: 1, admission: 'enabled' });
    hooks.reset();
    settingsHarness.store = createNativeLocationUsageStore({
      getItem: async () => {
        throw new Error('synthetic read failure');
      },
      setItem: async () => undefined,
    });
    await settingsHarness.store.initialize();
    expect(map().props.locationEntry).toMatchObject({ epoch: 1, admission: 'blocked' });
  });
});

describe('production App composition with search and location visit flags enabled', () => {
  it('wires actual owner sessions, common detail, all mutation refreshes and location settings destination', async () => {
    hooks.reset();
    vi.clearAllMocks();
    archiveHarness.controllers = [];
    homeHarness.controllers = [];
    process.env.EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED = '1';
    process.env.EXPO_PUBLIC_PINPOP_LOCATION_VISITS_ENABLED = '1';
    process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED = '1';
    settingsHarness.store = createNativeLocationUsageStore({
      getItem: async () => null,
      setItem: async () => undefined,
    });
    await settingsHarness.store.initialize();
    const card = '19500000-0000-4000-8000-000000000001';
    const search = vi.fn(async () => ({
      kind: 'success',
      value: {
        schemaVersion: 'pinpop-map-place-search.v1',
        searchId: card,
        status: 'FOUND',
        results: [
          {
            kind: 'KAKAO_PLACE',
            resultId: `map:${card}:place:123`,
            providerPlaceId: '123',
            placeName: '경북대학교',
            categoryName: '대학교',
            addressName: '대구 북구 대학로80',
            roadAddressName: null,
            longitude: 128.6,
            latitude: 35.8,
            placeUrl: 'https://place.map.kakao.com/123',
            savedCardId: null,
          },
        ],
        selectionProof: 'opaque-map-proof',
        expiresAt: new Date(Date.now() + 600000).toISOString(),
      },
    }));
    const save = vi.fn(async () => ({
      kind: 'success',
      value: { schemaVersion: 'pinpop-map-place-save.v1', cardId: card, outcome: 'CREATED' },
    }));
    const visitRead = vi.fn(async () => ({
      kind: 'success',
      value: {
        schemaVersion: 'pinpop-saved-place-visit-state.v2',
        executionStatus: 'PENDING',
        visitCount: 0,
        lastVisitedAt: null,
        nextPlannedForDate: null,
        activePlan: null,
        visitDay: '2026-10-06',
        todayRecorded: false,
        nextEligibleAt: null,
        canRequestLocationVisit: true,
      },
    }));
    homeHarness.auth = {
      notificationPrincipalEpoch: 7,
      savedPlacePrincipalEpoch: 7,
      savedPlaceRuntimeActive: true,
      currentMyHomePrincipalEpoch: () => 7,
      currentSavedPlacePrincipalEpoch: () => 7,
      createSavedPlaceLibraryIdempotencyKey: async () => card,
      requestMapPlaceSearch: search,
      requestMapPlaceSave: save,
      requestLocationVisitState: visitRead,
      requestLocationVisit: vi.fn(),
      state: { phase: 'authenticated', policyAcceptanceRequired: false },
    };
    const first = findOne(renderRoot(), 'mock-map-home');
    const session = first.props
      .searchSession as import('../features/map/map-search-controller').NativeMapSearchSession;
    session.activate(true);
    session.input('경북대학교');
    await session.search();
    session.select(`map:${card}:place:123`);
    expect(save).not.toHaveBeenCalled();
    await session.save();
    expect(save).toHaveBeenCalledOnce();
    const refreshed = findOne(renderRoot(), 'mock-map-home');
    expect(refreshed.props.invalidationGeneration).toBe(1);
    expect(archiveHarness.controllers[0]!.invalidate).toHaveBeenCalledOnce();
    expect(homeHarness.controllers[0]!.refreshActivity).toHaveBeenCalledWith(true);
    expect(homeHarness.controllers[0]!.refresh).toHaveBeenCalledWith(false);
    (refreshed.props.onSearchOpenDetail as (id: string) => void)(card);
    const detail = findOne(renderRoot(), 'mock-card-detail');
    expect(detail.props.cardId).toBe(card);
    expect(detail.props.sheet).toBeUndefined();
    expect(detail.props.returnTarget).toBe('map');
    const mapPresentation = () =>
      findElements(renderRoot(), 'mock-view').find(
        (node) => node.props.testID === 'map-primary-context',
      )!;
    expect(mapPresentation().props).toMatchObject({
      accessibilityElementsHidden: true,
      importantForAccessibility: 'no-hide-descendants',
      pointerEvents: 'none',
    });
    const retainedFooter = findElements(expand(findOne(renderRoot(), 'mock-map-home').props.navigationFooter), 'mock-view').find(
      (node) => node.props.testID === 'primary-navigation',
    )!;
    expect(retainedFooter.props).toMatchObject({
      pointerEvents: 'none',
      accessibilityElementsHidden: true,
    });
    expect(retainedFooter.props.style).toContainEqual({ zIndex: 0, opacity: 0 });
    expect(findElements(expand(findOne(renderRoot(), 'mock-map-home').props.navigationFooter), 'mock-bottom-navigation')).toHaveLength(1);
    (detail.props.onClose as () => void)();
    renderRoot();
    expect(findElements(expand(findOne(renderRoot(), 'mock-map-home').props.navigationFooter), 'mock-bottom-navigation')).toHaveLength(1);
    expect(mapPresentation().props).toMatchObject({
      accessibilityElementsHidden: false,
      importantForAccessibility: 'auto',
      pointerEvents: 'auto',
    });
    (findOne(renderRoot(), 'mock-map-home').props.onSearchOpenDetail as (id: string) => void)(card);
    renderRoot();
    const hiddenAgain = findElements(expand(findOne(renderRoot(), 'mock-map-home').props.navigationFooter), 'mock-view').find(
      (node) => node.props.testID === 'primary-navigation',
    )!;
    expect(hiddenAgain.props).toMatchObject({
      pointerEvents: 'none',
      accessibilityElementsHidden: true,
    });
    expect(hiddenAgain.props.style).toContainEqual({ zIndex: 0, opacity: 0 });
    const visit = detail.props
      .visitSession as import('../features/saved-place-card-detail/location-visit-controller').NativeLocationVisitSession;
    const record = visit.forCard(card);
    record.activate(true);
    for (let i = 0; i < 8; i++) await Promise.resolve();
    await record.record();
    expect(visitSampleHarness.acquire).toHaveBeenCalledOnce();
    record.openSettings();
    const settings = findOne(renderRoot(), 'mock-app-settings');
    expect(settings.props.initialSection).toBe('location');
    (settings.props.onClose as () => void)();
    renderRoot();
    record.activate(true);
    for (let i = 0; i < 8; i++) await Promise.resolve();
    expect(visitSampleHarness.acquire).toHaveBeenCalledOnce();
    expect(homeHarness.auth.requestLocationVisit).not.toHaveBeenCalled();
    visitSampleHarness.acquire.mockResolvedValueOnce({ kind: 'failure', reason: 'os-denied' });
    await record.record();
    vi.mocked(Linking.openSettings).mockRejectedValueOnce(new Error('OS settings unavailable'));
    await record.openSettings();
    expect(Linking.openSettings).toHaveBeenCalledOnce();
    expect(record.snapshot().message).toBe('설정을 열지 못했어요. 다시 시도해 주세요.');
    expect(record.snapshot().settingsTarget).toBe('os');
    expect(visitSampleHarness.acquire).toHaveBeenCalledTimes(2);
    expect(homeHarness.auth.requestLocationVisit).not.toHaveBeenCalled();
    let releasePrompt!: (value: { kind: 'failure'; reason: string }) => void;
    visitSampleHarness.acquire.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          releasePrompt = resolve;
        }),
    );
    visitSampleHarness.acquire.isPermissionPromptPending.mockReturnValue(true);
    const prompt = record.record();
    await Promise.resolve();
    homeHarness.auth = {
      ...homeHarness.auth,
      savedPlaceRuntimeActive: false,
      savedPlacePrincipalEpoch: 9,
      currentSavedPlacePrincipalEpoch: () => 9,
    };
    renderRoot();
    expect(record.snapshot().message).toContain('도장을 다시');
    const noticeBeforeForeground = record.snapshot().noticeRevision!;
    releasePrompt({ kind: 'failure', reason: 'cancelled' });
    await prompt;
    visitSampleHarness.acquire.isPermissionPromptPending.mockReturnValue(false);
    homeHarness.auth = {
      ...homeHarness.auth,
      savedPlaceRuntimeActive: true,
      savedPlaceForegroundResult: { generation: 1, outcome: 'SAME', principalEpoch: 9 },
    };
    renderRoot();
    const returnedDetail = findOne(renderRoot(), 'mock-card-detail');
    expect(returnedDetail.props.cardId).toBe(card);
    expect(returnedDetail.props.visitSession).toBe(visit);
    record.activate(true);
    for (let i = 0; i < 8; i++) await Promise.resolve();
    expect(record.snapshot().noticeRevision).toBeGreaterThan(noticeBeforeForeground);
    expect(visitSampleHarness.acquire).toHaveBeenCalledTimes(3);
    expect(homeHarness.auth.requestLocationVisit).not.toHaveBeenCalled();
    (findOne(renderRoot(), 'mock-card-detail').props.onVisitChanged as () => void)();
    expect(findOne(renderRoot(), 'mock-map-home').props.invalidationGeneration).toBe(2);
    expect(
      archiveHarness.controllers.reduce(
        (sum, controller) => sum + controller.invalidate.mock.calls.length,
        0,
      ),
    ).toBe(2);
    homeHarness.auth = {
      ...homeHarness.auth,
      notificationPrincipalEpoch: 8,
      savedPlacePrincipalEpoch: 8,
      currentMyHomePrincipalEpoch: () => 8,
    };
    renderRoot();
    expect(findElements(renderRoot(), 'mock-card-detail')).toHaveLength(0);
    expect(session.snapshot().query).toBe('');
    expect(() => visit.forCard(card)).toThrow('Disposed visit session');
    hooks.reset();
    delete process.env.EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED;
    delete process.env.EXPO_PUBLIC_PINPOP_LOCATION_VISITS_ENABLED;
    delete process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED;
  });
});

// Cold authentication entry is exercised separately with real React effects.
vi.mock('./native-auth-entry', () => ({
  NativeAuthEntry: ({ children }: { children: unknown }) => children,
}));
