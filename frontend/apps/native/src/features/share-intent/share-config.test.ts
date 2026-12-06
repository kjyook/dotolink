import type { ExpoConfig } from 'expo/config';
import { describe, expect, it } from 'vitest';

import appJson from '../../../app.json';
import envExample from '../../../.env.example?raw';
import appConfigSource from '../../../app.config.ts?raw';
import asyncPluginSource from '../../../plugins/withPinPopShareIngestion.cjs?raw';
import {
  createAsyncExtractionAppConfig,
  createIosLocalDevelopmentNetworkConfig,
  createNativeAppConfig,
  materializeExplicitIosShareActivationZeros,
} from '../../../app.config';

const EXPECTED_ANDROID_SHARE_OPTIONS = {
  enabled: true,
  singleShareMimeTypes: ['text/plain'],
  multipleShareMimeTypes: [],
};

const EXPECTED_IOS_ACTIVATION_RULE = {
  supportsText: true,
  supportsWebUrlWithMaxCount: 1,
  supportsWebPageWithMaxCount: 1,
  supportsAttachmentsWithMaxCount: 0,
  supportsFileWithMaxCount: 0,
  supportsImageWithMaxCount: 0,
  supportsMovieWithMaxCount: 0,
};

const EXPECTED_IOS_SHARE_OPTIONS = {
  enabled: true,
  extensionBundleIdentifier: 'com.anonymous.native.ShareExtension',
  appGroupId: 'group.com.anonymous.native',
  activationRule: EXPECTED_IOS_ACTIVATION_RULE,
};

const EXPECTED_SHARE_PLUGIN = [
  'expo-sharing',
  {
    android: EXPECTED_ANDROID_SHARE_OPTIONS,
    ios: EXPECTED_IOS_SHARE_OPTIONS,
  },
] satisfies NonNullable<ExpoConfig['plugins']>[number];

const EXPECTED_STATIC_PLUGINS = structuredClone(appJson.expo.plugins) as NonNullable<
  ExpoConfig['plugins']
>;

const GENERATED_ACTIVATION_RULE_PLIST = `<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0">
  <dict>
    <key>NSExtension</key>
    <dict>
      <key>NSExtensionAttributes</key>
      <dict>
        <key>NSExtensionActivationRule</key>
        <dict>
          <key>NSExtensionActivationSupportsText</key>
          <true/>
          <key>NSExtensionActivationSupportsWebURLWithMaxCount</key>
          <integer>1</integer>
          <key>NSExtensionActivationSupportsWebPageWithMaxCount</key>
          <integer>1</integer>
        </dict>
      </dict>
    </dict>
  </dict>
</plist>
`;

function staticConfig(): ExpoConfig {
  return structuredClone(appJson.expo) as ExpoConfig;
}

function pluginsNamed(config: ExpoConfig, identity: string): NonNullable<ExpoConfig['plugins']> {
  return (config.plugins ?? []).filter((entry) =>
    Array.isArray(entry) ? entry[0] === identity : entry === identity,
  );
}

function shareOptions(config: ExpoConfig): Record<string, unknown> {
  const entries = pluginsNamed(config, 'expo-sharing');
  const entry = entries[0];

  if (entries.length !== 1 || !Array.isArray(entry)) {
    throw new Error('expected exactly one expo-sharing plugin tuple');
  }

  return entry[1] as Record<string, unknown>;
}

const ASYNC_ENVIRONMENT = {
  EXPO_PUBLIC_PINPOP_API_BASE_URL: 'http://127.0.0.1:19094',
  EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED: '1',
  EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED: '1',
  EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED: '0',
  PINPOP_IOS_BUNDLE_ID: 'com.pinpop.verification',
  PINPOP_IOS_TEAM_ID: 'A1B2C3D4E5',
} as const;

