import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ReactElement } from 'react';
import { AuthProvider, useAuth } from './index';
import { imageTestId, imageTestValue, imageTestOrigin } from './place-images-test-fixtures';
import { PLACE_IMAGES_PATH } from '@pinpop/shared/place-images';
const courseTestResponse = (value: unknown, status = 200, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify(value), {
    status,
    headers: { 'Content-Type': 'application/json', ...headers },
  });

// A hook/context host only schedules React. AuthProvider, public useAuth,
// AuthApi, refresh coordinator and the image requester run their real code.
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
  vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED', '1');
  vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_IMAGES_PUBLIC_ORIGIN', imageTestOrigin);
  host.cursor = 0;
  host.slots = [];
  host.context = null;
});
afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe('Web production AuthProvider image composition', () => {
  const ids = [imageTestId(1), imageTestId(2)];
  it('uses existing access and CSRF recovery without changing principal or batch', async () => {
    const f = await authenticated(),
      epoch = f.auth.currentPrincipalEpoch();
    f.queue.push(
      authResponse(problem('AUTH_ACCESS_EXPIRED', 401, true), 401),
      authResponse(problem('AUTH_CSRF_INVALID', 403, true), 403),
      authResponse(imageTestValue(ids)),
    );
    expect(await f.auth.requestSavedPlaceImages!(ids, new AbortController().signal)).toEqual({
      kind: 'success',
      response: imageTestValue(ids),
    });
    expect(render().currentPrincipalEpoch()).toBe(epoch);
    expect(f.fetch.mock.calls.filter((call) => call[0] === PLACE_IMAGES_PATH)).toHaveLength(3);
    expect(
      f.fetch.mock.calls.filter((call) => call[0] === '/api/v1/auth/session/refresh'),
    ).toHaveLength(1);
    expect(f.fetch.mock.calls.filter((call) => call[0] === '/api/v1/auth/csrf')).toHaveLength(1);
  });
  it.each([503, 404, 200])(
    'photo HTTP %s / malformed content cannot replace the authenticated screen',
    async (status) => {
      const f = await authenticated();
      f.queue.push(authResponse({ unexpected: 'synthetic' }, status));
      expect(await f.auth.requestSavedPlaceImages!(ids, new AbortController().signal)).toEqual({
        kind: 'unavailable',
      });
      expect(render().state.kind).toBe('authenticated');
    },
  );
  it('default-off skips the private query', async () => {
    const f = await authenticated();
    vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED', '0');
    expect(await f.auth.requestSavedPlaceImages!(ids, new AbortController().signal)).toEqual({
      kind: 'unavailable',
    });
    expect(f.fetch.mock.calls.filter((call) => call[0] === PLACE_IMAGES_PATH)).toHaveLength(0);
  });
  it('discards a completed old-owner query after logout', async () => {
    const f = await authenticated();
    let resolve!: (response: Response) => void;
    f.queue.push(
      new Promise<Response>((done) => {
        resolve = done;
      }),
    );
    const pending = f.auth.requestSavedPlaceImages!(ids, new AbortController().signal);
    await drain();
    await f.auth.logout('current');
    resolve(authResponse(imageTestValue(ids)));
    expect(await pending).toEqual({ kind: 'unavailable' });
    expect(render().currentAuthenticatedPrincipalEpoch()).toBeNull();
  });
  it('preserves the existing terminal-account cleanup', async () => {
    const f = await authenticated();
    f.queue.push(authResponse(problem('AUTH_ACCOUNT_DISABLED', 401, false), 401));
    expect(await f.auth.requestSavedPlaceImages!(ids, new AbortController().signal)).toEqual({
      kind: 'unavailable',
    });
    expect(render().currentAuthenticatedPrincipalEpoch()).toBeNull();
    expect(render().state).toMatchObject({ kind: 'terminal-error', reason: 'account-disabled' });
  });
});
