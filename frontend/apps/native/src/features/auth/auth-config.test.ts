import { describe, expect, it } from 'vitest';
import type { ExpoConfig } from 'expo/config';
import { IOSConfig } from 'expo/config-plugins';

import {
  NativeAuthBuildConfigViolation,
  createNativeAuthAppConfig,
  createMyHomeAssetAppConfig,
  myHomeNetworkSecurityXml,
  requireNativeAuthReleaseConfig,
  type NativeAuthBuildEnvironment,
} from '../../../app.config';
import {
  NativeAuthConfigViolation,
  createNativeAssociationProjection,
  createNativeIosAssociationProjection,
  validateNativeIosAssociationProjection,
  resolveNativeAssociationProfile,
  readNativeAuthRuntimeConfig,
  requireNativeAuthPlatformConfig,
  validateNativeAssociationProjection,
  type NativeAuthBuildIdentifiers,
} from './auth-config';

const IDENTIFIERS: NativeAuthBuildIdentifiers = {
  iosBundleId: 'com.pinpop.native',
  iosTeamId: 'A1B2C3D4E5',
  androidPackage: 'com.pinpop.native',
  androidSha256Fingerprint: Array.from({ length: 32 }, () => 'AB').join(':'),
};

const RELEASE_ENVIRONMENT: NativeAuthBuildEnvironment = {
  EXPO_PUBLIC_PINPOP_API_BASE_URL: 'https://api.pinpop.example',
  EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN: 'https://native.pinpop.example',
  EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN: 'https://pinpop.example',
  PINPOP_NATIVE_API_PUBLIC_ORIGIN: 'https://api.pinpop.example',
  PINPOP_NATIVE_LINK_PUBLIC_ORIGIN: 'https://native.pinpop.example',
  PINPOP_WEB_PUBLIC_ORIGIN: 'https://pinpop.example',
  PINPOP_IOS_BUNDLE_ID: IDENTIFIERS.iosBundleId,
  PINPOP_IOS_TEAM_ID: IDENTIFIERS.iosTeamId,
  PINPOP_ANDROID_PACKAGE: IDENTIFIERS.androidPackage,
  PINPOP_ANDROID_SHA256_CERT_FINGERPRINT: IDENTIFIERS.androidSha256Fingerprint,
};

const {
  PINPOP_ANDROID_PACKAGE: _package,
  PINPOP_ANDROID_SHA256_CERT_FINGERPRINT: _fingerprint,
  ...IOS_ENVIRONMENT
} = { ...RELEASE_ENVIRONMENT, PINPOP_NATIVE_ASSOCIATION_PROFILE: 'ios-only' };

