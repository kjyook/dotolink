import { execFileSync, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { lstatSync, readFileSync, readdirSync, writeFileSync, mkdirSync, realpathSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { decode, metadataField as field } from './spec-validation-contract.mjs';

const featureRoot = 'docs/specs/features/';
const executionRoot = 'docs/executions/';
const slug = '[a-z0-9]+(?:-[a-z0-9]+)*';
const featurePattern = new RegExp(`^${featureRoot}(${slug})/(?:spec\\.md|review\\.md|work-items/${slug}\\.md)$`);
const executionPattern = new RegExp(`^${executionRoot}(${slug})/${slug}\\.md$`);
export const featureOf = (path) => path.match(featurePattern)?.[1] || null;
export const sorted = (values) => [...new Set(values)].sort((a, b) => Buffer.compare(Buffer.from(a), Buffer.from(b)));
const roots = [featureRoot.slice(0, -1), executionRoot.slice(0, -1)];
function git(root, args, input) {
  return execFileSync('git', args, { cwd: root, input, env: { ...process.env, GIT_NO_REPLACE_OBJECTS: '1' }, maxBuffer: 64 * 1024 * 1024, stdio: ['pipe', 'pipe', 'pipe'] });
}
export function nulPaths(bytes) {
  if (!bytes.length) return [];
  if (bytes.at(-1) !== 0) throw new Error('document paths must be NUL terminated');
  const paths = decode(bytes.subarray(0, -1)).split('\0');
  if (paths.some((path) => !path || path.startsWith('/') || path.split('/').some((part) => part === '.' || part === '..'))
      || JSON.stringify(paths) !== JSON.stringify(sorted(paths))) throw new Error('document paths must be canonical sorted unique paths');
  return paths;
}
function tree(root, ref, paths = roots) {
  const bytes = git(root, ['ls-tree', '-r', '-z', ref, '--', ...paths]);
  return Object.fromEntries(decode(bytes).split('\0').filter(Boolean).map((line) => {
    const tab = line.indexOf('\t'), [mode, type, oid] = line.slice(0, tab).split(' ');
    return [line.slice(tab + 1), { mode, oid, type }];
  }));
}
function batch(root, oids, raw = false) {
  const unique = sorted(oids);
  if (!unique.length) return new Map();
  const output = git(root, ['cat-file', '--batch'], unique.join('\n') + '\n');
  const result = new Map(); let offset = 0;
  for (const oid of unique) {
    const end = output.indexOf(10, offset);
    const [actual, type, size] = output.subarray(offset, end).toString('ascii').split(' ');
    if (actual !== oid || type !== 'blob' || !/^\d+$/.test(size)) throw new Error('invalid document blob');
    offset = end + 1;
    const bytes = output.subarray(offset, offset + Number(size));
    result.set(oid, raw ? Buffer.from(bytes) : decode(bytes));
    offset += Number(size) + 1;
  }
  return result;
}
export const readBlobBytes = (root, oids) => batch(root, oids, true);
function canonicalFile(path) {
  return featureOf(path) || executionPattern.test(path) || [featureRoot + '.gitkeep', executionRoot + 'README.md', executionRoot + 'execution.template.md', executionRoot + 'paid-work-pilot.template.md'].includes(path);
}
function entryEqual(left, right) { return left?.mode === right?.mode && left?.oid === right?.oid; }

// One shared structural/metadata inventory. It does not semantically validate all specs.
export function createInventory(root, base) {
  const started = performance.now();
  const before = tree(root, base), head = tree(root, 'HEAD'), index = {}, current = {}, texts = {};
  for (const line of decode(git(root, ['ls-files', '--stage', '-z', '--', ...roots])).split('\0').filter(Boolean)) {
    const tab = line.indexOf('\t'), [mode, oid, stage] = line.slice(0, tab).split(' '), path = line.slice(tab + 1);
    if (stage !== '0' || index[path]) throw new Error(`${path}: unmerged document index entry`);
    index[path] = { mode, oid, type: 'blob' };
  }
  for (const line of decode(git(root, ['ls-files', '-v', '-z', '--', ...roots])).split('\0').filter(Boolean)) {
    if (line[0] === 'S' || /[a-z]/.test(line[0])) throw new Error(`${line.slice(2)}: hidden index flags are forbidden for lifecycle artifacts`);
  }
  function walk(path) {
    let stat; try { stat = lstatSync(join(root, path)); } catch (cause) { if (cause.code === 'ENOENT') return; throw cause; }
    if (stat.isDirectory()) {
      if (!roots.includes(path) && !new RegExp(`^(?:${featureRoot}${slug}(?:/work-items)?|${executionRoot}${slug})$`).test(path)) {
        throw new Error(`${path}: non-canonical document directory`);
      }
      if (path.endsWith('/work-items')) {
        const sibling = join(root, dirname(path), 'spec.md');
        if (!lstatSync(sibling).isFile()) throw new Error(`${path}: work-items requires a sibling regular spec.md`);
      }
      for (const name of readdirSync(join(root, path)).sort()) walk(`${path}/${name}`);
    } else {
      if (!stat.isFile() || stat.isSymbolicLink() || stat.mode & 0o111) throw new Error(`${path}: document must be a non-executable regular file`);
      const bytes = readFileSync(join(root, path));
      current[path] = { mode: '100644', type: 'blob', oid: createHash('sha1').update(`blob ${bytes.length}\0`).update(bytes).digest('hex') };
      texts[path] = decode(bytes);
    }
  }
  for (const path of roots) walk(path);
  const paths = sorted([...Object.keys(before), ...Object.keys(head), ...Object.keys(index), ...Object.keys(current)]);
  const changed = [];
  for (const path of paths) {
    if (!canonicalFile(path)) throw new Error(`${path}: non-canonical feature spec or execution tree entry`);
    for (const snapshot of [before, head, index, current]) {
      const entry = snapshot[path];
      if (entry && (entry.mode !== '100644' || entry.type !== 'blob')) throw new Error(`${path}: document entries must use Git mode 100644 blobs`);
      if (entry && featureOf(path) && !snapshot[`${featureRoot}${featureOf(path)}/spec.md`]) throw new Error(`${path}: artifact requires a sibling regular spec.md`);
    }
    const committed = !entryEqual(before[path], head[path]), staged = !entryEqual(head[path], index[path]), unstaged = !entryEqual(index[path], current[path]);
    if ((committed && (staged || unstaged)) || (staged && unstaged)) throw new Error(`${path}: committed or staged document must match its HEAD, index and worktree snapshots`);
    if (committed || staged || unstaged) changed.push(path);
  }
  const statusPaths = Object.keys(before).filter((path) => path.endsWith('/spec.md') || executionPattern.test(path) || (changed.includes(path) && path.includes('/work-items/')));
  const contents = batch(root, statusPaths.map((path) => before[path].oid));
  const baseStatuses = Object.fromEntries(statusPaths.map((path) => [path, field(contents.get(before[path].oid), 'Status')]));
  for (const path of changed) {
    const feature = featureOf(path);
    if (feature && before[path] && !current[path]) throw new Error(`${path}: spec or Work artifact cannot be deleted or renamed`);
    if (feature && baseStatuses[path] === 'Superseded') throw new Error(`${path}: Superseded work is immutable`);
    if (feature && baseStatuses[path] === 'Implemented') {
      const stripMerge = (text) => text.replace(/^Status: [^\n]*\n/m, '').replace(/^Merged ref: [^\n]*\n/m, '');
      if (field(texts[path], 'Status') !== 'Merged' || stripMerge(contents.get(before[path].oid)) !== stripMerge(texts[path])) throw new Error(`${path}: completed Work evidence is immutable`);
    }
    if (feature && baseStatuses[`${featureRoot}${feature}/spec.md`] === 'Reviewed') throw new Error(`${featureRoot}${feature}: base-Reviewed feature tree is immutable`);
    if (executionPattern.test(path) && before[path] && (!current[path] || ['Executed', 'Failed', 'Cancelled'].includes(baseStatuses[path]))) {
      throw new Error(`${path}: merged terminal execution record is immutable; merged records cannot be deleted or renamed`);
    }
  }
  const metadata = Object.fromEntries(Object.entries(texts).map(([path, text]) => [path,
    Object.fromEntries(['Status', 'Feature slug', 'Spec ref', 'Path scope'].map((key) => [key, field(text, key)]))]));
  return { root: realpathSync(root), base, paths, changed, metadata, baseStatuses,
    identity: createHash('sha256').update(JSON.stringify({ before, head, index, current })).digest('hex'),
    stats: { entries: paths.length, gitQueries: 5, milliseconds: Math.round(performance.now() - started) } };
}
export function readInventory(root, base, directory = process.env.PINPOP_SPEC_SELECTION_OUTPUT) {
  if (!directory) return null;
  const inventory = JSON.parse(readFileSync(join(directory, 'inventory.json'), 'utf8'));
  if (inventory.root !== realpathSync(root) || inventory.base !== base) throw new Error('document inventory identity differs from current validation');
  return inventory;
}
export function candidateWorks(inventory, sourcePaths) {
  return Object.entries(inventory.metadata).filter(([path, meta]) => path.includes('/work-items/') && meta.Status === 'Planned'
    && inventory.metadata[`${featureRoot}${featureOf(path)}/spec.md`]?.Status === 'Approved'
    && sourcePaths.length && sourcePaths.every((source) => meta['Path scope'].split(', ').some((scope) => scope.endsWith('/') ? source.startsWith(scope) : source === scope)))
    .map(([path]) => path);
}
export function selectDocuments(inventory, paths, context = {}, fullReason = null) {
  const reasons = new Map(), executions = new Set();
  const add = (feature, reason) => { if (feature) { if (!reasons.has(feature)) reasons.set(feature, new Set()); reasons.get(feature).add(reason); } };
  if (context.spec) add(featureOf(context.spec), `current ${context.phase}`);
  for (const path of paths) {
    add(featureOf(path), 'changed document');
    if (executionPattern.test(path)) { executions.add(path); add(inventory.metadata[path]?.['Feature slug']?.replaceAll('`', ''), 'execution Feature slug / Spec ref'); }
    if ((path.startsWith(featureRoot) || path.startsWith(executionRoot)) && !inventory.metadata[path]) fullReason ||= 'deleted or unresolved document reference';
    if (/^(?:scripts\/harness\/|docs\/(?:harness|rules|decisions)\/|docs\/specs\/(?:templates\/|README\.md)|\.agents\/|\.claude\/|\.codex\/)/.test(path)
        || ['AGENTS.md', 'CLAUDE.md', 'package.json', 'pnpm-lock.yaml', 'pnpm-workspace.yaml', '.gitignore', 'docs/executions/README.md', 'docs/executions/execution.template.md', 'docs/executions/paid-work-pilot.template.md'].includes(path)) fullReason ||= `common validation input: ${path}`;
  }
  // Reverse edges are the actual typed execution references, never arbitrary prose URLs.
  for (const [path, meta] of Object.entries(inventory.metadata)) if ((context.phase !== 'closure' || fullReason) && executionPattern.test(path)) {
    const feature = meta['Feature slug']?.replaceAll('`', '');
    if (fullReason || reasons.has(feature)) { executions.add(path); add(feature, 'execution reference'); }
  }
  if (fullReason) for (const path of inventory.paths) if (path.endsWith('/spec.md')) add(featureOf(path), fullReason);
  const features = sorted([...reasons.keys()]);
  return { features, executions: sorted([...executions]), reasons: Object.fromEntries(features.map((feature) => [feature, sorted([...reasons.get(feature)])])), fullReason };
}
export function closureImpact(root, evidence, base, endpoint, specPath) {
  if (!/^[0-9a-f]{40}$/.test(evidence || '') || decode(git(root, ['rev-parse', '--verify', `${evidence}^{commit}`])).trim() !== evidence) throw new Error('closure requires an exact evidence ref E');
  if (spawnSync('git', ['merge-base', '--is-ancestor', evidence, base], { cwd: root, env: { ...process.env, GIT_NO_REPLACE_OBJECTS: '1' } }).status !== 0) throw new Error('closure evidence E must be an ancestor of V');
  if (!decode(git(root, ['rev-list', '--first-parent', endpoint])).trim().split('\n').includes(evidence)) throw new Error('closure evidence E must be a trusted first-parent ancestor of D');
  const prefix = `${featureRoot}${featureOf(specPath)}/`;
  const before = tree(root, evidence, [prefix]), after = tree(root, endpoint, [prefix]);
  const comparison = base === endpoint ? after : base === evidence ? before : tree(root, base, [prefix]);
  for (const path of sorted([...Object.keys(before), ...Object.keys(comparison), ...Object.keys(after)])) {
    if (!entryEqual(before[path], comparison[path]) || !entryEqual(before[path], after[path])) throw new Error('closure completion document conflict: current feature snapshot changed');
    if (before[path] && (before[path].mode !== '100644' || before[path].type !== 'blob')) throw new Error(`${path}: invalid Closure document type`);
  }
  return { evidence, base, endpoint };
}

if (process.argv[1] && process.argv[1] !== '-' && fileURLToPath(import.meta.url) === realpathSync(process.argv[1])) {
  try {
    const [command, root, base, output] = process.argv.slice(2);
    if (command !== 'inventory' || !output) throw new Error('invalid private document inventory invocation');
    mkdirSync(output, { recursive: true });
    writeFileSync(join(output, 'inventory.json'), JSON.stringify(createInventory(root, base)) + '\n');
  } catch (cause) { console.error(`error: ${cause.message}`); process.exit(1); }
}
