import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { constants, copyFileSync, existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseEnv } from 'node:util';

const nativeRoot = fileURLToPath(new URL('../', import.meta.url));
const require = createRequire(import.meta.url);
const { parseAndroidPlayVersionCode } = require('../plugins/withAndroidPlayUnsignedBuild.cjs');
const { nativeKey } = require('../plugins/withPinPopKakaoLogin.cjs');
const origin = 'https://dotolink.example';
const callback = origin + '/auth/kakao/native';
const bundlePath = 'android/app/build/outputs/bundle/release/app-release.aab';
const publicSettings = [
  'EXPO_PUBLIC_MAPTILER_API_KEY',
  'EXPO_PUBLIC_MIXPANEL_REGION',
  'EXPO_PUBLIC_MIXPANEL_TOKEN',
  'EXPO_PUBLIC_PINPOP_ANNOUNCEMENTS_ENABLED',
  'EXPO_PUBLIC_PINPOP_ART_SOURCE',
  'EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED',
  'EXPO_PUBLIC_PINPOP_BASEMAP',
  'EXPO_PUBLIC_PINPOP_COMMUNITY_ENABLED',
  'EXPO_PUBLIC_PINPOP_LOCATION_VISITS_ENABLED',
  'EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED',
  'EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_BASE_URL',
  'EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_MODE',
  'EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED',
  'EXPO_PUBLIC_PINPOP_NAVER_DIRECT_ENRICHMENT_ENABLED',
  'EXPO_PUBLIC_PINPOP_PET_ENABLED',
  'EXPO_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED',
  'EXPO_PUBLIC_PINPOP_PLACE_IMAGES_PUBLIC_ORIGIN',
  'EXPO_PUBLIC_PINPOP_PLACE_PROFILE',
  'EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED',
  'EXPO_PUBLIC_PINPOP_REGIONAL_VECTOR_PILOT',
  'EXPO_PUBLIC_PINPOP_SAVED_PLACE_COURSES_ENABLED',
  'EXPO_PUBLIC_PINPOP_SHARED_PLACE_ENRICHMENT_ENABLED',
  'EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED',
  'EXPO_PUBLIC_PINPOP_SUPPORT_ENABLED',
  'EXPO_PUBLIC_TENJIN_ANDROID_API_KEY',
  'PINPOP_KAKAO_MAP_NATIVE_APP_KEY',
  'PINPOP_NATIVE_NAVER_MAP_KEY_ID',
];
const toolSettings = ['HOME', 'PATH', 'JAVA_HOME', 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'GRADLE_USER_HOME', 'TMPDIR'];

export function playUnsignedEnvironment(dotenv, environment, versionCode = '1') {
  const selectedVersion = String(parseAndroidPlayVersionCode(versionCode));
  const root = parseEnv(dotenv);
  for (const value of [root.PINPOP_ANDROID_PLAY_VERSION_CODE, environment.PINPOP_ANDROID_PLAY_VERSION_CODE]) {
    if (value !== undefined && String(parseAndroidPlayVersionCode(value)) !== selectedVersion) {
      throw new Error('Conflicting Android Play versionCode input.');
    }
  }
  if (root.EXPO_PUBLIC_PINPOP_API_BASE_URL !== origin ||
      root.EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN !== origin ||
      root.EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI !== callback) {
    throw new Error('The root settings must select the DotoLink production API, web and callback URLs.');
  }
  const kakaoLoginKey = nativeKey(root.PINPOP_KAKAO_LOGIN_NATIVE_APP_KEY);
  return {
    ...(kakaoLoginKey ? { PINPOP_KAKAO_LOGIN_NATIVE_APP_KEY: kakaoLoginKey } : {}),
    ...Object.fromEntries(toolSettings.filter(key => environment[key] !== undefined).map(key => [key, environment[key]])),
    ...Object.fromEntries(publicSettings.filter(key => root[key] !== undefined).map(key => [key, root[key]])),
    PINPOP_NATIVE_BUILD_TARGET: 'android-play-unsigned',
    PINPOP_ANDROID_PACKAGE: 'com.sm17.dotolink',
    PINPOP_ANDROID_PLAY_VERSION_CODE: selectedVersion,
    EXPO_PUBLIC_PINPOP_API_BASE_URL: origin,
    EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN: origin,
    EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: callback,
    PINPOP_NATIVE_API_PUBLIC_ORIGIN: origin,
    PINPOP_WEB_PUBLIC_ORIGIN: origin,
    PINPOP_NATIVE_CALLBACK_URI: callback,
    EXPO_NO_DOTENV: '1',
    CI: '1',
    NODE_ENV: 'production',
    EXPO_OS: 'android',
    ORG_GRADLE_PROJECT_reactNativeArchitectures: 'arm64-v8a',
  };
}