describe('explicit iOS-only production association', () => {
  it('preserves dual AASA bytes without Android fields and validates exact bytes', () => {
    const ios = createNativeIosAssociationProjection(IDENTIFIERS);
    expect(ios).toEqual({
      applePath: '/.well-known/apple-app-site-association',
      appleBytes: createNativeAssociationProjection(IDENTIFIERS).appleBytes,
    });
    expect(() => validateNativeIosAssociationProjection(ios, IDENTIFIERS)).not.toThrow();
    for (const candidate of [
      { ...ios, androidPath: '/.well-known/assetlinks.json' },
      { ...ios, applePath: '/wrong' },
      { ...ios, appleBytes: new TextEncoder().encode('{}\n') },
      { ...ios, appleBytes: ios.appleBytes.slice(0, -1) },
      {
        ...ios,
        appleBytes: new TextEncoder().encode(
          new TextDecoder().decode(ios.appleBytes).replace('/auth/kakao/native', '/*'),
        ),
      },
    ])
      expect(() =>
        validateNativeIosAssociationProjection(candidate as typeof ios, IDENTIFIERS),
      ).toThrow();
    for (const change of [
      { iosTeamId: 'invalid' },
      { iosTeamId: '0000000000' },
      { iosBundleId: 'com.example.native' },
      { iosBundleId: 'com.anonymous.native' },
      { iosBundleId: '*' },
    ]) {
      expect(() => createNativeIosAssociationProjection({ ...IDENTIFIERS, ...change })).toThrow();
    }
  });

  it('defaults only omission to dual and fails explicit malformed inputs even for local builds', () => {
    expect(resolveNativeAssociationProfile()).toBe('ios-android');
    expect(resolveNativeAssociationProfile('ios-only')).toBe('ios-only');
    for (const value of [null, '', ' ', 'IOS-ONLY', 1, {}, 'android']) {
      expect(() => resolveNativeAssociationProfile(value)).toThrow();
      expect(() =>
        createNativeAuthAppConfig(
          { name: 'native', slug: 'native' },
          {
            release: false,
            environment: {
              ...RELEASE_ENVIRONMENT,
              PINPOP_NATIVE_ASSOCIATION_PROFILE: value,
            } as NativeAuthBuildEnvironment,
          },
        ),
      ).toThrow();
    }
    const base = { name: 'native', slug: 'native' };
    const omitted = createNativeAuthAppConfig(base, {
      release: true,
      environment: RELEASE_ENVIRONMENT,
    });
    const explicit = createNativeAuthAppConfig(base, {
      release: true,
      environment: { ...RELEASE_ENVIRONMENT, PINPOP_NATIVE_ASSOCIATION_PROFILE: 'ios-android' },
    });
    // Generated mods are fresh closures; compare their resolved configuration separately.
    expect({ ...omitted, mods: undefined }).toEqual({ ...explicit, mods: undefined });
    expect(() =>
      requireNativeAuthReleaseConfig({
        ...IOS_ENVIRONMENT,
        PINPOP_NATIVE_ASSOCIATION_PROFILE: undefined,
      }),
    ).toThrow();
  });

  it('allows only iOS release, preserving Apple, share/keychain/APNs and exact links', async () => {
    const base: ExpoConfig = {
      name: 'native',
      slug: 'native',
      platforms: ['ios', 'android'],
      plugins: ['expo-sharing'],
      android: { package: 'com.anonymous.native' },
      ios: {
        entitlements: {
          'com.apple.security.application-groups': ['group.com.sm17.dotolink.share-ingestion'],
          'keychain-access-groups': ['A1B2C3D4E5.com.sm17.dotolink'],
          'aps-environment': 'production',
        },
      },
    };
    const config = createNativeAuthAppConfig(base, {
      release: true,
      environment: {
        ...IOS_ENVIRONMENT,
        PINPOP_IOS_BUNDLE_ID: 'com.sm17.dotolink',
        EXPO_PUBLIC_PINPOP_APPLE_LOGIN_ENABLED: '1',
      },
    });
    expect(config.platforms).toEqual(['ios']);
    expect(config.android).toEqual(base.android);
    expect(config.ios).toMatchObject({
      bundleIdentifier: 'com.sm17.dotolink',
      appleTeamId: IDENTIFIERS.iosTeamId,
      associatedDomains: ['applinks:native.pinpop.example', 'webcredentials:native.pinpop.example'],
      usesAppleSignIn: true,
      entitlements: { ...base.ios?.entitlements, 'com.apple.developer.applesignin': ['Default'] },
    });
    expect(config.plugins).toContain('expo-sharing');
    expect(config.plugins).toContain('expo-apple-authentication');
    const mods = (
      config as unknown as {
        mods: { android: { manifest: (config: unknown) => Promise<unknown> } };
      }
    ).mods;
    await expect(mods.android.manifest(config)).rejects.toThrow(NativeAuthBuildConfigViolation);
    expect(() =>
      createNativeAuthAppConfig(base, { release: false, environment: IOS_ENVIRONMENT }),
    ).toThrow();
    for (const change of [
      { EXPO_OS: 'android' },
      { EXPO_OS: 'web' },
      { EAS_BUILD_PLATFORM: 'android' },
      { PINPOP_NATIVE_BUILD_TARGET: 'ios-local-demo' },
      { EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO: '1' },
      { EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN: 'http://localhost:8000' },
      { PINPOP_IOS_TEAM_ID: '' },
      { PINPOP_WEB_PUBLIC_ORIGIN: 'https://other.pinpop.example' },
      { EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'pinpop-dev://auth/kakao/callback' },
    ])
      expect(() =>
        createNativeAuthAppConfig(base, {
          release: true,
          environment: { ...IOS_ENVIRONMENT, ...change },
        }),
      ).toThrow();
  });
});