describe('Native Android share-intent app config (AC5 / AC9)', () => {
  it.each([undefined, '', '0', 'true', ' 1', '1 '])(
    'keeps incoming share disabled for %s',
    (flag) => {
      const config = createNativeAppConfig(staticConfig(), flag);

      expect(config.plugins).toEqual(EXPECTED_STATIC_PLUGINS);
      expect(pluginsNamed(config, 'expo-sharing')).toHaveLength(0);
    },
  );

  it('keeps the exact Android text/plain single-share half unchanged for flag 1', () => {
    const config = createNativeAppConfig(staticConfig(), '1');

    expect(config.plugins).toEqual([...EXPECTED_STATIC_PLUGINS, EXPECTED_SHARE_PLUGIN]);
    expect(pluginsNamed(config, 'expo-sharing')).toHaveLength(1);
    expect(shareOptions(config).android).toEqual(EXPECTED_ANDROID_SHARE_OPTIONS);
    expect(shareOptions(config).android).not.toHaveProperty('multipleShareMimeTypes.0');
  });

  it('preserves the local package and foreground-only location successor config', () => {
    const original = staticConfig();
    const enabled = createNativeAppConfig(original, '1');

    expect(enabled.android).toEqual(appJson.expo.android);
    expect(enabled.android?.package).toBe('com.anonymous.xnative');
    expect(enabled.android?.permissions).toEqual([
      'android.permission.ACCESS_FINE_LOCATION',
      'android.permission.ACCESS_COARSE_LOCATION',
    ]);
    expect(enabled.android?.blockedPermissions).toEqual([
      'android.permission.ACCESS_BACKGROUND_LOCATION',
    ]);
    expect(enabled.android).not.toHaveProperty('foregroundService');
    expect(enabled.ios).toEqual(appJson.expo.ios);
    expect(enabled.ios?.bundleIdentifier).toBe('com.anonymous.native');
    expect(enabled.ios?.infoPlist).toEqual({
      NSLocationWhenInUseUsageDescription:
        '현재 위치를 지도에 표시하고 선택한 저장 장소까지의 도보 경로를 계산하기 위해 사용합니다.',
    });
    expect(enabled.ios).not.toHaveProperty('UIBackgroundModes');
    expect(JSON.stringify(enabled)).not.toContain('NSLocationAlways');
  });

  it('documents the fail-closed default and the single-value build/runtime contract', () => {
    expect(envExample).toContain('EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED=0');
    expect(envExample).toContain('unless this value is exactly "1"');
    expect(envExample).toContain(
      'Config generation, the native rebuild, and Metro must use the same value.',
    );
    expect(envExample).toContain('Enable only for local development');
    expect(envExample).toContain('ordinary production stays off');
    expect(envExample).toContain('explicitly approved local-demo Release');
    expect(envExample).toContain('There is no build-profile hard gate');
  });
});

describe('Native iOS share-extension app config (AC6 / AC9)', () => {
  it.each([undefined, '', '0', 'true', ' 1', '1 '])(
    'generates no Share Extension config for %s',
    (flag) => {
      const config = createNativeAppConfig(staticConfig(), flag);

      expect(config.plugins).toEqual(EXPECTED_STATIC_PLUGINS);
      expect(pluginsNamed(config, 'expo-sharing')).toHaveLength(0);
      expect(JSON.stringify(config)).not.toContain('ShareExtension');
      expect(JSON.stringify(config)).not.toContain('group.com.anonymous.native');
    },
  );

  it('declares the exact local-development extension and App Group identity for flag 1', () => {
    const config = createNativeAppConfig(staticConfig(), '1');

    expect(shareOptions(config).ios).toEqual(EXPECTED_IOS_SHARE_OPTIONS);
    expect((shareOptions(config).ios as Record<string, unknown>).extensionBundleIdentifier).toBe(
      'com.anonymous.native.ShareExtension',
    );
    expect((shareOptions(config).ios as Record<string, unknown>).appGroupId).toBe(
      'group.com.anonymous.native',
    );
  });

  it('declares exactly the seven activation-rule fields with fail-closed attachment counts', () => {
    const config = createNativeAppConfig(staticConfig(), '1');
    const activationRule = (shareOptions(config).ios as Record<string, unknown>)
      .activationRule as Record<string, unknown>;

    expect(Object.keys(activationRule).sort()).toEqual(
      Object.keys(EXPECTED_IOS_ACTIVATION_RULE).sort(),
    );
    expect(activationRule).toEqual(EXPECTED_IOS_ACTIVATION_RULE);
    expect(activationRule.supportsAttachmentsWithMaxCount).toBe(0);
    expect(activationRule.supportsFileWithMaxCount).toBe(0);
    expect(activationRule.supportsImageWithMaxCount).toBe(0);
    expect(activationRule.supportsMovieWithMaxCount).toBe(0);
  });

  it('materializes all four explicit zero values in the generated extension Info.plist', () => {
    const materialized = materializeExplicitIosShareActivationZeros(
      GENERATED_ACTIVATION_RULE_PLIST,
    );

    expect(materialized).toContain(
      '<key>NSExtensionActivationSupportsAttachmentsWithMaxCount</key>\n' +
        '          <integer>0</integer>',
    );
    expect(materialized).toContain(
      '<key>NSExtensionActivationSupportsFileWithMaxCount</key>\n' +
        '          <integer>0</integer>',
    );
    expect(materialized).toContain(
      '<key>NSExtensionActivationSupportsImageWithMaxCount</key>\n' +
        '          <integer>0</integer>',
    );
    expect(materialized).toContain(
      '<key>NSExtensionActivationSupportsMovieWithMaxCount</key>\n' +
        '          <integer>0</integer>',
    );
    expect(materialized.match(/<key>NSExtensionActivationSupports/g)).toHaveLength(7);
    expect(materializeExplicitIosShareActivationZeros(materialized)).toBe(materialized);
  });

  it('fails closed when the generated activation rule shape drifts', () => {
    expect(() => materializeExplicitIosShareActivationZeros('<plist><dict/></plist>')).toThrow(
      'expected exactly one generated iOS share activation rule',
    );
    expect(() =>
      materializeExplicitIosShareActivationZeros(
        GENERATED_ACTIVATION_RULE_PLIST.replace('<integer>1</integer>', '<integer>2</integer>'),
      ),
    ).toThrow(
      'expected the generated iOS share activation value for ' +
        'NSExtensionActivationSupportsWebURLWithMaxCount',
    );
  });

  // The App Group entitlement on the main target is added by the `expo-sharing` plugin while
  // Expo evaluates the config, not by this function. Asserting the untouched static block here
  // keeps that ownership boundary explicit; the generated entitlement itself is verified by the
  // disposable prebuild audit in the work item Verification Plan.
  it('leaves the static ios block untouched so extension identity stays plugin-owned', () => {
    const enabled = createNativeAppConfig(staticConfig(), '1');

    expect(enabled.ios).toEqual(appJson.expo.ios);
    expect(enabled.ios?.bundleIdentifier).toBe('com.anonymous.native');
  });
});