export function assertArm64LibraryAlignment(bytes) {
  if (bytes.length < 64 || bytes.readUInt32BE(0) !== 0x7f454c46 ||
      bytes[4] !== 2 || bytes[5] !== 1 || bytes.readUInt16LE(18) !== 183) {
    throw new Error('Expected an ELF64 little-endian Arm library.');
  }
  const offset = Number(bytes.readBigUInt64LE(32));
  const entrySize = bytes.readUInt16LE(54);
  const entryCount = bytes.readUInt16LE(56);
  if (entrySize < 56 || offset < 64 || offset + entrySize * entryCount > bytes.length) {
    throw new Error('Invalid ELF program headers.');
  }
  let loadSegments = 0;
  for (let index = 0; index < entryCount; index++) {
    const header = offset + index * entrySize;
    if (bytes.readUInt32LE(header) !== 1) continue;
    loadSegments++;
    const fileOffset = bytes.readBigUInt64LE(header + 8);
    const virtualAddress = bytes.readBigUInt64LE(header + 16);
    const alignment = bytes.readBigUInt64LE(header + 48);
    if (alignment < 16384n || fileOffset % 16384n !== virtualAddress % 16384n) {
      throw new Error('An Android native library is not aligned to 16 KB.');
    }
  }
  if (loadSegments === 0) throw new Error('Missing ELF load segments.');
}

export function assertKakaoLoginManifest(manifest, key) {
  const handler = /<activity\b[^>]*\bandroid:name="com\.kakao\.sdk\.auth\.AuthCodeHandlerActivity"[^>]*?(?:\/>|>[\s\S]*?<\/activity>)/g;
  const activities = manifest.match(handler) ?? [];
  const metadata = (manifest.match(/<meta-data\b[^>]*>/g) ?? []).filter(entry =>
    entry.includes('android:name="PinPopKakaoLoginNativeAppKey"'));
  const oauthFilters = (manifest.match(/<intent-filter\b[^>]*>[\s\S]*?<\/intent-filter>/g) ?? [])
    .filter(filter => /android:scheme="kakao[0-9a-f]{32}"/.test(filter));
  if (activities.length !== 1) throw new Error('Unexpected Kakao SDK login handler count.');
  const [activity] = activities;
  const exported = activity.split('>', 1)[0].includes('android:exported="true"');
  if (!key) {
    if (exported || oauthFilters.length || metadata.length || activity.includes('<intent-filter')) {
      throw new Error('Unconfigured AAB exposes a Kakao OAuth handler.');
    }
    return;
  }
  const filter = oauthFilters[0];
  const data = filter?.match(/<data\b[^>]*>/g) ?? [];
  if (!exported || oauthFilters.length !== 1 || !activity.includes(filter) ||
      data.length !== 1 || !data[0].includes('android:scheme="kakao' + key + '"') ||
      !data[0].includes('android:host="oauth"') ||
      !['android.intent.action.VIEW', 'android.intent.category.DEFAULT', 'android.intent.category.BROWSABLE']
        .every(value => filter.includes('android:name="' + value + '"')) ||
      metadata.length !== 1 || !metadata[0].includes('android:value="' + key + '"') ||
      !manifest.includes('<package android:name="com.kakao.talk"')) {
    throw new Error('Unexpected Kakao SDK login manifest configuration.');
  }
}

export function verifyBundle(bundle, tool, environment, versionCode = '1') {
  const selectedVersion = String(parseAndroidPlayVersionCode(versionCode));
  const java = join(environment.JAVA_HOME ?? '', 'bin/java');
  const run = (command, args) => execFileSync(command, args, {
    env: environment,
    stdio: ['ignore', 'pipe', 'pipe'],
    maxBuffer: 128 * 1024 * 1024,
  });
  const bundletool = (...args) => run(java, ['-jar', tool, ...args, '--bundle=' + bundle]).toString();
  bundletool('validate');
  const manifest = bundletool('dump', 'manifest', '--module=base');
  assertKakaoLoginManifest(manifest, environment.PINPOP_KAKAO_LOGIN_NATIVE_APP_KEY);
  const configuration = bundletool('dump', 'config');
  const sdk = manifest.match(/android:targetSdkVersion="(\d+)"/);
  const filters = manifest.match(/<intent-filter\b[^>]*>[\s\S]*?<\/intent-filter>/g) ?? [];
  const matches = filters.filter(filter =>
    filter.includes('android:autoVerify="true"') &&
    ['android.intent.action.VIEW', 'android.intent.category.DEFAULT', 'android.intent.category.BROWSABLE']
      .every(value => filter.includes('android:name="' + value + '"')) &&
    (filter.match(/<data\b[^>]*>/g) ?? []).some(data =>
      data.includes('android:scheme="https"') && data.includes('android:host="dotolink.example"') &&
      data.includes('android:pathPrefix="/auth/kakao/native"')));
  if (!manifest.includes('package="com.sm17.dotolink"') ||
      manifest.match(/\bandroid:versionCode="([^"]+)"/)?.[1] !== selectedVersion ||
      !sdk || Number(sdk[1]) < 36 ||
      manifest.includes('android:debuggable="true"') || matches.length !== 1 ||
      !configuration.includes('PAGE_ALIGNMENT_16K')) {
    throw new Error('Unexpected AAB package, SDK, callback, debug mode or page alignment.');
  }

  const entries = run('/usr/bin/unzip', ['-Z1', bundle]).toString().trim().split('\n');
  if (entries.some(entry => /^META-INF\/(?:SIG-|[^/]+\.(?:SF|RSA|DSA|EC)$)/i.test(entry))) {
    throw new Error('AAB unexpectedly contains signature records.');
  }
  const readEntry = entry => run('/usr/bin/unzip', ['-p', bundle, entry]);
  const js = readEntry('base/assets/index.android.bundle');
  const manifestBytes = readEntry('base/manifest/AndroidManifest.xml');
  if (!js.subarray(0, 8).equals(Buffer.from('c61fbc03c103191f', 'hex'))) {
    throw new Error('The AAB is missing embedded Hermes bytecode.');
  }
  const libraries = entries.filter(entry => /^base\/lib\/[^/]+\/[^/]+\.so$/.test(entry));
  if (!libraries.length || libraries.some(entry => !entry.startsWith('base/lib/arm64-v8a/'))) {
    throw new Error('The AAB must include Arm64 native libraries.');
  }
  for (const library of libraries) assertArm64LibraryAlignment(readEntry(library));

  for (const [bytes, key] of [
    [js, 'EXPO_PUBLIC_PINPOP_API_BASE_URL'],
    [js, 'EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI'],
    [js, 'EXPO_PUBLIC_MAPTILER_API_KEY'],
    [js, 'EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_BASE_URL'],
    [manifestBytes, 'PINPOP_NATIVE_NAVER_MAP_KEY_ID'],
  ]) {
    const value = environment[key];
    if (value && !bytes.includes(Buffer.from(value))) throw new Error('A selected client setting is missing from the AAB.');
  }
  return { versionCode: Number(selectedVersion), targetSdk: Number(sdk[1]), alignedArm64Libraries: libraries.length };
}

