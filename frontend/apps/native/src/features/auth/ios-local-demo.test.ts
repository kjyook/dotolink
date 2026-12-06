import { describe, expect, it } from 'vitest';
import {
  createNativeAuthAppConfig,
  isIosLocalDemoBuild,
  type NativeAuthBuildEnvironment,
} from '../../../app.config';
import { readNativeAuthRuntimeConfig, requireNativeAuthPlatformConfig } from './auth-config';
import providerSource from './auth-provider.tsx?raw';
import platformSource from './auth-platform.ts?raw';

const { localDemoBuildGuard, installLocalDemoGuard } =
  require('../../../plugins/withIosLocalDemoBuild.cjs') as {
    localDemoBuildGuard: string;
    installLocalDemoGuard(project: object): object;
  };
const { spawnSync } = (
  process as unknown as {
    getBuiltinModule(name: 'node:child_process'): {
      spawnSync(
        command: string,
        args: string[],
        options: { encoding: 'utf8'; env: Record<string, string | undefined> },
      ): {
        status: number;
        stdout: string;
        stderr: string;
      };
    };
  }
).getBuiltinModule('node:child_process');

const DEMO: NativeAuthBuildEnvironment = {
  PINPOP_NATIVE_BUILD_TARGET: 'ios-local-demo',
  EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO: '1',
  EXPO_PUBLIC_PINPOP_API_BASE_URL: 'https://api.pinpop.test',
  EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'pinpop-dev://auth/kakao/callback',
  EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN: 'https://web.pinpop.test',
  PINPOP_IOS_BUNDLE_ID: 'com.pinpop.localdemo',
  PINPOP_IOS_TEAM_ID: 'A1B2C3D4E5',
};

