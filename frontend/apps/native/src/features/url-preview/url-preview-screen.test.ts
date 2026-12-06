import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

vi.hoisted(() => {
  (globalThis as { __DEV__?: boolean }).__DEV__ = true;
});

interface EffectSlot {
  cleanup?: () => void;
  deps?: readonly unknown[];
}

const hooks = vi.hoisted(() => {
  const runtime = {
    effectIndex: 0,
    effectSlots: [] as EffectSlot[],
    refIndex: 0,
    refSlots: [] as Array<{ current: unknown }>,
    stateIndex: 0,
    stateSlots: [] as unknown[],
    beginRender() {
      runtime.effectIndex = 0;
      runtime.refIndex = 0;
      runtime.stateIndex = 0;
    },
    reset() {
      for (const effect of runtime.effectSlots) {
        effect.cleanup?.();
      }
      runtime.effectSlots = [];
      runtime.refSlots = [];
      runtime.stateSlots = [];
      runtime.beginRender();
    },
    unmount() {
      for (const effect of runtime.effectSlots) {
        effect.cleanup?.();
      }
      runtime.effectSlots = [];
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
    useMemo<T>(factory: () => T): T {
      return factory();
    },
    useRef<T>(initialValue: T) {
      const index = runtime.refIndex++;
      runtime.refSlots[index] ??= {
        current: initialValue === null ? { testRefIndex: index } : initialValue,
      };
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
  };
  return runtime;
});

const nativeHarness = vi.hoisted(() => {
  interface DeferredResponse {
    promise: Promise<unknown>;
    reject: (reason: unknown) => void;
    resolve: (value: unknown) => void;
  }

  const runtime = {
    activeController: null as AbortController | null,
    activeToken: 0,
    announcements: [] as string[],
    beginCount: 0,
    focusEvents: [] as unknown[],
    invalidateCount: 0,
    linkError: null as Error | null,
    openedUrls: [] as string[],
    pending: [] as DeferredResponse[],
    requestedUrls: [] as string[],
    nextToken: 0,
    begin() {
      runtime.activeController?.abort();
      runtime.activeController = new AbortController();
      runtime.activeToken = ++runtime.nextToken;
      runtime.beginCount += 1;
      return {
        signal: runtime.activeController.signal,
        token: runtime.activeToken,
      };
    },
    canCommit(token: number) {
      return token === runtime.activeToken;
    },
    defer() {
      let resolve!: (value: unknown) => void;
      let reject!: (reason: unknown) => void;
      const promise = new Promise<unknown>((resolvePromise, rejectPromise) => {
        resolve = resolvePromise;
        reject = rejectPromise;
      });
      const deferred = { promise, reject, resolve };
      runtime.pending.push(deferred);
      return deferred;
    },
    invalidate() {
      runtime.activeController?.abort();
      runtime.activeController = null;
      runtime.activeToken = 0;
      runtime.invalidateCount += 1;
    },
    reset() {
      runtime.activeController = null;
      runtime.activeToken = 0;
      runtime.announcements = [];
      runtime.beginCount = 0;
      runtime.focusEvents = [];
      runtime.invalidateCount = 0;
      runtime.linkError = null;
      runtime.nextToken = 0;
      runtime.openedUrls = [];
      runtime.pending = [];
      runtime.requestedUrls = [];
    },
  };
  return runtime;
});

const nativeAuthHarness = vi.hoisted(() => ({ principalEpoch: 1 }));

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    useCallback: hooks.useCallback,
    useEffect: hooks.useEffect,
    useMemo: hooks.useMemo,
    useRef: hooks.useRef,
    useState: hooks.useState,
  };
});

