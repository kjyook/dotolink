import {
  myHomeAssetConfig,
  type MyHomeAssetEnvironment,
} from './src/features/my-home/assets/delivery-config';
import type { PlaceEffectiveProfile } from '@pinpop/shared';
const { effectivePlaceProfile } =
  require('../../packages/shared/src/place-resolution/effective-profile.cjs') as typeof import('../../packages/shared/src/place-resolution/effective-profile.cjs');
import { artPreviewBuild, readArtPreview } from './src/features/map/regional-vector/art-preview';
import type { ConfigContext, ExpoConfig } from 'expo/config';
import {
  AndroidConfig,
  IOSConfig,
  withAndroidManifest,
  withDangerousMod,
  withEntitlementsPlist,
  withFinalizedMod,
  withPodfileProperties,
  withXcodeProject,
  type ConfigPlugin,
} from 'expo/config-plugins';
import englishSystemStrings from './locales/en.json';
import koreanSystemStrings from './locales/ko.json';

const { withPinPopShareIngestion } = require('./plugins/withPinPopShareIngestion.cjs') as {
  readonly withPinPopShareIngestion: ConfigPlugin<{
    readonly bundleIdentifier: string;
    readonly teamId: string;
    readonly apiOrigin: string;
    readonly qualityEnabled?: boolean;
    readonly placeProfile?: PlaceEffectiveProfile;
  }>;
};

const { withPinPopKakaoLogin } = require('./plugins/withPinPopKakaoLogin.cjs') as {
  readonly withPinPopKakaoLogin: ConfigPlugin<{ readonly androidPlay: boolean }>;
};

const { withPinPopKakaoMap } = require('./plugins/withPinPopKakaoMap.cjs') as {
  readonly withPinPopKakaoMap: ConfigPlugin;
};

const { withPinPopNaverMap } = require('./plugins/withPinPopNaverMap.cjs') as {
  readonly withPinPopNaverMap: ConfigPlugin<{ readonly enabled: boolean }>;
};

import { withNativeMapLibreLinePattern } from './plugins/maplibre-native-line-pattern';
const { withIosLocalDemoBuild } = require('./plugins/withIosLocalDemoBuild.cjs') as {
  readonly withIosLocalDemoBuild: ConfigPlugin;
};

const { withAndroidLocalDemoBuild } = require('./plugins/withAndroidLocalDemoBuild.cjs') as {
  readonly withAndroidLocalDemoBuild: ConfigPlugin<{ readonly enabled: boolean; readonly inputProfile?: string }>;
};

const { parseAndroidPlayVersionCode, withAndroidPlayUnsignedBuild } = require('./plugins/withAndroidPlayUnsignedBuild.cjs') as {
  readonly parseAndroidPlayVersionCode: (value: string | undefined) => number;
  readonly withAndroidPlayUnsignedBuild: ConfigPlugin<{ readonly enabled: boolean; readonly versionCode?: number }>;
};

