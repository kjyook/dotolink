'use strict';

const fs = require('node:fs');
const path = require('node:path');
const {
  withDangerousMod,
  withEntitlementsPlist,
  withFinalizedMod,
  withInfoPlist,
  withPlugins,
} = require('expo/config-plugins');

const TARGET = 'PinPopShareIngestion';
const BUNDLE = /^[A-Za-z0-9][A-Za-z0-9-]*(?:\.[A-Za-z0-9][A-Za-z0-9-]*)+$/;
const APPLE_TEAM_ID = /^[A-Z0-9]{10}$/;
// 영어 모드 플래그가 켜진 빌드에서만 쓰는 확장 표시 이름의 언어. 문구는 `locales/<언어>.json`에서 읽는다.
const SYSTEM_LANGUAGES = ['ko', 'en'];
// host도 `<언어>.lproj/InfoPlist.strings`를 등록한다. 경로 문자열이 같으면 Xcode project 도구가 host의
// file reference를 확장 타깃에 다시 쓰므로 확장 파일은 하위 폴더에 둔다. Xcode는 `.lproj` 폴더 이름만 보고
// 묶음의 `<언어>.lproj/`에 넣는다.
const LOCALIZED_NAME_DIRECTORY = 'LocalizedName';

function escapePlist(value) {
  return value.replaceAll('&', '&amp;').replaceAll('<', '&lt;');
}