vi.mock('react-native', () => ({
  AccessibilityInfo: {
    announceForAccessibility: (message: string) => nativeHarness.announcements.push(message),
    sendAccessibilityEvent: (target: unknown, event: string) =>
      nativeHarness.focusEvents.push({ event, target }),
  },
  Linking: {
    openURL: async (url: string) => {
      nativeHarness.openedUrls.push(url);
      if (nativeHarness.linkError !== null) {
        throw nativeHarness.linkError;
      }
    },
  },
  Platform: { OS: 'ios' },
  ScrollView: 'mock-scroll-view',
  StyleSheet: { create: (styles: unknown) => styles },
  TextInput: 'mock-text-input',
  View: 'mock-view',
}));
vi.mock('../../components/ui', () => ({
  Button: 'mock-button',
  Surface: 'mock-surface',
  Text: 'mock-text',
}));
vi.mock('../auth', () => ({
  useNativeAuth: () => ({
    currentAccessToken: () => `pp_at_v1.${'A'.repeat(43)}`,
    currentSavedPlacePrincipalEpoch: () => nativeAuthHarness.principalEpoch,
  }),
}));
vi.mock('./preview-request', () => ({
  PreviewTransportError: class PreviewTransportError extends Error {
    readonly displayKey = 'UNKNOWN_DIAGNOSTIC';
  },
  createPreviewRequestCoordinator: () => nativeHarness,
  isAbortError: (error: unknown) => error instanceof Error && error.name === 'AbortError',
  requestExtractionPreview: (url: string) => {
    nativeHarness.requestedUrls.push(url);
    const deferred = nativeHarness.pending.shift();
    if (deferred === undefined) {
      throw new Error('Missing deferred response.');
    }
    return deferred.promise;
  },
  resolveNativePreviewEndpoint: () => 'https://api.pinpop.test/api/v1/extraction-previews',
}));

import { createNativeDevFixture } from './dev-fixtures';
import { expandTree } from '../../app/english-mode.test-support';
import { installDisplayLanguage } from '../../components/ui/localization';
import { commonEnglishCopy } from '../../components/ui/localization/common-copy.en';
import { englishCopy } from './copy.en';
import {
  SHARED_URL_ACCEPTED_MESSAGE,
  SHARED_URL_REJECTED_TITLE,
  UrlPreviewScreen,
  sharedUrlRejectedMessage,
} from './url-preview-screen';
import type { ShareIntakeFailure } from '../share-intent/share-intake';
import type { SharePreviewInitialSnapshot } from '../share-intent/share-preview-controller';
import { createSharePreviewController } from '../share-intent/share-preview-controller';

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

function findOne(root: unknown, predicate: (element: TestElement) => boolean): TestElement {
  const matches = findElements(root, predicate);
  expect(matches).toHaveLength(1);
  return matches[0]!;
}

const MANUAL_EMPTY_SNAPSHOT: SharePreviewInitialSnapshot = { kind: 'MANUAL_EMPTY' };

function renderScreen(
  onClose = vi.fn(),
  initialSnapshot: SharePreviewInitialSnapshot = MANUAL_EMPTY_SNAPSHOT,
  onManualInteraction = vi.fn(),
): TestElement {
  hooks.beginRender();
  return UrlPreviewScreen({
    initialSnapshot,
    onClose,
    onManualInteraction,
    requestCoordinator: nativeHarness,
  }) as TestElement;
}

function enterUrl(root: TestElement, url: string) {
  const input = findOne(root, (element) => element.type === 'mock-text-input');
  const onChangeText = input.props.onChangeText as (value: string) => void;
  onChangeText(url);
}

function pressButton(root: TestElement, label: string) {
  const button = findOne(
    root,
    (element) => element.type === 'mock-button' && element.props.label === label,
  );
  const onPress = button.props.onPress as () => void;
  onPress();
}

async function flushPromises() {
  await Promise.resolve();
  await Promise.resolve();
}

