import type { ExpoConfig } from 'expo/config';
import { IOSConfig } from 'expo/config-plugins';
import { afterEach, describe, expect, it, vi } from 'vitest';

import appJson from '../../app.json';
import appConfigSource from '../../app.config.ts?raw';
import controllerSource from '../../ios-share-extension/ShareViewController.swift?raw';
import presentationSource from '../../ios-share-extension/SharePresentation.swift?raw';
import english from '../../locales/en.json';
import korean from '../../locales/ko.json';
import pluginSource from '../../plugins/withPinPopShareIngestion.cjs?raw';
import appConfig, {
  createIosLocalDevelopmentNetworkConfig,
  createIosSystemLocalizationConfig,
  iosSystemLocales,
} from '../../app.config';

// Native intentionally has no Node type package; keep tool-only module shapes local.
const { fileURLToPath } = require('node:url') as { fileURLToPath(url: URL): string };
const os = require('node:os') as { tmpdir(): string };
const path = require('node:path') as {
  join(...parts: string[]): string;
  dirname(file: string): string;
};
const fs = require('node:fs') as {
  mkdtempSync(prefix: string): string;
  readFileSync(file: string, encoding: 'utf8'): string;
  existsSync(file: string): boolean;
  rmSync(file: string, options: { recursive: boolean; force: boolean }): void;
  promises: { readFile(file: string, encoding: 'utf8'): Promise<string> };
};

const nativeRoot = fileURLToPath(new URL('../../', import.meta.url));
const HANGUL = /[가-힣]/;
const FLAG = 'EXPO_PUBLIC_PINPOP_ENGLISH_MODE_ENABLED';
const baseConfig = appJson.expo as unknown as ExpoConfig;
const koreanLocation = appJson.expo.ios.infoPlist.NSLocationWhenInUseUsageDescription;

/** Expo가 plugin 결과에 붙이는 `mods`는 공개 `ExpoConfig` 타입에 없다. */
type XcodeProjectStep = (input: unknown) => Promise<{ modResults: unknown }>;
function modsOf(config: ExpoConfig): { ios?: { xcodeproj?: XcodeProjectStep } } | undefined {
  return (config as ExpoConfig & { mods?: { ios?: { xcodeproj?: XcodeProjectStep } } }).mods;
}

interface ShareFiles {
  swiftFiles: string[];
  assetDirectories: string[];
}
interface SharePlugin {
  withPinPopShareIngestion(config: unknown, options: Record<string, unknown>): unknown;
  createShareIngestionPlist(...parameters: unknown[]): string;
}

/** 플러그인을 실제 fs로 실행하되 Expo mod 등록만 가로채 확장 타깃 파일을 임시 폴더에 만든다. */
function loadSharePlugin(pluginFs: unknown = fs) {
  let materialize: (mod: unknown) => Promise<unknown> = async (mod) => mod;
  let files: ShareFiles | undefined;
  const output = { exports: {} as SharePlugin };
  const noop = (config: unknown) => config;
  new Function('module', 'URL', 'require', pluginSource)(output, URL, (name: string) => {
    if (name === 'node:fs') return pluginFs;
    if (name === 'node:path') return path;
    if (name === 'expo/config-plugins') {
      return {
        withDangerousMod(config: unknown, [, action]: [string, typeof materialize]) {
          materialize = action;
          return config;
        },
        withFinalizedMod: noop,
        withInfoPlist: noop,
        withEntitlementsPlist: noop,
        withPlugins: (config: unknown, plugins: ((input: unknown) => unknown)[]) =>
          plugins.reduce((current, plugin) => plugin(current), config),
      };
    }
    if (name.includes('withShareExtensionXcodeProject')) {
      return {
        withShareExtensionXcodeProject(config: unknown, options: { shareExtensionFiles: ShareFiles }) {
          files = options.shareExtensionFiles;
          return config;
        },
      };
    }
    throw new Error(`Unexpected dependency: ${name}`);
  });
  return {
    plugin: output.exports,
    async materializeInto(directory: string) {
      output.exports.withPinPopShareIngestion({}, {
        bundleIdentifier: 'com.pinpop.test',
        teamId: 'A1B2C3D4E5',
        apiOrigin: 'https://api.pinpop.test',
      });
      await materialize({ modRequest: { projectRoot: nativeRoot, platformProjectRoot: directory } });
      return { files: files!, target: path.join(directory, 'PinPopShareIngestion') };
    },
  };
}