function infoPlistStrings(entries) {
  return Object.entries(entries).map(([key, value]) => {
    if (typeof value !== 'string' || value.length === 0 || /["\\\r\n]/.test(value)) {
      throw new Error('PinPop share extension localized name is invalid');
    }
    return `${key} = "${value}";\n`;
  }).join('');
}

function plist(apiOrigin, appGroup, keychain, allowLocalNetworking, qualityEnabled = false, placeProfile = qualityEnabled ? 'QUALITY_V2' : 'LEGACY_V1', naverImportEnabled = false, englishModeEnabled = false) {
  if (!['LEGACY_V1', 'QUALITY_V2', 'NAVER_V1'].includes(placeProfile)) throw new Error('Invalid PinPop share ingestion profile');
  // 확장이 언어 규칙을 켤지 판단하는 key. 플래그가 꺼진 빌드의 Info.plist에는 넣지 않는다.
  const englishMode = englishModeEnabled === true ? '  <key>PinPopEnglishModeEnabled</key><true/>\n' : '';
  const localNetworking = allowLocalNetworking
    ? '  <key>NSAppTransportSecurity</key><dict><key>NSAllowsLocalNetworking</key><true/></dict>\n'
    : '';
  return `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>CFBundleDevelopmentRegion</key><string>$(DEVELOPMENT_LANGUAGE)</string>
  <key>CFBundleDisplayName</key><string>도토링크</string>
  <key>CFBundleExecutable</key><string>$(EXECUTABLE_NAME)</string>
  <key>CFBundleIdentifier</key><string>$(PRODUCT_BUNDLE_IDENTIFIER)</string>
  <key>CFBundleInfoDictionaryVersion</key><string>6.0</string>
  <key>CFBundleName</key><string>$(PRODUCT_NAME)</string>
  <key>CFBundlePackageType</key><string>XPC!</string>
  <key>CFBundleShortVersionString</key><string>$(MARKETING_VERSION)</string>
  <key>CFBundleVersion</key><string>$(CURRENT_PROJECT_VERSION)</string>
  <key>PinPopShareIngestionProfile</key><string>${placeProfile}</string>
  <key>PinPopQualityExtractionEnabled</key><${qualityEnabled === true ? 'true' : 'false'}/>
  <key>PinPopNaverBookmarkImportEnabled</key><${naverImportEnabled === true && placeProfile === 'NAVER_V1' ? 'true' : 'false'}/>
  <key>PinPopApiOrigin</key><string>${escapePlist(apiOrigin)}</string>
  <key>PinPopAppGroup</key><string>${escapePlist(appGroup)}</string>
  <key>PinPopKeychainGroup</key><string>${escapePlist(keychain)}</string>
${englishMode}${localNetworking}  <key>NSExtension</key><dict>
    <key>NSExtensionShareWantsFullScreenPresentation</key><true/>
    <key>NSExtensionAttributes</key><dict>
      <key>NSExtensionActivationRule</key><dict>
        <key>NSExtensionActivationSupportsText</key><true/>
        <key>NSExtensionActivationSupportsWebURLWithMaxCount</key><integer>1</integer>
        <key>NSExtensionActivationSupportsWebPageWithMaxCount</key><integer>1</integer>
        <key>NSExtensionActivationSupportsAttachmentsWithMaxCount</key><integer>0</integer>
        <key>NSExtensionActivationSupportsFileWithMaxCount</key><integer>0</integer>
        <key>NSExtensionActivationSupportsImageWithMaxCount</key><integer>0</integer>
        <key>NSExtensionActivationSupportsMovieWithMaxCount</key><integer>0</integer>
      </dict>
    </dict>
    <key>NSExtensionPointIdentifier</key><string>com.apple.share-services</string>
    <key>NSExtensionPrincipalClass</key><string>$(PRODUCT_MODULE_NAME).ShareViewController</string>
  </dict>
</dict></plist>
`;
}

function entitlements(appGroup, keychain) {
  return `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>com.apple.security.application-groups</key><array><string>${escapePlist(appGroup)}</string></array>
  <key>keychain-access-groups</key><array><string>${escapePlist(keychain)}</string></array>
</dict></plist>
`;
}

function shareMarketingVersion(value) {
  if (typeof value !== 'string' || value.length > 32 || value.trim() !== value ||
      !/^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$/.test(value) ||
      value.split('.').some(part => Number(part) > 2147483647)) {
    throw new Error('Host and share extension require the same canonical marketing version');
  }
  return value;
}

function assertShareMarketingVersion(source, extensionBundle, version) {
  const blocks = [...source.matchAll(/buildSettings = \{([^{}]*)\};/g)]
    .map(match => match[1]).filter(block => block.includes(`PRODUCT_BUNDLE_IDENTIFIER = "${extensionBundle}";`));
  if (blocks.length !== 2 || blocks.some(block =>
      block.match(/MARKETING_VERSION = "?([^";]+)"?;/)?.[1] !== shareMarketingVersion(version))) {
    throw new Error('Share extension marketing version differs from host');
  }
}

function withPinPopShareIngestion(config, options) {
  const placeProfile = options?.placeProfile === undefined
    ? options?.qualityEnabled === true ? 'QUALITY_V2' : 'LEGACY_V1'
    : options.placeProfile;
  if (!['LEGACY_V1', 'QUALITY_V2', 'NAVER_V1'].includes(placeProfile)) throw new Error('Invalid PinPop share ingestion profile');
  if (
    options == null ||
    !BUNDLE.test(options.bundleIdentifier) ||
    options.bundleIdentifier.toLowerCase().includes('anonymous') ||
    !APPLE_TEAM_ID.test(options.teamId)
  ) {
    throw new Error(
      'PinPop async extraction requires a non-placeholder iOS bundle identifier and Apple team ID',
    );
  }
  let origin;
  try {
    origin = new URL(options.apiOrigin);
  } catch {
    throw new Error('PinPop async extraction API origin is invalid');
  }
  const loopback = ['localhost', '127.0.0.1', '[::1]'].includes(origin.hostname);
  if (
    origin.origin !== options.apiOrigin ||
    origin.pathname !== '/' ||
    origin.username ||
    origin.password ||
    (origin.protocol !== 'https:' && !(loopback && origin.protocol === 'http:'))
  ) {
    throw new Error('PinPop async extraction API origin must be exact HTTPS (or disposable loopback)');
  }

  const extensionBundle = `${options.bundleIdentifier}.shareIngestion`;
  const appGroup = `group.${options.bundleIdentifier}.share-ingestion`;
  const keychain = `$(AppIdentifierPrefix)${options.bundleIdentifier}.share-ingestion`;
  const englishModeEnabled = process.env.EXPO_PUBLIC_PINPOP_ENGLISH_MODE_ENABLED === '1';
  const localizedNames = englishModeEnabled
    ? SYSTEM_LANGUAGES.map(language => ({
      language,
      file: `${LOCALIZED_NAME_DIRECTORY}/${language}.lproj/InfoPlist.strings`,
    }))
    : [];
  const files = {
    swiftFiles: [
      'ShareContract.swift',
      'ShareVault.swift',
      'ShareClient.swift',
      'ShareViewController.swift',
      'SharePresentation.swift',
      'ImportHandoffContract.swift',
      'ImportHandoffVault.swift',
      'PinPopImportHandoffStore.swift',
    ],
    intentFiles: [],
    assetDirectories: ['ShareSquirrel.png', ...localizedNames.map(entry => entry.file)],
    sharedFiles: { swiftFiles: [] },
  };

  const withFiles = (input) =>
    withDangerousMod(input, [
      'ios',
      async (mod) => {
        const root = mod.modRequest.projectRoot;
        const target = path.join(mod.modRequest.platformProjectRoot, TARGET);
        await fs.promises.mkdir(target, { recursive: true });
        for (const file of files.swiftFiles) {
          const source = file === 'PinPopImportHandoffStore.swift'
            ? path.join(root, 'modules', 'pinpop-share-ingestion', 'ios', file)
            : path.join(root, 'ios-share-extension', file);
          await fs.promises.copyFile(
            source,
            path.join(target, file),
          );
        }
        const resources = {
          'ShareSquirrel.png': 'assets/share-extension/squirrel-link.png',
        };
        for (const [file, source] of Object.entries(resources)) {
          await fs.promises.copyFile(path.join(root, source), path.join(target, file));
        }
        for (const { language, file } of localizedNames) {
          const strings = JSON.parse(
            await fs.promises.readFile(path.join(root, 'locales', `${language}.json`), 'utf8'),
          );
          await fs.promises.mkdir(path.join(target, path.dirname(file)), { recursive: true });
          await fs.promises.writeFile(
            path.join(target, file),
            infoPlistStrings({ CFBundleDisplayName: strings.CFBundleDisplayName }),
            'utf8',
          );
        }
        await fs.promises.writeFile(
          path.join(target, 'Info.plist'),
          plist(options.apiOrigin, appGroup, keychain, loopback && origin.protocol === 'http:', options.qualityEnabled === true, placeProfile,
            process.env.EXPO_PUBLIC_PINPOP_NAVER_BOOKMARK_IMPORT_ENABLED === '1', englishModeEnabled),
          'utf8',
        );
        await fs.promises.writeFile(
          path.join(target, `${TARGET}.entitlements`),
          entitlements(appGroup, keychain),
          'utf8',
        );
        return mod;
      },
    ]);

  const withProject = (input) => {
    const { withShareExtensionXcodeProject } = require(
      'expo-sharing/plugin/build/ios/withShareExtensionXcodeProject.js',
    );
    return withShareExtensionXcodeProject(input, {
      targetName: TARGET,
      bundleIdentifier: extensionBundle,
      deploymentTarget: '16.4',
      activationRule: {},
      shareExtensionFiles: files,
    });
  };

  const withHostEntitlements = (input) =>
    withEntitlementsPlist(input, (mod) => {
      const groups = new Set([
        ...(mod.modResults['com.apple.security.application-groups'] ?? []),
        appGroup,
      ]);
      const keychains = new Set([
        // SecureStore calls without an accessGroup use the FIRST entitlement.
        // Never make the extension's shared grant group the host's default vault.
        `$(AppIdentifierPrefix)${options.bundleIdentifier}`,
        ...(mod.modResults['keychain-access-groups'] ?? []),
        keychain,
      ]);
      mod.modResults['com.apple.security.application-groups'] = [...groups];
      mod.modResults['keychain-access-groups'] = [...keychains];
      return mod;
    });

  const withHostConfiguration = (input) =>
    withInfoPlist(input, (mod) => {
      mod.modResults.CFBundleDisplayName = '도토링크';
      mod.modResults.CFBundleShortVersionString = shareMarketingVersion(config.version);
      mod.modResults.PinPopShareAppGroup = appGroup;
      mod.modResults.PinPopShareKeychainGroup = keychain;
      mod.modResults.PinPopShareIngestionProfile = placeProfile;
      return mod;
    });

  const withExtensionSettings = (input) =>
    withFinalizedMod(input, [
      'ios',
      async (mod) => {
        const projectName = mod.modRequest.projectName;
        const projectFile = path.join(
          mod.modRequest.platformProjectRoot,
          `${projectName}.xcodeproj`,
          'project.pbxproj',
        );
        const source = await fs.promises.readFile(projectFile, 'utf8');
        assertShareMarketingVersion(source, extensionBundle, config.version);
        const productLine = `\t\t\t\tPRODUCT_BUNDLE_IDENTIFIER = "${extensionBundle}";\n`;
        const teamLine = `\t\t\t\tDEVELOPMENT_TEAM = ${options.teamId};\n`;
        const matches = source.split(productLine).length - 1;
        if (
          matches !== 2 ||
          source.includes('APPLICATION_EXTENSION_API_ONLY = YES;')
        ) {
          throw new Error('PinPop share extension build settings are not canonical');
        }
        const updated = source.replaceAll(
          productLine,
          `${productLine}\t\t\t\tAPPLICATION_EXTENSION_API_ONLY = YES;\n${teamLine}`,
        );
        await fs.promises.writeFile(projectFile, updated, 'utf8');
        return mod;
      },
    ]);

  const configured = withPlugins(config, [
    withFiles,
    withProject,
    withHostEntitlements,
    withHostConfiguration,
    withExtensionSettings,
  ]);
  const extra = configured.extra ?? {};
  return {
    ...configured,
    extra: {
      ...extra,
      eas: {
        ...(extra.eas ?? {}),
        build: {
          experimental: {
            ios: {
              appExtensions: [{ targetName: TARGET, bundleIdentifier: extensionBundle }],
            },
          },
        },
      },
    },
  };
}

module.exports = { withPinPopShareIngestion, createShareIngestionPlist: plist, shareMarketingVersion, assertShareMarketingVersion };
