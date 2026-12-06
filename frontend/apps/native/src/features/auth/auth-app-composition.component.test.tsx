import type { ExtractionHistoryPage, RecentExtractionHistoryItem } from '@pinpop/shared/extraction-job';
import type { MapDrawerHistory } from '../map/recent-places-drawer';
import type { PostExtractionHistorySession } from '../post-extraction-history';
import type { RetentionDestination } from '@pinpop/shared/retention-notification';
vi.mock('../../components/ui/feedback-motion', () => ({ FeedbackMotionProvider: ({ children }: any) => children }));
import { NativeEnrichmentIntentClient } from './enrichment-intent-client';
import { NativeSharedEnrichmentClient } from './shared-enrichment-client';
import { naverLibrary } from './naver-direct-test-fixtures';
import { nativeAuthShowsBack } from './native-auth-back';
vi.mock('../announcements', async importOriginal => ({
  ...await importOriginal<typeof import('../announcements')>(),
  AnnouncementsButton: 'mock-announcements-button',
  NativeAnnouncementsFeature: 'mock-announcements-feature',
  AutomaticAnnouncements: () => null,
}));
vi.mock('../support', async importOriginal => ({
  ...await importOriginal<typeof import('../support')>(),
  NativeSupportFeature: 'mock-support-feature',
}));
vi.mock('expo-image', () => ({ Image: 'Image' }));
const pageStacks = vi.hoisted(() => ({
  projections: [] as import('../../components/layout/page-navigation').PageStackProps[],
  accountPort: { requestBack: vi.fn(), setPolicy: vi.fn(() => () => undefined) },
}));
vi.mock('../../app/native-page-stack', async () => {
  const { createElement, Fragment } = await import('react');
  return {
    NativePageStack: (props: import('../../components/layout/page-navigation').PageStackProps) => {
      pageStacks.projections.push(props);
      return createElement(
        Fragment,
        null,
        props.pages.map((page) =>
          createElement(
            Fragment,
            { key: page.id },
            page.render(page.id === 'account' ? pageStacks.accountPort : undefined),
          ),
        ),
      );
    },
  };
});
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import type { SharePreviewController } from '../share-intent/share-preview-controller';
import appSource from '../../../App.tsx?raw';
import authSurfaceSource from './auth-surface.tsx?raw';
import type { NotificationEducationStore } from '../notification-education/education-store';
import type { NotificationEducationProps } from '../notification-education/notification-education';
import { createNotificationEducationController } from '../notification-education/education-controller';

const educationHarness = vi.hoisted(() => ({
  store: null as NotificationEducationStore | null,
  getItem: vi.fn(async (): Promise<string | null> => null),
  setItem: vi.fn(async () => {}),
  enable: vi.fn(),
  responses: null as
    Parameters<typeof import('../notifications').useExtractionNotificationResponses>[0] | null,
  resultState: { kind: 'closed' } as any,
  openResolvedJob: vi.fn(),
  notifications: [] as any[],
  markRead: vi.fn(),
  shareRegistration: vi.fn(),
  notificationRegistration: vi.fn(),
}));
vi.mock('../notification-education', async () => {
  const { createNotificationEducationStore } =
    await import('../notification-education/education-store');
  return {
    NotificationEducation: 'mock-notification-education',
    createInstalledNotificationEducationStore: () => {
      const store = createNotificationEducationStore(educationHarness);
      educationHarness.store = store;
      return store;
    },
    mountNotificationEducationStorage: (store: NotificationEducationStore) => {
      void store.initialize();
      return () => {};
    },
  };
});

const extractionHarness = vi.hoisted(() => ({
  state: null as any,
  options: null as any,
  close: vi.fn(),
}));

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
    useRef<T>(initialValue: T) {
      const [reference] = runtime.useState(() => ({ current: initialValue }));
      return reference;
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

const nativeHarness = vi.hoisted(() => {
  const handlers: Array<() => boolean> = [];
  return {
    backHandlers: handlers,
    appStateHandlers: new Set<(state: string) => void>(),
    mapSessions: [] as import('../map/map-search-controller').NativeMapSearchSession[],
    platform: 'ios',
    focus: vi.fn(),
    findNodeHandle: vi.fn(() => 723),
    reset() {
      handlers.length = 0;
      this.appStateHandlers.clear();
      this.mapSessions=[];
      this.platform = 'ios';
    },
  };
});

const archiveHarness = vi.hoisted(() => ({
  controllers: [] as Array<{
    dispose: ReturnType<typeof vi.fn>;
    invalidate: ReturnType<typeof vi.fn>;
    invalidateShared: ReturnType<typeof vi.fn>;
    revalidateShared: ReturnType<typeof vi.fn>;
    port: Record<string, unknown>;
    updatePort: ReturnType<typeof vi.fn>;
  }>,
  useRealController: false,
  initialRequests: 0,
  screenMounts: 0,
  screenUnmounts: 0,
  reset() {
    this.controllers = [];
    this.useRealController = false;
    this.initialRequests = 0;
    this.screenMounts = 0;
    this.screenUnmounts = 0;
  },
}));

const authHarness = vi.hoisted(() => {
  const operations = {
    acceptCurrentPolicy: vi.fn(async () => undefined),
    cancelLoginRecovery: vi.fn(async () => undefined),
    cancelSignup: vi.fn(async () => undefined),
    cancelWithdrawalConfirmation: vi.fn(() => true),
    clearLocalSession: vi.fn(async () => undefined),
    completeSignup: vi.fn(async () => undefined),
    confirmSavedPlaceSession: vi.fn(async () => 'completed' as const),
    confirmWithdrawal: vi.fn(async () => undefined),
    currentSavedPlacePrincipalEpoch: vi.fn(() => 41),
    currentMyHomePrincipalEpoch: vi.fn(()=>7),
    requestCommunication: vi.fn(async () => ({ kind: 'auth-required' })),
    requestCommunity: vi.fn(async () => ({ kind: 'auth-required' })),
    requestExtractionResult: vi.fn(),
    requestMyHome: vi.fn(async () => ({ kind: 'auth-required' })),
    requestSavedPlaceRecentVisits: vi.fn(async () => ({ kind: 'auth-required' })),
    requestMapPlaceSearch: vi.fn(),
    requestMapPlaceSave: vi.fn(),
    createSavedPlaceLibraryIdempotencyKey: vi.fn(async()=>'00000000-0000-4000-8000-000000000001'),
    login: vi.fn(async () => undefined),
    logout: vi.fn(async () => null),
    openPolicy: vi.fn(async () => undefined),
    prepareSavedPlacePolicyConsent: vi.fn(async () => true),
    prepareWithdrawal: vi.fn(async () => null),
    refreshSavedPlaceSession: vi.fn(async () => 'completed' as const),
    reloadSavedPlaceSession: vi.fn(async () => 'completed' as const),
    requestSavedPlaceLibraryList: vi.fn(),
    requestSavedPlaceLibrary: vi.fn(),
    requestSavedPlaceLibraryRemoval: vi.fn(),
    retry: vi.fn(async () => undefined),
    retryResidualCleanup: vi.fn(async () => undefined),
    resolveExtractionNotification: vi.fn(async () => ({ kind: 'unavailable' })),
    resolveRetentionNotification: vi.fn(async (): Promise<RetentionDestination | null> => null),
    savePlaceCards: vi.fn(),
  };
  return {
    ...operations,
    enrichmentIntents: undefined as NativeEnrichmentIntentClient | undefined,
    sharedEnrichment: undefined as any,
    placeProfile: undefined as 'NAVER_V1' | undefined,
    requestExtractionHistory: undefined as ReturnType<typeof vi.fn> | undefined,
    placeDataEpoch: '10000000-0000-4000-8000-000000000001',
    principalBindingEpoch: 0,
    notificationPrincipalEpoch: 7,
    savedPlaceRuntimeActive: true,
    residualRecovery: null,
    savedPlaceLibraryAuthMode: 'login' as
      'loading' | 'authenticated' | 'login' | 'policy' | 'terminal',
    savedPlacePrincipalEpoch: 41,
    state: { phase: 'anonymous', notice: 'none' } as {
      phase: string;
      notice?: string;
      policyAcceptanceRequired?: false;
    },
    reset() {
      Object.values(operations).forEach((operation) => operation.mockClear());
      operations.cancelWithdrawalConfirmation.mockReturnValue(true);
      operations.currentSavedPlacePrincipalEpoch.mockReturnValue(41);
      operations.prepareSavedPlacePolicyConsent.mockResolvedValue(true);
      this.enrichmentIntents = undefined;
      this.sharedEnrichment = undefined;
      this.placeProfile = undefined;
      this.requestExtractionHistory = undefined;
      operations.requestExtractionResult.mockReset();
      this.placeDataEpoch = '10000000-0000-4000-8000-000000000001';
      this.principalBindingEpoch = 0;
      this.notificationPrincipalEpoch = 7;
      operations.currentMyHomePrincipalEpoch.mockImplementation(()=>this.notificationPrincipalEpoch);
      this.savedPlaceRuntimeActive = true;
      this.savedPlaceLibraryAuthMode = 'login';
      this.savedPlacePrincipalEpoch = 41;
      this.state = { phase: 'anonymous', notice: 'none' };
    },
  };
});

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    useCallback: hooks.useCallback,
    useEffect: hooks.useEffect,
    useLayoutEffect: hooks.useEffect,
    useMemo: hooks.useMemo,
    useRef: hooks.useRef,
    useState: hooks.useState,
    useSyncExternalStore: (_: unknown, snapshot: () => unknown) => snapshot(),
  };
});
vi.mock('react-native', () => ({
  Platform: {
    get OS() {
      return nativeHarness.platform;
    },
  },
  AppState: { currentState:'active', addEventListener: (_event: string, listener: (state: string) => void) => {
    nativeHarness.appStateHandlers.add(listener);
    return { remove: () => nativeHarness.appStateHandlers.delete(listener) };
  } },
  AccessibilityInfo: { setAccessibilityFocus: nativeHarness.focus },
  BackHandler: {
    addEventListener: vi.fn((_event: string, handler: () => boolean) => {
      nativeHarness.backHandlers.push(handler);
      return {
        remove: () => {
          const index = nativeHarness.backHandlers.indexOf(handler);
          if (index >= 0) nativeHarness.backHandlers.splice(index, 1);
        },
      };
    }),
  },
  InteractionManager: {
    runAfterInteractions: (task: () => void) => {
      task();
      return { cancel: vi.fn() };
    },
  },
  Linking: { addEventListener: vi.fn(), getInitialURL: vi.fn() },
  Pressable: 'mock-pressable',
  Modal: 'mock-modal',
  StatusBar: 'mock-status-bar',
  StyleSheet: { create: (styles: unknown) => styles },
  View: 'mock-view',
  findNodeHandle: nativeHarness.findNodeHandle,
  useWindowDimensions: () => ({ fontScale: 1, height: 844, scale: 1, width: 390 }),
}));
vi.mock('react-native-safe-area-context', () => ({
  SafeAreaProvider: 'mock-safe-area-provider',
  useSafeAreaInsets: () => ({ bottom: 0, left: 0, right: 0, top: 0 }),
}));
vi.mock('@pinpop/design-system/native', () => ({
  nativeLightTokens: {
    color: { borderSubtle: '#ddd', canvas: '#fff' },
    spacing: { lg: 24, md: 16, sm: 8 },
  },
}));
vi.mock('../../components/ui', () => ({
  Button: 'mock-button',
  Surface: 'mock-surface',
  Text: 'mock-text',
}));
vi.mock('../../../global.css', () => ({}));
vi.mock('@tanstack/react-query', async importOriginal => ({
  ...await importOriginal<typeof import('@tanstack/react-query')>(),
  QueryClientProvider: 'mock-query-provider',
}));
vi.mock('../../app/app-error-boundary', () => ({ AppErrorBoundary: 'mock-error-boundary' }));
vi.mock('../../components/layout/bottom-navigation', () => ({
  BottomNavigation: 'mock-bottom-navigation',
}));
vi.mock('../../components/layout/use-software-keyboard-visible', () => ({
  useSoftwareKeyboardVisible: () => false,
}));
vi.mock('../community-village', () => ({
  CommunityVillageScene: 'mock-community-village',
  VillageLinkEntry: 'mock-village-link-entry',
  villageLinkForBuilding: () => null,
}));
vi.mock('../acorn-playground', async importOriginal => {
  const actual = await importOriginal<typeof import('../acorn-playground')>();
  return {
    ...actual,
    PlaygroundVillageEntry: 'mock-playground-entry',
    playgroundPages: (...props: Parameters<typeof actual.playgroundPages>) =>
      actual.playgroundPages(...props).map(page => ({ ...page, render: () => null })),
  };
});
vi.mock('../community-board', async importOriginal => {
  const actual = await importOriginal<typeof import('../community-board')>();
  return {
    ...actual,
    CommunityBoardHome: 'mock-community-board-home',
    CommunityVillageEntry: 'mock-community-village-entry',
    CommunityOverlay: 'mock-community-overlay',
    communityPages: (...props: Parameters<typeof actual.communityPages>) =>
      actual.communityPages(...props).map(page => ({ ...page, render: () => null })),
  };
});
vi.mock('../archive', async () => {
 const { NativeArchiveListController: RealController } = await import('../archive/archive-controller');
 return ({
  ArchiveScreen: (props: Readonly<Record<string, unknown>>) => {
    const [scrollState] = hooks.useState(() => ({ contentOffset: 812 }));
    hooks.useEffect(() => {
      archiveHarness.screenMounts += 1;
      archiveHarness.initialRequests += 1;
      if (archiveHarness.useRealController) (props.controller as any).setVisible(true);
      return () => {
        archiveHarness.screenUnmounts += 1;
      };
    }, []);
    return { type: 'mock-archive', props: { ...props, scrollState } };
  },
  NativeArchiveListController: class MockArchiveController {
    readonly items: unknown[] = [];
    snapshot = () => ({items: this.items});
    subscribe = () => () => {};
    readonly dispose = vi.fn();
    readonly invalidate = vi.fn();
    readonly invalidateShared = vi.fn();
    readonly revalidateShared = vi.fn();
    readonly updatePort = vi.fn((port: Record<string, unknown>) => {
      this.port = port;
    });
    port: Record<string, unknown>;

    constructor(_principalEpoch: number, port: Record<string, unknown>) {
      this.port = port;
      if (archiveHarness.useRealController) {
        const actual = new RealController(_principalEpoch, port as any);
        vi.spyOn(actual, 'invalidateShared');
        vi.spyOn(actual, 'revalidateShared');
        archiveHarness.controllers.push(actual as any);
        return actual as any;
      }
      archiveHarness.controllers.push(this);
    }
  },
}); });
vi.mock('./index', () => ({
  NativeAuthProvider: 'mock-auth-provider',
  NativeAuthSurface: 'mock-auth-surface',
  nativeAuthShowsBack: (state: any, residual = false) => nativeAuthShowsBack(state, residual),
  useNativeAuth: () => authHarness,
}));
// These scenarios start after the separately tested one-second app entry.
vi.mock('../app-launch', () => ({
  AppLaunchPresentation: ({ children }: { children: unknown }) => children,
}));
vi.mock('../map', async () => {
  const {NativeMapSearchSession}=await import('../map/map-search-controller');
  return {
    MapHomeScreen:'mock-map-home',MapValidationScreen:'mock-map-validation',
    NativeMapSearchSession:class extends NativeMapSearchSession {
      constructor(owner:number,port:import('../map/map-search-controller').NativeMapSearchPort){super(owner,port);nativeHarness.mapSessions.push(this);}
    },
  };
});
vi.mock('../execution-queue', () => ({ ExecutionQueueScreen: 'mock-execution-queue' }));
vi.mock('../extraction-jobs', () => ({
  ExtractionHomeFeed: 'mock-extraction-home-feed',
  ExtractionSelectionBanner: 'mock-extraction-selection-banner',
  ExtractionNotificationScreen: 'mock-notification-screen',
  ExtractionLoadingScreen: 'mock-extraction-loading',
  ExtractionFailureRecoveryScreen: 'mock-failure-recovery',
  useExtractionBannerDismissal: () => ({ closed: new Set(), close: vi.fn() }),
  ExtractionNotificationBell: 'mock-extraction-bell',
  ExtractionNotificationSettings: 'mock-extraction-settings',
  useExtractionQueue: (options: any) => {
    extractionHarness.options = options;
    options.onSelectionActiveChange?.(extractionHarness.state !== null);
    return {
      loadingState: extractionHarness.state,
      state: { kind: 'ready', items: [], nextCursor: null },
      resultState: educationHarness.resultState,
      notificationItems: educationHarness.notifications,
      markNotificationsRead: educationHarness.markRead,
      markRecoveryDisplayed: educationHarness.markRead,
      notificationError: false,
      notificationSummary: null,
      refresh: vi.fn(),
      loadMore: vi.fn(),
      openResult: vi.fn(),
      closeResult: () => {
        extractionHarness.close();
        educationHarness.resultState = { kind: 'closed' };
      },
      openNotification: vi.fn(),
      openResolvedJob: educationHarness.openResolvedJob,
      retry: vi.fn(),
      dismiss: vi.fn(),
    };
  },
  useNativeNotificationRegistration: (options: unknown) => {
    educationHarness.notificationRegistration(options);
    return {
      status: 'not-determined',
      deviceRegistrationId: null,
      enable: educationHarness.enable,
      disable: vi.fn(),
    };
  },
  useNativeShareGrantRegistration: (options: unknown) => {
    educationHarness.shareRegistration(options);
    return 'idle';
  },
}));
vi.mock('../notifications', () => ({
  useExtractionNotificationPresentation: vi.fn(),
  useExtractionNotificationResponses: vi.fn((options) => {
    educationHarness.responses = options;
  }),
}));
vi.mock('../saved-place-card-detail', async () => ({
  NativeVisitRecordSession: (await import('../saved-place-card-detail/visit-record-controller')).NativeVisitRecordSession,
  SavedPlaceCardDetailFeature: (props: Readonly<Record<string, unknown>>) => ({
    type: 'mock-saved-place-card-detail',
    props,
  }),
}));
vi.mock('../my-info', () => ({ MyInfoScreen: 'mock-my-info' }));
vi.mock('../place-candidate-selection', () => ({
  PlaceCandidateSelectionApp: 'mock-place-candidate-selection',
  PlaceCandidateTutorialPreview: 'mock-place-candidate-tutorial-preview',
}));
vi.mock('../share-tutorial', () => ({
  SHARE_TUTORIAL_PRODUCTION_SOCIAL_BACKGROUND: {
    kind: 'bundled-video',
    posterSource: 902,
    source: 901,
  },
  ShareTutorialReviewHarness: 'mock-share-tutorial-review',
  ShareTutorialScreen: 'mock-share-tutorial',
}));
vi.mock('../url-preview/url-preview-screen', () => ({ UrlPreviewScreen: 'mock-url-preview', sharedUrlRejectedMessage: () => 'URL을 직접 입력해 주세요.' }));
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

