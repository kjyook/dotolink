vi.mock('../../components/ui/feedback-motion', () => ({ FeedbackMotionProvider: ({ children }: any) => children }));
vi.mock('expo-image', () => ({ Image: 'Image' }));
vi.mock('../../app/native-page-stack', () => import('../../app/native-page-stack.test-support'));
import { beforeEach, describe, expect, it, vi } from 'vitest';

import type { SharePreviewController } from '../share-intent/share-preview-controller';

const hooks = vi.hoisted(() => {
  (globalThis as { __DEV__?: boolean }).__DEV__ = true;
  process.env.EXPO_PUBLIC_PINPOP_DEV_VALIDATION_SURFACE = '';
  process.env.EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED = '1';
  process.env.EXPO_PUBLIC_PINPOP_SHARE_TUTORIAL_REVIEW = '1';

  const runtime = {
    effectCleanups: [] as Array<(() => void) | undefined>,
    stateIndex: 0,
    stateSlots: [] as unknown[],
    beginRender() {
      runtime.stateIndex = 0;
    },
    reset() {
      for (const cleanup of runtime.effectCleanups) {
        cleanup?.();
      }
      runtime.effectCleanups = [];
      runtime.stateSlots = [];
      runtime.beginRender();
    },
    useCallback<T>(callback: T): T {
      return callback;
    },
    useEffect(effect: () => void | (() => void)) {
      const cleanup = effect();
      runtime.effectCleanups.push(typeof cleanup === 'function' ? cleanup : undefined);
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

const incomingShare = vi.hoisted(() => ({
  consume: vi.fn(),
  linkSource: {
    addEventListener: vi.fn(),
    getInitialURL: vi.fn(),
  },
  runtimeStart: vi.fn(() => ({ stop: vi.fn() })),
}));

const controllerHarness = vi.hoisted(() => {
  const controller = {
    activate: vi.fn(),
    beginMatchingCold: vi.fn(),
    beginMatchingWarm: vi.fn(),
    captureColdInitial: vi.fn(),
    closePreview: vi.fn(),
    dispose: vi.fn(),
    getCurrentSnapshot: vi.fn(() => ({ initial: { kind: 'MANUAL_EMPTY' }, revision: 0 })),
    invalidateColdInitial: vi.fn(),
    isColdInitialEligible: vi.fn(),
    openManualPreview: vi.fn(),
    publishOutcome: vi.fn(),
    releaseShareSnapshot: vi.fn(),
    requestCoordinator: {},
    selectMap: vi.fn(),
    subscribe: vi.fn(() => vi.fn()),
  } as unknown as SharePreviewController;

  return { controller };
});

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    useCallback: hooks.useCallback,
    useEffect: hooks.useEffect,
    useState: hooks.useState,
    useSyncExternalStore: (_: unknown, snapshot: () => unknown) => snapshot(),
  };
});

vi.mock('react-native', () => ({
  Platform: { OS: 'ios' },
  AccessibilityInfo: { setAccessibilityFocus: vi.fn() },
  BackHandler: { addEventListener: vi.fn(() => ({ remove: vi.fn() })) },
  InteractionManager: { runAfterInteractions: vi.fn(() => ({ cancel: vi.fn() })) },
  Linking: incomingShare.linkSource,
  StatusBar: 'mock-status-bar',
  StyleSheet: { create: <Value>(value: Value) => value },
  View: 'mock-view',
  findNodeHandle: vi.fn(),
}));

vi.mock('react-native-safe-area-context', () => ({
  SafeAreaProvider: 'mock-safe-area-provider',
  useSafeAreaInsets: () => ({ bottom: 0, left: 0, right: 0, top: 0 }),
}));

vi.mock('@tanstack/react-query', () => ({
  QueryClient: class MockQueryClient {},
  QueryClientProvider: 'mock-query-provider',
}));

vi.mock('@pinpop/design-system/native', () => ({
  nativeLightTokens: {
    color: { borderSubtle: '#000', canvas: '#fff' },
    spacing: { lg: 24, sm: 8 },
  },
}));

vi.mock('../../../global.css', () => ({}));
vi.mock('../../app/app-error-boundary', () => ({ AppErrorBoundary: 'mock-error-boundary' }));
vi.mock('../../components/layout/bottom-navigation', () => ({
  BottomNavigation: 'mock-bottom-navigation',
}));
vi.mock('../../components/layout/use-software-keyboard-visible', () => ({
  useSoftwareKeyboardVisible: () => false,
}));
vi.mock('../../components/ui/toast', () => ({ Toast: 'mock-toast', TransientToast: 'mock-toast' }));
vi.mock('../../components/ui', () => ({
  Button: 'mock-button',
  Surface: 'mock-surface',
  Text: 'mock-text',
}));
vi.mock('../archive', () => ({ ArchiveScreen: 'mock-archive' }));
vi.mock('../auth', () => ({
  NativeAuthProvider: 'mock-auth-provider',
  NativeAuthSurface: 'mock-auth-surface',
}));
vi.mock('../execution-queue', () => ({ ExecutionQueueScreen: 'mock-execution-queue' }));
vi.mock('../extraction-jobs', () => ({
  ExtractionHomeFeed: 'mock-extraction-home-feed',
  ExtractionNotificationScreen: 'mock-notification-screen',
  useExtractionBannerDismissal: () => ({ closed: new Set(), close: vi.fn() }),
  ExtractionNotificationBell: 'mock-extraction-bell',
  ExtractionNotificationSettings: 'mock-extraction-settings',
  useExtractionQueue: () => ({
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
    openResolvedJob: vi.fn(),
    retry: vi.fn(),
    dismiss: vi.fn(),
  }),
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
  useExtractionNotificationResponses: vi.fn(),
}));
vi.mock('../map', () => ({
  MapHomeScreen: 'mock-map-home',
  MapValidationScreen: 'mock-map-validation',
}));
vi.mock('../my-info', () => ({ MyInfoScreen: 'mock-my-info' }));
vi.mock('../place-candidate-selection', () => ({
  PlaceCandidateSelectionApp: 'mock-place-candidate-selection',
  PlaceCandidateTutorialPreview: 'mock-place-candidate-tutorial-preview',
}));
vi.mock('../share-intent/expo-sharing-port', () => ({
  consumeSharedPayloads: incomingShare.consume,
  expoSharingPort: {},
}));
vi.mock('../share-intent/share-entry', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../share-intent/share-entry')>();
  return {
    ...actual,
    startShareEntryRuntime: incomingShare.runtimeStart,
  };
});
vi.mock('../share-intent/share-preview-controller', () => ({
  createSharePreviewController: vi.fn(() => controllerHarness.controller),
}));
vi.mock('../url-preview', () => ({
  INITIAL_URL_PREVIEW_VALIDATION_MODE: 'MAP',
  UrlPreviewScreen: 'mock-url-preview',
  createPreviewRequestCoordinator: vi.fn(() => ({})),
  resetUrlPreviewValidationMode: vi.fn(() => 'MAP'),
  selectUrlPreviewValidationMode: vi.fn((mode: string) => mode),
}));
vi.mock('./index', () => ({
  ShareTutorialReviewHarness: 'mock-share-tutorial-review',
}));

