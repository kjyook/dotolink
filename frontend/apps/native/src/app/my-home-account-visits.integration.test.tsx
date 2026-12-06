vi.mock('../components/ui/feedback-modal', () => ({ FeedbackModal: 'modal', FeedbackScrollView: 'ScrollView' }));
vi.mock('../components/ui/checkbox-mark', () => ({ CheckboxMark: 'CheckboxMark' }));
import { currentQuests, legacyHome } from '../features/my-home/quest-test-fixture';
vi.mock('../features/product-analytics', () => ({
  mountProductAnalytics: () => () => {},
  productAnalytics: { track: vi.fn() },
}));
const artwork = vi.hoisted(() => ({
  hold: false,
  pending: [] as Array<() => void>,
  refs: [] as Array<{ uri: string; release: ReturnType<typeof vi.fn> }>,
}));
vi.mock('../features/my-home/assets/delivery-native', () => ({
  nativeMyHomeArtworkCache: () => ({
    acquire: async (id: string, scale: number) => {
      if (artwork.hold) await new Promise<void>((resolve) => artwork.pending.push(resolve));
      const file = {
        uri: `file:///verified/${id}.webp`,
        key: `${id}@${scale}`,
        record: { width: 512 * scale, height: 512 * scale },
        release: vi.fn(),
        retain: () => vi.fn(),
      };
      artwork.refs.push(file);
      return file;
    },
  }),
}));
import { nativeAuthShowsBack } from '../features/auth/native-auth-back';
vi.mock('./native-page-stack', () => import('./native-page-stack.test-support'));
vi.mock('../features/notification-education/notification-education-sheet', () => ({
  NotificationEducationSheet: 'mock-education-sheet',
}));
// Metro resolves this lazy require in production; Node uses the same presentation directly.
vi.mock('../features/notification-education', async (original) => {
  const actual = await original<typeof import('../features/notification-education')>();
  const { NotificationEducationPresentation } = await import('../features/notification-education/notification-education');
  const { createElement } = await import('react');
  return { ...actual, NotificationEducation: (props: import('../features/notification-education').NotificationEducationProps) =>
    createElement(props.shareOnly ? NotificationEducationPresentation : actual.NotificationEducation, props) };
});
import type { MentorDemoMapPinPresentation } from '@pinpop/shared';
import type { AnyExtractionJobSelection } from '@pinpop/shared/extraction-job';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import type { SharePreviewController } from '../features/share-intent/share-preview-controller';
import { nativeMentorDemoMapSession } from './mentor-demo-map-session';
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
      frames.forEach((frame) => frame.effects.forEach((effect) => effect.cleanup?.()));
      frames.clear();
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
      const slots = runtime.stateSlots;
      const setValue = (nextValue: T | ((previous: T) => T)) => {
        const previous = slots[index] as T;
        slots[index] =
          typeof nextValue === 'function' ? (nextValue as (value: T) => T)(previous) : nextValue;
      };
      return [runtime.stateSlots[index] as T, setValue] as const;
    },
  };

  // Separate keyed component lifetimes; native effects still run deterministically in Node.
  const frames = new Map<string, { effects: EffectSlot[]; memos: MemoSlot[]; states: unknown[] }>();
  const seen = new Set<string>();
  return Object.assign(runtime, {
    beginTree() {
      seen.clear();
      runtime.beginRender();
    },
    component<T>(key: string, render: () => T): T {
      seen.add(key);
      let frame = frames.get(key);
      if (!frame) {
        frame = { effects: [], memos: [], states: [] };
        frames.set(key, frame);
      }
      const parent = {
        effects: runtime.effectSlots,
        memos: runtime.memoSlots,
        states: runtime.stateSlots,
        effectIndex: runtime.effectIndex,
        memoIndex: runtime.memoIndex,
        stateIndex: runtime.stateIndex,
      };
      runtime.effectSlots = frame.effects;
      runtime.memoSlots = frame.memos;
      runtime.stateSlots = frame.states;
      runtime.beginRender();
      try {
        return render();
      } finally {
        runtime.effectSlots = parent.effects;
        runtime.memoSlots = parent.memos;
        runtime.stateSlots = parent.states;
        runtime.effectIndex = parent.effectIndex;
        runtime.memoIndex = parent.memoIndex;
        runtime.stateIndex = parent.stateIndex;
      }
    },
    endTree() {
      for (const [key, frame] of frames)
        if (!seen.has(key)) {
          frame.effects.forEach((effect) => effect.cleanup?.());
          frames.delete(key);
        }
    },
  });
});
const nativeWalkingRouteRequest = vi.hoisted(() => vi.fn());
const nativeBackHandlers = vi.hoisted(() => [] as Array<() => boolean | null | undefined>);
const walkingRoutePermission = vi.hoisted(() => ({
  begin: vi.fn(),
  currentPrincipalEpoch: vi.fn(),
}));

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    memo: (component: unknown) => component,
    useRef: (value: unknown) => hooks.useState(() => ({ current: value }))[0],
    useLayoutEffect: hooks.useEffect,
    useCallback: hooks.useCallback,
    useEffect: hooks.useEffect,
    useSyncExternalStore: (_: unknown, snapshot: () => unknown) => snapshot(),
    useMemo: hooks.useMemo,
    useState: hooks.useState,
  };
});