describe('Native auth build and association config', () => {
  it('keeps normalized runtime origins byte-exact', () => {
    expect(readNativeAuthRuntimeConfig(RELEASE_ENVIRONMENT)).toEqual({
      apiOrigin: 'https://api.pinpop.example',
      callbackUri: 'https://native.pinpop.example/auth/kakao/native',
      webOrigin: 'https://pinpop.example',
    });
  });

  it('fails release for placeholder, HTTP or Backend-origin drift', () => {
    expect(() =>
      requireNativeAuthReleaseConfig({
        ...RELEASE_ENVIRONMENT,
        PINPOP_WEB_PUBLIC_ORIGIN: 'https://www.pinpop.example',
      }),
    ).toThrow(NativeAuthBuildConfigViolation);
    expect(() =>
      requireNativeAuthReleaseConfig({
        ...RELEASE_ENVIRONMENT,
        EXPO_PUBLIC_PINPOP_API_BASE_URL: 'http://127.0.0.1:8080',
        PINPOP_NATIVE_API_PUBLIC_ORIGIN: 'http://127.0.0.1:8080',
      }),
    ).toThrow(NativeAuthBuildConfigViolation);
    expect(() =>
      requireNativeAuthReleaseConfig({
        ...RELEASE_ENVIRONMENT,
        EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN: 'https://native.pinpop.invalid',
        PINPOP_NATIVE_LINK_PUBLIC_ORIGIN: 'https://native.pinpop.invalid',
      }),
    ).toThrow(NativeAuthBuildConfigViolation);
  });

  it.each([
    ['EXPO_PUBLIC_PINPOP_API_BASE_URL', 'PINPOP_NATIVE_API_PUBLIC_ORIGIN', 'https://127.0.0.1'],
    [
      'EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN',
      'PINPOP_NATIVE_LINK_PUBLIC_ORIGIN',
      'https://localhost',
    ],
    ['EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN', 'PINPOP_WEB_PUBLIC_ORIGIN', 'https://[::1]'],
  ] as const)('fails release when %s embeds a loopback origin', (runtimeKey, publicKey, origin) => {
    const environment = {
      ...RELEASE_ENVIRONMENT,
      [runtimeKey]: origin,
      [publicKey]: origin,
    };
    expect(() => requireNativeAuthReleaseConfig(environment)).toThrow(
      NativeAuthBuildConfigViolation,
    );
    expect(() =>
      createNativeAuthAppConfig({ name: 'native', slug: 'native' }, { release: true, environment }),
    ).toThrow(NativeAuthBuildConfigViolation);
  });

  it('adds exact verified HTTPS links without replacing existing plugins', () => {
    const base: ExpoConfig = {
      name: 'native',
      slug: 'native',
      plugins: ['@maplibre/maplibre-react-native'],
      ios: { supportsTablet: true },
      android: { predictiveBackGestureEnabled: false },
    };
    const configured = createNativeAuthAppConfig(base, {
      release: true,
      environment: RELEASE_ENVIRONMENT,
    });

    expect(configured.plugins).toEqual([
      '@maplibre/maplibre-react-native',
      ['expo-secure-store', { configureAndroidBackup: true }],
    ]);
    expect(configured.ios).toMatchObject({
      bundleIdentifier: IDENTIFIERS.iosBundleId,
      appleTeamId: IDENTIFIERS.iosTeamId,
      associatedDomains: ['applinks:native.pinpop.example', 'webcredentials:native.pinpop.example'],
    });
    expect(configured.android).toMatchObject({
      package: IDENTIFIERS.androidPackage,
      intentFilters: [
        {
          action: 'VIEW',
          autoVerify: true,
          category: ['BROWSABLE', 'DEFAULT'],
          data: [
            {
              scheme: 'https',
              host: 'native.pinpop.example',
              pathPrefix: '/auth/kakao/native',
            },
          ],
        },
      ],
    });
  });

  it('projects the exact one-app AASA and assetlinks bytes and rejects byte drift', () => {
    const projection = createNativeAssociationProjection(IDENTIFIERS);
    const decoder = new TextDecoder();
    expect(projection.applePath).toBe('/.well-known/apple-app-site-association');
    expect(JSON.parse(decoder.decode(projection.appleBytes))).toEqual({
      applinks: {
        details: [
          {
            appIDs: ['A1B2C3D4E5.com.pinpop.native'],
            components: [{ '/': '/auth/kakao/native', comment: 'PinPop Kakao callback' }],
          },
        ],
      },
    });
    expect(projection.androidPath).toBe('/.well-known/assetlinks.json');
    expect(JSON.parse(decoder.decode(projection.androidBytes))).toEqual([
      {
        relation: ['delegate_permission/common.handle_all_urls'],
        target: {
          namespace: 'android_app',
          package_name: 'com.pinpop.native',
          sha256_cert_fingerprints: [IDENTIFIERS.androidSha256Fingerprint],
        },
      },
    ]);
    expect(() => validateNativeAssociationProjection(projection, IDENTIFIERS)).not.toThrow();
    expect(() =>
      validateNativeAssociationProjection(
        { ...projection, appleBytes: new TextEncoder().encode('{}\n') },
        IDENTIFIERS,
      ),
    ).toThrow(NativeAuthConfigViolation);
  });
});

