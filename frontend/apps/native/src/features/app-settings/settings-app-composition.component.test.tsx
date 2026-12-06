vi.mock('../../components/ui/feedback-motion', () => ({ FeedbackMotionProvider: ({ children }: any) => children }));
import { nativeAuthShowsBack } from '../auth/native-auth-back';
vi.mock('expo-image', () => ({ Image: 'Image' }));
const pageStackHarness = vi.hoisted(() => ({
  projections: [] as import('../../components/layout/page-navigation').PageStackProps[],
  notificationPort: { requestBack: vi.fn(), setPolicy: vi.fn(() => () => undefined) },
}));
vi.mock('../../app/native-page-stack', async () => {
  const { createElement, Fragment } = await import('react');
  return {
    NativePageStack: (props: import('../../components/layout/page-navigation').PageStackProps) => {
      pageStackHarness.projections.push(props);
      return createElement(
        Fragment,
        null,
        props.pages.map((page) =>
          createElement(
            Fragment,
            { key: page.id },
            page.render(
              page.id === 'notifications' ? pageStackHarness.notificationPort : undefined,
            ),
          ),
        ),
      );
    },
  };
});
import type { MentorDemoMapPinPresentation } from '@pinpop/shared';
import type { AnyExtractionJobSelection } from '@pinpop/shared/extraction-job';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import type { SharePreviewController } from '../share-intent/share-preview-controller';
import { nativeMentorDemoMapSession } from '../../app/mentor-demo-map-session';
import { readyExtractionSelection } from '../extraction-jobs/extraction-job.test-fixtures';
import { FloatingIconButton } from '../../components/ui/floating-icon-button';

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
    useMemo: hooks.useMemo,
    useState: hooks.useState,
    useSyncExternalStore: (_: unknown, snapshot: () => unknown) => snapshot(),
  };
});

