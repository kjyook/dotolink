import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ReactElement } from 'react';
import { SAVED_PLACE_COURSE_MUTATION_STATUS } from '@pinpop/shared/saved-place-course';
import { AuthProvider, useAuth } from '../index';
import { courseTestReads, courseTestMutations, courseTestResponse } from './request-fixtures';

// A hook/context host only schedules React. AuthProvider, public useAuth,
// AuthApi, refresh coordinator and the course requester run their real code.
const host = vi.hoisted(() => ({
  cursor: 0,
  slots: [] as unknown[],
  context: null as unknown,
  state<T>(initial: T | (() => T)) {
    const index = this.cursor++;
    if (!(index in this.slots))
      this.slots[index] = typeof initial === 'function' ? (initial as () => T)() : initial;
    return [
      this.slots[index] as T,
      (next: T | ((previous: T) => T)) => {
        this.slots[index] =
          typeof next === 'function' ? (next as (value: T) => T)(this.slots[index] as T) : next;
      },
    ] as const;
  },
  memo<T>(factory: () => T, deps: readonly unknown[]) {
    const index = this.cursor++,
      prior = this.slots[index] as { value: T; deps: readonly unknown[] } | undefined;
    if (
      prior !== undefined &&
      prior.deps.length === deps.length &&
      prior.deps.every((value, i) => value === deps[i])
    )
      return prior.value;
    const value = factory();
    this.slots[index] = { value, deps };
    return value;
  },
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: <T,>(initial: T | (() => T)) => host.state(initial),
  useRef: <T,>(value: T) => host.state(() => ({ current: value }))[0],
  useMemo: <T,>(factory: () => T, deps: readonly unknown[]) => host.memo(factory, deps),
  useCallback: <T,>(callback: T, deps: readonly unknown[]) => host.memo(() => callback, deps),
  useContext: () => host.context,
}));
const ORIGIN = 'https://web.pinpop.test';
const CSRF = 'cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAA';
const ROTATED = 'cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAE';
const account = {
  schemaVersion: '1',
  state: 'authenticated',
  provider: 'kakao',
  policyAcceptanceRequired: false,
};
const bootstrap = {
  schemaVersion: '1',
  provider: 'kakao',
  enabled: true,
  channelReady: true,
  policy: {
    termsVersion: 'terms-v1',
    privacyVersion: 'privacy-v1',
    termsPath: '/legal/terms/terms-v1',
    privacyPath: '/legal/privacy/privacy-v1',
  },
};
const problem = (code: string, status: number, retryable: boolean) => ({
  type: 'https://pinpop.example/problems/auth',
  title: 'Authentication request failed',
  code,
  status,
  retryable,
});
const authResponse = (value: unknown, status = 200) =>
  courseTestResponse(value, status, {
    'Cache-Control': 'no-store',
    ...(status >= 400 ? { 'Content-Type': 'application/problem+json' } : {}),
  });