const LOCAL_ENVIRONMENT = {
  EXPO_PUBLIC_PINPOP_API_BASE_URL: 'http://127.0.0.1:8080',
  EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN: 'http://localhost:3000',
  EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'pinpop-dev://auth/kakao/callback',
};

describe('address-selected Native callback configuration', () => {
  it('registers only an iOS scheme without requiring association identifiers or changing bundle/share identity', () => {
    const base: ExpoConfig = {
      name: 'native',
      slug: 'native',
      ios: { bundleIdentifier: 'com.anonymous.native', scheme: 'existing' },
      android: { package: 'com.anonymous.xnative' },
      plugins: ['expo-sharing'],
    };
    const config = createNativeAuthAppConfig(base, {
      release: false,
      environment: LOCAL_ENVIRONMENT,
    });
    expect(config.ios).toEqual({ ...base.ios, scheme: ['existing', 'pinpop-dev'] });
    expect(config.android).toEqual(base.android);
    const plist = IOSConfig.Scheme.setScheme(config, {});
    expect(plist.CFBundleURLTypes?.flatMap((entry) => entry.CFBundleURLSchemes)).toContain(
      'pinpop-dev',
    );
    expect(config.scheme).toBeUndefined();
    expect(config.plugins).toContain('expo-sharing');
    const runtime = readNativeAuthRuntimeConfig(LOCAL_ENVIRONMENT);
    expect(runtime.callbackUri).toBe(LOCAL_ENVIRONMENT.EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI);
    expect(() => requireNativeAuthPlatformConfig(runtime, 'ios', true)).not.toThrow();
    for (const [platform, development] of [
      ['android', true],
      ['web', true],
      ['ios', false],
    ] as const) {
      expect(() => requireNativeAuthPlatformConfig(runtime, platform, development)).toThrow();
    }
    expect(() =>
      createNativeAuthAppConfig(base, { release: true, environment: LOCAL_ENVIRONMENT }),
    ).toThrow();
  });

  it('projects an explicitly supplied local Apple identity for physical-device signing', () => {
    const base: ExpoConfig = {
      name: 'native',
      slug: 'native',
      ios: { bundleIdentifier: 'com.anonymous.native' },
      android: { package: 'com.anonymous.xnative' },
    };
    const config = createNativeAuthAppConfig(base, {
      release: false,
      environment: {
        ...LOCAL_ENVIRONMENT,
        PINPOP_IOS_BUNDLE_ID: IDENTIFIERS.iosBundleId,
        PINPOP_IOS_TEAM_ID: IDENTIFIERS.iosTeamId,
      },
    });

    expect(config.ios).toMatchObject({
      bundleIdentifier: IDENTIFIERS.iosBundleId,
      appleTeamId: IDENTIFIERS.iosTeamId,
      scheme: ['pinpop-dev'],
    });
    expect(config.android).toEqual(base.android);
  });

  it('rejects a partial or placeholder local Apple signing identity', () => {
    const base: ExpoConfig = { name: 'native', slug: 'native' };
    for (const environment of [
      { ...LOCAL_ENVIRONMENT, PINPOP_IOS_BUNDLE_ID: IDENTIFIERS.iosBundleId },
      { ...LOCAL_ENVIRONMENT, PINPOP_IOS_TEAM_ID: IDENTIFIERS.iosTeamId },
      {
        ...LOCAL_ENVIRONMENT,
        PINPOP_IOS_BUNDLE_ID: 'com.anonymous.native',
        PINPOP_IOS_TEAM_ID: IDENTIFIERS.iosTeamId,
      },
    ]) {
      expect(() => createNativeAuthAppConfig(base, { release: false, environment })).toThrow(
        NativeAuthBuildConfigViolation,
      );
    }
  });

  it.each([undefined, ''])(
    'retains legacy fallback for %s and compares resolved full URIs on release',
    (empty) => {
      const environment = {
        ...RELEASE_ENVIRONMENT,
        EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: empty,
        PINPOP_NATIVE_CALLBACK_URI: empty,
      };
      expect(readNativeAuthRuntimeConfig(environment).callbackUri).toBe(
        'https://native.pinpop.example/auth/kakao/native',
      );
      expect(requireNativeAuthReleaseConfig(environment).callbackUri).toBe(
        'https://native.pinpop.example/auth/kakao/native',
      );
      const full = {
        ...environment,
        EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'https://native.pinpop.example/auth/kakao/native',
        PINPOP_NATIVE_CALLBACK_URI: 'https://native.pinpop.example/auth/kakao/native',
      };
      expect(() => requireNativeAuthReleaseConfig(full)).not.toThrow();
      expect(() =>
        requireNativeAuthReleaseConfig({
          ...full,
          EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN: empty,
          PINPOP_NATIVE_LINK_PUBLIC_ORIGIN: empty,
        }),
      ).not.toThrow();
      expect(() =>
        requireNativeAuthReleaseConfig({
          ...full,
          PINPOP_NATIVE_CALLBACK_URI: 'https://other.pinpop.example/auth/kakao/native',
        }),
      ).toThrow();
    },
  );

  it.each([
    'pinpop-dev://auth/kakao/callback?x=1',
    'pinpop-dev://auth:80/kakao/callback',
    'pinpop-dev://user@auth/kakao/callback',
    'pinpop-dev://other/kakao/callback',
    'pinpop-dev://auth/kakao/native',
    'other://auth/kakao/callback',
    'http://127.0.0.1:8080/auth/kakao/native',
    'https://native.pinpop.example/wrong',
    'https://native.pinpop.example/auth/kakao/native#x',
    ' ',
  ])('rejects a malformed new callback without falling back', (callback) => {
    const environment = {
      ...RELEASE_ENVIRONMENT,
      EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: callback,
    };
    expect(() => readNativeAuthRuntimeConfig(environment)).toThrow();
    expect(() =>
      createNativeAuthAppConfig(
        { name: 'native', slug: 'native' },
        { release: false, environment },
      ),
    ).toThrow();
  });

  it('rejects conflict and invalid legacy input even with a valid new callback', () => {
    for (const legacy of ['https://native.pinpop.example', 'not-an-origin']) {
      const environment = { ...LOCAL_ENVIRONMENT, EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN: legacy };
      expect(() => readNativeAuthRuntimeConfig(environment)).toThrow();
      expect(() =>
        createNativeAuthAppConfig(
          { name: 'native', slug: 'native' },
          { release: false, environment },
        ),
      ).toThrow();
    }
  });
});

