vi.mock('../components/ui/feedback-motion', () => ({ FeedbackMotionProvider: ({ children }: any) => children }));
import {hybridFixtureWire, hybridFixtureJob, savedCompletion, partialCompletion, unavailableCompletion} from '../features/extraction-jobs/hybrid-job.test-fixtures';
import {readFileSync} from 'node:fs';
vi.mock('expo-image', () => ({ Image: 'mock-image' }));
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';
import type {SharePreviewController} from '../features/share-intent';
const hooks = vi.hoisted(() => {
  (globalThis as { __DEV__?: boolean }).__DEV__ = true;
  process.env.EXPO_PUBLIC_PINPOP_API_BASE_URL = 'https://api.pinpop.test';
  process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED = '1';
  process.env.EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED = '0';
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

const os = vi.hoisted(() => ({
  initial: vi.fn(async (): Promise<string | null> => null),
  payload: [] as any[], clear: vi.fn(), listeners: new Set<(event: {url: string}) => void>(),
  announcements: vi.fn(), focus: vi.fn(), back: new Set<() => boolean>(), platform: 'android',
  appState: 'active', appStateListeners: new Set<(state: string) => void>(),
  lastResponse: null as any, responses: new Set<(value: any) => void>(), arrivals: new Set<(value: any) => void>(),
}));
const session = vi.hoisted(() => ({auth: {} as any, queue: null as any, invalidations: 0, realArchive: false, archive: null as any, analytics: vi.fn()}));
vi.mock('../features/product-analytics', () => ({productAnalytics: {track: session.analytics}, mountProductAnalytics: () => () => {}}));
vi.mock('expo-notifications', () => ({
  getLastNotificationResponseAsync: async () => os.lastResponse,
  addNotificationResponseReceivedListener: (listener: (value: any) => void) => {os.responses.add(listener); return {remove: () => os.responses.delete(listener)};},
  addNotificationReceivedListener: (listener: (value: any) => void) => {os.arrivals.add(listener); return {remove: () => os.arrivals.delete(listener)};},
}));
vi.mock('react', async original => {
  const actual = await original<typeof import('react')>();
  return {...actual,
    useState: hooks.useState, useEffect: hooks.useEffect, useLayoutEffect: hooks.useEffect,
    useMemo: hooks.useMemo, useCallback: (value: unknown, deps: unknown[]) => hooks.useMemo(() => value, deps),
    useRef: (value: unknown) => hooks.useState(() => ({current: value}))[0],
    useSyncExternalStore: (_subscribe: unknown, read: () => unknown) => read(),
    useImperativeHandle: (ref: any, create: () => unknown) => {if (ref) ref.current = create();},
    forwardRef: (render: Function) => function Forward(props: any) {return render(props, props.ref);},
  };
});
vi.mock('react-native', () => ({
  AccessibilityInfo: {announceForAccessibility: os.announcements, sendAccessibilityEvent: os.focus, setAccessibilityFocus: os.focus},
  AppState: {get currentState() {return os.appState;}, addEventListener: (_: string, listener: (state: string) => void) => {os.appStateListeners.add(listener); return {remove: () => os.appStateListeners.delete(listener)};}},
  BackHandler: {addEventListener: (_: string, cb: () => boolean) => {os.back.add(cb); return {remove: () => os.back.delete(cb)};}},
  InteractionManager: {runAfterInteractions: (cb: () => void) => {cb(); return {cancel: vi.fn()};}},
  Linking: {getInitialURL: os.initial, addEventListener: (_: string, cb: (event: {url: string}) => void) => {
    os.listeners.add(cb); return {remove: () => os.listeners.delete(cb)};
  }},
  Platform: {get OS() {return os.platform;}},
  StyleSheet: {create: (v: unknown) => v}, View: 'View', Modal: 'Modal', StatusBar: 'StatusBar',
  Pressable: 'Pressable', TextInput: 'TextInput', ScrollView: 'ScrollView', ActivityIndicator: 'ActivityIndicator',
  findNodeHandle: () => 1, useWindowDimensions: () => ({width: 390, height: 844, fontScale: 1}),
}));
vi.mock('expo-sharing', () => ({getSharedPayloads: () => os.payload, clearSharedPayloads: os.clear}));
vi.mock('expo-crypto', () => ({randomUUID: () => '19500000-0000-4000-8000-000000000002'}));
vi.mock('expo/fetch', () => ({fetch: (...args: Parameters<typeof fetch>) => globalThis.fetch(...args)}));
vi.mock('react-native-safe-area-context', () => ({SafeAreaProvider: 'safe-area', useSafeAreaInsets: () => ({top: 0, bottom: 0, left: 0, right: 0})}));
vi.mock('../../global.css', () => ({}));
vi.mock('@tanstack/react-query', async original => ({...await original<typeof import('@tanstack/react-query')>(), QueryClientProvider: 'query-provider'}));
vi.mock('./native-page-stack', () => ({NativePageStack: ({pages}: any) => pages.map((page: any) => page.render())}));
vi.mock('./native-map-sheet', () => ({NativeMapSheet: 'map-sheet'}));
vi.mock('./app-error-boundary', () => ({AppErrorBoundary: 'error-boundary'}));
vi.mock('../features/app-launch', () => ({AppLaunchPresentation: ({children}: any) => children}));
vi.mock('../components/ui', () => ({Button: 'Button', Surface: 'Surface', Text: 'Text'}));
vi.mock('../components/ui/floating-icon-button', () => ({FloatingIconButton: 'floating-button'}));
vi.mock('../components/layout/bottom-navigation', () => ({BottomNavigation: 'navigation'}));
vi.mock('../components/layout/use-software-keyboard-visible', () => ({useSoftwareKeyboardVisible: () => false}));
vi.mock('../features/auth', () => ({
  NativeAuthProvider: 'auth-provider', NativeAuthSurface: 'auth-surface', NativeAuthLoadingScreen: 'auth-loading',
  nativeAuthShowsBack: () => false, useNativeAuth: () => session.auth,
  AuthenticatedNativeSavedPlaceCardRequestAborted: class extends Error {},
}));
vi.mock('../features/archive', async () => {
  const {NativeArchiveListController: RealController} = await import('../features/archive/archive-controller');
  return {
    ArchiveScreen: (props: any) => {
      hooks.useEffect(() => {
        if (session.realArchive) props.controller.setVisible(props.visible);
      }, [props.controller, props.visible]);
      return {type: 'archive', props};
    },
    NativeArchiveListController: class {
      readonly items: unknown[] = [];
      snapshot = () => ({items: this.items});
      subscribe = () => () => {};
      invalidate() {session.invalidations++;} dispose() {} updatePort() {}
      constructor(owner: number, port: any) {
        if (session.realArchive) {
          const actual = new RealController(owner, port);
          const invalidate = actual.invalidate.bind(actual);
          vi.spyOn(actual, 'invalidate').mockImplementation(() => {session.invalidations++; invalidate();});
          session.archive = actual;
          return actual as any;
        }
      }
    },
  };
});
vi.mock('../features/map', async () => ({MapHomeScreen: 'map', MapValidationScreen: 'validation-map', openNativeNaverMap: vi.fn(), ...(await import('../features/map/map-search-controller'))}));
vi.mock('../features/saved-place-card-detail', () => ({SavedPlaceCardDetailFeature: 'detail', NativeVisitRecordSession: class {dispose() {}}}));
vi.mock('../features/my-home', () => ({myHomeEnabled: () => false, useNativeMyHomeMapAvatar: () => null, selectNativeMyHomeMapAvatar: () => null}));
vi.mock('../features/my-info', () => ({MyInfoScreen: 'my-info'}));
vi.mock('../features/app-settings', () => ({
  NativeAppSettingsScreen: 'settings', readInstalledPushPermission: vi.fn(),
  createInstalledLocationUsageStore: () => ({initialize: async () => {}, subscribe: () => () => {}, getSnapshot: () => ({phase: 'ready', enabled: false})}),
}));
vi.mock('../features/support', () => ({nativeSupportEnabled: () => false, useNativeSupportFeature: () => ({open: false, controller: {snapshot: () => ({open: false})}})}));
vi.mock('../features/announcements', () => ({nativeAnnouncementsEnabled: () => false}));
vi.mock('../features/notification-education', () => ({
  NotificationEducation: 'education', createInstalledNotificationEducationStore: () => ({acceptLogin: vi.fn()}), mountNotificationEducationStorage: () => () => {},
}));
vi.mock('../features/execution-queue', async () => ({ExecutionQueueScreen: 'queue',
  nativeDayRecommendationAvailable: (await import('../features/execution-queue/day-recommendation-availability')).nativeDayRecommendationAvailable}));
vi.mock('../features/share-tutorial', () => ({SHARE_TUTORIAL_PRODUCTION_SOCIAL_BACKGROUND: null, ShareTutorialScreen: 'tutorial', ShareTutorialReviewHarness: 'tutorial-review'}));
vi.mock('../features/url-preview/url-preview-screen', () => ({UrlPreviewScreen: 'preview', sharedUrlRejectedMessage: () => 'URL은 한 번에 하나만 공유할 수 있습니다. HTTPS URL을 직접 입력해 주세요.'}));
vi.mock('../features/place-candidate-selection', async () => ({
  ...await import('../features/place-candidate-selection/place-candidate-selection-app'), PlaceCandidateTutorialPreview: 'tutorial-result',
}));
vi.mock('../features/place-candidate-selection/place-candidate-selection-screen', () => ({
  UrlEntryBottomSheet: 'url-sheet', PlaceCandidateSelectionScreen: 'result', PlaceResolutionLoadingScreen: 'loading',
  PlaceResolutionFailureScreen: 'failure', isVerifiedKakaoPlaceUrl: () => false,
}));
vi.mock('../features/place-candidate-selection/manual-search-sheet', () => ({ManualSearchSheet: 'manual-search'}));
vi.mock('../features/place-candidate-selection/identity-choice-sheet', () => ({IdentityChoiceSheet: 'identity-choice'}));
vi.mock('../features/place-candidate-selection/source-information-choice-sheet', () => ({SourceInformationChoiceSheet: 'information-choice'}));
vi.mock('../features/extraction-jobs', async () => {
  const {useExtractionQueue} = await import('../features/extraction-jobs/use-extraction-queue');
  return {
    useExtractionQueue: (options: Parameters<typeof useExtractionQueue>[0]) => {session.queue = useExtractionQueue(options); return session.queue;},
    ExtractionNotificationScreen: 'notification-screen', ExtractionLoadingScreen: 'job-loading', ExtractionFailureRecoveryScreen: 'recovery', ExtractionNotificationBell: 'bell',
    ExtractionSelectionBanner: (await import('../features/extraction-jobs/extraction-completion-banner')).ExtractionSelectionBanner,
    useNativeNotificationRegistration: () => ({status: 'unavailable', deviceRegistrationId: null, enable: vi.fn(), disable: vi.fn()}),
    useNativeShareGrantRegistration: () => 'idle',
  };
});
vi.mock('../features/notifications', async () => ({useExtractionNotificationPresentation: vi.fn(), ...(await import('../features/notifications/use-extraction-notification-responses'))}));

import App from '../../App';
import {NativeExtractionJobRequester} from '../features/extraction-jobs/extraction-job-request';
import {NativeMapSearchVisitRequester} from '../features/auth/map-search-visit-request';
import {naverFixtureEpoch as epoch, naverFixtureJob, naverFixtureSelection, naverFixtureProof as proof} from '../features/extraction-jobs/naver-job.test-fixtures';

type Element = {type: any; props: any; key?: string | null};
function expand(node: any, path = 'tree'): any {
  if (Array.isArray(node)) return node.map((child, i) => expand(child, path + '/' + i));
  if (!node || typeof node !== 'object' || !('type' in node)) return node;
  const key = path + '/' + String(node.key ?? '') + '/' + (typeof node.type === 'function' ? node.type.name : String(node.type));
  if (typeof node.type === 'function') return hooks.component(key, () => expand(node.type(node.props), key + '/result'));
  if (node.type?.$$typeof === Symbol.for('react.memo')) return hooks.component(key, () => expand(node.type.type(node.props), key + '/memo'));
  return {...node, props: {...node.props, children: expand(node.props.children, key)}};
}
function elements(root: any, type: string): Element[] {
  if (Array.isArray(root)) return root.flatMap(node => elements(node, type));
  if (!root || typeof root !== 'object' || !root.props) return [];
  return [...(root.type === type ? [root] : []), ...elements(root.props.children, type)];
}
function one(root: any, type: string): Element {const found = elements(root, type); expect(found).toHaveLength(1); return found[0]!;}
function render(): any {hooks.beginTree(); const root = expand(App()); hooks.endTree(); return root;}
async function settle(): Promise<any> {let root: any; for (let i = 0; i < 8; i++) {await new Promise<void>(done => setImmediate(done)); root = render();} return root;}
const URL_A = 'https://www.instagram.com/p/ABCDE/', URL_B = 'https://www.instagram.com/p/NEWER/';
const token = 'pp_at_v1.' + 'A'.repeat(43);
function json(body: unknown, status = 200) {
  const text = JSON.stringify(hybridFixtureWire(body)); return new Response(text, {status, headers: {
    'Content-Type': 'application/json', 'Content-Length': String(new TextEncoder().encode(text).length),
    'Cache-Control': 'private, no-store', Pragma: 'no-cache', 'X-Content-Type-Options': 'nosniff', 'PinPop-Server-Time': '2026-09-15T00:01:00Z',
  }});
}
function setup() {
  let created = false, ready = false;
  const calls: {path: string; method: string; body: any}[] = [];
  const fetcher = vi.fn(async (input: string | URL | Request, init?: RequestInit) => {
    const path = new URL(String(input)).pathname, method = init?.method ?? 'GET', body = init?.body ? JSON.parse(String(init.body)) : null;
    calls.push({path, method, body});
    expect(new Headers(init?.headers).get('X-PinPop-Place-Contract')).toBe('neutral-v2');
    const queued = {...naverFixtureJob, status: 'QUEUED', revision: 1, notificationRevision: 1, completedAt: null, candidateCount: null};
    if (path === '/api/v3/extraction-jobs' && method === 'POST') {created = true; return json(queued, 202);}
    if (path === '/api/v3/extraction-jobs') return json({schemaVersion: 'extraction-job-list.v2', profile: 'NAVER_V1', dataEpoch: epoch, items: created ? [ready ? naverFixtureJob : queued] : [], nextCursor: null});
    if (path.endsWith('/result')) return json(naverFixtureSelection);
    if (path === '/api/v3/extraction-jobs/' + naverFixtureJob.jobId) return json(ready ? naverFixtureJob : queued);
    if (path.endsWith('/place-selection-proofs')) return json({saveProof: proof, selectedCandidateIds: ['original-observation'], expiresAt: '2099-01-01T00:00:00Z'});
    const candidate = naverFixtureSelection.result.places[0]!.lookup.candidates[0]!;
    if (path.endsWith('/source-information-comparisons')) return json({schemaVersion: 'saved-place-source-information-comparison.v3', dataEpoch: epoch, items: [{candidateId: candidate.candidateId,
      placeId: candidate.placeId, identityScheme: candidate.identityScheme, action: 'NEW', expectedCardId: null, expectedRevision: null,
      existingInformation: null, incomingInformation: {sourceUrl: URL_A, summary: '새 설명', displayTexts: []}}]});
    if (path.endsWith('/saved-place-cards/batch')) return json({schemaVersion: 'saved-place-card-batch.v4', dataEpoch: epoch, items: [{selectionIndex: 0, cardId: '40000000-0000-4000-8000-000000000001',
      outcome: 'CREATED', revision: 1, placeId: candidate.placeId, identityScheme: candidate.identityScheme}]});
    throw new Error('Unexpected synthetic request: ' + path);
  });
  const requester = new NativeExtractionJobRequester({apiOrigin: 'https://api.pinpop.test', placeProfile: 'NAVER_V1', fetch: fetcher as typeof fetch});
  const saver = new NativeMapSearchVisitRequester({apiOrigin: 'https://api.pinpop.test', placeProfile: 'NAVER_V1', fetch: fetcher as typeof fetch});
  vi.stubGlobal('fetch', fetcher);
  Object.assign(session.auth, {
    state: {phase: 'authenticated', policyAcceptanceRequired: false}, residualRecovery: null,
    placeProfile: 'NAVER_V1', placeDataEpoch: epoch, placeProducersEnabled: true,
    savedPlacePrincipalEpoch: 1, notificationPrincipalEpoch: 1, principalBindingEpoch: 1,
    savedPlaceRuntimeActive: true, savedPlaceLibraryRuntimeActive: true, savedPlaceLibraryAuthMode: 'authenticated',
    currentPlaceDataEpoch: () => session.auth.placeDataEpoch, currentAccessToken: () => token,
    currentSavedPlacePrincipalEpoch: () => session.auth.savedPlacePrincipalEpoch,
    savePlaceCards: vi.fn(), currentMyHomePrincipalEpoch: () => session.auth.notificationPrincipalEpoch,
    createExtractionJob: (body: any, signal: AbortSignal) => requester.create(token, body, signal),
    requestExtractionJobs: (query: any, signal: AbortSignal) => requester.list(token, query, signal),
    requestExtractionJob: (id: string, signal: AbortSignal) => requester.get(token, id, signal),
    requestExtractionResult: (id: string, signal: AbortSignal) => requester.result(token, id, signal),
    requestExtractionNotifications: async () => ({kind: 'success', value: {schemaVersion: 'extraction-notifications.v2', items: [], nextCursor: null}}),
    requestExtractionNotificationSummary: async () => ({kind: 'success', value: {unreadCount: 0, highlight: null}}),
    markExtractionNotificationRead: async () => ({kind: 'success', value: null}),
    saveNeutralPlaceCards: (body: any, signal: AbortSignal, frozen: any) => saver.batchSave(token, body, signal, epoch, frozen),
  });
  return {calls, fetcher, ready: () => {ready = true;}};
}
async function share(url: string | null) {
  os.payload = [{shareType: 'text', value: url ?? '두 링크 https://example.test/a https://example.test/b'}];
  os.listeners.forEach(cb => cb({url: 'pinpop-dev://expo-sharing'}));
  return settle();
}
beforeEach(() => {
  hooks.reset(); vi.clearAllMocks(); os.listeners.clear(); os.back.clear(); os.platform = 'android'; os.initial.mockResolvedValue(null);
  os.payload = []; os.appState = 'active'; os.appStateListeners.clear(); os.lastResponse = null; os.responses.clear(); os.arrivals.clear();
  session.auth = {}; session.queue = null; session.invalidations = 0; session.realArchive = false; session.archive = null;
  vi.useFakeTimers({toFake: ['Date', 'setTimeout', 'clearTimeout', 'setInterval', 'clearInterval']});
  vi.setSystemTime(new Date('2026-09-15T00:01:00Z'));
});
afterEach(() => {hooks.reset(); vi.useRealTimers(); vi.unstubAllGlobals(); vi.unstubAllEnvs();});

describe('production Android share root, actual feature and NAVER polling/save', () => {
  it('does not create on intake; explicit submit polls to selection, then explicitly saves and invalidates the library', async () => {
    const server = setup(); await settle(); let root = await share(URL_A);
    expect(one(root, 'url-sheet').props).toMatchObject({visible: true, sharedInput: true, draft: URL_A});
    expect(server.calls.filter(c => c.method === 'POST')).toEqual([]);
    expect(os.clear).toHaveBeenCalledOnce(); expect(os.announcements).toHaveBeenCalledWith(expect.stringContaining('정보 추출하기를 선택하세요'));
    one(root, 'url-sheet').props.onSubmit(); root = await settle();
    expect(server.calls.filter(c => c.method === 'POST')).toHaveLength(1);
    expect(server.calls.find(c => c.method === 'POST')!.path).toBe('/api/v3/extraction-jobs');
    expect(elements(root, 'result')).toHaveLength(0);
    server.ready(); await vi.advanceTimersByTimeAsync(5000); root = await settle();
    await vi.advanceTimersByTimeAsync(1100); root = await settle();
    const result = one(root, 'result');
    expect(server.calls.some(c => c.path.endsWith('/result'))).toBe(true);
    expect(server.calls.filter(c => c.path.endsWith('/batch'))).toEqual([]);
    result.props.onToggle('pc-1', 'original-observation'); root = await settle();
    expect(one(root, 'result').props.presentation.counts.selected).toBe(0);
    one(root, 'result').props.onToggle('pc-1', 'original-observation'); root = await settle();
    expect(one(root, 'result').props.presentation.counts.selected).toBe(1);
    one(root, 'result').props.onCommit(); root = await settle();
    expect(server.calls.filter(c => c.path.endsWith('/batch'))).toHaveLength(1);
    expect(one(root, 'navigation').props.selectedRoute).toBe('archive');
    expect(session.invalidations).toBeGreaterThan(0);
    expect(server.calls.every(c => c.path.startsWith('/api/v3/'))).toBe(true);
  });

  it('keeps only the latest anonymous cold/warm draft through login with no tutorial takeover or implicit create', async () => {
    const server = setup(); session.auth.state = {phase: 'anonymous', notice: 'none'};
    os.payload = [{shareType: 'text', value: URL_A}]; os.initial.mockResolvedValue('pinpop-dev://expo-sharing');
    let root = await settle(); expect(elements(root, 'url-sheet')).toHaveLength(0);
    const provider = one(root, 'auth-provider');
    root = await share(URL_B); expect(elements(root, 'url-sheet')).toHaveLength(0);
    session.auth.state = {phase: 'authenticated', policyAcceptanceRequired: false};
    root = await settle();
    expect(one(root, 'url-sheet').props.draft).toBe(URL_B);
    provider.props.onReturnTarget({target: 'me', presentationGeneration: 1}); root = await settle();
    expect(elements(root, 'tutorial')).toHaveLength(0);
    expect(one(root, 'url-sheet').props.draft).toBe(URL_B);
    expect(server.calls.filter(c => c.method === 'POST')).toEqual([]);
    expect(os.clear).toHaveBeenCalledTimes(2);
  });

  it.each(['accepted', 'rejected'] as const)('retains a cold %s draft across the first vault refresh, then preserves only the same warm owner', async outcome => {
    const server = setup();
    session.auth.state = {phase: 'bootstrapping'};
    session.auth.notificationPrincipalEpoch = 0;
    os.payload = [{shareType: 'text', value: outcome === 'accepted' ? URL_A : 'not-a-url'}];
    os.initial.mockResolvedValue('pinpop-dev://expo-sharing');
    let root = await settle();
    expect(elements(root, 'url-sheet')).toHaveLength(0);
    session.auth.state = {phase: 'refreshing'};
    root = await settle();
    expect(elements(root, 'url-sheet')).toHaveLength(0);
    // NativeAuthRuntime first restores the vault session, advancing lineage 0 -> 1.
    session.auth.notificationPrincipalEpoch = 1;
    session.auth.state = {phase: 'authenticated', policyAcceptanceRequired: false};
    root = await settle();
    expect(one(root, 'url-sheet').props).toMatchObject({visible: true, sharedInput: true,
      draft: outcome === 'accepted' ? URL_A : '', sharedNotice: {rejected: outcome === 'rejected'}});
    session.auth.state = {phase: 'refreshing'}; root = await settle();
    session.auth.state = {phase: 'authenticated', policyAcceptanceRequired: false}; root = await settle();
    expect(one(root, 'url-sheet').props.visible).toBe(true);
    expect(os.clear).toHaveBeenCalledOnce(); expect(os.announcements).toHaveBeenCalledOnce();
    expect(server.calls.filter(c => c.method === 'POST')).toEqual([]);
    session.auth.notificationPrincipalEpoch = 2; root = await settle();
    expect(one(root, 'url-sheet').props.visible).toBe(false);
  });

  it('discards a bound draft on owner replacement, keeps ordinary foreground epochs, and closes rejected input to map', async () => {
    const server = setup(); await settle(); let root = await share(URL_A);
    session.auth.savedPlacePrincipalEpoch++; root = await settle();
    expect(one(root, 'url-sheet').props.draft).toBe(URL_A);
    session.auth.notificationPrincipalEpoch++; session.auth.principalBindingEpoch++; root = await settle();
    expect(one(root, 'url-sheet').props.visible).toBe(false);
    root = await share(null); expect(one(root, 'url-sheet').props).toMatchObject({visible: true, draft: '', sharedNotice: {rejected: true}});
    const count = os.announcements.mock.calls.length; await settle(); expect(os.announcements).toHaveBeenCalledTimes(count);
    one(root, 'url-sheet').props.onDismiss(); root = await settle();
    expect(one(root, 'url-sheet').props.visible).toBe(false); expect(one(root, 'navigation').props.selectedRoute).toBe('map');
    expect(os.focus).not.toHaveBeenCalled(); expect(server.calls.filter(c => c.method === 'POST')).toEqual([]);
  });

  it('invalidates a late cold initial URL before editing or closing the warm draft', async () => {
    setup(); let resolve!: (v: string) => void;
    os.initial.mockReturnValue(new Promise(done => {resolve = done;})); await settle();
    let root = await share(URL_B); one(root, 'url-sheet').props.onChangeDraft('edited'); root = await settle();
    resolve('pinpop-dev://expo-sharing'); root = await settle();
    expect(one(root, 'url-sheet').props.draft).toBe('edited'); expect(os.clear).toHaveBeenCalledOnce();
    one(root, 'url-sheet').props.onDismiss(); root = await settle();
    expect(one(root, 'url-sheet').props.visible).toBe(false);
  });

  it('does not let an older polling result replace a newer shared draft or survive unmount', async () => {
    const server = setup(); await settle(); let root = await share(URL_A);
    one(root, 'url-sheet').props.onSubmit(); root = await settle();
    root = await share(URL_B); server.ready(); await vi.advanceTimersByTimeAsync(5000); root = await settle();
    await vi.advanceTimersByTimeAsync(1100); root = await settle();
    expect(one(root, 'url-sheet').props).toMatchObject({visible: true, draft: URL_B});
    expect(elements(root, 'result')).toHaveLength(0);
    expect(server.calls.filter(c => c.path.endsWith('/batch'))).toEqual([]);
    hooks.reset(); expect(os.listeners.size).toBe(0);
    root = await settle(); expect(one(root, 'url-sheet').props.visible).toBe(false);
  });

  it.each(['cold', 'warm'] as const)('shows rejected %s input once with no implicit request', async entry => {
    const server = setup();
    os.payload = [{shareType: 'text', value: 'https://example.test/a https://example.test/b'}];
    if (entry === 'cold') os.initial.mockResolvedValue('pinpop-dev://expo-sharing');
    let root = await settle(); if (entry === 'warm') root = await share(null);
    expect(one(root, 'url-sheet').props).toMatchObject({visible: true, draft: '', sharedInput: true, sharedNotice: {rejected: true}});
    expect(os.clear).toHaveBeenCalledOnce(); expect(os.announcements).toHaveBeenCalledOnce();
    expect(server.calls.filter(c => c.method === 'POST')).toEqual([]);
    one(root, 'url-sheet').props.onDismiss(); root = await settle();
    expect(one(root, 'navigation').props.selectedRoute).toBe('map');
  });

  it('shows producer/reader failures and retries an unknown create only explicitly with the identical frozen body', async () => {
    const server = setup(); await settle(); let root = await share(URL_A);
    session.auth.placeProducersEnabled = false; root = await settle(); one(root, 'url-sheet').props.onSubmit(); root = await settle();
    expect(one(root, 'failure').props.message).toContain('비활성화'); expect(server.calls.filter(c => c.method === 'POST')).toEqual([]);
    session.auth.placeProducersEnabled = true; session.auth.placeDataEpoch = null;
    session.auth.requestExtractionJobs = vi.fn(async () => ({kind: 'transport'}));
    root = await share(URL_A); one(root, 'url-sheet').props.onSubmit(); root = await settle();
    expect(one(root, 'failure').props.message).toContain('조회 상태'); expect(server.calls.filter(c => c.method === 'POST')).toEqual([]);
    session.auth.placeDataEpoch = epoch;
    const create = vi.fn(async (_input: unknown, _signal: AbortSignal) => ({kind: 'transport', outcomeUnknown: true})); session.auth.createExtractionJob = create;
    root = await share(URL_A); one(root, 'url-sheet').props.onSubmit(); root = await settle();
    expect(create).toHaveBeenCalledOnce(); expect(one(root, 'failure').props.message).toContain('접수 여부');
    one(root, 'failure').props.onRetry(); root = await settle(); expect(create).toHaveBeenCalledTimes(2);
    expect(create.mock.calls[0]![0]).toBe(create.mock.calls[1]![0]); expect(server.calls.every(c => c.path.startsWith('/api/v3/'))).toBe(true);
  });
  it.each(['owner', 'profile'] as const)('discards a pending share when its %s changes before presentation', async change => {
    const server = setup(); await settle();
    os.payload = [{shareType: 'text', value: URL_A}];
    os.listeners.forEach(cb => cb({url: 'pinpop-dev://expo-sharing'}));
    await new Promise<void>(done => setImmediate(done));
    if (change === 'owner') { session.auth.notificationPrincipalEpoch++; session.auth.principalBindingEpoch++; }
    else session.auth.placeProfile = 'KAKAO_V1';
    const root = await settle();
    expect(server.calls.filter(c => c.method === 'POST')).toEqual([]);
    expect(one(root, 'url-sheet').props.visible).toBe(false);
    expect(one(root, 'url-sheet').props.draft).toBe('');
    expect(os.announcements).not.toHaveBeenCalled();
  });

});


/** Transport and OS are synthetic; requester, push handler, queue, App and archive invalidation are production. */
function completionServer(outcome: 'saved' | 'partial' | 'confirmation' | 'mixed' | 'empty' | 'failed') {
  setup();
  session.realArchive = true;
  session.auth.saveNeutralPlaceCards = vi.fn(session.auth.saveNeutralPlaceCards);
  session.auth.requestMapPlaceSave = vi.fn(async () => ({kind: 'transport'}));
  const directory = process.env.PINPOP_EXTRACTION_COMPLETION_FIXTURE_DIR;
  const produced = directory
    ? JSON.parse(readFileSync(directory + '/auto-save-job.json', 'utf8'))
    : {...hybridFixtureJob, completion: savedCompletion};
  const producedPush = directory
    ? JSON.parse(readFileSync(directory + '/auto-save-push.json', 'utf8'))
    : {aps: {alert: {title: '도토링크', body: '추출완료! 장소가 자동으로 저장되었어요!'}, sound: 'default'},
      schemaVersion: 'native-extraction-notification.v2', type: 'EXTRACTION_SAVED', resumeId: 'A'.repeat(43)};
  let job = produced;
  if (outcome === 'partial' || outcome === 'confirmation' || outcome === 'mixed') {
    job = {...produced, candidateCount: outcome === 'mixed' ? 2 : 1, completion: partialCompletion};
  } else if (outcome === 'empty') {
    job = {...produced, status: 'NO_CANDIDATE', candidateCount: null, completion: {...partialCompletion, reason: 'NO_CANDIDATE'}};
  } else if (outcome === 'failed') {
    job = {...produced, status: 'FAILED', candidateCount: null, failureCode: 'EXTRACTION_UNAVAILABLE', completion: unavailableCompletion};
  }
  const needsRecovery = outcome === 'empty' || outcome === 'failed';
  const payload = outcome === 'saved' ? producedPush : {
    ...producedPush,
    schemaVersion: 'native-extraction-notification.v1',
    type: needsRecovery ? 'EXTRACTION_FAILED' : 'EXTRACTION_READY',
    aps: {...producedPush.aps, alert: {title: '도토링크', body: needsRecovery
      ? '정확한 장소를 찾지 못했어요. 직접 찾기로 장소를 찾아 저장해주세요.'
      : '추출이 완료되었어요. 장소를 선택해 주세요!'}},
  };
  const now = new Date(Date.parse(job.completedAt) + 60_000);
  vi.setSystemTime(now);
  session.auth.placeDataEpoch = job.dataEpoch;
  let complete = false, unavailableOnce = false, read = false;
  let summaryChange: 'same' | 'replace' | 'error' = 'same';
  const notice = {jobId: job.jobId, profile: job.profile, dataEpoch: job.dataEpoch,
    notificationRevision: job.notificationRevision, kind: job.status, createdAt: job.createdAt,
    occurredAt: job.completedAt, expiresAt: job.expiresAt, unread: true, completion: job.completion};
  const calls: {path: string; method: string; body: any}[] = [];
  const fetcher = vi.fn(async (input: string | URL | Request, init?: RequestInit) => {
    const path = new URL(String(input)).pathname, method = init?.method ?? 'GET';
    calls.push({path, method, body: init?.body ? JSON.parse(String(init.body)) : null});
    expect(new Headers(init?.headers).get('X-PinPop-Extraction-Completion')).toBe('hybrid-v1');
    expect(new Headers(init?.headers).get('X-PinPop-Place-Contract')).toBe('neutral-v2');
    const response = (value: unknown) => new Response(JSON.stringify(value), {headers: {
      'Content-Type': 'application/json', 'PinPop-Server-Time': now.toISOString(),
    }});
    if (path.endsWith('/resolutions')) return response({schemaVersion: 'native-notification-resolution.v3',
      profile: job.profile, dataEpoch: job.dataEpoch, jobId: job.jobId, completion: job.completion, target: outcome === 'failed' ? 'INBOX' : outcome === 'empty' ? 'RESULT' : 'APP_ENTRY'});
    if (path.endsWith('/extraction-jobs/' + job.jobId)) return response(job);
    if (['partial','confirmation','mixed'].includes(outcome) && path.endsWith('/result')) {
      const fixture = naverFixtureSelection.result;
      const sourcePlaces = outcome === 'mixed' ? [...fixture.places, ...fixture.places] : fixture.places;
      const places = sourcePlaces.map((place, index) => {
        const id = `pc-${index + 1}`;
        const confirmation = outcome === 'confirmation' || (outcome === 'mixed' && index === 1);
        return {...place, placeContextId: id,
          recovery: confirmation ? {reason: 'NEEDS_USER_INPUT', nextAction: 'SELECT'} : place.recovery,
          lookup: {...place.lookup, candidates: place.lookup.candidates.map(candidate => ({...candidate,
            dataEpoch: job.dataEpoch, sourceEntryId: id,
            candidateId: confirmation ? `${id}:naver:confirmation:1` : candidate.candidateId,
            regionMatch: confirmation ? 'UNVERIFIABLE' : candidate.regionMatch,
            placeId: index === 0 ? candidate.placeId : '592e3147-99a1-5b88-bf1b-0fd02df7bdfd',
          }))},
        };
      });
      return response({
        schemaVersion: 'extraction-job-selection.v5', profile: job.profile, dataEpoch: job.dataEpoch, job,
        result: {...fixture, jobId: job.jobId, expiresAt: job.expiresAt,
          recovery: outcome === 'confirmation' || outcome === 'mixed' ? {reason: 'NEEDS_USER_INPUT', nextAction: 'SELECT'} : fixture.recovery,
          saveProofExpiresAt: new Date(Math.min(Date.parse(job.expiresAt), now.getTime() + 300_000)).toISOString(), places},
      });
    }
    if (needsRecovery && path.endsWith('/result')) return new Response(JSON.stringify({
      type: 'https://pinpop.example/problems/extraction-job', title: 'Extraction job request failed',
      status: 409, code: outcome === 'failed' ? 'RESULT_FAILED' : 'RESULT_EMPTY', retryable: false,
    }), {status: 409, headers: {'Content-Type': 'application/problem+json', 'PinPop-Server-Time': now.toISOString()}});
    if (path.endsWith('/read')) {read = true; return new Response(null, {status: 204, headers: {'PinPop-Server-Time': now.toISOString()}});}
    // The older actionable row is deliberately absent from the full 50-row first page.
    const loaded = outcome === 'empty' ? Array.from({length: 50}, (_, index) => ({...notice,
      jobId: '10000000-0000-4000-8000-' + String(50 - index).padStart(12, '0'), kind: 'READY', completion: produced.completion,
    })) : [{...notice, unread: !read}];
    if (path.endsWith('/extraction-jobs')) {
      if (unavailableOnce) {unavailableOnce = false; throw new TypeError('synthetic lost response');}
      return response({schemaVersion: 'extraction-job-list.v3', profile: job.profile, dataEpoch: job.dataEpoch, items: complete && outcome !== 'empty' ? [job] : [], nextCursor: null});
    }
    if (path.endsWith('/extractions/summary') && summaryChange === 'error') throw new TypeError('synthetic summary failure');
    const hasUnreadAction = complete && !read && job.completion.outcome === 'ACTION_REQUIRED';
    const actionNotice = summaryChange === 'replace' ? {...notice, jobId: 'ffffffff-ffff-4fff-8fff-ffffffffffff'} : notice;
    if (path.endsWith('/extractions/summary')) return response({schemaVersion: 'native-extraction-notification-summary.v3',
      profile: job.profile, dataEpoch: job.dataEpoch, processingCount: 0, readyCount: complete ? loaded.filter(item => item.kind === 'READY').length : 0, attentionCount: complete && needsRecovery ? 1 : 0,
      unreadCount: complete ? loaded.filter(item => item.unread).length + (outcome === 'empty' && !read ? 1 : 0) : 0, highlight: complete ? loaded[0] : null,
      unreadActionRequiredCount: hasUnreadAction ? 1 : 0, actionRequiredHighlight: hasUnreadAction ? actionNotice : null});
    if (path.endsWith('/extractions')) return response({schemaVersion: 'native-extraction-notification-list.v3',
      profile: job.profile, dataEpoch: job.dataEpoch, items: complete ? loaded : [], nextCursor: outcome === 'empty' ? 'next-page' : null});
    throw new Error('Unexpected completion request: ' + method + ' ' + path);
  });
  const requester = new NativeExtractionJobRequester({apiOrigin: 'https://api.pinpop.test', placeProfile: 'NAVER_V1', fetch: fetcher as typeof fetch});
  Object.assign(session.auth, {
    requestExtractionJobs: (query: any, signal: AbortSignal) => requester.list(token, query, signal),
    requestExtractionJob: (id: string, signal: AbortSignal) => requester.get(token, id, signal),
    requestExtractionResult: (id: string, signal: AbortSignal) => requester.result(token, id, signal),
    resolveExtractionNotification: (resumeId: string, signal: AbortSignal) => requester.resolveNotification(token, resumeId, signal),
    requestExtractionNotifications: (query: any, signal: AbortSignal) => requester.notifications(token, query, signal),
    requestExtractionNotificationSummary: (signal: AbortSignal) => requester.notificationSummary(token, signal),
    markExtractionNotificationRead: (id: string, revision: number, signal: AbortSignal) => requester.markNotificationRead(token, id, revision, signal),
    requestSavedPlaceLibrary: vi.fn(async () => ({kind: 'success', value: {
      schemaVersion: 'pinpop-saved-place-library.v1',
      query: {category: 'ALL', favoriteOnly: false, execution: 'ALL', sort: 'RECENT', timeZone: 'Asia/Seoul', weekStart: '2026-11-02', weekEndExclusive: '2026-11-09'},
      library: {activeTotal: complete && outcome === 'saved' ? job.completion.savedPlaceCount : 0},
      counts: {total: complete && outcome === 'saved' ? job.completion.savedPlaceCount : 0, pending: 0, thisWeek: 0, visited: 0},
      items: [], page: {limit: 20, nextCursor: null},
    }})),
  });
  return {job, calls, finish: () => {complete = true;}, loseListOnce: () => {unavailableOnce = true;},
    changeSummary: (change: 'same' | 'replace' | 'error') => {summaryChange = change;},
    response: (id: string) => ({actionIdentifier: 'expo.modules.notifications.actions.DEFAULT', notification: {
      request: {identifier: id, trigger: {type: 'push', payload}},
    }})};
}

function foreground(state: string) {
  os.appState = state;
  os.appStateListeners.forEach(listener => listener(state));
}

function expectNoImplicitSelectionOrSave(root: any, calls: {path: string; method: string}[]) {
  expect(elements(root, 'notification-screen')).toHaveLength(0);
  expect(elements(root, 'result')).toHaveLength(0);
  expect(calls.filter(call => /\/(result|read|batch|place-selection-proofs)$/.test(call.path))).toEqual([]);
  expect(session.auth.savePlaceCards).not.toHaveBeenCalled();
  expect(session.auth.saveNeutralPlaceCards).not.toHaveBeenCalled();
  expect(session.auth.requestMapPlaceSave).not.toHaveBeenCalled();
  expect(session.analytics.mock.calls.filter(([event]) => event.name === 'card_saved')).toEqual([]);
}

describe('production completion push to app and saved projections', () => {
  it.each([
    ['ios', 'cold'], ['android', 'warm'],
  ] as const)('%s %s saved push keeps the active route and refreshes the archive', async (platform, entry) => {
    os.platform = platform;
    const server = completionServer('saved');
    let root: any;
    if (entry === 'cold') {
      session.auth.state = {phase: 'bootstrapping'};
      os.lastResponse = server.response('cold-completion');
      root = await settle();
      expect(server.calls).toEqual([]);
      server.finish();
      session.auth.state = {phase: 'authenticated', policyAcceptanceRequired: false};
    } else {
      root = await settle();
      one(root, 'navigation').props.onSelect('archive');
      root = await settle();
      session.archive.setScrollOffset(812);
      server.finish();
      os.responses.forEach(listener => listener(server.response('warm-completion')));
    }
    root = await settle();
    expect(server.calls.filter(call => call.path.endsWith('/resolutions'))).toHaveLength(1);
    expect(server.calls.some(call => call.path.endsWith('/extraction-jobs/' + server.job.jobId))).toBe(true);
    expect(one(root, 'navigation').props.selectedRoute).toBe(entry === 'cold' ? 'map' : 'archive');
    if (entry === 'warm') expect(session.archive.snapshot().scrollOffset).toBe(812);
    expect(session.queue.notificationSummary.unreadCount).toBe(1);
    expect(session.queue.notificationSummary.unreadActionRequiredCount).toBe(0);
    expect(session.invalidations).toBe(1);
    expectNoImplicitSelectionOrSave(root, server.calls);

    os.responses.forEach(listener => listener(server.response('duplicate-completion')));
    os.arrivals.forEach(listener => listener(server.response('arrival-completion').notification));
    root = await settle();
    expect(session.invalidations).toBe(1);
    expectNoImplicitSelectionOrSave(root, server.calls);
    if (entry === 'warm') {one(root, 'navigation').props.onSelect('map'); root = await settle();}
    expect(one(root, 'map').props.invalidationGeneration).toBe(1);
    const banner = expand(one(root, 'map').props.statusContent);
    expect(elements(banner, 'Pressable').filter(element => element.props.testID === 'extraction-selection-banner')).toHaveLength(0);
    one(root, 'navigation').props.onSelect('archive'); await settle();
    expect(session.auth.requestSavedPlaceLibrary).toHaveBeenCalled();
    expect(session.archive.snapshot()).toMatchObject({phase: 'loaded', response: {library: {activeTotal: server.job.completion.savedPlaceCount}}});
  });

  it.each([
    ['ios', 'cold', 'partial'], ['android', 'warm', 'partial'], ['android', 'warm', 'failed'],
    ['ios', 'cold', 'confirmation'], ['android', 'warm', 'confirmation'],
    ['ios', 'cold', 'mixed'], ['android', 'warm', 'mixed'],
  ] as const)('%s %s %s push opens the requested result after reading the fresh job', async (platform, entry, outcome) => {
    os.platform = platform;
    const server = completionServer(outcome);
    const tap = server.response('action-needed');
    let root: any;
    if (entry === 'cold') {
      session.auth.state = {phase: 'bootstrapping'};
      os.lastResponse = tap;
      await settle();
      expect(server.calls).toEqual([]);
      server.finish();
      session.auth.state = {phase: 'authenticated', policyAcceptanceRequired: false};
    } else {
      root = await settle();
      one(root, 'navigation').props.onSelect('archive');
      await settle();
      server.finish();
      os.arrivals.forEach(listener => listener(tap.notification));
      root = await settle();
      expectNoImplicitSelectionOrSave(root, server.calls);
      os.responses.forEach(listener => listener(tap));
    }

    root = await settle();
    const jobPath = '/api/v3/extraction-jobs/' + server.job.jobId;
    const resultCalls = () => server.calls.filter(call => call.path.endsWith('/result'));
    const readCalls = () => server.calls.filter(call => call.path.endsWith('/read'));
    expect(resultCalls()).toEqual([{path: jobPath + '/result', method: 'GET', body: null}]);
    expect(server.calls.findIndex(call => call.path === jobPath)).toBeLessThan(server.calls.indexOf(resultCalls()[0]!));
    expect(elements(root, 'notification-screen')).toHaveLength(0);
    if (outcome === 'failed') {
      expect(session.queue.resultState).toMatchObject({kind: 'manual-search', job: {jobId: server.job.jobId}});
      expect(elements(root, 'recovery')).toHaveLength(1);
      expect(readCalls()).toEqual([]);
      const modal = elements(root, 'Modal').find(element => typeof element.props.onShow === 'function')!;
      modal.props.onShow();
      await settle();
    } else {
      expect(one(root, 'result').props.presentation.counts.selected).toBe(outcome === 'mixed' ? 2 : 1);
    }

    os.responses.forEach(listener => listener(tap));
    await settle();
    expect(resultCalls()).toHaveLength(1);
    expect(readCalls()).toEqual([{
      path: '/api/v3/native-notifications/extractions/' + server.job.jobId + '/read',
      method: 'PUT', body: {notificationRevision: server.job.notificationRevision},
    }]);
    expect(session.invalidations).toBe(0);
    expect(server.calls.filter(call => /\/(batch|place-selection-proofs)$/.test(call.path))).toEqual([]);
    expect(session.analytics.mock.calls.filter(([event]) => event.name === 'card_saved')).toEqual([]);
  });

  it('recovers a lost list response on foreground through actual app invalidation without client save or analytics', async () => {
    const server = completionServer('saved');
    let root = await settle();
    one(root, 'navigation').props.onSelect('archive'); root = await settle();
    session.archive.setScrollOffset(812);
    server.finish(); server.loseListOnce();
    os.responses.forEach(listener => listener(server.response('lost-list')));
    root = await settle();
    expectNoImplicitSelectionOrSave(root, server.calls);
    const before = session.auth.requestSavedPlaceLibrary.mock.calls.length;
    const beforeLists = server.calls.filter(call => call.path.endsWith('/extraction-jobs')).length;
    foreground('background'); root = await settle();
    foreground('active'); root = await settle();
    expect(one(root, 'navigation').props.selectedRoute).toBe('archive');
    expect(session.archive.snapshot()).toMatchObject({phase: 'loaded', scrollOffset: 812, response: {library: {activeTotal: server.job.completion.savedPlaceCount}}});
    expect(session.auth.requestSavedPlaceLibrary.mock.calls.length).toBeGreaterThan(before);
    expect(server.calls.filter(call => call.path.endsWith('/extraction-jobs')).length).toBeGreaterThan(beforeLists);
    expect(session.queue.state).toMatchObject({kind: 'ready', items: [server.job]});
    one(root, 'navigation').props.onSelect('map'); root = await settle();
    expect(one(root, 'map').props.invalidationGeneration).toBeGreaterThan(0);
    expectNoImplicitSelectionOrSave(root, server.calls);
  });

  it.each(['same', 'replace', 'error'] as const)('acknowledges the displayed older v3 empty result across %s summary before direct search', async change => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED', '1');
    const server = completionServer('empty'); server.finish();
    let root = await settle();
    expect(session.queue.notificationItems).toHaveLength(50);
    expect(session.queue.notificationItems.some((item: any) => item.jobId === server.job.jobId)).toBe(false);
    const banner = expand(one(root, 'map').props.statusContent);
    const action = one(banner, 'Pressable');
    expect(action.props.accessibilityLabel).toBe('장소를 직접 찾아 저장하세요');
    expectNoImplicitSelectionOrSave(root, server.calls);
    action.props.onPress(); root = await settle();
    expect(server.calls.filter(call => call.path.endsWith('/result'))).toHaveLength(1);
    expect(session.queue.resultState).toMatchObject({kind: 'manual-search', job: {jobId: server.job.jobId}});
    expect(elements(root, 'recovery')).toHaveLength(1);
    expect(server.calls.filter(call => call.path.endsWith('/read'))).toEqual([]);
    const modal = elements(root, 'Modal').find(element => typeof element.props.onShow === 'function')!;
    expect(modal).toBeDefined();
    server.changeSummary(change);
    os.arrivals.forEach(listener => listener(server.response('summary-changed').notification));
    root = await settle();
    if (change === 'error') expect(session.queue.notificationSummary).toBeNull();
    else if (change === 'replace') expect(session.queue.notificationSummary.actionRequiredHighlight.jobId).not.toBe(server.job.jobId);
    modal.props.onShow(); root = await settle();
    modal.props.onShow(); root = await settle(); // Repeated presentation callbacks cannot acknowledge twice.
    expect(server.calls.filter(call => call.path.endsWith('/read'))).toEqual([{
      path: '/api/v3/native-notifications/extractions/' + server.job.jobId + '/read',
      method: 'PUT', body: {notificationRevision: server.job.notificationRevision},
    }]);
    expect(one(root, 'recovery').props.available).toBe(true);
    one(root, 'recovery').props.onDirectFind(); root = await settle();
    expect(elements(root, 'recovery')).toHaveLength(0);
    expect(one(root, 'navigation').props.selectedRoute).toBe('map');
    expect(one(root, 'map').props.searchSession.snapshot()).toMatchObject({query: '', dropdown: true});
    expect(server.calls.filter(call => /\/(batch|place-selection-proofs)$/.test(call.path))).toEqual([]);
    expect(session.analytics.mock.calls.filter(([event]) => event.name === 'card_saved')).toEqual([]);
  });


  it.each(['owner', 'background', 'close'] as const)('rejects a detached recovery onShow after %s', async boundary => {
    const server = completionServer('empty'); server.finish();
    let root = await settle();
    one(expand(one(root, 'map').props.statusContent), 'Pressable').props.onPress();
    root = await settle();
    const modal = elements(root, 'Modal').find(element => typeof element.props.onShow === 'function')!;
    expect(modal).toBeDefined();
    if (boundary === 'owner') {
      session.auth.notificationPrincipalEpoch++;
      session.auth.principalBindingEpoch++;
      session.auth.savedPlacePrincipalEpoch++;
    } else if (boundary === 'background') foreground('background');
    else modal.props.onRequestClose();
    root = await settle();
    modal.props.onShow(); await settle();
    expect(server.calls.filter(call => call.path.endsWith('/read'))).toEqual([]);
  });

});
