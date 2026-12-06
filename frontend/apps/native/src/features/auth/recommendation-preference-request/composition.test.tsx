import { afterEach, expect, it, vi } from 'vitest';
import type { NativeAuthContextValue } from '../auth-provider';

// Hook scheduling only is adapted for this Node test. Provider, platform, vault,
// Auth runtime/API and recommendation requester all execute their production code.
const host = vi.hoisted(() => ({
  fetch: vi.fn<typeof fetch>(), secure: new Map<string, string>(), local: new Map<string, string>(),
  effects: [] as Array<() => void>, appState: null as null | ((state: string) => void),
}));
vi.mock('react', async () => ({
  ...await vi.importActual<typeof import('react')>('react'),
  useState: (initial: unknown) => [typeof initial === 'function' ? initial() : initial, () => undefined],
  useRef: (current: unknown) => ({ current }), useCallback: (fn: unknown) => fn,
  useEffect: (effect: () => (() => void) | void) => { const cleanup = effect(); if (cleanup) host.effects.push(cleanup); },
}));
vi.mock('react-native', () => ({
  Platform: { OS: 'ios', Version: '17.4' },
  AppState: { currentState: 'active', addEventListener: (_: string, callback: (state: string) => void) => { host.appState = callback; return { remove() {} }; } },
  Linking: { getInitialURL: async () => null, addEventListener: () => ({ remove() {} }) },
}));
vi.mock('../apple-authentication-platform', () => ({ createAppleAuthenticationPort: () => undefined }));
vi.mock('expo/fetch', () => ({ fetch: host.fetch }));
vi.mock('expo-crypto', () => ({ getRandomBytesAsync: async (length: number) => new Uint8Array(length), digest: async () => new Uint8Array(32).buffer, CryptoDigestAlgorithm: { SHA256: 'SHA-256' } }));
vi.mock('expo-secure-store', () => ({
  WHEN_UNLOCKED_THIS_DEVICE_ONLY: 'device-only', isAvailableAsync: async () => true,
  getItemAsync: async (key: string) => host.secure.get(key) ?? null,
  setItemAsync: async (key: string, value: string) => { host.secure.set(key, value); },
  deleteItemAsync: async (key: string) => { host.secure.delete(key); },
}));
vi.mock('@react-native-async-storage/async-storage', () => ({ default: {
  getItem: async (key: string) => host.local.get(key) ?? null,
  setItem: async (key: string, value: string) => { host.local.set(key, value); },
} }));
vi.mock('expo-web-browser', () => ({ WebBrowserResultType: { CANCEL: 'cancel', DISMISS: 'dismiss' } }));

import { NativeAuthProvider } from '../auth-provider';
const json = (value: unknown, status = 200) => new Response(JSON.stringify(value), { status, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' } });
const opaque = 'A'.repeat(43);
const input = { kind: 'write', preferenceText: '조용한 전시' } as const;
const empty = { preferenceText: '조용한 전시' };

afterEach(() => {
  host.effects.splice(0).reverse().forEach(cleanup => cleanup());
  host.secure.clear(); host.local.clear(); host.fetch.mockReset(); host.appState = null;
  vi.unstubAllGlobals(); vi.unstubAllEnvs();
});

it('routes the token-free provider port through real platform/runtime/HTTP, and fences background and unmount', async () => {
  vi.stubGlobal('__DEV__', true); vi.stubGlobal('fetch', host.fetch);
  vi.stubEnv('EXPO_PUBLIC_PINPOP_API_BASE_URL', 'https://api.pinpop.test');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN', 'https://native.pinpop.example');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN', 'https://pinpop.example');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI', 'https://native.pinpop.example/auth/kakao/native');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_PROFILE', '');
  host.local.set('pinpop.auth.install.v1', '1');
  host.secure.set('pinpop.auth.v1', JSON.stringify({ schemaVersion: '1', refresh: { refreshToken: 'pp_rt_v1.' + opaque, pendingRequestId: null }, handoff: null }));
  const recommendations: Array<readonly [string, RequestInit | undefined]> = [];
  let recommendation: () => Promise<Response> = async () => json(empty);
  host.fetch.mockImplementation(async (url, init) => {
    const path = new URL(String(url)).pathname;
    if (path === '/api/v1/recommendation-preferences') { recommendations.push([path, init]); return recommendation(); }
    if (path === '/api/v1/auth/bootstrap') return json({ schemaVersion: '1', provider: 'kakao', enabled: true, channelReady: true,
      policy: { termsVersion: '2026-08-01', privacyVersion: '2026-08-01', termsPath: '/legal/terms/2026-08-01', privacyPath: '/legal/privacy/2026-08-01' } });
    if (path === '/api/v1/auth/session/refresh') return json({ kind: 'session-issued', accessToken: 'pp_at_v1.' + opaque, refreshToken: 'pp_rt_v1.' + opaque,
      accessExpiresAt: new Date(Date.now() + 900_000).toISOString(), refreshIdleExpiresAt: new Date(Date.now() + 86_400_000).toISOString(), sessionAbsoluteExpiresAt: new Date(Date.now() + 604_800_000).toISOString() });
    if (path === '/api/v1/auth/native-sessions/confirm') return new Response(null, { status: 204 });
    if (path === '/api/v1/auth/me') return json({ schemaVersion: '1', state: 'authenticated', provider: 'kakao', policyAcceptanceRequired: false });
    throw new Error('Unexpected synthetic route');
  });
  const tree = NativeAuthProvider({ children: null, onReturnTarget() {} });
  const auth = tree.props.value as NativeAuthContextValue;
  await vi.waitFor(() => expect(auth.currentAccessToken()).not.toBeNull());
  await vi.waitFor(() => expect(host.fetch.mock.calls.some(([url]) => String(url).endsWith('/api/v1/auth/me'))).toBe(true));
  expect(recommendations).toHaveLength(0);
  expect(await auth.requestRecommendationPreference!({ kind: 'read' }, new AbortController().signal)).toEqual({ kind: 'success', ...empty });
  expect(await auth.requestRecommendationPreference!(input, new AbortController().signal)).toEqual({ kind: 'success', ...empty });
  expect(recommendations.map(([, init]) => init!.method)).toEqual(['GET', 'PUT']);
  expect(new Headers(recommendations[1]![1]!.headers).get('Authorization')).toBe('Bearer pp_at_v1.' + opaque);
  expect([...host.secure.values(), ...host.local.values()].join()).not.toContain(input.preferenceText);
  let complete!: (response: Response) => void;
  recommendation = () => new Promise(resolve => { complete = resolve; });
  const pending = auth.requestRecommendationPreference!(input, new AbortController().signal);
  host.appState!('background'); complete(json(empty));
  expect(await pending).toEqual({ kind: 'transport', reason: 'aborted', outcomeUnknown: true });
  expect(recommendations[2]![1]!.signal!.aborted).toBe(true);
  host.effects.splice(0).reverse().forEach(cleanup => cleanup());
  expect(await auth.requestRecommendationPreference!({ kind: 'read' }, new AbortController().signal)).toEqual({ kind: 'auth-required' });
  expect(recommendations).toHaveLength(3);
});
