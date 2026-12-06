import assert from 'node:assert/strict';
import { test } from 'node:test';
import { resolve } from 'node:path';
import { assertArm64LibraryAlignment, assertKakaoLoginManifest, buildAndroidPlayUnsigned, playUnsignedArguments, playUnsignedEnvironment } from './build-android-play-unsigned.mjs';

const rootSettings = [
  'EXPO_PUBLIC_PINPOP_API_BASE_URL=https://dotolink.example',
  'EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN=https://dotolink.example',
  'EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI=https://dotolink.example/auth/kakao/native',
].join('\n');

test('keeps three-argument compatibility and resolves only the three paths', () => {
  const paths = ['synthetic.env', 'output.aab', 'bundletool.jar'];
  for (const version of [undefined, '1', '2', '2100000000']) {
    const args = version === undefined ? paths : [...paths, version];
    assert.deepEqual(playUnsignedArguments(args), {
      dotenv: resolve(paths[0]), destination: resolve(paths[1]), tool: resolve(paths[2]),
      versionCode: version ?? '1',
    });
  }
});

test('rejects invalid argv before attempting to read the root file or launch children', () => {
  const paths = ['/missing/root.env', '/missing/output.aab', '/missing/bundletool.jar'];
  for (const version of ['', '0', '-1', '+2', '2.0', '2e0', '02', ' 2', '2 ', '2\n',
    '2100000001', '999999999999999999999', undefined]) {
    assert.throws(() => buildAndroidPlayUnsigned([...paths, version], {}), /versionCode/);
  }
  for (const args of [[], paths.slice(0, 2), [...paths, '2', 'extra']]) {
    assert.throws(() => buildAndroidPlayUnsigned(args, {}), /Usage:/);
  }
});

test('projects the selected version and rejects root or ambient conflicts', () => {
  assert.equal(playUnsignedEnvironment(rootSettings, {}).PINPOP_ANDROID_PLAY_VERSION_CODE, '1');
  for (const version of ['1', '2', '2100000000']) {
    const root = rootSettings + '\nPINPOP_ANDROID_PLAY_VERSION_CODE=' + version;
    assert.equal(playUnsignedEnvironment(root, { PINPOP_ANDROID_PLAY_VERSION_CODE: version }, version)
      .PINPOP_ANDROID_PLAY_VERSION_CODE, version);
  }
  assert.throws(() => playUnsignedEnvironment(rootSettings + '\nPINPOP_ANDROID_PLAY_VERSION_CODE=1', {}, '2'), /Conflicting/);
  assert.throws(() => playUnsignedEnvironment(rootSettings, { PINPOP_ANDROID_PLAY_VERSION_CODE: '2' }), /Conflicting/);
  for (const value of ['', '02', '2e0', '2100000001']) {
    assert.throws(() => playUnsignedEnvironment(rootSettings, { PINPOP_ANDROID_PLAY_VERSION_CODE: value }, '2'), /versionCode/);
    assert.throws(() => playUnsignedEnvironment(rootSettings + '\nPINPOP_ANDROID_PLAY_VERSION_CODE="' + value + '"', {}, '2'), /versionCode/);
  }
});

test('projects only client settings and requires the production origins', () => {
  const root = [
    'EXPO_PUBLIC_PINPOP_API_BASE_URL=https://dotolink.example',
    'EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN=https://dotolink.example',
    'EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI=https://dotolink.example/auth/kakao/native',
    'EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED=1',
    'EXPO_PUBLIC_PINPOP_COMMUNITY_ENABLED=1',
    'EXPO_PUBLIC_PINPOP_PET_ENABLED=1',
    'PINPOP_NATIVE_ASSOCIATION_PROFILE=ios-only',
    'SERVER_SECRET=synthetic',
  ].join('\n');
  const actual = playUnsignedEnvironment(root, { PATH: '/bin', NODE_OPTIONS: 'ignored', EAS_BUILD: 'true' });
  assert.equal(actual.PINPOP_ANDROID_PACKAGE, 'com.sm17.dotolink');
  assert.equal(actual.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED, '1');
  assert.equal(actual.EXPO_PUBLIC_PINPOP_COMMUNITY_ENABLED, '1');
  assert.equal(actual.EXPO_PUBLIC_PINPOP_PET_ENABLED, '1');
  for (const name of ['PINPOP_ANDROID_SHA256_CERT_FINGERPRINT', 'PINPOP_NATIVE_ASSOCIATION_PROFILE',
    'SERVER_SECRET', 'NODE_OPTIONS', 'EAS_BUILD']) {
    assert.equal(actual[name], undefined);
  }
  assert.throws(() => playUnsignedEnvironment(root.replace('https://dotolink.example', 'https://pinpop.example'), {}));
});

test('rejects an ELF load segment that requires 4 KB alignment', () => {
  const elf = Buffer.alloc(120);
  elf.writeUInt32BE(0x7f454c46);
  elf[4] = 2;
  elf[5] = 1;
  elf.writeUInt16LE(183, 18);
  elf.writeBigUInt64LE(64n, 32);
  elf.writeUInt16LE(56, 54);
  elf.writeUInt16LE(1, 56);
  elf.writeUInt32LE(1, 64);
  elf.writeBigUInt64LE(4096n, 112);
  assert.throws(() => assertArm64LibraryAlignment(elf), /16 KB/);
  elf.writeBigUInt64LE(16384n, 112);
  assert.doesNotThrow(() => assertArm64LibraryAlignment(elf));
});

test('Android Play projects the canonical login app key only from the root input', () => {
  const key = '0123456789abcdef'.repeat(2);
  const name = 'PINPOP_KAKAO_LOGIN_NATIVE_APP_KEY';
  assert.equal(playUnsignedEnvironment(rootSettings, { [name]: key })[name], undefined);
  assert.equal(playUnsignedEnvironment(rootSettings + '\n' + name + '=', {})[name], undefined);
  assert.equal(playUnsignedEnvironment(rootSettings + '\n' + name + '=' + key, {})[name], key);
  assert.throws(() => playUnsignedEnvironment(rootSettings + '\n' + name + '=' + key.toUpperCase(), {}),
    { message: 'Invalid Kakao login Native app key' });
});

test('verifies the Play bundle routes exactly one OAuth callback to the SDK and none when unconfigured', () => {
  const key = '0123456789abcdef'.repeat(2);
  const name = 'com.kakao.sdk.auth.AuthCodeHandlerActivity';
  const filter = `<intent-filter>
    <action android:name="android.intent.action.VIEW"/>
    <category android:name="android.intent.category.DEFAULT"/>
    <category android:name="android.intent.category.BROWSABLE"/>
    <data android:scheme="kakao${key}" android:host="oauth"/>
  </intent-filter>`;
  const manifest = `<queries><package android:name="com.kakao.talk"/></queries>
    <meta-data android:name="PinPopKakaoLoginNativeAppKey" android:value="${key}"/>
    <activity android:name="Other"/>
    <activity android:name="${name}" android:exported="true">${filter}</activity>`;
  assert.doesNotThrow(() => assertKakaoLoginManifest(manifest, key));
  assert.doesNotThrow(() => assertKakaoLoginManifest(
    `<activity android:name="${name}"/><activity android:name="Other"><intent-filter></intent-filter></activity>`));
  assert.throws(() => assertKakaoLoginManifest(manifest));
  assert.throws(() => assertKakaoLoginManifest(manifest.replace('oauth', 'callback'), key));
  assert.throws(() => assertKakaoLoginManifest(manifest + `<activity android:name="Other">${filter}</activity>`, key));
});
