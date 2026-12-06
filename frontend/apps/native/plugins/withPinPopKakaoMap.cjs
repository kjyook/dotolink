const {
  withInfoPlist,
  withAndroidManifest,
  withProjectBuildGradle,
  AndroidConfig,
} = require('expo/config-plugins');
const KEY = 'PinPopKakaoMapNativeAppKey';
const KAKAO_MAP_MAVEN_REPOSITORY =
  "maven { url 'https://devrepo.kakao.com/nexus/repository/kakaomap-releases/' }";
function mapKey(value) {
  if (value === undefined || value === '') return undefined;
  if (value.length !== 32 || !/^[0-9a-fA-F]{32}$/.test(value))
    throw new Error('Invalid Kakao native map app key');
  return value;
}
function applyIosKey(info, value) {
  const result = { ...info };
  delete result[KEY];
  const key = mapKey(value);
  if (key) result[KEY] = key;
  return result;
}
function applyAndroidKey(application, value) {
  const entries = (application['meta-data'] ?? []).filter((item) => item.$['android:name'] !== KEY);
  const key = mapKey(value);
  if (key) entries.push({ $: { 'android:name': KEY, 'android:value': key } });
  application['meta-data'] = entries;
  return application;
}
function applyAndroidKakaoRepository(contents) {
  if (contents.includes(KAKAO_MAP_MAVEN_REPOSITORY)) return contents;
  const allProjectsRepositories = /(allprojects\s*\{[\s\S]*?repositories\s*\{)/;
  if (!allProjectsRepositories.test(contents))
    throw new Error('Unable to register Kakao Maps Android Maven repository');
  return contents.replace(
    allProjectsRepositories,
    `$1\n    ${KAKAO_MAP_MAVEN_REPOSITORY}`,
  );
}
function withPinPopKakaoMap(config) {
  const key = mapKey(process.env.PINPOP_KAKAO_MAP_NATIVE_APP_KEY);
  config = withInfoPlist(config, (mod) => {
    mod.modResults = applyIosKey(mod.modResults, key);
    return mod;
  });
  config = withProjectBuildGradle(config, (mod) => {
    if (mod.modResults.language !== 'groovy')
      throw new Error('PinPop Kakao map requires a Groovy Android project build file');
    mod.modResults.contents = applyAndroidKakaoRepository(mod.modResults.contents);
    return mod;
  });
  return withAndroidManifest(config, (mod) => {
    applyAndroidKey(AndroidConfig.Manifest.getMainApplicationOrThrow(mod.modResults), key);
    return mod;
  });
}
module.exports = {
  withPinPopKakaoMap,
  applyIosKey,
  applyAndroidKey,
  applyAndroidKakaoRepository,
  mapKey,
};
