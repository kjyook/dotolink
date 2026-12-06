// Private, conservative app-input comparison. Unknown paths remain inputs.
import { execFileSync } from 'node:child_process';
import { isInfra, isWorkspace } from './select-shared-checks.mjs';

const SHA = /^[0-9a-f]{40}$/;
const LANES = ['shared', 'web', 'native', 'backend'];
const MAX_BYTES = 8 * 1024 * 1024, MAX_ENTRIES = 20_000, MAX_PATH_BYTES = 4096;
const decoder = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });
const slug = '[a-z0-9]+(?:-[a-z0-9]+)*';
const document = new RegExp(`^docs/(?:specs/features/${slug}/(?:(?:spec|review)\\.md|work-items/${slug}\\.md)|executions/${slug}/${slug}\\.md)$`);
const production = ['infra/terraform/', 'infra/aws-prod/', 'infra/prod-o11y/', 'scripts/infra/aws-prod/'];
const frontendSource = ['frontend/apps/web/src/', 'frontend/apps/web/public/', 'frontend/apps/web/e2e/',
  'frontend/apps/native/src/', 'frontend/apps/native/assets/'];
const backendDocuments = ['place-resolution-live-provider-timing-calibration',
  'place-resolution-live-calibration-bundle-preparation-recovery', 'paid-pilot-settled-sample-continuation'];
const config = new Set(['.gitattributes', '.gitignore', '.gitmodules', '.npmrc', '.pnpmfile.cjs', '.nvmrc',
  'pnpm-workspace.yaml', 'turbo.json', 'gradlew', 'gradlew.bat', 'gradle.properties', 'build.gradle',
  'build.gradle.kts', 'settings.gradle', 'settings.gradle.kts']);
const configPattern = /^(?:(?:tsconfig|jsconfig).*\.json|(?:babel|metro|next|vite|vitest|jest|eslint|app)\.config\..*|\.eslintrc.*)$/;
const under = (path, roots) => roots.some(root => path.startsWith(root));
const byteOrder = (a, b) => Buffer.compare(Buffer.from(a), Buffer.from(b));

export class ApplicationInputError extends Error {
  constructor() { super('application tree inventory unavailable or invalid'); }
}
const fail = () => { throw new ApplicationInputError(); };
const validSha = value => typeof value === 'string' && SHA.test(value);
function boundedJson(value) {
  if (Buffer.byteLength(JSON.stringify(value), 'utf8') > MAX_BYTES) fail();
}
function pathParts(path) {
  if (typeof path !== 'string' || !path || Buffer.byteLength(path, 'utf8') > MAX_PATH_BYTES
      || Buffer.from(path, 'utf8').toString('utf8') !== path || /[\\\x00-\x1f\x7f-\x9f]/.test(path)) fail();
  const parts = path.split('/');
  if (parts.some(part => !part || part === '.' || part === '..')) fail();
  return parts;
}
function inventory(entries, remote) {
  if (!Array.isArray(entries) || entries.length > MAX_ENTRIES) fail();
  const all = new Map(), leaves = new Map(), directories = new Set();
  for (const entry of entries) {
    if (!entry || typeof entry !== 'object' || Array.isArray(entry)) fail();
    pathParts(entry.path);
    if (!validSha(entry.sha) || all.has(entry.path)) fail();
    const tree = entry.mode === '040000' && entry.type === 'tree';
    if (!(tree && remote) && !(entry.type === 'blob' && ['100644', '100755'].includes(entry.mode))) fail();
    all.set(entry.path, entry);
    if (tree) directories.add(entry.path);
    else leaves.set(entry.path, { path: entry.path, mode: entry.mode, sha: entry.sha });
  }
  for (const path of all.keys()) {
    const parts = pathParts(path);
    for (let index = 1; index < parts.length; index++) {
      const parent = parts.slice(0, index).join('/');
      if (leaves.has(parent) || (remote && !directories.has(parent))) fail();
      directories.add(parent);
    }
  }
  if (leaves.size + directories.size > MAX_ENTRIES) fail();
  const sortedLeaves = [...leaves.values()].sort((a, b) => byteOrder(a.path, b.path));
  boundedJson({ leaves: sortedLeaves, directories: [...directories].sort(byteOrder) });
  return { leaves: new Map(sortedLeaves.map(entry => [entry.path, entry])), directories };
}