export function playUnsignedArguments(args) {
  if (args.length !== 3 && args.length !== 4) {
    throw new Error('Usage: node build-android-play-unsigned.mjs <root-env> <output.aab> <bundletool.jar> [version-code]');
  }
  if (args.length === 4 && typeof args[3] !== 'string') {
    throw new Error('Android Play versionCode must be a canonical integer from 1 to 2100000000.');
  }
  const versionCode = String(parseAndroidPlayVersionCode(args.length === 4 ? args[3] : undefined));
  const [dotenv, destination, tool] = args.slice(0, 3).map(argument => resolve(argument));
  return { dotenv, destination, tool, versionCode };
}

export function buildAndroidPlayUnsigned(args, processEnvironment = process.env) {
  const { dotenv, destination, tool, versionCode } = playUnsignedArguments(args);
  if (!destination.endsWith('.aab') || existsSync(destination) || existsSync(join(nativeRoot, 'android'))) {
    throw new Error('Use an unused .aab output path and a disposable source tree without generated Android files.');
  }
  const environment = playUnsignedEnvironment(readFileSync(dotenv, 'utf8'), processEnvironment, versionCode);
  if (!environment.JAVA_HOME) throw new Error('Set JAVA_HOME to the Android build JDK.');
  const privateDir = mkdtempSync(join(tmpdir(), 'pinpop-play-config-'));
  let stage = 'Expo prebuild';
  try {
    const loader = join(privateDir, 'typescript.cjs');
    writeFileSync(loader, `
const fs = require('node:fs');
const ts = require(${JSON.stringify(require.resolve('typescript'))});
for (const extension of ['.ts', '.tsx']) {
  require.extensions[extension] = (module, filename) => {
    const source = fs.readFileSync(filename, 'utf8');
    module._compile(ts.transpileModule(source, {
      compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, esModuleInterop: true },
    }).outputText, filename);
  };
}
`, { mode: 0o600 });
    environment.NODE_OPTIONS = '--require=' + loader;
    environment.TMPDIR = privateDir;
    const command = (file, commandArgs, cwd) => execFileSync(file, commandArgs, {
      cwd,
      env: environment,
      stdio: ['ignore', 'pipe', 'pipe'],
      maxBuffer: 32 * 1024 * 1024,
    });
    console.log(stage);
    command(process.execPath, [require.resolve('expo/bin/cli'), 'prebuild', '--platform', 'android', '--no-install'], nativeRoot);
    stage = 'Gradle bundleRelease';
    console.log(stage);
    command('./gradlew', [':app:bundleRelease', '--no-daemon', '--no-build-cache', '--max-workers=4', '--console=plain'], join(nativeRoot, 'android'));
    stage = 'AAB verification';
    console.log(stage);
    const aab = join(nativeRoot, bundlePath);
    const proof = verifyBundle(aab, tool, environment, versionCode);
    copyFileSync(aab, destination, constants.COPYFILE_EXCL);
    console.log(JSON.stringify({ ...proof, sha256: createHash('sha256').update(readFileSync(destination)).digest('hex') }));
  } catch (error) {
    // Child output can contain build settings. Only print our own checks and failure location.
    throw new Error(error.status === undefined ? stage + ': ' + error.message : stage + ' failed with exit ' + error.status);
  } finally {
    rmSync(privateDir, { recursive: true, force: true });
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    buildAndroidPlayUnsigned(process.argv.slice(2));
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