vi.mock('react-native', () => ({
  TextInput: 'mock-text-input',
  KeyboardAvoidingView: 'mock-keyboard-avoiding-view',
  AppState: { currentState: 'active', addEventListener: vi.fn(() => ({ remove: vi.fn() })) },
  AccessibilityInfo: {
    setAccessibilityFocus: vi.fn(),
    isReduceMotionEnabled: async () => true,
    addEventListener: () => ({ remove: vi.fn() }),
  },
  Alert: { alert: vi.fn() },
  FlatList: 'mock-flat-list',
  ScrollView: 'mock-scroll-view',
  Modal: 'mock-modal',
  Image: { resolveAssetSource: (asset: unknown) => ({ uri: String(asset) }) },
  PixelRatio: { get: () => 2 },
  useWindowDimensions: () => ({ fontScale: 1, width: 390, height: 844 }),
  BackHandler: {
    addEventListener: vi.fn((_event: string, handler: () => boolean | null | undefined) => {
      nativeBackHandlers.push(handler);
      return {
        remove: () => {
          const index = nativeBackHandlers.indexOf(handler);
          if (index >= 0) nativeBackHandlers.splice(index, 1);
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
  Linking: { addEventListener: vi.fn(), getInitialURL: vi.fn(), openURL: vi.fn() },
  Pressable: 'mock-pressable',
  Switch: 'mock-switch',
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

vi.mock('expo-crypto', () => ({
  randomUUID: () => '19500000-0000-4000-8000-000000000002',
}));

vi.mock('../../global.css', () => ({}));
vi.mock('@tanstack/react-query', async (original) => ({
  ...(await original<typeof import('@tanstack/react-query')>()),
  QueryClientProvider: 'mock-query-provider',
}));
vi.mock('./app-error-boundary', () => ({ AppErrorBoundary: 'mock-error-boundary' }));
vi.mock('../components/layout/bottom-navigation', async () => {
  const { createElement, useState } = await import('react');
  return {
    BottomNavigation: (props: any) => {
      const [lifetime] = useState(() => ({}));
      return createElement('mock-bottom-navigation', { ...props, lifetime });
    },
  };
});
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
    snapshot = () => ({ items: this.items });
    subscribe = () => () => {};
    readonly dispose = vi.fn();
    readonly invalidate = vi.fn();
    readonly updatePort = vi.fn();
  },
}));
const homeHarness = vi.hoisted(() => ({
  auth: {} as Record<string, unknown>,
  controllers: [] as any[],
  visitSessions: [] as any[],
}));
// Only Metro's lazy module wrapper is replaced; actual controller/view/scene stay live.
vi.mock('../features/my-home', async (original) => {
  const { createRequire } = require('node:module') as {
    createRequire(path: string): {
      extensions: Record<string, (module: { exports: unknown }, path: string) => void>;
    };
  };
  const assetRequire = createRequire(import.meta.url);
  for (const extension of ['.png', '.jpg', '.webp', '.svg'])
    assetRequire.extensions[extension] = (module, path) => {
      module.exports = path;
    };
  const actual = await original<typeof import('../features/my-home')>();
  const view = await import('../features/my-home/my-home-feature');
  return {
    ...actual,
    NativeMyHomeFeature: view.NativeMyHomeFeature,
    NativeMyHomeSettingsScreen: (await import('../features/my-home/home-settings'))
      .NativeMyHomeSettingsScreen,
    selectNativeMyHomeMapAvatar: (await import('../features/my-home/map-avatar'))
      .selectNativeMyHomeMapAvatar,
    NativeMyHomeController: class extends actual.NativeMyHomeController {
      constructor(...args: ConstructorParameters<typeof actual.NativeMyHomeController>) {
        super(...args);
        homeHarness.controllers.push(this);
      }
    },
  };
});
vi.mock('../features/saved-place-card-detail', async (original) => {
  const actual = await original<typeof import('../features/saved-place-card-detail')>();
  const view = await import('../features/saved-place-card-detail/saved-place-card-detail-feature');
  return {
    ...actual,
    SavedPlaceCardDetailFeature: view.SavedPlaceCardDetailFeature,
    NativeVisitRecordSession: class extends actual.NativeVisitRecordSession {
      constructor(...args: ConstructorParameters<typeof actual.NativeVisitRecordSession>) {
        super(...args);
        homeHarness.visitSessions.push(this);
      }
    },
    SavedPlaceMapDetailPreview: 'mock-map-detail',
  };
});
vi.mock('../features/saved-place-card-detail/native-detail-clipboard', () => ({
  copyNativeSavedPlaceAddress: vi.fn(),
}));
vi.mock('../features/saved-place-card-detail/saved-place-card-detail-screen', async () => {
  const { createElement } = await import('react');
  const { VisitRecordControl } =
    await import('../features/saved-place-card-detail/visit-record-control');
  return {
    SavedPlaceCardDetailScreen: (props: any) =>
      createElement(
        'mock-detail-shell',
        props,
        createElement(VisitRecordControl, {
          state: props.visitRecord,
          enabled: props.auxiliaryActionsEnabled,
          onRecord: props.onRecordVisit,
        }),
      ),
  };
});
vi.mock('../features/auth', () => ({
  NativeAuthProvider: 'mock-auth-provider',
  NativeAuthSurface: 'mock-auth-surface',
  nativeAuthShowsBack: (state: any, residual = false) => nativeAuthShowsBack(state, residual),
  useNativeAuth: () => ({
    requestCommunication: vi.fn(async () => ({
      kind: 'response', status: 200, retryAfterSeconds: null,
      body: { schemaVersion: 1, items: [], nextCursor: null },
    })),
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
vi.mock('../features/app-settings', async (original) => ({
  ...(await original<typeof import('../features/app-settings')>()),
  NativeAppSettingsScreen: (await import('../features/app-settings/settings-screen'))
    .NativeAppSettingsScreen,
}));
// These scenarios start after the separately tested one-second app entry.
vi.mock('../features/app-launch', () => ({
  AppLaunchPresentation: ({ children }: { children: unknown }) => children,
}));
vi.mock('../features/map', () => ({
  MapHomeScreen: 'mock-map-home',
  MapValidationScreen: 'mock-map-validation',
}));
vi.mock('../features/execution-queue', async () => {
  const { createElement, useState } = await import('react');
  return {
    ExecutionQueueScreen: function QueueLifetime(props: Record<string, unknown>) {
      const [lifetime] = useState(() => ({}));
      return createElement('mock-execution-queue', { ...props, lifetime });
    },
    nativeDayRecommendationAvailable: (await import('../features/execution-queue/day-recommendation-availability')).nativeDayRecommendationAvailable,
  };
});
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
  SHARE_TUTORIAL_PRODUCTION_SOCIAL_BACKGROUND: 'mock-tutorial-background',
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
  readonly key?: string | null;
}

function isTestElement(value: unknown): value is TestElement {
  return typeof value === 'object' && value !== null && 'type' in value && 'props' in value;
}

function expand(node: unknown, path = 'tree'): unknown {
  if (Array.isArray(node)) return node.map((child, i) => expand(child, path + '/' + i));
  if (!isTestElement(node)) return node;
  const key =
    path +
    '/' +
    String(node.key ?? '') +
    '/' +
    (typeof node.type === 'function' ? node.type.name : String(node.type));
  if (typeof node.type === 'function')
    return hooks.component(key, () => expand((node.type as Function)(node.props), key + '/result'));
  return { ...node, props: { ...node.props, children: expand(node.props.children, key) } };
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
  hooks.beginTree();
  const tree = expand(App()) as TestElement;
  hooks.endTree();
  return tree;
}

// The only asynchronous/native doubles are transport, image decode and OS surfaces.
const images = vi.hoisted(() => ({
  hold: false,
  pending: [] as Array<() => void>,
  refs: [] as Array<{ uri: string; release: ReturnType<typeof vi.fn> }>,
}));
vi.mock('expo-image', async () => {
  const { createElement } = await import('react');
  return {
    Image: Object.assign((props: any) => createElement('mock-image', props), {
      loadAsync: vi.fn(async (source: { uri: string }) => {
        if (images.hold) await new Promise<void>((resolve) => images.pending.push(resolve));
        const ref = { uri: source.uri, release: vi.fn() };
        images.refs.push(ref);
        return ref;
      }),
    }),
  };
});
vi.mock('react-native-reanimated', () => ({
  default: { View: 'mock-animated-view' },
  cancelAnimation: vi.fn(),
  useAnimatedStyle: (read: Function) => read(),
  useSharedValue: (value: number) => ({ value }),
  withSequence: vi.fn(),
  withTiming: vi.fn(),
}));
vi.mock('../components/layout/feature-header', () => ({
  FeatureHeader: 'mock-header',
  DotoLinkLogo: 'mock-logo',
}));

import { Alert } from 'react-native';
import { readFileSync } from 'node:fs';
import {
  MY_HOME_STARTER_ITEM_IDS,
  createDefaultMyHomeSelection,
} from '@pinpop/shared/my-home-customization';
import { MY_HOME_OFFERS, type MyHomeState } from '@pinpop/shared/my-home-economy';
import { NativeAuthRuntime } from '../features/auth/auth-runtime';
import {
  NativeAuthVault,
  NATIVE_AUTH_INSTALL_MARKER_KEY,
  NATIVE_AUTH_INSTALL_MARKER_VALUE,
} from '../features/auth/auth-vault';
import { NativeMyHomeRequester } from '../features/auth/my-home-request';
import { AuthenticatedNativeSavedPlaceVisitRecordRequester } from '../features/auth/saved-place-visit-record-request';
import { AuthenticatedNativeSavedPlaceVisitStateRequester } from '../features/auth/saved-place-visit-state-request';
import { AuthenticatedNativeSavedPlaceCardDetailRequester } from '../features/auth/saved-place-card-detail-request';
import { AuthenticatedNativeSavedPlaceLibraryRequester } from '../features/auth/saved-place-library-list-request';
import { AuthenticatedNativeSavedPlaceFavoriteRequester } from '../features/auth/saved-place-library-ux-request/request';
import type { NativeMyHomeController } from '../features/my-home';

const CARD = '10000000-0000-4000-8000-000000000149';
const VISIT = '20000000-0000-4000-8000-000000000001';
const TIMESTAMP = '2026-10-03T01:00:00.000000Z';
const CALLBACK = 'https://native.pinpop.example/auth/kakao/native';
const NOW = Date.parse('2026-10-03T01:00:00Z');
const tokens = (owner: 'A' | 'B') => ({
  kind: 'session-issued' as const,
  accessToken: `pp_at_v1.${owner.repeat(42)}A`,
  refreshToken: `pp_rt_v1.${owner.repeat(42)}A`,
  accessExpiresAt: '2026-10-03T01:15:00Z',
  refreshIdleExpiresAt: '2026-10-10T01:00:00Z',
  sessionAbsoluteExpiresAt: '2026-11-02T01:00:00Z',
});
const state = (balance: number): MyHomeState => ({
  serverTime: '2026-10-03T01:00:00Z',
  catalogVersion: 'my-home-v4',
  economyVersion: 'acorn-v1',
  customization: { revision: 0, selection: createDefaultMyHomeSelection() },
  wallet: { balance },
  ownedItemIds: [...MY_HOME_STARTER_ITEM_IDS, 'theme.starry-forest'],
  quests: currentQuests('2026-10-03T01:00:00Z').map((quest) =>
    quest.questId === 'weekly-v2.save' ? { ...quest, progress: 1 } : quest,
  ),
  syncPending: false,
  syncPendingReason: 'NONE',
});
function canonical(body: unknown, status = 200) {
  const json = JSON.stringify(body);
  return new Response(json, {
    status,
    headers: {
      'Content-Type': 'application/json',
      'Content-Length': String(new TextEncoder().encode(json).length),
      'Cache-Control': 'private, no-store, max-age=0',
      Pragma: 'no-cache',
      'X-Content-Type-Options': 'nosniff',
    },
  });
}
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}
async function fixture(logout: () => Promise<void> = async () => undefined) {
  const homeService = { available: true };
  const logoutRequest = vi.fn(logout);
  let owner: 'A' | 'B' = 'A',
    random = 0;
  const accounts = {
    A: { home: state(137), saved: 0, visited: 0, total: 0 },
    B: { home: state(241), saved: 0, visited: 0, total: 0 },
  };
  const reads = new Map<string, ReturnType<typeof deferred<Response>>>();
  const calls: Array<{
    owner: 'A' | 'B';
    path: string;
    method: string;
    body: string | undefined;
    key: string | null;
  }> = [];
  const fetch = vi.fn(async (input: string | URL | Request, init?: RequestInit) => {
    const token = new Headers(init?.headers).get('Authorization');
    const dispatchedOwner =
      token === `Bearer ${tokens('A').accessToken}`
        ? 'A'
        : token === `Bearer ${tokens('B').accessToken}`
          ? 'B'
          : null;
    if (!dispatchedOwner) throw new Error('Missing synthetic authenticated owner');
    const url = new URL(String(input)),
      path = url.pathname,
      method = init?.method ?? 'GET';
    const account = accounts[dispatchedOwner];
    calls.push({
      owner: dispatchedOwner,
      path,
      method,
      body: init?.body as string | undefined,
      key: new Headers(init?.headers).get('Idempotency-Key'),
    });
    const held = reads.get(dispatchedOwner + ':' + path);
    if (held) {
      reads.delete(dispatchedOwner + ':' + path);
      return held.promise;
    }
    if (!homeService.available && path.startsWith('/api/v1/me/home'))
      return canonical({ code: 'HOME_UNAVAILABLE', retryable: true }, 503);
    if (path.endsWith('/home/catalog'))
      return canonical({
        catalogVersion: 'my-home-v4',
        economyVersion: 'acorn-v1',
        offers: MY_HOME_OFFERS,
      });
    if (path.endsWith('/home/attendance'))
      return canonical({
        requestId: JSON.parse(String(init?.body)).requestId,
        outcome: 'ALREADY_GRANTED',
        amount: 0,
        home: legacyHome(account.home),
      });
    if (path.endsWith('/me/home')) return canonical(account.home);
    if (path.endsWith('/recent-visits'))
      return canonical({
        schemaVersion: 'pinpop-saved-place-recent-visits.v1',
        totalVisitCount: account.total,
        visits: account.total
          ? [
              {
                visitId: VISIT,
                cardId: CARD,
                displayName: '직접 입력한 작은 숲',
                visitedAt: TIMESTAMP,
              },
            ]
          : [],
      });
    if (path.endsWith('/saved-place-library'))
      return canonical({
        schemaVersion: 'pinpop-saved-place-library.v2',
        query: {
          category: 'ALL',
          favoriteOnly: false,
          execution: 'ALL',
          sort: 'RECENT',
          timeZone: 'Asia/Seoul',
          weekStart: '2026-09-28',
          weekEndExclusive: '2026-10-05',
        },
        library: { activeTotal: account.saved },
        counts: {
          total: account.saved,
          pending: account.saved - account.visited,
          thisWeek: 0,
          visited: account.visited,
        },
        items: [],
        page: { limit: 1, nextCursor: null },
      });
    if (path.endsWith('/visits') && method === 'POST') {
      account.visited = 1;
      account.total++;
      return canonical({
        schemaVersion: 'pinpop-saved-place-visit-record.v1',
        visit: {
          visitId: VISIT,
          visitCount: account.total,
          lastVisitedAt: TIMESTAMP,
          executionStatus: 'VISITED',
          completedPlanRevision: null,
        },
      });
    }
    if (path.endsWith('/favorite'))
      return canonical({
        schemaVersion: 'pinpop-saved-place-library-favorite.v1',
        cardId: CARD,
        favorite: false,
        revision: 2,
      });
    if (path.endsWith('/visit-state'))
      return canonical({
        schemaVersion: 'pinpop-saved-place-visit-state.v1',
        cardId: CARD,
        visitCount: account.total,
        lastVisitedAt: account.total ? TIMESTAMP : null,
        nextPlannedForDate: null,
        planId: null,
        planRevision: null,
      });
    if (path.endsWith('/' + CARD)) {
      const old = JSON.parse(
        readFileSync(
          new URL(
            '../../../../packages/shared/src/saved-place-card-query/fixtures/detail-v2-ready.json',
            import.meta.url,
          ),
          'utf8',
        ),
      );
      return canonical({
        schemaVersion: 'pinpop-saved-place-card-detail.v3',
        origin: 'USER_CONFIRMED',
        sourceInformation: null,
        detail: {
          card: old.card,
          source: { url: 'https://www.instagram.com/p/DemoPlace2X/', platform: 'INSTAGRAM' },
          place: {
            kind: 'USER_CONFIRMED',
            name: '직접 입력한 작은 숲',
            address: '서울 성동구',
            longitude: '127.000000000000000',
            latitude: '37.000000000000000',
            confirmedAt: old.card.savedAt,
          },
          privateNote: '직접 기록한 장소',
        },
      });
    }
    throw new Error('Unexpected synthetic request: ' + method + ' ' + path);
  }) as unknown as typeof globalThis.fetch;
  const transport = { apiOrigin: 'https://api.pinpop.test', fetch };
  const secure = new Map<string, string>();
  const marker = new Map([[NATIVE_AUTH_INSTALL_MARKER_KEY, NATIVE_AUTH_INSTALL_MARKER_VALUE]]);
  const store = (map: Map<string, string>) => ({
    read: async (key: string) => map.get(key) ?? null,
    write: async (key: string, value: string) => {
      map.set(key, value);
    },
    remove: async (key: string) => {
      map.delete(key);
    },
  });
  const vault = new NativeAuthVault(
    { ...store(secure), isAvailable: async () => true },
    store(marker),
  );
  const runtime = new NativeAuthRuntime({
    api: {
      bootstrap: async () => ({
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
      }),
      startLogin: async () => ({
        authorizationUrl:
          'https://kauth.kakao.com/oauth/authorize?state=fixture&code_challenge=fixture',
        expiresAt: '2026-10-03T01:10:00Z',
      }),
      exchangeTicket: async () => tokens(owner),
      refresh: async () => tokens(owner),
      confirm: async () => undefined,
      me: async () => ({
        schemaVersion: '1',
        state: 'authenticated',
        provider: 'kakao',
        policyAcceptanceRequired: false,
      }),
      logout: logoutRequest,
    } as never,
    browser: { openAuthorization: async () => 'opened', openPolicy: async () => undefined },
    crypto: {
      randomBytes: async (length) => new Uint8Array(length).fill(++random),
      sha256: async () => new Uint8Array(32).fill(random),
    },
    callbackUri: CALLBACK,
    now: () => NOW,
    webOrigin: 'https://pinpop.example',
    vault,
    savedPlaceRequester: { request: vi.fn() } as never,
    savedPlaceDetailRequester: new AuthenticatedNativeSavedPlaceCardDetailRequester(transport),
    savedPlaceLibraryRequester: new AuthenticatedNativeSavedPlaceLibraryRequester(transport),
    savedPlaceFavoriteRequester: new AuthenticatedNativeSavedPlaceFavoriteRequester(transport),
    savedPlaceVisitRequester: new AuthenticatedNativeSavedPlaceVisitStateRequester(transport),
    savedPlaceVisitRecordRequester: new AuthenticatedNativeSavedPlaceVisitRecordRequester(
      transport,
    ),
    myHomeRequester: new NativeMyHomeRequester(transport),
  });
  const bind = () => {
    homeHarness.auth = {
      state: runtime.getSnapshot(),
      savedPlaceRuntimeActive: runtime.getSnapshot().phase === 'authenticated',
      savedPlaceLibraryAuthMode: 'authenticated',
      savedPlacePrincipalEpoch: runtime.getSavedPlacePrincipalEpoch(),
      notificationPrincipalEpoch: runtime.getNotificationPrincipalEpoch(),
      principalBindingEpoch: runtime.getSavedPlacePrincipalEpoch(),
      currentSavedPlacePrincipalEpoch: runtime.getSavedPlacePrincipalEpoch,
      currentMyHomePrincipalEpoch: runtime.getNotificationPrincipalEpoch,
      ...Object.fromEntries(
        [
          'requestMyHome',
          'requestSavedPlaceRecentVisits',
          'requestSavedPlaceLibrary',
          'requestSavedPlaceVisitRecord',
          'requestSavedPlaceCardDetail',
          'requestSavedPlaceFavoriteState',
          'requestSavedPlaceFavorite',
          'requestSavedPlaceVisitState',
          'createSavedPlaceLibraryIdempotencyKey',
          'refreshSavedPlaceSession',
          'reloadSavedPlaceSession',
          'confirmSavedPlaceSession',
          'logout',
        ].map((key) => [key, (runtime as any)[key].bind(runtime)]),
      ),
    };
  };
  const login = async () => {
    await runtime.startLogin('me');
    await runtime.handleLink(`${CALLBACK}#ticket=pp_nt_v1.${owner.repeat(42)}A&return=me`);
    expect(runtime.getSnapshot().phase).toBe('authenticated');
    bind();
  };
  await runtime.boot();
  await login();
  return {
    homeService,
    runtime,
    logoutRequest,
    accounts,
    calls,
    reads,
    bind,
    async switchOwner() {
      await runtime.logout('current');
      bind();
      renderRoot();
      owner = 'B';
      await login();
    },
  };
}
async function settle() {
  for (let i = 0; i < 8; i++) {
    await new Promise((resolve) => setTimeout(resolve, 0));
    renderRoot();
  }
}
function byLabel(root: unknown, label: string) {
  const matches = all(root).filter(
    (node) => node.props.accessibilityLabel === label || node.props.label === label,
  );
  expect(matches).toHaveLength(1);
  return matches[0]!;
}
function all(root: unknown): TestElement[] {
  const nodes: TestElement[] = [];
  const walk = (value: unknown) => {
    if (Array.isArray(value)) value.forEach(walk);
    else if (isTestElement(value)) {
      nodes.push(value);
      walk(value.props.children);
    }
  };
  walk(root);
  return nodes;
}
const controller = () => homeHarness.controllers.at(-1) as NativeMyHomeController;
const press = (element: TestElement) => (element.props.onPress as () => void)();
const renderedText = (root: unknown): string => {
  if (typeof root === 'string' || typeof root === 'number') return String(root);
  if (Array.isArray(root)) return root.map(renderedText).join('|');
  return isTestElement(root) ? renderedText(root.props.children) : '';
};
async function openHome() {
  (findOne(renderRoot(), 'mock-bottom-navigation').props.onSelect as (route: string) => void)('me');
  await settle();
  expect(controller().snapshot().phase).toBe('ready');
  return renderRoot();
}
beforeEach(() => {
  hooks.reset();
  homeHarness.auth = {};
  homeHarness.controllers = [];
  homeHarness.visitSessions = [];
  images.hold = false;
  images.pending = [];
  images.refs = [];
  artwork.hold = false;
  artwork.pending = [];
  artwork.refs = [];
  nativeMentorDemoMapSession.returnToMap();
  vi.clearAllMocks();
  vi.stubEnv('EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED', '1');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED', 'true');
});
afterEach(() => {
  hooks.reset();
  images.hold = false;
  images.pending.splice(0).forEach((resolve) => resolve());
  artwork.hold = false;
  artwork.pending.splice(0).forEach((resolve) => resolve());
  vi.unstubAllEnvs();
});

describe('production App MyHome owner and manual visit integration', () => {
  it('preserves legacy settings and help during server rollback and recovers via explicit retry', async () => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_ANNOUNCEMENTS_ENABLED', 'true');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_SUPPORT_ENABLED', 'true');
    const subject = await fixture();
    subject.homeService.available = false;
    (findOne(renderRoot(), 'mock-bottom-navigation').props.onSelect as (route: string) => void)(
      'me',
    );
    await settle();
    expect(controller().snapshot().phase).toBe('unavailable');
    const fallback = renderRoot();
    const legacy = findOne(fallback, 'mock-my-info');
    for (const callback of [
      'onOpenAuth',
      'onOpenSettings',
      'onOpenShareTutorial',
      'onOpenSupport',
      'onRetryMyHome',
    ])
      expect(legacy.props[callback]).toBeTypeOf('function');
    findOne(fallback, 'mock-bottom-navigation');
    const count = subject.calls.length;
    renderRoot();
    renderRoot();
    expect(subject.calls).toHaveLength(count);
    expect(
      subject.calls.some(
        (call) => call.path.startsWith('/api/v1/me/home') && call.method !== 'GET',
      ),
    ).toBe(false);

    subject.homeService.available = true;
    (legacy.props.onRetryMyHome as () => void)();
    await settle();
    expect(controller().snapshot().phase).toBe('ready');
    expect(findElements(renderRoot(), 'mock-my-info')).toHaveLength(0);
  });

  it.each(['Close', 'Android Back'])(
    'blocks %s during pending MyHome logout and keeps the auth screen through completion',
    async (dismissal) => {
      const response = deferred<void>();
      const subject = await fixture(() => response.promise);
      const root = await openHome();
      press(byLabel(root, '설정 열기'));
      press(byLabel(renderRoot(), '로그아웃'));
      expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
      expect(all(renderRoot()).some((node) => node.type === 'mock-auth-surface')).toBe(false);

      const alert = vi.mocked(Alert.alert).mock.calls.at(-1)!;
      alert[2]!.find((button) => button.text === '로그아웃')!.onPress!();
      const logoutFlight = subject.runtime.logout('current');
      await settle();
      subject.bind();
      expect(subject.runtime.getSnapshot().phase).toBe('logging-out');
      expect(subject.logoutRequest).toHaveBeenCalledOnce();
      const pending = renderRoot();
      expect(findOne(pending, 'mock-auth-surface').props.presentationGeneration).toBe(1);
      expect(findOne(pending, 'mock-auth-surface').props.closeDisabled).toBe(true);
      expect(
        all(pending).find((node) => node.props.testID === 'primary-navigation')?.props
          .pointerEvents,
      ).toBe('none');
      expect(all(pending).some((node) => node.type === 'mock-map-home')).toBe(false);

      const dismiss = (tree: TestElement) => {
        if (dismissal === 'Close') {
          (findOne(tree, 'mock-auth-surface').props.onClose as () => void)();
        } else {
          expect(nativeBackHandlers.at(-1)).toBeTypeOf('function');
          expect(nativeBackHandlers.at(-1)!()).toBe(true);
        }
      };
      dismiss(pending);
      const stillPending = renderRoot();
      expect(findOne(stillPending, 'mock-auth-surface').props.presentationGeneration).toBe(1);
      expect(
        all(stillPending).find((node) => node.props.testID === 'primary-navigation')?.props
          .pointerEvents,
      ).toBe('none');
      expect(all(stillPending).some((node) => node.type === 'mock-map-home')).toBe(false);
      expect(subject.runtime.getSnapshot().phase).toBe('logging-out');

      response.resolve();
      await logoutFlight;
      subject.bind();
      expect(subject.runtime.getSnapshot()).toEqual({
        phase: 'anonymous',
        notice: 'signed-out',
      });
      const completed = renderRoot();
      expect(findOne(completed, 'mock-auth-surface').props.presentationGeneration).toBe(1);
      expect(findOne(completed, 'mock-auth-surface').props.closeDisabled).toBe(true);
      expect(
        all(completed).find((node) => node.props.testID === 'primary-navigation')?.props
          .pointerEvents,
      ).toBe('none');
      expect(all(completed).some((node) => node.type === 'mock-map-home')).toBe(false);
      expect(subject.logoutRequest).toHaveBeenCalledOnce();

      dismiss(completed);
      const dismissed = renderRoot();
      expect(all(dismissed).some((node) => node.type === 'mock-auth-surface')).toBe(true);
      expect(all(dismissed).some((node) => node.type === 'mock-map-home')).toBe(false);
    },
  );

  it('discards pending and displayed map avatar leases across actual background binding invalidation', async () => {
    artwork.hold = true;
    const subject = await fixture();
    await settle();
    const avatar = () => findOne(renderRoot(), 'mock-map-home').props.userLocationAvatar;
    expect(artwork.pending).toHaveLength(1);
    const owner = subject.runtime.getNotificationPrincipalEpoch();
    const background = () => {
      const lease = subject.runtime.invalidatePrincipalBindings();
      subject.bind();
      homeHarness.auth.savedPlaceRuntimeActive = false;
      renderRoot();
      expect(subject.runtime.getNotificationPrincipalEpoch()).toBe(owner);
      expect(avatar()).toBeNull();
      return lease;
    };
    const lease = background();
    artwork.hold = false;
    artwork.pending.splice(0).forEach((resolve) => resolve());
    await settle();
    expect(artwork.refs).toHaveLength(1);
    expect(artwork.refs[0]!.release).toHaveBeenCalledOnce();
    expect(avatar()).toBeNull();
    await subject.runtime.onForeground(lease);
    subject.bind();
    expect(avatar()).toBeNull();
    await settle();
    expect(artwork.refs).toHaveLength(2);
    expect(avatar()).toMatchObject({ source: { uri: artwork.refs[1]!.uri } });
    background();
    expect(artwork.refs[1]!.release).toHaveBeenCalledOnce();
  });

  it('shows the committed map avatar through previews and owner changes without extra requests', async () => {
    const subject = await fixture();
    await settle();
    const avatar = () =>
      findOne(renderRoot(), 'mock-map-home').props.userLocationAvatar as
        | {
            id: string;
            width: number;
            pixelRatio: number;
          }
        | undefined;
    const baseline = avatar();
    expect(baseline?.id).toContain('avatar.acorn.none');
    expect(baseline!.width / baseline!.pixelRatio).toBe(64);
    const before = subject.calls.length;
    controller().open('avatar');
    controller().select({ type: 'select', itemId: 'body.blueberry' });
    expect(controller().snapshot().draft?.bodyId).toBe('body.blueberry');
    expect(avatar()).toEqual(baseline);
    expect(subject.calls).toHaveLength(before);

    subject.accounts.A.home = {
      ...subject.accounts.A.home,
      ownedItemIds: [...subject.accounts.A.home.ownedItemIds, 'outfit.cloud-bunny'],
      customization: {
        ...subject.accounts.A.home.customization,
        selection: {
          ...subject.accounts.A.home.customization.selection,
          outfitId: 'outfit.cloud-bunny',
        },
      },
    };
    await controller().refresh(false);
    expect(avatar()).toBeNull();
    await settle();
    expect(avatar()?.id).toContain('avatar.acorn.cloud-bunny');
    expect(avatar()?.id).not.toContain('blueberry');

    await subject.runtime.logout('current');
    subject.bind();
    expect(avatar()).toBeNull();
    subject.accounts.B.home = {
      ...subject.accounts.B.home,
      ownedItemIds: [...subject.accounts.B.home.ownedItemIds, 'body.blueberry'],
      customization: {
        ...subject.accounts.B.home.customization,
        selection: {
          ...subject.accounts.B.home.customization.selection,
          bodyId: 'body.blueberry',
        },
      },
    };
    await subject.switchOwner();
    await settle();
    expect(avatar()?.id).toContain('avatar.blueberry.none');
    expect(avatar()?.id).not.toContain('cloud-bunny');
  });

  it('refreshes saved/manual visits and paws without automatic wallet or quest effects, and explains eligibility', async () => {
    const subject = await fixture();
    await openHome();
    const baseline = structuredClone(controller().snapshot().home!);
    // The external save transport has committed a manual card; invoke the actual App save completion callback.
    subject.accounts.A.saved = 1;
    (findOne(renderRoot(), 'mock-place-candidate-selection').props.onSaveCompleted as () => void)();
    await settle();
    expect(controller().snapshot().counts).toEqual({ saved: 1, visited: 0 });
    expect(controller().snapshot().recentVisits?.totalVisitCount).toBe(0);
    // First visit opens the real public detail from Archive; it need not already be in recent visits.
    (findOne(renderRoot(), 'mock-bottom-navigation').props.onSelect as (route: string) => void)(
      'archive',
    );
    (findOne(renderRoot(), 'mock-archive').props.onOpenCardDetail as (intent: object) => void)({
      cardId: CARD,
    });
    await settle();
    expect(findOne(renderRoot(), 'mock-detail-shell').props.auxiliaryActionsEnabled).toBe(true);
    press(byLabel(renderRoot(), '방문 완료 기록하기'));
    const alert = vi.mocked(Alert.alert).mock.calls.at(-1)!;
    expect(alert[1]).toContain('보상은 카카오 장소만 대상');
    (alert[2]!.find((button) => button.text === '방문 완료')!.onPress as () => void)();
    await settle();
    expect(controller().snapshot().counts).toEqual({ saved: 1, visited: 1 });
    expect(controller().snapshot().recentVisits?.totalVisitCount).toBe(1);
    expect(controller().snapshot().home!.wallet).toEqual(baseline.wallet);
    expect(controller().snapshot().home!.quests).toEqual(baseline.quests);
    const post = subject.calls.filter(
      (call) => call.path.endsWith('/visits') && call.method === 'POST',
    );
    expect(post).toHaveLength(1);
    expect(post[0]!.body).toBe('{"completionMethod":"USER_CONFIRMED"}');
    expect(post[0]!.key).toMatch(/^[0-9a-f-]{36}$/);
    expect(
      subject.calls.filter((call) => /purchases|quest-claims|customization/.test(call.path)),
    ).toEqual([]);
    (findOne(renderRoot(), 'mock-detail-shell').props.onBack as () => void)();
    await settle();
    await openHome();
    expect(all(renderRoot()).some((node) => node.props.testID === 'visit-footprint-board')).toBe(
      false,
    );
    press(byLabel(renderRoot(), '방문'));
    await settle();
    expect(renderedText(renderRoot())).toContain('1 / 10');
    const board = all(renderRoot()).find((node) => node.props.testID === 'visit-footprint-board')!;
    expect(all(board).filter((node) => node.props.testID === 'visit-paw-filled')).toHaveLength(1);
    controller().discard();
    await settle();
    press(byLabel(renderRoot(), '퀘스트'));
    await settle();
    expect(renderedText(renderRoot())).toContain('직접 입력한 장소는 방문 기록에 반영돼요.');
  });

  it('clears A drafts, pending receipt/read/decode across actual logout and B login', async () => {
    const subject = await fixture();
    images.hold = true;
    await openHome();
    const first = controller();
    expect(images.pending.length).toBeGreaterThan(0);
    first.open('avatar');
    first.select({ type: 'select', itemId: 'body.blueberry' });
    expect(first.snapshot().draft).not.toBeNull();
    const lateHome = deferred<Response>(),
      lateRecent = deferred<Response>(),
      lateWrite = deferred<Response>(),
      lateVisit = deferred<Response>();
    subject.reads.set('A:/api/v1/me/home', lateHome);
    subject.reads.set('A:/api/v2/saved-place-library/recent-visits', lateRecent);
    const reading = first.refresh();
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(subject.reads.has('A:/api/v1/me/home')).toBe(false);
    expect(subject.reads.has('A:/api/v2/saved-place-library/recent-visits')).toBe(false);
    // Pending home mutation also exercises the auth and controller cancellation fence.
    subject.reads.set('A:/api/v1/me/home/purchases', lateWrite);
    const writing = first.purchase('theme.sunny-forest');
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(subject.reads.has('A:/api/v1/me/home/purchases')).toBe(false);
    const purchaseId = JSON.parse(
      subject.calls.filter((call) => call.path.endsWith('/purchases')).at(-1)!.body!,
    ).requestId;
    const firstSession = homeHarness.visitSessions.at(-1)!;
    const record = firstSession.forCard(CARD),
      changed = vi.fn();
    record.activate(true, changed);
    subject.reads.set('A:/api/v1/saved-place-cards/' + CARD + '/visits', lateVisit);
    const visiting = record.record();
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(subject.reads.has('A:/api/v1/saved-place-cards/' + CARD + '/visits')).toBe(false);
    await subject.switchOwner();
    images.hold = false;
    await settle();
    const second = controller();
    expect(second).not.toBe(first);
    expect(first.snapshot()).toMatchObject({
      home: null,
      draft: null,
      recentVisits: null,
      mutation: 'idle',
    });
    expect(() => firstSession.forCard(CARD)).toThrow('Disposed');
    expect(second.snapshot().home?.wallet.balance).toBe(241);
    const before = structuredClone(second.snapshot());
    lateHome.resolve(canonical(subject.accounts.A.home));
    lateRecent.resolve(
      canonical({
        schemaVersion: 'pinpop-saved-place-recent-visits.v1',
        totalVisitCount: 99,
        visits: [],
      }),
    );
    lateWrite.resolve(
      canonical({
        requestId: purchaseId,
        outcome: 'PURCHASED',
        chargedAmount: 100,
        home: {
          ...legacyHome(subject.accounts.A.home),
          wallet: { balance: 97 },
          ownedItemIds: [...subject.accounts.A.home.ownedItemIds, 'theme.sunny-forest'],
        },
      }),
    );
    lateVisit.resolve(
      canonical({
        schemaVersion: 'pinpop-saved-place-visit-record.v1',
        visit: {
          visitId: VISIT,
          visitCount: 1,
          lastVisitedAt: TIMESTAMP,
          executionStatus: 'VISITED',
          completedPlanRevision: null,
        },
      }),
    );
    const prior = images.refs.length,
      heldImages = images.pending.length;
    expect(heldImages).toBeGreaterThan(0);
    images.pending.splice(0).forEach((resolve) => resolve());
    await Promise.all([reading, writing, visiting]);
    await settle();
    expect(second.snapshot()).toEqual(before);
    expect(changed).not.toHaveBeenCalled();
    expect(images.refs.slice(prior)).toHaveLength(heldImages);
    expect(images.refs.slice(prior).every((ref) => ref.release.mock.calls.length === 1)).toBe(true);
    const shown = all(renderRoot())
      .filter((node) => node.type === 'mock-image')
      .map((node) => node.props.source);
    expect(shown.some((source) => images.refs.slice(prior).includes(source as never))).toBe(false);
    expect(renderedText(renderRoot())).not.toContain('137');
    expect(
      subject.calls
        .filter((call) => call.owner === 'B')
        .every((call) => !call.path.endsWith('/visits')),
    ).toBe(true);
  });
});

it('retains the primary subtree across actual Auth binding invalidation and replaces it on owner change', async () => {
  vi.stubEnv('EXPO_PUBLIC_PINPOP_SAVED_PLACE_COURSES_ENABLED', '1');
  const subject = await fixture();
  await openHome();
  const queue = () => findOne(renderRoot(), 'mock-execution-queue').props.lifetime;
  const first = queue();
  const owner = subject.runtime.getNotificationPrincipalEpoch();
  const epoch = subject.runtime.getSavedPlacePrincipalEpoch();
  const lease = subject.runtime.invalidatePrincipalBindings(); // NativeAuthProvider's background action.
  subject.bind();
  homeHarness.auth.savedPlaceRuntimeActive = false;
  expect(subject.runtime.getSavedPlacePrincipalEpoch()).not.toBe(epoch);
  expect(subject.runtime.getNotificationPrincipalEpoch()).toBe(owner);
  expect(queue()).toBe(first);
  await subject.runtime.onForeground(lease);
  subject.bind();
  expect(queue()).toBe(first);
  await subject.switchOwner();
  expect(queue()).not.toBe(first);
});

it('keeps bottom navigation hidden after permissions close into retained MyHome settings', async () => {
  await fixture();
  press(byLabel(await openHome(), '설정 열기'));
  await settle();
  press(byLabel(renderRoot(), '알림 및 권한 설정'));
  await settle();
  const permission = all(renderRoot()).find((n) => n.props.title === '알림 및 권한 설정')?.props
    .leading as TestElement;
  expect(permission).toBeDefined();
  press(permission!);
  await settle();
  expect(controller().snapshot().page).toBe('settings');
  expect(
    all(renderRoot()).find((n) => n.props.testID === 'primary-navigation')?.props.pointerEvents,
  ).toBe('none');
  controller().open('home');
  await settle();
  expect(all(renderRoot()).some((n) => n.type === 'mock-bottom-navigation')).toBe(true);
});

it('opens the shared settings menu from map and retains it through permissions and account return', async () => {
  await fixture();
  const initialBar = findOne(renderRoot(), 'mock-bottom-navigation').props.lifetime;
  const map = findOne(renderRoot(), 'mock-map-home');
  const trailing = expand(map.props.headerTrailing);
  const gear = all(trailing).find((n) => n.props.testID === 'map-home-settings-control')!;
  press(gear);
  await settle();
  let tree = renderRoot();
  expect(renderedText(tree)).toContain('내 공간은 편안하게,');
  expect(all(tree).find((n) => n.props.testID === 'primary-navigation')?.props.pointerEvents).toBe(
    'none',
  );
  press(byLabel(tree, '알림 및 권한 설정'));
  await settle();
  press(
    all(renderRoot()).find((n) => n.props.title === '알림 및 권한 설정')!.props
      .leading as TestElement,
  );
  await settle();
  expect(
    all(renderRoot()).find((n) => n.props.testID === 'primary-navigation')?.props.pointerEvents,
  ).toBe('none');
  expect(findOne(renderRoot(), 'mock-bottom-navigation').props.lifetime).toBe(initialBar);
  press(byLabel(renderRoot(), '계정 관리'));
  await settle();
  (findOne(renderRoot(), 'mock-auth-surface').props.onClose as () => void)();
  await settle();
  expect(controller().snapshot().page).toBe('home');
  expect(renderedText(renderRoot())).toContain('내 공간은 편안하게,');
  press(all(renderRoot()).find((n) => n.props.title === '설정')!.props.leading as TestElement);
  await settle();
  tree = renderRoot();
  expect(findOne(tree, 'mock-bottom-navigation').props.selectedRoute).toBe('map');
});

it('keeps the MyRoom root navigation mounted behind settings until native Back reveals it', async () => {
  await fixture();
  let root = await openHome();
  const bar = findOne(root, 'mock-bottom-navigation').props.lifetime;
  press(byLabel(root, '설정 열기'));
  await settle();
  root = renderRoot();
  expect(findOne(root, 'mock-bottom-navigation').props.lifetime).toBe(bar);
  expect(all(root).find((n) => n.props.testID === 'primary-navigation')!.props.pointerEvents).toBe(
    'none',
  );
  controller().open('home');
  await settle();
  root = renderRoot();
  expect(findOne(root, 'mock-bottom-navigation').props.lifetime).toBe(bar);
  expect(all(root).find((n) => n.props.testID === 'primary-navigation')!.props.pointerEvents).toBe(
    'auto',
  );
});

it.each(['map', 'me'] as const)(
  'returns from the manual guide to the retained %s settings menu',
  async (route) => {
    await fixture();
    if (route === 'me') {
      press(byLabel(await openHome(), '설정 열기'));
    } else {
      const map = findOne(renderRoot(), 'mock-map-home');
      press(
        all(expand(map.props.headerTrailing)).find(
          (n) => n.props.testID === 'map-home-settings-control',
        )!,
      );
    }
    await settle();
    press(byLabel(renderRoot(), '사용 가이드'));
    await settle();
    (findOne(renderRoot(), 'mock-share-tutorial').props.onExit as () => void)();
    await settle();
    expect(renderedText(renderRoot())).toContain('내 공간은 편안하게,');
    expect(findOne(renderRoot(), 'mock-bottom-navigation').props.selectedRoute).toBe(route);
    expect(
      all(renderRoot()).find((n) => n.props.testID === 'primary-navigation')!.props.pointerEvents,
    ).toBe('none');
    if (route === 'me') expect(controller().snapshot().page).toBe('settings');
  },
);

it.each(['map', 'me'] as const)(
  'replays only sharing from the %s settings CTA and can open it again',
  async (route) => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED', '1');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED', '1');
    await fixture();
    if (route === 'me') press(byLabel(await openHome(), '설정 열기'));
    else {
      const map = findOne(renderRoot(), 'mock-map-home');
      press(all(expand(map.props.headerTrailing)).find(n => n.props.testID === 'map-home-settings-control')!);
    }
    await settle();
    for (let attempt = 0; attempt < 2; attempt++) {
      press(byLabel(renderRoot(), '안내 보기'));
      await settle();
      const guide = findOne(renderRoot(), 'mock-education-sheet');
      expect(guide.props.snapshot).toMatchObject({ visible: true, step: 'share' });
      (guide.props.onDismiss as () => void)();
      await settle();
      const closing = findOne(renderRoot(), 'mock-education-sheet');
      expect(closing.props.snapshot).toMatchObject({ visible: false, presentation: null });
      (closing.props.onModalDismissed as () => void)();
      await settle();
      expect(findElements(renderRoot(), 'mock-education-sheet')).toHaveLength(0);
      expect(renderedText(renderRoot())).toContain('내 공간은 편안하게,');
      expect(findOne(renderRoot(), 'mock-bottom-navigation').props.selectedRoute).toBe(route);
    }
  },
);

it('opens the existing inquiry sheet over announcements and retains the list after closing', async () => {
  vi.stubEnv('EXPO_PUBLIC_PINPOP_ANNOUNCEMENTS_ENABLED', 'true');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_SUPPORT_ENABLED', 'true');
  await fixture();
  const map = findOne(renderRoot(), 'mock-map-home');
  press(byLabel(expand(map.props.headerTrailing), '공지사항'));
  await settle();
  press(findElements(renderRoot(), 'mock-button').find(n => n.props.label === '문의하기')!);
  await settle();
  let modal = findElements(renderRoot(), 'mock-modal').find(n => n.props.visible === true);
  expect(modal).toBeDefined();
  expect(modal!.props.animationType).toBe('slide');
  expect(renderedText(modal)).toContain('문의 작성');
  expect(renderedText(modal)).toContain('내 문의');
  expect(all(modal).some(n => n.props.accessibilityLabel === '문의 제목')).toBe(true);
  press(byLabel(modal, '문의 닫기'));
  await settle();
  modal = findElements(renderRoot(), 'mock-modal').find(n => n.props.visible === false);
  (modal!.props.onDismiss as () => void)();
  await settle();
  expect(all(renderRoot()).some(n => n.props.title === '공지사항')).toBe(true);
  expect(findElements(renderRoot(), 'mock-button').find(n => n.props.label === '문의하기')).toBeDefined();
});

// Cold authentication entry is exercised separately with real React effects.
vi.mock('./native-auth-entry', () => ({
  NativeAuthEntry: ({ children }: { children: unknown }) => children,
}));