function render() {
  host.cursor = 0;
  host.context = (
    AuthProvider({ children: null }) as ReactElement<{ value: ReturnType<typeof useAuth> }>
  ).props.value;
  return AuthProbe();
}
function AuthProbe() {
  return useAuth();
}
async function drain() {
  for (let i = 0; i < 25; i++) {
    await Promise.resolve();
    await new Promise<void>((resolve) => setImmediate(resolve));
  }
}
function fixture() {
  const queue: Array<Response | Promise<Response>> = [];
  let cookie = '__Host-pinpop_csrf=' + CSRF;
  let expired = false;
  const storage = new Map<string, string>();
  vi.stubGlobal('navigator', {
    locks: { request: (...args: unknown[]) => (args[2] as () => unknown)() },
  });
  vi.stubGlobal('document', {
    get cookie() {
      return cookie;
    },
  });
  vi.stubGlobal('window', {
    fetch: (...args: Parameters<typeof globalThis.fetch>) => globalThis.fetch(...args),
    localStorage: {
      getItem: (key: string) => storage.get(key) ?? null,
      setItem: (key: string, value: string) => storage.set(key, value),
      removeItem: (key: string) => storage.delete(key),
    },
    location: { origin: ORIGIN },
    setTimeout: globalThis.setTimeout,
    clearTimeout: globalThis.clearTimeout,
  });
  const fetch = vi.fn<typeof globalThis.fetch>(async (path) => {
    const selected = String(path);
    let response: Response;
    if (selected.startsWith('/api/v1/auth/bootstrap')) response = authResponse(bootstrap);
    else if (selected.endsWith('/signup-continuations/current'))
      response = authResponse(problem('AUTH_SIGNUP_CONTINUATION_INVALID', 401, false), 401);
    else if (selected.endsWith('/refresh')) {
      expired = false;
      response = authResponse(account);
    } else if (selected.endsWith('/me'))
      response = expired
        ? authResponse(problem('AUTH_ACCESS_EXPIRED', 401, true), 401)
        : authResponse(account);
    else if (selected.endsWith('/csrf')) {
      cookie = '__Host-pinpop_csrf=' + ROTATED;
      response = new Response(null, { status: 204 });
    } else if (selected.endsWith('/policy-acceptances') || selected.includes('/sessions/'))
      response = new Response(null, { status: 204 });
    else {
      const next = queue.shift();
      if (next === undefined) throw new Error('Unexpected feature request');
      response = await next;
    }
    if (response.status === 401 && selected.includes('saved-place-')) expired = true;
    Object.defineProperty(response, 'url', { value: ORIGIN + selected });
    return response;
  });
  vi.stubGlobal('fetch', fetch);
  return { queue, fetch };
}
async function authenticated() {
  const f = fixture();
  render().activate({});
  await drain();
  const auth = render();
  expect({ state: auth.state, paths: f.fetch.mock.calls.map((call) => call[0]) }).toMatchObject({
    state: { kind: 'authenticated' },
  });
  return { ...f, auth };
}
beforeEach(() => {
  host.cursor = 0;
  host.slots = [];
  host.context = null;
});
afterEach(() => vi.unstubAllGlobals());

