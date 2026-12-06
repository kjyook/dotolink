vi.mock('expo-image', () => ({ Image: 'mock-image' }));
import { nativeAuthShowsBack } from '../features/auth/native-auth-back';
vi.mock('./native-page-stack', () => import('./native-page-stack.test-support'));
import type { MentorDemoMapPinPresentation } from '@pinpop/shared';
import type {
  AnyExtractionJobSelection,
  ExtractionJob,
  ExtractionNotificationItem,
  ExtractionNotificationSummary,
} from '@pinpop/shared/extraction-job';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import type { SharePreviewController } from '../features/share-intent/share-preview-controller';
import { nativeMentorDemoMapSession } from './mentor-demo-map-session';
import {
  notificationItem,
  notificationJob,
  readyExtractionSelection,
} from '../features/extraction-jobs/extraction-job.test-fixtures';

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

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    useCallback: hooks.useCallback,
    useEffect: hooks.useEffect,
    useLayoutEffect: hooks.useEffect,
    useRef: (initial: unknown) => hooks.useMemo(() => ({ current: initial }), []),
    useSyncExternalStore: (_: unknown, snapshot: () => unknown) => snapshot(),
    useMemo: hooks.useMemo,
    useState: hooks.useState,
  };
});

vi.mock('react-native', () => ({
  AppState: { currentState: 'active', addEventListener: vi.fn(() => ({ remove: vi.fn() })) },
  AccessibilityInfo: { setAccessibilityFocus: vi.fn(), addEventListener: () => ({ remove() {} }), isReduceMotionEnabled: async () => true },
  BackHandler: {
    addEventListener: vi.fn(() => ({ remove: vi.fn() })),
  },
  InteractionManager: {
    runAfterInteractions: (task: () => void) => {
      task();
      return { cancel: vi.fn() };
    },
  },
  Linking: { addEventListener: vi.fn(), getInitialURL: vi.fn() },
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

vi.mock('../../global.css', () => ({}));
vi.mock('@tanstack/react-query', () => ({
  QueryClient: class MockQueryClient {},
  QueryClientProvider: 'mock-query-provider',
}));
vi.mock('./app-error-boundary', () => ({ AppErrorBoundary: 'mock-error-boundary' }));
vi.mock('../components/layout/bottom-navigation', () => ({
  BottomNavigation: 'mock-bottom-navigation',
}));
vi.mock('../components/layout/use-software-keyboard-visible', () => ({
  useSoftwareKeyboardVisible: () => false,
}));
vi.mock('../components/ui', () => ({
  Button: 'mock-button',
  Surface: 'mock-surface',
  Text: 'mock-text',
}));
vi.mock('../features/archive', () => ({
  ArchiveScreen: 'mock-archive',
  NativeArchiveListController: class MockArchiveController {
    readonly items: unknown[] = [];
    snapshot = () => ({items: this.items});
    subscribe = () => () => {};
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
vi.mock('../features/my-home', () => ({
  useNativeMyHomeMapAvatar: () => null,
  NativeMyHomeFeature: 'mock-my-home',
  NativeMyHomeSettingsScreen: 'mock-my-home-settings',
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
vi.mock('../features/saved-place-card-detail', () => ({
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
vi.mock('../features/map', () => ({
  NativeMapSearchSession: class {
    update = vi.fn();
    activate = vi.fn();
    input = vi.fn();
    dispose = vi.fn();
  },
  MapHomeScreen: (props: Record<string, unknown>) => ({
    type: 'mock-map-home',
    props: { ...props, children: [props.statusContent, props.headerTrailing] },
  }),
  MapValidationScreen: 'mock-map-validation',
}));
const queueHarness = vi.hoisted(() => ({ dayRecommendation: null as null | ((auth: unknown) => boolean) }));
vi.mock('../features/execution-queue', async () => {
  const actual = (await import('../features/execution-queue/day-recommendation-availability')).nativeDayRecommendationAvailable;
  return {
    ExecutionQueueScreen: 'mock-execution-queue',
    // The real day mode rule; a test may override it to reach the Naver branch without the whole Naver runtime.
    nativeDayRecommendationAvailable: (auth: Parameters<typeof actual>[0]) => queueHarness.dayRecommendation?.(auth) ?? actual(auth),
  };
});
vi.mock('../features/announcements', async (original) => ({
  ...await original<typeof import('../features/announcements')>(),
  AnnouncementsButton: 'mock-announcements-button',
  NativeAnnouncementsFeature: 'mock-announcements-page',
}));
const extractionHarness = vi.hoisted(() => ({
  onResultReady: undefined as
    ((selection: AnyExtractionJobSelection, onDisplayed: () => void) => void) | undefined,
  items: [] as ExtractionJob[],
  notificationItems: [] as ExtractionNotificationItem[],
  summary: null as ExtractionNotificationSummary | null,
  pollingExhaustedJobIds: new Set<string>(),
  openResolvedJob: vi.fn(),
  openNotification: vi.fn(),
  closeResult: vi.fn(),
  retry: vi.fn(),
  dismiss: vi.fn(),
  notificationOptions: undefined as
    | {
        onResolved(id: string): void;
        onUnavailable(): void;
        principalEpoch: number;
        bindingEpoch: number;
      }
    | undefined,
}));
vi.mock('../features/pet-companion', () => ({
  PetCompanionHost: 'mock-pet-host',
  PetSettingsSwitch: 'mock-pet-settings-switch',
  createPetDataPort: () => ({}),
  petCompanionEnabled: () => process.env.EXPO_PUBLIC_PINPOP_PET_ENABLED === '1',
}));
vi.mock('../features/extraction-jobs', async () => ({
  extractionNotificationRows: (await import('../features/extraction-jobs/extraction-notification-model')).extractionNotificationRows,
  extractionReadyHighlight: (await import('../features/extraction-jobs/extraction-notification-model')).extractionReadyHighlight,
  ExtractionSelectionBanner: (await import('../features/extraction-jobs/extraction-completion-banner')).ExtractionSelectionBanner,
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
      state: { kind: 'ready', items: extractionHarness.items, nextCursor: null },
      resultState: { kind: 'closed' },
      loadingState: null,
      notificationItems: extractionHarness.notificationItems,
      notificationError: false,
      notificationSummary: extractionHarness.summary,
      pollingExhaustedJobIds: extractionHarness.pollingExhaustedJobIds,
      refresh: vi.fn(),
      loadMore: vi.fn(),
      openResult: vi.fn(),
      closeResult: extractionHarness.closeResult,
      openNotification: extractionHarness.openNotification,
      openResolvedJob: extractionHarness.openResolvedJob,
      retry: extractionHarness.retry,
      dismiss: extractionHarness.dismiss,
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

import App from '../../App';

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

describe('Native mentor map App composition', () => {
  beforeEach(() => {
    delete process.env.EXPO_PUBLIC_PINPOP_ANNOUNCEMENTS_ENABLED;
    delete process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED;
    delete process.env.EXPO_PUBLIC_PINPOP_PET_ENABLED;
    delete process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED;
    delete process.env.EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED;
    delete process.env.EXPO_PUBLIC_PINPOP_SAVED_PLACE_COURSES_ENABLED;
    extractionHarness.items = [];
    extractionHarness.notificationItems = [];
    extractionHarness.summary = null;
    extractionHarness.pollingExhaustedJobIds.clear();
    homeHarness.auth = {};
    homeHarness.controllers = [];
    hooks.reset();
    nativeMentorDemoMapSession.returnToMap();
    nativeMentorDemoMapSession.consumeReturnFocus();
    vi.clearAllMocks();
  });

  it('keeps announcements before the map bell and moves MyRoom announcements to its room entry', () => {
    process.env.EXPO_PUBLIC_PINPOP_ANNOUNCEMENTS_ENABLED = 'true';
    process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED = '1';
    process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED = '1';
    homeHarness.auth = {state: {phase: 'authenticated'}, savedPlaceRuntimeActive: true,
      currentSavedPlacePrincipalEpoch: () => 1, currentMyHomePrincipalEpoch: () => 7};
    const checkHeader = (header: any) => {
      const controls = header.props.children.filter(Boolean);
      expect(controls[0].type).toBe('mock-announcements-button');
      expect(controls[0].props.onOpen).toBeTypeOf('function');
      expect(controls[1].type).toBe('mock-extraction-bell');
      expect(controls[1].props.variant).toBe('floating');
    };
    let tree = renderRoot();
    checkHeader(findOne(tree, 'mock-map-home').props.headerTrailing);
    const select = findOne(tree, 'mock-bottom-navigation').props.onSelect as (route: string) => void;
    select('me');
    tree = renderRoot();
    const room = findOne(tree, 'mock-my-home');
    expect((room.props.headerTrailing as any).type).toBe('mock-extraction-bell');
    expect((room.props.headerTrailing as any).props.variant).toBe('floating');
    expect(room.props.onOpenAnnouncements).toBeTypeOf('function');
    (room.props.onOpenAnnouncements as (entry: null) => void)(null);
    const page = findOne(renderRoot(), 'mock-announcements-page');
    expect(page.props.active).toBe(true);
    (page.props.onClose as () => void)();
    expect(findOne(renderRoot(), 'mock-my-home').props.active).toBe(true);
    select('archive');
    expect(findOne(renderRoot(), 'mock-archive').props.headerTrailing).toBeUndefined();
  });

  it.each(['announcements', 'settings', 'notifications'])('retains a scoped map overlay under %s before Back completes', (pageName) => {
    process.env.EXPO_PUBLIC_PINPOP_ANNOUNCEMENTS_ENABLED = 'true';
    process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED = '1';
    process.env.EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED = '1';
    homeHarness.auth = {state: {phase: 'authenticated'}, savedPlaceRuntimeActive: true,
      currentSavedPlacePrincipalEpoch: () => 1, currentMyHomePrincipalEpoch: () => 7};
    let tree = renderRoot();
    const map = findOne(tree, 'mock-map-home');
    const epoch = (map.props.locationEntry as {epoch:number}).epoch;
    expect(map.props.active).toBe(true);
    const button = pageName === 'announcements' ? findOne(tree, 'mock-announcements-button')
      : pageName === 'notifications' ? findOne(tree, 'mock-extraction-bell')
      : findElements(tree, 'mock-floating-icon-button').find(n => n.props.icon === 'settings')!;
    ((button.props.onOpen ?? button.props.onPress) as () => void)();
    tree = renderRoot();
    const pageType = pageName === 'announcements' ? 'mock-announcements-page'
      : pageName === 'notifications' ? 'mock-notification-screen' : 'mock-my-home-settings';
    const page = findOne(tree, pageType);
    const coveredMap = findOne(tree, 'mock-map-home');
    expect(coveredMap.props.active).toBe(false);
    expect(coveredMap.props.secondaryPageCovered).toBe(true);
    const mapScope = findElements(tree, 'mock-view').find(n => n.props.testID === 'map-primary-overlay')!;
    expect(findOne(mapScope, 'mock-map-home')).toBe(coveredMap);
    expect(findElements(mapScope, pageType)).toHaveLength(0);
    // The sheet window hides input/visibility; its retained footer must not wait
    // for the separately published homeSubpageOpen effect when the page returns.
    const coveredFooter = coveredMap.props.navigationFooter as TestElement;
    expect(coveredFooter.props.style).toContainEqual({ zIndex: 0, opacity: 1 });
    (page.props.onClose as () => void)();
    tree = renderRoot();
    expect(findElements(tree, pageType)).toHaveLength(0);
    const restored = findOne(tree, 'mock-map-home');
    expect(restored.props.active).toBe(true);
    expect(restored.props.secondaryPageCovered).toBe(false);
    expect((restored.props.locationEntry as {epoch:number}).epoch).toBe(epoch);
    expect((restored.props.savedPlacePort as {active: boolean}).active).toBe(true);
    expect((restored.props.navigationFooter as TestElement).props.pointerEvents).toBe('auto');
  });

  it.each(['archive', 'me'])(
    '%s standalone transfers to the primary map once and keeps the archive controller',
    (route) => {
      process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED = '1';
      const cardId = '10000000-0000-4000-8000-000000000149';
      homeHarness.auth = {
        state: { phase: 'authenticated' },
        savedPlaceRuntimeActive: true,
        currentSavedPlacePrincipalEpoch: () => 1,
        currentMyHomePrincipalEpoch: () => 7,
      };
      let root = renderRoot();
      (findOne(root, 'mock-bottom-navigation').props.onSelect as (route: string) => void)(
        'archive',
      );
      root = renderRoot();
      const controller = findOne(root, 'mock-archive').props.controller as {
        invalidate: ReturnType<typeof vi.fn>;
      };
      if (route === 'me') {
        (findOne(root, 'mock-bottom-navigation').props.onSelect as (route: string) => void)('me');
        root = renderRoot();
        (findOne(root, 'mock-my-home').props.onOpenVisit as (id: string) => void)(cardId);
      } else
        (findOne(root, 'mock-archive').props.onOpenCardDetail as (intent: object) => void)({
          cardId,
        });
      root = renderRoot();
      const start = findOne(root, 'mock-card-detail').props.onStartDirections as (
        id: string,
      ) => void;
      start(cardId);
      start(cardId);
      root = renderRoot();
      expect(findElements(root, 'mock-card-detail')).toHaveLength(0);
      const map = findOne(root, 'mock-map-home');
      const intent = map.props.detailDirectionsIntent as { generation: number; cardId: string };
      expect(intent).toMatchObject({ generation: 1, cardId });
      const take = map.props.takeDetailDirections as (generation: number) => string | null;
      expect(take(1)).toBe(cardId);
      expect(take(1)).toBeNull();
      expect(controller.invalidate).not.toHaveBeenCalled();
      (findOne(root, 'mock-bottom-navigation').props.onSelect as (route: string) => void)(
        'archive',
      );
      root = renderRoot();
      expect(findOne(root, 'mock-archive').props.controller).toBe(controller);
      start(cardId);
      expect(findElements(renderRoot(), 'mock-map-home')).toHaveLength(0);
    },
  );

  it('a new principal cannot rebind an archive detail callback captured from the previous owner', () => {
    const cardId = '10000000-0000-4000-8000-000000000149';
    let epoch = 1;
    homeHarness.auth = {
      state: { phase: 'authenticated' },
      savedPlaceRuntimeActive: true,
      currentSavedPlacePrincipalEpoch: () => epoch,
    };
    let root = renderRoot();
    (findOne(root, 'mock-bottom-navigation').props.onSelect as (route: string) => void)('archive');
    root = renderRoot();
    (findOne(root, 'mock-archive').props.onOpenCardDetail as (intent: object) => void)({ cardId });
    const callback = findOne(renderRoot(), 'mock-card-detail').props.onStartDirections as (
      id: string,
    ) => void;
    epoch = 2;
    homeHarness.auth.savedPlacePrincipalEpoch = 2;
    renderRoot();
    callback(cardId);
    expect(findElements(renderRoot(), 'mock-map-home')).toHaveLength(0);
  });
  it('passes the Auth-owned walking-route request through the saved-place map port', () => {
    const map = findOne(renderRoot(), 'mock-map-home');
    expect(
      (map.props.savedPlacePort as { requestWalkingRoute?: unknown }).requestWalkingRoute,
    ).toBe(nativeWalkingRouteRequest);
    expect(
      (map.props.savedPlacePort as { walkingRoutePermission?: unknown }).walkingRoutePermission,
    ).toBe(walkingRoutePermission);
  });

  it.each(['QUEUED', 'PROCESSING', 'READY', 'FAILED', 'NO_CANDIDATE', 'POLLING_EXHAUSTED'] as const)(
    'replaces the map-home selection banner with the pet for %s when the pet build flag is on',
    (status) => {
      process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED = '1';
      process.env.EXPO_PUBLIC_PINPOP_PET_ENABLED = '1';
      homeHarness.auth = { state: { phase: 'authenticated' } };
      const jobStatus = status === 'POLLING_EXHAUSTED' ? 'PROCESSING' : status;
      const job = notificationJob({ status: jobStatus });
      const item = notificationItem({ kind: jobStatus === 'QUEUED' ? 'PROCESSING' : jobStatus });
      if (status === 'POLLING_EXHAUSTED') extractionHarness.pollingExhaustedJobIds.add(job.jobId);
      const processing = status === 'QUEUED' || status === 'PROCESSING';
      extractionHarness.items = [job];
      extractionHarness.notificationItems = [item];
      extractionHarness.summary = {
        schemaVersion: 'native-extraction-notification-summary.v1',
        processingCount: processing ? 1 : 0,
        readyCount: status === 'READY' ? 1 : 0,
        attentionCount: !processing && status !== 'READY' ? 1 : 0,
        unreadCount: 1,
        highlight: item,
      };
      const root = renderRoot();
      expect(findElements(root, 'mock-pressable').filter((node) => node.props.testID === 'extraction-selection-banner')).toHaveLength(0);
      const pet = findOne(root, 'mock-pet-host');
      const actionable = status === 'READY' || status === 'NO_CANDIDATE';
      // The entry card is keyed by the highlight's own notification revision (R5), not by the unread count.
      expect(pet.props.entryPending).toEqual(actionable ? { count: 1, revision: `${job.jobId}:2`, candidate: status === 'READY' } : null);
      if (actionable) {
        const next = { ...item, notificationRevision: 3 as const };
        extractionHarness.notificationItems = [next];
        extractionHarness.items = [{ ...job, notificationRevision: 3 as const }];
        extractionHarness.summary = { ...extractionHarness.summary, highlight: next };
        expect((findOne(renderRoot(), 'mock-pet-host').props.entryPending as { revision: string }).revision).toBe(`${job.jobId}:3`);
      }
      expect((pet.props.extractionRows as readonly { jobId: string }[]).map((row) => row.jobId)).toEqual([job.jobId]);
      expect(extractionHarness.openNotification).not.toHaveBeenCalled();
      expect(extractionHarness.openResolvedJob).not.toHaveBeenCalled();
      expect(extractionHarness.dismiss).not.toHaveBeenCalled();
      expect(extractionHarness.retry).not.toHaveBeenCalled();
    },
  );

  it('does not mount the pet host when the pet build flag is off', () => {
    homeHarness.auth = { state: { phase: 'authenticated' } };
    expect(findElements(renderRoot(), 'mock-pet-host')).toHaveLength(0);
  });

  it('keeps the pet eligible on root tabs and hides it under a sub screen or a covering page', () => {
    process.env.EXPO_PUBLIC_PINPOP_PET_ENABLED = '1';
    process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED = '1';
    process.env.EXPO_PUBLIC_PINPOP_SAVED_PLACE_COURSES_ENABLED = '1';
    process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED = '1';
    homeHarness.auth = { state: { phase: 'authenticated' }, savedPlaceRuntimeActive: true,
      currentSavedPlacePrincipalEpoch: () => 1, currentMyHomePrincipalEpoch: () => 7 };
    const eligible = (tree: unknown) => findOne(tree, 'mock-pet-host').props.eligible;
    let root = renderRoot();
    expect(eligible(root)).toBe(true);
    const select = findOne(root, 'mock-bottom-navigation').props.onSelect as (route: string) => void;
    for (const route of ['archive', 'queue', 'me']) {
      select(route);
      expect(eligible(renderRoot())).toBe(true);
    }
    select('archive');
    root = renderRoot();
    (findOne(root, 'mock-archive').props.onOpenCardDetail as (intent: object) => void)({
      cardId: '10000000-0000-4000-8000-000000000149',
    });
    root = renderRoot();
    expect(findElements(root, 'mock-card-detail')).toHaveLength(1);
    expect(eligible(root)).toBe(false);
    select('map');
    root = renderRoot();
    expect(eligible(root)).toBe(true);
    (findOne(root, 'mock-extraction-bell').props.onOpen as () => void)();
    root = renderRoot();
    expect(findElements(root, 'mock-notification-screen')).toHaveLength(1);
    expect(eligible(root)).toBe(false);
  });

  it('hides the pet while a My Room visit detail page is pushed and brings it back on close', () => {
    process.env.EXPO_PUBLIC_PINPOP_PET_ENABLED = '1';
    process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED = '1';
    homeHarness.auth = { state: { phase: 'authenticated' }, savedPlaceRuntimeActive: true,
      currentSavedPlacePrincipalEpoch: () => 1, currentMyHomePrincipalEpoch: () => 7 };
    const eligible = (tree: unknown) => findOne(tree, 'mock-pet-host').props.eligible;
    let root = renderRoot();
    (findOne(root, 'mock-bottom-navigation').props.onSelect as (route: string) => void)('me');
    root = renderRoot();
    expect(eligible(root)).toBe(true);
    (findOne(root, 'mock-my-home').props.onOpenVisit as (id: string) => void)('10000000-0000-4000-8000-000000000149');
    root = renderRoot();
    expect(findElements(root, 'mock-card-detail')).toHaveLength(1);
    expect(eligible(root)).toBe(false);
    (findOne(root, 'mock-card-detail').props.onClose as () => void)();
    expect(eligible(renderRoot())).toBe(true);
  });

  it('opens the settings menu that hosts the share guide from the empty-library card when the guide is unsupported', () => {
    process.env.EXPO_PUBLIC_PINPOP_PET_ENABLED = '1';
    homeHarness.auth = { state: { phase: 'authenticated' } };
    const root = renderRoot();
    expect(findElements(root, 'mock-my-home-settings')).toHaveLength(0);
    (findOne(root, 'mock-pet-host').props.onOpenShareGuide as () => void)();
    expect(findElements(renderRoot(), 'mock-my-home-settings')).toHaveLength(1);
  });

  it('hands a pet schedule seed to the queue for its owner only and relays the queue results', () => {
    process.env.EXPO_PUBLIC_PINPOP_PET_ENABLED = '1';
    process.env.EXPO_PUBLIC_PINPOP_SAVED_PLACE_COURSES_ENABLED = '1';
    homeHarness.auth = { state: { phase: 'authenticated' }, savedPlaceRuntimeActive: true,
      currentSavedPlacePrincipalEpoch: () => 1 };
    const seed = { kind: 'COURSE_FROM_PLACES', key: 'pet-1', places: [{ cardId: 'a', displayName: 'A', address: null }] };
    let root = renderRoot();
    expect(findOne(root, 'mock-execution-queue').props).toMatchObject({ visible: false, petSeed: null });
    (findOne(root, 'mock-pet-host').props.onScheduleSeed as (value: typeof seed) => void)(seed);
    root = renderRoot();
    const queue = findOne(root, 'mock-execution-queue');
    expect(queue.props.visible).toBe(true);
    expect(queue.props.petSeed).toBe(seed);
    (queue.props.onPetSeedResult as (key: string, status: string) => void)('pet-1', 'applied');
    expect(findOne(renderRoot(), 'mock-pet-host').props.seedEvent).toBeNull();
    (queue.props.onPetSeedResult as (key: string, status: string) => void)('pet-1', 'busy');
    expect(findOne(renderRoot(), 'mock-pet-host').props.seedEvent).toEqual({ key: 'pet-1', status: 'busy' });
    (queue.props.onPetScheduleCreated as (key: string) => void)('pet-1');
    expect(findOne(renderRoot(), 'mock-pet-host').props.seedEvent).toEqual({ key: 'pet-1', status: 'created' });
    homeHarness.auth.notificationPrincipalEpoch = 8;
    root = renderRoot();
    expect(findOne(root, 'mock-execution-queue').props.petSeed).toBeNull();
    expect(findOne(root, 'mock-pet-host').props.ownerKey).toBe('8');
  });

  it('hands the new-place recommendation seed to the queue only with the day mode rule, and never asks for a recommendation itself', async () => {
    const { askPetAi, preparePetQuestion } = await import('../features/pet-companion/model/pet-ai');
    process.env.EXPO_PUBLIC_PINPOP_PET_ENABLED = '1';
    process.env.EXPO_PUBLIC_PINPOP_SAVED_PLACE_COURSES_ENABLED = '1';
    process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED = '1';
    const id = '0f8fad5b-d9cb-469f-a165-70867728950e';
    const question = '해운대 맛집 추천해줘';
    // Recorded pet-intent-v2 200 body (pet-ai-recommend-handoff API contract): "해운대" is the span 0..3.
    const recorded = {
      schemaVersion: 'pet-interpretation.v1', policyVersion: 'pet-intent-v2', requestId: id, kstDate: '2026-11-22',
      outcome: 'UNDERSTOOD', intent: 'RECOMMEND_NEW',
      slots: { time: null, category: 'FOOD', region: { kind: 'SPAN', start: 0, end: 3 }, period: null, visit: null },
      charge: { status: 'CHARGED', amount: 10 }, balance: 118, used: 4, dailyLimit: 10,
    };
    const requestPet = vi.fn(async () => ({ kind: 'response', status: 200, bytes: new TextEncoder().encode(JSON.stringify(recorded)) }));
    const requestDayRecommendation = vi.fn(async () => ({ kind: 'unavailable' as const }));
    queueHarness.dayRecommendation = null;
    homeHarness.auth = { state: { phase: 'authenticated' }, savedPlaceRuntimeActive: true, savedPlaceLibraryAuthMode: 'authenticated',
      currentSavedPlacePrincipalEpoch: () => 1, currentMyHomePrincipalEpoch: () => 7, requestPet,
      createSavedPlaceLibraryIdempotencyKey: async () => id, openCurrentPrivacyPolicy: async () => 'opened' as const };
    // R4: the real day mode rule says no here (no Naver profile), so the pet falls back instead of seeding.
    homeHarness.auth = { ...homeHarness.auth, requestDayRecommendation };
    expect(findOne(renderRoot(), 'mock-pet-host').props.recommendationHandoff).toBe(false);
    // App passes its auth to the queue's own day mode rule and forwards the answer as is.
    const seen: unknown[] = [];
    queueHarness.dayRecommendation = (auth) => { seen.push(auth); return true; };
    let root = renderRoot();
    expect(findOne(root, 'mock-pet-host').props.recommendationHandoff).toBe(true);
    expect(seen.at(-1)).toMatchObject({ requestDayRecommendation, requestPet });
    // D11: without the courses build gate the queue tab is a placeholder, so the pet must fall back even in day mode.
    process.env.EXPO_PUBLIC_PINPOP_SAVED_PLACE_COURSES_ENABLED = '0';
    expect(findOne(renderRoot(), 'mock-pet-host').props.recommendationHandoff).toBe(false);
    process.env.EXPO_PUBLIC_PINPOP_SAVED_PLACE_COURSES_ENABLED = '1';
    root = renderRoot();
    expect(findOne(root, 'mock-pet-host').props.recommendationHandoff).toBe(true);
    const ai = findOne(root, 'mock-pet-host').props.ai as import('../features/pet-companion').PetAiPort;
    const result = await askPetAi(ai, (await preparePetQuestion(ai, question))!, new AbortController().signal);
    expect(requestPet).toHaveBeenCalledWith(
      { method: 'POST', path: '/api/v1/pet/interpretations', body: JSON.stringify({ requestId: id, text: question }) }, expect.anything(), 7);
    expect(result).toMatchObject({ kind: 'answer', answer: { kind: 'understood', intent: 'RECOMMEND_NEW', interpretation: { policyVersion: 'pet-intent-v2' } } });
    const seed = { kind: 'PLACE_QUERY', key: 'pet-new', query: question, region: '해운대', plannedForDate: null };
    (findOne(root, 'mock-pet-host').props.onScheduleSeed as (value: typeof seed) => void)(seed);
    root = renderRoot();
    const queue = findOne(root, 'mock-execution-queue');
    expect(queue.props.visible).toBe(true);
    expect(queue.props.petSeed).toBe(seed);
    expect(requestDayRecommendation).not.toHaveBeenCalled();
    queueHarness.dayRecommendation = null;
  });

  it('gives the pet a paid-step port only for a signed-in owner with the My Home flag, and replays a recorded answer through it', async () => {
    const { askPetAi, preparePetQuestion } = await import('../features/pet-companion/model/pet-ai');
    process.env.EXPO_PUBLIC_PINPOP_PET_ENABLED = '1';
    const id = '0f8fad5b-d9cb-469f-a165-70867728950e';
    const question = '성수에 조용히 책 읽을 북카페 있어?';
    // Recorded `POST /api/v1/pet/interpretations` 200 body (squirrel-pet-ai-questions API contract).
    const recorded = {
      schemaVersion: 'pet-interpretation.v1', policyVersion: 'pet-intent-v1', requestId: id, kstDate: '2026-11-21',
      outcome: 'UNDERSTOOD', intent: 'SEARCH_LIBRARY',
      slots: { time: null, category: 'CAFE', region: { kind: 'SPAN', start: 0, end: 2 }, period: null, visit: null },
      charge: { status: 'CHARGED', amount: 10 }, balance: 118, used: 4, dailyLimit: 10,
    };
    const requestPet = vi.fn(async () => ({ kind: 'response', status: 200, bytes: new TextEncoder().encode(JSON.stringify(recorded)) }));
    const openCurrentPrivacyPolicy = vi.fn(async () => 'opened' as const);
    homeHarness.auth = { state: { phase: 'authenticated' }, savedPlaceRuntimeActive: true, savedPlaceLibraryAuthMode: 'authenticated',
      currentSavedPlacePrincipalEpoch: () => 1, currentMyHomePrincipalEpoch: () => 7, requestPet,
      createSavedPlaceLibraryIdempotencyKey: async () => id, openCurrentPrivacyPolicy };
    // R1: the My Home client flag is off, so no paid surface.
    expect(findOne(renderRoot(), 'mock-pet-host').props.ai).toBeNull();
    process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED = '1';
    const ai = findOne(renderRoot(), 'mock-pet-host').props.ai as import('../features/pet-companion').PetAiPort;
    expect(ai.owner).toBe(7);
    // pet-ai-gemini-notice R5: the policy link reaches auth with the same owner epoch and sends no pet request.
    expect(await ai.openPrivacyPolicy()).toBe('opened');
    expect(openCurrentPrivacyPolicy).toHaveBeenCalledWith(7);
    expect(requestPet).not.toHaveBeenCalled();
    const pending = await preparePetQuestion(ai, question);
    const result = await askPetAi(ai, pending!, new AbortController().signal);
    expect(requestPet).toHaveBeenCalledWith(
      { method: 'POST', path: '/api/v1/pet/interpretations', body: JSON.stringify({ requestId: id, text: question }) }, expect.anything(), 7);
    expect(result).toMatchObject({ kind: 'answer', answer: { kind: 'understood', intent: 'SEARCH_LIBRARY', slots: { category: 'CAFE' } } });
    homeHarness.auth = { ...homeHarness.auth, savedPlaceLibraryAuthMode: 'login' };
    expect(findOne(renderRoot(), 'mock-pet-host').props.ai).toBeNull();
  });

  it.each(
    (
      ['QUEUED', 'PROCESSING', 'READY', 'FAILED', 'NO_CANDIDATE', 'POLLING_EXHAUSTED'] as const
    ).flatMap((status) => ['0', '1'].map((flag) => ({ status, flag }))),
  )(
    'preserves the legacy actionable entry for $status with async flag $flag',
    ({ status, flag }) => {
      process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED = flag;
      homeHarness.auth = { state: { phase: 'authenticated' } };
      const jobStatus = status === 'POLLING_EXHAUSTED' ? 'PROCESSING' : status;
      const job = notificationJob({ status: jobStatus });
      const item = notificationItem({
        kind: jobStatus === 'QUEUED' ? 'PROCESSING' : jobStatus,
      });
      const processing = status === 'QUEUED' || status === 'PROCESSING';
      extractionHarness.items = [job];
      extractionHarness.notificationItems = [item];
      extractionHarness.summary = {
        schemaVersion: 'native-extraction-notification-summary.v1',
        processingCount: processing ? 1 : 0,
        readyCount: status === 'READY' ? 1 : 0,
        attentionCount: !processing && status !== 'READY' ? 1 : 0,
        unreadCount: 1,
        highlight: item,
      };
      if (status === 'POLLING_EXHAUSTED') extractionHarness.pollingExhaustedJobIds.add(job.jobId);

      let root = renderRoot();
      const selectionBanners = (tree: unknown) => findElements(tree, 'mock-pressable')
        .filter(node => node.props.testID === 'extraction-selection-banner');
      const actionable = status === 'READY' || status === 'NO_CANDIDATE';
      expect(selectionBanners(root)).toHaveLength(actionable && flag === '1' ? 1 : 0);
      expect(findElements(root, 'mock-extraction-home-feed')).toHaveLength(0);
      expect(findElements(root, 'mock-notification-screen')).toHaveLength(0);
      expect(findOne(root, 'mock-place-candidate-selection').props.active).toBe(false);
      expect(extractionHarness.openNotification).not.toHaveBeenCalled();
      expect(extractionHarness.openResolvedJob).not.toHaveBeenCalled();
      expect(extractionHarness.closeResult).not.toHaveBeenCalled();
      expect(extractionHarness.dismiss).not.toHaveBeenCalled();
      expect(extractionHarness.retry).not.toHaveBeenCalled();
      const map = findOne(root, 'mock-map-home');
      const mapEntryEpoch = map.props.mapEntryEpoch;
      const locationUsage = map.props.locationUsage;
      const locationOwner = (map.props.locationEntry as { owner: unknown }).owner;
      if (flag === '0') {
        expect(findElements(root, 'mock-extraction-bell')).toHaveLength(0);
        return;
      }
      const bell = findOne(root, 'mock-extraction-bell');
      expect(bell.props.unreadCount).toBe(1);
      (bell.props.onOpen as () => void)();
      root = renderRoot();
      const inbox = findOne(root, 'mock-notification-screen');
      expect(selectionBanners(root)).toHaveLength(0);
      expect((inbox.props.queue as { notificationSummary: unknown }).notificationSummary).toBe(
        extractionHarness.summary,
      );
      expect(findOne(root, 'mock-map-home').props.mapEntryEpoch).toBe(mapEntryEpoch);
      (inbox.props.onClose as () => void)();
      root = renderRoot();
      expect(findElements(root, 'mock-notification-screen')).toHaveLength(0);
      expect(findElements(root, 'mock-extraction-home-feed')).toHaveLength(0);
      const restoredMap = findOne(root, 'mock-map-home');
      if (actionable) {
        const banner = selectionBanners(root)[0]!;
        expect(banner.props.accessibilityLabel).toBe(status === 'NO_CANDIDATE'
          ? '장소를 직접 찾아 저장하세요'
          : '장소 후보를 선택하고 저장하세요');
        (banner.props.onPress as () => void)();
        expect(extractionHarness.openResolvedJob).toHaveBeenCalledExactlyOnceWith(job.jobId);
        extractionHarness.notificationItems = [{ ...item, unread: false }];
        expect(selectionBanners(renderRoot())).toHaveLength(0);
      }
      expect(restoredMap.props.active).toBe(true);
      expect(restoredMap.props.locationUsage).toBe(locationUsage);
      expect((restoredMap.props.locationEntry as { owner: unknown }).owner).toBe(locationOwner);
      expect(findOne(root, 'mock-bottom-navigation').props.selectedRoute).toBe('map');
    },
  );

  it('recovers an inbox result through the existing candidate flow and saves back to the archive', () => {
    process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED = '1';
    let root = renderRoot();
    const bell = findOne(root, 'mock-extraction-bell');
    (bell.props.onOpen as () => void)();
    root = renderRoot();
    const inbox = findOne(root, 'mock-notification-screen');
    (inbox.props.queue as { openNotification(id: string): void }).openNotification('job-ready');
    expect(extractionHarness.openNotification).toHaveBeenCalledExactlyOnceWith('job-ready');
    expect(extractionHarness.onResultReady).toBeTypeOf('function');
    const candidate = findOne(root, 'mock-place-candidate-selection');
    const openPreparedResult = vi.fn(() => (candidate.props.onRequestStarted as () => void)());
    (candidate.props.ref as { current: unknown }).current = {
      openPreparedResult,
      abortAndClear: vi.fn(),
    };
    extractionHarness.onResultReady!(readyExtractionSelection, vi.fn());
    root = renderRoot();
    expect(findOne(root, 'mock-place-candidate-selection').props.active).toBe(true);
    expect(findElements(root, 'mock-notification-screen')).toHaveLength(0);
    expect(openPreparedResult).toHaveBeenCalledExactlyOnceWith(
      readyExtractionSelection,
      expect.any(Function),
    );
    (findOne(root, 'mock-place-candidate-selection').props.onSaveCompleted as () => void)();
    root = renderRoot();
    expect(findElements(root, 'mock-notification-screen')).toHaveLength(0);
    expect(findElements(root, 'mock-archive')).toHaveLength(1);
  });

  it('opens map notifications and returns to the headerless archive through the existing tab', () => {
    process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED = '1';
    let root = renderRoot();
    const bell = findOne(
      findOne(root, 'mock-map-home').props.headerTrailing,
      'mock-extraction-bell',
    );
    (bell.props.onOpen as () => void)();
    root = renderRoot();
    expect(findElements(root, 'mock-map-home')).toHaveLength(1);
    expect(findOne(root, 'mock-map-home').props.active).toBe(false);
    expect(findElements(root, 'mock-notification-screen')).toHaveLength(1);
    expect(findOne(root, 'mock-bottom-navigation').props.secondaryActive).toBe(true);
    (findOne(root, 'mock-bottom-navigation').props.onSelect as (route: string) => void)('archive');
    root = renderRoot();
    expect(findElements(root, 'mock-notification-screen')).toHaveLength(0);
    expect(findOne(root, 'mock-archive').props.headerTrailing).toBeUndefined();
    expect(findOne(root, 'mock-archive').props.visible).toBe(true);
  });

  it.each(['map', 'inbox'] as const)(
    'routes a resolved push from %s directly to the existing result flow',
    (entry) => {
      process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED = '1';
      let root = renderRoot();
      if (entry === 'inbox') {
        const bell = findOne(
          findOne(root, 'mock-map-home').props.headerTrailing,
          'mock-extraction-bell',
        );
        (bell.props.onOpen as () => void)();
        root = renderRoot();
      }
      extractionHarness.notificationOptions!.onResolved('push-job');
      expect(extractionHarness.notificationOptions).toMatchObject({
        principalEpoch: 7,
        bindingEpoch: 12,
      });
      root = renderRoot();
      expect(findElements(root, 'mock-notification-screen')).toHaveLength(
        entry === 'inbox' ? 1 : 0,
      );
      expect(extractionHarness.openResolvedJob).toHaveBeenCalledWith(
        'push-job',
        expect.any(Function),
      );
      const candidate = findOne(root, 'mock-place-candidate-selection');
      const openPreparedResult = vi.fn(() => (candidate.props.onRequestStarted as () => void)());
      (candidate.props.ref as { current: unknown }).current = { openPreparedResult };
      extractionHarness.onResultReady!(readyExtractionSelection, vi.fn());
      root = renderRoot();
      expect(findOne(root, 'mock-place-candidate-selection').props.active).toBe(true);
      expect(findElements(root, 'mock-notification-screen')).toHaveLength(0);
      expect(openPreparedResult).toHaveBeenCalledExactlyOnceWith(
        readyExtractionSelection,
        expect.any(Function),
      );
    },
  );

  it('hands an async result directly to the existing candidate screen and returns to the queue on close', () => {
    process.env.EXPO_PUBLIC_PINPOP_SAVED_PLACE_COURSES_ENABLED = '1';
    let root = renderRoot();
    (findOne(root, 'mock-bottom-navigation').props.onSelect as (route: string) => void)('queue');
    root = renderRoot();
    expect(findElements(root, 'mock-execution-queue')).toHaveLength(1);
    const candidate = findOne(root, 'mock-place-candidate-selection');
    const openPreparedResult = vi.fn(() => (candidate.props.onRequestStarted as () => void)());
    (candidate.props.ref as { current: unknown }).current = { openPreparedResult };

    extractionHarness.onResultReady!(readyExtractionSelection, vi.fn());
    root = renderRoot();
    expect(openPreparedResult).toHaveBeenCalledExactlyOnceWith(
      readyExtractionSelection,
      expect.any(Function),
    );
    expect(findOne(root, 'mock-place-candidate-selection').props.active).toBe(true);

    (findOne(root, 'mock-place-candidate-selection').props.onReturnToPrimary as () => void)();
    root = renderRoot();
    expect(findOne(root, 'mock-place-candidate-selection').props.active).toBe(false);
    expect(findElements(root, 'mock-execution-queue')).toHaveLength(1);
    expect(openPreparedResult).toHaveBeenCalledOnce();
  });

  it('hides navigation for the whole place sheet and retains map entry across share return', () => {
    let root = renderRoot();
    expect(findElements(root, 'mock-map-home')).toHaveLength(1);
    expect(findElements(root, 'mock-bottom-navigation')).toHaveLength(1);

    nativeMentorDemoMapSession.openCandidate(TEST_PIN);
    root = renderRoot();
    expect(findElements(root, 'mock-mentor-candidate')).toHaveLength(0);
    const map = findOne(root, 'mock-map-home');
    const entry = map.props.mapEntryEpoch;
    (map.props.onSheetOpenChange as (open: boolean) => void)(true);
    root = renderRoot();
    expect(findOne(root, 'mock-map-home').props.active).toBe(true);
    expect(findOne(root, 'mock-map-home').props.mapEntryEpoch).toBe(entry);
    expect(findElements(root, 'mock-bottom-navigation')).toHaveLength(0);
    (findOne(root, 'mock-map-home').props.onSheetOpenChange as (open: boolean) => void)(false);
    root = renderRoot();
    expect(findElements(root, 'mock-bottom-navigation')).toHaveLength(1);

    const controller = hooks.shareController!;
    const lease = controller.beginMatchingWarm();
    expect(lease).not.toBeNull();
    expect(
      controller.publishOutcome(lease!, {
        kind: 'ACCEPTED_URL',
        url: 'https://www.instagram.com/p/pinpop_share_fixture_01/',
      }),
    ).toBe(true);
    expect(nativeMentorDemoMapSession.getSnapshot().selection.kind).toBe('candidate');

    root = renderRoot();
    expect(findElements(root, 'mock-mentor-candidate')).toHaveLength(0);
    const preview = findOne(root, 'mock-url-preview');
    (preview.props.onClose as () => void)();

    root = renderRoot();
    expect(findElements(root, 'mock-url-preview')).toHaveLength(0);
    expect(findElements(root, 'mock-map-home')).toHaveLength(1);
    expect(findElements(root, 'mock-mentor-candidate')).toHaveLength(0);
    expect(nativeMentorDemoMapSession.getSnapshot().selection.kind).toBe('candidate');
  });
  it('connects the approved home read port, visits and owner-fenced public detail while preserving the home screen', async () => {
    process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED = '1';
    let epoch = 1;
    const recent = {
      kind: 'success',
      value: {
        schemaVersion: 'pinpop-saved-place-recent-visits.v1',
        totalVisitCount: 11,
        visits: [],
      },
    };
    const requestSavedPlaceRecentVisits = vi.fn(async () => recent);
    homeHarness.auth = {
      state: { phase: 'authenticated' },
      savedPlaceRuntimeActive: true,
      currentSavedPlacePrincipalEpoch: () => epoch,
      currentMyHomePrincipalEpoch: () => 7,
      requestSavedPlaceRecentVisits,
    };
    let root = renderRoot();
    (findOne(root, 'mock-bottom-navigation').props.onSelect as (route: string) => void)('me');
    root = renderRoot();
    const home = findOne(root, 'mock-my-home');
    const controller = homeHarness.controllers.at(-1)!;
    const signal = new AbortController().signal;
    await expect(controller.port.readRecentVisits(signal)).resolves.toEqual(recent);
    expect(requestSavedPlaceRecentVisits).toHaveBeenCalledExactlyOnceWith(signal);
    (home.props.onOpenVisit as (card: string) => void)('card-one');
    root = renderRoot();
    let detail = findOne(root, 'mock-card-detail');
    expect(detail.props).toMatchObject({ cardId: 'card-one', initialPrincipalEpoch: 1 });
    expect(findOne(root, 'mock-my-home').props.active).toBe(false);
    (detail.props.onVisitChanged as () => void)();
    expect(controller.refreshActivity).toHaveBeenCalledExactlyOnceWith(true);
    expect(controller.refresh).toHaveBeenCalledExactlyOnceWith(false);
    (detail.props.onClose as () => void)();
    root = renderRoot();
    expect(findElements(root, 'mock-card-detail')).toHaveLength(0);
    expect(findOne(root, 'mock-my-home').props.active).toBe(true);
    epoch = 2;
    (home.props.onOpenVisit as (card: string) => void)('stale-owner-card');
    expect(findElements(renderRoot(), 'mock-card-detail')).toHaveLength(0);
    homeHarness.auth.savedPlacePrincipalEpoch = 2;
    root = renderRoot();
    (findOne(root, 'mock-my-home').props.onOpenVisit as (card: string) => void)('new-owner-card');
    root = renderRoot();
    detail = findOne(root, 'mock-card-detail');
    expect(detail.props.initialPrincipalEpoch).toBe(2);
    homeHarness.auth.savedPlacePrincipalEpoch = 3;
    expect(findElements(renderRoot(), 'mock-card-detail')).toHaveLength(0);
  });
  it('refreshes retained visit projections after removal or save/restore, never after a stale removal', async () => {
    process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED = '1';
    let owner = 7;
    let finish!: (result: { kind: string }) => void;
    const requestSavedPlaceLibraryRemoval = vi.fn(async () => ({ kind: 'success' }));
    homeHarness.auth = {
      state: { phase: 'authenticated' },
      savedPlaceRuntimeActive: true,
      currentMyHomePrincipalEpoch: () => owner,
      requestSavedPlaceLibraryRemoval,
    };
    let root = renderRoot();
    (findOne(root, 'mock-bottom-navigation').props.onSelect as (route: string) => void)('archive');
    root = renderRoot();
    const archive = findOne(root, 'mock-archive').props.controller as {
      updatePort: ReturnType<typeof vi.fn>;
    };
    const port = archive.updatePort.mock.calls.at(-1)![0];
    const home = homeHarness.controllers.at(-1)!;
    await port.remove('card', 1, 'key', false, new AbortController().signal);
    expect(home.refreshActivity).toHaveBeenCalledExactlyOnceWith(true);
    requestSavedPlaceLibraryRemoval.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve;
        }),
    );
    const stale = port.remove('card', 1, 'key', false, new AbortController().signal);
    owner++;
    finish({ kind: 'success' });
    await stale;
    expect(home.refreshActivity).toHaveBeenCalledTimes(1);
    owner = 7;
    (findOne(root, 'mock-place-candidate-selection').props.onSaveCompleted as () => void)();
    renderRoot();
    expect(home.refreshActivity).toHaveBeenCalledTimes(2);
    expect(home.refresh).toHaveBeenCalledWith(false);
  });
});
vi.mock('../components/ui/floating-icon-button', () => ({
  FloatingIconButton: 'mock-floating-icon-button',
}));

// Cold authentication entry is exercised separately with real React effects.
vi.mock('./native-auth-entry', () => ({
  NativeAuthEntry: ({ children }: { children: unknown }) => children,
}));