import App from '../../../App';

interface TestElement {
  readonly props: Readonly<Record<string, unknown>>;
  readonly type: unknown;
}

function isTestElement(value: unknown): value is TestElement {
  return typeof value === 'object' && value !== null && 'type' in value && 'props' in value;
}

function expand(node: unknown): unknown {
  if (Array.isArray(node)) {
    return node.map(expand);
  }
  if (!isTestElement(node)) {
    return node;
  }
  if (typeof node.type === 'function') {
    return expand(node.type(node.props));
  }
  return {
    ...node,
    props: {
      ...node.props,
      children: expand(node.props.children),
    },
  };
}

function findElements(root: unknown, predicate: (element: TestElement) => boolean): TestElement[] {
  const matches: TestElement[] = [];
  const visit = (node: unknown) => {
    if (Array.isArray(node)) {
      node.forEach(visit);
      return;
    }
    if (!isTestElement(node)) {
      return;
    }
    if (predicate(node)) {
      matches.push(node);
    }
    visit(node.props.children);
  };
  visit(root);
  return matches;
}

describe('share tutorial app runtime isolation', () => {
  beforeEach(() => {
    hooks.reset();
    vi.clearAllMocks();
  });

  it('does not construct incoming-share intake when tutorial review exclusively owns the root', () => {
    hooks.beginRender();
    const root = expand(App());

    expect(
      findElements(root, (element) => element.type === 'mock-share-tutorial-review'),
    ).toHaveLength(1);
    expect(findElements(root, (element) => element.props.testID === 'app-launch-screen')).toHaveLength(0);
    expect(controllerHarness.controller.dispose).toHaveBeenCalledOnce();
    expect(controllerHarness.controller.activate).not.toHaveBeenCalled();
    expect(controllerHarness.controller.subscribe).not.toHaveBeenCalled();
    expect(incomingShare.runtimeStart).not.toHaveBeenCalled();
    expect(incomingShare.consume).not.toHaveBeenCalled();
    expect(incomingShare.linkSource.addEventListener).not.toHaveBeenCalled();
    expect(incomingShare.linkSource.getInitialURL).not.toHaveBeenCalled();
  });
});

// Cold authentication entry is exercised separately with real React effects.
vi.mock('../../app/native-auth-entry', () => ({
  NativeAuthEntry: ({ children }: { children: unknown }) => children,
}));
