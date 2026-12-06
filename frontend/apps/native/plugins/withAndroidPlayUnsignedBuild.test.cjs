const assert = require('node:assert/strict');
const { test } = require('node:test');
const { parseAndroidPlayVersionCode, configurePlayUnsignedGradle } = require('./withAndroidPlayUnsignedBuild.cjs');

test('accepts only canonical Android Play version codes within the Play range', () => {
  assert.equal(parseAndroidPlayVersionCode(undefined), 1);
  for (const value of ['1', '2', '2100000000']) {
    assert.equal(parseAndroidPlayVersionCode(value), Number(value));
  }
  for (const value of ['', '0', '-1', '+2', '2.0', '2e0', '02', ' 2', '2 ', '2\n',
    '2100000001', '999999999999999999999', '２', 2, null, true]) {
    assert.throws(() => parseAndroidPlayVersionCode(value), /versionCode/);
  }
});

test('fresh prebuild replaces the guard when moving between normal and Play builds', () => {
  const original = 'android { namespace "com.sm17.dotolink" }';
  const play = configurePlayUnsignedGradle(original, true);
  assert.match(play, /pinpopPlayBundleGenerated = true/);
  assert.match(play, /buildTypes.release.signingConfig = null/);
  assert.match(play, /hasTask\(':app:bundleRelease'\)/);
  assert.equal(configurePlayUnsignedGradle(play, true), play);
  assert.equal(configurePlayUnsignedGradle(play, false), configurePlayUnsignedGradle(original, false));
  assert.throws(() => configurePlayUnsignedGradle(play + play, true), /guard markers/);
});

test('fresh prebuild replaces both the generated and actual Gradle version checks', () => {
  const original = 'android { namespace "com.sm17.dotolink" }';
  const first = configurePlayUnsignedGradle(original, true);
  const second = configurePlayUnsignedGradle(first, true, 2);
  assert.match(second, /pinpopPlayVersionRequested != '2'/);
  assert.match(second, /defaultConfig.versionCode != 2/);
  assert.doesNotMatch(second, /defaultConfig.versionCode != 1/);
  assert.match(second, /!pinpopPlayBundleRequested && pinpopPlayVersionInput != null/);
  assert.equal(configurePlayUnsignedGradle(second, true, 1), first);
  assert.equal(configurePlayUnsignedGradle(second, false), configurePlayUnsignedGradle(original, false));
  assert.throws(() => configurePlayUnsignedGradle(original, true, 0), /versionCode/);
});