describe('Apple opt-in host capability', () => {
  const config: ExpoConfig = {
    name: 'native',
    slug: 'native',
    ios: {
      entitlements: {
        'com.apple.security.application-groups': ['group.com.sm17.dotolink.share-ingestion'],
      },
    },
    android: { package: 'com.pinpop.native' },
    plugins: ['expo-font'],
  };
  const environment: NativeAuthBuildEnvironment = {
    EXPO_PUBLIC_PINPOP_APPLE_LOGIN_ENABLED: '1',
    PINPOP_IOS_BUNDLE_ID: 'com.sm17.dotolink',
    PINPOP_IOS_TEAM_ID: 'AAAAAAAAAA',
    EXPO_PUBLIC_PINPOP_API_BASE_URL: 'http://127.0.0.1:8080',
    EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN: 'http://127.0.0.1:3000',
    EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'pinpop-dev://auth/kakao/callback',
  };
  it('keeps the default disabled and adds capability only to the exact opted-in host', () => {
    const off = createNativeAuthAppConfig(config, {
      release: false,
      environment: { ...environment, EXPO_PUBLIC_PINPOP_APPLE_LOGIN_ENABLED: '0' },
    });
    expect(off.ios?.usesAppleSignIn).toBeUndefined();
    expect(off.plugins).not.toContain('expo-apple-authentication');
    const on = createNativeAuthAppConfig(config, { release: false, environment });
    expect(on.ios).toMatchObject({
      usesAppleSignIn: true,
      bundleIdentifier: 'com.sm17.dotolink',
      appleTeamId: 'AAAAAAAAAA',
      entitlements: {
        'com.apple.developer.applesignin': ['Default'],
        'com.apple.security.application-groups': ['group.com.sm17.dotolink.share-ingestion'],
      },
    });
    expect(on.plugins).toContain('expo-apple-authentication');
    expect(on.plugins).toContain('expo-font');
    expect(on.android).toEqual(config.android);
  });
  it.each([
    { PINPOP_IOS_BUNDLE_ID: 'com.pinpop.native' },
    { PINPOP_IOS_BUNDLE_ID: '' },
    { PINPOP_IOS_TEAM_ID: '' },
    { PINPOP_IOS_TEAM_ID: 'invalid' },
  ])('rejects incomplete or mismatched identity without exposing the input: %j', (change) => {
    expect(() =>
      createNativeAuthAppConfig(config, {
        release: false,
        environment: { ...environment, ...change },
      }),
    ).toThrow(NativeAuthBuildConfigViolation);
  });
});

