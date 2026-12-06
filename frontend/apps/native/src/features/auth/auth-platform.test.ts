import { afterEach, describe, expect, it, vi } from 'vitest';
import type { NativeAuthCryptoPort } from './auth-crypto';
import type { NativeAuthBrowserPort } from './auth-runtime';

const platform = vi.hoisted(() => ({
  OS: 'ios',
  Version: '17.4',
  androidLocalDemo: false as boolean | 'root-env-https-v1',
  nativeBuild: undefined as {constants:unknown;applicationId:unknown}|undefined,
  secureRead: vi.fn(async (_key:string):Promise<string|null>=>null),
  secureWrite: vi.fn(async (_key:string,_value:string)=>{}),
  secureRemove: vi.fn(async (_key:string)=>{}),
  markerRead: vi.fn(async (_key:string):Promise<string|null>=>null),
  markerWrite: vi.fn(async (_key:string,_value:string)=>{}),
  fetch: vi.fn(),
  openBrowserAsync: vi.fn(),
  openAuthSessionAsync: vi.fn(),
  dismissBrowser: vi.fn(),
  getRandomBytesAsync: vi.fn(),
  digest: vi.fn(),
  browser: null as NativeAuthBrowserPort | null,
  crypto: null as NativeAuthCryptoPort | null,
  courseRequesterDependencies: null as { apiOrigin: string; fetch: typeof fetch } | null,
  routeRequesterDependencies: null as { apiOrigin: string; fetch: typeof fetch } | null,
  runtimeDependencies: null as Record<string, unknown> | null,
}));
vi.mock('./auth-build-target', async original => {
  const actual=await original<typeof import('./auth-build-target')>();
  return {...actual,isAndroidLocalDemoRuntime:(os:string,dev:boolean)=>platform.nativeBuild
    ? actual.isAndroidLocalDemoRuntime(os,dev,()=>platform.nativeBuild!)
    : os==='android' && !dev ? platform.androidLocalDemo : false};
});
vi.mock('react-native', () => ({ Platform: platform }));
vi.mock('./kakao-authentication-platform', () => ({ createKakaoAuthenticationPort: () => undefined }));
vi.mock('./apple-authentication-platform', () => ({
  createAppleAuthenticationPort: () => undefined,
}));
vi.mock('expo/fetch', () => ({ fetch: platform.fetch }));
vi.mock('expo-crypto', () => ({
  getRandomBytesAsync: platform.getRandomBytesAsync,
  digest: platform.digest,
  CryptoDigestAlgorithm: { SHA256: 'SHA-256' },
}));
vi.mock('expo-secure-store', () => ({ WHEN_UNLOCKED_THIS_DEVICE_ONLY: 'device-only',isAvailableAsync:async()=>true,getItemAsync:platform.secureRead,setItemAsync:platform.secureWrite,deleteItemAsync:platform.secureRemove }));
vi.mock('@react-native-async-storage/async-storage', () => ({ default: {getItem:platform.markerRead,setItem:platform.markerWrite} }));
vi.mock('expo-web-browser', () => ({
  openBrowserAsync: platform.openBrowserAsync,
  openAuthSessionAsync: platform.openAuthSessionAsync,
  dismissBrowser: platform.dismissBrowser,
  WebBrowserResultType: { CANCEL: 'cancel', DISMISS: 'dismiss' },
}));
vi.mock('./auth-runtime', () => ({
  NativeAuthRuntime: class {
    constructor(dependencies: {
      browser: NativeAuthBrowserPort;
      crypto: NativeAuthCryptoPort;
      [key: string]: unknown;
    }) {
      platform.browser = dependencies.browser;
      platform.crypto = dependencies.crypto;
      platform.runtimeDependencies = dependencies;
    }
  },
}));
vi.mock('./saved-place-walking-route-request', () => ({
  AuthenticatedNativeSavedPlaceWalkingRouteRequester: class {
    constructor(dependencies: { apiOrigin: string; fetch: typeof fetch }) {
      platform.routeRequesterDependencies = dependencies;
    }
  },
}));

