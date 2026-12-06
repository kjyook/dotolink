const { withAppBuildGradle } = require('expo/config-plugins');

const begin = '// BEGIN PinPop Android Play unsigned bundle';
const end = '// END PinPop Android Play unsigned bundle';

function parseAndroidPlayVersionCode(value) {
  if (value === undefined) return 1;
  const parsed = typeof value === 'string' ? Number(value) : NaN;
  if (typeof value !== 'string' || !/^[1-9][0-9]*$/.test(value) ||
      !Number.isSafeInteger(parsed) || parsed > 2100000000 || String(parsed) !== value) {
    throw new Error('Android Play versionCode must be a canonical integer from 1 to 2100000000.');
  }
  return parsed;
}

function configurePlayUnsignedGradle(source, enabled, versionCode = 1) {
  const selectedVersion = parseAndroidPlayVersionCode(String(versionCode));
  const start = source.indexOf(begin);
  const finish = source.indexOf(end);
  if (start !== -1 || finish !== -1) {
    if (start === -1 || finish < start || source.indexOf(begin, start + begin.length) !== -1 ||
        source.indexOf(end, finish + end.length) !== -1) {
      throw new Error('Invalid Android Play bundle guard markers');
    }
    source = source.slice(0, start) + source.slice(finish + end.length);
  }
  return `${source.trimEnd()}

${begin}
def pinpopPlayBundleGenerated = ${enabled}
def pinpopPlayBundleRequested = System.getenv('PINPOP_NATIVE_BUILD_TARGET') == 'android-play-unsigned'
def pinpopPlayVersionInput = System.getenv('PINPOP_ANDROID_PLAY_VERSION_CODE')
def pinpopPlayVersionRequested = pinpopPlayVersionInput == null ? '1' : pinpopPlayVersionInput
if (pinpopPlayBundleGenerated != pinpopPlayBundleRequested) {
    throw new GradleException('PinPop Play bundle target changed; run a fresh prebuild.')
}
if ((!pinpopPlayBundleRequested && pinpopPlayVersionInput != null) ||
    (pinpopPlayBundleGenerated && pinpopPlayVersionRequested != '${selectedVersion}')) {
    throw new GradleException('PinPop Play bundle versionCode changed or mixed targets; run a fresh prebuild.')
}
if (pinpopPlayBundleGenerated) {
    def androidConfig = extensions.getByName('android')
    def reactConfig = extensions.getByName('react')
    androidConfig.buildTypes.release.signingConfig = null
    gradle.taskGraph.whenReady { graph ->
        def bundle = graph.allTasks.find { it.path == ':app:createBundleReleaseJsAndAssets' }
        def otherVariants = graph.allTasks.any {
            it.project == project && (it.name ==~ /(?i)(assemble|install|uninstall|publish).*/ ||
                it.name ==~ /(?i)bundle(?!Release(?:Resources)?$).*/)
        }
        if (System.getenv('NODE_ENV') != 'production' || System.getenv('EXPO_OS') != 'android' ||
            !graph.hasTask(':app:bundleRelease') || otherVariants ||
            bundle == null || !bundle.enabled || bundle.devEnabled.get() ||
            !bundle.extraPackagerArgs.get().isEmpty() || bundle.bundleCommand.get() != 'export:embed' ||
            reactConfig.debuggableVariants.get().any { it.equalsIgnoreCase('release') } ||
            androidConfig.buildTypes.release.debuggable ||
            androidConfig.buildTypes.release.signingConfig != null ||
            androidConfig.defaultConfig.applicationId != 'com.sm17.dotolink' ||
            androidConfig.defaultConfig.versionCode != ${selectedVersion} ||
            androidConfig.defaultConfig.targetSdkVersion.apiLevel < 36) {
            throw new GradleException('PinPop Play bundle requires unsigned bundleRelease with embedded production JS.')
        }
    }
}
${end}
`;
}

function withAndroidPlayUnsignedBuild(config, { enabled, versionCode = 1 }) {
  return withAppBuildGradle(config, mod => {
    if (mod.modResults.language !== 'groovy') throw new Error('Expected generated Android Groovy build');
    mod.modResults.contents = configurePlayUnsignedGradle(mod.modResults.contents, enabled, versionCode);
    return mod;
  });
}

module.exports = { parseAndroidPlayVersionCode, configurePlayUnsignedGradle, withAndroidPlayUnsignedBuild };