describe('closed iOS local demonstration Release', () => {
  it('keeps ordinary config unchanged when neither selector is supplied', () => {
    expect(isIosLocalDemoBuild({})).toBe(false);
  });

  it.each([
    { PINPOP_NATIVE_BUILD_TARGET: undefined },
    { EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO: undefined },
    { PINPOP_NATIVE_BUILD_TARGET: '' },
    { PINPOP_NATIVE_BUILD_TARGET: 'release' },
    { EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO: '0' },
    { EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO: '' },
    { EAS_BUILD: 'true' },
    { EAS_BUILD: '' },
    { EAS_BUILD_PROFILE: 'preview' },
    { EAS_BUILD_ID: 'synthetic-build' },
    { EXPO_OS: 'android' },
    { EXPO_OS: 'web' },
  ])('rejects mismatched markers, EAS and non-iOS builds: %j', (override) => {
    expect(() => isIosLocalDemoBuild({ ...DEMO, ...override })).toThrow();
  });

  it('registers the fixed callback for Release without changing iOS signing identity', () => {
    const config = createNativeAuthAppConfig(
      { name: 'native', slug: 'native', plugins: ['expo-notifications'] },
      {
        release: true,
        environment: DEMO,
      },
    );
    expect(config.platforms).toEqual(['ios']);
    expect(config.ios).toMatchObject({
      bundleIdentifier: DEMO.PINPOP_IOS_BUNDLE_ID,
      appleTeamId: DEMO.PINPOP_IOS_TEAM_ID,
      scheme: ['pinpop-dev'],
    });
    expect(config.plugins).toContain('expo-notifications');
    const mods = (
      config as { mods?: { ios?: { finalized?: unknown }; android?: { manifest?: unknown } } }
    ).mods;
    expect(mods?.ios?.finalized).toBeTypeOf('function');
    expect(mods?.android?.manifest).toBeTypeOf('function');
    expect(() =>
      createNativeAuthAppConfig(
        { name: 'native', slug: 'native' },
        {
          release: false,
          environment: DEMO,
        },
      ),
    ).toThrow();
  });

  it.each([
    { EXPO_PUBLIC_PINPOP_API_BASE_URL: 'http://127.0.0.1:8080' },
    { EXPO_PUBLIC_PINPOP_API_BASE_URL: 'https://localhost' },
    { EXPO_PUBLIC_PINPOP_API_BASE_URL: 'https://api.pinpop.test/path' },
    { EXPO_PUBLIC_PINPOP_API_BASE_URL: 'https://api.pinpop.invalid' },
    { EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN: 'http://localhost:3000' },
    { EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'pinpop-dev://auth/kakao/other' },
    { EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'https://api.pinpop.test/auth/kakao/native' },
    { EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN: 'https://api.pinpop.test' },
    { PINPOP_NATIVE_API_PUBLIC_ORIGIN: 'https://different.pinpop.test' },
    { PINPOP_WEB_PUBLIC_ORIGIN: 'https://different.pinpop.test' },
    { PINPOP_NATIVE_CALLBACK_URI: 'https://api.pinpop.test/auth/kakao/native' },
    { PINPOP_IOS_TEAM_ID: undefined },
    { PINPOP_IOS_BUNDLE_ID: 'com.anonymous.native' },
  ])('rejects unsafe or contradictory demo config: %j', (override) => {
    expect(() =>
      createNativeAuthAppConfig(
        { name: 'native', slug: 'native' },
        {
          release: true,
          environment: { ...DEMO, ...override },
        },
      ),
    ).toThrow();
  });

  it('allows the fixed callback only for marked non-debug iOS at runtime', () => {
    const config = readNativeAuthRuntimeConfig(DEMO);
    expect(() => requireNativeAuthPlatformConfig(config, 'ios', false, '1')).not.toThrow();
    for (const [platform, dev, marker] of [
      ['ios', false, undefined],
      ['ios', true, '1'],
      ['android', false, '1'],
      ['web', false, '1'],
      ['ios', false, '0'],
      ['ios', false, ''],
    ] as const) {
      expect(() => requireNativeAuthPlatformConfig(config, platform, dev, marker)).toThrow();
    }
    expect(() => requireNativeAuthPlatformConfig(config, 'ios', true)).not.toThrow();
    expect(() =>
      requireNativeAuthPlatformConfig(
        { ...config, apiOrigin: 'http://127.0.0.1:8080' },
        'ios',
        false,
        '1',
      ),
    ).toThrow();
    expect(() =>
      requireNativeAuthPlatformConfig(
        { ...config, callbackUri: 'https://api.pinpop.test/auth/kakao/native' },
        'ios',
        false,
        '1',
      ),
    ).toThrow();
  });

  it('uses the same runtime gate and statically inlined marker in both auth entrypoints', () => {
    for (const source of [providerSource, platformSource]) {
      expect(source).toMatch(
        /requireNativeAuthPlatformConfig\(\s*config,\s*Platform.OS,\s*__DEV__,\s*process.env.EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO,\s*isAndroidLocalDemoRuntime\(Platform.OS, __DEV__\),?\s*\)/,
      );
    }
  });

  const buildEnv = {
    CONFIGURATION: 'Release',
    ACTION: 'build',
    PLATFORM_NAME: 'iphoneos',
    PINPOP_NATIVE_BUILD_TARGET: 'ios-local-demo',
    EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO: '1',
    NODE_ENV: 'production',
  };
  const runGuard = (override: Record<string, string | undefined>) =>
    spawnSync('/bin/sh', ['-c', `${localDemoBuildGuard}\nprintf 'allowed'`], {
      encoding: 'utf8',
      env: { ...buildEnv, ...override },
    });

  it('permits a real local Release bundle for device and disposable simulator', () => {
    expect(runGuard({})).toMatchObject({ status: 0, stdout: 'allowed' });
    expect(runGuard({ PLATFORM_NAME: 'iphonesimulator' }).status).toBe(0);
  });

  it.each([
    { CONFIGURATION: 'Debug' },
    { ACTION: 'install' },
    { EAS_BUILD: 'true' },
    { EAS_BUILD_PROFILE: 'preview' },
    { PLATFORM_NAME: 'macosx' },
    { NODE_ENV: 'development' },
    { EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO: '0' },
    { PINPOP_NATIVE_BUILD_TARGET: 'release' },
    { PINPOP_EMBEDDED_DEV_BUNDLE: '1' },
    { EXTRA_PACKAGER_ARGS: '--dev true' },
    { SKIP_BUNDLING: '1' },
  ])('rejects an unsafe generated build even after local env overrides: %j', (override) => {
    expect(runGuard(override).status).toBe(1);
  });

  it('inserts the guard idempotently AFTER env sourcing and BEFORE the RN bundle invocation', () => {
    const invocation =
      '`"$NODE_BINARY" --print "require(\'react-native/package.json\') + \'/scripts/react-native-xcode.sh\'"`';
    const phase = {
      name: '"Bundle React Native code and images"',
      shellScript: JSON.stringify(`source .xcode.env.local\n${invocation}\n`),
    };
    const project = { hash: { project: { objects: { PBXShellScriptBuildPhase: { phase } } } } };
    installLocalDemoGuard(project);
    installLocalDemoGuard(project);
    const script = JSON.parse(phase.shellScript) as string;
    expect(script.split('# BEGIN PINPOP IOS LOCAL DEMO')).toHaveLength(2);
    expect(script.indexOf('source .xcode.env.local')).toBeLessThan(
      script.indexOf(localDemoBuildGuard),
    );
    expect(script.indexOf(localDemoBuildGuard)).toBeLessThan(script.indexOf(invocation));
    expect(localDemoBuildGuard).toContain('export ENTRY_FILE=index.ts');
  });
});

it('limits LAN artwork ATS permission to preview builds and fails closed in ordinary builds', () => {
  const base = {name:'native',slug:'native'};
  const ordinary = createNativeAuthAppConfig(base,{release:true,environment:DEMO});
  expect(ordinary.ios?.infoPlist?.NSAppTransportSecurity).toBeUndefined();
  const env = {...DEMO,EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN:'http://review-mac.local:53211',
    EXPO_PUBLIC_PINPOP_ART_PREVIEW_REGION:'busan-seomyeon-jeonpo'};
  const reviewed = createNativeAuthAppConfig(base,{release:true,environment:env});
  expect(reviewed.ios?.infoPlist?.NSAppTransportSecurity).toEqual({NSAllowsLocalNetworking:true});
  expect(reviewed.ios?.infoPlist?.NSAppTransportSecurity).not.toHaveProperty('NSAllowsArbitraryLoads');
  expect(() => createNativeAuthAppConfig(base,{release:false,environment:env})).toThrow();
  expect(() => createNativeAuthAppConfig(base,{release:true,environment:{...env,
    PINPOP_NATIVE_BUILD_TARGET:undefined,EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO:undefined}})).toThrow();
});
