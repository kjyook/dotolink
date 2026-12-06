import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import type { NativeAuthContextValue } from './auth-provider';

const host = vi.hoisted(() => ({
  fetch: vi.fn<typeof fetch>(), secure: new Map<string, string>(), local: new Map<string, string>(),
  effects: [] as Array<() => void>, appState: null as null | ((state: string) => void),
  initial: vi.fn(async (): Promise<string | null> => null),
  write: vi.fn(async (_key: string, _value: string) => undefined),
  read: vi.fn(), proof: vi.fn(), cancel: vi.fn(async () => undefined), sequence: 0,
}));
vi.mock('react', async () => ({
  ...await vi.importActual<typeof import('react')>('react'),
  useState: (initial: unknown) => [typeof initial === 'function' ? initial() : initial, () => undefined],
  useRef: (current: unknown) => ({ current }), useCallback: (fn: unknown) => fn,
  useEffect: (effect: () => (() => void) | void) => { const cleanup = effect(); if (cleanup) host.effects.push(cleanup); },
}));
vi.mock('react-native', () => ({
  Platform: { OS: 'ios', Version: '18.0' },
  AppState: { currentState: 'active', addEventListener: (_: string, callback: (state: string) => void) => { host.appState = callback; return { remove() {} }; } },
  Linking: { getInitialURL: host.initial, addEventListener: () => ({ remove() {} }) },
}));
vi.mock('./apple-authentication-platform', () => ({ createAppleAuthenticationPort: () => undefined }));
vi.mock('../../../modules/pinpop-kakao-login', () => ({ getPinPopKakaoLoginModule: () => ({ availability: async () => 'available', authenticate: host.proof, cancel: host.cancel }) }));
vi.mock('expo/fetch', () => ({ fetch: host.fetch }));
vi.mock('expo-crypto', () => ({
  randomUUID: () => '00000000-0000-4000-8000-' + String(++host.sequence).padStart(12, '0'),
  getRandomBytesAsync: async (length: number) => new Uint8Array(length).fill(++host.sequence),
  digest: async () => new Uint8Array(32).buffer, CryptoDigestAlgorithm: { SHA256: 'SHA-256' },
}));
vi.mock('expo-secure-store', () => ({
  WHEN_UNLOCKED_THIS_DEVICE_ONLY: 'device-only', isAvailableAsync: async () => true,
  getItemAsync: async (key: string) => { host.read(key); return host.secure.get(key) ?? null; },
  setItemAsync: async (key: string, value: string) => { await host.write(key, value); host.secure.set(key, value); },
  deleteItemAsync: async (key: string) => { host.secure.delete(key); },
}));
vi.mock('@react-native-async-storage/async-storage', () => ({ default: {
  getItem: async (key: string) => host.local.get(key) ?? null,
  setItem: async (key: string, value: string) => { host.local.set(key, value); },
} }));
vi.mock('expo-web-browser', () => ({ WebBrowserResultType: { CANCEL: 'cancel', DISMISS: 'dismiss' } }));
import { NativeAuthProvider } from './auth-provider';
import { NativeAuthRuntime } from './auth-runtime';
const opaque = 'A'.repeat(43);
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/json' } });
function cleanup() { host.effects.splice(0).reverse().forEach(fn => fn()); }
function provider() { return NativeAuthProvider({ children: null, onReturnTarget() {} }).props.value as NativeAuthContextValue; }
function deferred<T>() { let resolve!: (value: T) => void; const promise = new Promise<T>(r => { resolve = r; }); return { promise, resolve }; }
const requested = (suffix: string) => host.fetch.mock.calls.filter(([url]) => String(url).endsWith(suffix));
beforeEach(() => {
  vi.stubGlobal('__DEV__', false); vi.stubGlobal('fetch', host.fetch);
  vi.stubEnv('EXPO_PUBLIC_PINPOP_API_BASE_URL', 'https://api.pinpop.test');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN', 'https://native.pinpop.example');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN', 'https://pinpop.example');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI', 'https://native.pinpop.example/auth/kakao/native');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_PROFILE', '');
  host.local.set('pinpop.auth.install.v1', '1');
  host.fetch.mockImplementation(async (url) => {
    const path = new URL(String(url)).pathname;
    const expiresAt = new Date(Date.now() + 300000).toISOString();
    if (path === '/api/v1/auth/bootstrap') return json({ schemaVersion: '1', provider: 'kakao', enabled: true, channelReady: true,
      policy: { termsVersion: '2026-08-01', privacyVersion: '2026-08-01', termsPath: '/legal/terms/2026-08-01', privacyPath: '/legal/privacy/2026-08-01' } });
    if (path.endsWith('/native-capabilities')) return json({ schemaVersion: '1', provider: 'kakao', enabled: true });
    if (path.endsWith('/native-login-attempts')) return json({ schemaVersion: '1', provider: 'kakao', state: opaque,
      authorizationUrl: 'https://kauth.kakao.com/oauth/authorize?state=synthetic', expiresAt }, 201);
    if (path.endsWith('/native-login-attempts/complete')) return json({ schemaVersion: '1', kind: 'membership-ticket', ticket: 'pp_nt_v1.' + opaque, returnTarget: 'me', expiresAt });
    if (path.endsWith('/native-tickets/exchange')) return json({ kind: 'session-issued', accessToken: 'pp_at_v1.' + opaque, refreshToken: 'pp_rt_v1.' + opaque,
      accessExpiresAt: expiresAt, refreshIdleExpiresAt: new Date(Date.now() + 86400000).toISOString(), sessionAbsoluteExpiresAt: new Date(Date.now() + 604800000).toISOString() });
    if (path.endsWith('/native-sessions/confirm') || path.endsWith('/logout')) return new Response(null, { status: 204 });
    if (path.endsWith('/me')) return json({ schemaVersion: '1', state: 'authenticated', provider: 'kakao', policyAcceptanceRequired: false });
    throw new Error('Unexpected synthetic route');
  });
});
afterEach(async () => {
  cleanup(); await new Promise(r => setTimeout(r, 0));
  host.secure.clear(); host.local.clear(); host.fetch.mockReset(); host.proof.mockReset(); host.cancel.mockClear(); host.read.mockClear();
  host.write.mockReset(); host.write.mockResolvedValue(undefined); host.initial.mockReset(); host.initial.mockResolvedValue(null);
  vi.unstubAllGlobals(); vi.unstubAllEnvs();
});

