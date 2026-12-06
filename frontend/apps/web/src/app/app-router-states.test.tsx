import { readFileSync } from 'node:fs';

import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { ReactElement } from 'react';
import { QueryClient } from '@tanstack/react-query';
import { AuthProvider, useAuth } from '../features/auth/auth-provider';

import ErrorState from './error';
import Loading from './loading';

// The host schedules hooks only. These tests use the production AuthProvider,
// public useAuth, strict AuthApi and principal cleanup registry.
const accountHost = vi.hoisted(() => ({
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
          typeof next === 'function' ? (next as (previous: T) => T)(this.slots[index] as T) : next;
      },
    ] as const;
  },
  memo<T>(factory: () => T, deps: readonly unknown[]) {
    const index = this.cursor++;
    const previous = this.slots[index] as { value: T; deps: readonly unknown[] } | undefined;
    if (
      previous &&
      previous.deps.length === deps.length &&
      previous.deps.every((v, i) => v === deps[i])
    )
      return previous.value;
    const value = factory();
    this.slots[index] = { value, deps };
    return value;
  },
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: <T,>(initial: T | (() => T)) => accountHost.state(initial),
  useRef: <T,>(initial: T) => accountHost.state(() => ({ current: initial }))[0],
  useMemo: <T,>(factory: () => T, deps: readonly unknown[]) => accountHost.memo(factory, deps),
  useCallback: <T,>(callback: T, deps: readonly unknown[]) =>
    accountHost.memo(() => callback, deps),
  useContext: () => accountHost.context,
}));

vi.mock('next/link', () => ({
  default: ({
    children,
    href,
    ...rest
  }: {
    readonly children: React.ReactNode;
    readonly href: string;
  }) => (
    <a href={href} {...rest}>
      {children}
    </a>
  ),
}));

const layoutSource = readFileSync(new URL('./layout.tsx', import.meta.url), 'utf8');
const errorSource = readFileSync(new URL('./error.tsx', import.meta.url), 'utf8');
const globalErrorSource = readFileSync(new URL('./global-error.tsx', import.meta.url), 'utf8');
const notFoundSource = readFileSync(new URL('./not-found.tsx', import.meta.url), 'utf8');
const loadingSource = readFileSync(new URL('./loading.tsx', import.meta.url), 'utf8');
const providersSource = readFileSync(new URL('./providers.tsx', import.meta.url), 'utf8');
const instrumentationClientSource = readFileSync(
  new URL('../instrumentation-client.ts', import.meta.url),
  'utf8',
);
const authCallbackBootstrapSource = readFileSync(
  new URL('../features/auth/auth-callback-entry-bootstrap.ts', import.meta.url),
  'utf8',
);
const authProviderSource = readFileSync(
  new URL('../features/auth/auth-provider.tsx', import.meta.url),
  'utf8',
);
const loginTutorialIntentSource = readFileSync(
  new URL('../features/auth/login-tutorial-intent.ts', import.meta.url),
  'utf8',
);
const authSurfaceSource = readFileSync(
  new URL('../features/auth/auth-surface.tsx', import.meta.url),
  'utf8',
);
const productExperienceGateSource = readFileSync(
  new URL('../features/auth/product-experience-gate.tsx', import.meta.url),
  'utf8',
);
const myInfoSource = readFileSync(
  new URL('../features/my-info/my-info-screen.tsx', import.meta.url),
  'utf8',
);
const myInfoPageSource = readFileSync(new URL('./me/page.tsx', import.meta.url), 'utf8');

const SAFE_STATE_SOURCES = [errorSource, globalErrorSource, notFoundSource, loadingSource];

describe('Web document metadata and skip link (R25 / AC7)', () => {
  it('declares Korean language and the approved title and description', () => {
    expect(layoutSource).toContain('<html lang="ko"');
    expect(layoutSource).toContain("title: 'PinPop'");
    expect(layoutSource).toContain(
      "description: '저장한 장소와 이벤트를 실제 방문으로 이어주는 PinPop'",
    );
    expect(layoutSource).not.toContain('Create Next App');
  });

  it('provides a skip link that targets the single main landmark', () => {
    expect(layoutSource).toContain('href="#main-content"');
    expect(layoutSource).toContain('본문으로 건너뛰기');
    expect(layoutSource).toContain('sr-only focus:not-sr-only');
  });
});

