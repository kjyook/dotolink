import { NativeAuthConfigViolation, type NativeAuthRuntimeConfig } from './auth-config';

/** Only resolved native Release metadata can authorize the Android demo callback. */
export function hasAndroidLocalDemoMetadata(constants: unknown): boolean {
  if (typeof constants !== 'object' || constants === null) return false;
  const value = constants as { executionEnvironment?: unknown; expoConfig?: { extra?: Record<string, unknown> } };
  if (value.executionEnvironment !== 'bare' && value.executionEnvironment !== 'standalone') return false;
  const metadata = value.expoConfig?.extra?.pinpopAndroidLocalDemo;
  if (typeof metadata !== 'object' || metadata === null || Array.isArray(metadata)) return false;
  const target = metadata as Record<string, unknown>;
  return Object.keys(target).sort().join(',') === 'platform,target,version'
    && target.version === 1 && target.target === 'android-local-demo' && target.platform === 'android';
}

export function isAndroidLocalDemoRuntime(
  platform: string, development: boolean,
  readNativeBuild: () => { constants: unknown; applicationId: unknown } = () => ({
    constants: require('expo-constants').default,
    applicationId: require('expo-application').applicationId,
  }),
): AndroidLocalDemoRuntime {
  if (platform !== 'android') return false;
  const { constants, applicationId } = readNativeBuild();
  // Both entrypoints also validate the actual runtime config against this fixed tuple.
  return resolveAndroidLocalDemoMetadata(constants, platform, development, {
    apiOrigin: 'https://dotolink.example', webOrigin: 'https://dotolink.example', callbackUri: 'https://dotolink.example/auth/kakao/native',
  }, applicationId);
}

export type AndroidLocalDemoRuntime = boolean | 'root-env-https-v1';

/** Declared-but-invalid metadata must never fall back to the ordinary legacy vault. */
export function resolveAndroidLocalDemoMetadata(
  constants: unknown, platform: string, development: boolean, config: NativeAuthRuntimeConfig, applicationId?: unknown,
): AndroidLocalDemoRuntime {
  if (platform !== 'android') return false;
  const value = constants as { executionEnvironment?: unknown; expoConfig?: { android?: { package?: unknown }; extra?: Record<string, unknown> } } | null;
  const metadata = value?.expoConfig?.extra?.pinpopAndroidLocalDemo;
  if (metadata === undefined) {
    if (!development && (applicationId === 'com.anonymous.xnative' || value?.expoConfig?.android?.package === 'com.anonymous.xnative')) throw new NativeAuthConfigViolation();
    return false;
  }
  if (development || (value?.executionEnvironment !== 'bare' && value?.executionEnvironment !== 'standalone')) throw new NativeAuthConfigViolation();
  if (hasAndroidLocalDemoMetadata(constants)) return true;
  const target = metadata as Record<string, unknown> | null;
  if (typeof target !== 'object' || target === null || Array.isArray(target) ||
      Object.keys(target).sort().join(',') !== 'apiOrigin,callbackUri,inputProfile,platform,target,version' ||
      target.version !== 2 || target.target !== 'android-local-demo' || target.platform !== 'android' ||
      target.inputProfile !== 'root-env-https-v1' || target.apiOrigin !== 'https://dotolink.example' ||
      target.callbackUri !== 'https://dotolink.example/auth/kakao/native' || config.apiOrigin !== target.apiOrigin ||
      config.callbackUri !== target.callbackUri || config.webOrigin !== target.apiOrigin) throw new NativeAuthConfigViolation();
  return 'root-env-https-v1';
}