vi.mock('./course-schedule-request', () => ({
  AuthenticatedNativeCourseScheduleRequester: class {
    constructor(dependencies: { apiOrigin: string; fetch: typeof fetch }) {
      platform.courseRequesterDependencies = dependencies;
    }
  },
}));

import { createNativeAuthPlatformRuntime } from './auth-platform';

describe('Native browser selection', () => {
  afterEach(() => {
    vi.unstubAllEnvs();
    vi.unstubAllGlobals();
    vi.resetAllMocks();
    platform.OS = 'ios';
    platform.Version = '17.4';
    platform.androidLocalDemo = false;
    platform.crypto = null;
    platform.routeRequesterDependencies = null;
    platform.courseRequesterDependencies = null;
    platform.runtimeDependencies = null;
  });
  const config = {
    apiOrigin: 'http://127.0.0.1:8080',
    webOrigin: 'http://localhost:3000',
    callbackUri: 'pinpop-dev://auth/kakao/callback',
  };
  const url = 'https://kauth.kakao.com/oauth/authorize';

  it.each([
    [undefined, 'false', 'LEGACY_V1'],
    ['', 'false', 'LEGACY_V1'],
    [undefined, 'true', 'QUALITY_V2'],
    ['NAVER_V1', 'false', 'NAVER_V1'],
    ['NAVER_V1', 'true', 'NAVER_V1'],
  ] as const)('uses one effective profile across host requesters (%s, %s)', (explicit, quality, expected) => {
    vi.stubGlobal('fetch', platform.fetch);
    vi.stubGlobal('__DEV__', true);
    vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_PROFILE', explicit);
    vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED', quality);
    vi.stubEnv('EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED', '0');
    createNativeAuthPlatformRuntime(config);
    const dependencies = platform.runtimeDependencies!;
    expect(dependencies.placeProfile).toBe(expected);
    expect(dependencies.placeProducersEnabled).toBe(false);
    for (const key of ['savedPlaceMapRequester', 'mapSearchVisitRequester', 'myHomeRequester', 'savedPlaceLibraryRequester', 'savedPlaceDetailRequester', 'savedPlaceRequester']) {
      expect(dependencies[key]).toHaveProperty('dependencies.placeProfile', expected);
    }
    expect(dependencies.extractionJobRequester).toHaveProperty('placeProfile', expected);
    expect(platform.courseRequesterDependencies).toHaveProperty('placeProfile', expected);
    expect(platform.routeRequesterDependencies).toHaveProperty('placeProfile', expected);
    if (expected === 'NAVER_V1') expect(dependencies.placeImagesRequester).toBeUndefined();
    // The community transport is always composed; the client flag only decides whether the feature calls it.
    expect(dependencies.communityRequester).toHaveProperty('dependencies.apiOrigin', config.apiOrigin);
    expect(dependencies.petRequester).toHaveProperty('dependencies.apiOrigin', config.apiOrigin);
    expect(platform.fetch).not.toHaveBeenCalled();
  });

  it.each(['LEGACY_V1', 'QUALITY_V2', 'naver_v1', 'unknown'])('rejects an unsupported explicit opt-in before constructing requesters or HTTP (%s)', explicit => {
    vi.stubGlobal('fetch', platform.fetch);
    vi.stubGlobal('__DEV__', true);
    vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_PROFILE', explicit);
    expect(() => createNativeAuthPlatformRuntime(config)).toThrow('Invalid place profile');
    expect(platform.runtimeDependencies).toBeNull();
    expect(platform.courseRequesterDependencies).toBeNull();
    expect(platform.fetch).not.toHaveBeenCalled();
  });

  it('passes the exact callback to AuthSession and forwards its success URL', async () => {
    vi.stubGlobal('fetch', platform.fetch);
    vi.stubGlobal('__DEV__', true);
    createNativeAuthPlatformRuntime(config);
    const callback = config.callbackUri + '#outcome=cancelled&return=me';
    platform.openAuthSessionAsync.mockResolvedValue({ type: 'success', url: callback });
    expect(await platform.browser?.openAuthorization(url)).toEqual({
      kind: 'callback',
      url: callback,
    });
    expect(platform.openAuthSessionAsync).toHaveBeenCalledWith(url, config.callbackUri);
    expect(platform.openBrowserAsync).not.toHaveBeenCalled();
    platform.openAuthSessionAsync.mockResolvedValue({ type: 'cancel' });
    expect(await platform.browser?.openAuthorization(url)).toBe('cancelled');
  });

  it('retains the existing HTTPS browser and refuses custom-scheme Android/release runtimes', async () => {
    vi.stubGlobal('fetch', platform.fetch);
    vi.stubGlobal('__DEV__', false);
    expect(() => createNativeAuthPlatformRuntime(config)).toThrow();
    vi.stubGlobal('__DEV__', true);
    platform.OS = 'android';
    expect(() => createNativeAuthPlatformRuntime(config)).toThrow();
    createNativeAuthPlatformRuntime({
      ...config,
      callbackUri: 'https://native.pinpop.example/auth/kakao/native',
    });
    platform.openBrowserAsync.mockResolvedValue({ type: 'opened' });
    expect(await platform.browser?.openAuthorization(url)).toBe('opened');
    expect(platform.openAuthSessionAsync).not.toHaveBeenCalled();
    expect(platform.openBrowserAsync).toHaveBeenCalledWith(
      url,
      expect.objectContaining({ dismissButtonStyle: 'cancel' }),
    );
  });

  it.each(['17.4', '17.10', '26.0'])('uses HTTPS AuthSession on iOS %s', async (version) => {
    vi.stubGlobal('fetch', platform.fetch);
    vi.stubGlobal('__DEV__', false);
    platform.Version = version;
    const callbackUri = 'https://native.pinpop.example/auth/kakao/native';
    createNativeAuthPlatformRuntime({ ...config, callbackUri });
    const callback = `${callbackUri}#outcome=cancelled&return=me`;
    platform.openAuthSessionAsync.mockResolvedValue({ type: 'success', url: callback });
    expect(await platform.browser?.openAuthorization(url, 1)).toEqual({ kind: 'callback', url: callback });
    expect(platform.openAuthSessionAsync).toHaveBeenCalledWith(url, callbackUri, { preferUniversalLinks: true });
    expect(platform.openBrowserAsync).not.toHaveBeenCalled();
    platform.openAuthSessionAsync.mockResolvedValue({ type: 'cancel' });
    expect(await platform.browser?.openAuthorization(url, 2)).toBe('cancelled');
  });

  it.each(['16.4', '17.3'])('dismisses its pending fallback authentication on iOS %s', async (version) => {
    vi.stubGlobal('fetch', platform.fetch);
    vi.stubGlobal('__DEV__', false);
    platform.Version = version;
    createNativeAuthPlatformRuntime({ ...config, callbackUri: 'https://native.pinpop.example/auth/kakao/native' });
    let finish!: (result: { type: string }) => void;
    platform.openBrowserAsync.mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }));
    platform.dismissBrowser.mockImplementationOnce(async () => { finish({ type: 'dismiss' }); });
    const opening = platform.browser!.openAuthorization(url, 1);
    expect(platform.openAuthSessionAsync).not.toHaveBeenCalled();
    await platform.browser!.dismissAuthorization!(1);
    expect(await opening).toBe('cancelled');
    expect(platform.dismissBrowser).toHaveBeenCalledTimes(1);
  });

  it('does not let an old dismissal or completion close a newer authentication or policy browser', async () => {
    vi.stubGlobal('fetch', platform.fetch);
    vi.stubGlobal('__DEV__', false);
    platform.Version = '16.4';
    createNativeAuthPlatformRuntime({ ...config, callbackUri: 'https://native.pinpop.example/auth/kakao/native' });
    let finishOld!: (result: { type: string }) => void;
    let finishNew!: (result: { type: string }) => void;
    platform.openBrowserAsync
      .mockImplementationOnce(() => new Promise(resolve => { finishOld = resolve; }))
      .mockImplementationOnce(() => new Promise(resolve => { finishNew = resolve; }));
    const browser = platform.browser!;
    const old = browser.openAuthorization(url, 1);
    const next = browser.openAuthorization(url, 2);
    await browser.dismissAuthorization!(1);
    expect(platform.dismissBrowser).not.toHaveBeenCalled();
    finishOld({ type: 'dismiss' });
    await old;
    await browser.dismissAuthorization!(2);
    expect(platform.dismissBrowser).toHaveBeenCalledTimes(1);
    finishNew({ type: 'dismiss' });
    await next;

    platform.openBrowserAsync.mockImplementationOnce(() => new Promise(resolve => { finishOld = resolve; }));
    const last = browser.openAuthorization(url, 3);
    platform.openBrowserAsync.mockResolvedValueOnce({ type: 'opened' });
    await browser.openPolicy('https://pinpop.example/legal/terms/2026-08-01');
    await browser.dismissAuthorization!(3);
    expect(platform.dismissBrowser).toHaveBeenCalledTimes(1);
    finishOld({ type: 'dismiss' });
    await last;
  });

  it.each(['cancel', 'dismiss', 'opened'])('preserves Android handoff on AuthSession %s', async type => {
    vi.stubGlobal('fetch', platform.fetch);
    vi.stubGlobal('__DEV__', false);
    platform.OS = 'android';
    platform.androidLocalDemo = true;
    createNativeAuthPlatformRuntime({ ...config, apiOrigin: 'https://api.pinpop.test', webOrigin: 'https://web.pinpop.test' });
    platform.openAuthSessionAsync.mockResolvedValue({ type });
    expect(await platform.browser?.openAuthorization(url)).toBe('returned');
    const callback = config.callbackUri + '#outcome=cancelled&return=me';
    platform.openAuthSessionAsync.mockResolvedValue({ type: 'success', url: callback });
    expect(await platform.browser?.openAuthorization(url)).toEqual({ kind: 'callback', url: callback });
  });

  it('passes an owned Uint8Array to the Expo native digest function', async () => {
    vi.stubGlobal('fetch', platform.fetch);
    vi.stubGlobal('__DEV__', true);
    platform.digest.mockResolvedValue(new Uint8Array(32).buffer);
    createNativeAuthPlatformRuntime(config);

    const input = new Uint8Array([1, 2, 3]);
    await platform.crypto?.sha256(input);

    expect(platform.digest).toHaveBeenCalledWith('SHA-256', expect.any(Uint8Array));
    expect(platform.digest.mock.calls[0]?.[1]).toEqual(input);
    expect(platform.digest.mock.calls[0]?.[1]).not.toBe(input);
  });

  it('composes the course requester from the normalized origin and guarded platform fetch', () => {
    vi.stubGlobal('fetch', platform.fetch);
    vi.stubGlobal('__DEV__', true);
    createNativeAuthPlatformRuntime(config);
    expect(platform.courseRequesterDependencies).toEqual({
      apiOrigin: config.apiOrigin,
      fetch: platform.fetch,
      placeProfile: 'LEGACY_V1',
    });
    expect(platform.runtimeDependencies?.courseScheduleRequester).toBeDefined();
    platform.courseRequesterDependencies = null;
    vi.stubGlobal('fetch', vi.fn());
    expect(() => createNativeAuthPlatformRuntime(config)).toThrow();
    expect(platform.courseRequesterDependencies).toBeNull();
  });

  it('composes the walking-route requester with the approved API origin and platform fetch', () => {
    vi.stubGlobal('fetch', platform.fetch);
    vi.stubGlobal('__DEV__', true);
    createNativeAuthPlatformRuntime(config);

    expect(platform.routeRequesterDependencies).toEqual({
      apiOrigin: config.apiOrigin,
      fetch: platform.fetch,
      placeProfile: 'LEGACY_V1',
    });
    expect(platform.runtimeDependencies?.savedPlaceWalkingRouteRequester).toBeDefined();
  });
});

