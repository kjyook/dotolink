import { afterEach, describe, expect, it, vi } from 'vitest';
import configure, { createNativeAuthAppConfig, createAsyncExtractionAppConfig, createNativeAppConfig, type NativeAuthBuildEnvironment } from '../../../app.config';
import { requireNativeAuthPlatformConfig } from './auth-config';

const base = { name: 'DotoLink', slug: 'native', android: { package: 'com.anonymous.xnative' }, plugins: ['@maplibre/maplibre-react-native'] as string[] };
const env: NativeAuthBuildEnvironment = {
  PINPOP_NATIVE_BUILD_TARGET: 'android-local-demo', EXPO_OS: 'android',
  EXPO_PUBLIC_PINPOP_API_BASE_URL: 'https://api.pinpop.test',
  EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN: 'https://web.pinpop.test',
  EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'pinpop-dev://auth/kakao/callback',
};
const runtime = { apiOrigin: env.EXPO_PUBLIC_PINPOP_API_BASE_URL!, webOrigin: env.EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN!, callbackUri: env.EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI! };
const build = (patch: NativeAuthBuildEnvironment = {}, release = true) => createNativeAuthAppConfig(base, { release, environment: { ...env, ...patch } });

describe('Android local Release target', () => {
  afterEach(() => vi.unstubAllEnvs());
  it('derives closed Android metadata and preserves the installed package without iOS identity', () => {
    const result = build();
    expect(result.platforms).toEqual(['android']);
    expect(result.android?.package).toBe('com.anonymous.xnative');
    expect(result.extra?.pinpopAndroidLocalDemo).toEqual({ version: 1, target: 'android-local-demo', platform: 'android' });
    expect(result.ios?.scheme).toBeUndefined();
    expect(result.ios?.bundleIdentifier).toBeUndefined();
  });
  it.each([
    { EXPO_OS: undefined }, { EXPO_OS: 'ios' }, { EXPO_OS: 'web' },
    { PINPOP_NATIVE_BUILD_TARGET: 'unknown' }, { EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO: '1' },
    { EAS_BUILD: 'true' }, { EAS_BUILD_PROFILE: '' }, { EAS_BUILD_ID: 'local' }, { EAS_BUILD_PLATFORM: 'android' },
    { PINPOP_NATIVE_ASSOCIATION_PROFILE: 'ios-only' }, { PINPOP_ANDROID_PACKAGE: 'com.pinpop.production' },
    { EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED: '1' },
    { EXPO_PUBLIC_PINPOP_API_BASE_URL: 'http://127.0.0.1:8080' }, { EXPO_PUBLIC_PINPOP_API_BASE_URL: 'https://localhost' },
    { EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN: 'https://127.0.0.1' }, { EXPO_PUBLIC_PINPOP_API_BASE_URL: 'https://api.pinpop.test/' },
    { EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'https://native.pinpop.test/auth/kakao/native' },
    { EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'pinpop-dev://auth/kakao/callback/' },
    { EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN: 'https://native.pinpop.test' },
    { PINPOP_NATIVE_API_PUBLIC_ORIGIN: 'https://different.pinpop.test' }, { PINPOP_WEB_PUBLIC_ORIGIN: 'https://different.pinpop.test' },
    { PINPOP_NATIVE_CALLBACK_URI: 'pinpop-dev://auth/kakao/wrong' },
  ])('rejects an incompatible input without echoing values: %j', patch => expect(() => build(patch)).toThrow('configuration is invalid'));
  it('rejects Debug and keeps ordinary Release placeholder rejection', () => {
    expect(() => build({}, false)).toThrow();
    expect(() => build({ PINPOP_NATIVE_BUILD_TARGET: undefined })).toThrow();
  });
  it('accepts matching server-owned duplicate inputs', () => {
    expect(() => build({ PINPOP_NATIVE_API_PUBLIC_ORIGIN: runtime.apiOrigin, PINPOP_WEB_PUBLIC_ORIGIN: runtime.webOrigin, PINPOP_NATIVE_CALLBACK_URI: runtime.callbackUri })).not.toThrow();
  });
  it('removes stale runtime metadata on a standard config', () => {
    const prior = build();
    const fresh = createNativeAuthAppConfig(prior, { release: false, environment: {} });
    expect(fresh.extra?.pinpopAndroidLocalDemo).toBeUndefined();
  });
  it('requires Android non-debug metadata authority as well as exact runtime addresses', () => {
    expect(() => requireNativeAuthPlatformConfig(runtime, 'android', false, undefined, true)).not.toThrow();
    for (const [platform, dev, marker, allowed] of [
      ['android', true, undefined, true], ['ios', false, undefined, true], ['web', false, undefined, true],
      ['android', false, '1', true], ['android', false, undefined, false],
    ] as const) expect(() => requireNativeAuthPlatformConfig(runtime, platform, dev, marker, allowed)).toThrow();
    for (const apiOrigin of ['http://127.0.0.1:8080', 'https://localhost', 'https://127.0.0.2', 'https://[::1]']) {
      expect(() => requireNativeAuthPlatformConfig({ ...runtime, apiOrigin }, 'android', false, undefined, true)).toThrow();
    }
  });
  it.each(['0', '1'])('configures Android prefill with async=%s without iOS extension or notifications', flag => {
    const environment = { ...env, EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED: '1', EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED: flag };
    const result = createAsyncExtractionAppConfig(createNativeAppConfig(build(), '1', flag, true), environment);
    expect(result.ios?.bundleIdentifier).toBeUndefined();
    expect(result.plugins).toContainEqual(['expo-sharing', { android: { enabled: true, singleShareMimeTypes: ['text/plain'], multipleShareMimeTypes: [] }, ios: { enabled: false } }]);
    expect(JSON.stringify(result.plugins)).not.toContain('expo-notifications');
  });
  it('rejects async without share or valid API', () => {
    expect(() => createAsyncExtractionAppConfig(base, { ...env, EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED: '1' })).toThrow();
    expect(() => createAsyncExtractionAppConfig(base, { ...env, EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED: '1', EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED: '1', EXPO_PUBLIC_PINPOP_API_BASE_URL: '' })).toThrow();
  });
  it.each([['NAVER_V1', '0', false], ['NAVER_V1', '1', true], [undefined, '0', true]] as const)('keeps profile producer gating (%s/%s)', (profile, asyncFlag, accepted) => {
    for (const [key, value] of Object.entries(env)) vi.stubEnv(key, value);
    vi.stubEnv('NODE_ENV', 'production');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED', '1');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED', asyncFlag);
    vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_PROFILE', profile);
    const evaluate = () => configure({ config: base } as Parameters<typeof configure>[0]);
    if (accepted) expect(evaluate).not.toThrow(); else expect(evaluate).toThrow();
  });
});

