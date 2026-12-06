vi.mock('../map', () => ({openNativeNaverMap: vi.fn()}));
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { SavedPlaceCardBatchRequest } from '@pinpop/shared';

import type { AuthenticatedNativeSavedPlaceCardRequestResult } from '../auth';
import { readyExtractionSelection } from '../extraction-jobs/extraction-job.test-fixtures';

const hooks = vi.hoisted(() => {
  interface EffectSlot {
    cleanup?: () => void;
    deps?: readonly unknown[];
  }
  const runtime = {
    callbackIndex: 0,
    callbackSlots: [] as Array<{ value: unknown; deps: readonly unknown[] }>,
    effectIndex: 0,
    effectSlots: [] as EffectSlot[],
    refIndex: 0,
    refSlots: [] as Array<{ current: unknown }>,
    stateIndex: 0,
    stateSlots: [] as unknown[],
    beginRender() {
      runtime.callbackIndex = 0;
      runtime.effectIndex = 0;
      runtime.refIndex = 0;
      runtime.stateIndex = 0;
    },
    reset() {
      for (const effect of runtime.effectSlots) {
        effect.cleanup?.();
      }
      runtime.effectSlots = [];
      runtime.callbackSlots = [];
      runtime.refSlots = [];
      runtime.stateSlots = [];
      runtime.beginRender();
    },
    useCallback<T>(callback: T, deps: readonly unknown[]): T {
      const index = runtime.callbackIndex++;
      const previous = runtime.callbackSlots[index];
      if (previous && previous.deps.length === deps.length && previous.deps.every((v, i) => v === deps[i]))
        return previous.value as T;
      runtime.callbackSlots[index] = { value: callback, deps };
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
    useImperativeHandle<T>(ref: { current: T | null } | null, create: () => T) {
      if (ref !== null) {
        ref.current = create();
      }
    },
    useMemo<T>(factory: () => T): T {
      return factory();
    },
    useRef<T>(initialValue: T) {
      const index = runtime.refIndex++;
      runtime.refSlots[index] ??= { current: initialValue };
      return runtime.refSlots[index] as { current: T };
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
    useSyncExternalStore<T>(
      _subscribe: (listener: () => void) => () => void,
      getSnapshot: () => T,
    ): T {
      return getSnapshot();
    },
  };
  return runtime;
});

const nativeHarness = vi.hoisted(() => {
  (globalThis as { __DEV__?: boolean }).__DEV__ = true;
  delete process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_DEV_FIXTURE;
  process.env.EXPO_PUBLIC_PINPOP_API_BASE_URL = 'https://api.pinpop.test';

  interface DeferredResponse {
    promise: Promise<unknown>;
    reject: (reason: unknown) => void;
    resolve: (value: unknown) => void;
  }
  const runtime = {
    announcements: [] as string[],
    deferred: [] as DeferredResponse[],
    openedUrls: [] as string[],
    requestedUrls: [] as string[],
    defer() {
      let reject!: (reason: unknown) => void;
      let resolve!: (value: unknown) => void;
      const promise = new Promise<unknown>((resolvePromise, rejectPromise) => {
        resolve = resolvePromise;
        reject = rejectPromise;
      });
      const entry = { promise, reject, resolve };
      runtime.deferred.push(entry);
      return entry;
    },
    reset() {
      runtime.announcements = [];
      runtime.deferred = [];
      runtime.openedUrls = [];
      runtime.requestedUrls = [];
    },
  };
  return runtime;
});

const nativeAuthHarness = vi.hoisted(() => {
  const success = {
    kind: 'success' as const,
    body: {
      schemaVersion: 'saved-place-card-batch.v1',
      items: [
        {
          selectionIndex: 0,
          cardId: '20000000-0000-4000-8000-000000000150',
          outcome: 'CREATED',
          revision: 1,
        },
      ],
    },
  };
  const runtime = {
    active: true,
    placeProfile: undefined as 'NAVER_V1' | undefined,
    placeDataEpoch: '10000000-0000-4000-8000-000000000001',
    createExtractionJob: vi.fn(),
    requestExtractionJobs: vi.fn(),
    epoch: 1,
    notificationEpochOverride: null as number | null,
    success,
    state: { phase: 'authenticated', policyAcceptanceRequired: false } as Record<string, unknown>,
    acceptCurrentPolicy: vi.fn(),
    confirmSavedPlaceSession: vi.fn(async () => 'completed' as const),
    login: vi.fn(async () => undefined),
    prepareSavedPlacePolicyConsent: vi.fn(async () => true),
    reloadSavedPlaceSession: vi.fn(async () => 'completed' as const),
    savePlaceCards: vi.fn(
      async (
        _request: SavedPlaceCardBatchRequest,
        _signal: AbortSignal,
      ): Promise<AuthenticatedNativeSavedPlaceCardRequestResult> => success,
    ),
    reset() {
      runtime.active = true;
      runtime.placeProfile = undefined;
      runtime.createExtractionJob.mockReset();
      runtime.requestExtractionJobs.mockReset();
      runtime.epoch = 1;
      runtime.notificationEpochOverride = null;
      runtime.placeDataEpoch = '10000000-0000-4000-8000-000000000001';
      runtime.state = { phase: 'authenticated', policyAcceptanceRequired: false };
      runtime.acceptCurrentPolicy.mockClear();
      runtime.confirmSavedPlaceSession.mockClear();
      runtime.login.mockClear();
      runtime.prepareSavedPlacePolicyConsent.mockClear();
      runtime.reloadSavedPlaceSession.mockClear();
      runtime.savePlaceCards.mockClear();
      runtime.savePlaceCards.mockResolvedValue(success);
    },
  };
  return runtime;
});

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    forwardRef: (render: unknown) => render,
    useCallback: hooks.useCallback,
    useEffect: hooks.useEffect,
    useLayoutEffect: hooks.useEffect,
    useImperativeHandle: hooks.useImperativeHandle,
    useMemo: hooks.useMemo,
    useRef: hooks.useRef,
    useState: hooks.useState,
    useSyncExternalStore: hooks.useSyncExternalStore,
  };
});

vi.mock('expo-crypto', () => ({
  randomUUID: () => '01890f2e-b844-4e9f-a4d2-2f9a1a79c03b',
}));

vi.mock('../auth', () => ({
  useNativeAuth: () => ({
    placeProfile: nativeAuthHarness.placeProfile,
    placeProducersEnabled: true,
    placeDataEpoch: nativeAuthHarness.placeDataEpoch,
    currentPlaceDataEpoch: () => nativeAuthHarness.placeDataEpoch,
    createExtractionJob: nativeAuthHarness.createExtractionJob,
    requestExtractionJobs: nativeAuthHarness.requestExtractionJobs,
    currentAccessToken: () => `pp_at_v1.${'A'.repeat(43)}`,
    state: nativeAuthHarness.state,
    savedPlaceRuntimeActive: nativeAuthHarness.active,
    savedPlacePrincipalEpoch: nativeAuthHarness.epoch,
    notificationPrincipalEpoch: nativeAuthHarness.notificationEpochOverride ?? nativeAuthHarness.epoch,
    currentSavedPlacePrincipalEpoch: () => nativeAuthHarness.epoch,
    savePlaceCards: nativeAuthHarness.savePlaceCards,
    confirmSavedPlaceSession: nativeAuthHarness.confirmSavedPlaceSession,
    reloadSavedPlaceSession: nativeAuthHarness.reloadSavedPlaceSession,
    prepareSavedPlacePolicyConsent: nativeAuthHarness.prepareSavedPlacePolicyConsent,
    acceptCurrentPolicy: nativeAuthHarness.acceptCurrentPolicy,
    login: nativeAuthHarness.login,
  }),
  AuthenticatedNativeSavedPlaceCardRequestAborted: class extends Error {},
}));

vi.mock('expo/fetch', () => ({
  fetch: (...args: Parameters<typeof fetch>) => globalThis.fetch(...args),
}));
vi.mock('./manual-search-sheet', () => ({ ManualSearchSheet: 'mock-manual-search-sheet' }));
vi.mock('./identity-choice-sheet', () => ({IdentityChoiceSheet: 'mock-identity-sheet'}));
vi.mock('./source-information-choice-sheet', () => ({ SourceInformationChoiceSheet: 'mock-source-information-sheet' }));
vi.mock('react-native', () => ({
  AppState: { addEventListener: () => ({ remove: vi.fn() }) },
  AccessibilityInfo: {
    announceForAccessibility: (message: string) => nativeHarness.announcements.push(message),
    sendAccessibilityEvent: vi.fn(),
  },
  InteractionManager: {
    runAfterInteractions: (task: () => void) => {
      task();
      return { cancel: vi.fn() };
    },
  },
  Linking: {
    openURL: async (url: string) => {
      nativeHarness.openedUrls.push(url);
    },
  },
  Platform: { OS: 'android' },
  View: 'mock-view',
}));

