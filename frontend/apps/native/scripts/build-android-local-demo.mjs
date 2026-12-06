import { spawnSync } from 'node:child_process';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { resolve } from 'node:path';

const nativeRoot = fileURLToPath(new URL('../', import.meta.url));
const require = createRequire(import.meta.url);

export function localDemoBuildPlan(environment, args = []) {
  if (args.length !== 0 ||
      (environment.PINPOP_NATIVE_BUILD_TARGET !== undefined && environment.PINPOP_NATIVE_BUILD_TARGET !== 'android-local-demo') ||
      ['EAS_BUILD', 'EAS_BUILD_PROFILE', 'EAS_BUILD_ID', 'EAS_BUILD_PLATFORM', 'EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO'].some(key => environment[key] !== undefined) ||
      ['PINPOP_EMBEDDED_DEV_BUNDLE', 'EXTRA_PACKAGER_ARGS', 'SKIP_BUNDLING'].some(key => environment[key])) {
    throw new Error('Android local demo accepts no arguments, distribution settings or bundle overrides.');
  }
  return {
    environment: {
      ...environment,
      PINPOP_NATIVE_BUILD_TARGET: 'android-local-demo',
      NODE_ENV: 'production',
      EXPO_OS: 'android',
      EXPO_NO_DOTENV: '1',
      CI: '1',
    },
    commands: [
      { command: process.execPath, args: [require.resolve('expo/bin/cli'), 'prebuild', '--platform', 'android', '--no-install'], cwd: nativeRoot },
      { command: './gradlew', args: [':app:assembleRelease', '--console=plain'], cwd: resolve(nativeRoot, 'android') },
    ],
  };
}

export function buildAndroidLocalDemo(environment = process.env, args = process.argv.slice(2), run = spawnSync) {
  const plan = localDemoBuildPlan(environment, args);
  for (const step of plan.commands) {
    const result = run(step.command, step.args, { cwd: step.cwd, env: plan.environment, stdio: 'inherit' });
    if (result.error || result.status !== 0) throw new Error('Android local demo build failed.');
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try { buildAndroidLocalDemo(); }
  catch (error) { console.error(error.message); process.exitCode = 1; }
}
