'use strict';

const { withAppBuildGradle, withAndroidManifest, AndroidConfig } = require('expo/config-plugins');
const BEGIN = '// BEGIN PINPOP ANDROID LOCAL DEMO';
const END = '// END PINPOP ANDROID LOCAL DEMO';

function buildGuard(enabled, inputProfile) {
  if (inputProfile !== undefined && (!enabled || inputProfile !== 'root-env-https-v1')) throw new Error('Invalid Android demo input profile');
  return `${BEGIN}
// A fresh standard prebuild replaces this marker too, preventing either stale-target direction.
def pinpopAndroidLocalDemoGenerated = ${enabled ? 'true' : 'false'}
def pinpopAndroidLocalDemoGeneratedProfile = '${inputProfile || ''}'
if (pinpopAndroidLocalDemoGeneratedProfile != (System.getenv('PINPOP_ANDROID_LOCAL_DEMO_INPUT_PROFILE') ?: '')) {
    throw new GradleException('PinPop Android input profile changed; run a fresh prebuild.')
}
def pinpopAndroidLocalDemoRequested = System.getenv('PINPOP_NATIVE_BUILD_TARGET') == 'android-local-demo'
if (pinpopAndroidLocalDemoGenerated != pinpopAndroidLocalDemoRequested) {
    throw new GradleException('PinPop Android build target changed; run a fresh prebuild.')
}
if (pinpopAndroidLocalDemoGenerated) {
    if (System.getenv('NODE_ENV') != 'production' || System.getenv('EXPO_OS') != 'android' ||
        ['EAS_BUILD', 'EAS_BUILD_PROFILE', 'EAS_BUILD_ID', 'EAS_BUILD_PLATFORM', 'EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO'].any { System.getenv(it) != null } ||
        ['PINPOP_EMBEDDED_DEV_BUNDLE', 'EXTRA_PACKAGER_ARGS', 'SKIP_BUNDLING'].any { System.getenv(it) }) {
        throw new GradleException('PinPop Android local demo requires a local production bundle without overrides.')
    }
    def pinpopAndroidConfig = extensions.getByName('android')
    def pinpopReactConfig = extensions.getByName('react')
    gradle.taskGraph.whenReady { graph ->
        def bundle = graph.allTasks.find { it.path == ':app:createBundleReleaseJsAndAssets' }
        def names = graph.allTasks.collect { it.name.toLowerCase() }
        if (names.any { it.matches('.*debug(?!symbols|metadata).*') || it == 'bundle' || it == 'bundlerelease' || it.endsWith('releasebundle') || it.startsWith('publish') || it.startsWith('install') || it.startsWith('uninstall') } ||
            !graph.hasTask(':app:assembleRelease') || bundle == null || !graph.hasTask(bundle) || !bundle.enabled ||
            bundle.devEnabled.get() || !bundle.extraPackagerArgs.get().isEmpty() || bundle.bundleCommand.get() != 'export:embed' ||
            pinpopAndroidConfig.buildTypes.release.debuggable || pinpopReactConfig.debuggableVariants.get().any { it.equalsIgnoreCase('release') } ||
            pinpopAndroidConfig.defaultConfig.applicationId != 'com.anonymous.xnative' ||
            pinpopAndroidConfig.buildTypes.release.signingConfig != pinpopAndroidConfig.signingConfigs.debug) {
            throw new GradleException('PinPop Android local demo supports only assembleRelease with embedded non-debug JS and its local identity.')
        }
    }
}
${END}`;
}

function installBuildGuard(source, enabled, inputProfile) {
  const start = source.indexOf(BEGIN);
  if (start >= 0) {
    const end = source.indexOf(END, start);
    if (end < 0 || source.indexOf(BEGIN, start + BEGIN.length) >= 0) throw new Error('Malformed Android demo build guard');
    source = source.slice(0, start) + source.slice(end + END.length).replace(/^\n/, '');
  }
  return source.trimEnd() + '\n\n' + buildGuard(enabled, inputProfile) + '\n';
}

function configureCallback(manifest, enabled, inputProfile) {
  if (inputProfile !== undefined && (!enabled || inputProfile !== 'root-env-https-v1')) throw new Error('Invalid Android demo input profile');
  const activity = AndroidConfig.Manifest.getMainActivityOrThrow(manifest);
  // This exact development scheme is owned by the local target. A normal prebuild removes it.
  const filters = (activity['intent-filter'] ?? []).filter(filter =>
    !filter.data?.some(data => data.$['android:scheme'] === 'pinpop-dev' ||
      (data.$['android:scheme'] === 'https' && data.$['android:host'] === 'dotolink.example' && data.$['android:path'] === '/auth/kakao/native')));
  if (enabled) filters.push({
    ...(inputProfile ? { $: { 'android:autoVerify': 'true' } } : {}),
    action: [{ $: { 'android:name': 'android.intent.action.VIEW' } }],
    category: [
      { $: { 'android:name': 'android.intent.category.DEFAULT' } },
      { $: { 'android:name': 'android.intent.category.BROWSABLE' } },
    ],
    data: [{ $: inputProfile
      ? { 'android:scheme': 'https', 'android:host': 'dotolink.example', 'android:path': '/auth/kakao/native' }
      : { 'android:scheme': 'pinpop-dev', 'android:host': 'auth', 'android:path': '/kakao/callback' } }],
  });
  activity['intent-filter'] = filters;
  return manifest;
}

const withAndroidLocalDemoBuild = (config, { enabled, inputProfile }) => {
  config = withAndroidManifest(config, mod => {
    mod.modResults = configureCallback(mod.modResults, enabled, inputProfile);
    return mod;
  });
  return withAppBuildGradle(config, mod => {
    if (mod.modResults.language !== 'groovy') throw new Error('Expected generated Android Groovy build');
    mod.modResults.contents = installBuildGuard(mod.modResults.contents, enabled, inputProfile);
    return mod;
  });
};

module.exports = { withAndroidLocalDemoBuild, installBuildGuard, configureCallback, buildGuard };
