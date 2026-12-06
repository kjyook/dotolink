const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { nativeKey, applyInfoPlist, applyPodfile, applyAndroidLogin, applyAndroidLoginRepository } = require('./withPinPopKakaoLogin.cjs');
const key = '0123456789abcdef'.repeat(2);
const podfile = `target 'app' do
  post_install do |installer|
    react_native_post_install(
      installer,
      config[:reactNativePath],
      :mac_catalyst_enabled => false,
      :ccache_enabled => ccache_enabled?(podfile_properties),
    )
    $MLRN.post_install(installer)
  end
end
`;

test('optional key is canonical, independent of the map key and never echoed in an error', () => {
  assert.equal(nativeKey(undefined), undefined);
  assert.equal(nativeKey(''), undefined);
  assert.equal(nativeKey(key), key);
  for (const value of [key.toUpperCase(), key + '\n', ' ' + key, 'x', null, 12]) {
    assert.throws(() => nativeKey(value), { message: 'Invalid Kakao login Native app key' });
  }
  assert.deepEqual(applyInfoPlist({ PinPopKakaoMapNativeAppKey: key }, undefined), { PinPopKakaoMapNativeAppKey: key });
});
test('preserves identity, existing links/query schemes and unrelated plist fields idempotently', () => {
  const before = {
    CFBundleURLTypes: [{ CFBundleURLName: 'auth', CFBundleURLSchemes: ['pinpop-dev'] }],
    LSApplicationQueriesSchemes: ['keep'], CFBundleIdentifier: 'com.pinpop.verification',
    PinPopShareAppGroup: 'group.com.pinpop.verification', NSLocationWhenInUseUsageDescription: 'keep',
  };
  const after = applyInfoPlist(before, key);
  assert.deepEqual(after.CFBundleURLTypes[0], before.CFBundleURLTypes[0]);
  assert.deepEqual(after.LSApplicationQueriesSchemes, ['keep', 'kakaokompassauth']);
  assert.equal(after.CFBundleIdentifier, before.CFBundleIdentifier);
  assert.equal(after.PinPopShareAppGroup, before.PinPopShareAppGroup);
  assert.equal(after.NSLocationWhenInUseUsageDescription, before.NSLocationWhenInUseUsageDescription);
  assert.deepEqual(applyInfoPlist(after, key), after);
  assert.deepEqual(before.LSApplicationQueriesSchemes, ['keep']);
});
test('fails closed on Scene lifecycle with a key while preserving unconfigured apps', () => {
  const info = { UIApplicationSceneManifest: {} };
  assert.throws(() => applyInfoPlist(info, key), /AppDelegate URL lifecycle/);
  assert.deepEqual(applyInfoPlist(info, undefined), info);
});
test('attaches exactly once after React Native post-install without replacing MapLibre or targets', () => {
  const once = applyPodfile(podfile);
  assert.equal(applyPodfile(once), once);
  assert.equal(once.split('PinPopKakaoSPM.post_install(installer)').length, 2);
  assert.ok(once.indexOf('PinPopKakaoSPM.post_install') > once.indexOf(':ccache_enabled'));
  assert.ok(once.includes('$MLRN.post_install(installer)'));
  assert.ok(once.startsWith("target 'app' do"));
  for (const source of ['', podfile + podfile, podfile.replace('react_native_post_install(', 'unexpected('), podfile.replace('    )', '    ]')])
    assert.throws(() => applyPodfile(source), /Unsupported/);
});
test('iOS autolinking preserves warm/cold callback hooks and Android registers its own module', () => {
  const root = join(__dirname, '../modules/pinpop-kakao-login');
  const module = JSON.parse(readFileSync(join(root, 'expo-module.config.json')));
  assert.deepEqual(module.platforms, ['apple', 'android']);
  assert.deepEqual(module.android.modules, ['expo.modules.pinpopkakaologin.PinPopKakaoLoginModule']);
  assert.deepEqual(module.apple.appDelegateSubscribers, ['PinPopKakaoLoginAppDelegateSubscriber']);
  assert.deepEqual(module.apple.reactDelegateHandlers, ['PinPopKakaoLoginReactDelegateHandler']);
  const pod = readFileSync(join(root, 'ios/PinPopKakaoLogin.podspec'), 'utf8');
  assert.match(pod, /dependency 'ExpoModulesCore'/);
  assert.doesNotMatch(pod, /dependency 'KakaoSDK/);
  const native = readFileSync(join(root, 'ios/PinPopKakaoLoginModule.swift'), 'utf8');
  assert.match(native, /getToken\(\) -> OAuthToken\? \{ nil \}/);
  assert.match(native, /func setToken\(_ token: OAuthToken\?\) \{\}/);
  assert.match(native, /func deleteToken\(\) \{\}/);
  assert.match(native, /\.UniversalLinkOnly/);
  assert.doesNotMatch(native, /token\?\.(refreshToken|idToken)|UserDefaults\.standard\.(set|removeObject)|print\(|NSLog/);
  assert.ok(native.indexOf('Auth.shared.setTokenManager') < native.indexOf('KakaoSDK.initSDK'));
});

test('Android gives only the Kakao activity one exact OAuth filter and keeps existing links', () => {
  const main = {
    $: { 'android:name': '.MainActivity' },
    'intent-filter': [
      { data: [{ $: { 'android:scheme': 'https', 'android:host': 'dotolink.example', 'android:pathPrefix': '/auth/kakao/native' } }] },
      { action: [{ $: { 'android:name': 'android.intent.action.SEND' } }] },
    ],
  };
  const application = { activity: [main] };
  assert.deepEqual(applyAndroidLogin(application), { activity: [main] });
  applyAndroidLogin(application, key);
  const [, handler] = application.activity;
  assert.equal(handler.$['android:name'], 'com.kakao.sdk.auth.AuthCodeHandlerActivity');
  assert.equal(handler.$['android:exported'], 'true');
  assert.deepEqual(handler['intent-filter'], [{
    action: [{ $: { 'android:name': 'android.intent.action.VIEW' } }],
    category: [
      { $: { 'android:name': 'android.intent.category.DEFAULT' } },
      { $: { 'android:name': 'android.intent.category.BROWSABLE' } },
    ],
    data: [{ $: { 'android:scheme': 'kakao' + key, 'android:host': 'oauth' } }],
  }]);
  const snapshot = structuredClone(application);
  assert.deepEqual(applyAndroidLogin(application, key), snapshot);
  assert.deepEqual(main, snapshot.activity[0]);
  applyAndroidLogin(application);
  assert.deepEqual(application['meta-data'], []);
  assert.deepEqual(handler['intent-filter'], []);
  assert.equal(handler.$['android:exported'], 'false');
});

test('Android adds the official login Maven repository once for consuming projects', () => {
  const source = "buildscript { repositories { google() } }\nallprojects { repositories { mavenCentral() } }";
  const result = applyAndroidLoginRepository(source);
  assert.ok(result.indexOf('devrepo.kakao.com') > result.indexOf('allprojects'));
  assert.match(result, /includeGroup 'com\.kakao\.sdk'/);
  assert.equal(applyAndroidLoginRepository(result), result);
  assert.throws(() => applyAndroidLoginRepository(''), /Kakao Login Android Maven repository/);
});
