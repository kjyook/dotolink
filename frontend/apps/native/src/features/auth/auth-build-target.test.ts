import { describe, expect, it, vi } from 'vitest';

import { hasAndroidLocalDemoMetadata, isAndroidLocalDemoRuntime } from './auth-build-target';
const metadata = { version: 1, target: 'android-local-demo', platform: 'android' };
const constants = (value: unknown = metadata, executionEnvironment: unknown = 'bare') => ({ executionEnvironment, expoConfig: { extra: { pinpopAndroidLocalDemo: value } } });
describe('closed Android build metadata', () => {
  it.each(['bare', 'standalone'])('accepts embedded metadata in %s', mode => expect(hasAndroidLocalDemoMetadata(constants(metadata, mode))).toBe(true));
  it.each([null, {}, [], false, 'android-local-demo', { ...metadata, version: '1' }, { ...metadata, version: 2 }, { ...metadata, platform: 'ios' }, { ...metadata, target: 'standard' }, { ...metadata, enabled: true }])('fails closed for malformed metadata %j', value => expect(hasAndroidLocalDemoMetadata(constants(value))).toBe(false));
  it.each(['storeClient', undefined, 'unknown'])('denies Expo Go and unknown environments %s', mode => expect(hasAndroidLocalDemoMetadata({ ...constants(), executionEnvironment: mode })).toBe(false));
  it.each([undefined, null, {}, { expoConfig: null }, { expoConfig: { extra: null } }])('denies absent metadata %j', value => expect(hasAndroidLocalDemoMetadata(value)).toBe(false));
  it('never grants iOS, Web or Debug an exception', () => {
    expect(isAndroidLocalDemoRuntime('android', true, () => ({constants:{},applicationId:'com.pinpop.normal'}))).toBe(false);
    expect(isAndroidLocalDemoRuntime('ios', false)).toBe(false);
    expect(isAndroidLocalDemoRuntime('web', false)).toBe(false);
  });
});

import { resolveAndroidLocalDemoMetadata } from './auth-build-target';
const httpsConfig = { apiOrigin: 'https://dotolink.example', webOrigin: 'https://dotolink.example', callbackUri: 'https://dotolink.example/auth/kakao/native' };
const v2 = { version: 2, target: 'android-local-demo', platform: 'android', inputProfile: 'root-env-https-v1', apiOrigin: httpsConfig.apiOrigin, callbackUri: httpsConfig.callbackUri };
describe('root HTTPS metadata authority', () => {
  it('accepts only the exact v2 runtime tuple in embedded Android Release', () => {
    expect(resolveAndroidLocalDemoMetadata(constants(v2), 'android', false, httpsConfig)).toBe('root-env-https-v1');
    expect(resolveAndroidLocalDemoMetadata(constants(), 'android', false, { ...httpsConfig, callbackUri: 'pinpop-dev://auth/kakao/callback' })).toBe(true);
    expect(resolveAndroidLocalDemoMetadata(constants(v2), 'ios', false, httpsConfig)).toBe(false);
  });
  it.each([null, {}, [], { ...v2, extra: true }, { ...v2, version: 1 }, { ...v2, apiOrigin: 'https://other.test' }, { ...v2, callbackUri: httpsConfig.callbackUri + '/' }, { ...v2, inputProfile: undefined }])('rejects invalid declared metadata instead of legacy fallback: %j', metadata => {
    expect(() => resolveAndroidLocalDemoMetadata(constants(metadata), 'android', false, httpsConfig)).toThrow('configuration is invalid');
  });
  it('rejects missing demo metadata, Debug, Expo Go and tuple drift before storage access', () => {
    expect(() => resolveAndroidLocalDemoMetadata({ executionEnvironment:'bare', expoConfig:{android:{package:'com.anonymous.xnative'}} }, 'android', false, httpsConfig)).toThrow();
    expect(() => resolveAndroidLocalDemoMetadata(constants(v2), 'android', true, httpsConfig)).toThrow();
    expect(() => resolveAndroidLocalDemoMetadata(constants(v2, 'storeClient'), 'android', false, httpsConfig)).toThrow();
    for (const key of ['apiOrigin', 'webOrigin', 'callbackUri']) expect(() => resolveAndroidLocalDemoMetadata(constants(v2), 'android', false, {...httpsConfig, [key]:'https://other.test'})).toThrow();
    expect(resolveAndroidLocalDemoMetadata({}, 'android', false, httpsConfig)).toBe(false);
  });
});

describe('actual Android admission wrapper', () => {
  it.each([false])('rejects missing metadata by actual package identity (development=%s)',development=>{
    for(const constants of [null,{}, {expoConfig:null}, {executionEnvironment:'bare',expoConfig:{extra:{}}}]) {
      expect(()=>isAndroidLocalDemoRuntime('android',development,()=>({constants,applicationId:'com.anonymous.xnative'}))).toThrow('configuration is invalid');
    }
  });
  it('rejects Debug declared metadata through the actual wrapper',()=>{
    expect(()=>isAndroidLocalDemoRuntime('android',true,()=>({constants:constants(v2),applicationId:'com.anonymous.xnative'}))).toThrow();
    expect(isAndroidLocalDemoRuntime('android',true,()=>({constants:{},applicationId:'com.pinpop.normal'}))).toBe(false);
    expect(isAndroidLocalDemoRuntime('android',true,()=>({constants:{},applicationId:'com.anonymous.xnative'}))).toBe(false);
  });
});