async function withTemporaryDirectory<T>(run: (directory: string) => Promise<T>): Promise<T> {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'pinpop-system-localization-'));
  try {
    return await run(directory);
  } finally {
    fs.rmSync(directory, { recursive: true, force: true });
  }
}

/** Swift 소스에서 주석을 뺀 문자열 literal을 모은다. */
function swiftStringLiterals(source: string): string[] {
  const code = source
    .split('\n')
    .filter((line) => !line.trim().startsWith('//'))
    .join('\n');
  return [...code.matchAll(/"((?:[^"\\\n]|\\.)*)"/g)].map((match) => match[1]!);
}

/** 주석 줄을 뺀 Swift 코드. */
function swiftCode(source: string): string {
  return source
    .split('\n')
    .filter((line) => !line.trim().startsWith('//'))
    .join('\n');
}

function occurrences(source: string, part: string): number {
  return source.split(part).length - 1;
}

function englishTableBlock(): string {
  const start = presentationSource.indexOf('static let english');
  const end = presentationSource.indexOf('\n  ]\n', start);
  expect(start).toBeGreaterThan(-1);
  expect(end).toBeGreaterThan(start);
  return presentationSource.slice(start, end);
}

function englishTable(): [korean: string, english: string][] {
  return [...englishTableBlock().matchAll(/\(\s*"((?:[^"\\\n]|\\.)*)",\s*"((?:[^"\\\n]|\\.)*)"\s*\)/g)].map(
    (match) => [match[1]!, match[2]!],
  );
}

/** `SharePresentation.translated`와 같은 순서의 치환이다. */
function translated(text: string, table: readonly [string, string][]): string {
  const exact = table.find(([source]) => source === text);
  if (exact) return exact[1];
  return table.reduce((result, [source, target]) => result.replaceAll(source, target), text);
}

afterEach(() => {
  vi.unstubAllEnvs();
  vi.restoreAllMocks();
});