vi.mock('./place-candidate-selection-screen', () => ({
  PlaceCandidateSelectionScreen: 'mock-result-screen',
  PlaceResolutionFailureScreen: 'mock-failure-screen',
  PlaceResolutionLoadingScreen: 'mock-loading-screen',
  UrlEntryBottomSheet: 'mock-url-sheet',
  isVerifiedKakaoPlaceUrl: (value: string) =>
    /^https:\/\/place\.map\.kakao\.com\/[0-9]+\/?$/.test(value),
}));

vi.mock('./resolution-request', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./resolution-request')>();
  return {
    ...actual,
    requestPlaceCandidateResolution: (url: string, signal: AbortSignal) => {
      nativeHarness.requestedUrls.push(url);
      const deferred = nativeHarness.deferred.shift();
      if (deferred === undefined) {
        throw new Error('Missing deferred place response.');
      }
      signal.addEventListener('abort', () => {
        const error = new Error('aborted');
        error.name = 'AbortError';
        deferred.reject(error);
      });
      return deferred.promise;
    },
  };
});

import {
  parsePlaceCandidateResolutionResponseV3,
  projectAuthProblemAction,
  type PlaceCandidateResolutionResponseV3,
  type PlaceSelectionCommitment,
} from '@pinpop/shared';
import { createNativePlaceResolutionDevFixtureV3 } from './dev-fixtures';
import { PlaceResolutionRequestError } from './resolution-request';
import {
  PlaceCandidateSelectionApp,
  type PlaceCandidateSelectionAppProps,
  type PlaceCandidateSelectionSessionHandle,
} from './place-candidate-selection-app';
import appSource from './place-candidate-selection-app.tsx?raw';

interface TestElement {
  readonly props: Readonly<Record<string, unknown>>;
  readonly type: unknown;
}

