const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { mapKey, applyIosKey, applyAndroidKey, applyAndroidRepositories } = require('./withPinPopNaverMap.cjs');
test('host metadata is optional, bounded and removable without exposing a rejected value', () => {
  assert.equal(mapKey(undefined), undefined);
  assert.equal(mapKey(''), undefined);
  for (const value of ['fixture_123-key', 'a'.repeat(256)]) assert.equal(mapKey(value), value);
  for (const value of ['a'.repeat(257), 'secret value', 'secret\nvalue', 'https://secret', 123, null, {}]) {
    assert.throws(() => mapKey(value), error => error.message === 'Invalid Naver native map key ID');
  }
  const ios = { Existing: true, NMFNcpKeyId: 'old' };
  assert.deepEqual(applyIosKey(ios, ''), { Existing: true, LSApplicationQueriesSchemes: ['nmap'] });
  assert.equal(ios.NMFNcpKeyId, 'old');
  assert.deepEqual(applyIosKey(applyIosKey({}, 'fixture'), 'fixture'), { NMFNcpKeyId: 'fixture', LSApplicationQueriesSchemes: ['nmap'] });
  assert.deepEqual(applyIosKey({}, 'fixture'), { NMFNcpKeyId: 'fixture', LSApplicationQueriesSchemes: ['nmap'] });
  const app = { 'meta-data': [{ $: { 'android:name': 'other', 'android:value': 'keep' } }, { $: { 'android:name': 'com.naver.maps.map.NCP_KEY_ID', 'android:value': 'old' } }] };
  applyAndroidKey(app, 'fixture'); applyAndroidKey(app, 'fixture');
  assert.equal(app['meta-data'].filter(v => v.$['android:name'] === 'com.naver.maps.map.NCP_KEY_ID').length, 1);
  applyAndroidKey(app, undefined);
  assert.deepEqual(app['meta-data'], [{ $: { 'android:name': 'other', 'android:value': 'keep' } }]);
});
test('autolinked legacy and Naver modules retain exact global repositories idempotently', () => {
  const initial = 'allprojects { repositories { google(); mavenCentral() } }';
  const result = applyAndroidRepositories(initial);
  assert.equal(applyAndroidRepositories(result), result);
  assert.equal(result.split('https://repository.map.naver.com/archive/maven').length - 1, 1);
  assert.equal(result.split('https://devrepo.kakao.com/nexus/repository/kakaomap-releases/').length - 1, 1);
  assert.throws(() => applyAndroidRepositories('plugins { }'));
});
test('module pins supported SDK artifacts while its bridge exposes only configured boolean', () => {
  const module = path.join(__dirname, '../modules/pinpop-naver-map');
  assert.equal(JSON.parse(fs.readFileSync(path.join(module, 'package.json'))).main, 'index.tsx');
  const pod = fs.readFileSync(path.join(module, 'ios/PinPopNaverMap.podspec'), 'utf8');
  assert.match(pod, /s\.dependency 'NMapsMap', '3\.24\.0'/);
  assert.match(fs.readFileSync(path.join(module, 'android/build.gradle'), 'utf8'), /com\.naver\.maps:map-sdk:3\.24\.0/);
  const bridge = fs.readFileSync(path.join(module, 'index.tsx'), 'utf8');
  assert.match(bridge, /configured: boolean/);
  assert.doesNotMatch(bridge, /PINPOP_NATIVE_NAVER_MAP_KEY_ID|NMFNcpKeyId|ClientSecret|process\.env/);
});