const rootEnvironment: NativeAuthBuildEnvironment = {
  ...env, PINPOP_ANDROID_LOCAL_DEMO_INPUT_PROFILE: 'root-env-https-v1',
  EXPO_PUBLIC_PINPOP_API_BASE_URL: 'https://dotolink.example', EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN: 'https://dotolink.example',
  EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN: 'https://dotolink.example', EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'https://dotolink.example/auth/kakao/native',
};
describe('same-package root HTTPS build', () => {
  it('emits a closed v2 descriptor without requiring iOS identity', () => {
    const result = build(rootEnvironment);
    expect(result.android?.package).toBe('com.anonymous.xnative');
    expect(result.extra?.pinpopAndroidLocalDemo).toEqual({ version:2, target:'android-local-demo', platform:'android', inputProfile:'root-env-https-v1', apiOrigin:'https://dotolink.example', callbackUri:'https://dotolink.example/auth/kakao/native' });
    expect(() => createAsyncExtractionAppConfig(result, {...rootEnvironment, EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED:'1', EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED:'1'})).not.toThrow();
    expect(() => requireNativeAuthPlatformConfig({apiOrigin:'https://dotolink.example',webOrigin:'https://dotolink.example',callbackUri:'https://dotolink.example/auth/kakao/native'}, 'android', false, undefined, 'root-env-https-v1')).not.toThrow();
  });
  it.each([
    {PINPOP_ANDROID_LOCAL_DEMO_INPUT_PROFILE:'unknown'}, {PINPOP_NATIVE_BUILD_TARGET:undefined},
    {EXPO_OS:'ios'}, {EXPO_PUBLIC_PINPOP_API_BASE_URL:'https://dotolink.example:444'},
    {EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN:'https://other.test'}, {EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI:'https://dotolink.example/auth/kakao/native/'},
    {EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI:'https://dotolink.example/auth/kakao/native?x=1'},
    {EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI:'https://dotolink.example/auth/kakao/native#x'},
    {EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI:'https://user@dotolink.example/auth/kakao/native'},
    {EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN:'https://other.test'}, {PINPOP_NATIVE_LINK_PUBLIC_ORIGIN:'https://other.test'},
    {PINPOP_NATIVE_CALLBACK_URI:'pinpop-dev://auth/kakao/callback'}, {PINPOP_NATIVE_CALLBACK_URI:''}, {EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI:''},
  ])('rejects profile and address drift: %j', patch => expect(() => build({...rootEnvironment,...patch})).toThrow('configuration is invalid'));
});