describe('Web App Router common states (R26 / R27 / R29 / AC7)', () => {
  it('announces the loading state politely without an action', () => {
    const markup = renderToStaticMarkup(<Loading />);

    expect(markup).toContain('role="status"');
    expect(markup).toContain('aria-live="polite"');
    expect(markup).toContain('불러오는 중입니다');
    expect(markup).not.toContain('<button');
  });

  it('keeps a main landmark while the fallback replaces route content (R25)', () => {
    // fallback이 page를 대체하는 동안에도 document에 main landmark가 하나 있어야 skip link
    // 대상이 유지됩니다. `role`을 `<main>`에 직접 두면 암묵 landmark role이 덮여 element는
    // 있는데 landmark는 없는 상태가 되므로 status는 내부 요소가 소유해야 합니다.
    const markup = renderToStaticMarkup(<Loading />);

    expect(markup).toMatch(/^<main /);
    expect(markup).toContain('id="main-content"');
    expect(markup).toMatch(/<p role="status" aria-live="polite">/);
    expect(loadingSource).not.toMatch(/<main[^>]*role=/);
    expect(loadingSource).not.toMatch(/<div[^>]*role="status"/);
  });

  it('never puts an overriding role on any main landmark (R25)', () => {
    // error.tsx와 global-error.tsx에서 같은 실수를 한 번 고쳤습니다. main을 렌더하는 모든
    // 공통 상태에 같은 guard를 겁니다.
    for (const source of [loadingSource, errorSource, globalErrorSource, notFoundSource]) {
      expect(source).not.toMatch(/<main[^>]*\brole=/);
    }
  });

  it('renders a safe Korean error state whose retry calls Next.js reset()', () => {
    const reset = vi.fn();
    const markup = renderToStaticMarkup(
      <ErrorState error={new Error('boom-secret')} reset={reset} />,
    );

    expect(markup).toContain('role="alert"');
    expect(markup).toContain('화면을 표시하지 못했습니다');
    expect(markup).toContain('다시 시도');
    expect(markup).not.toContain('boom-secret');
    expect(errorSource).toContain('onClick={reset}');
  });

  it('keeps the heading role intact by putting alert semantics on a wrapper', () => {
    // `role="alert"`를 h1에 직접 두면 암묵 heading role을 덮어써 접근성 트리에서 heading이
    // 사라집니다. wrapper가 alert를 맡고 h1은 heading으로 남아야 R26의 heading/description
    // 계약이 실제로 성립합니다.
    for (const source of [errorSource, globalErrorSource]) {
      expect(source).not.toMatch(/<h1[^>]*role="alert"/);
      expect(source).toMatch(/<div role="alert"[^>]*>\s*<h1/);
    }
  });

  it('never forwards raw error message, digest or stack in any common state', () => {
    for (const source of SAFE_STATE_SOURCES) {
      expect(source).not.toMatch(/error\.message|error\.stack|error\.digest|\{error\}/);
      expect(source).not.toMatch(/console\.|JSON\.stringify|fetch\(|sendBeacon/);
    }
  });

  it('offers a map return action from not-found and keeps global-error self contained', () => {
    expect(notFoundSource).toContain('페이지를 찾을 수 없습니다');
    expect(notFoundSource).toContain('href="/"');
    expect(notFoundSource).toContain('지도로 이동');
    expect(globalErrorSource).toContain('<html lang="ko"');
    expect(globalErrorSource).toContain('<body');
    expect(globalErrorSource).toContain('앱을 표시하지 못했습니다');
  });

  it('keeps every actionable common state at the 44px target with a visible focus ring', () => {
    for (const source of [errorSource, globalErrorSource, notFoundSource]) {
      expect(source).toContain('min-h-11');
      expect(source).toContain('focus-visible:outline-[var(--pp-color-focus-ring)]');
    }
  });
});

describe('Web bounded single-column composition (R21 / AC3)', () => {
  const mapSource = readFileSync(
    new URL('../features/map/map-validation-screen.tsx', import.meta.url),
    'utf8',
  );
  const previewSource = readFileSync(
    new URL('../features/url-preview/url-preview-screen.tsx', import.meta.url),
    'utf8',
  );
  const pageSource = readFileSync(new URL('./page.tsx', import.meta.url), 'utf8');

  it('drops every viewport-based desktop grid so the 480px shell stays single column', () => {
    for (const source of [mapSource, previewSource]) {
      expect(source).not.toMatch(/\b(sm|md|lg|xl):grid-cols/);
      expect(source).not.toMatch(/max-w-\[1500px\]|max-w-5xl/);
      expect(source).not.toMatch(/lg:min-h-/);
    }
  });

  it('keeps a single full-viewport height owner so routes do not nest scroll containers', () => {
    for (const source of [mapSource, previewSource, pageSource]) {
      expect(source).not.toContain('min-h-screen');
    }
  });
});

describe('Web auth route composition (PP-131 R41 / AC11)', () => {
  it('activates auth once at the product gate and keeps /me on the shared provider', () => {
    expect(providersSource).toContain(
      '<AuthProvider initialCallbackOutcome={initialAuthCallbackOutcome}>',
    );
    expect(myInfoPageSource).toContain('<MyInfoScreen />');
    expect(providersSource).toContain('<ProductExperienceGate>');
    expect(productExperienceGateSource).toContain('activate(surface)');
    expect(productExperienceGateSource).toContain(
      "<AuthSurface key={accountManagementLease ?? 'auth-gate'} ownsActivation={false} />",
    );
    expect(productExperienceGateSource).toContain('auth.pendingLoginTutorial');
    expect(productExperienceGateSource).toContain('auth.consumeLoginTutorial()');
    expect(myInfoSource).toContain('onOpenAccount={auth.openAccountManagement}');
    expect(myInfoSource).not.toContain('AuthSurface');
    expect(authProviderSource).not.toMatch(/useEffect\s*\(/);
    expect(authProviderSource).toContain('createBrowserAuthApi');
    expect(authProviderSource).toContain('surfaceEpochRef.current.get(surface) !== epoch');
    expect(authProviderSource).toContain('pendingActivationRef.current?.surface === surface');
    expect(authProviderSource).toContain('activationGenerationRef.current === generation');
    expect(authProviderSource).toContain(
      'new LoginTutorialIntentAuthority(initialCallbackOutcome)',
    );
    expect(loginTutorialIntentSource).toContain("initialCallbackOutcome === 'login-completed'");
    expect(authProviderSource).toContain('setPendingLoginTutorial(true)');
    expect(authProviderSource).toContain('consumeForVerifiedPrincipal()');
    expect(authProviderSource).toContain('discardLoginTutorialIntent()');
    expect(authSurfaceSource).toContain('if (!ownsActivation) return');
    expect(providersSource).toContain('takeInitialAuthCallbackOutcome()');
    expect(providersSource).not.toContain('history.replaceState');
    expect(instrumentationClientSource).toContain(
      'initializeAuthCallbackEntry(window.location, window.history)',
    );
    expect(instrumentationClientSource).toContain("from './features/auth'");
    expect(instrumentationClientSource).not.toContain('auth-callback-entry-bootstrap');
    expect(authCallbackBootstrapSource).toContain(
      'pendingOutcome = snapshotAuthCallbackEntry(location, history)',
    );
  });

  it('keeps upstream origin and credential names out of route composition', () => {
    for (const source of [providersSource, myInfoSource]) {
      expect(source).not.toMatch(
        /PINPOP_API_UPSTREAM_ORIGIN|Authorization|refreshToken|accessToken/,
      );
    }
  });

  it('keeps /me static and moves callback sanitation to the root client entry', () => {
    expect(myInfoPageSource).not.toMatch(/searchParams|redirect|process\.env/);
    expect(myInfoPageSource).toContain('<MyInfoScreen />');
    expect(providersSource).toContain("typeof window === 'undefined'");
    expect(providersSource).not.toContain('window.location.search');
    expect(myInfoPageSource).not.toMatch(/code|state|JSON\.stringify|console\./);
  });
});

type AccountAuth = ReturnType<typeof useAuth>;
function renderAccountAuth(): AccountAuth {
  accountHost.cursor = 0;
  accountHost.context = (
    AuthProvider({ children: null }) as ReactElement<{ value: AccountAuth }>
  ).props.value;
  return AccountAuthProbe();
}
function AccountAuthProbe() {
  return useAuth();
}
async function drainAccountAuth() {
  for (let i = 0; i < 20; i++) {
    await Promise.resolve();
    await new Promise<void>((resolve) => setImmediate(resolve));
  }
}
async function accountRevalidationFixture() {
  accountHost.cursor = 0;
  accountHost.slots = [];
  accountHost.context = null;
  const origin = 'https://web.pinpop.test';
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
  const location = { origin, pathname: '/me' };
  const storage = new Map<string, string>();
  vi.stubGlobal('document', {
    cookie: '__Host-pinpop_csrf=cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAA',
  });
  vi.stubGlobal('navigator', {
    locks: { request: (_name: string, _options: unknown, action: () => unknown) => action() },
  });
  vi.stubGlobal('window', {
    location,
    fetch: (...args: Parameters<typeof fetch>) => globalThis.fetch(...args),
    setTimeout: globalThis.setTimeout,
    clearTimeout: globalThis.clearTimeout,
    localStorage: {
      getItem: (key: string) => storage.get(key) ?? null,
      setItem: (key: string, value: string) => storage.set(key, value),
      removeItem: (key: string) => storage.delete(key),
    },
  });
  let meCalls = 0;
  let deleteCalls = 0;
  let release!: () => void;
  const pendingMe = new Promise<void>((resolve) => {
    release = resolve;
  });
  const respond = (path: string, body: unknown, status = 200) => {
    const response = new Response(JSON.stringify(body), {
      status,
      headers: {
        'Content-Type': status >= 400 ? 'application/problem+json' : 'application/json',
        'Cache-Control': 'no-store',
      },
    });
    Object.defineProperty(response, 'url', { value: origin + path });
    return response;
  };
  vi.stubGlobal(
    'fetch',
    vi.fn<typeof fetch>(async (input) => {
      const path = String(input);
      if (path.startsWith('/api/v1/auth/bootstrap?')) return respond(path, bootstrap);
      if (path.endsWith('/signup-continuations/current'))
        return respond(
          path,
          {
            type: 'https://pinpop.example/problems/auth',
            title: 'Authentication request failed',
            status: 401,
            code: 'AUTH_SIGNUP_CONTINUATION_INVALID',
            retryable: false,
          },
          401,
        );
      if (path.endsWith('/me')) {
        meCalls++;
        if (meCalls === 2) await pendingMe;
        return respond(path, account);
      }
      if (path.endsWith('/account')) {
        deleteCalls++;
        return new Response(null, { status: 204 });
      }
      throw new Error('Unexpected account lifecycle request');
    }),
  );
  const dispose = renderAccountAuth().activate({});
  await drainAccountAuth();
  expect(renderAccountAuth().state.kind).toBe('authenticated');
  renderAccountAuth().openAccountManagement();
  expect(renderAccountAuth().accountManagementLease).not.toBeNull();
  return {
    get auth() {
      return renderAccountAuth();
    },
    location,
    release,
    dispose,
    get meCalls() {
      return meCalls;
    },
    get deleteCalls() {
      return deleteCalls;
    },
  };
}

describe('root account revalidation and private lifetime', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('coalesces duplicate preparation and closes private cache/directions before fresh verification', async () => {
    const f = await accountRevalidationFixture();
    const initialEpoch = f.auth.currentPrincipalEpoch();
    const lease = f.auth.accountManagementLease;
    const query = new QueryClient();
    query.setQueryData(['private-account-fixture'], { value: 'synthetic private state' });
    const clearDirections = vi.fn();
    f.auth.registerPrivatePrincipalCleanup(query, () => query.clear());
    f.auth.registerPrivatePrincipalCleanup(clearDirections, clearDirections);
    const preparation = f.auth.prepareWithdrawalConfirmation();
    expect(f.auth.prepareWithdrawalConfirmation()).toBe(preparation);
    expect(f.auth.state.kind).toBe('bootstrapping');
    expect(f.auth.accountManagementLease).toBe(lease);
    expect(f.auth.currentAuthenticatedPrincipalEpoch()).toBeNull();
    const closedEpoch = f.auth.currentPrincipalEpoch();
    expect(closedEpoch).toBeGreaterThan(initialEpoch);
    expect(query.getQueryCache().getAll()).toEqual([]);
    expect(clearDirections).toHaveBeenCalledOnce();
    await drainAccountAuth();
    expect(f.meCalls).toBe(2);
    f.release();
    const prepared = await preparation;
    expect(prepared).toBe(f.auth.state);
    expect(f.auth.accountManagementLease).toBe(lease);
    expect(f.auth.currentPrincipalEpoch()).toBeGreaterThan(closedEpoch);
    expect(f.auth.currentAuthenticatedPrincipalEpoch()).toBe(f.auth.currentPrincipalEpoch());
  });

  it('settles a valid session after close without restoring UI or withdrawal authority', async () => {
    const f = await accountRevalidationFixture();
    const pending = f.auth.prepareWithdrawalConfirmation();
    f.auth.closeAccountManagement();
    expect(f.auth.accountManagementLease).toBeNull();
    f.release();
    expect(await pending).toBeNull();
    expect(f.auth.state.kind).toBe('authenticated');
    expect(f.auth.accountManagementLease).toBeNull();
    await f.auth.withdraw();
    expect(f.deleteCalls).toBe(0);
  });

  it('cannot bind a confirmation after the pathname leaves its account entry', async () => {
    const f = await accountRevalidationFixture();
    const pending = f.auth.prepareWithdrawalConfirmation();
    f.location.pathname = '/archive';
    f.release();
    expect(await pending).toBeNull();
    expect(f.auth.state.kind).toBe('authenticated');
    f.location.pathname = '/me';
    await f.auth.withdraw();
    expect(f.deleteCalls).toBe(0);
  });

  it('discards a preparation completion after the root activation is disposed', async () => {
    const f = await accountRevalidationFixture();
    const pending = f.auth.prepareWithdrawalConfirmation();
    f.dispose();
    await drainAccountAuth();
    f.release();
    expect(await pending).toBeNull();
    expect(f.auth.state.kind).toBe('bootstrapping');
    expect(f.auth.currentAuthenticatedPrincipalEpoch()).toBeNull();
    expect(f.auth.accountManagementLease).toBeNull();
    expect(f.deleteCalls).toBe(0);
  });
});
