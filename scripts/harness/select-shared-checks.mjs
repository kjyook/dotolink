import { execFileSync, spawnSync } from 'node:child_process';
import { lstatSync, readFileSync, writeFileSync, realpathSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { createRequire } from 'node:module';
import { isDeepStrictEqual } from 'node:util';

const SHARED = 'frontend/packages/shared/';
const MANIFEST = `${SHARED}package.json`;
const WEB_OPS_PAGES = new Map([
  ['frontend/apps/web/src/app/ops/support/page.tsx', 'support page'],
  ['frontend/apps/web/src/app/ops/places/page.tsx', 'place operations page'],
]);
const decoder = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });
const physicalRoot = realpathSync(join(dirname(fileURLToPath(import.meta.url)), '../..'));

export function isInfra(path) {
  // Only these exact app pages keep the ordinary Web checks.
  if (WEB_OPS_PAGES.has(path)) return false;
  return /(^|\/)(?:infra|terraform|deploy|ops|helm|k8s|kubernetes|charts)(?:\/|$)/.test(path)
    || /(^|\/)(?:db|database|prisma|supabase)\/(?:migration|migrations|changelog)(?:\/|$)/.test(path)
    || /(^|\/)migrations(?:\/|$)/.test(path)
    || /^\.github\/(?:workflows|actions)\//.test(path)
    || /(^|\/)(?:Dockerfile(?:\..*)?|Containerfile(?:\..*)?|\.dockerignore|fly\.toml|vercel\.json|netlify\.toml|render\.yaml|Procfile)$/.test(path)
    || /(^|\/)(?:docker-compose|compose)[^/]*\.ya?ml$/.test(path)
    || /(^|\/)scripts\/(?:deploy|migrate)[^/]*(?:\/|$)/.test(path);
}

export function isWorkspace(path) {
  return path === 'package.json' || path === 'pnpm-lock.yaml'
      || path === 'pnpm-workspace.yaml' || path === 'turbo.json' || path === '.nvmrc'
      || /(^|\/)(?:package\.json|package-lock\.json|npm-shrinkwrap\.json|pnpm-lock\.yaml|yarn\.lock)$/.test(path);
}

// The ordered R7 source predicate is shared by the classifier and snapshot selector.
// The classifier applies infra/workspace predicates before this package floor.
export function sharedPathProfile(path) {
  if (!path.startsWith(SHARED) || isInfra(path) || (path !== MANIFEST && isWorkspace(path))) return null;
  if (path === MANIFEST) return 'shared-v2'; // provisional until snapshot eligibility
  const source = path.startsWith(`${SHARED}src/`) ? path.slice(`${SHARED}src/`.length) : null;
  const asset = source !== null && ['map/cartography-assets/', 'map/user-approved-theme-assets/']
    .some((root) => source.startsWith(root));
  return source !== null && !asset && (source.endsWith('.ts')
    || (source.endsWith('.json') && source.split('/').slice(0, -1).includes('fixtures')))
    ? 'shared-v2' : 'shared-v1';
}

function git(root, args) {
  return execFileSync('git', args, { cwd: root, maxBuffer: 64 * 1024 * 1024,
    env: { ...process.env, GIT_NO_REPLACE_OBJECTS: '1' },
    stdio: ['ignore', 'pipe', 'pipe'] });
}

function paths(file) {
  const raw = readFileSync(file);
  if (raw.length === 0) return [];
  if (raw.at(-1) !== 0) throw new Error('Shared path dataset must be NUL terminated');
  const values = decoder.decode(raw.subarray(0, -1)).split('\0');
  const canonical = [...new Set(values)].sort((a, b) => Buffer.compare(Buffer.from(a), Buffer.from(b)));
  if (values.some((path) => path === '') || !isDeepStrictEqual(values, canonical)) {
    throw new Error('Shared path dataset must be sorted and unique');
  }
  return values;
}

