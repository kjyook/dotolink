import { beforeEach, describe, expect, it, vi } from 'vitest';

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
  };
  return runtime;
});

const requestHarness = vi.hoisted(() => {
  interface DeferredResponse {
    promise: Promise<unknown>;
    reject: (reason: unknown) => void;
    resolve: (value: unknown) => void;
  }

  const runtime = {
    activeController: null as AbortController | null,
    activeToken: 0,
    beginCount: 0,
    invalidateCount: 0,
    nextToken: 0,
    pending: [] as DeferredResponse[],
    pushedRoutes: [] as string[],
    requestedUrls: [] as string[],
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
      runtime.beginCount = 0;
      runtime.invalidateCount = 0;
      runtime.nextToken = 0;
      runtime.pending = [];
      runtime.pushedRoutes = [];
      runtime.requestedUrls = [];
    },
  };
  return runtime;
});

const authHarness = vi.hoisted(() => ({ principalEpoch: 1 }));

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

vi.mock('next/link', () => ({ default: 'mock-link' }));
vi.mock('next/navigation', () => ({
  useRouter: () => ({
    push: (route: string) => requestHarness.pushedRoutes.push(route),
  }),
}));
vi.mock('@/components/ui', () => ({
  Button: 'mock-button',
  Surface: 'mock-surface',
  Text: 'mock-text',
}));
vi.mock('../auth', () => ({
  useAuth: () => ({ currentPrincipalEpoch: () => authHarness.principalEpoch }),
}));
vi.mock('./preview-request', () => ({
  PreviewTransportError: class PreviewTransportError extends Error {
    readonly displayKey = 'UNKNOWN_DIAGNOSTIC';
  },
  createPreviewRequestCoordinator: () => requestHarness,
  isAbortError: (error: unknown) => error instanceof Error && error.name === 'AbortError',
  requestExtractionPreview: (url: string) => {
    requestHarness.requestedUrls.push(url);
    const deferred = requestHarness.pending.shift();
    if (deferred === undefined) {
      throw new Error('Missing deferred response.');
    }
    return deferred.promise;
  },
}));

import { createWebDevFixture } from './dev-fixtures';
import { UrlPreviewScreen } from './url-preview-screen';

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

function renderScreen(): TestElement {
  hooks.beginRender();
  return UrlPreviewScreen() as TestElement;
}

function enterUrl(root: TestElement, url: string) {
  const input = findOne(root, (element) => element.type === 'input');
  const onChange = input.props.onChange as (event: { target: { value: string } }) => void;
  onChange({ target: { value: url } });
}

function submit(root: TestElement) {
  const form = findOne(root, (element) => element.type === 'form');
  const onSubmit = form.props.onSubmit as (event: { preventDefault: () => void }) => void;
  onSubmit({ preventDefault: vi.fn() });
}

function clickButton(root: TestElement, label: string) {
  const button = findOne(
    root,
    (element) => element.type === 'mock-button' && element.props.children === label,
  );
  const onClick = button.props.onClick as () => void;
  onClick();
}

async function flushPromises() {
  await Promise.resolve();
  await Promise.resolve();
}

describe('Web URL Preview screen lifecycle wiring', () => {
  beforeEach(() => {
    hooks.reset();
    requestHarness.reset();
    authHarness.principalEpoch = 1;
  });

  it('invalidates and clears an in-flight request before close navigation', async () => {
    const deferred = requestHarness.defer();
    let root = renderScreen();
    enterUrl(root, 'https://www.instagram.com/reel/PinPop123/');
    root = renderScreen();
    submit(root);
    root = renderScreen();

    expect(requestHarness.beginCount).toBe(1);
    expect(findOne(root, (element) => element.type === 'input').props.value).toBe(
      'https://www.instagram.com/reel/PinPop123/',
    );

    clickButton(root, '닫기');
    expect(requestHarness.invalidateCount).toBe(1);
    expect(requestHarness.pushedRoutes).toEqual(['/']);

    deferred.resolve({ ignored: true });
    await flushPromises();
    root = renderScreen();

    expect(findOne(root, (element) => element.type === 'h2').props.children).toBe(
      '공개 URL에서 장소 후보 살펴보기',
    );
    expect(
      findElements(
        root,
        (element) => typeof element.type === 'function' && element.type.name === 'ResponseDetails',
      ),
    ).toHaveLength(0);
  });

  it('keeps the submitted URL and retries a retryable transport failure only after a press', async () => {
    const first = requestHarness.defer();
    const second = requestHarness.defer();
    const url = 'https://www.instagram.com/reel/Retry123/';
    let root = renderScreen();
    enterUrl(root, url);
    root = renderScreen();
    submit(root);
    first.reject(new Error('network unavailable'));
    await flushPromises();

    root = renderScreen();
    expect(findOne(root, (element) => element.type === 'input').props.value).toBe(url);
    expect(requestHarness.requestedUrls).toEqual([url]);
    clickButton(root, '다시 시도');
    expect(requestHarness.requestedUrls).toEqual([url, url]);
    second.resolve(createWebDevFixture('ready-one', 'test'));
    await flushPromises();
  });

  it('aborts the previous identity when a new URL is submitted', async () => {
    const first = requestHarness.defer();
    const second = requestHarness.defer();
    let root = renderScreen();
    enterUrl(root, 'https://www.instagram.com/reel/First123/');
    root = renderScreen();
    submit(root);

    root = renderScreen();
    enterUrl(root, 'https://www.instagram.com/reel/Second123/');
    root = renderScreen();
    submit(root);

    expect(requestHarness.beginCount).toBe(2);
    expect(requestHarness.requestedUrls).toEqual([
      'https://www.instagram.com/reel/First123/',
      'https://www.instagram.com/reel/Second123/',
    ]);

    first.resolve(createWebDevFixture('ready-one', 'test'));
    second.resolve(createWebDevFixture('ready-five', 'test'));
    await flushPromises();

    root = renderScreen();
    const details = findOne(
      root,
      (element) => typeof element.type === 'function' && element.type.name === 'ResponseDetails',
    );

    expect(requestHarness.activeToken).toBe(2);
    expect((details.props.response as ReturnType<typeof createWebDevFixture>).places).toHaveLength(
      5,
    );
  });

  it('discards a late response after the authenticated principal changes', async () => {
    const deferred = requestHarness.defer();
    let root = renderScreen();
    enterUrl(root, 'https://www.instagram.com/reel/Principal123/');
    root = renderScreen();
    submit(root);

    authHarness.principalEpoch += 1;
    deferred.resolve(createWebDevFixture('ready-one', 'test'));
    await flushPromises();
    root = renderScreen();

    expect(requestHarness.invalidateCount).toBe(1);
    expect(findOne(root, (element) => element.type === 'h2').props.children).toBe(
      '공개 URL에서 장소 후보 살펴보기',
    );
    expect(
      findElements(
        root,
        (element) => typeof element.type === 'function' && element.type.name === 'ResponseDetails',
      ),
    ).toHaveLength(0);
  });

  it('invalidates the active request when the route unmounts', () => {
    requestHarness.defer();
    let root = renderScreen();
    enterUrl(root, 'https://www.instagram.com/reel/PinPop123/');
    root = renderScreen();
    submit(root);

    hooks.unmount();

    expect(requestHarness.invalidateCount).toBe(1);
    expect(requestHarness.activeToken).toBe(0);
  });
});
