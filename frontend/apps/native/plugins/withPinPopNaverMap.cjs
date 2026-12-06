const { withInfoPlist, withAndroidManifest, withProjectBuildGradle, AndroidConfig } = require('expo/config-plugins');
const { applyAndroidKakaoRepository } = require('./withPinPopKakaoMap.cjs');
const IOS_KEY = 'NMFNcpKeyId';
const ANDROID_KEY = 'com.naver.maps.map.NCP_KEY_ID';
const NAVER_REPOSITORY = "maven { url 'https://repository.map.naver.com/archive/maven' }";
function mapKey(value) {
  if (value === undefined || value === '') return undefined;
  if (typeof value !== 'string' || !/^[A-Za-z0-9_-]{1,256}$/.test(value)) throw new Error('Invalid Naver native map key ID');
  return value;
}
function applyIosKey(info, value) {
  const result = { ...info };
  delete result[IOS_KEY];
  result.LSApplicationQueriesSchemes = [...new Set([...(result.LSApplicationQueriesSchemes ?? []), 'nmap'])];
  const key = mapKey(value);
  if (key) result[IOS_KEY] = key;
  return result;
}
function applyAndroidKey(application, value) {
  const entries = (application['meta-data'] ?? []).filter((item) => item.$['android:name'] !== ANDROID_KEY);
  const key = mapKey(value);
  if (key) entries.push({ $: { 'android:name': ANDROID_KEY, 'android:value': key } });
  application['meta-data'] = entries;
  return application;
}
function applyAndroidRepositories(contents) {
  const result = applyAndroidKakaoRepository(contents);
  if (result.includes(NAVER_REPOSITORY)) return result;
  const repositories = /(allprojects\s*\{[\s\S]*?repositories\s*\{)/;
  if (!repositories.test(result)) throw new Error('Unable to register Naver Maps Android Maven repository');
  return result.replace(repositories, `$1\n    ${NAVER_REPOSITORY}`);
}
function withPinPopNaverMap(config, options = {}) {
  // Autolinked dependencies require both repositories in every profile. Only NAVER owns this key.
  const key = mapKey(options.enabled ? process.env.PINPOP_NATIVE_NAVER_MAP_KEY_ID : undefined);
  config = withInfoPlist(config, (mod) => { mod.modResults = applyIosKey(mod.modResults, key); return mod; });
  config = withProjectBuildGradle(config, (mod) => {
    if (mod.modResults.language !== 'groovy') throw new Error('PinPop Naver map requires a Groovy Android project build file');
    mod.modResults.contents = applyAndroidRepositories(mod.modResults.contents); return mod;
  });
  return withAndroidManifest(config, (mod) => {
    applyAndroidKey(AndroidConfig.Manifest.getMainApplicationOrThrow(mod.modResults), key);
    const manifest = mod.modResults.manifest; manifest.queries ??= [];
    if (!manifest.queries.some(query => query.package?.some(item => item.$['android:name'] === 'com.nhn.android.nmap'))) manifest.queries.push({package: [{$: {'android:name': 'com.nhn.android.nmap'}}]});
    return mod;
  });
}
module.exports = { withPinPopNaverMap, mapKey, applyIosKey, applyAndroidKey, applyAndroidRepositories };