// Exact lookups only; never enumerate another changed-path set. Missing and
// nonregular remain distinct, including symlink ancestors in the worktree/index.
export function snapshotReader(root) {
  const cache = new Map();
  function entry(snapshot, path) {
    const key = `${snapshot}\0${path}`;
    if (cache.has(key)) return cache.get(key);
    let result;
    if (snapshot === 'absent') result = { type: 'missing' };
    else if (snapshot === 'current') {
      try {
        const segments = path.split('/');
        for (let index = 1; index < segments.length; index += 1) {
          const stat = lstatSync(join(root, ...segments.slice(0, index)));
          if (!stat.isDirectory()) { result = { type: 'nonregular' }; break; }
        }
        if (!result) {
          const stat = lstatSync(join(root, path));
          result = stat.isFile() ? { type: 'regular', mode: stat.mode & 0o111 ? '100755' : '100644', read: () => readFileSync(join(root, path)) }
            : { type: stat.isDirectory() ? 'directory' : 'nonregular' };
        }
      } catch (cause) {
        if (!['ENOENT', 'ENOTDIR'].includes(cause.code)) throw cause;
        result = { type: 'missing' };
      }
    } else {
      const index = snapshot === 'index';
      const raw = git(root, index
        ? ['ls-files', '--stage', '-z', '--', `:(literal)${path}`, `:(exclude,literal)${path}/`]
        : ['ls-tree', '-z', snapshot, '--', `:(literal)${path}`]);
      if (raw.length === 0) result = { type: 'missing' };
      else {
        if (raw.at(-1) !== 0) throw new Error('Unterminated exact Shared Git record');
        const records = decoder.decode(raw.subarray(0, -1)).split('\0');
        if (records.some((record) => !record.includes('\t') || record.slice(record.indexOf('\t') + 1) !== path)) {
          throw new Error('Mismatched exact Shared Git record');
        }
        const exact = records.filter((record) => record.slice(record.indexOf('\t') + 1) === path);
        if (exact.length !== 1) result = { type: 'nonregular' };
        else {
          const metadata = exact[0].slice(0, exact[0].indexOf('\t')).split(' ');
          const [mode, second, third] = metadata;
          const oid = index ? second : third;
          if (metadata.length !== 3 || !/^[0-9a-f]{40,64}$/.test(oid)) {
            throw new Error('Malformed exact Shared Git record');
          }
          result = ['100644', '100755'].includes(mode) && (index ? third === '0' : second === 'blob')
            ? { type: 'regular', mode, read: () => git(root, ['cat-file', 'blob', oid]) }
            : { type: mode === '040000' ? 'directory' : 'nonregular' };
        }
      }
      if (index) {
        const segments = path.split('/');
        for (let i = 1; i < segments.length; i += 1) {
          // Git index has no directory entries; only an exact ancestor file is unsafe.
          const parent = entry('index', segments.slice(0, i).join('/'));
          if (parent.type === 'regular' || parent.type === 'nonregular') {
            result = { type: 'nonregular' }; break;
          }
        }
      }
    }
    cache.set(key, result);
    return result;
  }
  return entry;
}

