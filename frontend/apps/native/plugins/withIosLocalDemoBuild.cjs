'use strict';

const { withFinalizedMod } = require('expo/config-plugins');
const { readFileSync, writeFileSync } = require('node:fs');
const { join } = require('node:path');

const BEGIN = '# BEGIN PINPOP IOS LOCAL DEMO';
const END = '# END PINPOP IOS LOCAL DEMO';
const localDemoBuildGuard = `${BEGIN}
if [ "$CONFIGURATION" != "Release" ] || [ "$ACTION" = "install" ]; then
  echo "error: PinPop local demo supports local Release builds only (not Archive)." >&2
  exit 1
fi
case "$PLATFORM_NAME" in
  iphoneos|iphonesimulator) ;;
  *) echo "error: PinPop local demo is iOS-only." >&2; exit 1 ;;
esac
if [ -n "$EAS_BUILD" ] || [ -n "$EAS_BUILD_PROFILE" ] || [ -n "$EAS_BUILD_ID" ]; then
  echo "error: PinPop local demo cannot be built by EAS." >&2
  exit 1
fi
if [ "$PINPOP_NATIVE_BUILD_TARGET" != "ios-local-demo" ] || [ "$EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO" != "1" ] || [ "$NODE_ENV" != "production" ]; then
  echo "error: PinPop local demo requires matching build/runtime markers and NODE_ENV=production." >&2
  exit 1
fi
if [ -n "$PINPOP_EMBEDDED_DEV_BUNDLE" ] || [ -n "$EXTRA_PACKAGER_ARGS" ] || [ -n "$SKIP_BUNDLING" ]; then
  echo "error: PinPop local demo must embed a non-debug bundle without development overrides." >&2
  exit 1
fi
# Expo's generated absolute entry can preserve a different Unicode normalization
# form than APFS reports for a Korean checkout. A repository-relative entry is
# resolved after react-native-xcode.sh enters PROJECT_ROOT and is normalization-safe.
export ENTRY_FILE=index.ts
${END}`;

function installLocalDemoGuard(project) {
  const phases = project.hash.project.objects.PBXShellScriptBuildPhase;
  const bundlePhases = Object.values(phases).filter(
    (phase) => typeof phase === 'object' && phase.name === '"Bundle React Native code and images"',
  );
  if (bundlePhases.length !== 1) throw new Error('Expected one native app bundle phase');
  const phase = bundlePhases[0];
  let script = JSON.parse(phase.shellScript);
  if (script.includes(BEGIN)) {
    const start = script.indexOf(BEGIN);
    const end = script.indexOf(END, start);
    if (end < 0) throw new Error('Malformed local demo build guard');
    script = script.slice(0, start) + script.slice(end + END.length + 1);
  }
  const lines = script.split('\n');
  const invocations = lines.flatMap((line, index) =>
    line.includes('/scripts/react-native-xcode.sh') ? [index] : [],
  );
  if (invocations.length !== 1) throw new Error('Expected one React Native bundle invocation');
  // Expo sources .xcode.env.local twice. Check after BOTH imports, immediately
  // before bundling, so a leftover --dev true or socket shim cannot slip through.
  lines.splice(invocations[0], 0, localDemoBuildGuard);
  phase.shellScript = JSON.stringify(lines.join('\n'));
  phase.showEnvVarsInLog = 0;
  return project;
}

const withIosLocalDemoBuild = (config) =>
  withFinalizedMod(config, ['ios', async (mod) => {
    if (mod.modRequest.platform !== 'ios') throw new Error('PinPop local demo is iOS-only');
    // Expo rewrites its bundle phase after ordinary Xcode mods. The guard must
    // protect the final generated script, not an earlier discarded template.
    const file = join(mod.modRequest.platformProjectRoot, `${mod.modRequest.projectName}.xcodeproj`, 'project.pbxproj');
    let matches = 0;
    const source = readFileSync(file, 'utf8').replace(/shellScript = ("(?:\\.|[^"\\])*");/g, (line, serialized) => {
      if (!JSON.parse(serialized).includes('/scripts/react-native-xcode.sh')) return line;
      matches += 1;
      const phase = { name: '"Bundle React Native code and images"', shellScript: serialized };
      installLocalDemoGuard({ hash: { project: { objects: { PBXShellScriptBuildPhase: { bundle: phase } } } } });
      return `shellScript = ${phase.shellScript};`;
    });
    if (matches !== 1) throw new Error('Expected one finalized native app bundle phase');
    writeFileSync(file, source, 'utf8');
    return mod;
  }]);

module.exports = { withIosLocalDemoBuild, installLocalDemoGuard, localDemoBuildGuard };