describe('Web production AuthProvider/public useAuth course composition', () => {
  it.each(courseTestReads)(
    'public operation recovers access then repeats only the original $request.kind',
    async ({ request, path, value }) => {
      const f = await authenticated();
      const owner = f.auth.currentPrincipalEpoch();
      f.queue.push(
        authResponse(problem('AUTH_ACCESS_EXPIRED', 401, true), 401),
        courseTestResponse(value),
      );
      expect(await f.auth.requestSavedPlaceCourse(request, new AbortController().signal)).toEqual({
        kind: 'success',
        value,
      });
      expect(f.fetch.mock.calls.filter((call) => call[0] === path)).toHaveLength(2);
      expect(
        f.fetch.mock.calls.filter((call) => call[0] === '/api/v1/auth/session/refresh'),
      ).toHaveLength(1);
      expect(render().currentPrincipalEpoch()).toBe(owner);
    },
  );
  it.each(courseTestMutations)(
    'public $input.action retains the original snapshot through CSRF recovery',
    async ({ snapshot, receipt }) => {
      const f = await authenticated();
      f.queue.push(
        authResponse(problem('AUTH_CSRF_INVALID', 403, true), 403),
        courseTestResponse(receipt, SAVED_PLACE_COURSE_MUTATION_STATUS[snapshot.action]),
      );
      expect(await f.auth.mutateSavedPlaceCourse(snapshot, new AbortController().signal)).toEqual({
        kind: 'success',
        value: receipt,
      });
      const calls = f.fetch.mock.calls.filter((call) => call[0] === snapshot.path);
      expect(calls).toHaveLength(2);
      calls.forEach(([, init], index) => {
        expect(init?.body).toBe(snapshot.body);
        const headers = new Headers(init?.headers);
        expect(headers.get('X-PinPop-CSRF')).toBe(index === 0 ? CSRF : ROTATED);
        for (const [key, value] of Object.entries(snapshot.headers))
          expect(headers.get(key)).toBe(value);
        expect(headers.has('Authorization')).toBe(false);
      });
      expect(f.fetch.mock.calls.filter((call) => call[0] === '/api/v1/auth/csrf')).toHaveLength(1);
    },
  );
  it.each(courseTestMutations)(
    'public $input.action also preserves intent through access refresh',
    async ({ snapshot, receipt }) => {
      const f = await authenticated();
      f.queue.push(
        authResponse(problem('AUTH_ACCESS_EXPIRED', 401, true), 401),
        courseTestResponse(receipt, SAVED_PLACE_COURSE_MUTATION_STATUS[snapshot.action]),
      );
      expect(await f.auth.mutateSavedPlaceCourse(snapshot, new AbortController().signal)).toEqual({
        kind: 'success',
        value: receipt,
      });
      const calls = f.fetch.mock.calls.filter((call) => call[0] === snapshot.path);
      expect(calls).toHaveLength(2);
      calls.forEach(([, init]) => {
        expect(init?.body).toBe(snapshot.body);
        for (const [key, value] of Object.entries(snapshot.headers))
          expect(new Headers(init?.headers).get(key)).toBe(value);
      });
      expect(
        f.fetch.mock.calls.filter((call) => call[0] === '/api/v1/auth/session/refresh'),
      ).toHaveLength(1);
    },
  );
  it('drops a pending success and closes key/retry authority as soon as logout ends the owner', async () => {
    const f = await authenticated();
    const cleanup = vi.fn();
    f.auth.registerPrivatePrincipalCleanup({}, cleanup);
    let finish!: (response: Response) => void;
    f.queue.push(
      new Promise((resolve) => {
        finish = resolve;
      }),
    );
    const row = courseTestMutations[0]!;
    const pending = f.auth.mutateSavedPlaceCourse(row.snapshot, new AbortController().signal);
    await drain();
    await f.auth.logout('current');
    expect(cleanup).toHaveBeenCalledOnce();
    finish(courseTestResponse(row.receipt, 201));
    expect(await pending).toMatchObject({ kind: 'transport', reason: 'aborted' });
    const next = render();
    expect(next.state.kind).toBe('anonymous');
    await expect(next.createCourseMutationKey()).rejects.toThrow();
    const count = f.fetch.mock.calls.length;
    expect(
      await next.mutateSavedPlaceCourse(row.snapshot, new AbortController().signal),
    ).toMatchObject({ kind: 'transport', outcomeUnknown: false });
    expect(f.fetch).toHaveBeenCalledTimes(count);
  });
  it('keeps the same principal through the required-policy projection and resumes it after consent', async () => {
    const f = await authenticated();
    const owner = f.auth.currentPrincipalEpoch();
    const cleanup = vi.fn();
    f.auth.registerPrivatePrincipalCleanup({}, cleanup);
    f.queue.push(authResponse(problem('AUTH_POLICY_ACCEPTANCE_REQUIRED', 403, false), 403));
    expect(
      await f.auth.requestSavedPlaceCourse(
        courseTestReads[0]!.request,
        new AbortController().signal,
      ),
    ).toMatchObject({ kind: 'auth' });
    const policy = render();
    expect(policy.state).toMatchObject({
      kind: 'authenticated',
      account: { policyAcceptanceRequired: true },
    });
    expect(policy.currentPrincipalEpoch()).toBe(owner);
    expect(cleanup).not.toHaveBeenCalled();
    await policy.submitPolicy();
    expect(render().state).toMatchObject({
      kind: 'authenticated',
      account: { policyAcceptanceRequired: false },
    });
    expect(render().currentPrincipalEpoch()).toBe(owner);
  });
  it('uses the existing terminal Auth cleanup for a disabled account', async () => {
    const f = await authenticated();
    const cleanup = vi.fn();
    f.auth.registerPrivatePrincipalCleanup({}, cleanup);
    f.queue.push(authResponse(problem('AUTH_ACCOUNT_DISABLED', 401, false), 401));
    await f.auth.requestSavedPlaceCourse(courseTestReads[0]!.request, new AbortController().signal);
    expect(cleanup).toHaveBeenCalledOnce();
    expect(render().state).toMatchObject({ kind: 'terminal-error', reason: 'account-disabled' });
    expect(render().currentAuthenticatedPrincipalEpoch()).toBeNull();
  });
});