describe('Native URL Preview screen lifecycle wiring', () => {
  beforeEach(() => {
    hooks.reset();
    nativeHarness.reset();
    nativeAuthHarness.principalEpoch = 1;
  });

  it('invalidates and clears an in-flight request before close', async () => {
    const onClose = vi.fn(() => nativeHarness.invalidate());
    const deferred = nativeHarness.defer();
    let root = renderScreen(onClose);
    enterUrl(root, 'https://www.instagram.com/reel/PinPop123/');
    root = renderScreen(onClose);
    pressButton(root, '장소 후보 보기');
    root = renderScreen(onClose);

    expect(nativeHarness.beginCount).toBe(1);
    expect(findOne(root, (element) => element.type === 'mock-text-input').props.value).toBe(
      'https://www.instagram.com/reel/PinPop123/',
    );

    pressButton(root, '닫기');
    expect(nativeHarness.invalidateCount).toBe(1);
    expect(onClose).toHaveBeenCalledOnce();

    deferred.resolve(createNativeDevFixture('ready-one', true));
    await flushPromises();
    root = renderScreen(onClose);
    expect(findElements(root, (element) => element.props.label === '원본 열기')).toHaveLength(0);
  });

  it('keeps the submitted URL and retries a retryable transport failure only after a press', async () => {
    const first = nativeHarness.defer();
    const second = nativeHarness.defer();
    const url = 'https://www.instagram.com/reel/Retry123/';
    let root = renderScreen();
    enterUrl(root, url);
    root = renderScreen();
    pressButton(root, '장소 후보 보기');
    first.reject(new Error('network unavailable'));
    await flushPromises();

    root = renderScreen();
    expect(findOne(root, (element) => element.type === 'mock-text-input').props.value).toBe(url);
    expect(nativeHarness.requestedUrls).toEqual([url]);
    pressButton(root, '다시 시도');
    expect(nativeHarness.requestedUrls).toEqual([url, url]);
    second.resolve(createNativeDevFixture('ready-one', true));
    await flushPromises();
  });

  it('aborts the previous identity when a new URL is submitted', async () => {
    const first = nativeHarness.defer();
    const second = nativeHarness.defer();
    let root = renderScreen();
    enterUrl(root, 'https://www.instagram.com/reel/First123/');
    root = renderScreen();
    pressButton(root, '장소 후보 보기');

    root = renderScreen();
    enterUrl(root, 'https://www.instagram.com/reel/Second123/');
    root = renderScreen();
    pressButton(root, '새 URL로 다시 요청');

    expect(nativeHarness.beginCount).toBe(2);
    expect(nativeHarness.requestedUrls).toEqual([
      'https://www.instagram.com/reel/First123/',
      'https://www.instagram.com/reel/Second123/',
    ]);

    first.resolve(createNativeDevFixture('ready-one', true));
    second.resolve(createNativeDevFixture('ready-five', true));
    await flushPromises();

    root = renderScreen();
    const details = findOne(
      root,
      (element) => typeof element.type === 'function' && element.type.name === 'ResponseDetails',
    );

    expect(nativeHarness.activeToken).toBe(2);
    expect(
      (details.props.response as ReturnType<typeof createNativeDevFixture>).places,
    ).toHaveLength(5);
  });

  it('discards a late response after the authenticated principal changes', async () => {
    const deferred = nativeHarness.defer();
    let root = renderScreen();
    enterUrl(root, 'https://www.instagram.com/reel/Principal123/');
    root = renderScreen();
    pressButton(root, '장소 후보 보기');

    nativeAuthHarness.principalEpoch += 1;
    deferred.resolve(createNativeDevFixture('ready-one', true));
    await flushPromises();
    root = renderScreen();

    expect(nativeHarness.invalidateCount).toBe(1);
    expect(findElements(root, (element) => element.props.label === '원본 열기')).toHaveLength(0);
    expect(findOne(root, (element) => element.type === 'mock-text-input').props.value).toBe('');
  });

  it('leaves request invalidation with the root controller when the screen unmounts', () => {
    nativeHarness.defer();
    let root = renderScreen();
    enterUrl(root, 'https://www.instagram.com/reel/PinPop123/');
    root = renderScreen();
    pressButton(root, '장소 후보 보기');

    hooks.unmount();

    expect(nativeHarness.invalidateCount).toBe(0);
    expect(nativeHarness.activeToken).toBe(1);
  });

  it('shows safe local feedback when the normalized source URL cannot be opened', async () => {
    const deferred = nativeHarness.defer();
    let root = renderScreen();
    enterUrl(root, 'https://www.instagram.com/reel/PinPop123/');
    root = renderScreen();
    pressButton(root, '장소 후보 보기');
    deferred.resolve(createNativeDevFixture('ready-one', true));
    await flushPromises();

    root = renderScreen();
    nativeHarness.linkError = new Error('OS rejected source URL.');
    pressButton(root, '원본 열기');
    await flushPromises();
    root = renderScreen();

    const alert = findOne(root, (element) => element.props.accessibilityRole === 'alert');
    expect(alert.props.accessibilityLabel).toContain('원본 링크를 열지 못했습니다');
    expect(nativeHarness.openedUrls).toEqual(['https://www.instagram.com/reel/PinPop123/']);
  });

  it('keeps offline fixtures available for a manual Preview flow', async () => {
    let root = renderScreen();

    expect(
      findOne(
        root,
        (element) => element.type === 'mock-button' && element.props.label === '실제 API',
      ),
    ).toBeDefined();

    await vi.dynamicImportSettled();
    root = renderScreen();
    pressButton(root, '후보 1개');
    enterUrl(root, 'https://www.instagram.com/reel/PinPopManualFixture/');
    root = renderScreen();
    pressButton(root, '장소 후보 보기');
    await vi.dynamicImportSettled();
    await flushPromises();

    expect(nativeHarness.requestedUrls).toEqual([]);
    root = renderScreen();
    expect(
      findOne(
        root,
        (element) => typeof element.type === 'function' && element.type.name === 'ResponseDetails',
      ),
    ).toBeDefined();
  });

  it('prefills an accepted share without a request and announces without moving focus', () => {
    const snapshot: SharePreviewInitialSnapshot = {
      kind: 'ACCEPTED_URL',
      url: 'https://www.instagram.com/p/pinpop_share_fixture_01/',
    };
    const onManualInteraction = vi.fn();
    let root = renderScreen(vi.fn(), snapshot, onManualInteraction);

    expect(findOne(root, (element) => element.type === 'mock-text-input').props.value).toBe(
      snapshot.url,
    );
    expect(nativeHarness.requestedUrls).toEqual([]);
    expect(nativeHarness.announcements).toEqual([SHARED_URL_ACCEPTED_MESSAGE]);
    // PP-63 R28/R33: share outcome은 focus를 이동하지 않는다.
    expect(nativeHarness.focusEvents).toEqual([]);
    expect(
      findElements(
        root,
        (element) =>
          element.type === 'mock-button' &&
          (element.props.label === '실제 API' || element.props.label === '후보 1개'),
      ),
    ).toHaveLength(0);

    enterUrl(root, 'https://www.instagram.com/p/pinpop_share_fixture_02/');
    root = renderScreen(vi.fn(), MANUAL_EMPTY_SNAPSHOT, onManualInteraction);
    expect(onManualInteraction).toHaveBeenCalledOnce();
    expect(
      findElements(
        root,
        (element) => element.props.accessibilityLabel === SHARED_URL_ACCEPTED_MESSAGE,
      ),
    ).toHaveLength(0);
    expect(findElements(root, (element) => element.props.label === '후보 1개')).toHaveLength(0);
  });

  it('submits an accepted prefill only after the explicit action', () => {
    const sharedUrl = 'https://www.instagram.com/p/pinpop_share_fixture_01/';
    const snapshot: SharePreviewInitialSnapshot = {
      kind: 'ACCEPTED_URL',
      url: sharedUrl,
    };
    const pending = nativeHarness.defer();
    const root = renderScreen(vi.fn(), snapshot, vi.fn());

    expect(nativeHarness.requestedUrls).toEqual([]);
    pressButton(root, '장소 후보 보기');
    expect(nativeHarness.requestedUrls).toEqual([sharedUrl]);
    expect(pending.promise).toBeInstanceOf(Promise);
  });

  it.each<ShareIntakeFailure>([
    'EMPTY_PAYLOAD',
    'UNSUPPORTED_PAYLOAD',
    'NO_URL_FOUND',
    'MULTIPLE_URLS',
    'PAYLOAD_TOO_LARGE',
    'INVALID_URL',
    'READ_FAILED',
    'CLEAR_FAILED',
  ])('renders and announces the exact safe copy for %s', (reason) => {
    const snapshot: SharePreviewInitialSnapshot = {
      kind: 'REJECTED',
      reason,
    };
    const root = renderScreen(vi.fn(), snapshot, vi.fn());
    const exactCopy = `${SHARED_URL_REJECTED_TITLE}. ${sharedUrlRejectedMessage(reason)}`;

    expect(
      findOne(root, (element) => element.props.accessibilityRole === 'alert').props
        .accessibilityLabel,
    ).toBe(exactCopy);
    expect(nativeHarness.announcements).toEqual([exactCopy]);
    expect(nativeHarness.focusEvents).toEqual([]);
    expect(nativeHarness.requestedUrls).toEqual([]);
  });

  it('announces each share outcome exactly once and never moves focus', () => {
    // PP-63 AC8: announcement는 revision당 1회이고 같은 revision의 재렌더는 0회를 추가한다.
    // Share outcome 경로의 focus 이동 API 호출은 accepted와 rejected 모두 0건이다.
    const accepted: SharePreviewInitialSnapshot = {
      kind: 'ACCEPTED_URL',
      url: 'https://www.instagram.com/p/pinpop_share_fixture_01/',
    };
    const onManualInteraction = vi.fn();

    // Fake timer를 첫 render 전에 설치해야 effect가 예약한 timer까지 전진 대상이 된다.
    vi.useFakeTimers();
    try {
      renderScreen(vi.fn(), accepted, onManualInteraction);
      expect(nativeHarness.announcements).toEqual([SHARED_URL_ACCEPTED_MESSAGE]);
      expect(nativeHarness.focusEvents).toEqual([]);

      // 같은 snapshot 참조로 재렌더해도 announcement와 focus 요청이 늘지 않는다.
      renderScreen(vi.fn(), accepted, onManualInteraction);
      renderScreen(vi.fn(), accepted, onManualInteraction);
      expect(nativeHarness.announcements).toEqual([SHARED_URL_ACCEPTED_MESSAGE]);
      expect(nativeHarness.focusEvents).toEqual([]);

      // 재시도 스케줄이 없으므로 timer를 크게 전진시켜도 총합이 변하지 않는다.
      vi.advanceTimersByTime(5000);
      expect(nativeHarness.announcements).toEqual([SHARED_URL_ACCEPTED_MESSAGE]);
      expect(nativeHarness.focusEvents).toEqual([]);

      // Rejected 분기도 같은 fake clock 아래에서 확인해야 그쪽에만 들어간 재시도를 잡는다.
      nativeHarness.reset();
      hooks.reset();
      const rejected: SharePreviewInitialSnapshot = { kind: 'REJECTED', reason: 'NO_URL_FOUND' };
      const rejectedCopy = `${SHARED_URL_REJECTED_TITLE}. ${sharedUrlRejectedMessage('NO_URL_FOUND')}`;

      renderScreen(vi.fn(), rejected, onManualInteraction);
      expect(nativeHarness.announcements).toEqual([rejectedCopy]);
      expect(nativeHarness.focusEvents).toEqual([]);

      renderScreen(vi.fn(), rejected, onManualInteraction);
      vi.advanceTimersByTime(5000);
      expect(nativeHarness.announcements).toEqual([rejectedCopy]);
      expect(nativeHarness.focusEvents).toEqual([]);
    } finally {
      vi.useRealTimers();
    }
  });

  it('keeps announcement and focus at zero for a manual empty snapshot', () => {
    // PP-63 R28: MANUAL_EMPTY는 announcement와 focus 이동이 모두 0회다.
    const onManualInteraction = vi.fn();

    renderScreen(vi.fn(), MANUAL_EMPTY_SNAPSHOT, onManualInteraction);
    expect(nativeHarness.announcements).toEqual([]);
    expect(nativeHarness.focusEvents).toEqual([]);

    renderScreen(vi.fn(), MANUAL_EMPTY_SNAPSHOT, onManualInteraction);
    expect(nativeHarness.announcements).toEqual([]);
    expect(nativeHarness.focusEvents).toEqual([]);
  });

  it('recovers from CLEAR_FAILED through a blank manual draft and explicit submit only', () => {
    const snapshot: SharePreviewInitialSnapshot = {
      kind: 'REJECTED',
      reason: 'CLEAR_FAILED',
    };
    const onManualInteraction = vi.fn();
    let root = renderScreen(vi.fn(), snapshot, onManualInteraction);
    const alert = findOne(root, (element) => element.props.accessibilityRole === 'alert');

    expect(findOne(root, (element) => element.type === 'mock-text-input').props.value).toBe('');
    expect(alert.props.accessibilityLabel).toContain(SHARED_URL_REJECTED_TITLE);
    expect(alert.props.accessibilityLabel).not.toContain('private');
    expect(nativeHarness.requestedUrls).toEqual([]);
    expect(nativeHarness.focusEvents).toEqual([]);
    expect(
      findElements(
        root,
        (element) =>
          element.type === 'mock-button' &&
          (element.props.label === '실제 API' || element.props.label === '후보 1개'),
      ),
    ).toHaveLength(0);

    pressButton(root, '장소 후보 보기');
    expect(nativeHarness.requestedUrls).toEqual([]);
    expect(onManualInteraction).not.toHaveBeenCalled();
    root = renderScreen(vi.fn(), snapshot, onManualInteraction);
    expect(
      findOne(root, (element) => element.props.accessibilityRole === 'alert').props
        .accessibilityLabel,
    ).toContain(SHARED_URL_REJECTED_TITLE);

    enterUrl(root, 'https://www.instagram.com/p/pinpop_share_fixture_01/');
    root = renderScreen(vi.fn(), MANUAL_EMPTY_SNAPSHOT, onManualInteraction);
    expect(
      findElements(root, (element) => element.props.accessibilityRole === 'alert'),
    ).toHaveLength(0);
    expect(findElements(root, (element) => element.props.label === '후보 1개')).toHaveLength(0);

    nativeHarness.defer();
    pressButton(root, '장소 후보 보기');
    expect(nativeHarness.requestedUrls).toEqual([
      'https://www.instagram.com/p/pinpop_share_fixture_01/',
    ]);
  });

  it('invalidates an old request synchronously before a share snapshot can remount', async () => {
    const oldResponse = nativeHarness.defer();
    let root = renderScreen();
    enterUrl(root, 'https://www.instagram.com/reel/OldRequest/');
    root = renderScreen();
    pressButton(root, '장소 후보 보기');
    expect(nativeHarness.activeToken).toBe(1);

    const controller = createSharePreviewController(nativeHarness);
    const lease = controller.beginMatchingWarm();
    expect(
      controller.publishOutcome(lease!, {
        kind: 'ACCEPTED_URL',
        url: 'https://www.instagram.com/p/pinpop_share_fixture_01/',
      }),
    ).toBe(true);
    expect(nativeHarness.activeToken).toBe(0);

    oldResponse.resolve(createNativeDevFixture('ready-one', true));
    await flushPromises();
    hooks.reset();
    root = renderScreen(
      vi.fn(),
      {
        kind: 'ACCEPTED_URL',
        url: 'https://www.instagram.com/p/pinpop_share_fixture_01/',
      },
      vi.fn(),
    );
    expect(findElements(root, (element) => element.props.label === '원본 열기')).toHaveLength(0);
  });
});

