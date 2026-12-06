import { test } from 'node:test';
import assert from 'node:assert/strict';
import { buildAndroidLocalDemo, localDemoBuildPlan } from './build-android-local-demo.mjs';
test('builds only prebuild and assembleRelease with closed child settings; never installs or launches', () => {
  const original = { NODE_ENV: 'development', EXPO_OS: 'ios', EXPO_PUBLIC_PINPOP_API_BASE_URL: 'https://synthetic.pinpop.test' };
  const calls = [];
  buildAndroidLocalDemo(original, [], (...args) => { calls.push(args); return { status: 0 }; });
  assert.equal(calls.length, 2);
  assert.deepEqual(calls[0][1].slice(1), ['prebuild', '--platform', 'android', '--no-install']);
  assert.deepEqual(calls[1][1], [':app:assembleRelease', '--console=plain']);
  assert.equal(calls[0][2].env.NODE_ENV, 'production');
  assert.equal(calls[0][2].env.EXPO_OS, 'android');
  assert.equal(calls[0][2].env.EXPO_NO_DOTENV, '1');
  assert.equal(calls[0][2].env.PINPOP_NATIVE_BUILD_TARGET, 'android-local-demo');
  assert.equal(original.NODE_ENV, 'development');
});
for (const key of ['EAS_BUILD', 'EAS_BUILD_PROFILE', 'EAS_BUILD_ID', 'EAS_BUILD_PLATFORM', 'EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO', 'PINPOP_EMBEDDED_DEV_BUNDLE', 'EXTRA_PACKAGER_ARGS', 'SKIP_BUNDLING']) {
  test(`rejects ${key} before spawning`, () => assert.throws(() => localDemoBuildPlan({ [key]: '1' })));
}
test('rejects arbitrary commands and a conflicting target', () => {
  assert.throws(() => localDemoBuildPlan({}, ['installRelease']));
  assert.throws(() => localDemoBuildPlan({ PINPOP_NATIVE_BUILD_TARGET: 'ios-local-demo' }));
});
test('stops on prebuild failure', () => {
  let count = 0;
  assert.throws(() => buildAndroidLocalDemo({}, [], () => { count++; return { status: 1 }; }));
  assert.equal(count, 1);
});