describe('Native asynchronous extraction app config (AC13)', () => {
  it('is exact default-off and requires the share-intent capability', () => {
    const original = staticConfig();
    expect(createAsyncExtractionAppConfig(original, {})).toBe(original);
    expect(() =>
      createAsyncExtractionAppConfig(original, {
        ...ASYNC_ENVIRONMENT,
        EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED: '0',
      }),
    ).toThrow();
    expect(() =>
      createAsyncExtractionAppConfig(original, {
        ...ASYNC_ENVIRONMENT,
        PINPOP_IOS_TEAM_ID: '',
      }),
    ).toThrow();
  });

  it('replaces the legacy iOS extension with the first-party extension identity', () => {
    const configured = createNativeAppConfig(staticConfig(), '1', '1');
    const serialized = JSON.stringify(configured);

    expect(shareOptions(configured).ios).toEqual({ enabled: false });
    expect(asyncPluginSource).toContain("mod.modResults.CFBundleDisplayName = '도토링크'");
    expect(serialized).not.toContain('com.anonymous.native.ShareExtension');
    expect(asyncPluginSource).toContain("const TARGET = 'PinPopShareIngestion'");
    expect(asyncPluginSource).toContain('`${options.bundleIdentifier}.shareIngestion`');
    expect(asyncPluginSource).not.toContain('`${options.bundleIdentifier}.ShareIngestion`');
    expect(asyncPluginSource).toContain('APPLICATION_EXTENSION_API_ONLY = YES;');
    expect(asyncPluginSource).toContain('DEVELOPMENT_TEAM = ${options.teamId};');
    expect(asyncPluginSource).toContain('appExtensions: [{ targetName: TARGET');
    expect(asyncPluginSource).toContain('NSAllowsLocalNetworking');
    expect(asyncPluginSource).toContain("loopback && origin.protocol === 'http:'");
  });

  it('documents all extraction capabilities as disabled by default', () => {
    expect(envExample).toContain('EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED=0');
    expect(envExample).toContain('EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED=0');
  });

  it('builds Expo iOS modules from one lockfile ABI instead of mixed precompiled frameworks', () => {
    expect(appConfigSource).toContain("mod.modResults.EXPO_USE_PRECOMPILED_MODULES = 'false'");
  });

  it('declares why physical-device development connects to Metro over the local network', () => {
    const configured = createIosLocalDevelopmentNetworkConfig(staticConfig());

    expect(configured.ios?.infoPlist).toEqual({
      NSLocationWhenInUseUsageDescription:
        '현재 위치를 지도에 표시하고 선택한 저장 장소까지의 도보 경로를 계산하기 위해 사용합니다.',
      NSLocalNetworkUsageDescription:
        '개발 중 Mac에서 실행 중인 PinPop 서버와 연결하기 위해 로컬 네트워크를 사용합니다.',
    });
  });
});