export function parseLocalApplicationTree(raw) {
  if (!Buffer.isBuffer(raw) || raw.length > MAX_BYTES || (raw.length && raw.at(-1) !== 0)) fail();
  let value;
  try { value = decoder.decode(raw); } catch { fail(); }
  const records = value ? value.slice(0, -1).split('\0') : [];
  if (records.length > MAX_ENTRIES) fail();
  return inventory(records.map(record => {
    const match = /^(100644|100755) (blob) ([0-9a-f]{40})\t(.+)$/.exec(record);
    if (!match) fail();
    return { mode: match[1], type: match[2], sha: match[3], path: match[4] };
  }), false);
}
export function parseRemoteApplicationTree(value, tree) {
  if (!validSha(tree) || !value || typeof value !== 'object' || Array.isArray(value)
      || value.sha !== tree || value.truncated !== false) fail();
  boundedJson(value);
  return inventory(value.tree, true);
}
export function readLocalApplicationTree(tree, cwd) {
  if (!validSha(tree)) fail();
  let raw;
  try {
    raw = execFileSync('git', ['ls-tree', '-r', '-z', '--full-tree', tree], {
      cwd, timeout: 10_000, maxBuffer: MAX_BYTES, stdio: ['ignore', 'pipe', 'pipe'],
      env: { ...process.env, GIT_NO_REPLACE_OBJECTS: '1' },
    });
  } catch { fail(); }
  return parseLocalApplicationTree(raw);
}
function nonInput(lane, { path, mode }) {
  const name = path.split('/').at(-1);
  if (isWorkspace(path) || config.has(name) || configPattern.test(name)) return false;
  if (lane === 'backend' && backendDocuments.some(feature =>
    under(path, [`docs/specs/features/${feature}/`, `docs/executions/${feature}/`]))) return false;
  if (path === 'docs/architecture/current-state.md' || document.test(path)) return mode === '100644';
  if (under(path, production)) return true;
  if (isInfra(path)) return false;
  if (lane === 'backend') return under(path, frontendSource)
    || ['frontend/apps/native/App.tsx', 'frontend/apps/native/global.css'].includes(path);
  return under(path, ['backend/src/main/java/', 'backend/src/test/java/']) && path.endsWith('.java');
}
export function equalApplicationInputs(lane, actual, tested) {
  if (!LANES.includes(lane)) fail();
  // Before exclusions, reject mode changes and cross-tree file/directory moves.
  for (const [left, right] of [[actual, tested], [tested, actual]]) {
    for (const [path, entry] of left.leaves) {
      if (right.directories.has(path) || (right.leaves.has(path) && right.leaves.get(path).mode !== entry.mode)) return false;
    }
  }
  const inputs = value => [...value.leaves.values()].filter(entry => !nonInput(lane, entry));
  const left = inputs(actual), right = inputs(tested);
  return left.length === right.length && left.every((entry, index) => {
    const other = right[index];
    return entry.path === other.path && entry.mode === other.mode && entry.sha === other.sha;
  });
}
export async function applicationInputMatch(lane, actualTree, testedTree, { cwd, api, cache = new Map() }) {
  if (!LANES.includes(lane) || !validSha(actualTree) || !validSha(testedTree)) fail();
  if (actualTree === testedTree) return 'whole-tree';
  const once = (key, read) => {
    if (!cache.has(key)) cache.set(key, Promise.resolve().then(read));
    return cache.get(key);
  };
  const actual = await once(`local:${actualTree}`, () => readLocalApplicationTree(actualTree, cwd));
  const tested = await once(`remote:${testedTree}`, async () =>
    parseRemoteApplicationTree(await api(`/git/trees/${testedTree}?recursive=1`), testedTree));
  if (!equalApplicationInputs(lane, actual, tested)) fail();
  return 'lane-inputs';
}
