import {
  nativeAuthCallbackPath,
  requireNormalizedOrigin,
  resolveNativeCallbackUri,
  localNativeAuthCallbackUri,
} from './auth-url';

const IOS_BUNDLE_ID = /^[A-Za-z0-9][A-Za-z0-9-]*(?:\.[A-Za-z0-9][A-Za-z0-9-]*)+$/;
const ANDROID_PACKAGE = /^[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+$/;
const APPLE_TEAM_ID = /^[A-Z0-9]{10}$/;
const ANDROID_FINGERPRINT = /^(?:[0-9A-F]{2}:){31}[0-9A-F]{2}$/;

export interface NativeAuthRuntimeConfig {
  readonly apiOrigin: string;
  readonly callbackUri: string;
  readonly webOrigin: string;
}

export interface NativeAuthBuildIdentifiers {
  readonly iosBundleId: string;
  readonly iosTeamId: string;
  readonly androidPackage: string;
  readonly androidSha256Fingerprint: string;
}

export interface NativeAuthBuildEnvironment {
  readonly PINPOP_NATIVE_ASSOCIATION_PROFILE?: string;
  readonly EXPO_PUBLIC_PINPOP_API_BASE_URL?: string;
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
}

export class NativeAuthConfigViolation extends Error {
  constructor() {
    super('Native authentication configuration is invalid');
    this.name = 'NativeAuthConfigViolation';
  }
}

function fail(): never {
  throw new NativeAuthConfigViolation();
}

function required(value: string | undefined): string {
  return value === undefined || value.length === 0 ? fail() : value;
}

export function readNativeAuthRuntimeConfig(
  environment: NativeAuthBuildEnvironment,
): NativeAuthRuntimeConfig {
  return {
    apiOrigin: requireNormalizedOrigin(
      required(environment.EXPO_PUBLIC_PINPOP_API_BASE_URL),
      'api',
    ),
    callbackUri: resolveNativeCallbackUri(
      environment.EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI,
      environment.EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN,
    ),
    webOrigin: requireNormalizedOrigin(
      required(environment.EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN),
      'web',
    ),
  };
}

export function requireNativeAuthPlatformConfig(
  config: NativeAuthRuntimeConfig,
  platform: string,
  development: boolean,
  localDemoMarker?: string,
  androidLocalDemo: boolean | 'root-env-https-v1' = false,
): void {
  if (androidLocalDemo) {
    if (platform !== 'android' || development !== false || localDemoMarker !== undefined || (androidLocalDemo === 'root-env-https-v1'
      ? config.apiOrigin !== 'https://dotolink.example' || config.webOrigin !== 'https://dotolink.example' || config.callbackUri !== 'https://dotolink.example/auth/kakao/native'
      : config.callbackUri !== localNativeAuthCallbackUri)) fail();
    for (const origin of [config.apiOrigin, config.webOrigin]) {
      const parsed = new URL(requireNormalizedOrigin(origin, 'api'));
      const host = parsed.hostname.toLowerCase().replace(/\.$/, '');
      if (parsed.protocol !== 'https:' || host === 'localhost' || host.endsWith('.localhost') || /^127(?:\.\d{1,3}){3}$/.test(host) || host === '[::1]') fail();
    }
    return;
  }
  const localDemo = localDemoMarker === '1';
  if (localDemoMarker !== undefined && !localDemo) fail();
  if (
    localDemo &&
    (platform !== 'ios' ||
      development !== false ||
      config.callbackUri !== localNativeAuthCallbackUri ||
      !config.apiOrigin.startsWith('https://') ||
      !config.webOrigin.startsWith('https://'))
  )
    fail();
  if (
    config.callbackUri === localNativeAuthCallbackUri &&
    (platform !== 'ios' || (!development && !localDemo))
  ) {
    fail();
  }
}

function placeholder(value: string): boolean {
  const lower = value.toLowerCase();
  return (
    lower.includes('anonymous') ||
    lower.includes('example') ||
    lower.includes('placeholder') ||
    lower.includes('.invalid') ||
    /^0(?::?0)*$/.test(lower)
  );
}

function readIdentifiers(environment: NativeAuthBuildEnvironment): NativeAuthBuildIdentifiers {
  const identifiers = {
    iosBundleId: required(environment.PINPOP_IOS_BUNDLE_ID),
    iosTeamId: required(environment.PINPOP_IOS_TEAM_ID),
    androidPackage: required(environment.PINPOP_ANDROID_PACKAGE),
    androidSha256Fingerprint: required(environment.PINPOP_ANDROID_SHA256_CERT_FINGERPRINT),
  };
  if (
    !IOS_BUNDLE_ID.test(identifiers.iosBundleId) ||
    !APPLE_TEAM_ID.test(identifiers.iosTeamId) ||
    !ANDROID_PACKAGE.test(identifiers.androidPackage) ||
    !ANDROID_FINGERPRINT.test(identifiers.androidSha256Fingerprint) ||
    Object.values(identifiers).some(placeholder)
  ) {
    return fail();
  }
  return identifiers;
}

export type NativeAssociationProfile = 'ios-only' | 'ios-android';

export function resolveNativeAssociationProfile(value: unknown = undefined): NativeAssociationProfile {
  if (value === undefined) return 'ios-android';
  if (value !== 'ios-only' && value !== 'ios-android') return fail();
  return value;
}

export type NativeIosBuildIdentifiers = Pick<NativeAuthBuildIdentifiers, 'iosBundleId' | 'iosTeamId'>;

function appleAssociationDocument(identifiers: NativeIosBuildIdentifiers): string {
  return `${JSON.stringify({
    applinks: {
      details: [
        {
          appIDs: [`${identifiers.iosTeamId}.${identifiers.iosBundleId}`],
          components: [{ '/': nativeAuthCallbackPath, comment: 'PinPop Kakao callback' }],
        },
      ],
    },
  })}\n`;
}

function androidAssociationDocument(identifiers: NativeAuthBuildIdentifiers): string {
  return `${JSON.stringify([
    {
      relation: ['delegate_permission/common.handle_all_urls'],
      target: {
        namespace: 'android_app',
        package_name: identifiers.androidPackage,
        sha256_cert_fingerprints: [identifiers.androidSha256Fingerprint],
      },
    },
  ])}\n`;
}

export interface NativeAssociationProjection {
  readonly applePath: '/.well-known/apple-app-site-association';
  readonly appleBytes: Uint8Array;
  readonly androidPath: '/.well-known/assetlinks.json';
  readonly androidBytes: Uint8Array;
}

export interface NativeIosAssociationProjection {
  readonly applePath: '/.well-known/apple-app-site-association';
  readonly appleBytes: Uint8Array;
}

export function createNativeIosAssociationProjection(
  identifiers: NativeIosBuildIdentifiers,
): NativeIosAssociationProjection {
  if (
    typeof identifiers.iosBundleId !== 'string' ||
    typeof identifiers.iosTeamId !== 'string' ||
    !IOS_BUNDLE_ID.test(identifiers.iosBundleId) ||
    !APPLE_TEAM_ID.test(identifiers.iosTeamId) ||
    [identifiers.iosBundleId, identifiers.iosTeamId].some(placeholder)
  ) return fail();
  return {
    applePath: '/.well-known/apple-app-site-association',
    appleBytes: new TextEncoder().encode(appleAssociationDocument(identifiers)),
  };
}

export function validateNativeIosAssociationProjection(
  candidate: NativeIosAssociationProjection,
  identifiers: NativeIosBuildIdentifiers,
): void {
  const expected = createNativeIosAssociationProjection(identifiers);
  if (
    Object.keys(candidate).sort().join() !== 'appleBytes,applePath' ||
    candidate.applePath !== expected.applePath ||
    !(candidate.appleBytes instanceof Uint8Array) ||
    !equalBytes(candidate.appleBytes, expected.appleBytes)
  ) return fail();
}

export function createNativeAssociationProjection(
  identifiers: NativeAuthBuildIdentifiers,
): NativeAssociationProjection {
  // Re-run the exact grammar and placeholder guard without exposing an alternate writer.
  const checked = readIdentifiers({
    PINPOP_IOS_BUNDLE_ID: identifiers.iosBundleId,
    PINPOP_IOS_TEAM_ID: identifiers.iosTeamId,
    PINPOP_ANDROID_PACKAGE: identifiers.androidPackage,
    PINPOP_ANDROID_SHA256_CERT_FINGERPRINT: identifiers.androidSha256Fingerprint,
  });
  const encoder = new TextEncoder();
  return {
    applePath: '/.well-known/apple-app-site-association',
    appleBytes: encoder.encode(appleAssociationDocument(checked)),
    androidPath: '/.well-known/assetlinks.json',
    androidBytes: encoder.encode(androidAssociationDocument(checked)),
  };
}

function equalBytes(actual: Uint8Array, expected: Uint8Array): boolean {
  return (
    actual.byteLength === expected.byteLength &&
    actual.every((byte, index) => byte === expected[index])
  );
}

export function validateNativeAssociationProjection(
  candidate: NativeAssociationProjection,
  identifiers: NativeAuthBuildIdentifiers,
): void {
  const expected = createNativeAssociationProjection(identifiers);
  if (
    candidate.applePath !== expected.applePath ||
    candidate.androidPath !== expected.androidPath ||
    !equalBytes(candidate.appleBytes, expected.appleBytes) ||
    !equalBytes(candidate.androidBytes, expected.androidBytes)
  ) {
    return fail();
  }
}

/** Public, credential-free consumers share only Native's existing origin validation. */
export function readNativePublicApiOrigin(value: string | undefined): string {
  return requireNormalizedOrigin(required(value), 'api');
}
