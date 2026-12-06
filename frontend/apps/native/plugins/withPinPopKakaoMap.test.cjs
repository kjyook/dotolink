const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { pathToFileURL } = require('node:url');
const {
  applyIosKey,
  applyAndroidKey,
  applyAndroidKakaoRepository,
  mapKey,
} = require('./withPinPopKakaoMap.cjs');
const key = '0123456789abcdef'.repeat(2);
test('binds only the native build key and clears stale config when disabled', () => {
  assert.equal(applyIosKey({}, key).PinPopKakaoMapNativeAppKey, key);
  assert.deepEqual(applyIosKey({ PinPopKakaoMapNativeAppKey: key, unrelated: true }, ''), {
    unrelated: true,
  });
  const app = { 'meta-data': [{ $: { 'android:name': 'keep', 'android:value': 'yes' } }] };
  applyAndroidKey(app, key);
  applyAndroidKey(app, key);
  assert.equal(app['meta-data'].length, 2);
  assert.equal(app['meta-data'][1].$['android:value'], key);
  applyAndroidKey(app, undefined);
  assert.equal(app['meta-data'].length, 1);
  for (const value of ['x', 'https://maps.test', key + '\n'])
    assert.throws(() => mapKey(value), /Invalid Kakao native map app key/);
});
test('registers the official Kakao Maps Maven repository exactly once', () => {
  const source = `allprojects {
  repositories {
    google()
    mavenCentral()
  }
}`;
  const once = applyAndroidKakaoRepository(source);
  const twice = applyAndroidKakaoRepository(once);
  assert.equal(once, twice);
  assert.equal(
    once.match(/https:\/\/devrepo\.kakao\.com\/nexus\/repository\/kakaomap-releases\//g)
      ?.length,
    1,
  );
  assert.throws(
    () => applyAndroidKakaoRepository('repositories { mavenCentral() }'),
    /Unable to register/,
  );
});
test('pins official SDKs and autolinks both native modules without WebView or JS keys', () => {
  const root = new URL('../modules/pinpop-kakao-map/', pathToFileURL(__filename));
  assert.match(
    readFileSync(new URL('ios/PinPopKakaoMap.podspec', root), 'utf8'),
    /'KakaoMapsSDK', '2\.12\.19'/,
  );
  assert.match(
    readFileSync(new URL('android/build.gradle', root), 'utf8'),
    /com\.kakao\.maps\.open:android:2\.15\.2/,
  );
  const config = JSON.parse(readFileSync(new URL('expo-module.config.json', root)));
  assert.deepEqual(config.platforms, ['apple', 'android']);
  assert.doesNotMatch(readFileSync(new URL('index.tsx', root), 'utf8'), /APP_KEY|WebView/);
});
