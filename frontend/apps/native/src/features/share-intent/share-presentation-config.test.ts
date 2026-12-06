import { createHash } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import appConfig from '../../../app.json';
import source from '../../../plugins/withPinPopShareIngestion.cjs?raw';

// Native intentionally has no Node type package; keep tool-only module shapes local.
type TestRequire = { (name: string): any; resolve(name: string): string };
const { createRequire } = require('node:module') as {
  createRequire(filename: string | URL): TestRequire;
};
const { fileURLToPath } = require('node:url') as { fileURLToPath(url: URL): string };
const os = require('node:os') as { tmpdir(): string };
const path = require('node:path') as { join(...parts: string[]): string; resolve(...parts: string[]): string };
const fs = require('node:fs') as {
  mkdtempSync(prefix: string): string;
  mkdirSync(path: string, options: { recursive: boolean }): void;
  readFileSync(path: string): Uint8Array;
  readFileSync(path: string, encoding: 'utf8'): string;
  existsSync(path: string): boolean;
  rmSync(path: string, options: { recursive: boolean; force: boolean }): void;
};

const nativeRoot = fileURLToPath(new URL('../../../', import.meta.url));
const nativeRequire = createRequire(path.join(nativeRoot, 'package.json'));
const expoRequire = createRequire(nativeRequire.resolve('expo/package.json'));
const digest = (file: string) => createHash('sha256').update(fs.readFileSync(file)).digest('hex');

