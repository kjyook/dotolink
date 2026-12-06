import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ReactElement } from 'react';
import { AuthProvider, useAuth } from './index';
const courseTestResponse = (value: unknown, status = 200, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify(value), {
    status,
    headers: { 'Content-Type': 'application/json', ...headers },
  });

// A hook/context host only schedules React. AuthProvider, public useAuth,
// AuthApi, refresh coordinator and communication authority run their real code.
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
afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe('production AuthProvider communication cleanup', () => {
  it('invalidates the communication lineage and all persistent reservoir callbacks on every successive logout', async () => {
    await authenticated();
    const communication = render().communication!;
    const cleanup = vi.fn();
    const unregister = communication.registerCleanup({}, cleanup);
    const owners = [];
    for (let i = 0; i < 3; i++) {
      const auth = render();
      expect(auth.state.kind).toBe('authenticated');
      const owner = await auth.communication!.prepare();
      await drain();
      expect(owner).not.toBeNull();
      expect(owners).not.toContain(owner);
      owners.push(owner);
      expect(render().communication!.currentOwner()).toBe(owner);
      const before = cleanup.mock.calls.length;
      await render().logout('current');
      await drain();
      expect(render().state.kind).toBe('anonymous');
      expect(communication.currentOwner()).toBeNull();
      expect(communication.checkOwner(owner!)).toBe(false);
      expect(cleanup).toHaveBeenCalledTimes(before + 1);
      if (i < 2) {
        await render().retry();
        await drain();
      }
    }
    unregister();
  });
  it('drops a late admitted /me result after production logout instead of minting a successor draft owner', async () => {
    const f = await authenticated();
    let finish!: (value: Response) => void;
    const original = f.fetch.getMockImplementation()!;
    let defer = true;
    f.fetch.mockImplementation(async (input, init) => {
      if (String(input).endsWith('/me') && defer) {
        defer = false;
        return new Promise((done) => {
          finish = done;
        });
      }
      return original(input, init);
    });
    const pending = render().communication!.prepare();
    await drain();
    await render().logout('current');
    await drain();
    finish(authResponse(account));
    expect(await pending).toBeNull();
    expect(render().communication!.currentOwner()).toBeNull();
    expect(render().state.kind).toBe('anonymous');
  });
});