describe('MyHome artwork build origin boundary', () => {
  const app: ExpoConfig = { name: 'PinPop', slug: 'pinpop' };
  const local = {
    EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED: '1',
    EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_MODE: 'local',
    EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_BASE_URL: 'http://10.0.2.2:8787',
  };
  it('leaves feature-off without a binding and requires pinned CDN configuration when production is enabled', () => {
    expect(
      createMyHomeAssetAppConfig(app, { NODE_ENV: 'production' }).extra?.pinpopMyHomeLocalAssets,
    ).toBe(false);
    expect(() =>
      createMyHomeAssetAppConfig(app, {
        NODE_ENV: 'production',
        EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED: '1',
      }),
    ).toThrow();
    const cdn = createMyHomeAssetAppConfig(app, {
      NODE_ENV: 'production',
      EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED: '1',
      EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_MODE: 'cdn',
      EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_BASE_URL: 'https://d123.cloudfront.net',
    });
    expect(cdn.extra?.pinpopMyHomeLocalAssets).toBe(false);
    expect(cdn.ios?.infoPlist?.NSAppTransportSecurity).toBeUndefined();
  });
  it.each(['EAS_BUILD', 'EAS_BUILD_PROFILE', 'EAS_BUILD_ID', 'EAS_BUILD_PLATFORM'] as const)(
    'rejects local artwork in EAS via %s',
    (key) => {
      expect(() =>
        createMyHomeAssetAppConfig(app, { ...local, [key]: 'enabled', NODE_ENV: 'development' }),
      ).toThrow();
    },
  );
  it('allows only one local host exception in development or explicit local-demo Release targets', () => {
    expect(() => createMyHomeAssetAppConfig(app, { ...local, NODE_ENV: 'production' })).toThrow();
    const development = createMyHomeAssetAppConfig(app, { ...local, NODE_ENV: 'development' });
    expect(development.extra?.pinpopMyHomeLocalAssets).toBe(true);
    expect(development.ios?.infoPlist?.NSAppTransportSecurity).toMatchObject({
      NSAllowsLocalNetworking: true,
      NSExceptionDomains: {
        '10.0.2.2': { NSIncludesSubdomains: false, NSExceptionAllowsInsecureHTTPLoads: true },
      },
    });
    const demo = createMyHomeAssetAppConfig(app, {
      ...local,
      NODE_ENV: 'production',
      PINPOP_NATIVE_BUILD_TARGET: 'android-local-demo',
      EXPO_OS: 'android',
    });
    expect(demo.extra?.pinpopMyHomeLocalAssets).toBe(true);
    const ios = createMyHomeAssetAppConfig(app, {
      ...local,
      NODE_ENV: 'production',
      PINPOP_NATIVE_BUILD_TARGET: 'ios-local-demo',
      EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO: '1',
      EXPO_OS: 'ios',
    });
    expect(ios.extra?.pinpopMyHomeLocalAssets).toBe(true);
    expect(myHomeNetworkSecurityXml('10.0.2.2')).toContain(
      '<base-config cleartextTrafficPermitted="false" />',
    );
    expect(myHomeNetworkSecurityXml('10.0.2.2')).toContain(
      '<domain includeSubdomains="false">10.0.2.2</domain>',
    );
    expect(myHomeNetworkSecurityXml(null)).not.toContain('cleartextTrafficPermitted="true"');
  });
  it.each([
    'http://8.8.8.8:8787',
    'http://169.254.1.2:8787',
    'http://localhost:8787/path',
    'http://localhost:8787?token=private',
    'http://user@localhost:8787',
    'https://outside.invalid',
    'https://d123.cloudfront.net/',
  ])('rejects noncanonical or unauthorized origin %s', (origin) => {
    expect(() =>
      createMyHomeAssetAppConfig(app, {
        ...local,
        NODE_ENV: 'development',
        EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_BASE_URL: origin,
      }),
    ).toThrow();
  });
  it('rejects stale local-demo configuration entering a production/EAS build', () => {
    const stale = { ...app, extra: { pinpopMyHomeLocalAssets: true } };
    expect(() => createMyHomeAssetAppConfig(stale, { NODE_ENV: 'production' })).toThrow();
  });
});


