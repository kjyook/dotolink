const {test} = require('node:test');
const assert = require('node:assert/strict');
const {createShareIngestionPlist, withPinPopShareIngestion} = require('./withPinPopShareIngestion.cjs');
const {effectivePlaceProfile} = require('../../../packages/shared/src/place-resolution/effective-profile.cjs');
test('build policy matrix writes one exact extension profile without a separate share profile setting', () => {
  for (const raw of [undefined, '', 'NAVER_V1']) for (const quality of [undefined, 'false', 'true']) {
    const profile = effectivePlaceProfile(raw, quality);
    const xml = createShareIngestionPlist('https://api.pinpop.example', 'group.pinpop.test', 'pinpop.test', false, quality === 'true', profile);
    assert.match(xml, new RegExp(`<key>PinPopShareIngestionProfile</key><string>${profile}</string>`));
    assert.doesNotMatch(xml, /NMFNcpKeyId|NCP_KEY_ID|ClientSecret|CLIENT_SECRET/);
    assert.equal(xml.includes('<key>PinPopQualityExtractionEnabled</key><true/>'), quality === 'true');
  }
  for (const raw of ['UNKNOWN', 'naver_v1', null, true]) {
    assert.throws(() => effectivePlaceProfile(raw, 'true'));
    assert.throws(() => withPinPopShareIngestion({}, {placeProfile: raw}));
    assert.throws(() => createShareIngestionPlist('', '', '', false, true, raw));
  }
});

test('bookmark handoff is enabled only for the exact Native Naver profile and opt-in', () => {
  for (const profile of ['LEGACY_V1', 'QUALITY_V2', 'NAVER_V1']) for (const enabled of [false, true]) {
    const xml = createShareIngestionPlist('https://api.pinpop.example', 'group.pinpop.test', 'pinpop.test', false, false, profile, enabled);
    assert.equal(xml.includes('<key>PinPopNaverBookmarkImportEnabled</key><true/>'), enabled && profile === 'NAVER_V1');
  }
});

const {shareMarketingVersion, assertShareMarketingVersion} = require('./withPinPopShareIngestion.cjs');
test('host Info.plist and both extension configurations bind the same marketing version', () => {
  const block = version => `buildSettings = { MARKETING_VERSION = ${version}; PRODUCT_BUNDLE_IDENTIFIER = "com.test.app.shareIngestion"; };`;
  assert.equal(shareMarketingVersion('1.0.4'), '1.0.4');
  assertShareMarketingVersion(block('1.0.4') + block('1.0.4'), 'com.test.app.shareIngestion', '1.0.4');
  assert.throws(() => assertShareMarketingVersion(block('1.0.3') + block('1.0.4'), 'com.test.app.shareIngestion', '1.0.4'));
  for (const value of [undefined, '1.0', '01.0.4', '1.0.4+14', '1.0.4\n', '2147483648.0.0']) assert.throws(() => shareMarketingVersion(value));
});