import App from '../../../App';

interface TestElement {
  readonly key?: string | null;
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
  if (
    typeof node.type === 'object' &&
    node.type !== null &&
    '$$typeof' in node.type &&
    node.type.$$typeof === Symbol.for('react.memo') &&
    'type' in node.type &&
    typeof node.type.type === 'function'
  ) {
    const firstEffect = hooks.effectIndex;
    const child = expand(node.type.type(node.props));
    if (node.type.type.name === 'ArchiveControllerLifetime') {
      const cleanups = hooks.effectSlots.slice(firstEffect, hooks.effectIndex)
        .flatMap((effect) => effect.cleanup ? [effect.cleanup] : []);
      return { type: 'mock-archive-controller-lifetime', props: {
        children: child, unmount: () => cleanups.forEach((cleanup) => cleanup()),
      } };
    }
    return child;
  }
  return { ...node, props: { ...node.props, children: expand(node.props.children) } };
}

function findElements(root: unknown, predicate: (element: TestElement) => boolean): TestElement[] {
  const matches: TestElement[] = [];
  const visit = (node: unknown): void => {
    if (Array.isArray(node)) {
      node.forEach(visit);
      return;
    }
    if (!isTestElement(node)) return;
    if (predicate(node)) matches.push(node);
    visit(node.props.children);
  };
  visit(root);
  return matches;
}

function findOne(root: unknown, predicate: (element: TestElement) => boolean): TestElement {
  const matches = findElements(root, predicate);
  expect(matches).toHaveLength(1);
  return matches[0]!;
}

function renderRoot(): TestElement {
  pageStacks.projections = [];
  hooks.beginRender();
  const root = expand(App()) as TestElement;
  const map = findElements(root, element => element.type === 'mock-map-home')[0];
  const observeMap = map?.props.onPresentationBusyChange as ((busy: boolean) => void) | undefined;
  if (!observeMap) return root;
  observeMap(false);
  hooks.beginRender();
  return expand(App()) as TestElement;
}

function selectPrimary(root: TestElement, route: string): TestElement {
  const direct=findElements(root,element=>element.type==='mock-bottom-navigation');
  const navigation=direct[0] ?? findOne(
    findOne(root,element=>element.type==='mock-map-home').props.navigationFooter,
    element=>element.type==='mock-bottom-navigation',
  );
  (navigation.props.onSelect as (nextRoute: string) => void)(route);
  return renderRoot();
}

function returnFromAuth(
  root: TestElement,
  route: 'map' | 'archive' | 'me',
  presentationGeneration: number | null = null,
): void {
  const provider = findOne(root, (element) => element.type === 'mock-auth-provider');
  (
    provider.props.onReturnTarget as (event: {
      target: string;
      presentationGeneration: number | null;
    }) => void
  )({ target: route, presentationGeneration });
}