describe('painted map delivery build mode', () => {
  const app: ExpoConfig={name:'native',slug:'native'};
  const local: NativeAuthBuildEnvironment={
    ...RELEASE_ENVIRONMENT, PINPOP_NATIVE_BUILD_TARGET:'ios-local-demo',
    EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO:'1', EXPO_OS:'ios',
    EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI:'pinpop-dev://auth/kakao/callback',
    EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN:undefined, PINPOP_NATIVE_LINK_PUBLIC_ORIGIN:undefined,
    EXPO_PUBLIC_PINPOP_ART_SOURCE:'local',
    EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN:'http://review-mac.local:8788',
    EXPO_PUBLIC_PINPOP_ART_PREVIEW_REGION:'seoul-city',
  };
  it('adds local networking only for the selected local map source', () => {
    const enabled=createNativeAuthAppConfig(app,{release:true,environment:local});
    expect(enabled.ios?.infoPlist?.NSAppTransportSecurity).toMatchObject({NSAllowsLocalNetworking:true});
    expect(enabled.ios?.infoPlist?.NSAppTransportSecurity).not.toHaveProperty('NSAllowsArbitraryLoads');
    const cdn=createNativeAuthAppConfig(app,{release:true,environment:{...local,EXPO_PUBLIC_PINPOP_ART_SOURCE:'cdn'}});
    expect(cdn.ios?.infoPlist?.NSAppTransportSecurity).toBeUndefined();
    expect(cdn.ios?.bundleIdentifier).toBe(enabled.ios?.bundleIdentifier);
  });
  it('ignores dormant preview inputs in explicit production CDN mode and rejects local there', () => {
    const env={...IOS_ENVIRONMENT,EXPO_PUBLIC_PINPOP_ART_SOURCE:'cdn',EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN:'http://review-mac.local:8788',EXPO_PUBLIC_PINPOP_ART_PREVIEW_REGION:'seoul-city'};
    expect(createNativeAuthAppConfig(app,{release:true,environment:env}).ios?.infoPlist?.NSAppTransportSecurity).toBeUndefined();
    expect(()=>createNativeAuthAppConfig(app,{release:true,environment:{...env,EXPO_PUBLIC_PINPOP_ART_SOURCE:'local'}})).toThrow();
    expect(()=>createNativeAuthAppConfig(app,{release:false,environment:local})).toThrow();
    expect(()=>createNativeAuthAppConfig(app,{release:true,environment:{...local,EAS_BUILD:'1'}})).toThrow();
  });
});

describe('combined painted map and MyHome source selection', () => {
  it.each([
    ['local', 'local'], ['local', 'cdn'], ['cdn', 'local'], ['cdn', 'cdn'],
  ] as const)('composes map %s and MyHome %s in the same iOS local-demo Release', (map, home) => {
    const environment: NativeAuthBuildEnvironment = {
      ...RELEASE_ENVIRONMENT,
      NODE_ENV: 'production', EXPO_OS: 'ios',
      PINPOP_NATIVE_BUILD_TARGET: 'ios-local-demo', EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO: '1',
      EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'pinpop-dev://auth/kakao/callback',
      EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN: undefined, PINPOP_NATIVE_LINK_PUBLIC_ORIGIN: undefined,
      EXPO_PUBLIC_PINPOP_ART_SOURCE: map,
      EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN: 'http://review-mac.local:8788',
      EXPO_PUBLIC_PINPOP_ART_PREVIEW_REGION: 'seoul-city',
      EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED: '1',
      EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_MODE: home,
      EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_BASE_URL: home === 'local'
        ? 'http://192.168.1.20:8787' : 'https://d123.cloudfront.net',
    };
    const auth = createNativeAuthAppConfig({ name: 'native', slug: 'native' }, { release: true, environment });
    const combined = createMyHomeAssetAppConfig(auth, environment);
    expect(combined.ios?.bundleIdentifier).toBe(IDENTIFIERS.iosBundleId);
    expect(combined.ios?.appleTeamId).toBe(IDENTIFIERS.iosTeamId);
    expect(combined.ios?.scheme).toEqual(auth.ios?.scheme);
    expect(combined.extra?.pinpopMyHomeLocalAssets).toBe(home === 'local');
    const ats = combined.ios?.infoPlist?.NSAppTransportSecurity;
    if (map === 'cdn' && home === 'cdn') expect(ats).toBeUndefined();
    else {
      expect(ats?.NSAllowsLocalNetworking).toBe(true);
      expect(ats).not.toHaveProperty('NSAllowsArbitraryLoads');
      expect(Object.keys(ats?.NSExceptionDomains ?? {})).toEqual(home === 'local' ? ['192.168.1.20'] : []);
    }
  });
});