describe('iOS system strings', () => {
  it('keeps the Korean file equal to the Korean text every build already ships', () => {
    expect(korean.CFBundleDisplayName).toBe(appJson.expo.name);
    expect(pluginSource).toContain(`<key>CFBundleDisplayName</key><string>${korean.CFBundleDisplayName}</string>`);
    expect(pluginSource).toContain(`mod.modResults.CFBundleDisplayName = '${korean.CFBundleDisplayName}';`);
    expect(korean.NSLocationWhenInUseUsageDescription).toBe(koreanLocation);
    expect(korean.NSLocalNetworkUsageDescription).toBe(
      createIosLocalDevelopmentNetworkConfig({} as ExpoConfig).ios?.infoPlist?.NSLocalNetworkUsageDescription,
    );
  });

  it('gives English the same keys with the approved app name and no Korean left', () => {
    expect(Object.keys(english).sort()).toEqual(Object.keys(korean).sort());
    expect(Object.keys(english).sort()).toEqual([
      'CFBundleDisplayName',
      'NSLocalNetworkUsageDescription',
      'NSLocationWhenInUseUsageDescription',
    ]);
    expect(english.CFBundleDisplayName).toBe('Dotolink');
    for (const value of Object.values(english)) expect(value).not.toMatch(HANGUL);
  });

  it('holds only values that are safe inside a .strings file', () => {
    for (const value of [...Object.values(korean), ...Object.values(english)]) {
      expect(value.trim()).toBe(value);
      expect(value.length).toBeGreaterThan(0);
      expect(value).not.toMatch(/["\\\r\n]/);
    }
  });
});

describe('host config with the English mode flag', () => {
  it.each([undefined, '', '0', 'true', '1 '])('returns the very same config when the flag is %j', (flag) => {
    const config = createIosLocalDevelopmentNetworkConfig(structuredClone(baseConfig));
    const snapshot = structuredClone(config);
    expect(createIosSystemLocalizationConfig(config, flag)).toBe(config);
    expect(config).toEqual(snapshot);
  });

  it('leaves Info.plist as it was, so iOS alone picks the language of a device that prefers neither', () => {
    const config = createIosLocalDevelopmentNetworkConfig(structuredClone(baseConfig));
    const before = structuredClone(config.ios?.infoPlist);
    const configured = createIosSystemLocalizationConfig(config, '1');
    expect(configured.ios?.infoPlist).toEqual(before);
    expect(configured.ios?.infoPlist).not.toHaveProperty('CFBundleDevelopmentRegion');
    expect(configured.ios?.infoPlist).not.toHaveProperty('CFBundleLocalizations');
  });

  it('adds only an iOS Xcode project step and nothing an Android prebuild reads', () => {
    const configured = createIosSystemLocalizationConfig(structuredClone(baseConfig), '1');
    expect(configured).not.toHaveProperty('locales');
    expect(Object.keys(modsOf(configured) ?? {})).toEqual(['ios']);
    expect(Object.keys(modsOf(configured)?.ios ?? {})).toEqual(['xcodeproj']);
    expect({ ...configured, mods: undefined }).toEqual({ ...baseConfig, mods: undefined });
  });

  it('localizes the app name and only the permission texts the config sets', () => {
    expect(iosSystemLocales(baseConfig)).toEqual({
      ko: { CFBundleDisplayName: '도토링크', NSLocationWhenInUseUsageDescription: koreanLocation },
      en: {
        CFBundleDisplayName: 'Dotolink',
        NSLocationWhenInUseUsageDescription: english.NSLocationWhenInUseUsageDescription,
      },
    });
    expect(iosSystemLocales(createIosLocalDevelopmentNetworkConfig(baseConfig))).toEqual({ ko: korean, en: english });
    expect(iosSystemLocales({ name: 'x', slug: 'x' })).toEqual({
      ko: { CFBundleDisplayName: '도토링크' },
      en: { CFBundleDisplayName: 'Dotolink' },
    });
  });

  it('shows a Korean device exactly the text the config already puts in Info.plist', () => {
    const config = createIosLocalDevelopmentNetworkConfig(structuredClone(baseConfig));
    const { ko } = iosSystemLocales(config);
    expect(ko.CFBundleDisplayName).toBe(config.name);
    for (const key of ['NSLocationWhenInUseUsageDescription', 'NSLocalNetworkUsageDescription']) {
      expect(ko[key]).toBe(config.ios?.infoPlist?.[key]);
    }
  });

  it('hands both languages to the Expo iOS locale writer inside the Xcode project step', async () => {
    const writtenProject = { written: true };
    const write = vi
      .spyOn(IOSConfig.Locales, 'setLocalesAsync')
      .mockResolvedValue(writtenProject as never);
    const config = createIosLocalDevelopmentNetworkConfig(structuredClone(baseConfig));
    const configured = createIosSystemLocalizationConfig(config, '1');
    const project = { original: true };
    const run = modsOf(configured)?.ios?.xcodeproj;
    expect(run).toBeTypeOf('function');
    const result = await run!({ ...configured, modRequest: { projectRoot: '/project' }, modResults: project });

    expect(write).toHaveBeenCalledTimes(1);
    expect(write).toHaveBeenCalledWith({ locales: { ko: korean, en: english } }, { projectRoot: '/project', project });
    expect(result.modResults).toBe(writtenProject);
  });

  it.each([
    ['the default place profile', undefined],
    ['the Naver place profile', 'NAVER_V1'],
  ])('is applied by the whole app config for %s only when the build flag is on', async (_label, profile) => {
    // 쓰기를 실패시켜 이 단계 뒤의 다른 project 단계가 가짜 project로 이어지지 않게 한다.
    const write = vi.spyOn(IOSConfig.Locales, 'setLocalesAsync').mockRejectedValue(new Error('stop'));
    if (profile !== undefined) vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_PROFILE', profile);
    const build = () => appConfig({ config: structuredClone(baseConfig) } as never);

    for (const flag of [undefined, '0', 'true']) {
      if (flag !== undefined) vi.stubEnv(FLAG, flag);
      const off = build();
      expect(modsOf(off)?.ios?.xcodeproj).toBeUndefined();
      expect(off.ios?.infoPlist).not.toHaveProperty('CFBundleDevelopmentRegion');
    }

    vi.stubEnv(FLAG, '1');
    const on = build();
    expect(on.ios?.infoPlist).not.toHaveProperty('CFBundleDevelopmentRegion');
    expect(on).not.toHaveProperty('locales');
    const run = modsOf(on)?.ios?.xcodeproj;
    expect(run).toBeTypeOf('function');
    await expect(run!({ ...on, modRequest: { projectRoot: '/project' }, modResults: {} })).rejects.toThrow('stop');
    expect(write).toHaveBeenCalledTimes(1);
    expect(write.mock.calls[0]?.[0]).toEqual({ locales: { ko: korean, en: english } });
  });

  // 실제 배포 빌드가 쓰는 조합. 공유와 비동기 추출을 켜면 다른 plugin의 project 단계도 함께 등록된다.
  const BUILD_IDENTITY = {
    EXPO_PUBLIC_PINPOP_API_BASE_URL: 'http://127.0.0.1:19094',
    EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'pinpop-dev://auth/kakao/callback',
    EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN: 'http://127.0.0.1:19095',
    PINPOP_IOS_BUNDLE_ID: 'com.pinpop.verification',
    PINPOP_IOS_TEAM_ID: 'AAAAAAAAAA',
    PINPOP_ANDROID_PACKAGE: 'com.pinpop.verification',
    PINPOP_ANDROID_SHA256_CERT_FINGERPRINT: Array(32).fill('AA').join(':'),
  };
  const SHARE = { EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED: '1' };
  const ASYNC_EXTRACTION = { ...SHARE, EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED: '1' };
  const PUSH = { ...ASYNC_EXTRACTION, EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED: '1' };

  it.each([
    ['share intent', SHARE],
    ['share intent and async extraction', ASYNC_EXTRACTION],
    ['share intent, async extraction and push', PUSH],
    [
      'the Naver profile with share, async extraction, push and list import',
      { ...PUSH, EXPO_PUBLIC_PINPOP_PLACE_PROFILE: 'NAVER_V1', EXPO_PUBLIC_PINPOP_NAVER_BOOKMARK_IMPORT_ENABLED: '1' },
    ],
  ])('is still applied by the whole app config with %s on', async (_label, flags) => {
    const write = vi.spyOn(IOSConfig.Locales, 'setLocalesAsync').mockRejectedValue(new Error('stop'));
    for (const [key, value] of Object.entries({ ...BUILD_IDENTITY, ...flags })) vi.stubEnv(key, value);
    const build = () =>
      appConfig({ config: { ...structuredClone(baseConfig), _internal: { projectRoot: nativeRoot } } } as never);

    const off = build();
    expect(off.ios?.infoPlist).not.toHaveProperty('CFBundleDevelopmentRegion');
    expect(off).not.toHaveProperty('locales');

    vi.stubEnv(FLAG, '1');
    const on = build();
    expect(on.ios?.infoPlist).toEqual(off.ios?.infoPlist);
    expect(on).not.toHaveProperty('locales');
    // 이 단계가 가장 나중에 등록되므로 project 단계 가운데 가장 먼저 실행되고, 쓰기 실패로 거기서 멈춘다.
    const run = modsOf(on)?.ios?.xcodeproj;
    expect(run).toBeTypeOf('function');
    await expect(run!({ ...on, modRequest: { projectRoot: '/project' }, modResults: {} })).rejects.toThrow('stop');
    expect(write).toHaveBeenCalledTimes(1);
    expect(write.mock.calls[0]?.[0]).toEqual({ locales: { ko: korean, en: english } });
  });

  it('reaches that final step on every path of the app config and never sets the cross-platform locales key', () => {
    const finalize = appConfigSource.slice(
      appConfigSource.indexOf('function finalizeNativeConfig('),
      appConfigSource.indexOf('function withSingleAndroidShareIntent('),
    );
    expect(finalize).toContain(
      `  return createIosSystemLocalizationConfig(\n    mapConfigured,\n    process.env.${FLAG},\n  );\n}`,
    );
    const exported = appConfigSource.slice(appConfigSource.indexOf('export default ('));
    expect(exported.match(/^\s*return /gm)).toHaveLength(3);
    expect(exported.match(/return finalizeNativeConfig\(/g)).toHaveLength(3);
    expect(appConfigSource).not.toMatch(/^\s*locales:/m);
  });
});

describe('share extension config with the English mode flag', () => {
  const parameters = ['https://api.pinpop.test', 'group.test', 'keychain.test', false, false, 'NAVER_V1', true];

  it.each([
    ['without local networking', false],
    ['with local networking', true],
  ])('adds one top-level flag key and nothing else when the flag is on (%s)', (_label, localNetworking) => {
    const { plugin } = loadSharePlugin();
    const variant = [...parameters.slice(0, 3), localNetworking, ...parameters.slice(4)];
    const off = plugin.createShareIngestionPlist(...variant);
    const on = plugin.createShareIngestionPlist(...variant, true);

    expect(plugin.createShareIngestionPlist(...variant, false)).toBe(off);
    expect(off).not.toContain('PinPopEnglishModeEnabled');
    expect(on).toContain('<key>CFBundleDevelopmentRegion</key><string>$(DEVELOPMENT_LANGUAGE)</string>');
    expect(on).toContain('<key>CFBundleDisplayName</key><string>도토링크</string>');

    // key는 `NSExtension` dict 밖, 확장이 `Bundle.main`으로 읽는 최상위에 있어야 한다.
    const offLines = off.split('\n');
    const after = offLines.findIndex((line) => line.startsWith('  <key>PinPopKeychainGroup</key>'));
    expect(after).toBeGreaterThan(-1);
    expect(offLines.findIndex((line) => line.startsWith('  <key>NSExtension</key>'))).toBeGreaterThan(after);
    expect(on.split('\n')).toEqual([
      ...offLines.slice(0, after + 1),
      '  <key>PinPopEnglishModeEnabled</key><true/>',
      ...offLines.slice(after + 1),
    ]);
  });

  it('reads the same flag key in Swift that the plugin writes', () => {
    expect(presentationSource).toContain('Bundle.main.object(forInfoDictionaryKey: "PinPopEnglishModeEnabled") as? Bool == true');
    expect(pluginSource).toContain("'  <key>PinPopEnglishModeEnabled</key><true/>\\n'");
    expect(pluginSource).toContain(`process.env.${FLAG} === '1'`);
  });

  it('registers a localized display name per language in the extension target when the flag is on', async () => {
    vi.stubEnv(FLAG, '1');
    await withTemporaryDirectory(async (directory) => {
      const { files, target } = await loadSharePlugin().materializeInto(directory);
      expect(files.assetDirectories).toEqual([
        'ShareSquirrel.png',
        'KakaoOTFRegular.otf',
        'KakaoOTFBold.otf',
        'LocalizedName/ko.lproj/InfoPlist.strings',
        'LocalizedName/en.lproj/InfoPlist.strings',
      ]);
      expect(fs.readFileSync(path.join(target, 'LocalizedName', 'ko.lproj', 'InfoPlist.strings'), 'utf8')).toBe(
        'CFBundleDisplayName = "도토링크";\n',
      );
      expect(fs.readFileSync(path.join(target, 'LocalizedName', 'en.lproj', 'InfoPlist.strings'), 'utf8')).toBe(
        'CFBundleDisplayName = "Dotolink";\n',
      );
      // host의 Expo locale 파일(`<언어>.lproj/InfoPlist.strings`)과 같은 경로 문자열이면 file reference가 섞인다.
      for (const file of files.assetDirectories) expect(file).not.toMatch(/^[a-z]+\.lproj\//);
      const plist = fs.readFileSync(path.join(target, 'Info.plist'), 'utf8');
      expect(plist).toContain('<key>CFBundleDevelopmentRegion</key><string>$(DEVELOPMENT_LANGUAGE)</string>');
      expect(plist).toContain('  <key>PinPopEnglishModeEnabled</key><true/>\n');
    });
  });

  it.each([
    ['a double quote', 'Doto"link'],
    ['a backslash', 'Doto\\link'],
    ['a line break', 'Doto\nlink'],
    ['an empty value', ''],
    ['a value that is not text', 7],
    ['a missing value', undefined],
  ])('refuses %s as a localized extension name', async (_label, value) => {
    vi.stubEnv(FLAG, '1');
    const pluginFs = {
      ...fs,
      promises: {
        ...fs.promises,
        readFile: async (file: string, encoding: 'utf8') =>
          file.endsWith(path.join('locales', 'en.json'))
            ? JSON.stringify({ CFBundleDisplayName: value })
            : fs.promises.readFile(file, encoding),
      },
    };
    await withTemporaryDirectory(async (directory) => {
      await expect(loadSharePlugin(pluginFs).materializeInto(directory)).rejects.toThrow(
        'PinPop share extension localized name is invalid',
      );
    });
  });

  it.each([undefined, '0', 'true'])('leaves the extension target as before when the flag is %j', async (flag) => {
    if (flag !== undefined) vi.stubEnv(FLAG, flag);
    await withTemporaryDirectory(async (directory) => {
      const { files, target } = await loadSharePlugin().materializeInto(directory);
      expect(files.assetDirectories).toEqual(['ShareSquirrel.png', 'KakaoOTFRegular.otf', 'KakaoOTFBold.otf']);
      expect(fs.existsSync(path.join(target, 'LocalizedName'))).toBe(false);
      const plist = fs.readFileSync(path.join(target, 'Info.plist'), 'utf8');
      expect(plist).toContain('<key>CFBundleDevelopmentRegion</key><string>$(DEVELOPMENT_LANGUAGE)</string>');
      expect(plist).not.toContain('PinPopEnglishModeEnabled');
    });
  });
});

describe('share extension English text', () => {
  const table = englishTable();
  const tableBlock = englishTableBlock();
  const koreanLiterals = [
    ...swiftStringLiterals(presentationSource.replace(tableBlock, '')),
    ...swiftStringLiterals(controllerSource),
  ].filter((literal) => HANGUL.test(literal));

  it('has an English phrase for every Korean phrase the extension shows or announces', () => {
    expect(koreanLiterals.length).toBeGreaterThanOrEqual(19);
    const keys = new Set(table.map(([source]) => source));
    expect([...new Set(koreanLiterals)].filter((literal) => !keys.has(literal))).toEqual([]);
    expect(table.map(([source]) => source).filter((source) => !koreanLiterals.includes(source))).toEqual([]);
    expect(keys.size).toBe(table.length);
  });

  it('leaves no Korean in any English phrase', () => {
    for (const [source, target] of table) {
      expect(source).toMatch(HANGUL);
      expect(target).not.toMatch(HANGUL);
      expect(target.trim()).toBe(target);
      expect(target.length).toBeGreaterThan(0);
    }
  });

  it('keeps every English title that shares the card with a message short enough for its single line', () => {
    const titles = [
      ...[...controllerSource.matchAll(/titleLabel\.text = "([^"]+)"/g)].map((match) => match[1]!),
      ...[...controllerSource.matchAll(/let title = ready \? "([^"]+)" : "([^"]+)"/g)].flatMap((match) => [
        match[1]!,
        match[2]!,
      ]),
    ];
    expect(titles).toHaveLength(12);
    // 본문 없이 보이는 제목은 여러 줄로 그려진다.
    const wrapsAlone = ['현재 TikTok 링크를 가져올 수 없어요.', '현재 YouTube 링크를 가져올 수 없어요.'];
    expect(titles).toEqual(expect.arrayContaining(wrapsAlone));
    // 본문과 함께 보이는 제목은 한 줄이고 가장 좁은 화면(375pt)에서 폭이 221pt다. 글자 수는 폭의 근사치일
    // 뿐이라, 문구를 바꾸면 확장의 글꼴(KakaoOTFBold 16pt)로 폭을 다시 재야 한다. 26자는 측정한 제목 가운데
    // 가장 넓은 `Share the Naver link again`(191.6pt)의 길이다.
    for (const title of titles.filter((item) => !wrapsAlone.includes(item))) {
      const english = translated(title, table);
      expect(english).not.toMatch(HANGUL);
      expect(english.length, english).toBeLessThanOrEqual(26);
    }
  });

  it('lists a longer phrase before any phrase it contains, so joined announcements translate whole', () => {
    table.forEach(([source], index) => {
      for (const [later] of table.slice(index + 1)) expect(later.includes(source)).toBe(false);
    });
    for (const [first, firstEnglish] of table) {
      for (const [second, secondEnglish] of table) {
        expect(translated(`${first}. ${second}`, table)).toBe(`${firstEnglish}. ${secondEnglish}`);
        expect(translated(`${first} ${second}`, table)).toBe(`${firstEnglish} ${secondEnglish}`);
      }
    }
  });

  it('keeps the wording of an already English text', () => {
    for (const [, target] of table) expect(translated(target, table)).toBe(target);
  });

  // 아래 Swift 조각은 이 저장소의 자동 검사에서 실행되지 않는다. 주석을 뺀 코드가 한 글자라도 바뀌면
  // 실패하게 해서, 고친 사람이 work item이 요구하는 실행 기록(선호 언어 목록별 결과와 완료 판정)을
  // 다시 남기게 한다.
  const presentationCode = swiftCode(presentationSource);
  const controllerCode = swiftCode(controllerSource);

  it('follows the first Korean or English preferred language and defaults to Korean', () => {
    expect(occurrences(presentationCode, `  static let usesEnglish: Bool = {
    guard Bundle.main.object(forInfoDictionaryKey: "PinPopEnglishModeEnabled") as? Bool == true else { return false }
    for language in Locale.preferredLanguages {
      let primary = language.split(separator: "-").first.map { $0.lowercased() } ?? ""
      if primary == "ko" { return false }
      if primary == "en" { return true }
    }
    return false
  }()
`)).toBe(1);
    expect(occurrences(presentationCode, 'usesEnglish')).toBe(3);
  });

  it('substitutes whole phrases first, then every phrase inside a joined text, and only in English', () => {
    expect(occurrences(presentationCode, `  static func translated(_ text: String) -> String {
    if let exact = english.first(where: { $0.korean == text }) { return exact.english }
    return english.reduce(text) { result, pair in result.replacingOccurrences(of: pair.korean, with: pair.english) }
  }
`)).toBe(1);
    expect(occurrences(presentationCode, `  static func displayed(_ text: String) -> String {
    usesEnglish ? translated(text) : text
  }
`)).toBe(1);
  });

  it('translates at the label, the button and the one announce point only', () => {
    expect(occurrences(controllerCode, `private final class ShareLabel: UILabel {
  override var text: String? {
    get { super.text }
    set { super.text = newValue.map(SharePresentation.displayed) }
  }
}
`)).toBe(1);
    expect(occurrences(controllerCode, `private final class ShareButton: UIButton {
  override func setTitle(_ title: String?, for state: UIControl.State) {
    super.setTitle(title.map(SharePresentation.displayed), for: state)
  }
}
`)).toBe(1);
    expect(occurrences(controllerCode, `  private func announce(_ text: String) {
    if UIAccessibility.isVoiceOverRunning {
      UIAccessibility.post(notification: .announcement, argument: SharePresentation.displayed(text))
    }
  }
`)).toBe(1);
    expect(occurrences(controllerCode, '  private let titleLabel: UILabel = ShareLabel()\n')).toBe(1);
    expect(occurrences(controllerCode, '  private let message: UILabel = ShareLabel()\n')).toBe(1);
    expect(occurrences(controllerCode, '  private let closeButton: UIButton = ShareButton(type: .system)\n')).toBe(1);
    expect(occurrences(controllerCode, 'SharePresentation.displayed')).toBe(3);
    expect(occurrences(controllerCode, 'UIAccessibility.post(')).toBe(1);
    expect(occurrences(controllerCode, 'UILabel()')).toBe(0);
    expect(occurrences(controllerCode, 'UIButton(')).toBe(0);
  });

  it('maps the English accepted announcement back to the original before judging completion', () => {
    expect(occurrences(presentationCode, `  static func original(_ text: String) -> String {
    usesEnglish && text == translated(acceptedAnnouncement) ? acceptedAnnouncement : text
  }
`)).toBe(1);
    expect(occurrences(presentationCode, `  mutating func announcementDidFinish(_ text: String, successfully: Bool) {
    let text = Self.original(text)
    if successfully && text == Self.acceptedAnnouncement {
      announcementFinished = true
    }
  }
`)).toBe(1);
    expect(occurrences(presentationCode, 'announcementFinished = true')).toBe(1);
  });

  it('keeps the Korean assignments other checks pin and stays inside the extension boundary', () => {
    expect(controllerSource).toContain('closeButton.setTitle("닫기", for: .normal)');
    expect(controllerSource).toContain('titleLabel.text = "링크 수집 완료!"');
    expect(presentationSource).toContain('static let loadingTitle = "공유하고 있어요…"');
    for (const source of [controllerSource, presentationSource]) {
      expect(source).not.toMatch(/React|Expo|Metro|UIApplication|openURL/);
    }
  });
});