describe('Share Extension presentation resources', () => {
  it('copies the approved transparent mascot and both fonts into registered Xcode resources', async () => {
    const temporary = fs.mkdtempSync(path.join(os.tmpdir(), 'pinpop-share-presentation-'));
    try {
      let materialize: (mod: unknown) => Promise<unknown> = async (mod) => mod;
      let files: { swiftFiles: string[]; assetDirectories: string[]; intentFiles: string[]; sharedFiles: { swiftFiles: string[] } } | undefined;
      const output = { exports: {} as { withPinPopShareIngestion: Function } };
      const noop = (config: unknown) => config;
      new Function('module', 'URL', 'require', source)(output, URL, (name: string) => {
        if (name === 'node:fs') return fs;
        if (name === 'node:path') return path;
        if (name === 'expo/config-plugins') return {
          withDangerousMod(config: unknown, [, action]: [string, typeof materialize]) {
            materialize = action;
            return config;
          },
          withFinalizedMod: noop, withInfoPlist: noop, withEntitlementsPlist: noop,
          withPlugins: (config: unknown, plugins: Function[]) => plugins.reduce((c, p) => p(c), config),
        };
        if (name.includes('withShareExtensionXcodeProject')) return {
          withShareExtensionXcodeProject(config: unknown, options: { shareExtensionFiles: typeof files }) {
            files = options.shareExtensionFiles;
            return config;
          },
        };
        throw new Error(`Unexpected dependency: ${name}`);
      });
      output.exports.withPinPopShareIngestion({}, {
        bundleIdentifier: 'com.pinpop.test', teamId: 'A1B2C3D4E5', apiOrigin: 'https://api.pinpop.test',
      });
      await materialize({ modRequest: { projectRoot: nativeRoot, platformProjectRoot: temporary } });
      const target = path.join(temporary, 'PinPopShareIngestion');
      const resources = {
        'ShareSquirrel.png': 'assets/share-extension/squirrel-link.png',
        'KakaoOTFRegular.otf': 'assets/fonts/KakaoOTFRegular.otf',
        'KakaoOTFBold.otf': 'assets/fonts/KakaoOTFBold.otf',
      };
      for (const [file, original] of Object.entries(resources)) {
        expect(files!.assetDirectories).toContain(file);
        expect(digest(path.join(target, file))).toBe(digest(path.join(nativeRoot, original)));
      }
      const plist = fs.readFileSync(path.join(target, 'Info.plist'), 'utf8');
      expect(plist).toContain('<key>UIAppFonts</key><array><string>KakaoOTFRegular.otf</string><string>KakaoOTFBold.otf</string></array>');
      expect(plist).toContain('<key>CFBundleDisplayName</key><string>도토링크</string>');
      const generated = expoRequire('@expo/plist').default.parse(plist);
      expect(generated.NSExtension).toEqual({
        NSExtensionShareWantsFullScreenPresentation: true,
        NSExtensionPointIdentifier: 'com.apple.share-services',
        NSExtensionPrincipalClass: '$(PRODUCT_MODULE_NAME).ShareViewController',
        NSExtensionAttributes: {
          NSExtensionActivationRule: {
            NSExtensionActivationSupportsText: true,
            NSExtensionActivationSupportsWebURLWithMaxCount: 1,
            NSExtensionActivationSupportsWebPageWithMaxCount: 1,
            NSExtensionActivationSupportsAttachmentsWithMaxCount: 0,
            NSExtensionActivationSupportsFileWithMaxCount: 0,
            NSExtensionActivationSupportsImageWithMaxCount: 0,
            NSExtensionActivationSupportsMovieWithMaxCount: 0,
          },
        },
      });
      expect(generated).not.toHaveProperty('NSExtensionShareWantsFullScreenPresentation');
      expect(generated.CFBundleIdentifier).toBe('$(PRODUCT_BUNDLE_IDENTIFIER)');
      expect(generated.PinPopAppGroup).toBe('group.com.pinpop.test.share-ingestion');
      expect(generated.PinPopKeychainGroup).toBe('$(AppIdentifierPrefix)com.pinpop.test.share-ingestion');
      expect(files!.swiftFiles).toContain('SharePresentation.swift');
      expect(fs.existsSync(path.join(target, 'SharePresentation.swift'))).toBe(true);
      // Exercise the installed Expo helper's actual PBXResourcesBuildPhase wiring.
      const { addBuildPhases } = nativeRequire('expo-sharing/plugin/build/ios/xcode/addBuildPhases.js');
      const phases: Array<{ names: string[]; type: string }> = [];
      const project = {
        addBuildPhase(names: string[], type: string) { phases.push({ names, type }); },
        getFirstTarget: () => ({ uuid: 'host' }),
        buildPhaseObject: () => ({ files: [] }),
        addToPbxBuildFileSection() {},
      };
      addBuildPhases(project, 'extension', 'PinPopShareIngestion', 'Embed Foundation Extensions',
        { target: 'host', uuid: 'product', basename: 'PinPopShareIngestion.appex', group: 'Products' }, files, temporary);
      expect(phases.find((phase) => phase.type === 'PBXResourcesBuildPhase')?.names).toEqual(Object.keys(resources));
    } finally {
      fs.rmSync(temporary, { recursive: true, force: true });
    }
  });

  it('generates the iOS AppIcon from the current app logo, independently of the share mascot', async () => {
    const { getIcons, generateUniversalIconAsync } = expoRequire('@expo/prebuild-config/build/plugins/icons/withIosIcons.js');
    expect(appConfig.expo.ios.icon).toBe('./assets/branding/app-logo.png');
    expect(getIcons(appConfig.expo)).toBe(appConfig.expo.icon);
    const temporary = fs.mkdtempSync(path.join(os.tmpdir(), 'pinpop-share-icon-'));
    try {
      fs.mkdirSync(path.join(temporary, 'Images.xcassets/AppIcon.appiconset'), { recursive: true });
      const entry = await generateUniversalIconAsync(nativeRoot, {
        icon: path.resolve(nativeRoot, getIcons(appConfig.expo)), cacheKey: 'share-branding-verification',
        iosNamedProjectRoot: temporary, platform: 'ios',
      });
      const bytes = fs.readFileSync(path.join(temporary, 'Images.xcassets/AppIcon.appiconset', entry.filename));
      expect(Array.from(bytes.subarray(0, 8))).toEqual([137, 80, 78, 71, 13, 10, 26, 10]);
      const header = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
      expect(header.getUint32(16)).toBe(1024);
      expect(header.getUint32(20)).toBe(1024);
      expect(entry.idiom).toBe('universal');
    } finally {
      fs.rmSync(temporary, { recursive: true, force: true });
    }
  }, 30_000);
});