describe('Android Play unsigned versioned upload', () => {
  const production = 'https://dotolink.example';
  const callback = production + '/auth/kakao/native';
  const environment: NativeAuthBuildEnvironment = {
    PINPOP_NATIVE_BUILD_TARGET: 'android-play-unsigned',
    PINPOP_ANDROID_PACKAGE: 'com.sm17.dotolink',
    NODE_ENV: 'production',
    EXPO_OS: 'android',
    EXPO_PUBLIC_PINPOP_API_BASE_URL: production,
    EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN: production,
    EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: callback,
    PINPOP_NATIVE_API_PUBLIC_ORIGIN: production,
    PINPOP_WEB_PUBLIC_ORIGIN: production,
    PINPOP_NATIVE_CALLBACK_URI: callback,
  };
  const app = { name: 'DotoLink', slug: 'dotolink' };

  it('sets the official Android package and HTTPS filter without an App Signing certificate', () => {
    const result = createNativeAuthAppConfig(app, { environment, release: true });
    expect(result.platforms).toEqual(['android']);
    expect(result.android).toMatchObject({
      package: 'com.sm17.dotolink',
      versionCode: 1,
      intentFilters: [{
        action: 'VIEW',
        autoVerify: true,
        category: ['BROWSABLE', 'DEFAULT'],
        data: [{ scheme: 'https', host: 'dotolink.example', pathPrefix: '/auth/kakao/native' }],
      }],
    });
    expect(() => requireNativeAuthReleaseConfig(environment)).toThrow(NativeAuthBuildConfigViolation);
  });

  it.each(['1', '2', '2100000000'])('binds canonical requested versionCode %s to Android config', version => {
    const result = createNativeAuthAppConfig(app, {
      environment: { ...environment, PINPOP_ANDROID_PLAY_VERSION_CODE: version }, release: true,
    });
    expect(result.android?.versionCode).toBe(Number(version));
  });

  it.each(['', '0', '-1', '+2', '2.0', '2e0', '02', ' 2', '2 ', '2\n',
    '2100000001', '999999999999999999999'])('rejects invalid Play versionCode %j', version => {
    expect(() => createNativeAuthAppConfig(app, {
      environment: { ...environment, PINPOP_ANDROID_PLAY_VERSION_CODE: version }, release: true,
    })).toThrow(NativeAuthBuildConfigViolation);
  });

  it.each([undefined, 'ios-local-demo', 'android-local-demo'])('rejects the Play version input for target %s', target => {
    expect(() => createNativeAuthAppConfig(app, {
      environment: { ...RELEASE_ENVIRONMENT, PINPOP_NATIVE_BUILD_TARGET: target, PINPOP_ANDROID_PLAY_VERSION_CODE: '2' },
      release: true,
    })).toThrow(NativeAuthBuildConfigViolation);
  });

  it('rejects the Play version input in the iOS-only profile', () => {
    expect(() => createNativeAuthAppConfig(app, {
      environment: { ...IOS_ENVIRONMENT, PINPOP_ANDROID_PLAY_VERSION_CODE: '2' }, release: true,
    })).toThrow(NativeAuthBuildConfigViolation);
  });

  it.each([
    { EXPO_OS: 'ios' },
    { NODE_ENV: 'development' },
    { EAS_BUILD: 'true' },
    { PINPOP_NATIVE_ASSOCIATION_PROFILE: 'ios-only' },
    { PINPOP_ANDROID_PACKAGE: 'com.pinpop.another' },
    { PINPOP_ANDROID_SHA256_CERT_FINGERPRINT: IDENTIFIERS.androidSha256Fingerprint },
    { PINPOP_ANDROID_LOCAL_DEMO_INPUT_PROFILE: 'root-env-https-v1' },
    { EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'https://pinpop.example/auth/kakao/native' },
    { EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED: '1' },
  ])('rejects mixed release inputs %o', overrides => {
    expect(() => createNativeAuthAppConfig(app, {
      environment: { ...environment, ...overrides },
      release: true,
    })).toThrow(NativeAuthBuildConfigViolation);
  });
});