it('production Provider/platform/module port/API preserves app switching and completes the original bound handoff', async () => {
  const proof = deferred<unknown>(); host.proof.mockReturnValue(proof.promise);
  const auth = provider();
  await vi.waitFor(() => expect(host.read).toHaveBeenCalledTimes(1));
  const flight = auth.login('me', 81);
  await vi.waitFor(() => expect(host.proof).toHaveBeenCalledTimes(1));
  host.appState!('inactive'); host.appState!('active');
  proof.resolve({ kind: 'credential', accessToken: 'synthetic-provider-proof' });
  await flight;
  expect(auth.currentAccessToken()).toBe('pp_at_v1.' + opaque);
  expect(requested('/native-login-attempts/complete')).toHaveLength(1);
  expect(host.cancel).not.toHaveBeenCalled();
  expect([...host.secure.values()].join()).not.toContain('synthetic-provider-proof');
});

it('full provider replacement waits for an old vault write/cleanup before booting a separate vault', async () => {
  const write = deferred<void>(); const entered = deferred<void>();
  host.write.mockImplementationOnce(async () => { entered.resolve(); await write.promise; });
  const old = provider();
  await vi.waitFor(() => expect(host.read).toHaveBeenCalledTimes(1));
  const flight = old.login();
  await entered.promise;
  const readsBefore = host.read.mock.calls.length;
  cleanup();
  const next = provider();
  await new Promise(r => setTimeout(r, 0));
  expect(host.read).toHaveBeenCalledTimes(readsBefore);
  write.resolve();
  await flight;
  await vi.waitFor(() => expect(host.read.mock.calls.length).toBeGreaterThan(readsBefore));
  expect(host.proof).not.toHaveBeenCalled();
  expect([...host.secure.values()].join()).not.toContain('"verifier"');
  expect(next.currentAccessToken()).toBeNull();
});

