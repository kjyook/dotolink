import { readFileSync } from 'node:fs';

if (process.argv.length !== 6) {
  console.error('usage: validate-classifier-output.mjs <surfaces> <profiles> <mode> <breadth>');
  process.exit(2);
}

const [surfacesFile, profilesFile, modeFile, breadthFile] = process.argv.slice(2);
const allowedSurfaces = new Set(['backend', 'web', 'native', 'shared', 'infra', 'repository']);
const allowedProfiles = new Set(['backend-v2', 'web-v1', 'native-v1', 'shared-v1', 'shared-v2']);

function lines(path, allowed, label) {
  const raw = readFileSync(path, 'utf8');
  if (raw === '') return [];
  if (!raw.endsWith('\n') || raw.endsWith('\n\n')) throw new Error(`${label} output must use exact one-line records`);
  const values = raw.slice(0, -1).split('\n');
  const canonical = [...new Set(values)].sort();
  if (values.some((value) => !allowed.has(value))
      || values.length !== canonical.length
      || values.some((value, index) => value !== canonical[index])) {
    throw new Error(`${label} output must be sorted, unique and canonical`);
  }
  return values;
}

try {
  const surfaces = lines(surfacesFile, allowedSurfaces, 'surface');
  const profiles = lines(profilesFile, allowedProfiles, 'profile');
  const mode = readFileSync(modeFile, 'utf8');
  if (!['quick\n', 'scoped\n', 'full\n'].includes(mode)) throw new Error('mode output must be exact quick, scoped or full');
  const breadth = readFileSync(breadthFile, 'utf8');
  if (!['none\n', 'focused\n', 'aggregate\n'].includes(breadth)) {
    throw new Error('breadth output must be exact none, focused or aggregate');
  }
  if (breadth === 'none\n' && profiles.length !== 0) {
    throw new Error('none breadth cannot select an application profile');
  }
  if (breadth === 'focused\n' && profiles.length === 0) {
    throw new Error('focused breadth requires an application profile');
  }
  if (breadth === 'aggregate\n' && profiles.length !== 0 && !profiles.includes('backend-v2')) {
    throw new Error('profile-preserving aggregate breadth requires backend-v2');
  }
  if (mode === 'quick\n'
      && (surfaces.length !== 0 || profiles.length !== 0 || breadth !== 'none\n')) {
    throw new Error('quick mode requires empty surfaces and profiles with none breadth');
  }
  const profileSurface = new Map([
    ['backend-v2', 'backend'],
    ['web-v1', 'web'],
    ['native-v1', 'native'],
    ['shared-v1', 'shared'],
    ['shared-v2', 'shared'],
  ]);
  for (const profile of profiles) {
    if (!surfaces.includes(profileSurface.get(profile))) {
      throw new Error(`profile ${profile} requires its matching surface`);
    }
  }
  if (profiles.includes('shared-v1')
      && (profiles.includes('web-v1') || profiles.includes('native-v1'))) {
    throw new Error('shared-v1 must subsume web-v1 and native-v1');
  }
} catch (cause) {
  console.error(`error: invalid classifier output: ${cause.message}`);
  process.exit(1);
}
