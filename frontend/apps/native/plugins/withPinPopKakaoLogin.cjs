const { withInfoPlist, withPodfile, withAndroidManifest, withProjectBuildGradle, AndroidConfig, CodeGenerator } = require('expo/config-plugins');
const { mergeContents, removeContents } = CodeGenerator;
const KEY = 'PinPopKakaoLoginNativeAppKey';
const TAG = 'pinpop-kakao-login-spm';
const HANDLER = 'com.kakao.sdk.auth.AuthCodeHandlerActivity';
const REPOSITORY = "maven { url 'https://devrepo.kakao.com/nexus/content/groups/public/'; content { includeGroup 'com.kakao.sdk' } }";
function nativeKey(value) {
  if (value === undefined || value === '') return undefined;
  if (typeof value !== 'string' || !/^[0-9a-f]{32}$/.test(value))
    throw new Error('Invalid Kakao login Native app key');
  return value;
}
function applyInfoPlist(info, value) {
  const key = nativeKey(value);
  const result = { ...info };
  delete result[KEY];
  const types = (info.CFBundleURLTypes ?? []).filter((type) => type.CFBundleURLName !== 'PinPopKakaoLogin');
  if (info.CFBundleURLTypes !== undefined) result.CFBundleURLTypes = types;
  if (!key) return result;
  if (info.UIApplicationSceneManifest !== undefined)
    throw new Error('Kakao login requires the existing AppDelegate URL lifecycle');
  result[KEY] = key;
  result.LSApplicationQueriesSchemes = [...new Set([...(info.LSApplicationQueriesSchemes ?? []), 'kakaokompassauth'])];
  const scheme = 'kakao' + key;
  result.CFBundleURLTypes = types.some((type) => (type.CFBundleURLSchemes ?? []).includes(scheme))
    ? types : [...types, { CFBundleURLName: 'PinPopKakaoLogin', CFBundleURLSchemes: [scheme] }];
  return result;
}
function applyPodfile(contents) {
  const src = removeContents({ src: contents, tag: TAG }).contents;
  const lines = src.split('\n');
  const starts = lines.flatMap((line, index) => /^\s+react_native_post_install\($/.test(line) ? [index] : []);
  if (starts.length !== 1 || !/^\s+post_install do \|installer\|$/m.test(src))
    throw new Error('Unsupported Podfile post-install structure for Kakao login');
  const start = starts[0];
  let depth = 0;
  let end = -1;
  for (let i = start; i < lines.length; i++) {
    for (const ch of lines[i]) { if (ch === '(') depth++; else if (ch === ')') depth--; }
    if (depth === 0) { end = i; break; }
  }
  if (end <= start || !/^\s+\)\s*$/.test(lines[end]))
    throw new Error('Unsupported React Native post-install call for Kakao login');
  return mergeContents({
    src, tag: TAG, comment: '#', anchor: /^\s+react_native_post_install\($/,
    offset: end - start + 1,
    newSrc: "    require_relative '../modules/pinpop-kakao-login/ios/kakao-sdk-spm'\n    PinPopKakaoSPM.post_install(installer)",
  }).contents;
}
function applyAndroidLogin(application, value) {
  const key = nativeKey(value);
  const metadata = (application['meta-data'] ?? []).filter(entry => entry.$['android:name'] !== KEY);
  if (key) metadata.push({ $: { 'android:name': KEY, 'android:value': key } });
  if (metadata.length || application['meta-data']) application['meta-data'] = metadata;

  const activities = (application.activity ?? []).filter(activity => activity.$['android:name'] === HANDLER);
  if (activities.length > 1) throw new Error('Duplicate Android Kakao callback handler');
  const handler = activities[0] ?? { $: { 'android:name': HANDLER } };
  if (!activities.length && !key) return application;

  const filters = (handler['intent-filter'] ?? []).filter(filter => !filter.data?.some(entry =>
    /^kakao[0-9a-f]{32}$/.test(entry.$['android:scheme']) && entry.$['android:host'] === 'oauth'));
  if (filters.length) throw new Error('Unexpected Android Kakao callback handler filter');
  if (key) {
    filters.push({
      action: [{ $: { 'android:name': 'android.intent.action.VIEW' } }],
      category: ['DEFAULT', 'BROWSABLE'].map(name => ({ $: { 'android:name': 'android.intent.category.' + name } })),
      data: [{ $: { 'android:scheme': 'kakao' + key, 'android:host': 'oauth' } }],
    });
  }
  handler.$['android:exported'] = key ? 'true' : 'false';
  handler['intent-filter'] = filters;
  if (!activities.length) (application.activity ??= []).push(handler);
  return application;
}

function applyAndroidLoginRepository(contents) {
  if (contents.includes(REPOSITORY)) return contents;
  const repositories = /(allprojects\s*\{[\s\S]*?repositories\s*\{)/;
  if (!repositories.test(contents)) throw new Error('Unable to register Kakao Login Android Maven repository');
  return contents.replace(repositories, `$1\n    ${REPOSITORY}`);
}

function withPinPopKakaoLogin(config, { androidPlay }) {
  const key = nativeKey(process.env.PINPOP_KAKAO_LOGIN_NATIVE_APP_KEY);
  config = withInfoPlist(config, (mod) => { mod.modResults = applyInfoPlist(mod.modResults, key); return mod; });
  config = withPodfile(config, (mod) => {
    mod.modResults.contents = applyPodfile(mod.modResults.contents);
    return mod;
  });
  config = withProjectBuildGradle(config, (mod) => {
    if (mod.modResults.language !== 'groovy') throw new Error('Kakao Login requires a Groovy Android project build file');
    mod.modResults.contents = applyAndroidLoginRepository(mod.modResults.contents);
    return mod;
  });
  return withAndroidManifest(config, (mod) => {
    const app = AndroidConfig.Manifest.getMainApplicationOrThrow(mod.modResults);
    applyAndroidLogin(app, androidPlay ? key : undefined);
    return mod;
  });
}
module.exports = { withPinPopKakaoLogin, nativeKey, applyInfoPlist, applyPodfile, applyAndroidLogin, applyAndroidLoginRepository };
