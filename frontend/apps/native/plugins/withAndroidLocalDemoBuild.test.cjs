const { test } = require('node:test');
const assert = require('node:assert/strict');
const { configureCallback, installBuildGuard } = require('./withAndroidLocalDemoBuild.cjs');
function manifest() {
  return { manifest: { application: [{ activity: [{ $: { 'android:name': '.MainActivity', 'android:launchMode': 'singleTask' }, 'intent-filter': [
    { action: [{ $: { 'android:name': 'android.intent.action.MAIN' } }], category: [{ $: { 'android:name': 'android.intent.category.LAUNCHER' } }] },
    { action: [{ $: { 'android:name': 'android.intent.action.SEND' } }], data: [{ $: { 'android:mimeType': 'text/plain' } }] },
  ] }] }] } };
}
test('callback is exact, idempotent and reversible; launcher/share/singleTask survive', () => {
  const subject = manifest();
  const original = structuredClone(subject);
  configureCallback(subject, true);
  configureCallback(subject, true);
  const activity = subject.manifest.application[0].activity[0];
  assert.equal(activity['intent-filter'].length, 3);
  assert.deepEqual(activity['intent-filter'][2], {
    action: [{ $: { 'android:name': 'android.intent.action.VIEW' } }],
    category: [{ $: { 'android:name': 'android.intent.category.DEFAULT' } }, { $: { 'android:name': 'android.intent.category.BROWSABLE' } }],
    data: [{ $: { 'android:scheme': 'pinpop-dev', 'android:host': 'auth', 'android:path': '/kakao/callback' } }],
  });
  configureCallback(subject, false);
  assert.deepEqual(subject, original);
});
test('fresh local and standard prebuilds replace the generated guard without accumulation', () => {
  const source = 'android { }\n';
  const local = installBuildGuard(source, true);
  assert.equal(installBuildGuard(local, true), local);
  const standard = installBuildGuard(local, false);
  assert.equal(standard, installBuildGuard(source, false));
  assert.equal(installBuildGuard(standard, true), local);
  assert.throws(() => installBuildGuard('// BEGIN PINPOP ANDROID LOCAL DEMO', false));
});

test('HTTPS profile has exact verified-intent shape and custom/HTTPS/standard transitions preserve unrelated filters', () => {
  const subject = manifest(); const original=structuredClone(subject);
  configureCallback(subject,true); configureCallback(subject,true,'root-env-https-v1'); configureCallback(subject,true,'root-env-https-v1');
  const activity=subject.manifest.application[0].activity[0];
  assert.equal(activity['intent-filter'].length,3);
  const filter=activity['intent-filter'][2];
  assert.deepEqual(filter.$,{'android:autoVerify':'true'});
  assert.deepEqual(filter.data,[{$:{'android:scheme':'https','android:host':'dotolink.example','android:path':'/auth/kakao/native'}}]);
  configureCallback(subject,true); assert.equal(activity['intent-filter'][2].data[0].$['android:scheme'],'pinpop-dev');
  configureCallback(subject,false); assert.deepEqual(subject,original);
  assert.throws(()=>configureCallback(subject,true,'unknown'));
});
test('generated profile guard is replaced in both directions and compares exact runtime input',()=>{
  const plain='android {}'; const https=installBuildGuard(plain,true,'root-env-https-v1');
  assert.match(https,/pinpopAndroidLocalDemoGeneratedProfile = 'root-env-https-v1'/);
  assert.match(https,/System.getenv\('PINPOP_ANDROID_LOCAL_DEMO_INPUT_PROFILE'\)/);
  assert.equal(installBuildGuard(https,true),installBuildGuard(plain,true));
  assert.equal(installBuildGuard(https,false),installBuildGuard(plain,false));
  assert.throws(()=>installBuildGuard(plain,false,'root-env-https-v1'));
});