describe('Android root HTTPS browser', () => {
  it('uses AuthSession with exact HTTPS callback, preserves success and foreground recovery', async () => {
    platform.OS = 'android'; platform.androidLocalDemo = 'root-env-https-v1';
    vi.stubGlobal('fetch', platform.fetch); vi.stubGlobal('__DEV__', false);
    const config = { apiOrigin: 'https://dotolink.example', webOrigin: 'https://dotolink.example', callbackUri: 'https://dotolink.example/auth/kakao/native' };
    createNativeAuthPlatformRuntime(config);
    for (const type of ['cancel', 'dismiss', 'opened']) {
      platform.openAuthSessionAsync.mockResolvedValue({ type });
      expect(await platform.browser?.openAuthorization('https://kauth.kakao.com/oauth/authorize')).toBe('returned');
    }
    const callback = config.callbackUri + '#outcome=cancelled&return=me';
    platform.openAuthSessionAsync.mockResolvedValue({ type: 'success', url: callback });
    expect(await platform.browser?.openAuthorization('https://kauth.kakao.com/oauth/authorize')).toEqual({ kind: 'callback', url: callback });
    expect(platform.openAuthSessionAsync).toHaveBeenLastCalledWith('https://kauth.kakao.com/oauth/authorize', config.callbackUri);
    expect(platform.openBrowserAsync).not.toHaveBeenCalled();
    vi.unstubAllGlobals(); platform.OS = 'ios'; platform.androidLocalDemo = false;
  });
});