const ANDROID_PLAY_UNSIGNED_TARGET = 'android-play-unsigned';
const DOTOLINK_ANDROID_PACKAGE = 'com.sm17.dotolink';
const DOTOLINK_ORIGIN = 'https://dotolink.example';
const NATIVE_AUTH_CALLBACK_PATH = '/auth/kakao/native';
const LOCAL_NATIVE_AUTH_CALLBACK_URI = 'pinpop-dev://auth/kakao/callback';
const IOS_BUNDLE_ID = /^[A-Za-z0-9][A-Za-z0-9-]*(?:\.[A-Za-z0-9][A-Za-z0-9-]*)+$/;
const ANDROID_PACKAGE = /^[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+$/;
const APPLE_TEAM_ID = /^[A-Z0-9]{10}$/;
const ANDROID_FINGERPRINT = /^(?:[0-9A-F]{2}:){31}[0-9A-F]{2}$/;
const IOS_LOCAL_NETWORK_USAGE_DESCRIPTION =
  '개발 중 Mac에서 실행 중인 PinPop 서버와 연결하기 위해 로컬 네트워크를 사용합니다.';

export interface NativeAuthBuildEnvironment extends MyHomeAssetEnvironment {
  readonly NODE_ENV?: string;
  readonly PINPOP_NATIVE_ASSOCIATION_PROFILE?: string;
  readonly EXPO_PUBLIC_PINPOP_APPLE_LOGIN_ENABLED?: string;
  readonly EXPO_PUBLIC_PINPOP_ART_SOURCE?: string;
  readonly EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN?: string;
  readonly EXPO_PUBLIC_PINPOP_ART_PREVIEW_REGION?: string;
  readonly PINPOP_NATIVE_BUILD_TARGET?: string;
  readonly PINPOP_ANDROID_LOCAL_DEMO_INPUT_PROFILE?: string;
  readonly PINPOP_ANDROID_PLAY_VERSION_CODE?: string;
  readonly EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO?: string;
  readonly EAS_BUILD?: string;
  readonly EAS_BUILD_PROFILE?: string;
  readonly EAS_BUILD_ID?: string;
  readonly EXPO_OS?: string;
  readonly EAS_BUILD_PLATFORM?: string;
  readonly EXPO_PUBLIC_PINPOP_API_BASE_URL?: string;
  readonly EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED?: string;
  readonly EXPO_PUBLIC_PINPOP_PLACE_PROFILE?: string;
  readonly EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN?: string;
  readonly EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI?: string;
  readonly EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN?: string;
  readonly PINPOP_NATIVE_API_PUBLIC_ORIGIN?: string;
  readonly PINPOP_NATIVE_LINK_PUBLIC_ORIGIN?: string;
  readonly PINPOP_NATIVE_CALLBACK_URI?: string;
  readonly PINPOP_WEB_PUBLIC_ORIGIN?: string;
  readonly PINPOP_IOS_BUNDLE_ID?: string;
  readonly PINPOP_IOS_TEAM_ID?: string;
  readonly PINPOP_ANDROID_PACKAGE?: string;
  readonly PINPOP_ANDROID_SHA256_CERT_FINGERPRINT?: string;
  readonly EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED?: string;
  readonly EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED?: string;
  readonly EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED?: string;
}

interface NativeAuthBuildIdentifiers {
  readonly iosBundleId: string;
  readonly iosTeamId: string;
  readonly androidPackage: string;
  readonly androidSha256Fingerprint: string;
}

interface NativeIosBuildIdentity {
  readonly iosBundleId: string;
  readonly iosTeamId: string;
}

interface NativeAuthEmbeddedOrigins {
  readonly apiOrigin: string;
  readonly callbackUri: string;
  readonly webOrigin: string;
}

export class NativeAuthBuildConfigViolation extends Error {
  constructor() {
    super('Native authentication build configuration is invalid');
    this.name = 'NativeAuthBuildConfigViolation';
  }
}

function failNativeAuthBuild(): never {
  throw new NativeAuthBuildConfigViolation();
}

function requiredNativeAuthBuildValue(value: string | undefined): string {
  return value === undefined || value.length === 0 ? failNativeAuthBuild() : value;
}

function nativeAuthLoopbackHostname(hostname: string): boolean {
  const normalized = hostname.toLowerCase().replace(/\.$/, '');
  return (
    normalized === 'localhost' ||
    normalized.endsWith('.localhost') ||
    /^127(?:\.\d{1,3}){3}$/.test(normalized) ||
    normalized === '[::1]'
  );
}

function normalizedBuildOrigin(
  candidate: string | undefined,
  kind: 'api' | 'link' | 'web',
): string {
  const value = requiredNativeAuthBuildValue(candidate);
  let parsed: URL;
  try {
    parsed = new URL(value);
  } catch {
    return failNativeAuthBuild();
  }
  const loopback = nativeAuthLoopbackHostname(parsed.hostname);
  if (
    parsed.origin !== value ||
    parsed.pathname !== '/' ||
    parsed.search !== '' ||
    parsed.hash !== '' ||
    parsed.username !== '' ||
    parsed.password !== '' ||
    (parsed.protocol !== 'https:' &&
      !(
        ['localhost', '127.0.0.1', '[::1]'].includes(parsed.hostname) && parsed.protocol === 'http:'
      )) ||
    (kind === 'link' && !loopback && (parsed.protocol !== 'https:' || parsed.port !== ''))
  ) {
    return failNativeAuthBuild();
  }
  return parsed.origin;
}

function resolveNativeAuthBuildCallback(
  configured: string | undefined,
  legacy: string | undefined,
): string {
  const fallback = legacy
    ? normalizedBuildOrigin(legacy, 'link') + NATIVE_AUTH_CALLBACK_PATH
    : null;
  if (!configured) return fallback ?? failNativeAuthBuild();
  if (configured !== LOCAL_NATIVE_AUTH_CALLBACK_URI) {
    if (!configured.startsWith('https://') || !configured.endsWith(NATIVE_AUTH_CALLBACK_PATH)) {
      return failNativeAuthBuild();
    }
    normalizedBuildOrigin(configured.slice(0, -NATIVE_AUTH_CALLBACK_PATH.length), 'link');
  }
  if (fallback !== null && fallback !== configured) return failNativeAuthBuild();
  return configured;
}

function readNativeAuthEmbeddedOrigins(
  environment: NativeAuthBuildEnvironment,
): NativeAuthEmbeddedOrigins {
  return {
    apiOrigin: normalizedBuildOrigin(environment.EXPO_PUBLIC_PINPOP_API_BASE_URL, 'api'),
    callbackUri: resolveNativeAuthBuildCallback(
      environment.EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI,
      environment.EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN,
    ),
    webOrigin: normalizedBuildOrigin(environment.EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN, 'web'),
  };
}

function nativeAuthPlaceholder(value: string): boolean {
  const lower = value.toLowerCase();
  return (
    lower.includes('anonymous') ||
    lower.includes('example') ||
    lower.includes('placeholder') ||
    lower.includes('.invalid') ||
    /^0(?::?0)*$/.test(lower)
  );
}

function nativeAuthLoopbackOrigin(value: string): boolean {
  return nativeAuthLoopbackHostname(new URL(value).hostname);
}

function readNativeAuthBuildIdentifiers(
  environment: NativeAuthBuildEnvironment,
): NativeAuthBuildIdentifiers {
  const identifiers = {
    iosBundleId: requiredNativeAuthBuildValue(environment.PINPOP_IOS_BUNDLE_ID),
    iosTeamId: requiredNativeAuthBuildValue(environment.PINPOP_IOS_TEAM_ID),
    androidPackage: requiredNativeAuthBuildValue(environment.PINPOP_ANDROID_PACKAGE),
    androidSha256Fingerprint: requiredNativeAuthBuildValue(
      environment.PINPOP_ANDROID_SHA256_CERT_FINGERPRINT,
    ),
  };
  if (
    !IOS_BUNDLE_ID.test(identifiers.iosBundleId) ||
    !APPLE_TEAM_ID.test(identifiers.iosTeamId) ||
    !ANDROID_PACKAGE.test(identifiers.androidPackage) ||
    !ANDROID_FINGERPRINT.test(identifiers.androidSha256Fingerprint) ||
    Object.values(identifiers).some(nativeAuthPlaceholder)
  ) {
    return failNativeAuthBuild();
  }
  return identifiers;
}

function readOptionalNativeIosBuildIdentity(
  environment: NativeAuthBuildEnvironment,
): NativeIosBuildIdentity | null {
  const bundle = environment.PINPOP_IOS_BUNDLE_ID;
  const team = environment.PINPOP_IOS_TEAM_ID;
  if ((bundle === undefined || bundle.length === 0) && (team === undefined || team.length === 0)) {
    return null;
  }
  const identity = {
    iosBundleId: requiredNativeAuthBuildValue(bundle),
    iosTeamId: requiredNativeAuthBuildValue(team),
  };
  if (
    !IOS_BUNDLE_ID.test(identity.iosBundleId) ||
    !APPLE_TEAM_ID.test(identity.iosTeamId) ||
    Object.values(identity).some(nativeAuthPlaceholder)
  ) {
    return failNativeAuthBuild();
  }
  return identity;
}

export function requireNativeAuthReleaseConfig(
  environment: NativeAuthBuildEnvironment,
): NativeAuthEmbeddedOrigins & (NativeAuthBuildIdentifiers | NativeIosBuildIdentity) {
  const runtime = readNativeAuthEmbeddedOrigins(environment);
  const iosOnly = nativeAssociationProfile(environment) === 'ios-only';
  const identifiers = iosOnly
    ? readOptionalNativeIosBuildIdentity(environment)
    : readNativeAuthBuildIdentifiers(environment);
  if (identifiers === null) return failNativeAuthBuild();
  if (iosOnly) requireIosOnlyBuildEnvironment(environment);
  if (
    Object.values(runtime).some(
      (value) =>
        nativeAuthPlaceholder(value) ||
        nativeAuthLoopbackOrigin(value) ||
        new URL(value).protocol !== 'https:',
    ) ||
    environment.PINPOP_NATIVE_API_PUBLIC_ORIGIN !== runtime.apiOrigin ||
    resolveNativeAuthBuildCallback(
      environment.PINPOP_NATIVE_CALLBACK_URI,
      environment.PINPOP_NATIVE_LINK_PUBLIC_ORIGIN,
    ) !== runtime.callbackUri ||
    environment.PINPOP_WEB_PUBLIC_ORIGIN !== runtime.webOrigin
  ) {
    return failNativeAuthBuild();
  }
  return { ...runtime, ...identifiers };
}

function nativeAssociationProfile(
  environment: NativeAuthBuildEnvironment,
): 'ios-only' | 'ios-android' {
  const value = environment.PINPOP_NATIVE_ASSOCIATION_PROFILE;
  if (value === undefined) return 'ios-android';
  if (value !== 'ios-only' && value !== 'ios-android') return failNativeAuthBuild();
  return value;
}

function requireIosOnlyBuildEnvironment(environment: NativeAuthBuildEnvironment): void {
  if (
    (environment.EXPO_OS !== undefined && environment.EXPO_OS !== 'ios') ||
    (environment.EAS_BUILD_PLATFORM !== undefined && environment.EAS_BUILD_PLATFORM !== 'ios') ||
    environment.PINPOP_NATIVE_BUILD_TARGET !== undefined ||
    environment.EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO !== undefined ||
    readArtPreview(environment) !== null
  )
    return failNativeAuthBuild();
}

const SECURE_STORE_PLUGIN = [
  'expo-secure-store',
  { configureAndroidBackup: true },
] satisfies NonNullable<ExpoConfig['plugins']>[number];

export function isIosLocalDemoBuild(environment: NativeAuthBuildEnvironment): boolean {
  const target = environment.PINPOP_NATIVE_BUILD_TARGET;
  const marker = environment.EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO;
  if (
    (target === undefined || target === 'android-local-demo' || target === ANDROID_PLAY_UNSIGNED_TARGET) &&
    marker === undefined
  )
    return false;
  if (
    target !== 'ios-local-demo' ||
    marker !== '1' ||
    environment.EAS_BUILD !== undefined ||
    environment.EAS_BUILD_PROFILE !== undefined ||
    environment.EAS_BUILD_ID !== undefined ||
    (environment.EXPO_OS !== undefined && environment.EXPO_OS !== 'ios')
  )
    return failNativeAuthBuild();
  return true;
}

export function isAndroidLocalDemoBuild(environment: NativeAuthBuildEnvironment): boolean {
  const profile = environment.PINPOP_ANDROID_LOCAL_DEMO_INPUT_PROFILE;
  if (profile !== undefined && (profile !== 'root-env-https-v1' || environment.PINPOP_NATIVE_BUILD_TARGET !== 'android-local-demo')) return failNativeAuthBuild();
  if (environment.PINPOP_NATIVE_BUILD_TARGET !== 'android-local-demo') return false;
  if (
    environment.EXPO_OS !== 'android' ||
    environment.EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO !== undefined ||
    environment.EAS_BUILD !== undefined ||
    environment.EAS_BUILD_PROFILE !== undefined ||
    environment.EAS_BUILD_ID !== undefined ||
    environment.EAS_BUILD_PLATFORM !== undefined ||
    environment.EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED === '1'
  )
    return failNativeAuthBuild();
  return true;
}

function isAndroidPlayUnsignedBuild(environment: NativeAuthBuildEnvironment): boolean {
  if (environment.PINPOP_NATIVE_BUILD_TARGET !== ANDROID_PLAY_UNSIGNED_TARGET) return false;
  if (
    environment.NODE_ENV !== 'production' ||
    environment.EXPO_OS !== 'android' ||
    nativeAssociationProfile(environment) !== 'ios-android' ||
    environment.PINPOP_ANDROID_PACKAGE !== DOTOLINK_ANDROID_PACKAGE ||
    environment.PINPOP_ANDROID_SHA256_CERT_FINGERPRINT !== undefined ||
    environment.PINPOP_ANDROID_LOCAL_DEMO_INPUT_PROFILE !== undefined ||
    environment.EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO !== undefined ||
    environment.EAS_BUILD !== undefined ||
    environment.EAS_BUILD_PROFILE !== undefined ||
    environment.EAS_BUILD_ID !== undefined ||
    environment.EAS_BUILD_PLATFORM !== undefined ||
    environment.EXPO_PUBLIC_PINPOP_APPLE_LOGIN_ENABLED === '1' ||
    environment.EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED === '1' ||
    readArtPreview(environment) !== null
  ) {
    return failNativeAuthBuild();
  }
  return true;
}

function requireAndroidPlayUnsignedOrigins(environment: NativeAuthBuildEnvironment): void {
  const runtime = readNativeAuthEmbeddedOrigins(environment);
  const callback = DOTOLINK_ORIGIN + NATIVE_AUTH_CALLBACK_PATH;
  if (
    runtime.apiOrigin !== DOTOLINK_ORIGIN ||
    runtime.webOrigin !== DOTOLINK_ORIGIN ||
    runtime.callbackUri !== callback ||
    environment.PINPOP_NATIVE_API_PUBLIC_ORIGIN !== DOTOLINK_ORIGIN ||
    environment.PINPOP_WEB_PUBLIC_ORIGIN !== DOTOLINK_ORIGIN ||
    resolveNativeAuthBuildCallback(
      environment.PINPOP_NATIVE_CALLBACK_URI,
      environment.PINPOP_NATIVE_LINK_PUBLIC_ORIGIN,
    ) !== callback
  ) {
    return failNativeAuthBuild();
  }
}

function requireLocalDemoOrigins(environment: NativeAuthBuildEnvironment) {
  const runtime = readNativeAuthEmbeddedOrigins(environment);
  if (
    (environment.PINPOP_ANDROID_LOCAL_DEMO_INPUT_PROFILE === 'root-env-https-v1'
      ? runtime.apiOrigin !== 'https://dotolink.example' || runtime.webOrigin !== 'https://dotolink.example' || runtime.callbackUri !== 'https://dotolink.example/auth/kakao/native'
      : runtime.callbackUri !== LOCAL_NATIVE_AUTH_CALLBACK_URI) ||
    [runtime.apiOrigin, runtime.webOrigin].some(
      (value) =>
        !value.startsWith('https://') ||
        nativeAuthPlaceholder(value) ||
        nativeAuthLoopbackOrigin(value),
    )
  ) {
    return failNativeAuthBuild();
  }
  if (environment.PINPOP_ANDROID_LOCAL_DEMO_INPUT_PROFILE === 'root-env-https-v1' &&
      [environment.EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN, environment.PINPOP_NATIVE_LINK_PUBLIC_ORIGIN, environment.PINPOP_NATIVE_API_PUBLIC_ORIGIN, environment.PINPOP_WEB_PUBLIC_ORIGIN].some(value => value !== undefined && value !== 'https://dotolink.example')) return failNativeAuthBuild();
  if (environment.PINPOP_ANDROID_LOCAL_DEMO_INPUT_PROFILE === 'root-env-https-v1' &&
      [environment.EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI, environment.PINPOP_NATIVE_CALLBACK_URI].some(value => value !== undefined && value !== 'https://dotolink.example/auth/kakao/native')) return failNativeAuthBuild();
  for (const [input, expected] of [
    [environment.PINPOP_NATIVE_API_PUBLIC_ORIGIN, runtime.apiOrigin],
    [environment.PINPOP_WEB_PUBLIC_ORIGIN, runtime.webOrigin],
  ]) {
    if (input !== undefined && input !== '' && input !== expected) return failNativeAuthBuild();
  }
  if (
    (environment.PINPOP_NATIVE_CALLBACK_URI || environment.PINPOP_NATIVE_LINK_PUBLIC_ORIGIN) &&
    resolveNativeAuthBuildCallback(
      environment.PINPOP_NATIVE_CALLBACK_URI,
      environment.PINPOP_NATIVE_LINK_PUBLIC_ORIGIN,
    ) !== runtime.callbackUri
  )
    return failNativeAuthBuild();
  return runtime;
}

export function createNativeAuthAppConfig(
  config: ExpoConfig,
  options: {
    readonly release: boolean;
    readonly environment: NativeAuthBuildEnvironment;
  },
): ExpoConfig {
  effectivePlaceProfile(
    options.environment.EXPO_PUBLIC_PINPOP_PLACE_PROFILE,
    options.environment.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED,
  );
  const androidPlayUnsigned = isAndroidPlayUnsignedBuild(options.environment);
  if (!androidPlayUnsigned && options.environment.PINPOP_ANDROID_PLAY_VERSION_CODE !== undefined)
    return failNativeAuthBuild();
  let androidPlayVersionCode = 1;
  if (androidPlayUnsigned) {
    try {
      androidPlayVersionCode = parseAndroidPlayVersionCode(options.environment.PINPOP_ANDROID_PLAY_VERSION_CODE);
    } catch {
      return failNativeAuthBuild();
    }
  }
  const iosOnly = nativeAssociationProfile(options.environment) === 'ios-only';
  if (iosOnly) {
    if (!options.release) return failNativeAuthBuild();
    requireIosOnlyBuildEnvironment(options.environment);
    config = withAndroidManifest({ ...config, platforms: ['ios'] }, () => failNativeAuthBuild());
  }
  const artPreview = artPreviewBuild(options.environment, options.release);
  if (artPreview)
    config = {
      ...config,
      ios: {
        ...config.ios,
        infoPlist: {
          ...config.ios?.infoPlist,
          NSLocalNetworkUsageDescription: IOS_LOCAL_NETWORK_USAGE_DESCRIPTION,
          NSAppTransportSecurity: {
            ...((config.ios?.infoPlist?.NSAppTransportSecurity ?? {}) as Record<string, unknown>),
            NSAllowsLocalNetworking: true,
          },
        },
      },
    };
  if (options.environment.EXPO_PUBLIC_PINPOP_APPLE_LOGIN_ENABLED === '1') {
    const identity = readOptionalNativeIosBuildIdentity(options.environment);
    if (identity === null || identity.iosBundleId !== 'com.sm17.dotolink')
      return failNativeAuthBuild();
    config = {
      ...config,
      ios: {
        ...config.ios,
        bundleIdentifier: identity.iosBundleId,
        appleTeamId: identity.iosTeamId,
        usesAppleSignIn: true,
        entitlements: {
          ...config.ios?.entitlements,
          'com.apple.developer.applesignin': ['Default'],
        },
      },
      plugins: [
        ...(config.plugins ?? []).filter(
          (plugin) => (Array.isArray(plugin) ? plugin[0] : plugin) !== 'expo-apple-authentication',
        ),
        'expo-apple-authentication',
      ],
    };
  }
  const existingPlugins = config.plugins ?? [];
  const plugins = existingPlugins.some((plugin) =>
    Array.isArray(plugin) ? plugin[0] === 'expo-secure-store' : plugin === 'expo-secure-store',
  )
    ? existingPlugins
    : [...existingPlugins, SECURE_STORE_PLUGIN];

  let runtime: NativeAuthEmbeddedOrigins | null = null;
  let identifiers: NativeAuthBuildIdentifiers | NativeIosBuildIdentity | null = null;
  let localIosIdentity: NativeIosBuildIdentity | null = null;
  const androidLocalDemo = isAndroidLocalDemoBuild(options.environment);
  const localDemo = isIosLocalDemoBuild(options.environment);
  const extra = { ...config.extra };
  delete extra.pinpopAndroidLocalDemo;
  config = { ...config, extra };
  if (!iosOnly) {
    config = withAndroidLocalDemoBuild(config, {
      enabled: androidLocalDemo,
      inputProfile: options.environment.PINPOP_ANDROID_LOCAL_DEMO_INPUT_PROFILE,
    });
    config = withAndroidPlayUnsignedBuild(config, {
      enabled: androidPlayUnsigned,
      versionCode: androidPlayVersionCode,
    });
  }
  if (androidPlayUnsigned) {
    if (!options.release) return failNativeAuthBuild();
    requireAndroidPlayUnsignedOrigins(options.environment);
    return {
      ...config,
      platforms: ['android'],
      plugins,
      android: {
        ...config.android,
        package: DOTOLINK_ANDROID_PACKAGE,
        versionCode: androidPlayVersionCode,
        intentFilters: [{
          action: 'VIEW',
          autoVerify: true,
          category: ['BROWSABLE', 'DEFAULT'],
          data: [{ scheme: 'https', host: 'dotolink.example', pathPrefix: NATIVE_AUTH_CALLBACK_PATH }],
        }],
      },
    };
  }
  if (androidLocalDemo) {
    if (!options.release) return failNativeAuthBuild();
    runtime = requireLocalDemoOrigins(options.environment);
    const androidPackage = options.environment.PINPOP_ANDROID_PACKAGE || config.android?.package;
    if (androidPackage !== 'com.anonymous.xnative') return failNativeAuthBuild();
    config = {
      ...config,
      platforms: ['android'],
      android: { ...config.android, package: androidPackage },
      extra: {
        ...config.extra,
        pinpopAndroidLocalDemo: options.environment.PINPOP_ANDROID_LOCAL_DEMO_INPUT_PROFILE === 'root-env-https-v1'
          ? { version: 2, target: 'android-local-demo', platform: 'android', inputProfile: 'root-env-https-v1', apiOrigin: runtime.apiOrigin, callbackUri: runtime.callbackUri }
          : { version: 1, target: 'android-local-demo', platform: 'android' },
      },
    };
  } else if (localDemo) {
    if (!options.release) return failNativeAuthBuild();
    runtime = requireLocalDemoOrigins(options.environment);
    localIosIdentity = readOptionalNativeIosBuildIdentity(options.environment);
    if (localIosIdentity === null) return failNativeAuthBuild();
    config = withIosLocalDemoBuild({ ...config, platforms: ['ios'] });
    config = withAndroidManifest(config, () => failNativeAuthBuild());
  } else if (options.release) {
    const release = requireNativeAuthReleaseConfig(options.environment);
    runtime = release;
    identifiers = release;
  } else {
    localIosIdentity = readOptionalNativeIosBuildIdentity(options.environment);
    if (options.environment.EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI) {
      resolveNativeAuthBuildCallback(
        options.environment.EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI,
        options.environment.EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN,
      );
    }
    try {
      runtime = readNativeAuthEmbeddedOrigins(options.environment);
      identifiers = readNativeAuthBuildIdentifiers(options.environment);
    } catch {
      // Local source checkout keeps placeholder static IDs and no verified-link claim.
    }
  }

  if (runtime?.callbackUri === LOCAL_NATIVE_AUTH_CALLBACK_URI) {
    if (androidLocalDemo) return { ...config, plugins };
    // Outside the Android local target the callback remains iOS-only. When an explicit identity is supplied,
    // preserve it so a physical-device build can sign the host and share extension
    // with the same App Group/Keychain team. A source checkout without credentials
    // still retains the placeholder identity below.
    const existing = config.ios?.scheme;
    const schemes =
      existing === undefined ? [] : typeof existing === 'string' ? [existing] : existing;
    return {
      ...config,
      plugins,
      ios: {
        ...config.ios,
        ...(localIosIdentity === null
          ? {}
          : {
              bundleIdentifier: localIosIdentity.iosBundleId,
              appleTeamId: localIosIdentity.iosTeamId,
            }),
        scheme: [...new Set([...schemes, 'pinpop-dev'])],
      },
    };
  }
  if (runtime === null || identifiers === null) return { ...config, plugins };
  const host = new URL(runtime.callbackUri).hostname;
  return {
    ...config,
    plugins,
    ios: {
      ...config.ios,
      bundleIdentifier: identifiers.iosBundleId,
      appleTeamId: identifiers.iosTeamId,
      associatedDomains: [`applinks:${host}`, `webcredentials:${host}`],
    },
    ...(!('androidPackage' in identifiers)
      ? {}
      : {
          android: {
            ...config.android,
            package: identifiers.androidPackage,
            intentFilters: [
              {
                action: 'VIEW',
                autoVerify: true,
                category: ['BROWSABLE', 'DEFAULT'],
                data: [{ scheme: 'https', host, pathPrefix: NATIVE_AUTH_CALLBACK_PATH }],
              },
            ],
          },
        }),
  };
}

type Utf8FileSystem = {
  readFile(path: string, encoding: 'utf8'): Promise<string>;
  writeFile(path: string, value: string, encoding: 'utf8'): Promise<void>;
};

function getNodeFileSystem(): Utf8FileSystem {
  const { getBuiltinModule } = process as unknown as {
    getBuiltinModule(name: 'node:fs'): { promises: Utf8FileSystem };
  };

  return getBuiltinModule('node:fs').promises;
}

const IOS_SHARE_EXTENSION_TARGET_NAME = 'expo-sharing-extension';
const IOS_ACTIVATION_RULE_OPENING = [
  '        <key>NSExtensionActivationRule</key>',
  '        <dict>',
  '',
].join('\n');
const IOS_ACTIVATION_RULE_CLOSING = '        </dict>';
const REQUIRED_POSITIVE_IOS_ACTIVATION_ENTRIES = [
  ['NSExtensionActivationSupportsText', '<true/>'],
  ['NSExtensionActivationSupportsWebURLWithMaxCount', '<integer>1</integer>'],
  ['NSExtensionActivationSupportsWebPageWithMaxCount', '<integer>1</integer>'],
] as const;
const REQUIRED_ZERO_IOS_ACTIVATION_KEYS = [
  'NSExtensionActivationSupportsAttachmentsWithMaxCount',
  'NSExtensionActivationSupportsFileWithMaxCount',
  'NSExtensionActivationSupportsImageWithMaxCount',
  'NSExtensionActivationSupportsMovieWithMaxCount',
] as const;

const SHARE_INTENT_PLUGIN = [
  'expo-sharing',
  {
    android: {
      enabled: true,
      singleShareMimeTypes: ['text/plain'],
      multipleShareMimeTypes: [],
    },
    ios: {
      enabled: true,
      extensionBundleIdentifier: 'com.anonymous.native.ShareExtension',
      appGroupId: 'group.com.anonymous.native',
      activationRule: {
        supportsText: true,
        supportsWebUrlWithMaxCount: 1,
        supportsWebPageWithMaxCount: 1,
        supportsAttachmentsWithMaxCount: 0,
        supportsFileWithMaxCount: 0,
        supportsImageWithMaxCount: 0,
        supportsMovieWithMaxCount: 0,
      },
    },
  },
] satisfies NonNullable<ExpoConfig['plugins']>[number];

const ANDROID_SHARE_INTENT_PLUGIN = [
  'expo-sharing',
  {
    android: {
      enabled: true,
      singleShareMimeTypes: ['text/plain'],
      multipleShareMimeTypes: [],
    },
    ios: { enabled: false },
  },
] satisfies NonNullable<ExpoConfig['plugins']>[number];

const EXTRACTION_NOTIFICATIONS_PLUGIN = [
  'expo-notifications',
  { enableBackgroundRemoteNotifications: false },
] satisfies NonNullable<ExpoConfig['plugins']>[number];

export function createNativeAppConfig(
  config: ExpoConfig,
  shareIntentFlag: string | undefined,
  asyncExtractionFlag?: string,
  androidLocalDemo = false,
): ExpoConfig {
  if (shareIntentFlag !== '1') {
    return config;
  }

  return {
    ...config,
    plugins: [
      ...(config.plugins ?? []),
      asyncExtractionFlag === '1' || androidLocalDemo
        ? ANDROID_SHARE_INTENT_PLUGIN
        : SHARE_INTENT_PLUGIN,
    ],
  };
}

export function createAsyncExtractionAppConfig(
  config: ExpoConfig,
  environment: NativeAuthBuildEnvironment,
): ExpoConfig {
  const placeProfile = effectivePlaceProfile(
    environment.EXPO_PUBLIC_PINPOP_PLACE_PROFILE,
    environment.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED,
  );
  if (environment.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED !== '1') return config;
  if (environment.EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED !== '1') {
    throw new NativeAuthBuildConfigViolation();
  }
  if (isAndroidPlayUnsignedBuild(environment)) {
    requireAndroidPlayUnsignedOrigins(environment);
    return config;
  }
  if (isAndroidLocalDemoBuild(environment)) {
    requireLocalDemoOrigins(environment);
    return config;
  }
  const iosIdentity = readOptionalNativeIosBuildIdentity(environment);
  if (iosIdentity === null) throw new NativeAuthBuildConfigViolation();
  const bundleIdentifier = iosIdentity.iosBundleId;
  const apiOrigin = normalizedBuildOrigin(environment.EXPO_PUBLIC_PINPOP_API_BASE_URL, 'api');
  if (!IOS_BUNDLE_ID.test(bundleIdentifier) || nativeAuthPlaceholder(bundleIdentifier)) {
    throw new NativeAuthBuildConfigViolation();
  }
  let configured = withPinPopShareIngestion(
    {
      ...config,
      ios: {
        ...config.ios,
        bundleIdentifier,
        appleTeamId: iosIdentity.iosTeamId,
      },
    },
    {
      bundleIdentifier,
      teamId: iosIdentity.iosTeamId,
      apiOrigin,
      qualityEnabled: environment.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true',
      placeProfile,
    },
  );
  if (environment.EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED === '1') {
    configured = {
      ...configured,
      plugins: [...(configured.plugins ?? []), EXTRACTION_NOTIFICATIONS_PLUGIN],
    };
  }
  return configured;
}

function withoutApnsEntitlement(config: ExpoConfig): ExpoConfig {
  return withEntitlementsPlist(config, (mod) => {
    delete mod.modResults['aps-environment'];
    return mod;
  });
}

function withSourceBuiltExpoModules(config: ExpoConfig): ExpoConfig {
  return withPodfileProperties(config, (mod) => {
    // Expo SDK 57's precompiled iOS frameworks can be assembled from mutually
    // incompatible patch builds and then fail at launch in dyld. Building the
    // Expo modules from this lockfile keeps every framework on one source ABI.
    mod.modResults.EXPO_USE_PRECOMPILED_MODULES = 'false';
    return mod;
  });
}

export function createIosLocalDevelopmentNetworkConfig(config: ExpoConfig): ExpoConfig {
  return {
    ...config,
    ios: {
      ...config.ios,
      infoPlist: {
        ...config.ios?.infoPlist,
        NSLocalNetworkUsageDescription: IOS_LOCAL_NETWORK_USAGE_DESCRIPTION,
      },
    },
  };
}

const IOS_SYSTEM_STRINGS = { ko: koreanSystemStrings, en: englishSystemStrings } as const;
const IOS_LOCALIZED_PERMISSION_KEYS = [
  'NSLocationWhenInUseUsageDescription',
  'NSLocalNetworkUsageDescription',
] as const;

export type IosSystemLanguage = keyof typeof IOS_SYSTEM_STRINGS;

/** 앱 이름과, 이 설정이 실제로 넣는 권한 설명만 언어별로 고른다. */
export function iosSystemLocales(
  config: ExpoConfig,
): Record<IosSystemLanguage, Record<string, string>> {
  const infoPlist = config.ios?.infoPlist ?? {};
  const keys = [
    'CFBundleDisplayName' as const,
    ...IOS_LOCALIZED_PERMISSION_KEYS.filter((key) => typeof infoPlist[key] === 'string'),
  ];
  const select = (language: IosSystemLanguage) =>
    Object.fromEntries(keys.map((key) => [key, IOS_SYSTEM_STRINGS[language][key]]));
  return { ko: select('ko'), en: select('en') };
}

/**
 * 영어 모드 플래그가 켜진 iOS prebuild에서만 앱 이름과 권한 설명을 `ko`와 `en`으로 현지화한다.
 * Expo의 `locales` 설정은 Android에도 언어별 resource 파일을 만들므로 쓰지 않고,
 * 같은 Expo 기능을 iOS Xcode project 단계에서만 부른다. Info.plist는 바꾸지 않는다.
 * 두 언어가 모두 선호 목록에 없는 기기에서 어느 언어를 보일지는 iOS가 고르며,
 * `CFBundleDevelopmentRegion`으로는 그 선택이 바뀌지 않는다.
 */
export function createIosSystemLocalizationConfig(
  config: ExpoConfig,
  englishModeFlag: string | undefined,
): ExpoConfig {
  if (englishModeFlag !== '1') return config;
  const locales = iosSystemLocales(config);
  return withXcodeProject(config, async (mod) => {
    mod.modResults = await IOSConfig.Locales.setLocalesAsync(
      { locales },
      { projectRoot: mod.modRequest.projectRoot, project: mod.modResults },
    );
    return mod;
  });
}

function finalizeNativeConfig(
  config: ExpoConfig,
  extractionPushFlag: string | undefined,
  placeProfile: PlaceEffectiveProfile,
) {
  const localNetworkConfigured = createIosLocalDevelopmentNetworkConfig(config);
  const entitlementConfigured =
    extractionPushFlag === '1'
      ? localNetworkConfigured
      : withoutApnsEntitlement(localNetworkConfigured);
  const renderer = withPinPopKakaoLogin(
    withNativeMapLibreLinePattern(withSourceBuiltExpoModules(entitlementConfigured)),
    { androidPlay: isAndroidPlayUnsignedBuild(process.env as NativeAuthBuildEnvironment) },
  );
  const mapConfigured = withPinPopNaverMap(placeProfile === 'NAVER_V1' ? renderer : withPinPopKakaoMap(renderer), {
    enabled: placeProfile === 'NAVER_V1',
  });
  return createIosSystemLocalizationConfig(
    mapConfigured,
    process.env.EXPO_PUBLIC_PINPOP_ENGLISH_MODE_ENABLED,
  );
}

function withSingleAndroidShareIntent(config: ExpoConfig): ExpoConfig {
  return withAndroidManifest(config, (config) => {
    const mainActivity = AndroidConfig.Manifest.getMainActivityOrThrow(config.modResults);

    mainActivity['intent-filter'] = mainActivity['intent-filter']?.filter((intentFilter) => {
      const attributes = intentFilter.$ as
        (typeof intentFilter.$ & { 'expo-sharing-intent-filters'?: string }) | undefined;
      const isGeneratedByExpoSharing = attributes?.['expo-sharing-intent-filters'] === 'true';
      const isMultipleShare = intentFilter.action?.some(
        (action) => action.$['android:name'] === 'android.intent.action.SEND_MULTIPLE',
      );

      return !(isGeneratedByExpoSharing && isMultipleShare);
    });

    return config;
  });
}

function countOccurrences(value: string, search: string): number {
  return value.split(search).length - 1;
}

export function materializeExplicitIosShareActivationZeros(infoPlist: string): string {
  const ruleStart = infoPlist.indexOf(IOS_ACTIVATION_RULE_OPENING);

  if (ruleStart < 0 || countOccurrences(infoPlist, IOS_ACTIVATION_RULE_OPENING) !== 1) {
    throw new Error('expected exactly one generated iOS share activation rule');
  }

  const ruleContentStart = ruleStart + IOS_ACTIVATION_RULE_OPENING.length;
  const ruleEnd = infoPlist.indexOf(IOS_ACTIVATION_RULE_CLOSING, ruleContentStart);

  if (ruleEnd < 0) {
    throw new Error('expected the generated iOS share activation rule to close');
  }

  const ruleContent = infoPlist.slice(ruleContentStart, ruleEnd);

  for (const [key, value] of REQUIRED_POSITIVE_IOS_ACTIVATION_ENTRIES) {
    const entry = `          <key>${key}</key>\n          ${value}\n`;

    if (countOccurrences(ruleContent, entry) !== 1) {
      throw new Error(`expected the generated iOS share activation value for ${key}`);
    }
  }

  const zeroEntries = REQUIRED_ZERO_IOS_ACTIVATION_KEYS.map(
    (key) => `          <key>${key}</key>\n          <integer>0</integer>\n`,
  );
  const presentZeroEntryCount = zeroEntries.filter((entry) => ruleContent.includes(entry)).length;

  if (presentZeroEntryCount === zeroEntries.length) {
    return infoPlist;
  }
  if (presentZeroEntryCount !== 0) {
    throw new Error('expected all generated iOS share zero activation values or none');
  }

  for (const key of REQUIRED_ZERO_IOS_ACTIVATION_KEYS) {
    if (ruleContent.includes(`<key>${key}</key>`)) {
      throw new Error(`expected the generated iOS share activation value for ${key} to be zero`);
    }
  }

  return `${infoPlist.slice(0, ruleEnd)}${zeroEntries.join('')}${infoPlist.slice(ruleEnd)}`;
}

function withExplicitIosShareActivationZeros(config: ExpoConfig): ExpoConfig {
  return withFinalizedMod(config, [
    'ios',
    async (config) => {
      const fileSystem = getNodeFileSystem();
      const infoPlistPath = `${config.modRequest.platformProjectRoot}/${IOS_SHARE_EXTENSION_TARGET_NAME}/Info.plist`;
      const infoPlist = await fileSystem.readFile(infoPlistPath, 'utf8');
      const updatedInfoPlist = materializeExplicitIosShareActivationZeros(infoPlist);

      if (updatedInfoPlist !== infoPlist) {
        await fileSystem.writeFile(infoPlistPath, updatedInfoPlist, 'utf8');
      }

      return config;
    },
  ]);
}

/** A local artwork exception is bound to one validated host and never reaches EAS/release. */
export function myHomeNetworkSecurityXml(host: string | null): string {
  if (host !== null && !/^(?:[a-z0-9.]+|\[::1\])$/.test(host))
    throw new NativeAuthBuildConfigViolation();
  return `<?xml version="1.0" encoding="utf-8"?>\n<network-security-config>\n  <base-config cleartextTrafficPermitted="false" />\n${host ? `  <domain-config cleartextTrafficPermitted="true"><domain includeSubdomains="false">${host.replace(/^\[|\]$/g, '')}</domain></domain-config>\n` : ''}</network-security-config>\n`;
}
export function createMyHomeAssetAppConfig(
  config: ExpoConfig,
  environment: NativeAuthBuildEnvironment,
): ExpoConfig {
  const eas = [
    environment.EAS_BUILD,
    environment.EAS_BUILD_ID,
    environment.EAS_BUILD_PROFILE,
    environment.EAS_BUILD_PLATFORM,
  ].some((value) => value !== undefined);
  const demo = isIosLocalDemoBuild(environment) || isAndroidLocalDemoBuild(environment);
  const allowLocal = !eas && (demo || environment.NODE_ENV !== 'production');
  const assets = myHomeAssetConfig(environment, allowLocal);
  if (!allowLocal && config.extra?.pinpopMyHomeLocalAssets === true)
    throw new NativeAuthBuildConfigViolation();
  const host = assets?.mode === 'local' ? new URL(assets.origin).hostname : null;
  const configured: ExpoConfig = {
    ...config,
    extra: { ...config.extra, pinpopMyHomeLocalAssets: host !== null },
    ...(host === null
      ? {}
      : {
          ios: {
            ...config.ios,
            infoPlist: {
              ...config.ios?.infoPlist,
              NSLocalNetworkUsageDescription: IOS_LOCAL_NETWORK_USAGE_DESCRIPTION,
              NSAppTransportSecurity: {
                ...(config.ios?.infoPlist?.NSAppTransportSecurity ?? {}),
                NSAllowsLocalNetworking: true,
                NSExceptionDomains: {
                  ...(config.ios?.infoPlist?.NSAppTransportSecurity?.NSExceptionDomains ?? {}),
                  [host.replace(/^\[|\]$/g, '')]: {
                    NSIncludesSubdomains: false,
                    NSExceptionAllowsInsecureHTTPLoads: true,
                  },
                },
              },
            },
          },
        }),
  };
  const manifest = withAndroidManifest(configured, (mod) => {
    const app = AndroidConfig.Manifest.getMainApplicationOrThrow(mod.modResults);
    const owned = '@xml/pinpop_my_home_assets_network_security';
    if (host !== null) {
      if (
        app.$['android:networkSecurityConfig'] &&
        app.$['android:networkSecurityConfig'] !== owned
      )
        throw new NativeAuthBuildConfigViolation();
      app.$['android:networkSecurityConfig'] = owned;
    } else if (app.$['android:networkSecurityConfig'] === owned)
      delete app.$['android:networkSecurityConfig'];
    return mod;
  });
  return withDangerousMod(manifest, [
    'android',
    async (mod) => {
      const fs = process.getBuiltinModule('node:fs').promises;
      const directory = `${mod.modRequest.platformProjectRoot}/app/src/main/res/xml`;
      const path = `${directory}/pinpop_my_home_assets_network_security.xml`;
      if (host === null) await fs.rm(path, { force: true });
      else {
        await fs.mkdir(directory, { recursive: true });
        await fs.writeFile(path, myHomeNetworkSecurityXml(host), 'utf8');
      }
      return mod;
    },
  ]);
}

export default ({ config }: ConfigContext): ExpoConfig => {
  const placeProfile = effectivePlaceProfile(
    process.env.EXPO_PUBLIC_PINPOP_PLACE_PROFILE,
    process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED,
  );
  const androidOnlyBuild = isAndroidLocalDemoBuild(process.env as NativeAuthBuildEnvironment) ||
    isAndroidPlayUnsignedBuild(process.env as NativeAuthBuildEnvironment);
  const shareIntentFlag = process.env.EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED;
  const asyncExtractionFlag = process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED;
  const extractionPushFlag = process.env.EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED;
  if (extractionPushFlag === '1' && asyncExtractionFlag !== '1') {
    throw new NativeAuthBuildConfigViolation();
  }
  const shareConfigured = createNativeAppConfig(
    config as ExpoConfig,
    shareIntentFlag,
    asyncExtractionFlag,
    androidOnlyBuild,
  );
  const authConfigured = createNativeAuthAppConfig(shareConfigured, {
    release:
      process.env.NODE_ENV === 'production' || process.env.EAS_BUILD_PROFILE === 'production',
    environment: process.env as NativeAuthBuildEnvironment,
  });
  const configured = createMyHomeAssetAppConfig(
    authConfigured,
    process.env as NativeAuthBuildEnvironment,
  );

  if (asyncExtractionFlag === '1' && shareIntentFlag !== '1')
    throw new NativeAuthBuildConfigViolation();
  if (androidOnlyBuild && placeProfile === 'NAVER_V1' && asyncExtractionFlag !== '1')
    throw new NativeAuthBuildConfigViolation();
  if (shareIntentFlag !== '1') {
    return finalizeNativeConfig(configured, extractionPushFlag, placeProfile);
  }

  const androidConfigured = withSingleAndroidShareIntent(configured);
  if (asyncExtractionFlag === '1') {
    const result = createAsyncExtractionAppConfig(
      androidConfigured,
      process.env as NativeAuthBuildEnvironment,
    );
    return finalizeNativeConfig(result, extractionPushFlag, placeProfile);
  }
  const result = androidOnlyBuild
    ? androidConfigured
    : withExplicitIosShareActivationZeros(androidConfigured);
  return finalizeNativeConfig(result, extractionPushFlag, placeProfile);
};