vi.mock('react-native', () => ({
  AccessibilityInfo: { setAccessibilityFocus: vi.fn() },
  BackHandler: {
    addEventListener: vi.fn(() => ({ remove: vi.fn() })),
  },
  AppState: { currentState: 'active' },
  InteractionManager: {
    runAfterInteractions: (task: () => void) => {
      settingsHarness.interactions.push(task);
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
  useSafeAreaInsets: () => ({ bottom: 0, left: 0, right: 0, top: 59 }),
}));

vi.mock('@pinpop/design-system/native', () => ({
  nativePlaceCandidateTokens: {},
  nativeLightTokens: {
    color: { borderSubtle: '#ddd', canvas: '#fff', surface: '#FFFDF8' },
    spacing: { lg: 24, md: 16, sm: 8 },
  },
}));
vi.mock('expo-crypto', () => ({
  randomUUID: () => '19500000-0000-4000-8000-000000000002',
}));

vi.mock('../../../global.css', () => ({}));
vi.mock('@tanstack/react-query', () => ({
  QueryClient: class MockQueryClient {},
  QueryClientProvider: 'mock-query-provider',
}));
vi.mock('../../app/app-error-boundary', () => ({ AppErrorBoundary: 'mock-error-boundary' }));
vi.mock('../../components/layout/bottom-navigation', () => ({
  BottomNavigation: 'mock-bottom-navigation',
}));
vi.mock('../../components/layout/use-software-keyboard-visible', () => ({
  useSoftwareKeyboardVisible: () => false,
}));
vi.mock('../../components/ui', () => ({
  Button: 'mock-button',
  Surface: 'mock-surface',
  Text: 'mock-text',
}));
vi.mock('../archive', () => ({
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
vi.mock('../my-home', async () => {
  const { createElement } = await import('react');
  return {
    NativeMyHomeFeature: (props: any) =>
      createElement('mock-my-home', props, props.navigationFooter),
    useNativeMyHomeMapAvatar: () => null,
    NativeMyHomeSettingsScreen: 'mock-home-settings',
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
  };
});
vi.mock('../saved-place-card-detail', () => ({
  SavedPlaceCardDetailFeature: 'mock-card-detail',
  SavedPlaceMapDetailPreview: 'mock-map-detail',
  NativeVisitRecordSession: class {
    dispose = vi.fn();
    updatePort = vi.fn();
    pause = vi.fn();
  },
}));
vi.mock('../auth', () => ({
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
vi.mock('../app-launch', () => ({
  AppLaunchPresentation: ({ children }: { children: unknown }) => children,
}));
vi.mock('../map', () => ({
  readNativeForegroundLocationPermission: settingsHarness.readLocation,
  readNativeLocationSettingsPermission: settingsHarness.readLocation,
  createNativeLocationNoticeBudget: () => ({ claim: vi.fn(() => true) }),
  MapHomeScreen: 'mock-map-home',
  MapValidationScreen: 'mock-map-validation',
}));
vi.mock('../execution-queue', () => ({
  ExecutionQueueScreen: 'mock-execution-queue',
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
vi.mock('../extraction-jobs', () => ({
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
vi.mock('../notifications', () => ({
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
vi.mock('../my-info', () => ({ MyInfoScreen: 'mock-my-info' }));
vi.mock('../announcements', () => ({
  AnnouncementsButton: 'mock-announcements-button',
  NativeAnnouncementsFeature: 'mock-announcements-screen',
  nativeAnnouncementsEnabled: () => process.env.EXPO_PUBLIC_PINPOP_ANNOUNCEMENTS_ENABLED === 'true',
  createInstalledAnnouncementConfirmationStore: () => ({}),
  createAutomaticAnnouncementSession: () => ({ mountStorage: () => () => undefined }),
}));
vi.mock('../../app/native-entry-announcements', () => ({ NativeEntryAnnouncements: () => null }));
vi.mock('../place-candidate-selection', () => ({
  MentorDemoPlaceCandidateScreen: 'mock-mentor-candidate',
  PlaceCandidateSelectionApp: 'mock-place-candidate-selection',
  PlaceCandidateTutorialPreview: 'mock-place-candidate-tutorial-preview',
}));
vi.mock('../share-tutorial', () => ({
  ShareTutorialReviewHarness: 'mock-share-tutorial-review',
  ShareTutorialScreen: 'mock-share-tutorial',
}));
vi.mock('../url-preview/url-preview-screen', () => ({
  UrlPreviewScreen: 'mock-url-preview',
}));
vi.mock('../share-intent/expo-sharing-port', () => ({
  consumeSharedPayloads: vi.fn(),
  expoSharingPort: {},
}));
vi.mock('../share-intent/share-entry', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../share-intent/share-entry')>();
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
  readPush: vi.fn(async () => 'authorized'),
  requestLocation: vi.fn(async () => undefined),
  interactions: [] as (() => void)[],
}));
vi.mock('./index', () => ({
  NativeAppSettingsScreen: 'mock-app-settings',
  createInstalledLocationUsageStore: () => settingsHarness.store,
  readInstalledPushPermission: settingsHarness.readPush,
  requestInstalledLocationPermission: settingsHarness.requestLocation,
}));
import { createNativeLocationUsageStore } from './location-usage-store';
import {
  createPermissionSettingsController,
  type PermissionSettingsPort,
} from './permission-settings-controller';
import * as native from 'react-native';
import App from '../../../App';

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
  pageStackHarness.projections = [];
  hooks.beginRender();
  return expand(App()) as TestElement;
}

describe('production App settings composition and return focus', () => {
  beforeEach(async () => {
    delete process.env.EXPO_PUBLIC_PINPOP_ANNOUNCEMENTS_ENABLED;
    delete process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED;
    delete process.env.EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED;
    delete process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED;
    homeHarness.auth = {};
    homeHarness.controllers = [];
    hooks.reset();
    vi.clearAllMocks();
    settingsHarness.interactions = [];
    settingsHarness.readLocation.mockResolvedValue('indeterminate');
    settingsHarness.readPush.mockResolvedValue('authorized');
    Object.assign(native.AppState, { currentState: 'active' });
    settingsHarness.store = createNativeLocationUsageStore({
      getItem: async () => null,
      setItem: async () => undefined,
    });
    await settingsHarness.store.initialize();
  });
  const goToMe = () => {
    const root = renderRoot();
    const nav = findOne(root, 'mock-bottom-navigation');
    (nav.props.onSelect as (route: string) => void)('me');
    return renderRoot();
  };
  it.each(['map', 'me'] as const)(
    'paints the announcement status inset and page with the same paper color from %s',
    (origin) => {
      process.env.EXPO_PUBLIC_PINPOP_ANNOUNCEMENTS_ENABLED = 'true';
      if (origin === 'me') {
        process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED = '1';
        homeHarness.auth = { state: { phase: 'authenticated' } };
      }
      const root = origin === 'me' ? goToMe() : renderRoot();
      const page = findOne(root, origin === 'me' ? 'mock-my-home' : 'mock-map-home');
      if (origin === 'me') (page.props.onOpenAnnouncements as () => void)();
      else (findOne(page.props.headerTrailing, 'mock-announcements-button').props.onOpen as () => void)();
      renderRoot();
      const opened = renderRoot();
      const screen = findOne(opened, 'mock-announcements-screen');
      const overlay = findElements(opened, 'mock-view').find((node) => node.props.children === screen)!;
      const flatten = (value: unknown) => Object.assign({}, ...[value].flat().filter(Boolean));
      expect(flatten(overlay.props.style)).toMatchObject({ backgroundColor: '#FFFDF8', paddingTop: 59 });
      expect(flatten(findOne(opened, 'mock-surface').props.style).backgroundColor).toBe('#FFFDF8');
      (screen.props.onClose as () => void)();
      renderRoot();
      expect(flatten(findOne(renderRoot(), 'mock-surface').props.style).backgroundColor).toBe('#fff');
    },
  );
  it.each(['map', 'me'] as const)(
    'extends the notification paper background through the status area from %s',
    (origin) => {
      process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED = '1';
      if (origin === 'me') {
        process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED = '1';
        homeHarness.auth = { state: { phase: 'authenticated' } };
      }
      const root = origin === 'me' ? goToMe() : renderRoot();
      const page = findOne(root, origin === 'me' ? 'mock-my-home' : 'mock-map-home');
      const bell = findOne(page.props.headerTrailing, 'mock-extraction-bell');
      (bell.props.onOpen as () => void)();
      renderRoot();
      const opened = renderRoot();
      const flatten = (value: unknown) => Object.assign({}, ...[value].flat().filter(Boolean));
      expect(flatten(findOne(opened, 'mock-surface').props.style).backgroundColor).toBe('#FFFDF8');
      const screen = findOne(opened, 'mock-notification-screen');
      expect(screen.props.navigation).toBe(pageStackHarness.notificationPort);
      const host = pageStackHarness.projections.find((stack) =>
        stack.pages.some((page) => page.id === 'notifications'),
      )!;
      expect(host.active).toBe(true);
      expect(host.pages.map((page) => page.id)).toEqual(['primary', 'notifications']);
      const overlay = findElements(opened, 'mock-view').find(
        (node) => node.props.children === screen,
      )!;
      expect(flatten(overlay.props.style)).toMatchObject({
        backgroundColor: '#FFFDF8',
        top: 0,
        bottom: 0,
      });
      (screen.props.onClose as () => void)();
      expect(
        (screen.props.queue as { closeResult: () => void }).closeResult,
      ).toHaveBeenCalledOnce();
      renderRoot();
      expect(
        pageStackHarness.projections.some((stack) =>
          stack.pages.some((page) => page.id === 'notifications'),
        ),
      ).toBe(false);
      expect(flatten(findOne(renderRoot(), 'mock-surface').props.style).backgroundColor).toBe(
        '#fff',
      );
    },
  );
  it.each(['map', 'me'] as const)(
    'paints permissions through the status inset from %s and restores the root on close',
    (origin) => {
      process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED = '1';
      homeHarness.auth = { state: { phase: 'authenticated' } };
      const root = origin === 'me' ? goToMe() : renderRoot();
      const page = findOne(root, origin === 'me' ? 'mock-my-home' : 'mock-map-home');
      if (origin === 'map') {
        (findOne(page.props.headerTrailing, FloatingIconButton).props.onPress as () => void)();
        renderRoot();
        (findOne(renderRoot(), 'mock-home-settings').props.onOpenSettings as () => void)();
      } else (page.props.onOpenSettings as () => void)();
      renderRoot();
      const opened = renderRoot();
      const screen = findOne(opened, 'mock-app-settings');
      const flatten = (value: unknown) => Object.assign({}, ...[value].flat().filter(Boolean));
      expect(flatten(findOne(opened, 'mock-surface').props.style).backgroundColor).toBe('#FFFDF8');
      const overlay = findElements(opened, 'mock-view').find((n) => n.props.children === screen)!;
      expect(flatten(overlay.props.style)).toMatchObject({
        backgroundColor: '#FFFDF8',
        paddingTop: 59,
      });
      (screen.props.onClose as () => void)();
      renderRoot();
      if (origin === 'map') {
        expect(flatten(findOne(renderRoot(), 'mock-surface').props.style).backgroundColor).toBe(
          '#FFFDF8',
        );
        (findOne(renderRoot(), 'mock-home-settings').props.onClose as () => void)();
        renderRoot();
      }
      expect(flatten(findOne(renderRoot(), 'mock-surface').props.style).backgroundColor).toBe(
        '#fff',
      );
    },
  );
  it('opens shared settings menu from the map gear and restores focus to that entry instead of GPS', async () => {
    let root = renderRoot();
    const map = findOne(root, 'mock-map-home');
    expect(map.props.topInset).toBe(59);
    const gear = findOne(map.props.headerTrailing, FloatingIconButton);
    const gearRef = gear.props.ref as { current: unknown };
    const locationRef = map.props.locationControlRef as { current: unknown };
    gearRef.current = { entry: 'map-settings' };
    locationRef.current = { entry: 'gps' };
    (gear.props.onPress as () => void)();
    renderRoot();
    root = renderRoot();
    expect(findOne(root, 'mock-map-home').props.active).toBe(false);
    expect(
      findElements(root, 'mock-view').find((node) => node.props.testID === 'primary-navigation')
        ?.props.pointerEvents,
    ).toBe('none');
    const screen = findOne(root, 'mock-home-settings');
    expect(settingsHarness.readLocation).not.toHaveBeenCalled();
    (screen.props.onClose as () => void)();
    renderRoot();
    root = renderRoot();
    expect(findElements(root, 'mock-home-settings')).toHaveLength(0);
    expect(findOne(root, 'mock-map-home').props.active).toBe(true);
    await vi.dynamicImportSettled();
    settingsHarness.interactions.splice(0).forEach((task) => task());
    expect(native.findNodeHandle).toHaveBeenLastCalledWith(gearRef.current);
  });
  it.each([false, true])(
    'always supplies the settings entry with my-home=%s, hides primary actions and restores CTA focus',
    async (enabled) => {
      if (enabled) {
        process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED = '1';
        homeHarness.auth = { state: { phase: 'authenticated' } };
      }
      const root = goToMe();
      const page = findOne(root, enabled ? 'mock-my-home' : 'mock-my-info');
      const ref = page.props.settingsEntryRef as { current: unknown };
      ref.current = { nativeCTA: true };
      (page.props.onOpenSettings as () => void)();
      let opened = renderRoot();
      opened = renderRoot();
      const screen = findOne(opened, 'mock-app-settings');
      if (enabled)
        expect(
          findElements(opened, 'mock-view').find(
            (node) => node.props.testID === 'primary-navigation',
          )?.props.pointerEvents,
        ).toBe('none');
      else expect(findElements(opened, 'mock-bottom-navigation')).toHaveLength(0);
      expect(screen.props).not.toHaveProperty('locationUsage');
      expect(screen.props.extraction).toMatchObject({ status: 'unavailable' });
      (screen.props.onClose as () => void)();
      renderRoot();
      const closed = renderRoot();
      expect(findElements(closed, 'mock-app-settings')).toHaveLength(0);
      expect(findElements(closed, 'mock-bottom-navigation')).toHaveLength(1);
      await vi.dynamicImportSettled();
      settingsHarness.interactions.splice(0).forEach((task) => task());
      expect(native.findNodeHandle).toHaveBeenCalledWith(ref.current);
      expect(native.AccessibilityInfo.setAccessibilityFocus).toHaveBeenCalledWith(1);
    },
  );
  it('keeps the map and saved-place public port active when only location is OFF and routes its location CTA to settings', async () => {
    await settingsHarness.store.setEnabled(false);
    let root = renderRoot();
    let map = findOne(root, 'mock-map-home');
    expect(map.props.active).toBe(true);
    expect(map.props.locationUsage).toBe(settingsHarness.store);
    (map.props.onOpenLocationSettings as () => void)();
    root = renderRoot();
    expect(findElements(root, 'mock-map-home')).toHaveLength(1);
    expect(findOne(root, 'mock-map-home').props.active).toBe(false);
    const screen = findOne(root, 'mock-app-settings');
    const port = screen.props.permissions as { readLocationPermission(): Promise<string> };
    expect(settingsHarness.readLocation).not.toHaveBeenCalled();
    await port.readLocationPermission();
    expect(settingsHarness.readLocation).toHaveBeenCalledOnce();
    (screen.props.onClose as () => void)();
    renderRoot();
    root = renderRoot();
    map = findOne(root, 'mock-map-home');
    expect(map.props.active).toBe(true);
    expect(settingsHarness.store.isEnabled()).toBe(false);
  });
  it('does not reset install OFF when the authenticated principal changes', async () => {
    await settingsHarness.store.setEnabled(false);
    goToMe();
    homeHarness.auth = { principalBindingEpoch: 100, state: { phase: 'authenticated' } };
    renderRoot();
    expect(findOne(renderRoot(), 'mock-my-info').props.onOpenSettings).toBeTypeOf('function');
    expect(settingsHarness.store.isEnabled()).toBe(false);
  });
  const flush = async () => {
    await vi.dynamicImportSettled();
    for (let i = 0; i < 15; i++) await Promise.resolve();
  };
  const finishFocus = () => settingsHarness.interactions.splice(0).forEach((task) => task());
  const openFrom = (origin: 'map' | 'me') => {
    const root = origin === 'me' ? goToMe() : renderRoot();
    const page = findOne(root, origin === 'me' ? 'mock-my-info' : 'mock-map-home');
    const ref = (origin === 'me' ? page.props.settingsEntryRef : page.props.locationControlRef) as {
      current: unknown;
    };
    ref.current = { origin };
    (origin === 'me'
      ? (page.props.onOpenSettings as () => void)
      : (page.props.onOpenLocationSettings as () => void))();
    renderRoot();
    return { ref, page, screen: findOne(renderRoot(), 'mock-app-settings') };
  };

  it('connects the actual App settings port to permission-only iOS requests', async () => {
    settingsHarness.readLocation.mockResolvedValue('requestable');
    const { screen } = openFrom('me');
    const controller = createPermissionSettingsController(screen.props.permissions as PermissionSettingsPort);
    controller.refresh(); await flush();
    expect(settingsHarness.requestLocation).not.toHaveBeenCalled();
    controller.openLocationSettings(); controller.openLocationSettings(); await flush();
    expect(settingsHarness.requestLocation).toHaveBeenCalledOnce();
    expect(native.Linking.openSettings).not.toHaveBeenCalled();
    expect(nativeWalkingRouteRequest).not.toHaveBeenCalled();
    controller.dispose();
  });

  it.each([
    ['map', 'none'],
    ['me', 'none'],
    ['map', 'location'],
    ['me', 'location'],
    ['map', 'notification'],
    ['me', 'notification'],
  ] as const)(
    'returns to %s and safely focuses after Settings changed=%s',
    async (origin, change) => {
      settingsHarness.readLocation.mockResolvedValue('granted');
      const { ref, page, screen } = openFrom(origin);
      const controller = createPermissionSettingsController(
        screen.props.permissions as PermissionSettingsPort,
      );
      const preference = settingsHarness.store.getSnapshot();
      controller.refresh();
      await flush();
      controller.openSettings();
      controller.openSettings();
      await flush();
      expect(native.Linking.openSettings).toHaveBeenCalledOnce();
      Object.assign(native.AppState, { currentState: 'background' });
      controller.setForeground(false);
      renderRoot();
      if (change === 'location')
        settingsHarness.readLocation.mockResolvedValue('denied-settings-required');
      if (change === 'notification') settingsHarness.readPush.mockResolvedValue('denied');
      Object.assign(native.AppState, { currentState: 'active' });
      controller.setForeground(true);
      await flush();
      expect(controller.getSnapshot()).toMatchObject({
        location: change === 'location' ? 'denied-settings-required' : 'granted',
        push: change === 'notification' ? 'denied' : 'authorized',
      });
      expect(settingsHarness.store.getSnapshot()).toBe(preference);
      (screen.props.onClose as () => void)();
      renderRoot();
      const closed = renderRoot();
      expect(findElements(closed, 'mock-app-settings')).toHaveLength(0);
      const returned = findOne(closed, origin === 'map' ? 'mock-map-home' : 'mock-my-info');
      if (origin === 'map') {
        expect(returned.props.active).toBe(true);
        expect(returned.props.mapEntryEpoch).toBe(page.props.mapEntryEpoch);
        expect((returned.props.locationEntry as any).epoch).toBe(
          (page.props.locationEntry as any).epoch,
        );
      }
      finishFocus();
      expect(native.findNodeHandle).toHaveBeenCalledExactlyOnceWith(ref.current);
      expect(native.AccessibilityInfo.setAccessibilityFocus).toHaveBeenCalledExactlyOnceWith(1);
      expect(nativeWalkingRouteRequest).not.toHaveBeenCalled();
      controller.dispose();
    },
  );

  it.each(['principal', 'route', 'reopen', 'unmount', 'background'] as const)(
    'does not focus a stale root target after %s',
    async (boundary) => {
      const { screen } = openFrom('me');
      (screen.props.onClose as () => void)();
      renderRoot();
      const closed = renderRoot();
      if (boundary === 'principal') homeHarness.auth = { principalBindingEpoch: 99 };
      if (boundary === 'route')
        (findOne(closed, 'mock-bottom-navigation').props.onSelect as (route: string) => void)(
          'map',
        );
      if (boundary === 'reopen')
        (findOne(closed, 'mock-my-info').props.onOpenSettings as () => void)();
      if (boundary === 'unmount') hooks.reset();
      else renderRoot();
      if (boundary === 'background') Object.assign(native.AppState, { currentState: 'background' });
      await flush();
      finishFocus();
      expect(native.AccessibilityInfo.setAccessibilityFocus).not.toHaveBeenCalled();
    },
  );

  it('keeps Back navigation completed when native accessibility focus throws', async () => {
    const { screen } = openFrom('me');
    vi.mocked(native.AccessibilityInfo.setAccessibilityFocus).mockImplementationOnce(() => {
      throw Error('detached');
    });
    (screen.props.onClose as () => void)();
    renderRoot();
    expect(findElements(renderRoot(), 'mock-app-settings')).toHaveLength(0);
    expect(() => finishFocus()).not.toThrow();
    expect(findOne(renderRoot(), 'mock-my-info')).toBeDefined();
    expect(native.Linking.openSettings).not.toHaveBeenCalled();
  });
});

// Cold authentication entry is exercised separately with real React effects.
vi.mock('../../app/native-auth-entry', () => ({
  NativeAuthEntry: ({ children }: { children: unknown }) => children,
}));
