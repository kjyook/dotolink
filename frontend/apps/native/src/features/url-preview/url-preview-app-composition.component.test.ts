vi.mock('../../components/ui/feedback-motion', () => ({ FeedbackMotionProvider: ({ children }: any) => children }));
import { nativeAuthShowsBack } from '../auth/native-auth-back';
vi.mock('expo-image', () => ({ Image: 'Image' }));
vi.mock('../../app/native-page-stack', () => import('../../app/native-page-stack.test-support'));
import { beforeEach, describe, expect, it, vi } from 'vitest';

import type { SharePreviewController } from '../share-intent/share-preview-controller';
import type { PreviewRequestCoordinator } from './preview-request';

const hooks = vi.hoisted(() => {
  (globalThis as { __DEV__?: boolean }).__DEV__ = true;
  process.env.EXPO_PUBLIC_PINPOP_DEV_VALIDATION_SURFACE = 'MAP';
  process.env.EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED = '1';
  process.env.EXPO_PUBLIC_PINPOP_SHARE_TUTORIAL_REVIEW = '1';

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
    shareRuntimeEnabled: undefined as boolean | undefined,
    shareController: undefined as SharePreviewController | undefined,
    stateIndex: 0,
    stateSlots: [] as unknown[],
    beginRender() {
      runtime.effectIndex = 0;
      runtime.memoIndex = 0;
      runtime.stateIndex = 0;
    },
    reset() {
      for (const effect of runtime.effectSlots) {
        effect.cleanup?.();
      }
      runtime.effectSlots = [];
      runtime.memoSlots = [];
      runtime.shareRuntimeEnabled = undefined;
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
      if (unchanged) {
        return;
      }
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
      if (unchanged) {
        return previous.value as T;
      }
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

const nativeHarness = vi.hoisted(() => ({
  auth: {
    acceptCurrentPolicy: vi.fn(async () => undefined),
    cancelLoginRecovery: vi.fn(async () => undefined),
    cancelSignup: vi.fn(async () => undefined),
    cancelWithdrawalConfirmation: vi.fn(() => true),
    clearLocalSession: vi.fn(async () => undefined),
    completeSignup: vi.fn(async () => undefined),
    confirmSavedPlaceSession: vi.fn(async () => 'completed' as const),
    confirmWithdrawal: vi.fn(async () => undefined),
    currentAccessToken: vi.fn(() => `pp_at_v1.${'A'.repeat(43)}`),
    currentSavedPlacePrincipalEpoch: vi.fn(() => 0),
    login: vi.fn(async () => undefined),
    logout: vi.fn(async () => null),
    openPolicy: vi.fn(async () => undefined),
    prepareSavedPlacePolicyConsent: vi.fn(async () => true),
    prepareWithdrawal: vi.fn(async () => null),
    principalBindingEpoch: 0,
    refreshSavedPlaceSession: vi.fn(async () => 'completed' as const),
    reloadSavedPlaceSession: vi.fn(async () => 'completed' as const),
    requestSavedPlaceLibraryList: vi.fn(),
    residualRecovery: null,
    retry: vi.fn(async () => undefined),
    retryResidualCleanup: vi.fn(async () => undefined),
    savePlaceCards: vi.fn(),
    savedPlaceLibraryAuthMode: 'login' as const,
    savedPlacePrincipalEpoch: 0,
    state: { phase: 'anonymous' as const, notice: 'none' as const },
  },
  focus: vi.fn(),
  findNodeHandle: vi.fn(() => 145),
}));

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    useCallback: hooks.useCallback,
    useEffect: hooks.useEffect,
    useLayoutEffect: hooks.useEffect,
    useMemo: hooks.useMemo,
    useState: hooks.useState,
    useSyncExternalStore: (_: unknown, snapshot: () => unknown) => snapshot(),
  };
});
vi.mock('react-native', () => ({
  Platform: { OS: 'android' },
  AccessibilityInfo: {
    setAccessibilityFocus: nativeHarness.focus,
  },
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
  },
  Pressable: 'mock-pressable',
  StatusBar: 'mock-status-bar',
  StyleSheet: { create: (styles: unknown) => styles },
  View: 'mock-view',
  findNodeHandle: nativeHarness.findNodeHandle,
}));
vi.mock('react-native-safe-area-context', () => ({
  SafeAreaProvider: 'mock-safe-area-provider',
  useSafeAreaInsets: () => ({ bottom: 0, left: 0, right: 0, top: 0 }),
}));
vi.mock('@pinpop/design-system/native', () => ({
  nativeLightTokens: {
    color: { borderSubtle: '#000', canvas: '#fff' },
    spacing: { lg: 24, sm: 8 },
  },
}));
vi.mock('../../components/ui/toast', () => ({ Toast: 'mock-toast', TransientToast: 'mock-toast' }));
vi.mock('../../components/ui', () => ({
  Button: 'mock-button',
  Surface: 'mock-surface',
  Text: 'mock-text',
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
vi.mock('../archive', () => ({
  ArchiveScreen: 'mock-archive',
  NativeArchiveListController: class MockNativeArchiveListController {
    readonly items: unknown[] = [];
    snapshot = () => ({items: this.items});
    subscribe = () => () => {};
    dispose() {}
    updatePort() {}
  },
}));
vi.mock('../auth', () => ({
  NativeAuthProvider: 'mock-auth-provider',
  NativeAuthSurface: 'mock-auth-surface',
  nativeAuthShowsBack: (state: any, residual = false) => nativeAuthShowsBack(state, residual),
  useNativeAuth: () => nativeHarness.auth,
}));
vi.mock('../map', () => ({
  MapHomeScreen: 'mock-map-home',
  MapValidationScreen: 'mock-map-validation',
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
  ShareTutorialScreen: 'mock-share-tutorial',
  ShareTutorialReviewHarness: 'mock-share-tutorial-review',
}));
vi.mock('./url-preview-screen', () => ({ UrlPreviewScreen: 'mock-url-preview' }));
vi.mock('../share-intent/expo-sharing-port', () => ({
  consumeSharedPayloads: vi.fn(),
  expoSharingPort: {},
}));
vi.mock('../share-intent/share-entry', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../share-intent/share-entry')>();
  return {
    ...actual,
    startShareEntryRuntime: vi.fn(
      ({ controller, enabled }: { controller: SharePreviewController; enabled: boolean }) => {
        hooks.shareRuntimeEnabled = enabled;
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

function findOne(root: unknown, predicate: (element: TestElement) => boolean): TestElement {
  const matches = findElements(root, predicate);
  expect(matches).toHaveLength(1);
  return matches[0]!;
}

function renderRoot(): TestElement {
  hooks.beginRender();
  return expand(App()) as TestElement;
}

describe('Native URL Preview validation root component wiring', () => {
  beforeEach(() => {
    hooks.reset();
    vi.clearAllMocks();
  });

  it('cold-starts on map, round-trips through Preview, and resets on close', () => {
    let root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-map-validation')).toHaveLength(1);
    expect(findElements(root, (element) => element.type === 'mock-url-preview')).toHaveLength(0);
    expect(
      findElements(root, (element) => element.type === 'mock-share-tutorial-review'),
    ).toHaveLength(0);

    const previewMode = findOne(
      root,
      (element) =>
        element.type === 'mock-button' &&
        element.props.accessibilityLabel === 'URL_PREVIEW URL Preview 모드',
    );
    (previewMode.props.onPress as () => void)();

    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-map-validation')).toHaveLength(0);
    const preview = findOne(root, (element) => element.type === 'mock-url-preview');
    expect(preview.props.initialSnapshot).toEqual({ kind: 'MANUAL_EMPTY' });
    expect(preview.props.onManualInteraction).toBeTypeOf('function');
    const requestCoordinator = preview.props.requestCoordinator;
    (preview.props.onClose as () => void)();

    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-map-validation')).toHaveLength(1);

    const reopen = findOne(
      root,
      (element) =>
        element.type === 'mock-button' &&
        element.props.accessibilityLabel === 'URL_PREVIEW URL Preview 모드',
    );
    (reopen.props.onPress as () => void)();
    root = renderRoot();
    const reopenedPreview = findOne(root, (element) => element.type === 'mock-url-preview');
    expect(reopenedPreview.props.initialSnapshot).toEqual({ kind: 'MANUAL_EMPTY' });
    expect(reopenedPreview.props.requestCoordinator).toBe(requestCoordinator);
  });

  it('keeps the same share controller and listener across primary route transitions (R23)', () => {
    // map -> archive -> incoming share -> close -> map 을 그대로 실행합니다. root shell이
    // primary route 전환에서 remount되면 controller와 listener가 dispose되므로 대기 중인
    // cold intake가 조용히 사라집니다. 그 회귀를 직접 차단합니다.
    let root = renderRoot();
    const controllerBefore = hooks.shareController;
    expect(controllerBefore).toBeDefined();
    expect(hooks.shareRuntimeEnabled).toBe(true);

    const archiveTab = findOne(root, (element) => element.type === 'mock-bottom-navigation');
    (archiveTab.props.onSelect as (route: string) => void)('archive');

    root = renderRoot();
    expect(hooks.shareController).toBe(controllerBefore);
    // R22: archive에서는 validation switch가 숨겨집니다.
    expect(
      findElements(root, (element) => element.props.accessibilityRole === 'toolbar'),
    ).toHaveLength(0);

    // share 유입은 기존 warm intake 경로를 그대로 사용합니다.
    const lease = controllerBefore!.beginMatchingWarm();
    expect(lease).not.toBeNull();
    expect(
      controllerBefore!.publishOutcome(lease!, {
        kind: 'ACCEPTED_URL',
        url: 'https://example.com/p',
      }),
    ).toBe(true);
    root = renderRoot();
    const preview = findOne(root, (element) => element.type === 'mock-url-preview');
    expect(hooks.shareController).toBe(controllerBefore);

    // R23: close는 primary map으로 돌아갑니다.
    (preview.props.onClose as () => void)();
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-map-validation')).toHaveLength(1);
    expect(hooks.shareController).toBe(controllerBefore);
  });

  it('keeps the active Preview revision and request when the selected mode is tapped again', () => {
    let root = renderRoot();
    const previewMode = findOne(
      root,
      (element) =>
        element.type === 'mock-button' &&
        element.props.accessibilityLabel === 'URL_PREVIEW URL Preview 모드',
    );
    (previewMode.props.onPress as () => void)();

    root = renderRoot();
    const preview = findOne(root, (element) => element.type === 'mock-url-preview');
    const coordinator = preview.props.requestCoordinator as PreviewRequestCoordinator;
    const lease = coordinator.begin();

    const selectedPreviewMode = findOne(
      root,
      (element) =>
        element.type === 'mock-button' &&
        element.props.accessibilityLabel === 'URL_PREVIEW URL Preview 모드',
    );
    (selectedPreviewMode.props.onPress as () => void)();

    root = renderRoot();
    const unchangedPreview = findOne(root, (element) => element.type === 'mock-url-preview');
    expect(unchangedPreview.key).toBe(preview.key);
    expect(unchangedPreview.props.initialSnapshot).toEqual({ kind: 'MANUAL_EMPTY' });
    expect(coordinator.canCommit(lease.token)).toBe(true);
  });

  it('releases the accepted URL from root and controller snapshots on manual interaction', () => {
    let root = renderRoot();
    const controller = hooks.shareController!;
    const lease = controller.beginMatchingWarm();
    expect(
      controller.publishOutcome(lease!, {
        kind: 'ACCEPTED_URL',
        url: 'https://www.instagram.com/p/pinpop_share_fixture_01/',
      }),
    ).toBe(true);

    root = renderRoot();
    const acceptedPreview = findOne(root, (element) => element.type === 'mock-url-preview');
    expect(acceptedPreview.props.initialSnapshot).toEqual({
      kind: 'ACCEPTED_URL',
      url: 'https://www.instagram.com/p/pinpop_share_fixture_01/',
    });

    (acceptedPreview.props.onManualInteraction as () => void)();

    root = renderRoot();
    const manualPreview = findOne(root, (element) => element.type === 'mock-url-preview');
    expect(manualPreview.key).toBe(acceptedPreview.key);
    expect(manualPreview.props.initialSnapshot).toEqual({ kind: 'MANUAL_EMPTY' });
    expect(controller.getCurrentSnapshot()).toEqual({
      initial: { kind: 'MANUAL_EMPTY' },
      revision: 1,
    });
  });

  it('keeps exact visible mode tokens in the accessible names and groups them as a toolbar', () => {
    const root = renderRoot();
    const labels = findElements(root, (element) => element.type === 'mock-button').map(
      (element) => element.props.accessibilityLabel,
    );

    expect(labels).toEqual(['MAP 지도 모드', 'URL_PREVIEW URL Preview 모드']);
    expect(
      findOne(root, (element) => element.props.accessibilityRole === 'toolbar').props
        .accessibilityLabel,
    ).toBe('Validation mode 선택');
  });

  it('keeps the same QueryClient instance across root rerenders (R6 / AC2)', () => {
    const first = renderRoot();
    const second = renderRoot();

    const firstProvider = findOne(first, (element) => element.type === 'mock-query-provider');
    const secondProvider = findOne(second, (element) => element.type === 'mock-query-provider');

    expect(firstProvider.props.client).toBeDefined();
    expect(firstProvider.props.client).toBe(secondProvider.props.client);
  });

  it('opens a fresh My Page tutorial surface and returns focus to its origin action', () => {
    let root = renderRoot();
    const navigation = findOne(root, (element) => element.type === 'mock-bottom-navigation');
    (navigation.props.onSelect as (route: string) => void)('me');

    root = renderRoot();
    const myInfo = findOne(root, (element) => element.type === 'mock-my-info');
    expect(findElements(myInfo, (element) => element.type === 'mock-auth-surface')).toHaveLength(0);
    expect(myInfo.props.onOpenAuth).toBeTypeOf('function');
    const entryRef = myInfo.props.shareTutorialEntryRef as { current: unknown };
    const entryTarget = { kind: 'my-info-tutorial-entry' };
    entryRef.current = entryTarget;
    (myInfo.props.onOpenShareTutorial as () => void)();

    root = renderRoot();
    const tutorial = findOne(root, (element) => element.type === 'mock-share-tutorial');
    expect(tutorial.props.socialBackground).toEqual({
      kind: 'bundled-video',
      posterSource: 902,
      source: 901,
    });
    expect(findElements(root, (element) => element.type === 'mock-my-info')).toHaveLength(0);
    expect(findElements(root, (element) => element.type === 'mock-bottom-navigation')).toHaveLength(
      0,
    );
    expect(findElements(root, (element) => element.type === 'mock-auth-provider')).toHaveLength(1);
    expect(tutorial.props.renderResultPreview).toBeTypeOf('function');
    (tutorial.props.onExit as () => void)();

    root = renderRoot();
    const returnedMyInfo = findOne(root, (element) => element.type === 'mock-my-info');
    expect(findElements(root, (element) => element.type === 'mock-share-tutorial')).toHaveLength(0);
    expect(findElements(root, (element) => element.type === 'mock-bottom-navigation')).toHaveLength(
      1,
    );
    expect(nativeHarness.findNodeHandle).toHaveBeenCalledWith(entryTarget);
    expect(nativeHarness.focus).toHaveBeenCalledWith(145);

    (returnedMyInfo.props.onOpenShareTutorial as () => void)();
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-share-tutorial')).toHaveLength(1);
  });

  it('preserves the existing incoming-share transition while the product tutorial is open', () => {
    let root = renderRoot();
    const controller = hooks.shareController!;
    const navigation = findOne(root, (element) => element.type === 'mock-bottom-navigation');
    (navigation.props.onSelect as (route: string) => void)('me');

    root = renderRoot();
    const myInfo = findOne(root, (element) => element.type === 'mock-my-info');
    (myInfo.props.onOpenShareTutorial as () => void)();
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-share-tutorial')).toHaveLength(1);

    const lease = controller.beginMatchingWarm();
    expect(lease).not.toBeNull();
    expect(
      controller.publishOutcome(lease!, {
        kind: 'ACCEPTED_URL',
        url: 'https://example.com/shared-content',
      }),
    ).toBe(true);

    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-share-tutorial')).toHaveLength(0);
    expect(findElements(root, (element) => element.type === 'mock-url-preview')).toHaveLength(1);
  });

  it('keeps incoming share ahead of a post-login tutorial and ignores its stale callbacks', () => {
    let root = renderRoot();
    const controller = hooks.shareController!;
    const navigation = findOne(root, (element) => element.type === 'mock-bottom-navigation');
    (navigation.props.onSelect as (route: string) => void)('me');

    root = renderRoot();
    const myInfo = findOne(root, (element) => element.type === 'mock-my-info');
    (myInfo.props.onOpenAuth as () => void)();
    root = renderRoot();
    const generation = findOne(root, (element) => element.type === 'mock-auth-surface').props
      .presentationGeneration as number;
    const provider = findOne(root, (element) => element.type === 'mock-auth-provider');
    const returnFromAuth = provider.props.onReturnTarget as (event: {
      target: 'me';
      presentationGeneration: number;
    }) => void;
    returnFromAuth({ target: 'me', presentationGeneration: generation });

    root = renderRoot();
    const tutorial = findOne(root, (element) => element.type === 'mock-share-tutorial');
    expect(tutorial.props.socialBackground).toEqual({
      kind: 'bundled-video',
      posterSource: 902,
      source: 901,
    });
    const staleExit = tutorial.props.onExit as () => void;
    const lease = controller.beginMatchingWarm();
    expect(lease).not.toBeNull();
    expect(
      controller.publishOutcome(lease!, {
        kind: 'ACCEPTED_URL',
        url: 'https://example.com/post-login-takeover',
      }),
    ).toBe(true);

    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-url-preview')).toHaveLength(1);
    staleExit();
    returnFromAuth({ target: 'me', presentationGeneration: generation });
    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-url-preview')).toHaveLength(1);
    expect(findElements(root, (element) => element.type === 'mock-share-tutorial')).toHaveLength(0);
  });

  it('mounts exactly one SafeArea owner, Query provider and error boundary (R24 / AC2)', () => {
    const root = renderRoot();

    expect(
      findElements(root, (element) => element.type === 'mock-safe-area-provider'),
    ).toHaveLength(1);
    expect(findElements(root, (element) => element.type === 'mock-query-provider')).toHaveLength(1);
    expect(findElements(root, (element) => element.type === 'mock-error-boundary')).toHaveLength(1);
    expect(findElements(root, (element) => element.type === 'mock-status-bar')).toHaveLength(1);
  });

  it('shows the Bottom Navigation on the primary map route and hides it on URL Preview (R14 / AC4)', () => {
    let root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-bottom-navigation')).toHaveLength(
      1,
    );

    const previewMode = findOne(
      root,
      (element) =>
        element.type === 'mock-button' &&
        element.props.accessibilityLabel === 'URL_PREVIEW URL Preview 모드',
    );
    (previewMode.props.onPress as () => void)();

    root = renderRoot();
    expect(findElements(root, (element) => element.type === 'mock-bottom-navigation')).toHaveLength(
      0,
    );
  });

  it('keeps the switch and map inside a full-root SafeAreaProvider', () => {
    const root = renderRoot();
    const provider = findOne(root, (element) => element.type === 'mock-safe-area-provider');

    expect(
      findElements(provider, (element) => element.type === 'mock-map-validation'),
    ).toHaveLength(1);
    expect(
      findElements(
        provider,
        (element) =>
          element.type === 'mock-button' &&
          element.props.accessibilityLabel === 'URL_PREVIEW URL Preview 모드',
      ),
    ).toHaveLength(1);
  });
});

// Cold authentication entry is exercised separately with real React effects.
vi.mock('../../app/native-auth-entry', () => ({
  NativeAuthEntry: ({ children }: { children: unknown }) => children,
}));