function object(value) { return value !== null && typeof value === 'object' && !Array.isArray(value); }
function canonicalRelative(value, prefix) {
  return typeof value === 'string' && value.startsWith(prefix)
    && !/[\\%*?#\u0000-\u001f\u007f]/.test(value)
    && value.slice(2).split('/').every((segment) => segment !== '' && segment !== '.' && segment !== '..');
}

export function exportEntries(reader, snapshot) {
  const entry = reader(snapshot, MANIFEST);
  if (entry.type !== 'regular') return null;
  let manifest;
  try { manifest = JSON.parse(decoder.decode(entry.read())); } catch (cause) {
    if (cause instanceof SyntaxError || cause.code === 'ERR_ENCODING_INVALID_ENCODED_DATA') return null;
    throw cause;
  }
  if (!object(manifest) || manifest.name !== '@pinpop/shared' || !object(manifest.exports)) return null;
  const entries = Object.entries(manifest.exports);
  if (entries.length === 0) return null;
  for (const [key, targets] of entries) {
    if ((key !== '.' && !canonicalRelative(key, './')) || !object(targets)
        || !isDeepStrictEqual(Object.keys(targets).sort(), ['default', 'types'])) return null;
    for (const target of Object.values(targets)) {
      if (!canonicalRelative(target, './src/') || !target.endsWith('.ts')
          || reader(snapshot, SHARED + target.slice(2)).type !== 'regular') return null;
    }
  }
  return { manifest, entries };
}

function withoutExports(manifest) {
  const { exports: ignored, ...rest } = manifest;
  return rest;
}

export function exportOnly(reader, base, snapshots) {
  const previous = exportEntries(reader, base);
  return previous !== null && snapshots.every((snapshot) => {
    const next = exportEntries(reader, snapshot);
    return next !== null && isDeepStrictEqual(withoutExports(previous.manifest), withoutExports(next.manifest));
  });
}

// Work and Closure use the same path floor and representation eligibility.
// A latest missing file is permitted after a real merged deletion; the original
// before/after pair must still be a genuine regular add/change/delete.
export function sharedTransitionProfile(reader, path, before, after, base = before, latest = null) {
  // The exact Web exception keeps this common Work/Closure representation guard.
  const opsPage = WEB_OPS_PAGES.get(path);
  if (!opsPage && (!path.startsWith(SHARED) || isInfra(path) || (isWorkspace(path) && path !== MANIFEST))) return null;
  const types = [reader(before, path).type, reader(after, path).type];
  if (!types.every((type) => ['regular', 'missing'].includes(type))
      || types.every((type) => type === 'missing')
      || (latest !== null && !['regular', 'missing'].includes(reader(latest, path).type))) throw new Error(`verification mapping required: ${path}; representation=${before}->${after}; nonregular or missing ${opsPage ?? 'Shared input'}`);
  if (opsPage) return null;
  if (path === MANIFEST && !exportOnly(reader, base, [before, after, ...(latest === null ? [] : [latest])])) {
    for (const snapshot of [before, after, ...(latest === null ? [] : [latest])]) {
      if (reader(snapshot, path).type !== 'regular' || exportEntries(reader, snapshot) === null) throw new Error(`verification mapping required: ${path}; representation=${snapshot}; invalid Shared manifest`);
    }
    return 'shared-v1';
  }
  return sharedPathProfile(path);
}

// This is a fixed repository contract, not command parsing or caller-defined
// equality. If an aggregate wrapper changes, focused requirements run separately.
export function aggregateIncludesShared(root) {
  try {
    const scripts = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).scripts;
    const shared = JSON.parse(readFileSync(join(root, MANIFEST), 'utf8')).scripts;
    return scripts['frontend:verify'] === 'pnpm --filter @pinpop/design-system run typecheck && pnpm --filter @pinpop/design-system run test && pnpm --filter @pinpop/shared run typecheck && pnpm run map:shared:test && pnpm run web:lint && pnpm run web:typecheck && pnpm run web:build && pnpm run map:web:test && pnpm run native:typecheck && pnpm run map:native:test'
      && shared.typecheck === 'pnpm --dir ../../apps/web exec tsc --noEmit -p ../../packages/shared/tsconfig.json';
  } catch (cause) {
    if (cause.code === 'ENOENT' || cause instanceof SyntaxError || cause instanceof TypeError) return false;
    throw cause;
  }
}

function prepare(args) {
  if (args.length !== 16) return usage();
  const [root, base, unionFile, committedFile, stagedFile, unstagedFile, untrackedFile,
    surfacesIn, profilesIn, modeIn, breadthIn, surfacesOut, profilesOut, modeOut, breadthOut, planOut] = args;
  const union = paths(unionFile);
  const sources = [
    [paths(committedFile), base, 'HEAD'], [paths(stagedFile), 'HEAD', 'index'],
    [paths(unstagedFile), 'index', 'current'], [paths(untrackedFile), 'absent', 'current'],
  ];
  const members = [...new Set(sources.flatMap(([members]) => members))]
    .sort((a, b) => Buffer.compare(Buffer.from(a), Buffer.from(b)));
  if (!isDeepStrictEqual(union, members)) throw new Error('Shared source memberships must match frozen union');
  const reader = snapshotReader(root);
  let frontend = false;
  let focused = false;
  for (const path of union.filter((path) => path.startsWith(SHARED) || WEB_OPS_PAGES.has(path))) {
    const relevant = sources.filter(([members]) => members.includes(path));
    for (const [, before, after] of relevant) {
      if (sharedTransitionProfile(reader, path, before, after, base) === 'shared-v1') frontend = true;
    }
    if (path === MANIFEST) {
      if (!exportOnly(reader, base, relevant.flatMap(([, before, after]) => [before, after]))) frontend = true;
      else focused = true;
    } else if (sharedPathProfile(path) === 'shared-v2') focused = true;
  }
  // Missing/unsupported current package authority cannot narrow a Shared Work.
  const exports = focused && exportEntries(reader, 'current') !== null;
  if (focused && !exports) throw new Error(`verification mapping required: ${MANIFEST}; representation=current; invalid Shared exports`);
  let surfaces = readFileSync(surfacesIn, 'utf8');
  let profiles = readFileSync(profilesIn, 'utf8');
  let mode = readFileSync(modeIn, 'utf8');
  let breadth = readFileSync(breadthIn, 'utf8');
  if (frontend) {
    const selected = new Set(profiles.trim().split('\n').filter(Boolean));
    selected.add('shared-v1');
    if (!focused) selected.delete('shared-v2');
    selected.delete('web-v1'); selected.delete('native-v1');
    profiles = [...selected].sort().join('\n') + '\n';
    if (breadth === 'none\n') breadth = 'focused\n';
  }
  for (const [file, value] of [[surfacesOut, surfaces], [profilesOut, profiles], [modeOut, mode], [breadthOut, breadth]]) {
    writeFileSync(file, value);
  }
  writeFileSync(planOut, `exports=${Number(exports)}\nsubsumed=${Number(aggregateIncludesShared(root))}\n`);
}