describe('actual Android metadata + platform vault admission',()=>{
  afterEach(()=>{platform.nativeBuild=undefined;platform.OS='ios';platform.androidLocalDemo=false;vi.unstubAllGlobals();vi.clearAllMocks();});
  const config={apiOrigin:'https://dotolink.example',webOrigin:'https://dotolink.example',callbackUri:'https://dotolink.example/auth/kakao/native'};
  const descriptor={version:2,target:'android-local-demo',platform:'android',inputProfile:'root-env-https-v1',apiOrigin:config.apiOrigin,callbackUri:config.callbackUri};
  it.each([true,false])('rejects malformed or absent metadata with zero legacy calls (development=%s)',development=>{
    platform.OS='android';vi.stubGlobal('__DEV__',development);vi.stubGlobal('fetch',platform.fetch);
    const candidates=development?[descriptor,{}]:[{}, {...descriptor,extra:true},undefined];
    for(const metadata of candidates){
      platform.nativeBuild={constants:{executionEnvironment:'bare',expoConfig:{extra:{pinpopAndroidLocalDemo:metadata}}},applicationId:'com.anonymous.xnative'};
      expect(()=>createNativeAuthPlatformRuntime(config)).toThrow('configuration is invalid');
    }
    for(const mock of [platform.secureRead,platform.secureWrite,platform.secureRemove,platform.markerRead,platform.markerWrite])expect(mock).not.toHaveBeenCalled();
  });
  it('routes real factory vault initialization exclusively to scoped ports',async()=>{
    platform.OS='android';vi.stubGlobal('__DEV__',false);vi.stubGlobal('fetch',platform.fetch);
    platform.nativeBuild={constants:{executionEnvironment:'bare',expoConfig:{extra:{pinpopAndroidLocalDemo:descriptor}}},applicationId:'com.anonymous.xnative'};
    platform.digest.mockResolvedValue(new Uint8Array(32).buffer);
    createNativeAuthPlatformRuntime(config);
    const vault=platform.runtimeDependencies!.vault as import('./auth-vault').NativeAuthVault;
    await vault.initialize();
    for(const mock of [platform.secureRead,platform.secureWrite,platform.secureRemove,platform.markerRead,platform.markerWrite])for(const [key] of mock.mock.calls)expect(key.startsWith('pinpop.android-root-https.v1.')).toBe(true);
    expect(platform.secureRead).toHaveBeenCalledOnce();expect(platform.markerWrite).toHaveBeenCalledOnce();
  });
});