it('cleanup before initial URL resolves retires the effect-local runtime and does not boot it later', async () => {
  const initial = deferred<string | null>(); host.initial.mockReturnValueOnce(initial.promise);
  const old = provider();
  await vi.waitFor(() => expect(host.initial).toHaveBeenCalledTimes(1));
  cleanup();
  provider();
  await vi.waitFor(() => expect(host.read).toHaveBeenCalledTimes(1));
  initial.resolve(null);
  await new Promise(r => setTimeout(r, 0));
  expect(host.read).toHaveBeenCalledTimes(1);
  await old.login();
  expect(host.proof).not.toHaveBeenCalled();
});

it('production Provider configures the general intent reader with import UI disabled and fences logout', async () => {
  vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_PROFILE', 'NAVER_V1');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_NAVER_BOOKMARK_IMPORT_ENABLED', '0');
  for(const flag of ['SHARED_PLACE_ENRICHMENT_ENABLED','NAVER_DIRECT_ENRICHMENT_ENABLED','PLACE_IMAGES_ENABLED'])
    vi.stubEnv('EXPO_PUBLIC_PINPOP_'+flag,'1');
  const configured=vi.spyOn(NativeAuthRuntime.prototype,'configureEnrichmentIntents');
  try {
    const auth=provider();
    await vi.waitFor(()=>expect(configured).toHaveBeenCalledOnce());
    const runtime=configured.mock.instances[0] as unknown as NativeAuthRuntime;
    expect(runtime.enrichmentIntents).toBeDefined();expect(runtime.sharedEnrichment).toBeDefined();
    expect(runtime.getNaverImportEnabled()).toBe(false);
    await vi.waitFor(()=>expect(host.read).toHaveBeenCalledTimes(1));
    host.proof.mockResolvedValue({kind:'credential',accessToken:'synthetic-provider-proof'});
    await auth.login();
    expect(auth.currentAccessToken()).not.toBeNull();
    const card='30000000-0000-4000-8000-000000000001',client=runtime.enrichmentIntents!;
    const original=host.fetch.getMockImplementation()!;
    host.fetch.mockImplementation(async (...args)=>{
      if(String(args[0]).endsWith('/enrichment-intents/query')){
        const now=new Date().toISOString();
        return new Response(JSON.stringify({schemaVersion:'enrichment-intents.v2',items:[{cardId:card,generation:'1',state:'WAITING',jobState:null,textStatus:null,imageStatus:null,reason:null,expiresAt:null,nextCheckAt:now,retryAfter:null,canRetry:false,evaluatedAt:now,waitState:'WAITING',firstAcceptedAt:now,jobAdmittedAt:null,executionStartedAt:null,executionDeadline:null,terminalAt:null}]}),{headers:{'Content-Type':'application/json','Cache-Control':'private, no-store'}});
      }
      return original(...args);
    });
    client.setVisible({},[card]);await client.read();
    expect(client.getSnapshot()[card]?.state).toBe('WAITING');
    expect(requested('/enrichment-intents/query').length).toBeGreaterThan(0);
    expect(host.fetch.mock.calls.filter(([url])=>String(url).includes('/enrichment-intents/retry'))).toHaveLength(0);
    host.appState!('background');const reads=requested('/enrichment-intents/query').length;
    await client.read();expect(requested('/enrichment-intents/query')).toHaveLength(reads);
    host.appState!('active');
    await auth.logout('current');expect(client.getSnapshot()).toEqual({});
  } finally { configured.mockRestore(); }
});