function validateExports() {
  const reader = snapshotReader(physicalRoot);
  const selected = exportEntries(reader, 'current');
  if (!selected) throw new Error('Shared exports must be exact regular source mappings');
  const app = join(physicalRoot, 'frontend/apps/web');
  const require = createRequire(join(app, 'package.json'));
  const entries = selected.entries.map(([key, targets]) => ({
    specifier: key === '.' ? '@pinpop/shared' : `@pinpop/shared/${key.slice(2)}`,
    default: join(physicalRoot, SHARED, targets.default.slice(2)),
    types: join(physicalRoot, SHARED, targets.types.slice(2)),
  }));
  for (const entry of entries) {
    if (require.resolve(entry.specifier) !== entry.default) throw new Error(`Shared export resolution mismatch: ${entry.specifier}`);
  }
  const parent = join(app, '.turbo');
  mkdirSync(parent, { recursive: true });
  const probe = mkdtempSync(join(parent, 'pinpop-shared-'));
  const relative = probe.slice(physicalRoot.length + 1);
  try {
    // Do not create a candidate-visible fixture if ignore rules have changed.
    git(physicalRoot, ['check-ignore', '--quiet', '--', `${relative}/exports.test.ts`]);
    const typeProbe = join(probe, 'resolve-types.mjs');
    writeFileSync(typeProbe, `import assert from 'node:assert/strict';\n${entries.map((entry) =>
      `assert.equal(import.meta.resolve(${JSON.stringify(entry.specifier)}), ${JSON.stringify(pathToFileURL(entry.types).href)});`).join('\n')}\n`);
    execFileSync(process.execPath, ['--conditions=types', typeProbe], { cwd: physicalRoot, stdio: 'inherit' });
    const testFile = join(probe, 'exports.test.ts');
    writeFileSync(testFile, `import { test, expect } from 'vitest';\n${entries.map((entry, index) =>
      `import * as entry${index} from ${JSON.stringify(entry.specifier)};\ntest(${JSON.stringify(entry.specifier)}, () => { expect(entry${index}).toBeDefined(); });`).join('\n')}\n`);
    const config = join(probe, 'vitest.config.mjs');
    writeFileSync(config, `export default { root: ${JSON.stringify(physicalRoot)}, test: { environment: 'node', include: [${JSON.stringify(testFile)}], exclude: [] } };\n`);
    const result = spawnSync('pnpm', ['exec', 'vitest', 'run', '--config', config], { cwd: physicalRoot, stdio: 'inherit' });
    if (result.error || result.status !== 0) throw new Error('Shared bare export import probe failed');
    console.log(`Shared exports passed (${entries.length} bare imports and types/default resolutions)`);
  } finally { rmSync(probe, { recursive: true, force: true }); }
}

function usage() {
  console.error('usage: select-shared-checks.mjs prepare <frozen inputs and outputs> | validate-exports');
  process.exitCode = 2;
}

if (process.argv[1] && process.argv[1] !== '-' && realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    const [command, ...args] = process.argv.slice(2);
    if (command === 'prepare') prepare(args);
    else if (command === 'validate-exports' && args.length === 0) validateExports();
    else usage();
  } catch (cause) {
    console.error(`error: Shared selection: ${cause.message}`);
    process.exitCode = 1;
  }
}