describe('Native standalone auth app composition', () => {
  beforeEach(() => {
    hooks.reset();
    archiveHarness.reset();
    nativeHarness.reset();
    authHarness.reset();
    extractionHarness.state = null;
    extractionHarness.options = null;
    vi.clearAllMocks();
    educationHarness.store = null;
    educationHarness.getItem.mockResolvedValue(null);
    educationHarness.resultState = { kind: 'closed' };
    educationHarness.notifications=[];
    educationHarness.responses = null;
    authHarness.resolveExtractionNotification.mockImplementation(async () => ({
      kind: 'unavailable',
    }));
    process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED = '1';
    process.env.EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED = '1';
    vi.stubEnv('EXPO_PUBLIC_PINPOP_RETENTION_NOTIFICATION_ENABLED', '0');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED', '0');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_COMMUNITY_ENABLED', '0');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_ANNOUNCEMENTS_ENABLED', 'false');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_SUPPORT_ENABLED', 'false');
    authHarness.resolveRetentionNotification.mockResolvedValue(null);
  });

  it('binds cold login to the existing tutorial return and does not overwrite it on readiness', () => {
    let root = renderRoot();
    expect(entryHarness.props?.enabled).toBe(true);
    entryHarness.props!.onAuthenticationRequired();
    root = renderRoot();
    const generation = entryHarness.props!.presentationGeneration;
    expect(generation).toBeGreaterThan(0);
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    returnFromAuth(root, 'me', generation);
    entryHarness.props!.onSessionReady();
    root = renderRoot();
    expect(findElements(root, node => node.type === 'mock-share-tutorial')).toHaveLength(1);
  });

  it('routes Android product sharing to the mounted extraction feature without opening Preview', () => {
    nativeHarness.platform = 'android';
    authHarness.state = {phase: 'authenticated', policyAcceptanceRequired: false};
    renderRoot(); renderRoot();
    const share = hooks.shareController!, lease = share.beginMatchingWarm()!;
    share.publishOutcome(lease, {kind: 'ACCEPTED_URL', url: 'https://www.instagram.com/p/ABCDE/'});
    const root = renderRoot();
    expect(findElements(root, node => node.type === 'mock-url-preview')).toHaveLength(0);
    const feature = findOne(root, node => node.type === 'mock-place-candidate-selection');
    expect(feature.props.pendingSharedEntry).toEqual({isCurrent: expect.any(Function), revision: 1, input: {kind: 'accepted', url: 'https://www.instagram.com/p/ABCDE/'}});
    (feature.props.onSharedEntryConsumed as (revision: number) => void)(1);
    expect(findOne(renderRoot(), node => node.type === 'mock-place-candidate-selection').props.pendingSharedEntry).toBeNull();
    expect(share.getCurrentSnapshot().initial.kind).toBe('MANUAL_EMPTY');
  });

  it('keeps an incoming share as the owner when cold login was pending', () => {
    renderRoot();
    entryHarness.props!.onAuthenticationRequired();
    renderRoot();
    const share = hooks.shareController!;
    const lease = share.beginMatchingWarm()!;
    share.publishOutcome(lease, { kind: 'ACCEPTED_URL', url: 'https://www.instagram.com/p/test/' });
    let root = renderRoot();
    expect(entryHarness.props!.enabled).toBe(true);
    entryHarness.props!.onAuthenticationRequired();
    root = renderRoot();
    const generation = entryHarness.props!.presentationGeneration;
    expect(generation).toBeGreaterThan(0);
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    returnFromAuth(root, 'me', generation);
    entryHarness.props!.onSessionReady();
    root = renderRoot();
    expect(findElements(root, node => node.type === 'mock-url-preview')).toHaveLength(1);
    expect(findElements(root, node => node.type === 'mock-share-tutorial')).toHaveLength(0);
  });

  it('returns recovered initial auth to the map without a new-login tutorial', () => {
    renderRoot();
    entryHarness.props!.onAuthenticationRequired();
    renderRoot();
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    entryHarness.props!.onSessionReady();
    const root = renderRoot();
    expect(findElements(root, node => node.type === 'mock-share-tutorial')).toHaveLength(0);
    expect(findElements(root, node => node.type === 'mock-auth-surface')).toHaveLength(0);
    expect(findElements(root, node => node.type === 'mock-map-home')).toHaveLength(1);
  });

  it.each(['authenticated', 'withdrawal-confirmation'])(
    'projects the account Back page over its retained origin in %s',
    (phase) => {
      authHarness.state = { phase };
      let root = selectPrimary(renderRoot(), 'me');
      (findOne(root, (node) => node.type === 'mock-my-info').props.onOpenAuth as () => void)();
      root = renderRoot();
      const host = pageStacks.projections.find((stack) =>
        stack.pages.some((page) => page.id === 'account'),
      )!;
      expect(host.active).toBe(true);
      expect(host.pages.map((page) => page.id)).toEqual(['primary', 'account']);
      expect(findOne(root, (node) => node.type === 'mock-auth-surface').props.navigation).toBe(
        pageStacks.accountPort,
      );
      expect(findElements(root, (node) => node.type === 'mock-my-info')).toHaveLength(1);
      const primary = findOne(
        root,
        (node) =>
          node.type === 'mock-view' &&
          node.props.pointerEvents === 'none' &&
          node.props.accessibilityElementsHidden === true,
      );
      expect(findElements(primary, (node) => node.type === 'mock-my-info')).toHaveLength(1);
    },
  );
  it('retains the Android recovery surface until a late callback returns to its original target', () => {
    nativeHarness.platform = 'android';
    let root = selectPrimary(renderRoot(), 'me');
    (findOne(root, node => node.type === 'mock-my-info').props.onOpenAuth as () => void)();
    root = renderRoot();
    const generation = findOne(root, node => node.type === 'mock-auth-surface').props.presentationGeneration as number;
    authHarness.state = { phase: 'login-recovery' };
    root = renderRoot();
    expect(findOne(root, node => node.type === 'mock-auth-surface').props.presentationGeneration).toBe(generation);
    expect(authHarness.cancelLoginRecovery).not.toHaveBeenCalled();
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    returnFromAuth(root, 'me', generation);
    root = renderRoot();
    expect(findElements(root, node => node.type === 'mock-auth-surface')).toHaveLength(0);
  });

  it('keeps login outside native Back navigation when the page has only Close', () => {
    let root = selectPrimary(renderRoot(), 'me');
    (findOne(root, (node) => node.type === 'mock-my-info').props.onOpenAuth as () => void)();
    root = renderRoot();
    expect(
      pageStacks.projections.some((stack) => stack.pages.some((page) => page.id === 'account')),
    ).toBe(false);
    expect(
      findOne(root, (node) => node.type === 'mock-auth-surface').props.navigation,
    ).toBeUndefined();
  });
  it.each(['apple-revoked', 'apple-revoked-storage'])(
    'clears owner-bound share and notification credentials after %s',
    (notice) => {
      authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
      renderRoot();
      expect(educationHarness.shareRegistration).toHaveBeenLastCalledWith(
        expect.objectContaining({ authenticated: true, clearLocalCredential: false }),
      );
      authHarness.state = { phase: 'anonymous', notice };
      authHarness.principalBindingEpoch += 1;
      renderRoot();
      for (const registration of [
        educationHarness.shareRegistration,
        educationHarness.notificationRegistration,
      ]) {
        expect(registration).toHaveBeenLastCalledWith(
          expect.objectContaining({
            authenticated: false,
            clearLocalCredential: true,
            principalEpoch: 1,
          }),
        );
      }
    },
  );

  it.each([
    ['ios', '1', 'complete', true, '1'],
    ['ios', '1', 'skip', true, '1'],
    ['android', '1', 'complete', false, '1'],
    ['android', '1', 'skip', false, '1'],
    ['android', '1', 'back', false, '1'],
    ['ios', '0', 'complete', false, '1'],
    ['ios', '1', 'complete', false, '0'],
  ])(
    'gates first-login education after %s / push %s / %s',
    async (platform, push, exit, visible, asyncFlag) => {
      nativeHarness.platform = platform as string;
      process.env.EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED = push as string;
      process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED = asyncFlag as string;
      let root = selectPrimary(renderRoot(), 'me');
      await educationHarness.store!.initialize();
      const store = educationHarness.store!;
      (findOne(root, (n) => n.type === 'mock-my-info').props.onOpenAuth as () => void)();
      root = renderRoot();
      const auth = findOne(root, (n) => n.type === 'mock-auth-surface');
      returnFromAuth(root, 'me', (auth.props.presentationGeneration as number) + 1);
      expect(store.getSnapshot().marker).toBe('unseen');
      authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
      authHarness.savedPlaceLibraryAuthMode = 'authenticated';
      returnFromAuth(root, 'me', auth.props.presentationGeneration as number);
      root = renderRoot();
      expect(store.getSnapshot().marker).toBe('pending');
      expect(findElements(root, (n) => n.type === 'mock-notification-education')).toHaveLength(0);
      // Tutorial complete, skip and Android Back all use its existing onExit port.
      const tutorial = findOne(root, (n) => n.type === 'mock-share-tutorial');
      expect(exit).toBeTruthy();
      (tutorial.props.onExit as () => void)();
      root = renderRoot();
      expect(findElements(root, (n) => n.type === 'mock-map-home')).toHaveLength(1);
      const props = findOne(root, (n) => n.type === 'mock-notification-education')
        .props as unknown as NotificationEducationProps;
      const readPushPermission = vi.fn(async () => 'not-determined' as const);
      const controller = createNotificationEducationController(store, {
        permissions: { readPushPermission, openSettings: vi.fn() },
        enable: educationHarness.enable,
      });
      controller.update({
        ...props,
        foreground: true,
        reducedMotion: false,
        registration: props.registration.status,
      });
      controller.start();
      await Promise.resolve();
      await Promise.resolve();
      expect(controller.getSnapshot().visible).toBe(visible);
      expect(readPushPermission).toHaveBeenCalledTimes(visible ? 1 : 0);
      expect(educationHarness.enable).not.toHaveBeenCalled();
      returnFromAuth(root, 'me', auth.props.presentationGeneration as number);
      returnFromAuth(root, 'map'); // suppressed NONE replay
      await Promise.resolve();
      await Promise.resolve();
      expect(educationHarness.setItem).toHaveBeenCalledTimes(1);
      expect(store.getSnapshot().marker).toBe('pending');
      controller.stop();
    },
  );

  it('keeps app-entry completion on the current screen and refreshes library/map only from saved observation',()=>{
    authHarness.state={phase:'authenticated',policyAcceptanceRequired:false}; authHarness.savedPlaceLibraryAuthMode='authenticated';
    let root=renderRoot(); const initial=Number(findOne(root,n=>n.type==='mock-map-home').props.invalidationGeneration);
    educationHarness.responses!.onAppEntry(); root=renderRoot();
    expect(findElements(root,n=>n.type==='mock-notification-screen')).toHaveLength(0);
    expect(educationHarness.openResolvedJob).not.toHaveBeenCalled(); expect(educationHarness.markRead).not.toHaveBeenCalled();
    const archive=archiveHarness.controllers.at(-1)!; const calls=archive.invalidate.mock.calls.length;
    extractionHarness.options!.onAutomaticSaved(); root=renderRoot();
    expect(archive.invalidate).toHaveBeenCalledTimes(calls+1);
    expect(findOne(root,n=>n.type==='mock-map-home').props.invalidationGeneration).toBe(initial+1);
    expect(findElements(root,n=>n.type==='mock-notification-screen')).toHaveLength(0);
  });

  it('opens the existing accessible detail, archive fallback, and map home from iOS retention taps', async () => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_RETENTION_NOTIFICATION_ENABLED', '1');
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    const cardId = '8d959f5c-e07b-45ca-a549-0818e653639a';
    const locator = 'A'.repeat(43);
    const push = { aps: { alert: { title: '도토링크', body: '주말에 방문 어때요?' } }, family: 'retention.v1', locator };
    authHarness.resolveRetentionNotification
      .mockResolvedValueOnce({ destination: 'CARD_DETAIL', cardId })
      .mockResolvedValueOnce({ destination: 'LIBRARY' })
      .mockResolvedValueOnce({ destination: 'APP_HOME' });
    let root = renderRoot();
    const tap = async (id: string) => {
      educationHarness.responses!.onRetentionTap!(id, push);
      await Promise.resolve();
      root = renderRoot();
    };

    await tap('detail');
    const detail = findOne(root, node => node.type === 'mock-saved-place-card-detail');
    expect(detail.props.cardId).toBe(cardId);
    expect(detail.props.initialPrincipalEpoch).toBe(41);
    expect(findOne(root, node => node.type === 'mock-archive').props.visible).toBe(false);

    await tap('removed-card');
    expect(findElements(root, node => node.type === 'mock-saved-place-card-detail')).toHaveLength(0);
    expect(findOne(root, node => node.type === 'mock-archive').props.visible).toBe(true);

    await tap('app-home');
    expect(findElements(root, node => node.type === 'mock-archive')).toHaveLength(0);
    expect(findElements(root, node => node.type === 'mock-map-home')).toHaveLength(1);
    expect(authHarness.resolveRetentionNotification).toHaveBeenNthCalledWith(1, 7, locator, expect.any(AbortSignal));
    expect(educationHarness.openResolvedJob).not.toHaveBeenCalled();
  });

  it('resets the nested map presentation for a home tap while already on the map', async () => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_RETENTION_NOTIFICATION_ENABLED', '1');
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = renderRoot();
    const map = () => findOne(root, node => node.type === 'mock-map-home');
    (map().props.onSheetOpenChange as (open: boolean) => void)(true);
    root = renderRoot();
    const coveredMapKey = map().key;
    expect(coveredMapKey).toBeDefined();
    const tap = educationHarness.responses!.onRetentionTap!;
    const push = {
      aps: { alert: { title: '도토링크', body: '저장한 장소를 방문해봐요!' } },
      family: 'retention.v1', locator: 'A'.repeat(43),
    };

    authHarness.resolveRetentionNotification.mockResolvedValueOnce({ destination: 'APP_HOME' });
    tap('map-home-notification', push);
    await Promise.resolve();
    root = renderRoot();
    const homeKey = map().key;
    expect(homeKey).not.toBe(coveredMapKey);
    expect(findElements(root, node => node.type === 'mock-archive')).toHaveLength(0);

    tap('map-home-notification', push);
    await Promise.resolve();
    root = renderRoot();
    expect(map().key).toBe(homeKey);
    expect(authHarness.resolveRetentionNotification).toHaveBeenCalledTimes(1);
  });

  it.each(['announcements', 'support'] as const)('reveals the warm retention destination from %s', async overlay => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_RETENTION_NOTIFICATION_ENABLED', '1');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_ANNOUNCEMENTS_ENABLED', 'true');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_SUPPORT_ENABLED', 'true');
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = renderRoot();
    const header = findOne(root, node => node.type === 'mock-map-home').props.headerTrailing;
    const announcementsButton = findOne(header, node => node.type === 'mock-announcements-button');
    (announcementsButton.props.onOpen as (node: null) => void)(null);
    root = renderRoot();
    const announcements = findOne(root, node => node.type === 'mock-announcements-feature');
    let supportController: import('../support/model').NativeSupportController | null = null;
    if (overlay === 'support') {
      (announcements.props.onOpenSupport as (node: null) => void)(null);
      root = renderRoot();
      const support = findOne(root, node => node.type === 'mock-support-feature');
      expect(support.props.presented).toBe(true);
      supportController = support.props.controller as import('../support/model').NativeSupportController;
      supportController.draft({ title: '작성 중 문의' });
    }

    authHarness.resolveRetentionNotification.mockResolvedValueOnce({ destination: 'LIBRARY' });
    educationHarness.responses!.onRetentionTap!('while-covered', {
      aps: { alert: { title: '도토링크', body: '주말에 방문 어때요?' } },
      family: 'retention.v1', locator: 'A'.repeat(43),
    });
    await Promise.resolve();
    root = renderRoot();
    expect(findElements(root, node => node.type === 'mock-announcements-feature')).toHaveLength(0);
    const support = findElements(root, node => node.type === 'mock-support-feature')[0];
    expect(support?.props.presented).not.toBe(true);
    if (supportController !== null) expect(supportController.snapshot().draft.title).toBe('작성 중 문의');
    const accessible = findOne(root, node => node.type === 'mock-archive' && node.props.visible === true);
    expect(findElements(root, node =>
      node.props.importantForAccessibility === 'no-hide-descendants' &&
      findElements(node.props.children, child => child === accessible).length > 0,
    )).toHaveLength(0);
  });

  it.each(['playground', 'community writing', 'community share'] as const)(
    'opens the warm retention destination after the user leaves %s',
    async overlay => {
      vi.stubEnv('EXPO_PUBLIC_PINPOP_RETENTION_NOTIFICATION_ENABLED', '1');
      vi.stubEnv('EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED', '1');
      vi.stubEnv('EXPO_PUBLIC_PINPOP_COMMUNITY_ENABLED', '1');
      authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
      authHarness.savedPlaceLibraryAuthMode = 'authenticated';
      let root = renderRoot();
      const community = findOne(root, node => node.type === 'mock-community-overlay')
        .props.session as import('../community-board').CommunitySession;
      let closeOverlay: () => void;
      if (overlay === 'community share') {
        community.requestShare({ cardId: 'saved-card', name: '저장 장소', categoryLabel: null, regionLabel: null });
        closeOverlay = () => community.cancelShare();
      } else {
        root = selectPrimary(root, 'community');
        if (overlay === 'playground') {
          const playground = findOne(root, node => node.type === 'mock-playground-entry')
            .props.session as import('../acorn-playground').PlaygroundSession;
          playground.open('ten');
          closeOverlay = () => playground.leave();
        } else {
          community.startCompose();
          closeOverlay = () => community.back();
        }
      }
      root = renderRoot();
      authHarness.resolveRetentionNotification.mockResolvedValueOnce({ destination: 'LIBRARY' });
      educationHarness.responses!.onRetentionTap!('during-community-overlay', {
        aps: { alert: { title: '도토링크', body: '주말에 방문 어때요?' } },
        family: 'retention.v1', locator: 'A'.repeat(43),
      });
      await Promise.resolve();
      expect(authHarness.resolveRetentionNotification).not.toHaveBeenCalled();
      expect(findElements(root, node => node.type === 'mock-archive')).toHaveLength(0);
      if (overlay === 'community writing') expect(community.snapshot().compose).not.toBeNull();
      if (overlay === 'community share') expect(community.snapshot().share?.name).toBe('저장 장소');

      closeOverlay();
      renderRoot();
      await Promise.resolve();
      root = renderRoot();
      expect(authHarness.resolveRetentionNotification).toHaveBeenCalledTimes(1);
      expect(findOne(root, node => node.type === 'mock-archive').props.visible).toBe(true);
    },
  );

  it('returns to the village when the 마을 tab is tapped again on the board home', () => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED', '1');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_COMMUNITY_ENABLED', '1');
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = selectPrimary(renderRoot(), 'community');
    const community = findOne(root, node => node.type === 'mock-community-overlay')
      .props.session as import('../community-board').CommunitySession;
    expect(community.buildingPress(0)).toBe(true);
    community.openFromSheet();
    root = renderRoot();
    expect(findElements(root, node => node.type === 'mock-community-board-home')).toHaveLength(1);

    root = selectPrimary(root, 'community');
    root = renderRoot();
    expect(community.snapshot().pages).toEqual([]);
    expect(findElements(root, node => node.type === 'mock-community-board-home')).toHaveLength(0);
    expect(findElements(root, node => node.type === 'mock-community-village')).toHaveLength(1);

    community.buildingPress(0);
    community.openFromSheet();
    root = selectPrimary(renderRoot(), 'archive');
    root = selectPrimary(root, 'community');
    expect(community.snapshot().pages).toEqual(['home']);
  });

  it('does not connect a retention listener on Android even with the iOS feature flag set', () => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_RETENTION_NOTIFICATION_ENABLED', '1');
    nativeHarness.platform = 'android';
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    renderRoot();
    expect(educationHarness.responses!.onRetentionTap).toBeUndefined();
  });

  it('preserves ordinary entry during delayed resolution and gives only fresh recovery handoff presentation priority', async () => {
    educationHarness.getItem.mockResolvedValue('pending');
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let finish!: (value: { kind: string }) => void;
    authHarness.resolveExtractionNotification.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve;
        }),
    );
    let root = renderRoot();
    await educationHarness.store!.initialize();
    const education = () => findOne(root, (n) => n.type === 'mock-notification-education').props;
    expect(education().mapAvailable).toBe(true);
    const request = educationHarness.responses!.resolve(
      'resume-fixture',
      new AbortController().signal,
    );
    root = renderRoot();
    expect(education().mapAvailable).toBe(true);
    expect(findElements(root, (n) => n.type === 'mock-map-home')).toHaveLength(1);
    finish({ kind: 'unavailable' });
    await request;
    root = renderRoot();
    expect(education().mapAvailable).toBe(true);
    educationHarness.responses!.onResolved('job-fixture');
    root = renderRoot();
    expect(education().mapAvailable).toBe(false);
    expect(educationHarness.resultState.kind).toBe('closed');
    expect(findElements(root, (n) => n.type === 'mock-notification-screen')).toHaveLength(0);
    // Only the subsequent job read can publish a loading result. Until then it
    // stays closed and the education priority must survive without changing route.
    educationHarness.resultState = { kind: 'loading' };
    root = renderRoot();
    expect(education().mapAvailable).toBe(false);
    educationHarness.resultState = { kind: 'closed' };
    root = renderRoot();
    expect(education().mapAvailable).toBe(true);
    educationHarness.responses!.onUnavailable();
    root = renderRoot();
    expect(education().mapAvailable).toBe(false);
    expect(findElements(root, (n) => n.type === 'mock-notification-screen')).toHaveLength(1);
    expect(educationHarness.store!.getSnapshot().marker).toBe('pending');
    expect(educationHarness.enable).not.toHaveBeenCalled();
  });

  it('keeps ordinary entry available across owner changes while resolver confirmations settle', async () => {
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    const finish: Array<(value: { kind: string }) => void> = [];
    authHarness.resolveExtractionNotification.mockImplementation(
      () =>
        new Promise((resolve) => {
          finish.push(resolve);
        }),
    );
    let root = renderRoot();
    const education = () => findOne(root, (n) => n.type === 'mock-notification-education').props;
    const firstAbort = new AbortController();
    const first = educationHarness.responses!.resolve('first', firstAbort.signal);
    root = renderRoot();
    expect(education().mapAvailable).toBe(true);
    authHarness.notificationPrincipalEpoch = 8;
    root = renderRoot();
    expect(education()).toMatchObject({ owner: 8, mapAvailable: true });
    const secondAbort = new AbortController();
    const second = educationHarness.responses!.resolve('second', secondAbort.signal);
    firstAbort.abort();
    root = renderRoot();
    expect(education().mapAvailable).toBe(true);
    secondAbort.abort();
    root = renderRoot();
    expect(education().mapAvailable).toBe(true);
    finish.forEach((resolve) => resolve({ kind: 'unavailable' }));
    await Promise.all([first, second]);
    root = renderRoot();
    expect(education().mapAvailable).toBe(true);
  });

  it('releases a cancelled job handoff on lease change and preserves the existing unavailable callback', () => {
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = renderRoot();
    const education = () => findOne(root, (n) => n.type === 'mock-notification-education').props;
    educationHarness.responses!.onResolved('first-job');
    root = renderRoot();
    expect(education().mapAvailable).toBe(false);
    authHarness.principalBindingEpoch += 1;
    renderRoot();
    root = renderRoot();
    expect(education().mapAvailable).toBe(true);
    educationHarness.responses!.onResolved('second-job');
    root = renderRoot();
    expect(education().mapAvailable).toBe(false);
    expect(findElements(root, (n) => n.type === 'mock-notification-screen')).toHaveLength(0);
    const unavailable = educationHarness.openResolvedJob.mock.calls.at(-1)![1] as () => void;
    unavailable();
    root = renderRoot();
    expect(findElements(root, (n) => n.type === 'mock-notification-screen')).toHaveLength(1);
    expect(education().mapAvailable).toBe(false);
  });

  it('preserves unrelated result and inbox transitions while a push confirmation is pending', async () => {
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let finish!: (value: { kind: string }) => void;
    authHarness.resolveExtractionNotification.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve;
        }),
    );
    let root = renderRoot();
    const education = () => findOne(root, (n) => n.type === 'mock-notification-education').props;
    const abort = new AbortController();
    const request = educationHarness.responses!.resolve('pending', abort.signal);
    educationHarness.resultState = { kind: 'loading' };
    renderRoot();
    root = renderRoot();
    educationHarness.resultState = { kind: 'closed' };
    root = renderRoot();
    expect(education().mapAvailable).toBe(true);
    const bell = findOne(
      findOne(root, (n) => n.type === 'mock-map-home').props.headerTrailing,
      (n) => n.type === 'mock-extraction-bell',
    );
    (bell.props.onOpen as () => void)();
    root = renderRoot();
    (findOne(root, (n) => n.type === 'mock-notification-screen').props.onClose as () => void)();
    renderRoot();
    root = renderRoot();
    expect(education().mapAvailable).toBe(true);
    abort.abort();
    finish({ kind: 'unavailable' });
    await request;
    root = renderRoot();
    expect(education().mapAvailable).toBe(true);
  });

  it('releases the job priority when closing the inbox cancels its still-closed result', () => {
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = renderRoot();
    const bell = findOne(
      findOne(root, (n) => n.type === 'mock-map-home').props.headerTrailing,
      (n) => n.type === 'mock-extraction-bell',
    );
    (bell.props.onOpen as () => void)();
    root = renderRoot();
    educationHarness.responses!.onResolved('job-in-inbox');
    root = renderRoot();
    expect(educationHarness.resultState.kind).toBe('closed');
    (findOne(root, (n) => n.type === 'mock-notification-screen').props.onClose as () => void)();
    renderRoot();
    root = renderRoot();
    expect(findOne(root, (n) => n.type === 'mock-notification-education').props.mapAvailable).toBe(
      true,
    );
  });

  it('passes share priority and session/owner changes from the production App to education', async () => {
    educationHarness.getItem.mockResolvedValue('pending');
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = renderRoot();
    await educationHarness.store!.initialize();
    educationHarness.resultState = { kind: 'loading' };
    root = renderRoot();
    expect(findOne(root, (n) => n.type === 'mock-notification-education').props.mapAvailable).toBe(
      false,
    );
    educationHarness.resultState = { kind: 'closed' };
    authHarness.savedPlaceRuntimeActive = false;
    root = renderRoot();
    expect(findOne(root, (n) => n.type === 'mock-notification-education').props.sessionReady).toBe(
      false,
    );
    authHarness.notificationPrincipalEpoch = 9;
    authHarness.savedPlaceRuntimeActive = true;
    root = renderRoot();
    expect(findOne(root, (n) => n.type === 'mock-notification-education').props.owner).toBe(9);
    const share = hooks.shareController!;
    const lease = share.beginMatchingWarm()!;
    share.publishOutcome(lease, {
      kind: 'ACCEPTED_URL',
      url: 'https://www.instagram.com/p/education-fixture/',
    });
    root = renderRoot();
    expect(findElements(root, (n) => n.type === 'mock-notification-education')).toHaveLength(0);
    expect(findElements(root, (n) => n.type === 'mock-url-preview')).toHaveLength(1);
    expect(educationHarness.store!.getSnapshot().marker).toBe('pending');
    expect(educationHarness.enable).not.toHaveBeenCalled();
  });

  it('does not infer education from an authenticated bootstrap or manual tutorial', async () => {
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = selectPrimary(renderRoot(), 'archive');
    await educationHarness.store!.initialize();
    (findOne(root, (n) => n.type === 'mock-archive').props.onTutorial as () => void)();
    root = renderRoot();
    (findOne(root, (n) => n.type === 'mock-share-tutorial').props.onExit as () => void)();
    renderRoot();
    expect(educationHarness.store!.getSnapshot().marker).toBe('unseen');
    expect(educationHarness.setItem).not.toHaveBeenCalled();
    expect(educationHarness.enable).not.toHaveBeenCalled();
  });

  it('preserves recovered Archive and active Place return routes while education stays pending', async () => {
    let root = renderRoot();
    await educationHarness.store!.initialize();
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    returnFromAuth(root, 'archive');
    root = renderRoot();
    expect(findElements(root, (n) => n.type === 'mock-archive')).toHaveLength(1);
    expect(findOne(root, (n) => n.type === 'mock-notification-education').props.mapAvailable).toBe(
      false,
    );
    const place = findOne(root, (n) => n.type === 'mock-place-candidate-selection');
    (place.props.onRequestStarted as () => void)();
    root = renderRoot();
    (
      findOne(root, (n) => n.type === 'mock-place-candidate-selection').props
        .onAuthLoginRequested as () => void
    )();
    root = renderRoot();
    returnFromAuth(root, 'map');
    root = renderRoot();
    expect(findOne(root, (n) => n.type === 'mock-place-candidate-selection').props.active).toBe(
      true,
    );
    expect(findOne(root, (n) => n.type === 'mock-notification-education').props.mapAvailable).toBe(
      false,
    );
    expect(educationHarness.store!.getSnapshot().marker).toBe('pending');
    expect(educationHarness.enable).not.toHaveBeenCalled();
  });

  it('connects enabled production App recovery, matching display acknowledgement and blank map intent without provider/save calls',()=>{
    vi.stubEnv('EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED','1');
    authHarness.state={phase:'authenticated',policyAcceptanceRequired:false};
    educationHarness.resultState={kind:'manual-search',job:{jobId:'failed',notificationRevision:2}};
    educationHarness.notifications=[{jobId:'failed',notificationRevision:1,unread:true},{jobId:'failed',notificationRevision:2,unread:true}];
    renderRoot();let root=renderRoot();const screen=findOne(root,n=>n.type==='mock-failure-recovery');
    expect(screen.props.available).toBe(true);expect(educationHarness.markRead).not.toHaveBeenCalled();
    (findOne(root,n=>n.type==='mock-modal').props.onShow as ()=>void)();
    expect(educationHarness.markRead).toHaveBeenCalledExactlyOnceWith();
    const session=nativeHarness.mapSessions.at(-1)!;expect(session.snapshot().dropdown).toBe(false);
    (screen.props.onDirectFind as ()=>void)();root=renderRoot();renderRoot();
    expect(session.snapshot()).toMatchObject({query:'',dropdown:true,selected:null,response:null});
    expect(authHarness.requestMapPlaceSearch).not.toHaveBeenCalled();expect(authHarness.requestMapPlaceSave).not.toHaveBeenCalled();
    vi.unstubAllEnvs();
  });
  it.each(['navigation','background','owner'] as const)('cancels deferred App recovery on %s before map entry without reopening later',boundary=>{
    vi.stubEnv('EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED','1');
    authHarness.state={phase:'authenticated',policyAcceptanceRequired:false};
    renderRoot();let root=selectPrimary(renderRoot(),'archive');
    educationHarness.resultState={kind:'manual-search',job:{jobId:'failed',notificationRevision:2}};
    root=renderRoot();const session=nativeHarness.mapSessions.at(-1)!;
    (findOne(root,n=>n.type==='mock-failure-recovery').props.onDirectFind as ()=>void)();
    if(boundary==='navigation')root=selectPrimary(root,'me');
    if(boundary==='background'){
      nativeHarness.appStateHandlers.forEach(listener=>listener('background'));
      nativeHarness.appStateHandlers.forEach(listener=>listener('active'));
    }
    if(boundary==='owner')authHarness.notificationPrincipalEpoch++;
    root=renderRoot();root=selectPrimary(root,'map');renderRoot();
    expect(session.snapshot().dropdown).toBe(false);
    expect(nativeHarness.mapSessions.at(-1)!.snapshot().dropdown).toBe(false);
    expect(authHarness.requestMapPlaceSearch).not.toHaveBeenCalled();expect(authHarness.requestMapPlaceSave).not.toHaveBeenCalled();
    vi.unstubAllEnvs();
  });
  it('keeps an unavailable failure recovery closable without presenting a working map action', () => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED','0');
    authHarness.state={phase:'authenticated',policyAcceptanceRequired:false};
    educationHarness.resultState={kind:'manual-search',job:{jobId:'failed',notificationRevision:2}};
    renderRoot();const root=renderRoot();
    const screen=findOne(root,n=>n.type==='mock-failure-recovery');
    expect(screen.props.available).toBe(false);
    (screen.props.onDirectFind as ()=>void)();expect(educationHarness.resultState.kind).toBe('manual-search');
    const modal=findOne(root,n=>n.type==='mock-modal');(modal.props.onRequestClose as ()=>void)();
    expect(extractionHarness.close).toHaveBeenCalledOnce();expect(educationHarness.resultState.kind).toBe('closed');
    vi.unstubAllEnvs();
  });
  it('hosts selected loading in PRIMARY fullscreen and connects Android Back and close to cancellation', () => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED', '1');
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    extractionHarness.state = {
      generation: 1,
      jobId: 'selected',
      stage: 'UNKNOWN',
      position: 0,
      phase: 'checking',
      job: null,
    };
    renderRoot();
    const root = renderRoot();
    const modal = findOne(root, (element) => element.type === 'mock-modal');
    expect(modal.props).toMatchObject({
      visible: true,
      presentationStyle: 'fullScreen',
      animationType: 'none',
    });
    const screen = findOne(modal, (element) => element.type === 'mock-extraction-loading');
    expect(screen.props.state).toBe(extractionHarness.state);
    expect(extractionHarness.options).toMatchObject({
      active: true,
      selectionScreenActive: true,
    });
    (modal.props.onRequestClose as () => void)();
    (screen.props.onClose as () => void)();
    expect(extractionHarness.close).toHaveBeenCalledTimes(2);
    vi.unstubAllEnvs();
  });

  it('defers pending notification education while selected extraction loading owns the map', async () => {
    educationHarness.getItem.mockResolvedValue('pending');
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = renderRoot();
    await educationHarness.store!.initialize();
    root = renderRoot();
    expect(findOne(root, (n) => n.type === 'mock-notification-education').props.mapAvailable).toBe(
      true,
    );
    extractionHarness.state = {
      generation: 1,
      jobId: 'selected',
      stage: 'UNKNOWN',
      position: 0,
      phase: 'checking',
    };
    renderRoot();
    root = renderRoot();
    expect(findOne(root, (n) => n.type === 'mock-extraction-loading').props.state).toBe(
      extractionHarness.state,
    );
    expect(findOne(root, (n) => n.type === 'mock-notification-education').props.mapAvailable).toBe(
      false,
    );
    expect(educationHarness.store!.getSnapshot().marker).toBe('pending');
    extractionHarness.state = null;
    renderRoot();
    root = renderRoot();
    expect(findOne(root, (n) => n.type === 'mock-notification-education').props.mapAvailable).toBe(
      true,
    );
    expect(educationHarness.store!.getSnapshot().marker).toBe('pending');
    expect(educationHarness.enable).not.toHaveBeenCalled();
  });

  it('opens only the matching reopened MY_PAGE success as a fresh tutorial and exits to Home', () => {
    authHarness.state = {phase: 'authenticated', policyAcceptanceRequired: false};
    let root = selectPrimary(renderRoot(), 'me');
    let myPage = findOne(root, (element) => element.type === 'mock-my-info');
    (myPage.props.onOpenAuth as () => void)();

    root = renderRoot();
    const firstAuth = findOne(root, (element) => element.type === 'mock-auth-surface');
    expect(firstAuth.props.presentationGeneration).toBe(1);
    expect(findElements(root, (element) => element.type === 'mock-bottom-navigation')).toHaveLength(
      0,
    );

    (firstAuth.props.onClose as () => void)();
    root = renderRoot();
    myPage = findOne(root, (element) => element.type === 'mock-my-info');
    expect(nativeHarness.focus).toHaveBeenCalledWith(723);

    (myPage.props.onOpenAuth as () => void)();
    root = renderRoot();
    const secondAuth = findOne(root, (element) => element.type === 'mock-auth-surface');
    expect(secondAuth.props.presentationGeneration).toBe(2);

    returnFromAuth(root, 'me', 1);
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-auth-surface')).toHaveLength(1);
    returnFromAuth(root, 'me', null);
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-auth-surface')).toHaveLength(1);

    nativeHarness.focus.mockClear();
    returnFromAuth(root, 'me', 2);
    root = renderRoot();
    const tutorial = findOne(root, (element) => element.type === 'mock-share-tutorial');
    expect(tutorial.props.socialBackground).toEqual({
      kind: 'bundled-video',
      posterSource: 902,
      source: 901,
    });
    expect(findElements(root, (element) => element.type === 'mock-auth-surface')).toHaveLength(0);

    returnFromAuth(root, 'me', 2);
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-share-tutorial')).toHaveLength(1);
    (
      findOne(root, (element) => element.type === 'mock-share-tutorial').props.onExit as () => void
    )();
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-map-home')).toHaveLength(1);
    expect(findElements(root, (element) => element.type === 'mock-my-info')).toHaveLength(0);
    expect(nativeHarness.focus).not.toHaveBeenCalled();
    expect(authSurfaceSource).toContain('AccountIntroduction provider={provider}');
  });

  afterEach(() => vi.useRealTimers());

  it('actual App Archive observes a saved card for five minutes, retains waiting, and resumes without retry POST',async()=>{
    vi.useFakeTimers();
    const card='30000000-0000-4000-8000-000000000001';let owner:number|null=41;
    const query=vi.fn(async()=>({kind:'success' as const,value:[{cardId:card,generation:'1',state:'WAITING' as const,jobState:null,textStatus:null,imageStatus:null,reason:null,expiresAt:null,nextCheckAt:null,retryAfter:null,canRetry:false,evaluatedAt:new Date().toISOString()}]}));
    const retry=vi.fn();const client=new NativeEnrichmentIntentClient({owner:()=>owner,now:()=>Date.now(),query,retry,createKey:async()=>card,invalidate:vi.fn()});
    authHarness.enrichmentIntents=client;authHarness.state={phase:'authenticated',policyAcceptanceRequired:false};authHarness.savedPlaceLibraryAuthMode='authenticated';
    client.setForeground(true);
    let root=selectPrimary(renderRoot(),'archive');
    const controls=()=>findOne(root,element=>element.type==='mock-archive').props.enrichment as {onVisible:(ids:string[])=>void;labelFor:(id:string)=>string|null;onRefresh:()=>void};
    controls().onVisible([card]);root=renderRoot();await vi.advanceTimersByTimeAsync(300000);root=renderRoot();
    expect(query).toHaveBeenCalledTimes(10);expect(controls().labelFor(card)).toBe('정보 보강 대기 중');
    await vi.advanceTimersByTimeAsync(600000);expect(query).toHaveBeenCalledTimes(10);expect(retry).not.toHaveBeenCalled();
    client.setForeground(false);client.setForeground(true);await vi.advanceTimersByTimeAsync(0);root=renderRoot();
    expect(query).toHaveBeenCalledTimes(11);expect(controls().labelFor(card)).toBe('정보 보강 대기 중');
    owner=null;client.syncOwner();root=renderRoot();expect(controls().labelFor(card)).toBeNull();
    expect(retry).not.toHaveBeenCalled();client.setForeground(false);
  });

  it.each([0, 1])('keeps %i surviving archive cards when the single refresh after a confirmed removal fails', async (remainingCount) => {
    const client = new NativeSharedEnrichmentClient({
      query: async () => ({ kind: 'transport' }),
      image: async () => ({ kind: 'transport' }),
      refresh: async () => ({ kind: 'transport' }),
    });
    const page = naverLibrary();
    const removed = page.items[0]!;
    const remaining = Array.from({ length: remainingCount }, () => ({
      ...removed, cardId: '19500000-0000-4000-8000-000000000003',
    }));
    const count = 1 + remainingCount;
    const loaded = {
      ...page,
      items: [removed, ...remaining],
      library: { activeTotal: count },
      counts: { total: count, pending: count, thisWeek: 0, visited: 0 },
    };
    const refreshed = {
      ...loaded,
      items: remaining,
      library: { activeTotal: remainingCount },
      counts: { total: remainingCount, pending: remainingCount, thisWeek: 0, visited: 0 },
    };
    authHarness.requestSavedPlaceLibrary
      .mockResolvedValueOnce({ kind: 'success', value: loaded })
      .mockResolvedValueOnce({ kind: 'transport', outcomeUnknown: false })
      .mockResolvedValueOnce({ kind: 'success', value: refreshed });
    authHarness.requestSavedPlaceLibraryRemoval.mockImplementationOnce(async () => {
      client.forget([removed.cardId]);
      return { kind: 'success', value: {
        schemaVersion: 'pinpop-saved-place-library-removal.v1',
        cardId: removed.cardId, storageState: 'REMOVED', revision: removed.revision + 1,
      } };
    });
    archiveHarness.useRealController = true;
    authHarness.sharedEnrichment = client;
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    const root = selectPrimary(renderRoot(), 'archive');
    const archive = findOne(root, element => element.type === 'mock-archive');
    const controller = archive.props.controller as import('../archive/archive-controller').NativeArchiveListController;
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('loaded'));
    controller.setScrollOffset(240);

    await controller.remove(removed);
    expect(authHarness.requestSavedPlaceLibraryRemoval).toHaveBeenCalledOnce();
    expect(authHarness.requestSavedPlaceLibrary).toHaveBeenCalledTimes(2);
    expect(controller.snapshot()).toMatchObject({
      phase: 'error', items: remaining, scrollOffset: 240,
      response: { items: remaining, library: { activeTotal: remainingCount } },
      notice: { tone: 'success', message: '보관함에서 삭제했어요.' },
    });
    expect(controller.snapshot().items).toEqual(remaining);
    expect(controller.snapshot().response?.items).toEqual(remaining);

    controller.retryInitial();
    expect(controller.snapshot().response?.library.activeTotal).toBe(remainingCount);
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('loaded'));
    expect(authHarness.requestSavedPlaceLibrary).toHaveBeenCalledTimes(3);
    expect(authHarness.requestSavedPlaceLibraryRemoval).toHaveBeenCalledOnce();
  });

  it('rechecks the actual App Archive once on foreground and retains the list if the read fails', async () => {
    vi.useFakeTimers();
    const listeners = new Set<() => void>();
    const shared = {
      coordinator: { libraryVersion: 1 },
      subscribe: (listener: () => void) => {
        listeners.add(listener);
        return () => listeners.delete(listener);
      },
    };
    archiveHarness.useRealController = true;
    authHarness.requestSavedPlaceLibrary.mockResolvedValue({ kind: 'success', value: naverLibrary() });
    authHarness.sharedEnrichment = shared;
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = selectPrimary(renderRoot(), 'archive');
    const archive = findOne(root, element => element.type === 'mock-archive');
    const controller = archive.props.controller as (typeof archiveHarness.controllers)[number];
    const scrollState = archive.props.scrollState;
    const realController = controller as unknown as import('../archive/archive-controller').NativeArchiveListController;
    await vi.advanceTimersByTimeAsync(0);
    realController.setScrollOffset(812);
    expect(realController.snapshot().phase).toBe('loaded');
    expect(authHarness.requestSavedPlaceLibrary).toHaveBeenCalledOnce();
    expect(listeners.size).toBe(1);
    await vi.advanceTimersByTimeAsync(5 * 60_000);
    listeners.forEach(listener => listener()); // Same version is not a mutation.
    root = renderRoot();
    expect(controller.revalidateShared).not.toHaveBeenCalled();
    expect(controller.invalidateShared).not.toHaveBeenCalled();
    expect(archiveHarness.initialRequests).toBe(1);
    expect(archiveHarness.screenMounts).toBe(1);
    expect(findOne(root, element => element.type === 'mock-archive').props.scrollState).toBe(scrollState);
    expect(authHarness.requestSavedPlaceLibrary).toHaveBeenCalledOnce();
    expect(realController.snapshot()).toMatchObject({ phase: 'loaded', scrollOffset: 812 });
    const loaded = realController.snapshot();
    authHarness.requestSavedPlaceLibrary.mockResolvedValueOnce({ kind: 'transport', outcomeUnknown: false });
    nativeHarness.appStateHandlers.forEach(listener => listener('background'));
    expect(controller.revalidateShared).not.toHaveBeenCalled();
    nativeHarness.appStateHandlers.forEach(listener => listener('active'));
    nativeHarness.appStateHandlers.forEach(listener => listener('active'));
    expect(controller.revalidateShared).toHaveBeenCalledOnce();
    expect(controller.invalidateShared).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(0);
    expect(authHarness.requestSavedPlaceLibrary).toHaveBeenCalledTimes(2);
    expect(realController.snapshot()).toBe(loaded);
    shared.coordinator.libraryVersion++;
    listeners.forEach(listener => listener());
    expect(controller.invalidateShared).toHaveBeenCalledOnce();
    await vi.advanceTimersByTimeAsync(0);
    expect(authHarness.requestSavedPlaceLibrary).toHaveBeenCalledTimes(3);
    hooks.reset();
    expect(listeners.size).toBe(0);
    expect(nativeHarness.appStateHandlers.size).toBe(0);
    vi.advanceTimersByTime(5 * 60_000);
    expect(controller.revalidateShared).toHaveBeenCalledOnce();
  });

  it('keeps the Archive controller alive through community and queue before the first Archive entry', () => {
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = renderRoot();
    const controller = archiveHarness.controllers[0]!;
    for (const route of ['community', 'archive', 'me', 'community', 'queue', 'archive']) {
      const lifetime = findElements(root, (element) => element.type === 'mock-archive-controller-lifetime')[0];
      root = selectPrimary(root, route);
      // This synthetic renderer does not reconcile child unmounts. Run the real
      // component cleanup when a route removes that child, as React does.
      if (lifetime && !findElements(root, (element) => element.type === 'mock-archive-controller-lifetime').length)
        (lifetime.props.unmount as () => void)();
      expect(archiveHarness.controllers).toEqual([controller]);
      expect(controller.dispose).not.toHaveBeenCalled();
      if (route === 'archive') {
        const archive = findOne(root, (element) => element.type === 'mock-archive');
        expect(archive.props.controller).toBe(controller);
        expect(archive.props.visible).toBe(true);
      }
    }
    hooks.reset();
    expect(controller.dispose).toHaveBeenCalledOnce();
  });

  it('retains the root Archive controller while My Page AUTH is presented', () => {
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = selectPrimary(renderRoot(), 'archive');
    let archive = findOne(root, (element) => element.type === 'mock-archive');
    const controller = archive.props.controller as (typeof archiveHarness.controllers)[number];

    root = selectPrimary(root, 'me');
    const myPage = findOne(root, (element) => element.type === 'mock-my-info');
    (myPage.props.onOpenAuth as () => void)();
    root = renderRoot();

    const hiddenPrimary = findOne(
      root,
      (element) =>
        element.type === 'mock-view' &&
        element.props.accessibilityElementsHidden === true &&
        element.props.importantForAccessibility === 'no-hide-descendants',
    );
    expect(findElements(hiddenPrimary, (element) => element.type === 'mock-my-info')).toHaveLength(
      1,
    );
    expect(archiveHarness.controllers).toEqual([controller]);
    expect(controller.dispose).not.toHaveBeenCalled();

    const authSurface = findOne(root, (element) => element.type === 'mock-auth-surface');
    (authSurface.props.onClose as () => void)();
    root = selectPrimary(renderRoot(), 'archive');
    archive = findOne(root, (element) => element.type === 'mock-archive');
    expect(archive.props.controller).toBe(controller);
    expect(controller.dispose).not.toHaveBeenCalled();
  });

  it('round-trips Archive login and ready policy through the exact Archive route', async () => {
    let root = selectPrimary(renderRoot(), 'archive');
    let archive = findOne(root, (element) => element.type === 'mock-archive');
    (archive.props.onLogin as () => void)();
    expect(authHarness.login).toHaveBeenCalledWith('archive');
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-auth-surface')).toHaveLength(1);

    returnFromAuth(root, 'archive');
    authHarness.state = { phase: 'policy-required' };
    authHarness.savedPlaceLibraryAuthMode = 'policy';
    root = renderRoot();
    archive = findOne(root, (element) => element.type === 'mock-archive');
    (archive.props.onPolicy as () => void)();
    await Promise.resolve();
    root = renderRoot();
    expect(authHarness.prepareSavedPlacePolicyConsent).toHaveBeenCalledWith(41, 'archive');
    expect(findElements(root, (element) => element.type === 'mock-auth-surface')).toHaveLength(1);

    const authSurface = findOne(root, (element) => element.type === 'mock-auth-surface');
    (authSurface.props.onClose as () => void)();
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-archive')).toHaveLength(1);
  });

  it('drops a stale Archive auth handoff before opening login or preparing policy', async () => {
    let root = selectPrimary(renderRoot(), 'archive');
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    root = renderRoot();
    const archive = findOne(root, (element) => element.type === 'mock-archive');
    const controller = archive.props.controller as (typeof archiveHarness.controllers)[number];
    const requestAuthHandoff = controller.port.requestAuthHandoff as (
      action: 'login' | 'show-policy-consent',
      expectedPrincipalEpoch: number,
    ) => Promise<void>;
    authHarness.currentSavedPlacePrincipalEpoch.mockReturnValue(42);

    await requestAuthHandoff('login', 41);
    await requestAuthHandoff('show-policy-consent', 41);

    expect(authHarness.login).not.toHaveBeenCalled();
    expect(authHarness.prepareSavedPlacePolicyConsent).not.toHaveBeenCalled();
    expect(
      findElements(renderRoot(), (element) => element.type === 'mock-auth-surface'),
    ).toHaveLength(0);
  });

  it('restores MANUAL_ARCHIVE tutorial focus on Archive without leaking it to My Page', () => {
    let root = selectPrimary(renderRoot(), 'archive');
    const archive = findOne(root, (element) => element.type === 'mock-archive');
    (archive.props.onTutorial as () => void)();
    root = renderRoot();
    const tutorial = findOne(root, (element) => element.type === 'mock-share-tutorial');
    nativeHarness.focus.mockClear();
    (tutorial.props.onExit as () => void)();
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-archive')).toHaveLength(1);
    expect(nativeHarness.focus).toHaveBeenCalledOnce();
    expect(nativeHarness.focus).toHaveBeenCalledWith(723);

    nativeHarness.focus.mockClear();
    selectPrimary(root, 'me');
    expect(nativeHarness.focus).not.toHaveBeenCalled();
  });

  it('reopens AUTH directly for an incomplete Archive signup policy handoff', () => {
    let root = selectPrimary(renderRoot(), 'archive');
    authHarness.state = { phase: 'signup-policy-required' };
    authHarness.savedPlaceLibraryAuthMode = 'policy';
    root = renderRoot();

    const archive = findOne(root, (element) => element.type === 'mock-archive');
    (archive.props.onPolicy as () => void)();
    root = renderRoot();

    expect(authHarness.prepareSavedPlacePolicyConsent).not.toHaveBeenCalled();
    expect(findElements(root, (element) => element.type === 'mock-auth-surface')).toHaveLength(1);
  });

  it('retains the same-principal Archive controller, request and scroll state under AUTH', async () => {
    let root = selectPrimary(renderRoot(), 'archive');
    let archive = findOne(root, (element) => element.type === 'mock-archive');
    const controller = archive.props.controller as (typeof archiveHarness.controllers)[number];
    const scrollState = archive.props.scrollState;

    expect(archiveHarness.controllers).toEqual([controller]);
    expect(archiveHarness.screenMounts).toBe(1);
    expect(archiveHarness.initialRequests).toBe(1);

    (archive.props.onPolicy as () => void)();
    await Promise.resolve();
    root = renderRoot();

    expect(findElements(root, (element) => element.type === 'mock-auth-surface')).toHaveLength(1);
    const hiddenPrimary = findOne(
      root,
      (element) =>
        element.type === 'mock-view' &&
        element.props.accessibilityElementsHidden === true &&
        element.props.importantForAccessibility === 'no-hide-descendants',
    );
    archive = findOne(hiddenPrimary, (element) => element.type === 'mock-archive');
    expect(archive.props.controller).toBe(controller);
    expect(archive.props.scrollState).toBe(scrollState);
    expect(archiveHarness.controllers).toHaveLength(1);
    expect(archiveHarness.screenMounts).toBe(1);
    expect(archiveHarness.initialRequests).toBe(1);
    expect(controller.dispose).not.toHaveBeenCalled();

    const authSurface = findOne(root, (element) => element.type === 'mock-auth-surface');
    (authSurface.props.onClose as () => void)();
    root = renderRoot();
    archive = findOne(root, (element) => element.type === 'mock-archive');
    expect(archive.props.controller).toBe(controller);
    expect(archive.props.scrollState).toBe(scrollState);
    expect(archiveHarness.screenMounts).toBe(1);
    expect(archiveHarness.screenUnmounts).toBe(0);
    expect(archiveHarness.initialRequests).toBe(1);
    expect(controller.dispose).not.toHaveBeenCalled();
  });

  it('forwards an opaque Archive detail intent and preserves the exact controller and scroll under it', () => {
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = selectPrimary(renderRoot(), 'archive');
    let archive = findOne(root, (element) => element.type === 'mock-archive');
    const controller = archive.props.controller as (typeof archiveHarness.controllers)[number];
    const scrollState = archive.props.scrollState;
    const opaqueCardId = Object.freeze({ hostile: 'unchanged-root-payload' });

    (
      archive.props.onOpenCardDetail as (
        intent: Readonly<{
          type: 'open-card-detail';
          cardId: unknown;
        }>,
      ) => void
    )({ type: 'open-card-detail', cardId: opaqueCardId });
    root = renderRoot();

    const detail = findOne(root, (element) => element.type === 'mock-saved-place-card-detail');
    expect(detail.props.cardId).toBe(opaqueCardId);
    expect(detail.props.initialPrincipalEpoch).toBe(41);
    const hiddenArchive = findOne(
      root,
      (element) =>
        element.type === 'mock-view' &&
        element.props.pointerEvents === 'none' &&
        element.props.importantForAccessibility === 'no-hide-descendants',
    );
    archive = findOne(hiddenArchive, (element) => element.type === 'mock-archive');
    expect(archive.props.controller).toBe(controller);
    expect(archive.props.scrollState).toBe(scrollState);
    expect(archive.props.visible).toBe(false);
    expect(archiveHarness.screenMounts).toBe(1);
    expect(archiveHarness.initialRequests).toBe(1);
    expect(findElements(root, (element) => element.type === 'mock-bottom-navigation')).toHaveLength(
      0,
    );

    authHarness.state = { phase: 'retryable-error' };
    authHarness.savedPlaceLibraryAuthMode = 'terminal';
    (detail.props.onClose as () => void)();
    root = renderRoot();
    archive = findOne(root, (element) => element.type === 'mock-archive');
    expect(archive.props.authMode).toBe('authenticated');
    expect(archive.props.controller).toBe(controller);
    expect(archive.props.scrollState).toBe(scrollState);
    expect(archive.props.visible).toBe(true);
    expect(archiveHarness.screenUnmounts).toBe(0);
    expect(archiveHarness.initialRequests).toBe(1);
  });

  it('captures the Archive owner at detail activation and freezes only same-epoch refreshes', () => {
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = selectPrimary(renderRoot(), 'archive');
    let archive = findOne(root, (element) => element.type === 'mock-archive');
    const controller = archive.props.controller;

    (archive.props.onOpenCardDetail as (intent: unknown) => void)({
      type: 'open-card-detail',
      cardId: '10000000-0000-4000-8000-000000000149',
    });
    root = renderRoot();
    archive = findOne(root, (element) => element.type === 'mock-archive');
    expect(archive.props.authMode).toBe('authenticated');
    expect(archive.props.controller).toBe(controller);

    authHarness.state = { phase: 'refreshing' };
    authHarness.savedPlaceLibraryAuthMode = 'loading';
    root = renderRoot();
    archive = findOne(root, (element) => element.type === 'mock-archive');
    expect(archive.props.authMode).toBe('authenticated');
    expect(archive.props.controller).toBe(controller);

    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    authHarness.savedPlacePrincipalEpoch = 42;
    root = renderRoot();
    archive = findOne(root, (element) => element.type === 'mock-archive');
    expect(archive.props.authMode).toBe('loading');
    expect(archive.props.controller).not.toBe(controller);
  });

  it('keeps an established visible Archive mounted and active during same-lineage refresh', () => {
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = selectPrimary(renderRoot(), 'archive');
    let archive = findOne(root, (element) => element.type === 'mock-archive');
    const controller = archive.props.controller;
    const scrollState = archive.props.scrollState;

    authHarness.state = { phase: 'refreshing' };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    root = renderRoot();
    archive = findOne(root, (element) => element.type === 'mock-archive');

    expect(archive.props.authMode).toBe('authenticated');
    expect(archive.props.visible).toBe(true);
    expect(archive.props.controller).toBe(controller);
    expect(archive.props.scrollState).toBe(scrollState);
    expect(archiveHarness.initialRequests).toBe(1);
    expect(archiveHarness.screenUnmounts).toBe(0);
  });

  it('does not bless a successor principal when detail activation and login publish together', () => {
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = selectPrimary(renderRoot(), 'archive');
    const archive = findOne(root, (element) => element.type === 'mock-archive');
    const controller = archive.props.controller;

    (archive.props.onOpenCardDetail as (intent: unknown) => void)({
      type: 'open-card-detail',
      cardId: '10000000-0000-4000-8000-000000000149',
    });
    authHarness.savedPlacePrincipalEpoch = 42;
    authHarness.savedPlaceLibraryAuthMode = 'login';
    authHarness.state = { phase: 'anonymous', notice: 'none' };
    root = renderRoot();

    const currentArchive = findOne(root, (element) => element.type === 'mock-archive');
    expect(currentArchive.props.authMode).toBe('login');
    expect(currentArchive.props.controller).not.toBe(controller);
    expect(
      findElements(root, (element) => element.type === 'mock-saved-place-card-detail'),
    ).toHaveLength(0);
  });

  it('replaces the Archive controller and presentation identity when the principal epoch changes', () => {
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = selectPrimary(renderRoot(), 'archive');
    let archive = findOne(root, (element) => element.type === 'mock-archive');
    const originalController = archive.props
      .controller as (typeof archiveHarness.controllers)[number];

    authHarness.savedPlacePrincipalEpoch = 42;
    root = renderRoot();
    archive = findOne(root, (element) => element.type === 'mock-archive');

    expect(archive.props.controller).not.toBe(originalController);
    expect(originalController.dispose).toHaveBeenCalledTimes(1);
    expect(archiveHarness.controllers).toHaveLength(2);
    expect(appSource).toContain('key={savedPlacePrincipalEpoch}');
  });

  it('closes the private detail before a one-way Archive Auth handoff', () => {
    let root = selectPrimary(renderRoot(), 'archive');
    const archive = findOne(root, (element) => element.type === 'mock-archive');
    (archive.props.onOpenCardDetail as (intent: unknown) => void)({
      type: 'open-card-detail',
      cardId: '10000000-0000-4000-8000-000000000149',
    });
    root = renderRoot();
    const detail = findOne(root, (element) => element.type === 'mock-saved-place-card-detail');
    (detail.props.onOpenArchiveAuth as () => void)();
    root = renderRoot();

    expect(
      findElements(root, (element) => element.type === 'mock-saved-place-card-detail'),
    ).toHaveLength(0);
    expect(findElements(root, (element) => element.type === 'mock-auth-surface')).toHaveLength(1);
    expect(archiveHarness.screenUnmounts).toBe(0);
  });

  it('reopens a disposed Naver candidate result once after the foreground session is ready', () => {
    authHarness.placeProfile = 'NAVER_V1';
    authHarness.state = {phase: 'authenticated', policyAcceptanceRequired: false};
    let root = renderRoot();
    let place = findOne(root, node => node.type === 'mock-place-candidate-selection');
    (place.props.onRequestStarted as () => void)();
    root = renderRoot();
    place = findOne(root, node => node.type === 'mock-place-candidate-selection');
    expect(place.props.active).toBe(true);
    authHarness.savedPlaceRuntimeActive = false;
    (place.props.onPreparedResultInvalidated as (target: unknown) => void)({
      jobId: '8d959f5c-e07b-45ca-a549-0818e653639a', owner: 7, epoch: authHarness.placeDataEpoch,
    });
    root = renderRoot();
    expect(findOne(root, node => node.type === 'mock-place-candidate-selection').props.active).toBe(false);
    expect(educationHarness.openResolvedJob).not.toHaveBeenCalled();
    authHarness.savedPlaceRuntimeActive = true;
    renderRoot();
    renderRoot();
    expect(educationHarness.openResolvedJob).toHaveBeenCalledExactlyOnceWith('8d959f5c-e07b-45ca-a549-0818e653639a');
    expect(authHarness.savePlaceCards).not.toHaveBeenCalled();
  });

  it('refreshes the history tab after a same-owner result invalidation without entering the notification queue', async () => {
    authHarness.placeProfile = 'NAVER_V1';
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    const job: RecentExtractionHistoryItem = {
      jobId: '8d959f5c-e07b-45ca-a549-0818e653639a', state: 'READY', sourceId: null,
      platform: 'INSTAGRAM', title: null, thumbnailUrl: null, acceptedAt: '2026-11-21T09:00:00Z', candidateCount: 1,
    };
    const read = vi.fn(async ({ kind }: { kind: 'recent' | 'saved' }) => {
      const page: ExtractionHistoryPage = kind === 'recent'
        ? { schemaVersion: 'extraction-history-page.v1', kind, items: [job], nextCursor: null }
        : { schemaVersion: 'extraction-history-page.v1', kind, items: [], nextCursor: null };
      return { kind: 'page', value: page };
    });
    authHarness.requestExtractionHistory = read;
    authHarness.requestExtractionResult.mockResolvedValue({ kind: 'success', value: { jobId: job.jobId } });
    let root = renderRoot();
    const drawer = () => findOne(root, node => node.type === 'mock-map-home').props.history as MapDrawerHistory;
    drawer().select(true);
    root = renderRoot();
    const list = drawer().render({ active: true, expanded: true, nativeSheet: false, onScroll: () => undefined });
    const session = (list as { props: { session: PostExtractionHistorySession } }).props.session;
    await vi.waitFor(() => expect(session.snapshot().lanes.recent.phase).toBe('ready'));
    session.open(job);
    await vi.waitFor(() => expect(session.snapshot().openingJob).toBeNull());
    expect(authHarness.requestExtractionResult).toHaveBeenCalledTimes(1);

    let place = findOne(root, node => node.type === 'mock-place-candidate-selection');
    (place.props.onRequestStarted as () => void)();
    root = renderRoot();
    place = findOne(root, node => node.type === 'mock-place-candidate-selection');
    expect(place.props.active).toBe(true);
    authHarness.savedPlaceRuntimeActive = false;
    (place.props.onPreparedResultInvalidated as (target: unknown) => void)({
      jobId: job.jobId, owner: authHarness.notificationPrincipalEpoch, epoch: authHarness.placeDataEpoch,
    });
    root = renderRoot();
    expect(findOne(root, node => node.type === 'mock-place-candidate-selection').props.active).toBe(false);
    expect(read).toHaveBeenCalledTimes(2);
    authHarness.savedPlaceRuntimeActive = true;
    root = renderRoot();
    await vi.waitFor(() => expect(read).toHaveBeenCalledTimes(4));
    expect(drawer().selected).toBe(true);
    expect(authHarness.requestExtractionResult).toHaveBeenCalledTimes(1);
    expect(educationHarness.openResolvedJob).not.toHaveBeenCalled();
    expect(educationHarness.markRead).not.toHaveBeenCalled();
  });

  it.each(['owner', 'epoch', 'unavailable'] as const)('returns to the primary screen without reopening a stale %s result', reason => {
    authHarness.placeProfile = 'NAVER_V1';
    authHarness.state = {phase: 'authenticated', policyAcceptanceRequired: false};
    let root = renderRoot();
    let place = findOne(root, node => node.type === 'mock-place-candidate-selection');
    (place.props.onRequestStarted as () => void)();
    root = renderRoot();
    place = findOne(root, node => node.type === 'mock-place-candidate-selection');
    (place.props.onPreparedResultInvalidated as (target: unknown) => void)(reason === 'unavailable' ? null : {
      jobId: '8d959f5c-e07b-45ca-a549-0818e653639a', owner: reason === 'owner' ? 6 : 7,
      epoch: reason === 'epoch' ? '20000000-0000-4000-8000-000000000002' : authHarness.placeDataEpoch,
    });
    root = renderRoot();
    renderRoot();
    expect(findOne(root, node => node.type === 'mock-place-candidate-selection').props.active).toBe(false);
    expect(educationHarness.openResolvedJob).not.toHaveBeenCalled();
  });

  it('round-trips Place login/policy to the same memory-only session without auto-save', () => {
    let root = renderRoot();
    let place = findOne(root, (element) => element.type === 'mock-place-candidate-selection');
    (place.props.onRequestStarted as () => void)();
    root = renderRoot();
    place = findOne(root, (element) => element.type === 'mock-place-candidate-selection');
    expect(place.props.active).toBe(true);

    (place.props.onAuthLoginRequested as () => void)();
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-auth-surface')).toHaveLength(1);
    authHarness.state = {phase: 'authenticated', policyAcceptanceRequired: false};
    returnFromAuth(root, 'map');
    root = renderRoot();
    place = findOne(root, (element) => element.type === 'mock-place-candidate-selection');
    expect(place.props.active).toBe(true);

    (place.props.onAuthPolicyRequested as () => void)();
    root = renderRoot();
    const authSurface = findOne(root, (element) => element.type === 'mock-auth-surface');
    (authSurface.props.onClose as () => void)();
    root = renderRoot();
    expect(
      findOne(root, (element) => element.type === 'mock-place-candidate-selection').props.active,
    ).toBe(true);
    expect(authHarness.savePlaceCards).not.toHaveBeenCalled();

    returnFromAuth(root, 'archive');
    root = renderRoot();
    expect(
      findOne(root, (element) => element.type === 'mock-place-candidate-selection').props.active,
    ).toBe(true);
  });

  it('retains Archive state through candidate cancel and invalidates the same controller once on save', () => {
    authHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    authHarness.savedPlaceLibraryAuthMode = 'authenticated';
    let root = selectPrimary(renderRoot(), 'archive');
    let archive = findOne(root, (element) => element.type === 'mock-archive');
    const controller = archive.props.controller as (typeof archiveHarness.controllers)[number];
    const scrollState = archive.props.scrollState;
    let place = findOne(root, (element) => element.type === 'mock-place-candidate-selection');

    (place.props.onRequestStarted as () => void)();
    root = renderRoot();
    archive = findOne(root, (element) => element.type === 'mock-archive');
    expect(archive.props.controller).toBe(controller);
    expect(archive.props.scrollState).toBe(scrollState);
    expect(archive.props.visible).toBe(false);
    expect(controller.dispose).not.toHaveBeenCalled();

    place = findOne(root, (element) => element.type === 'mock-place-candidate-selection');
    (place.props.onCancelRequest as () => void)();
    root = renderRoot();
    archive = findOne(root, (element) => element.type === 'mock-archive');
    expect(archive.props.controller).toBe(controller);
    expect(archive.props.scrollState).toBe(scrollState);
    expect(archive.props.visible).toBe(true);
    expect(controller.invalidate).not.toHaveBeenCalled();
    expect(archiveHarness.screenMounts).toBe(1);
    expect(archiveHarness.screenUnmounts).toBe(0);

    place = findOne(root, (element) => element.type === 'mock-place-candidate-selection');
    (place.props.onRequestStarted as () => void)();
    root = renderRoot();
    place = findOne(root, (element) => element.type === 'mock-place-candidate-selection');
    (place.props.onSaveCompleted as () => void)();
    root = renderRoot();
    archive = findOne(root, (element) => element.type === 'mock-archive');
    expect(archive.props.controller).toBe(controller);
    expect(archive.props.scrollState).toBe(scrollState);
    expect(archive.props.visible).toBe(true);
    expect(controller.invalidate).toHaveBeenCalledOnce();
    expect(controller.dispose).not.toHaveBeenCalled();
    expect(archiveHarness.screenMounts).toBe(1);
    expect(archiveHarness.screenUnmounts).toBe(0);
  });

  it('uses the same cancel-first Android back path and consumes destructive in-flight phases', () => {
    let root = selectPrimary(renderRoot(), 'me');
    (findOne(root, (element) => element.type === 'mock-my-info').props.onOpenAuth as () => void)();
    root = renderRoot();
    const handlerRegisteredBeforePreparation = nativeHarness.backHandlers.at(-1);

    authHarness.state = { phase: 'preparing-withdrawal' };
    root = renderRoot();
    expect(handlerRegisteredBeforePreparation?.()).toBe(true);
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-auth-surface')).toHaveLength(1);
    expect(nativeHarness.backHandlers.at(-1)?.()).toBe(true);
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-auth-surface')).toHaveLength(1);
    expect(authHarness.cancelWithdrawalConfirmation).not.toHaveBeenCalled();

    authHarness.state = { phase: 'withdrawal-confirmation' };
    authHarness.cancelWithdrawalConfirmation.mockReturnValueOnce(false);
    root = renderRoot();
    expect(nativeHarness.backHandlers.at(-1)?.()).toBe(true);
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-auth-surface')).toHaveLength(1);

    authHarness.cancelWithdrawalConfirmation.mockReturnValueOnce(true);
    expect(nativeHarness.backHandlers.at(-1)?.()).toBe(true);
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-my-info')).toHaveLength(1);
    expect(authHarness.cancelWithdrawalConfirmation).toHaveBeenCalledTimes(2);
  });

  it('preserves the closed NONE callback fallback for recovered auth', () => {
    let root = renderRoot();
    returnFromAuth(root, 'archive');
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-archive')).toHaveLength(1);
  });
});

// Existing scenarios start after entry; expose its callbacks to verify root ownership.
const entryHarness = vi.hoisted(() => ({ props: null as Record<string, any> | null }));
vi.mock('../../app/native-auth-entry', () => ({
  NativeAuthEntry: (props: Record<string, any>) => {
    entryHarness.props = props;
    return props.children;
  },
}));