describe('Native URL Preview screen in English mode', () => {
  beforeEach(() => {
    hooks.reset();
    nativeHarness.reset();
  });
  afterEach(() => installDisplayLanguage('ko'));

  it('labels and announces a rejected share in English', () => {
    installDisplayLanguage('en', [commonEnglishCopy, englishCopy]);
    const root = renderScreen(vi.fn(), { kind: 'REJECTED', reason: 'MULTIPLE_URLS' }, vi.fn());
    const copy =
      "The shared URL can't be used. You can share only one URL at a time. Enter an HTTPS URL yourself.";

    expect(
      findOne(root, (element) => element.props.accessibilityRole === 'alert').props.accessibilityLabel,
    ).toBe(copy);
    expect(nativeHarness.announcements).toEqual([copy]);
  });

  it('announces the result in English and keeps the caption and extracted values as content', async () => {
    const deferred = nativeHarness.defer();
    let root = renderScreen();
    enterUrl(root, 'https://www.instagram.com/reel/First123/');
    root = renderScreen();
    pressButton(root, '장소 후보 보기');
    deferred.resolve(createNativeDevFixture('ready-one', true));
    await flushPromises();
    nativeHarness.announcements.length = 0;
    installDisplayLanguage('en', [commonEnglishCopy, englishCopy]);
    hooks.reset();
    root = renderScreen();
    enterUrl(root, 'https://www.instagram.com/reel/First123/');
    root = renderScreen();
    const again = nativeHarness.defer();
    pressButton(root, '장소 후보 보기');
    again.resolve(createNativeDevFixture('ready-one', true));
    await flushPromises();
    root = renderScreen();

    expect(nativeHarness.announcements.at(-1)).toBe(
      "Place candidates are ready to review. What's below is a read-only draft based only on the caption. It isn't confirmed place information.",
    );
    const details = findOne(
      root,
      (element) => typeof element.type === 'function' && element.type.name === 'ResponseDetails',
    );
    // caption 원문, 후보 값과 근거 인용만 선택 가능한 글로 그린다. 모두 콘텐츠라서 번역하지 않는다.
    const content = findElements(
      expandTree(details),
      (element) => element.type === 'mock-text' && element.props.selectable === true,
    );
    expect(content.length).toBeGreaterThanOrEqual(3);
    for (const element of content) expect(element.props.translate).toBe(false);
  });
});