function isTestElement(value: unknown): value is TestElement {
  return typeof value === 'object' && value !== null && 'type' in value && 'props' in value;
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

function findOne(root: unknown, type: string): TestElement {
  const matches = findElements(root, (element) => element.type === type);
  expect(matches).toHaveLength(1);
  return matches[0]!;
}

const renderComponent = PlaceCandidateSelectionApp as unknown as (
  props: PlaceCandidateSelectionAppProps,
  ref: { current: PlaceCandidateSelectionSessionHandle | null },
) => TestElement;

function createProps(
  commitSelections: (commitment: PlaceSelectionCommitment) => void = vi.fn(),
): PlaceCandidateSelectionAppProps {
  return {
    active: false,
    commitSelections,
    loginReturnTarget: 'map',
    onAuthLoginRequested: vi.fn(),
    onAuthPolicyRequested: vi.fn(),
    onCancelRequest: vi.fn(),
    onDiscardedRecheckDismissed: vi.fn(),
    onInputProblem: vi.fn(),
    onModalDismissed: vi.fn(),
    onRequestStarted: vi.fn(),
    onReturnToPrimary: vi.fn(),
  };
}

function render(
  props: PlaceCandidateSelectionAppProps,
  ref: { current: PlaceCandidateSelectionSessionHandle | null },
  active = props.active,
) {
  hooks.beginRender();
  return renderComponent({ ...props, active }, ref);
}

async function flushPromises() {
  await Promise.resolve();
  await Promise.resolve();
}

async function loadReadyResult(
  props: PlaceCandidateSelectionAppProps,
  ref: { current: PlaceCandidateSelectionSessionHandle | null },
  url = 'https://www.instagram.com/p/PinPopNative123/',
): Promise<TestElement> {
  const deferred = nativeHarness.defer();
  let root = render(props, ref);
  ref.current!.openUrlEntry();
  root = render(props, ref);
  (findOne(root, 'mock-url-sheet').props.onChangeDraft as (value: string) => void)(url);
  root = render(props, ref);
  (findOne(root, 'mock-url-sheet').props.onSubmit as () => void)();
  deferred.resolve(createNativePlaceResolutionDevFixtureV3('ready', true));
  await flushPromises();
  return render(props, ref, true);
}

function createRetryableFailedResponse(): PlaceCandidateResolutionResponseV3 {
  const response = createNativePlaceResolutionDevFixtureV3('partial', true);
  return parsePlaceCandidateResolutionResponseV3({
    ...response,
    places: response.places.map((place) => ({
      ...place,
      lookup: {
        ...place.lookup,
        status: 'FAILED',
        reasonCode: 'KAKAO_UPSTREAM_UNAVAILABLE',
        warningCodes: [],
        retryable: true,
        observedCount: 0,
        retainedCount: 0,
        rejectedCount: 0,
        requiresSelection: false,
        candidates: [],
      },
    })),
    status: 'FAILED',
    reasonCode: 'KAKAO_FAILED',
    saveProof: null,
    warningCodes: ['SOME_LOOKUPS_FAILED'],
    retryable: true,
  });
}

describe('Native place candidate selection session', () => {
  beforeEach(() => {
    hooks.reset();
    nativeHarness.reset();
    nativeAuthHarness.reset();
  });

  it('consumes a shared revision once without submitting and keeps manual autofocus separate', () => {
    const consumed = vi.fn(), interaction = vi.fn();
    const props = {...createProps(), pendingSharedEntry: {isCurrent: () => true, revision: 1, input: {kind: 'accepted' as const, url: 'https://www.instagram.com/p/ABCDE/'}},
      onSharedEntryConsumed: consumed, onSharedEntryInteraction: interaction};
    const ref = {current: null as PlaceCandidateSelectionSessionHandle | null};
    render(props, ref); let root = render(props, ref);
    expect(findOne(root, 'mock-url-sheet').props).toMatchObject({visible: true, sharedInput: true, draft: props.pendingSharedEntry.input.url});
    expect(consumed).toHaveBeenCalledExactlyOnceWith(1);
    expect(nativeHarness.announcements).toEqual(['공유한 URL을 불러왔습니다. 내용을 확인한 뒤 정보 추출하기를 선택하세요.']);
    expect(nativeHarness.requestedUrls).toEqual([]);
    expect(nativeAuthHarness.createExtractionJob).not.toHaveBeenCalled();
    expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();
    (findOne(root, 'mock-url-sheet').props.onChangeDraft as (v: string) => void)('');
    root = render(props, ref);
    expect(interaction).toHaveBeenCalledOnce();
    expect(findOne(root, 'mock-url-sheet').props.sharedNotice).toBeNull();
    expect(findOne(root, 'mock-url-sheet').props.sharedInput).toBe(true);
    (findOne(root, 'mock-url-sheet').props.onDismiss as () => void)();
    expect(props.onReturnToPrimary).toHaveBeenCalledOnce();
    expect(props.onModalDismissed).not.toHaveBeenCalled();
    root = render(props, ref);
    expect(findOne(root, 'mock-url-sheet').props.visible).toBe(false);
    ref.current!.openUrlEntry(); root = render(props, ref);
    expect(findOne(root, 'mock-url-sheet').props.sharedInput).toBe(false);
  });

  it('replaces a share with a safe rejected summary and defers initial display until authenticated', () => {
    const consumed = vi.fn();
    let props: PlaceCandidateSelectionAppProps = {...createProps(), onSharedEntryConsumed: consumed,
      pendingSharedEntry: {isCurrent: () => true, revision: 1, input: {kind: 'accepted', url: 'https://www.instagram.com/p/OLDER/'}}};
    const ref = {current: null as PlaceCandidateSelectionSessionHandle | null};
    nativeAuthHarness.state = {phase: 'anonymous'};
    render(props, ref); expect(consumed).not.toHaveBeenCalled();
    props = {...props, pendingSharedEntry: {isCurrent: () => true, revision: 2, input: {kind: 'rejected', message: 'URL은 한 번에 하나만 공유할 수 있습니다.'}}};
    nativeAuthHarness.state = {phase: 'authenticated', policyAcceptanceRequired: false};
    render(props, ref); const root = render(props, ref);
    expect(consumed).toHaveBeenCalledExactlyOnceWith(2);
    expect(findOne(root, 'mock-url-sheet').props).toMatchObject({draft: '', sharedInput: true,
      sharedNotice: {rejected: true, message: '공유한 URL을 사용할 수 없습니다. URL은 한 번에 하나만 공유할 수 있습니다.'}});
    expect(nativeHarness.requestedUrls).toEqual([]);
  });

  it('discards backgrounded Naver proofs and hands only the same-owner locator to foreground recovery', async () => {
    const {parseNeutralExtractionSelection} = await import('@pinpop/shared/extraction-job');
    const {naverFixtureSelection} = await import('../extraction-jobs/naver-job.test-fixtures');
    nativeAuthHarness.placeProfile = 'NAVER_V1';
    nativeAuthHarness.notificationEpochOverride = 1;
    const onPreparedResultInvalidated = vi.fn();
    const props = {...createProps(), active: true, onPreparedResultInvalidated};
    const ref = {current: null as PlaceCandidateSelectionSessionHandle | null};
    render(props, ref);
    ref.current!.openPreparedResult(parseNeutralExtractionSelection(naverFixtureSelection));
    expect(findOne(render(props, ref), 'mock-result-screen')).toBeDefined();

    nativeAuthHarness.active = false;
    nativeAuthHarness.epoch = 2;
    render(props, ref);
    expect(onPreparedResultInvalidated).toHaveBeenCalledExactlyOnceWith({
      jobId: naverFixtureSelection.job.jobId, owner: 1, epoch: naverFixtureSelection.dataEpoch,
    });
    expect(findElements(render(props, ref), node => node.type === 'mock-result-screen')).toHaveLength(0);
    nativeAuthHarness.active = true;
    render(props, ref);
    expect(onPreparedResultInvalidated).toHaveBeenCalledOnce();
    expect(nativeAuthHarness.createExtractionJob).not.toHaveBeenCalled();
    expect(nativeAuthHarness.requestExtractionJobs).not.toHaveBeenCalled();
    expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();

    // A foreground read must supply a fresh result; the disposed proof is never restored locally.
    ref.current!.openPreparedResult(parseNeutralExtractionSelection(naverFixtureSelection));
    expect(findOne(render(props, ref), 'mock-result-screen')).toBeDefined();
    expect(onPreparedResultInvalidated).toHaveBeenCalledOnce();
  });

  it.each(['owner', 'epoch', 'inactive'] as const)('never resumes a Naver result across %s invalidation', async reason => {
    const {parseNeutralExtractionSelection} = await import('@pinpop/shared/extraction-job');
    const {naverFixtureSelection} = await import('../extraction-jobs/naver-job.test-fixtures');
    nativeAuthHarness.placeProfile = 'NAVER_V1';
    const onPreparedResultInvalidated = vi.fn();
    const props = {...createProps(), active: true, onPreparedResultInvalidated};
    const ref = {current: null as PlaceCandidateSelectionSessionHandle | null};
    render(props, ref);
    ref.current!.openPreparedResult(parseNeutralExtractionSelection(naverFixtureSelection));
    render(props, ref);
    if (reason === 'epoch') nativeAuthHarness.placeDataEpoch = '20000000-0000-4000-8000-000000000002';
    else nativeAuthHarness.epoch = 2;
    render(props, ref, reason !== 'inactive');
    expect(findElements(render(props, ref, reason !== 'inactive'), node => node.type === 'mock-result-screen')).toHaveLength(0);
    if (reason === 'inactive') expect(onPreparedResultInvalidated).not.toHaveBeenCalled();
    else expect(onPreparedResultInvalidated).toHaveBeenCalledExactlyOnceWith(null);
    expect(nativeAuthHarness.createExtractionJob).not.toHaveBeenCalled();
    expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();
  });

  it('rechecks a malformed accepted v3 create with the exact frozen request and no automatic legacy retry', async () => {
    const {NativeExtractionJobRequester} = await import('../extraction-jobs/extraction-job-request');
    const fetcher = vi.fn<typeof fetch>().mockResolvedValueOnce(new Response('{}', {headers: {'Content-Type': 'application/json'}}))
      .mockResolvedValueOnce(new Response(JSON.stringify({schemaVersion: 'extraction-job.v3', completion: {schemaVersion: 'extraction-completion.v1', mode: 'HYBRID', outcome: 'PENDING', reason: null, savedPlaceCount: 0, createdPlaceCount: 0, newlyLinkedPlaceCount: 0}, profile: 'NAVER_V1', dataEpoch: nativeAuthHarness.placeDataEpoch,
        jobId: '20000000-0000-4000-8000-000000000001', status: 'QUEUED', revision: 1, notificationRevision: 1,
        createdAt: '2026-10-01T00:00:00Z', processingDeadlineAt: '2026-10-01T00:15:00Z', expiresAt: '2026-10-02T00:00:00Z', completedAt: null,
        failureCode: null, failureDiagnostic: null, retryable: false, candidateCount: null, dismissed: false}), {headers: {'Content-Type': 'application/json', 'PinPop-Server-Time': '2026-10-01T00:00:00Z'}}));
    const requester = new NativeExtractionJobRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch, placeProfile: 'NAVER_V1'});
    nativeAuthHarness.placeProfile = 'NAVER_V1';
    nativeAuthHarness.createExtractionJob.mockImplementation((input, signal) => requester.create('pp_at_v1.'+'A'.repeat(43), input, signal));
    const onJobCreated = vi.fn();
    const props = {...createProps(), active: true, onJobCreated};
    const ref = {current: null as PlaceCandidateSelectionSessionHandle | null};
    render(props, ref); ref.current!.openUrlEntry(); let root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onChangeDraft as (v: string) => void)('https://www.instagram.com/p/ABCDE/');
    root = render(props, ref); (findOne(root, 'mock-url-sheet').props.onSubmit as () => void)();
    await vi.waitFor(() => {root = render(props, ref); expect(findOne(root, 'mock-failure-screen').props.canRetry).toBe(true);});
    expect(fetcher).toHaveBeenCalledOnce(); expect(onJobCreated).not.toHaveBeenCalled();
    (findOne(root, 'mock-failure-screen').props.onRetry as () => void)();
    await vi.waitFor(() => expect(onJobCreated).toHaveBeenCalledOnce());
    expect(fetcher).toHaveBeenCalledTimes(2); expect(fetcher.mock.calls[0]?.[1]?.body).toBe(fetcher.mock.calls[1]?.[1]?.body);
    expect(fetcher.mock.calls.every(([target]) => String(target).endsWith('/api/v3/extraction-jobs'))).toBe(true);
    expect(nativeHarness.requestedUrls).toEqual([]);
  });

  it.each(['end', 'prepared-result'] as const)('releases an unknown create when the interaction changes through %s', async boundary => {
    const {NativeExtractionJobRequester} = await import('../extraction-jobs/extraction-job-request');
    const crypto = await import('expo-crypto');
    const uuid = vi.spyOn(crypto, 'randomUUID').mockReturnValueOnce('30000000-0000-4000-8000-000000000001')
      .mockReturnValueOnce('30000000-0000-4000-8000-000000000002');
    try {
      const fetcher = vi.fn<typeof fetch>().mockResolvedValueOnce(new Response('{}', {headers: {'Content-Type': 'application/json'}}))
        .mockResolvedValueOnce(new Response(JSON.stringify({schemaVersion: 'extraction-job.v3', completion: {schemaVersion: 'extraction-completion.v1', mode: 'HYBRID', outcome: 'PENDING', reason: null, savedPlaceCount: 0, createdPlaceCount: 0, newlyLinkedPlaceCount: 0}, profile: 'NAVER_V1', dataEpoch: nativeAuthHarness.placeDataEpoch,
          jobId: '20000000-0000-4000-8000-000000000001', status: 'QUEUED', revision: 1, notificationRevision: 1,
          createdAt: '2026-10-01T00:00:00Z', processingDeadlineAt: '2026-10-01T00:15:00Z', expiresAt: '2026-10-02T00:00:00Z', completedAt: null,
          failureCode: null, failureDiagnostic: null, retryable: false, candidateCount: null, dismissed: false}), {headers: {'Content-Type': 'application/json', 'PinPop-Server-Time': '2026-10-01T00:00:00Z'}}));
      const requester = new NativeExtractionJobRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch, placeProfile: 'NAVER_V1'});
      nativeAuthHarness.placeProfile = 'NAVER_V1';
      nativeAuthHarness.createExtractionJob.mockImplementation((input, signal) => requester.create('pp_at_v1.'+'A'.repeat(43), input, signal));
      const onJobCreated = vi.fn(), props = {...createProps(), active: true, onJobCreated};
      const ref = {current: null as PlaceCandidateSelectionSessionHandle | null};
      render(props, ref); ref.current!.openUrlEntry(); let tree = render(props, ref);
      (findOne(tree, 'mock-url-sheet').props.onChangeDraft as (v: string) => void)('https://www.instagram.com/p/ABCDE/');
      tree = render(props, ref); (findOne(tree, 'mock-url-sheet').props.onSubmit as () => void)();
      await vi.waitFor(() => {tree = render(props, ref); expect(findOne(tree, 'mock-failure-screen').props.canRetry).toBe(true);});
      if (boundary === 'end') ref.current!.abortAndClear();
      else ref.current!.openPreparedResult(readyExtractionSelection);
      render(props, ref); ref.current!.openUrlEntry(); tree = render(props, ref);
      (findOne(tree, 'mock-url-sheet').props.onChangeDraft as (v: string) => void)('https://www.instagram.com/p/FGHIJ/');
      tree = render(props, ref); (findOne(tree, 'mock-url-sheet').props.onSubmit as () => void)();
      await vi.waitFor(() => expect(onJobCreated).toHaveBeenCalledOnce());
      expect(fetcher).toHaveBeenCalledTimes(2);
      const bodies = fetcher.mock.calls.map(([, init]) => JSON.parse(String(init?.body)));
      expect(bodies.map(body => body.url)).toEqual(['https://www.instagram.com/p/ABCDE/', 'https://www.instagram.com/p/FGHIJ/']);
      expect(bodies[0].clientRequestId).not.toBe(bodies[1].clientRequestId);
      expect(nativeHarness.requestedUrls).toEqual([]);
    } finally { uuid.mockRestore(); }
  });

  it.each([
    {code: 'SEARCH_DISABLED', status: 503, title: 'Search disabled'},
    {code: 'SEARCH_RESULT_TOO_LARGE', status: 502, title: 'Search result too large'},
  ])('preserves terminal manual search error $code through the production hook and requester', async ({code, status, title}) => {
    const fetcher = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({
      type: 'https://pinpop.example/problems/place-manual-search', title, status, code, retryable: false,
    }), {status, headers: {'Content-Type': 'application/problem+json'}}));
    try {
      const props = {...createProps(), commitSelections: undefined};
      const ref = {current: null as PlaceCandidateSelectionSessionHandle | null};
      render(props, ref); ref.current!.openPreparedResult(readyExtractionSelection);
      let tree = render(props, ref, true);
      (findOne(tree, 'mock-result-screen').props.onDirectFind as (row: unknown) => void)(null);
      tree = render(props, ref, true);
      (findOne(tree, 'mock-manual-search-sheet').props.onEvent as (event: unknown) => void)({type: 'EDIT', query: '언덕집'});
      tree = render(props, ref, true); (findOne(tree, 'mock-manual-search-sheet').props.onSearch as () => void)();
      await vi.waitFor(() => {
        tree = render(props, ref, true);
        expect(findOne(tree, 'mock-manual-search-sheet').props.draft).toMatchObject({status: 'ERROR', error: code});
      });
      expect(fetcher).toHaveBeenCalledOnce();
      expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();
    } finally { fetcher.mockRestore(); }
  });

  it.each([
    {code: 'REQUEST_INVALID', status: 400, retryable: false}, {code: 'RESULT_TOO_LARGE', status: 502, retryable: false},
    {code: 'PLACE_DATA_EPOCH_EXPIRED', status: 410, retryable: false}, {code: 'PLACE_CAPABILITY_UNAVAILABLE', status: 503, retryable: false},
    {code: 'SEARCH_TIMED_OUT', status: 504, retryable: true},
    {code: 'UNAVAILABLE', status: 503, retryable: false}, {code: 'UNAVAILABLE', status: 503, retryable: true},
    {code: 'UNAVAILABLE', status: 0, retryable: true},
  ])('carries neutral manual retryability $code/$status/$retryable through the actual requester and hook', async ({code, status, retryable}) => {
    const {parseNeutralExtractionSelection} = await import('@pinpop/shared/extraction-job');
    const {naverFixtureSelection} = await import('../extraction-jobs/naver-job.test-fixtures');
    nativeAuthHarness.placeProfile = 'NAVER_V1';
    const fetcher = vi.spyOn(globalThis, 'fetch');
    if (status === 0) fetcher.mockRejectedValue(new TypeError('offline'));
    else fetcher.mockResolvedValue(new Response(JSON.stringify({type: 'https://pinpop.example/problems/place-resolution', title: 'Place request failed', status, code, retryable, diagnostic: null}), {status, headers: {'Content-Type': 'application/problem+json'}}));
    try {
      const props = {...createProps(), commitSelections: undefined}, ref = {current: null as PlaceCandidateSelectionSessionHandle | null};
      render(props, ref); ref.current!.openPreparedResult(parseNeutralExtractionSelection(naverFixtureSelection));
      let tree = render(props, ref, true); (findOne(tree, 'mock-result-screen').props.onDirectFind as (row: unknown) => void)(null);
      tree = render(props, ref, true); (findOne(tree, 'mock-manual-search-sheet').props.onEvent as (event: unknown) => void)({type: 'EDIT', query: '언덕집'});
      tree = render(props, ref, true); (findOne(tree, 'mock-manual-search-sheet').props.onSearch as () => void)();
      await vi.waitFor(() => {tree = render(props, ref, true); expect(findOne(tree, 'mock-manual-search-sheet').props.draft).toMatchObject({status: 'ERROR', error: code, errorRetryable: retryable});});
      expect(fetcher).toHaveBeenCalledOnce(); expect(String(fetcher.mock.calls[0]?.[0])).toContain('/api/v3/place-searches');
      expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();
    } finally {fetcher.mockRestore();}
  });

  it.each(['LEGACY_V1', 'NAVER_V1'] as const)('%s distinguishes transport failures from invalid manual responses', async (profile) => {
    const {parseNeutralExtractionSelection} = await import('@pinpop/shared/extraction-job');
    const {naverFixtureSelection} = await import('../extraction-jobs/naver-job.test-fixtures');
    const variants = [
      {name: 'malformed JSON', retryable: false, response: () => new Response('{', {headers: {'Content-Type': 'application/json'}})},
      {name: 'invalid DTO', retryable: false, response: () => new Response('{}', {headers: {'Content-Type': 'application/json'}})},
      {name: 'wrong media', retryable: false, response: () => new Response('{}', {headers: {'Content-Type': 'text/plain'}})},
      {name: 'redirected response', retryable: false, response: () => Object.defineProperty(new Response('{}', {headers: {'Content-Type': 'application/json'}}), 'redirected', {value: true})},
      {name: 'different final URL', retryable: false, response: () => Object.defineProperty(new Response('{}', {headers: {'Content-Type': 'application/json'}}), 'url', {value: 'https://other.example/api/place-searches'})},
      {name: 'declared oversized body', retryable: false, response: () => new Response('{}', {headers: {'Content-Type': 'application/json', 'Content-Length': '65537'}})},
      {name: 'streamed oversized body', retryable: false, response: () => new Response(new Uint8Array(65537), {headers: {'Content-Type': 'application/json'}})},
      {name: 'invalid UTF-8', retryable: false, response: () => new Response(new Uint8Array([255]), {headers: {'Content-Type': 'application/json'}})},
      {name: 'fetch failure', retryable: true, response: undefined},
      {name: 'stream read failure', retryable: true, response: () => new Response(new ReadableStream({start(controller) {controller.error(new TypeError('connection lost'));}}), {headers: {'Content-Type': 'application/json'}})},
    ];
    for (const variant of variants) {
      hooks.reset(); nativeHarness.reset(); nativeAuthHarness.reset(); nativeAuthHarness.placeProfile = profile === 'NAVER_V1' ? profile : undefined;
      const fetcher = vi.spyOn(globalThis, 'fetch');
      if (variant.response) fetcher.mockResolvedValue(variant.response());
      else fetcher.mockRejectedValue(new TypeError('offline'));
      try {
        const props = {...createProps(), commitSelections: undefined}, ref = {current: null as PlaceCandidateSelectionSessionHandle | null};
        render(props, ref); ref.current!.openPreparedResult(profile === 'NAVER_V1' ? parseNeutralExtractionSelection(naverFixtureSelection) : readyExtractionSelection);
        let tree = render(props, ref, true); (findOne(tree, 'mock-result-screen').props.onDirectFind as (row: unknown) => void)(null);
        tree = render(props, ref, true); (findOne(tree, 'mock-manual-search-sheet').props.onEvent as (event: unknown) => void)({type: 'EDIT', query: '언덕집'});
        tree = render(props, ref, true); (findOne(tree, 'mock-manual-search-sheet').props.onSearch as () => void)();
        await vi.waitFor(() => {
          tree = render(props, ref, true);
          expect(findOne(tree, 'mock-manual-search-sheet').props.draft, variant.name).toMatchObject({status: 'ERROR', error: 'UNAVAILABLE', errorRetryable: variant.retryable});
        });
        expect(fetcher, variant.name).toHaveBeenCalledOnce();
        expect(String(fetcher.mock.calls[0]?.[0]), variant.name).toContain(profile === 'NAVER_V1' ? '/api/v3/place-searches' : '/api/v2/place-searches');
        expect(nativeAuthHarness.savePlaceCards, variant.name).not.toHaveBeenCalled();
      } finally {fetcher.mockRestore();}
    }
  });

  it('opens async candidates in the existing result screen without re-extraction or implicit saving', async () => {
    const onSaveCompleted = vi.fn();
    const props = { ...createProps(), commitSelections: undefined, onSaveCompleted };
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    render(props, ref);
    ref.current!.openPreparedResult(readyExtractionSelection);
    let root = render(props, ref, true);
    const result = findOne(root, 'mock-result-screen');
    expect(props.onRequestStarted).toHaveBeenCalledOnce();
    expect(nativeHarness.requestedUrls).toEqual([]);
    expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();
    expect(findOne(root, 'mock-url-sheet').props.visible).toBe(false);

    (result.props.onCommit as () => void)();
    await flushPromises();
    root = render(props, ref, true);
    expect(nativeAuthHarness.savePlaceCards).toHaveBeenCalledOnce();
    expect(nativeAuthHarness.savePlaceCards.mock.calls[0]![0]).toEqual({
      saveProof: readyExtractionSelection.saveProof,
      selectedCandidateIds: ['pc-1:kakao:123'],
      idempotencyKey: '01890f2e-b844-4e9f-a4d2-2f9a1a79c03b',
    });
    expect(onSaveCompleted).toHaveBeenCalledOnce();
    root = render(props, ref, true);
    expect(findElements(root, (item) => item.type === 'mock-result-screen')).toHaveLength(0);
  });

  it.each([{ withSourceRow: false, boundary: null }, { withSourceRow: true, boundary: null }, ...(['revision', 'job', 'source', 'principal', 'background', 'cancel'] as const).map(boundary => ({ withSourceRow: true, boundary }))])('recovers source row=$withSourceRow with $boundary boundary through production requester', async ({ withSourceRow, boundary }) => {
    const searchId = '00000000-0000-4000-8000-000000000210';
    const candidateId = `ms:${searchId}:kakao:123`;
    const proof = `ppsp1.test.${'A'.repeat(16)}.${'B'.repeat(40)}`;
    const candidate = {
      candidateId,
      provider: 'KAKAO',
      providerPlaceId: '123',
      placeName: '언덕집',
      categoryName: null,
      categoryGroupCode: null,
      categoryGroupName: null,
      phone: null,
      addressName: '대구 중구 동성로12길 82',
      roadAddressName: null,
      longitude: 128.6,
      latitude: 35.8,
      placeUrl: 'https://place.map.kakao.com/123',
      providerRank: 1,
      regionMatch: 'NOT_CONSTRAINED',
    };
    const requests: Array<{ path: string; body: unknown }> = [];
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
      const path = new URL(String(url)).pathname;
      const body = JSON.parse(String(init?.body));
      requests.push({ path, body });
      expect(new Headers(init?.headers).get('Authorization')).toMatch(/^Bearer pp_at_v1\./);
      const response =
        path === '/api/v2/place-searches'
          ? {
              schemaVersion: 'place-manual-search.v1',
              searchId,
              status: 'FOUND',
              candidates: [candidate],
              searchProof: proof,
              expiresAt: new Date(Date.now() + 300000).toISOString(),
            }
          : path === '/api/v2/saved-place-cards/source-information-comparisons'
            ? { schemaVersion: 'saved-place-source-information-comparison.v1', items: [{ candidateId,
              expectedCardId: null, expectedRevision: null, action: 'NEW', existingInformation: null, incomingInformation: null }] }
          : {
              schemaVersion: 'place-selection-proof.v1',
              saveProof: proof,
              expiresAt: new Date(Date.now() + 240000).toISOString(),
              selectedCandidateIds: [candidateId],
            };
      return new Response(JSON.stringify(response), {
        headers: { 'Content-Type': 'application/json' },
      });
    });
    try {
      const props = { ...createProps(), commitSelections: undefined };
      const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
      render(props, ref);
      const prepared: Parameters<PlaceCandidateSelectionSessionHandle['openPreparedResult']>[0] = {
        schemaVersion: 'extraction-job-selection.v2',
        jobId: searchId,
        resultRevision: 1,
        expiresAt: new Date(Date.now() + 3600000).toISOString(),
        source: readyExtractionSelection.source,
        places: withSourceRow ? [{ placeContextId: 'pc-1', identityKind: 'NAMED',
          placeName: { value: '언덕집', warningCodes: [] }, branchHint: { value: null, warningCodes: [] },
          addressHint: { value: '대구 중구 동성로12길 82', warningCodes: [] }, regionHint: { value: null, warningCodes: [] },
          contextHint: { value: null, warningCodes: [] }, effectiveRegion: null, regionStatus: 'MISSING', sourceInformation: null,
          recovery: { reason: 'NO_CANDIDATE_FOUND', nextAction: 'SEARCH' },
          lookup: { status: 'NO_CANDIDATE', reasonCode: 'KAKAO_ZERO_RESULTS', warningCodes: [], retryable: false,
            observedCount: 0, retainedCount: 0, rejectedCount: 0, regionPolicyVersion: 'korean-admin-region-v2',
            rejectionReasonCounts: { regionAddressConflict: 0, regionMismatch: 0, regionUnverifiable: 0, malformedDocument: 0, duplicateProviderId: 0, invalidPlaceUrl: 0 },
            requiresSelection: false, candidates: [] },
        }] : [],
        saveProof: null,
        saveProofExpiresAt: null,
        recovery: { reason: 'SOURCE_INCOMPLETE', nextAction: 'SEARCH' },
      };
      ref.current!.openPreparedResult(prepared);
      let root = render(props, ref, true);
      (findOne(root, 'mock-result-screen').props.onDirectFind as (row: unknown) => void)(withSourceRow
        ? { placeContextId: 'pc-1', captionPlaceName: '언덕집', candidates: [] } : null);
      root = render(props, ref, true);
      (findOne(root, 'mock-manual-search-sheet').props.onEditRegion as (region: string) => void)('대구 중구');
      root = render(props, ref, true);
      expect(findOne(root, 'mock-manual-search-sheet').props.region).toBe('대구 중구');
      expect(findOne(root, 'mock-manual-search-sheet').props.sourceContextAvailable).toBe(withSourceRow);
      (findOne(root, 'mock-manual-search-sheet').props.onEvent as (event: unknown) => void)({
        type: 'EDIT',
        query: '언덕집',
      });
      root = render(props, ref, true);
      (findOne(root, 'mock-manual-search-sheet').props.onSearch as () => void)();
      await vi.waitFor(() => {
        root = render(props, ref, true);
        expect(
          (findOne(root, 'mock-manual-search-sheet').props.draft as { status: string }).status,
        ).toBe('RESULTS');
      });
      (findOne(root, 'mock-manual-search-sheet').props.onEvent as (event: unknown) => void)({
        type: 'SELECT',
        candidateId,
      });
      root = render(props, ref, true);
      expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();
      (findOne(root, 'mock-manual-search-sheet').props.onEvent as (event: unknown) => void)({
        type: 'CONFIRM',
      });
      root = render(props, ref, true);
      (findOne(root, 'mock-manual-search-sheet').props.onApply as () => void)();
      root = render(props, ref, true);
      if (boundary) {
        if (boundary === 'revision') ref.current!.openPreparedResult({ ...prepared, resultRevision: 2 });
        else if (boundary === 'job') ref.current!.openPreparedResult({ ...prepared, jobId: '00000000-0000-4000-8000-000000000211' });
        else if (boundary === 'source') ref.current!.openPreparedResult({ ...prepared, source: { ...prepared.source, normalizedUrl: 'https://www.instagram.com/reel/Changed123/' } });
        else if (boundary === 'principal') nativeAuthHarness.epoch += 1;
        else if (boundary === 'background') nativeAuthHarness.active = false;
        else ref.current!.abortAndClear();
        root = render(props, ref, true);
        expect(JSON.stringify(findElements(root, item => item.type === 'mock-result-screen').map(item => item.props.presentation))).not.toContain(candidateId);
        expect(requests.some(r => r.path === '/api/v2/place-selection-proofs')).toBe(false);
        expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();
        return;
      }
      (findOne(root, 'mock-result-screen').props.onCommit as () => void)();
      await vi.waitFor(() => {
        render(props, ref, true);
        expect(nativeAuthHarness.savePlaceCards).toHaveBeenCalledOnce();
      });
      expect(requests.map((r) => r.path)).toEqual([
        '/api/v2/place-searches',
        ...(withSourceRow ? ['/api/v2/place-searches'] : []),
        '/api/v2/place-selection-proofs',
        '/api/v2/saved-place-cards/source-information-comparisons',
      ]);
      expect(requests[0]!.body).toMatchObject({ query: '대구 중구 언덕집' });
      expect(requests.find(r => r.path === '/api/v2/place-selection-proofs')!.body).toMatchObject({
        baseSaveProof: null,
        selections: [{ origin: 'MANUAL', candidateId, ...(withSourceRow ? { sourceContext: { jobId: searchId, resultRevision: 1, placeContextId: 'pc-1' } } : {}) }],
      });
      expect(nativeAuthHarness.savePlaceCards).toHaveBeenCalledOnce();
      expect(nativeAuthHarness.savePlaceCards.mock.calls[0]![0]).toMatchObject({ selections: [
        { origin: 'KAKAO_VERIFIED', candidateId, sourceInformationChoice: { expectedCardId: null, expectedRevision: null, decision: 'AUTO' } },
      ] });
    } finally {
      fetch.mockRestore();
    }
  });

  it('acknowledges only displayed prepared content and clears it before rendering another session', () => {
    const props = createProps();
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    const displayed = vi.fn();
    render(props, ref);
    ref.current!.openPreparedResult(readyExtractionSelection, displayed);
    render(props, ref, false);
    expect(displayed).not.toHaveBeenCalled();
    render(props, ref, true);
    expect(displayed).toHaveBeenCalledOnce();
    nativeAuthHarness.epoch += 1;
    const root = render(props, ref, true);
    expect(findElements(root, (item) => item.type === 'mock-result-screen')).toHaveLength(0);
    expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();
  });

  it('opens the URL sheet without a network request and rejects blank input inline', () => {
    const props = createProps();
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    let root = render(props, ref);

    expect(findOne(root, 'mock-url-sheet').props.visible).toBe(false);
    ref.current!.openUrlEntry();
    root = render(props, ref);
    const sheet = findOne(root, 'mock-url-sheet');
    expect(sheet.props.visible).toBe(true);
    expect(nativeHarness.requestedUrls).toEqual([]);

    (sheet.props.onSubmit as () => void)();
    root = render(props, ref);
    expect(findOne(root, 'mock-url-sheet').props.inlineError).toContain('URL');
    expect(props.onRequestStarted).not.toHaveBeenCalled();
  });

  it('discards a late synchronous result after the authenticated principal changes', async () => {
    const deferred = nativeHarness.defer();
    const props = createProps();
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    let root = render(props, ref);
    ref.current!.openUrlEntry();
    root = render(props, ref);
    const sheet = findOne(root, 'mock-url-sheet');
    (sheet.props.onChangeDraft as (value: string) => void)(
      'https://www.instagram.com/p/PrincipalNative123/',
    );
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onSubmit as () => void)();

    nativeAuthHarness.epoch += 1;
    deferred.resolve(createNativePlaceResolutionDevFixtureV3('ready', true));
    await flushPromises();
    root = render(props, ref, true);

    expect(findElements(root, (item) => item.type === 'mock-result-screen')).toHaveLength(0);
    expect(findElements(root, (item) => item.type === 'mock-loading-screen')).toHaveLength(0);
    expect(nativeHarness.requestedUrls).toEqual([
      'https://www.instagram.com/p/PrincipalNative123/',
    ]);
  });

  it('restores the origin action after an Android modal dismissal', () => {
    const props = createProps();
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    let root = render(props, ref);
    ref.current!.openUrlEntry();
    root = render(props, ref);

    (findOne(root, 'mock-url-sheet').props.onDismiss as () => void)();

    expect(props.onModalDismissed).toHaveBeenCalledOnce();
    expect(findOne(render(props, ref), 'mock-url-sheet').props.visible).toBe(false);
  });

  it('moves from a valid submission through loading to the projected result', async () => {
    const props = createProps();
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    const deferred = nativeHarness.defer();
    let root = render(props, ref);
    ref.current!.openUrlEntry();
    root = render(props, ref);

    const sheet = findOne(root, 'mock-url-sheet');
    (sheet.props.onChangeDraft as (value: string) => void)(
      'https://www.instagram.com/p/PinPopNative123/',
    );
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onSubmit as () => void)();

    expect(props.onRequestStarted).toHaveBeenCalledOnce();
    expect(nativeHarness.requestedUrls).toEqual(['https://www.instagram.com/p/PinPopNative123/']);
    root = render(props, ref, true);
    expect(findOne(root, 'mock-loading-screen')).toBeDefined();

    const ready = createNativePlaceResolutionDevFixtureV3('ready', true);
    deferred.resolve(ready);
    await flushPromises();
    root = render(props, ref, true);
    const result = findOne(root, 'mock-result-screen');
    expect((result.props.presentation as { counts: unknown }).counts).toEqual({
      selectable: 2,
      selected: 1,
    });
    expect(result.props.summary).toEqual({
      category: '카페',
      contentType: 'POST',
      placeCount: 2,
      previewImageUrl: 'https://scontent.fbcdn.net/v/pinpop/native.jpg?fixture=1',
      region: null,
      sourcePresentation: {
        title: '성수와 홍대에서 찾은 테스트 장소',
        tags: [
          { type: 'THEME', text: '조용한 공간' },
          { type: 'REGION', text: '성수 · 홍대' },
        ],
      },
      titleExcerpt: null,
      sourceUrl: 'https://www.instagram.com/p/PinPopNative123/',
    });
    expect(
      (result.props.summary as { sourcePresentation: { tags: unknown } }).sourcePresentation.tags,
    ).toBe(ready.sourcePresentation?.tags);
    expect(result.props).not.toHaveProperty('onOpenSourceUrl');
    expect(JSON.stringify(result.props)).not.toContain('saveProof');
    expect(nativeHarness.announcements[0]).toContain('잠시만 기다려 주세요');
  });

  it('routes a valid retryable FAILED payload to failure presentation without result summary', async () => {
    const props = createProps();
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    const deferred = nativeHarness.defer();
    let root = render(props, ref);
    ref.current!.openUrlEntry();
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onChangeDraft as (value: string) => void)(
      'https://www.instagram.com/p/PinPopNative123/',
    );
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onSubmit as () => void)();

    deferred.resolve(createRetryableFailedResponse());
    await flushPromises();
    root = render(props, ref, true);

    expect(findElements(root, (element) => element.type === 'mock-result-screen')).toHaveLength(0);
    const failure = findOne(root, 'mock-failure-screen');
    expect(failure.props.canRetry).toBe(true);
    expect(failure.props.message).toContain('장소 후보 결과를 만들지 못했어요');

    const retry = nativeHarness.defer();
    (failure.props.onRetry as () => void)();
    expect(nativeHarness.requestedUrls).toEqual([
      'https://www.instagram.com/p/PinPopNative123/',
      'https://www.instagram.com/p/PinPopNative123/',
    ]);
    retry.resolve(createNativePlaceResolutionDevFixtureV3('ready', true));
    await flushPromises();
  });

  it('offers explicit retry for a typed retryable transport failure', async () => {
    const props = createProps();
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    const first = nativeHarness.defer();
    let root = render(props, ref);
    ref.current!.openUrlEntry();
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onChangeDraft as (value: string) => void)(
      'https://www.instagram.com/p/PinPopNative123/',
    );
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onSubmit as () => void)();
    first.reject(
      new PlaceResolutionRequestError(
        'SYNC_EXTRACTION_CAPACITY_UNAVAILABLE',
        'TRANSPORT',
        503,
        true,
      ),
    );
    await flushPromises();

    root = render(props, ref, true);
    const failure = findOne(root, 'mock-failure-screen');
    expect(failure.props.canRetry).toBe(true);
    expect(nativeHarness.requestedUrls).toHaveLength(1);

    const retry = nativeHarness.defer();
    (failure.props.onRetry as () => void)();
    expect(nativeHarness.requestedUrls).toHaveLength(2);
    retry.resolve(createNativePlaceResolutionDevFixtureV3('ready', true));
    await flushPromises();
  });

  it('keeps the result behind a dismissed new-URL sheet and commits the exact selected rows', async () => {
    const sink = vi.fn();
    const props = createProps(sink);
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    const deferred = nativeHarness.defer();
    let root = render(props, ref);
    ref.current!.openUrlEntry();
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onChangeDraft as (value: string) => void)(
      'https://www.instagram.com/reel/PinPopNative123/',
    );
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onSubmit as () => void)();
    deferred.resolve(createNativePlaceResolutionDevFixtureV3('ready', true));
    await flushPromises();
    root = render(props, ref, true);

    const firstResult = findOne(root, 'mock-result-screen');
    (firstResult.props.onOpenUrlModal as () => void)();
    root = render(props, ref, true);
    expect(findOne(root, 'mock-url-sheet').props.visible).toBe(true);
    expect(findOne(root, 'mock-result-screen')).toBeDefined();
    (findOne(root, 'mock-url-sheet').props.onDismiss as () => void)();
    root = render(props, ref, true);
    expect(findOne(root, 'mock-result-screen')).toBeDefined();

    const result = findOne(root, 'mock-result-screen');
    (result.props.onToggle as (placeId: string, candidateId: string) => void)('pc-2', 'kc-2-2');
    root = render(props, ref, true);
    (findOne(root, 'mock-result-screen').props.onCommit as () => void)();

    expect(sink).toHaveBeenCalledOnce();
    expect(sink.mock.calls[0]![0].selections).toEqual([
      expect.objectContaining({ placeContextId: 'pc-1', candidateId: 'kc-1-1' }),
      expect.objectContaining({ placeContextId: 'pc-2', candidateId: 'kc-2-2' }),
    ]);
    expect(findOne(render(props, ref, true), 'mock-result-screen')).toBeDefined();
  });

  it('clears URL, response and selections through the public interruption handle', async () => {
    const props = createProps();
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    const deferred = nativeHarness.defer();
    let root = render(props, ref);
    ref.current!.openUrlEntry();
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onChangeDraft as (value: string) => void)(
      'https://www.instagram.com/p/PinPopNative123/',
    );
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onSubmit as () => void)();
    ref.current!.abortAndClear();
    deferred.resolve(createNativePlaceResolutionDevFixtureV3('ready', true));
    await flushPromises();

    root = render(props, ref, true);
    expect(findElements(root, (element) => element.type === 'mock-result-screen')).toHaveLength(0);
    expect(findElements(root, (element) => element.type === 'mock-loading-screen')).toHaveLength(0);
    expect(findOne(root, 'mock-url-sheet').props).toMatchObject({
      draft: '',
      visible: false,
    });
  });

  it('starts login with request zero, preserves the warm result and waits for a new explicit save press', async () => {
    nativeAuthHarness.state = { phase: 'anonymous', notice: 'none' };
    const props = { ...createProps(), commitSelections: undefined };
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    const deferred = nativeHarness.defer();
    let root = render(props, ref);
    ref.current!.openUrlEntry();
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onChangeDraft as (value: string) => void)(
      'https://www.instagram.com/p/PinPopNative123/',
    );
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onSubmit as () => void)();
    deferred.resolve(createNativePlaceResolutionDevFixtureV3('ready', true));
    await flushPromises();
    root = render(props, ref, true);

    (findOne(root, 'mock-result-screen').props.onCommit as () => void)();
    expect(nativeAuthHarness.login).toHaveBeenCalledOnce();
    expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();
    expect(props.onAuthLoginRequested).toHaveBeenCalledOnce();

    nativeAuthHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    nativeAuthHarness.epoch += 1;
    root = render(props, ref, true);
    expect(findOne(root, 'mock-result-screen')).toBeDefined();
    expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();

    (findOne(root, 'mock-result-screen').props.onCommit as () => void)();
    await flushPromises();
    root = render(props, ref, true);
    expect(nativeAuthHarness.savePlaceCards).toHaveBeenCalledOnce();
    expect(findOne(root, 'mock-result-screen').props.savePresentation).toMatchObject({
      buttonLabel: '저장 완료',
      outcomeCounts: { total: 1, created: 1, sourceAttached: 0, alreadySaved: 0 },
      phase: 'succeeded',
    });
  });

  it('keeps only a cleanup-attributed login CTA and never auto-saves after OAuth return', async () => {
    const props = { ...createProps(), commitSelections: undefined };
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    const deferred = nativeHarness.defer();
    let root = render(props, ref);
    ref.current!.openUrlEntry();
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onChangeDraft as (value: string) => void)(
      'https://www.instagram.com/p/PinPopNative123/',
    );
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onSubmit as () => void)();
    deferred.resolve(createNativePlaceResolutionDevFixtureV3('ready', true));
    await flushPromises();
    root = render(props, ref, true);

    nativeAuthHarness.savePlaceCards.mockImplementationOnce(async () => {
      nativeAuthHarness.epoch += 1;
      nativeAuthHarness.state = { phase: 'anonymous', notice: 'none' };
      return {
        kind: 'failure',
        terminalRemediation: 'restart-login',
        completion: {
          kind: 'auth-action',
          action: projectAuthProblemAction('AUTH_REFRESH_AMBIGUOUS_EXPIRED', 'native'),
        },
      } as const;
    });

    (findOne(root, 'mock-result-screen').props.onCommit as () => void)();
    await flushPromises();
    root = render(props, ref, true);
    const remediation = findOne(root, 'mock-result-screen');
    expect(remediation.props.savePresentation).toMatchObject({
      action: 'login',
      phase: 'terminal-failed',
    });
    root = render(props, ref, true);
    expect(findOne(root, 'mock-result-screen').props.savePresentation).toMatchObject({
      action: 'login',
      phase: 'terminal-failed',
    });
    expect(nativeAuthHarness.savePlaceCards).toHaveBeenCalledOnce();

    (findOne(root, 'mock-result-screen').props.onSaveAction as () => void)();
    expect(nativeAuthHarness.login).toHaveBeenCalledOnce();
    expect(props.onAuthLoginRequested).toHaveBeenCalledOnce();
    expect(nativeAuthHarness.savePlaceCards).toHaveBeenCalledOnce();

    nativeAuthHarness.state = { phase: 'authenticated', policyAcceptanceRequired: false };
    nativeAuthHarness.epoch += 1;
    root = render(props, ref, true);
    expect(nativeAuthHarness.savePlaceCards).toHaveBeenCalledOnce();

    (findOne(root, 'mock-result-screen').props.onCommit as () => void)();
    await flushPromises();
    expect(nativeAuthHarness.savePlaceCards).toHaveBeenCalledTimes(2);
  });

  it('consumes reload-session-once once and stops a repeated requirement without a third POST', async () => {
    const props = { ...createProps(), commitSelections: undefined };
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    const deferred = nativeHarness.defer();
    let root = render(props, ref);
    ref.current!.openUrlEntry();
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onChangeDraft as (value: string) => void)(
      'https://www.instagram.com/p/PinPopNative123/',
    );
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onSubmit as () => void)();
    deferred.resolve(createNativePlaceResolutionDevFixtureV3('ready', true));
    await flushPromises();
    root = render(props, ref, true);

    const refreshInProgress = {
      kind: 'failure' as const,
      completion: {
        kind: 'auth-action' as const,
        action: projectAuthProblemAction('AUTH_REFRESH_IN_PROGRESS', 'native'),
      },
    };
    nativeAuthHarness.savePlaceCards
      .mockResolvedValueOnce(refreshInProgress)
      .mockResolvedValueOnce(refreshInProgress);

    (findOne(root, 'mock-result-screen').props.onCommit as () => void)();
    await flushPromises();
    root = render(props, ref, true);
    expect(findOne(root, 'mock-result-screen').props.savePresentation).toMatchObject({
      action: 'reload',
      phase: 'retryable-failed',
    });

    (findOne(root, 'mock-result-screen').props.onSaveAction as () => void)();
    await flushPromises();
    root = render(props, ref, true);
    expect(nativeAuthHarness.reloadSavedPlaceSession).toHaveBeenCalledOnce();
    expect(nativeAuthHarness.savePlaceCards).toHaveBeenCalledTimes(2);
    expect(nativeAuthHarness.savePlaceCards.mock.calls[1]![0]).toBe(
      nativeAuthHarness.savePlaceCards.mock.calls[0]![0],
    );
    expect(findOne(root, 'mock-result-screen').props.savePresentation).toMatchObject({
      action: 'recheck',
      phase: 'terminal-failed',
    });

    (findOne(root, 'mock-result-screen').props.onSaveAction as () => void)();
    await flushPromises();
    expect(nativeAuthHarness.reloadSavedPlaceSession).toHaveBeenCalledOnce();
    expect(nativeAuthHarness.savePlaceCards).toHaveBeenCalledTimes(2);
  });

  it('shows terminal recheck with request zero for missing proof and fences candidate bypass', async () => {
    const props = { ...createProps(), commitSelections: undefined };
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    const deferred = nativeHarness.defer();
    let root = render(props, ref);
    ref.current!.openUrlEntry();
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onChangeDraft as (value: string) => void)(
      'https://www.instagram.com/p/PinPopNative123/',
    );
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onSubmit as () => void)();
    deferred.resolve({
      ...createNativePlaceResolutionDevFixtureV3('ready', true),
      saveProof: null,
    });
    await flushPromises();
    root = render(props, ref, true);

    (findOne(root, 'mock-result-screen').props.onCommit as () => void)();
    root = render(props, ref, true);
    const terminal = findOne(root, 'mock-result-screen');
    expect(terminal.props.savePresentation).toMatchObject({
      action: 'recheck',
      phase: 'terminal-failed',
    });
    expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();

    (terminal.props.onToggle as (placeId: string, candidateId: string) => void)('pc-2', 'kc-2-2');
    (terminal.props.onCommit as () => void)();
    expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();

    (terminal.props.onSaveAction as () => void)();
    root = render(props, ref, true);
    expect(findElements(root, (element) => element.type === 'mock-result-screen')).toHaveLength(0);
    expect(findOne(root, 'mock-url-sheet').props.visible).toBe(true);
    (findOne(root, 'mock-url-sheet').props.onDismiss as () => void)();
    expect(props.onDiscardedRecheckDismissed).toHaveBeenCalledOnce();
  });

  it('hands off one owned production success and clears the active candidate session', async () => {
    const onSaveCompleted = vi.fn();
    const props = {
      ...createProps(),
      commitSelections: undefined,
      onSaveCompleted,
    };
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    const deferred = nativeHarness.defer();
    let root = render(props, ref);
    ref.current!.openUrlEntry();
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onChangeDraft as (value: string) => void)(
      'https://www.instagram.com/p/PinPopNative123/',
    );
    root = render(props, ref);
    (findOne(root, 'mock-url-sheet').props.onSubmit as () => void)();
    deferred.resolve(createNativePlaceResolutionDevFixtureV3('ready', true));
    await flushPromises();
    root = render(props, ref, true);

    (findOne(root, 'mock-result-screen').props.onCommit as () => void)();
    await flushPromises();
    render(props, ref, true);
    expect(onSaveCompleted).toHaveBeenCalledOnce();
    expect(nativeAuthHarness.savePlaceCards).toHaveBeenCalledOnce();
    expect(
      findElements(render(props, ref, true), (item) => item.type === 'mock-result-screen'),
    ).toHaveLength(0);
    expect(onSaveCompleted).toHaveBeenCalledOnce();
  });

  it('hands off a replay success once with the frozen request and no early unknown completion', async () => {
    const onSaveCompleted = vi.fn();
    const props = { ...createProps(), commitSelections: undefined, onSaveCompleted };
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    let root = await loadReadyResult(props, ref);
    nativeAuthHarness.savePlaceCards
      .mockResolvedValueOnce({ kind: 'failure', completion: { kind: 'outcome-unknown' } })
      .mockResolvedValueOnce(nativeAuthHarness.success);

    (findOne(root, 'mock-result-screen').props.onCommit as () => void)();
    await flushPromises();
    root = render(props, ref, true);
    expect(onSaveCompleted).not.toHaveBeenCalled();
    expect(findOne(root, 'mock-result-screen').props.savePresentation).toMatchObject({
      action: 'retry',
      phase: 'retryable-failed',
    });
    (findOne(root, 'mock-result-screen').props.onSaveAction as () => void)();
    await flushPromises();
    render(props, ref, true);
    render(props, ref, true);
    expect(onSaveCompleted).toHaveBeenCalledOnce();
    expect(nativeAuthHarness.savePlaceCards).toHaveBeenCalledTimes(2);
    expect(nativeAuthHarness.savePlaceCards.mock.calls[1]![0]).toBe(
      nativeAuthHarness.savePlaceCards.mock.calls[0]![0],
    );
  });

  it.each(['principal', 'foreground', 'view', 'cancel'] as const)(
    'fences a late owned success after %s invalidation',
    async (boundary) => {
      const onSaveCompleted = vi.fn();
      const props = { ...createProps(), commitSelections: undefined, onSaveCompleted };
      const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
      let finishSave!: (value: AuthenticatedNativeSavedPlaceCardRequestResult) => void;
      nativeAuthHarness.savePlaceCards.mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            finishSave = resolve;
          }),
      );
      const root = await loadReadyResult(props, ref);
      (findOne(root, 'mock-result-screen').props.onCommit as () => void)();
      await flushPromises();

      if (boundary === 'principal') {
        nativeAuthHarness.epoch += 1;
        render(props, ref, true);
      } else if (boundary === 'foreground') {
        nativeAuthHarness.active = false;
        render(props, ref, true);
      } else if (boundary === 'view') {
        render(props, ref, false);
      } else {
        ref.current!.abortAndClear();
        render(props, ref, true);
      }
      finishSave(nativeAuthHarness.success);
      await flushPromises();
      render(props, ref, boundary === 'view' ? false : true);
      if (boundary === 'foreground') {
        nativeAuthHarness.active = true;
        render(props, ref, true);
      }
      expect(onSaveCompleted).not.toHaveBeenCalled();
    },
  );

  it('supports archive-origin success and a later new session as distinct one-shot handoffs', async () => {
    const onSaveCompleted = vi.fn();
    const props = {
      ...createProps(),
      active: true,
      commitSelections: undefined,
      loginReturnTarget: 'archive' as const,
      onSaveCompleted,
    };
    const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
    let root = await loadReadyResult(props, ref);
    (findOne(root, 'mock-result-screen').props.onCommit as () => void)();
    await flushPromises();
    render(props, ref, true);
    expect(onSaveCompleted).toHaveBeenCalledOnce();

    root = await loadReadyResult(props, ref, 'https://www.instagram.com/reel/PinPopNative456/');
    (findOne(root, 'mock-result-screen').props.onCommit as () => void)();
    await flushPromises();
    render(props, ref, true);
    expect(onSaveCompleted).toHaveBeenCalledTimes(2);
    expect(nativeAuthHarness.savePlaceCards).toHaveBeenCalledTimes(2);
  });

  it('never hands off a non-saving commitment adapter or a confirmed failure', async () => {
    const onSaveCompleted = vi.fn();
    const commitmentSink = vi.fn();
    const adapterProps = { ...createProps(commitmentSink), onSaveCompleted };
    const adapterRef = { current: null as PlaceCandidateSelectionSessionHandle | null };
    let root = await loadReadyResult(adapterProps, adapterRef);
    (findOne(root, 'mock-result-screen').props.onCommit as () => void)();
    render(adapterProps, adapterRef, true);
    expect(commitmentSink).toHaveBeenCalledOnce();
    expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();
    expect(onSaveCompleted).not.toHaveBeenCalled();

    hooks.reset();
    nativeHarness.reset();
    nativeAuthHarness.reset();
    const productionProps = { ...createProps(), commitSelections: undefined, onSaveCompleted };
    const productionRef = { current: null as PlaceCandidateSelectionSessionHandle | null };
    nativeAuthHarness.savePlaceCards.mockResolvedValueOnce({
      kind: 'failure',
      completion: { kind: 'observed-response-invalid', status: 500, nowEpochMs: 1_000 },
    });
    root = await loadReadyResult(productionProps, productionRef);
    (findOne(root, 'mock-result-screen').props.onCommit as () => void)();
    await flushPromises();
    render(productionProps, productionRef, true);
    expect(onSaveCompleted).not.toHaveBeenCalled();
  });

  it('contains no production fixture selector or persistence path', () => {
    expect(appSource).toContain('EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_DEV_FIXTURE');
    expect(appSource).toContain('IS_NATIVE_DEVELOPMENT');
    expect(appSource).not.toMatch(
      /실제 API|fixture 선택|AsyncStorage|SecureStore|보관함으로|실행 큐로/,
    );
    expect(appSource).not.toMatch(/saveProof\s*[=:]|idempotencyKey\s*[=:]/);
  });
});

it('passes only the bounded caption excerpt into the app summary with one request and no save', async () => {
  const props = createProps();
  const ref = { current: null as PlaceCandidateSelectionSessionHandle | null };
  const deferred = nativeHarness.defer();
  let root = render(props, ref);
  ref.current!.openUrlEntry();
  root = render(props, ref);
  (findOne(root, 'mock-url-sheet').props.onChangeDraft as (value: string) => void)(
    'https://www.instagram.com/p/PinPopNative123/',
  );
  root = render(props, ref);
  (findOne(root, 'mock-url-sheet').props.onSubmit as () => void)();
  const ready = createNativePlaceResolutionDevFixtureV3('ready', true);
  const response = { ...ready, sourcePresentation: { ...ready.sourcePresentation!, title: null } };
  const before = JSON.stringify(response);
  deferred.resolve(response);
  await flushPromises();
  root = render(props, ref, true);
  const summary = findOne(root, 'mock-result-screen').props.summary as Record<string, unknown>;
  expect(summary.titleExcerpt).toBe('성수 테스트 카페');
  expect(JSON.stringify(summary)).not.toContain(response.document!.caption.text!);
  expect(summary).not.toHaveProperty('caption');
  expect(nativeHarness.requestedUrls).toHaveLength(1);
  expect(nativeAuthHarness.savePlaceCards).not.toHaveBeenCalled();
  expect(JSON.stringify(response)).toBe(before);
});
