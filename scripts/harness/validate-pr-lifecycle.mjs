import { lstatSync, readFileSync, readdirSync, statSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname, basename } from 'node:path';
import { spawnSync } from 'node:child_process';
import { isDeepStrictEqual } from 'node:util';
import { validateSpecDeclaration, mutableProjection, specContract } from './spec-validation-contract.mjs';
import { writeSelectionInput, freezeClosureInputs } from './select-spec-checks.mjs';
import { readInventory, candidateWorks, closureImpact } from './document-impact.mjs';
import { isInfra, isWorkspace, snapshotReader } from './select-shared-checks.mjs';

if (process.argv.length !== 6) {
  console.error('usage: validate-pr-lifecycle.mjs <comparison-base> <paths.nul> <surfaces> <bootstrap-state>');
  process.exit(2);
}
const [baseInput, pathsFile, surfacesFile, bootstrapState] = process.argv.slice(2);
const root = process.env.PINPOP_ROOT_DIR || process.cwd();
let failed = false;
let selectionContext = { phase: 'small' };

function emitSelectionInput() {
  if (!process.env.PINPOP_SPEC_SELECTION_OUTPUT) return;
  try { writeSelectionInput(root, base, selectionContext, process.env.PINPOP_SPEC_SELECTION_OUTPUT); }
  catch (cause) { console.error(`error: ${cause.message}`); process.exit(1); }
}

function error(message) {
  console.error(`error: ${message}`);
  failed = true;
}

function git(args, encoding = 'utf8') {
  return spawnSync('git', args, { cwd: root, encoding });
}
function gitText(args, required = true) {
  const result = git(args, 'utf8');
  if (required && result.status !== 0) throw new Error(`git ${args[0]} failed: ${(result.stderr || '').trim()}`);
  return result.status === 0 ? result.stdout : null;
}
function gitBytes(args) {
  const result = git(args, null);
  return result.status === 0 ? result.stdout : null;
}

const baseResult = git(['rev-parse', '--verify', `${baseInput}^{commit}`], 'utf8');
if (baseResult.status !== 0) {
  console.error(`error: comparison base does not resolve: ${baseInput}`);
  process.exit(1);
}
const base = baseResult.stdout.trim();
const trustedEndpointInput = process.env.PINPOP_TRUSTED_ENDPOINT || base;
const trustedEndpointResult = git(['rev-parse', '--verify', `${trustedEndpointInput}^{commit}`], 'utf8');
if (trustedEndpointResult.status !== 0) {
  console.error(`error: trusted endpoint does not resolve: ${trustedEndpointInput}`);
  process.exit(1);
}
const trustedEndpoint = trustedEndpointResult.stdout.trim();

function parseNul(path) {
  const raw = readFileSync(path);
  if (raw.length === 0) return [];
  if (raw[raw.length - 1] !== 0) throw new Error(`candidate dataset is not NUL terminated: ${path}`);
  return raw.subarray(0, raw.length - 1).toString('utf8').split('\0');
}

let paths;
try {
  paths = parseNul(pathsFile);
} catch (cause) {
  console.error(`error: ${cause.message}`);
  process.exit(1);
}
const surfaces = readFileSync(surfacesFile, 'utf8').split('\n').filter(Boolean);
const trustedIntegratedPush = !process.env.PINPOP_PR_BASE_BRANCH
  && ['main', 'develop'].includes(process.env.PINPOP_PUSH_BRANCH || '')
  && process.env.PINPOP_REF_CREATED === 'false';
const committedPaths = new Set(process.env.PINPOP_COMMITTED_DATASET
  ? parseNul(process.env.PINPOP_COMMITTED_DATASET) : []);
const stagedPaths = new Set(process.env.PINPOP_STAGED_DATASET
  ? parseNul(process.env.PINPOP_STAGED_DATASET) : []);

function current(path) {
  try {
    return readFileSync(join(root, path));
  } catch (cause) {
    if (cause?.code === 'ENOENT') return null;
    throw cause;
  }
}
function at(ref, path) {
  return gitBytes(['show', `${ref}:${path}`]);
}
function textAt(ref, path) {
  const value = at(ref, path);
  return value === null ? null : value.toString('utf8');
}
function textCurrent(path) {
  const value = current(path);
  return value === null ? null : value.toString('utf8');
}

function indexEntry(path) {
  const raw = gitBytes(['ls-files', '--stage', '-z', '--', path]);
  if (raw === null || raw.length === 0) return null;
  if (raw[raw.length - 1] !== 0) throw new Error(`index entry is not NUL terminated: ${path}`);
  const tab = raw.indexOf(9);
  const header = tab < 0 ? '' : raw.subarray(0, tab).toString('utf8');
  const match = header.match(/^(100644|100755) [0-9a-f]{40,64} 0$/);
  if (!match) throw new Error(`invalid lifecycle artifact index entry: ${path}`);
  return { mode: match[1], content: gitBytes(['show', `:${path}`]) };
}

function headEntry(path) {
  const raw = gitBytes(['ls-tree', '-z', 'HEAD', '--', path]);
  if (raw === null || raw.length === 0) return null;
  if (raw[raw.length - 1] !== 0) throw new Error(`HEAD entry is not NUL terminated: ${path}`);
  const tab = raw.indexOf(9);
  const header = tab < 0 ? '' : raw.subarray(0, tab).toString('utf8');
  const match = header.match(/^(100644|100755) blob [0-9a-f]{40,64}$/);
  if (!match) throw new Error(`invalid lifecycle artifact HEAD entry: ${path}`);
  return { mode: match[1], content: gitBytes(['show', `HEAD:${path}`]) };
}

function worktreeEntry(path) {
  try {
    const stat = lstatSync(join(root, path));
    if (!stat.isFile() || stat.isSymbolicLink()) return { invalid: true };
    return { mode: stat.mode & 0o111 ? '100755' : '100644', content: readFileSync(join(root, path)) };
  } catch (cause) {
    if (cause?.code === 'ENOENT') return null;
    throw cause;
  }
}

function stagedArtifactMatchesWorktree(path) {
  const staged = indexEntry(path);
  const worktree = worktreeEntry(path);
  if (staged === null || worktree === null) return staged === worktree;
  return !worktree.invalid && staged.mode === worktree.mode && equalBytes(staged.content, worktree.content);
}

function entriesEqual(left, right) {
  if (left === null || right === null) return left === right;
  return !left.invalid && !right.invalid && left.mode === right.mode && equalBytes(left.content, right.content);
}

function committedArtifactMatchesCandidate(path) {
  const head = headEntry(path);
  return entriesEqual(head, indexEntry(path)) && entriesEqual(head, worktreeEntry(path));
}
function field(source, key) {
  if (source === null) return '';
  const match = source.match(new RegExp(`^${key.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}: (.*)$`, 'm'));
  return match ? match[1] : '';
}
function section(source, heading) {
  if (source === null) return '';
  const lines = source.split('\n');
  let start = -1;
  let fence = null;
  for (let index = 0; index < lines.length; index += 1) {
    const line = lines[index];
    if (fence) {
      if (new RegExp(`^ {0,3}${fence.character}{${fence.length},}[ \\t]*$`).test(line)) fence = null;
      continue;
    }
    const opening = line.match(/^ {0,3}(`{3,}|~{3,})/);
    if (opening) {
      fence = { character: opening[1][0], length: opening[1].length };
      continue;
    }
    if (line === heading) { start = index; break; }
  }
  if (start < 0) return '';
  let end = lines.length;
  fence = null;
  for (let index = start + 1; index < lines.length; index += 1) {
    const line = lines[index];
    if (fence) {
      if (new RegExp(`^ {0,3}${fence.character}{${fence.length},}[ \\t]*$`).test(line)) fence = null;
      continue;
    }
    const opening = line.match(/^ {0,3}(`{3,}|~{3,})/);
    if (opening) {
      fence = { character: opening[1][0], length: opening[1].length };
      continue;
    }
    if (/^##(?:[ \t]+|$)/.test(line)) { end = index; break; }
  }
  return lines.slice(start + 1, end).join('\n').replace(/^\n|\n$/g, '');
}
function isSha(value) { return /^[0-9a-f]{40}$/.test(value); }
function isTimestamp(value) {
  return /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/.test(value)
    && !Number.isNaN(Date.parse(value))
    && new Date(value).toISOString().replace('.000Z', 'Z') === value;
}
function isActor(value) {
  return /^[A-Za-z0-9][A-Za-z0-9.@_+-]*$/.test(value)
    && !/^(?:TODO|TBD|N\/A|Pending)$/i.test(value);
}
function normalizeActor(value) { return value.toLowerCase().replace(/[^a-z0-9]/g, ''); }
function csv(value) { return value.split(',').map((item) => item.trim()).filter(Boolean); }
function equalBytes(left, right) {
  return left !== null && right !== null && left.equals(right);
}
function firstParentSet(ref) {
  const result = gitText(['rev-list', '--first-parent', ref]);
  return new Set(result.split('\n').filter(Boolean));
}
const baseFirstParents = firstParentSet(base);

function pathInScope(path, entries) {
  return entries.some((entry) => entry.endsWith('/') ? path.startsWith(entry) : path === entry);
}
function isFeatureArtifact(path) {
  return /^docs\/specs\/features\/[a-z0-9]+(?:-[a-z0-9]+)*\/(?:spec|review)\.md$/.test(path)
    || /^docs\/specs\/features\/[a-z0-9]+(?:-[a-z0-9]+)*\/work-items\/[a-z0-9]+(?:-[a-z0-9]+)*\.md$/.test(path);
}
function isExecution(path) {
  return /^docs\/executions\/[a-z0-9]+(?:-[a-z0-9]+)*\/[a-z0-9]+(?:-[a-z0-9]+)*\.md$/.test(path);
}
function featureSlug(path) {
  const match = path.match(/^docs\/specs\/features\/([^/]+)\//);
  return match ? match[1] : null;
}
function specPathFor(path) {
  const slug = featureSlug(path);
  return slug ? `docs/specs/features/${slug}/spec.md` : null;
}
function workPathPattern(path) {
  return /^docs\/specs\/features\/[^/]+\/work-items\/[^/]+\.md$/.test(path);
}

function compareLegacy(path) {
  const result = spawnSync('node', [join(root, 'scripts/harness/legacy-compatibility.mjs'), root, base, path], {
    cwd: root,
    encoding: 'utf8',
  });
  if (result.status !== 0) {
    process.stderr.write(result.stderr || '');
    failed = true;
  }
}

const workStaticFields = new Set(['Feature slug', 'Work ID', 'Surfaces', 'Path scope', 'Acceptance criteria', 'Depends on', 'Owner']);
function workStatic(source) {
  const title = source.split('\n')[0] || '';
  const values = [...workStaticFields].map((key) => `${key}: ${field(source, key)}`);
  return [title, ...values,
    '## Scope', section(source, '## Scope'),
    '## Merge Safety', section(source, '## Merge Safety'),
    '## Verification Plan', section(source, '## Verification Plan')].join('\n');
}
function hasPriorCompletedWorkSnapshot(path) {
  for (const ref of baseFirstParents) {
    const source = textAt(ref, path);
    if (['Implemented', 'Merged'].includes(field(source, 'Status'))
        && field(source, 'Verification result') === 'Pass') return true;
  }
  return false;
}

function normalizedSuperseded(source) {
  const lines = source.split('\n');
  const heading = lines.indexOf('## Supersession');
  if (heading < 0) return null;
  const prefix = lines.slice(0, heading);
  if (prefix[prefix.length - 1] === '') prefix.pop();
  const status = prefix.findIndex((line) => line.startsWith('Status: '));
  if (status < 0) return null;
  prefix[status] = 'Status: Planned';
  return Buffer.from(`${prefix.join('\n')}\n`);
}

function validateResultSection(source, heading, expected) {
  const content = section(source, heading);
  const resultLines = content.split('\n').filter((line) => line.startsWith('Result: '));
  if (resultLines.length !== 1 || resultLines[0] !== `Result: ${expected}`) {
    error(`${heading} must contain exactly one Result: ${expected}`);
  }
  if (expected === 'N/A'
      && content.split('\n').filter(Boolean).join('\n') !== 'Result: N/A\n- Finding: N/A') {
    error(`${heading} N/A must use the canonical result shape`);
  }
  if (expected === 'Pass' && !content.split('\n').slice(1).some((line) => /[A-Za-z0-9가-힣]/.test(line))) {
    error(`${heading} Pass requires concrete evidence`);
  }
  if (/\b(?:TODO|TBD|Pending)\b/.test(content) && expected !== 'Pending') {
    error(`${heading} contains a placeholder after completion`);
  }
}

// Terminal/current-diff guard runs before any semantic parsing.
for (const path of paths) {
  if ((isFeatureArtifact(path) || isExecution(path)) && committedPaths.has(path)
      && !committedArtifactMatchesCandidate(path)) {
    error(`committed lifecycle artifact must equal its index and worktree snapshots: ${path}`);
    continue;
  }
  if ((isFeatureArtifact(path) || isExecution(path)) && stagedPaths.has(path)
      && !stagedArtifactMatchesWorktree(path)) {
    error(`staged lifecycle artifact must equal its worktree snapshot: ${path}`);
    continue;
  }
  if (isFeatureArtifact(path)) {
    const specPath = specPathFor(path);
    if (field(textAt(base, specPath), 'Status') === 'Reviewed') {
      error(`base-Reviewed feature tree is immutable: ${path}`);
      continue;
    }
    if (workPathPattern(path)) {
      const baseStatus = field(textAt(base, path), 'Status');
      if (baseStatus === 'Merged' || baseStatus === 'Superseded') {
        error(`terminal work item is immutable: ${path}`);
      }
    }
  } else if (isExecution(path)) {
    const baseStatus = field(textAt(base, path), 'Status');
    if (['Executed', 'Failed', 'Cancelled'].includes(baseStatus)) {
      error(`terminal execution record is immutable: ${path}`);
    }
  }
}
if (failed) process.exit(1);

const changedSpecs = paths.filter((path) => /\/spec\.md$/.test(path) && isFeatureArtifact(path));
const changedReviews = paths.filter((path) => /\/review\.md$/.test(path) && isFeatureArtifact(path));
const changedWorks = paths.filter(workPathPattern);
const changedExecutions = paths.filter(isExecution);
const sourcePaths = paths.filter((path) => !isFeatureArtifact(path) && !isExecution(path));

if (bootstrapState === 'initial') {
  for (const path of changedWorks) {
    if (field(textCurrent(path), 'Status') === 'Superseded') error(`bootstrap cannot introduce Superseded work: ${path}`);
  }
  if (failed) process.exit(1);
  console.log('phase=bootstrap');
  emitSelectionInput();
  process.exit(0);
}

function ensureArtifactOnly(slug) {
  for (const path of paths) {
    if (!isFeatureArtifact(path) || featureSlug(path) !== slug) error(`artifact-only phase contains unrelated path: ${path}`);
  }
}

function validateSpecPhase(specPath) {
  selectionContext = { phase: 'spec', spec: specPath };
  const slug = featureSlug(specPath);
  const candidate = textCurrent(specPath);
  const before = textAt(base, specPath);
  if (candidate === null) error(`spec phase cannot delete ${specPath}`);
  if (field(candidate, 'Status') !== 'Approved' || field(candidate, 'Approval') !== 'Approved') {
    error('spec phase must finish with an Approved spec');
  }
  ensureArtifactOnly(slug);
  if (changedReviews.length) error('spec phase cannot create or change review.md');
  if (changedSpecs.length !== 1) error('one spec phase may change exactly one spec');
  const reapproval = before !== null && field(before, 'Status') === 'Approved';
  if (reapproval) {
    const oldAt = field(before, 'Approved at');
    const newAt = field(candidate, 'Approved at');
    if (!isTimestamp(newAt) || Date.parse(newAt) <= Date.parse(oldAt)) error('material reapproval needs a later Approved at');
    if (field(candidate, 'Approval reference') === field(before, 'Approval reference')) error('material reapproval needs a new Approval reference');
  }
  const workPrefix = `docs/specs/features/${slug}/work-items/`;
  const workDir = join(root, workPrefix);
  const workPaths = new Set();
  try {
    for (const name of readdirSync(workDir).filter((name) => name.endsWith('.md'))) {
      workPaths.add(`${workPrefix}${name}`);
    }
  } catch {
    error('Approved spec requires work items');
  }
  const baseWorkRaw = gitBytes(['ls-tree', '-r', '--name-only', '-z', base, '--', workPrefix]);
  if (baseWorkRaw !== null && baseWorkRaw.length > 0) {
    if (baseWorkRaw[baseWorkRaw.length - 1] !== 0) throw new Error('base work path stream is not NUL terminated');
    for (const path of baseWorkRaw.subarray(0, baseWorkRaw.length - 1).toString('utf8').split('\0')) {
      if (path.endsWith('.md')) workPaths.add(path);
    }
  }
  if (workPaths.size === 0) error('Approved spec requires work items');
  for (const path of [...workPaths].sort()) {
    const oldWork = textAt(base, path);
    const newWork = textCurrent(path);
    if (newWork === null) { error(`spec phase cannot delete work item: ${path}`); continue; }
    compareLegacy(path);
    const oldStatus = field(oldWork, 'Status');
    const newStatus = field(newWork, 'Status');
    if (oldStatus === 'Implemented' || oldStatus === 'Merged' || oldStatus === 'Superseded') {
      if (!equalBytes(at(base, path), current(path))) error(`completed work must remain byte-identical in spec phase: ${path}`);
    } else if (oldWork === null) {
      if (newStatus !== 'Planned') error(`new work item must be Planned: ${path}`);
    } else if (oldStatus === 'Planned') {
      if (!['Planned', 'Superseded'].includes(newStatus)) {
        error(`base-Planned work may remain Planned or become Superseded: ${path}`);
      } else if (newStatus === 'Superseded') {
        if (!reapproval) error(`Planned -> Superseded requires material reapproval: ${path}`);
        if (hasPriorCompletedWorkSnapshot(path)) {
          error(`work item with prior completed first-parent lineage cannot become Superseded: ${path}`);
        }
        const normalized = normalizedSuperseded(newWork);
        if (normalized === null || !equalBytes(at(base, path), normalized)) {
          error(`Superseded transition may change only Status and append ## Supersession: ${path}`);
        }
        const supersession = section(newWork, '## Supersession');
        if (field(supersession, 'Replan approval') !== field(candidate, 'Approval reference')) {
          error(`Superseded Replan approval must equal the reapproved spec Approval reference: ${path}`);
        }
        const supersededAt = field(supersession, 'Superseded at');
        const approvedAt = field(candidate, 'Approved at');
        if (!isTimestamp(supersededAt) || !isTimestamp(approvedAt)
            || Date.parse(supersededAt) < Date.parse(approvedAt)) {
          error(`Superseded at must not be earlier than reapproved spec Approved at: ${path}`);
        }
      }
    } else {
      error(`invalid base work status in spec phase: ${path}`);
    }
  }
  compareLegacy(specPath);
  if (!failed && validateSpecDeclaration(root, specPath, base) === null) error('spec approval/reapproval requires spec-impact-v1 declaration');
  console.log('phase=spec');
}

function candidateWorkPaths() {
  const inventory = readInventory(root, base);
  if (inventory) return candidateWorks(inventory, sourcePaths);
  const featureRoot = join(root, 'docs/specs/features');
  const matches = [];
  for (const slug of readdirSync(featureRoot).sort()) {
    let entry;
    try { entry = statSync(join(featureRoot, slug)); } catch { continue; }
    if (!entry.isDirectory()) continue;
    const specPath = `docs/specs/features/${slug}/spec.md`;
    const spec = textCurrent(specPath);
    if (field(spec, 'Status') !== 'Approved') continue;
    const workDir = join(featureRoot, slug, 'work-items');
    let names = [];
    try { names = readdirSync(workDir).filter((name) => name.endsWith('.md')).sort(); } catch { continue; }
    for (const name of names) {
      const workPath = `docs/specs/features/${slug}/work-items/${name}`;
      const work = textCurrent(workPath);
      if (field(work, 'Status') !== 'Planned') continue;
      const scopes = csv(field(work, 'Path scope'));
      if (sourcePaths.length > 0 && sourcePaths.every((path) => pathInScope(path, scopes))) matches.push(workPath);
    }
  }
  return matches;
}

// These existing files get content exceptions, not directory-wide admission.
const nativeBrandingFiles = new Set([
  'frontend/apps/native/app.json',
  'frontend/apps/native/plugins/withPinPopShareIngestion.cjs',
  'frontend/apps/native/ios-share-extension/ShareViewController.swift',
]);
const brandingName = value => typeof value === 'string' && value === value.trim()
  && [...value].length >= 1 && [...value].length <= 64 && /^[\p{L}\p{M}\p{N} ._-]+$/u.test(value);

function brandingJson(text) {
  let value;
  try { value = JSON.parse(text); } catch { return null; }
  // JSON.parse already validates grammar. Track decoded member names so a
  // shadowed or escaped duplicate cannot disappear in the value projection.
  const stack = [];
  for (const match of text.matchAll(/"(?:\\[\s\S]|[^"\\])*"|[{}\[\]:,]/g)) {
    const token = match[0];
    if (token === '{') stack.push({ keys: new Set(), key: true });
    else if (token === '[') stack.push(null);
    else if (token === '}' || token === ']') stack.pop();
    else if (stack.at(-1)) {
      const frame = stack.at(-1);
      if (token === ':') frame.key = false;
      else if (token === ',') frame.key = true;
      else if (token.startsWith('"') && frame.key) {
        const key = JSON.parse(token);
        if (frame.keys.has(key)) return null;
        frame.keys.add(key);
      }
    }
  }
  return value;
}

function brandingIcon(value, snapshot, reader) {
  if (typeof value !== 'string' || !value.startsWith('./assets/') || !value.endsWith('.png')
      || /[\p{Cc}\\%*?#\[\]{}]/u.test(value)
      || value.slice(2).split('/').some(part => !part || part === '.' || part === '..')) return false;
  // Exact lookup reuses the reader's index/worktree ancestor-symlink checks.
  return reader(snapshot, `frontend/apps/native/${value.slice(2)}`).type === 'regular';
}

function brandingConfigProjection(text, snapshot, reader) {
  const value = brandingJson(text);
  const object = value => value !== null && typeof value === 'object' && !Array.isArray(value);
  if (!object(value) || !object(value.expo) || !object(value.expo.android)
      || !object(value.expo.android.adaptiveIcon) || !object(value.expo.web)) return null;
  const expo = value.expo;
  const adaptive = expo.android.adaptiveIcon;
  if (!brandingName(expo.name) || !brandingIcon(expo.icon, snapshot, reader)
      || !brandingIcon(adaptive.foregroundImage, snapshot, reader)
      || !brandingIcon(expo.web.favicon, snapshot, reader)
      || (Object.hasOwn(adaptive, 'backgroundImage') && !brandingIcon(adaptive.backgroundImage, snapshot, reader))) return null;
  delete expo.name;
  delete expo.icon;
  delete adaptive.foregroundImage;
  delete adaptive.backgroundImage;
  delete expo.web.favicon;
  return value;
}

function brandingSourceProjection(text, path) {
  const slots = path.endsWith('.cjs') ? [
    /(<key>CFBundleDisplayName<\/key><string>)([^<>\r\n]*)(<\/string>)/g,
    /^([ \t]*mod\.modResults\.CFBundleDisplayName = ')([^'\r\n]*)(';)[ \t]*$/gm,
  ] : [
    /^([ \t]*message\.text = ")([^"\r\n]*)( 앱에서 로그인과 공유 설정을 확인한 후 다시 공유해 주세요\.")[ \t]*$/gm,
  ];
  const ranges = [];
  for (const slot of slots) {
    const matches = [...text.matchAll(slot)];
    if (matches.length !== 1 || !brandingName(matches[0][2])) return null;
    const match = matches[0];
    const start = match.index + match[1].length;
    ranges.push({ start, end: start + match[2].length });
  }
  // Compare every surrounding byte as separate chunks: no replacement sentinel
  // can collide with existing source or conceal a slot moving to another place.
  const chunks = [];
  let cursor = 0;
  for (const { start, end } of ranges.sort((a, b) => a.start - b.start)) {
    if (start < cursor) return null;
    chunks.push(text.slice(cursor, start));
    cursor = end;
  }
  chunks.push(text.slice(cursor));
  return chunks;
}

function smallNativeBranding(path, reader) {
  const projections = [];
  for (const snapshot of [base, 'HEAD', 'index', 'current']) {
    const entry = reader(snapshot, path);
    if (entry.type !== 'regular' || entry.mode !== '100644') return false;
    const bytes = entry.read(); // Read errors are not an admission fallback.
    let text;
    try { text = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes); }
    catch { return false; }
    const projection = path.endsWith('/app.json')
      ? brandingConfigProjection(text, snapshot, reader) : brandingSourceProjection(text, path);
    if (projection === null) return false;
    projections.push(projection);
  }
  return projections.every(value => isDeepStrictEqual(value, projections[0]));
}

function smallFrontendDiff() {
  const roots = ['frontend/apps/web/src/', 'frontend/apps/web/public/', 'frontend/apps/web/e2e/',
    'frontend/apps/native/src/', 'frontend/apps/native/assets/', 'frontend/packages/shared/src/',
    'frontend/packages/design-system/src/', 'frontend/packages/design-system/test/'];
  const files = ['frontend/apps/native/App.tsx', 'frontend/apps/native/global.css'];
  let frontend = false;
  const reader = snapshotReader(root);
  for (const path of paths) {
    if (isInfra(path) || isWorkspace(path)
        || path.split('/').some((segment) => !segment || segment === '.' || segment === '..')) return false;
    if (files.includes(path) || roots.some((prefix) => path.startsWith(prefix))) frontend = true;
    else if (nativeBrandingFiles.has(path)) {
      if (!smallNativeBranding(path, reader)) return false;
      frontend = true;
    } else if (!['README.md', 'LICENSE', 'CHANGELOG.md'].includes(path)
        && !/^LICENSE\.[^/]+$/.test(path) && !path.startsWith('docs/architecture/proposals/')) return false;
  }
  if (!frontend) return false;
  // The dispatcher owns path membership and content/identity checks. Reuse its
  // snapshot reader for representation; this does not prove UI-only semantics.
  for (const path of paths) {
    let present = false;
    for (const snapshot of [base, 'HEAD', 'index', 'current']) {
      const entry = reader(snapshot, path);
      if (!['regular', 'missing'].includes(entry.type)) return false;
      if (entry.type === 'regular') present = true;
    }
    if (!present) throw new Error(`small frontend path is absent from every snapshot: ${path}`);
  }
  return true;
}

function firstApprovedSnapshot(specPath, workPath, approvedRef, candidateSpec) {
  if (!isSha(approvedRef) || !baseFirstParents.has(approvedRef)) {
    error('Approved spec ref must be a full first-parent ancestor of comparison base');
    return;
  }
  const approvedSpec = textAt(approvedRef, specPath);
  if (field(approvedSpec, 'Status') !== 'Approved' || !equalBytes(at(approvedRef, specPath), Buffer.from(candidateSpec))) {
    error('Approved spec ref must contain the exact current Approved spec snapshot');
  }
  const parent = gitText(['rev-parse', `${approvedRef}^1`], false)?.trim();
  if (parent && equalBytes(at(parent, specPath), at(approvedRef, specPath))) {
    error('Approved spec ref must be the first-parent commit introducing the Approved snapshot');
  }
  const approvedWork = textAt(approvedRef, workPath);
  if (field(approvedWork, 'Status') !== 'Planned') error('Approved spec ref must contain the Planned work item');
}

function workChangesInRange(workPath) {
  const commits = gitText(['rev-list', '--first-parent', '--reverse', `${base}..HEAD`]).split('\n').filter(Boolean);
  const transitions = [];
  for (const commit of commits) {
    const parent = gitText(['rev-parse', `${commit}^1`], false)?.trim();
    if (!parent) continue;
    const before = at(parent, workPath);
    const after = at(commit, workPath);
    if ((before === null) !== (after === null) || (before && after && !before.equals(after))) {
      transitions.push({ commit, parent, before, after });
    }
  }
  return transitions;
}

function commitPaths(parent, commit) {
  const raw = gitBytes(['diff', '--no-renames', '--name-only', '-z', parent, commit, '--']);
  if (raw === null || raw.length === 0) return [];
  if (raw[raw.length - 1] !== 0) throw new Error(`commit path stream is not NUL terminated: ${commit}`);
  return raw.subarray(0, raw.length - 1).toString('utf8').split('\0');
}

function datasetNonempty(name) {
  const value = process.env[name];
  return value ? parseNul(value) : [];
}

function validateWorkPhase(workPath) {
  const work = textCurrent(workPath);
  const baseWork = textAt(base, workPath);
  const specPath = specPathFor(workPath);
  selectionContext = { phase: 'work', spec: specPath, work: basename(workPath, '.md') };
  validateSpecDeclaration(root, specPath, base);
  const spec = textCurrent(specPath);
  const baseSpec = textAt(base, specPath);
  if (work === null || baseWork === null) error('work phase cannot add or delete its target work item');
  if (field(baseWork, 'Status') !== 'Planned') error('work phase base must contain Status: Planned');
  if (field(spec, 'Status') !== 'Approved' || field(baseSpec, 'Status') !== 'Approved') error('work phase requires an Approved parent spec');
  if (!equalBytes(current(specPath), at(base, specPath))) error('work phase must preserve the Approved spec bytes');
  if (!sourcePaths.length) error('work phase requires at least one scoped non-artifact change');
  for (const path of [...changedSpecs, ...changedReviews, ...changedWorks]) {
    if (path !== workPath) error(`work phase cannot change another lifecycle artifact: ${path}`);
  }
  const scopes = csv(field(work, 'Path scope'));
  for (const path of sourcePaths) {
    if (!pathInScope(path, scopes)) error(`work path is outside declared Path scope: ${path}`);
  }
  const declaredSurfaces = csv(field(work, 'Surfaces'));
  for (const surface of surfaces) {
    if (!declaredSurfaces.includes(surface)) error(`work item does not cover changed surface: ${surface}`);
  }
  const dependencies = field(work, 'Depends on') === 'N/A' ? [] : csv(field(work, 'Depends on'));
  for (const dependency of dependencies) {
    const dependencyPath = `${dirname(workPath)}/${dependency}.md`;
    if (field(textAt(base, dependencyPath), 'Status') !== 'Implemented') {
      error(`work dependency must be Implemented at comparison base: ${dependency}`);
    }
  }
  compareLegacy(workPath);

  const status = field(work, 'Status');
  if (status === 'Planned') {
    if (!equalBytes(current(workPath), at(base, workPath))) error('Planned implementation candidate must preserve its work artifact');
    if (workChangesInRange(workPath).length !== 0) {
      error('Planned work cannot contain committed evidence or reset transitions');
    }
    if (trustedIntegratedPush) error('trusted push cannot integrate scoped source while work remains Planned');
    console.log('phase=work-candidate');
    return;
  }
  if (status !== 'Implemented') {
    error('work phase must remain Planned before evidence or finish Implemented');
    return;
  }

  const approvedRef = field(work, 'Approved spec ref');
  firstApprovedSnapshot(specPath, workPath, approvedRef, spec);
  const approvedWork = textAt(approvedRef, workPath);
  if (approvedWork !== null && workStatic(approvedWork) !== workStatic(work)) error('Approved work static contract changed');
  const verificationBase = field(work, 'Verification base ref');
  if (trustedIntegratedPush) {
    if (!isSha(verificationBase) || !baseFirstParents.has(verificationBase)) {
      error('integrated Verification base ref must be a trusted first-parent ancestor of the integration base');
    } else if (!firstParentSet(verificationBase).has(approvedRef)) {
      error('integrated Verification base ref must include the Approved spec ref');
    }
  } else if (verificationBase !== base) {
    error('Verification base ref must equal exact comparison base V');
  }
  if (field(work, 'Verification result') !== 'Pass' || !isActor(field(work, 'Verified by')) || !isTimestamp(field(work, 'Verified at'))) {
    error('Implemented work requires complete verifier Pass metadata');
  }
  validateResultSection(work, '## Verification Results', 'Pass');
  if (field(work, 'Merged ref') !== 'TODO') error('Merged ref is closure-owned and must remain TODO in a work PR');

  if (trustedIntegratedPush) {
    const reviewRequired = field(spec, 'Review required');
    const integratedFields = new Set([
      'Status', 'Approved spec ref', 'Verification base ref', 'Verification result', 'Verified by', 'Verified at',
      'Review result', 'Reviewed by', 'Reviewed at',
    ]);
    const integratedSections = new Set(['## Verification Results', '## Review Results']);
    if (mutableProjection(baseWork, integratedFields, integratedSections)
        !== mutableProjection(work, integratedFields, integratedSections)) {
      error('integrated work push changed content outside the exact evidence allowlist');
    }
    if (reviewRequired === 'verifier+reviewer') {
      if (field(work, 'Review result') !== 'Pass' || !isActor(field(work, 'Reviewed by'))
          || !isTimestamp(field(work, 'Reviewed at'))) {
        error('integrated reviewer-required work needs complete reviewer Pass metadata');
      }
      if (normalizeActor(field(work, 'Reviewed by')) === normalizeActor(field(spec, 'Approved by'))) {
        error('independent reviewer must differ from spec approver');
      }
      if (normalizeActor(field(work, 'Reviewed by')) === normalizeActor(field(work, 'Verified by'))) {
        error('reviewer must differ from verifier');
      }
      if (Date.parse(field(work, 'Reviewed at')) < Date.parse(field(work, 'Verified at'))) {
        error('review timestamp must not predate verifier timestamp');
      }
      validateResultSection(work, '## Review Results', 'Pass');
    } else {
      if (field(work, 'Review result') !== 'N/A' || field(work, 'Reviewed by') !== 'N/A'
          || field(work, 'Reviewed at') !== 'N/A') {
        error('integrated verifier-only work must use canonical N/A review metadata');
      }
      validateResultSection(work, '## Review Results', 'N/A');
    }
    console.log('phase=work-integrated');
    return;
  }

  const transitions = workChangesInRange(workPath);
  if (transitions.length < 1 || transitions.length > 2) error('work branch must contain one verifier transition and at most one reviewer transition');
  const verifier = transitions[0];
  if (!verifier || field(verifier.before?.toString('utf8'), 'Status') !== 'Planned'
      || field(verifier.after?.toString('utf8'), 'Status') !== 'Implemented') {
    error('initial evidence transition must be Planned -> Implemented');
  } else {
    const verifierCommitPaths = commitPaths(verifier.parent, verifier.commit);
    if (verifierCommitPaths.length !== 1 || verifierCommitPaths[0] !== workPath) {
      error('verifier evidence commit may change only the target work item');
    }
    const reviewRequired = field(spec, 'Review required');
    const verifierFields = new Set(['Status', 'Approved spec ref', 'Verification base ref', 'Verification result', 'Verified by', 'Verified at']);
    const verifierSections = new Set(['## Verification Results']);
    if (reviewRequired === 'verifier') {
      for (const key of ['Review result', 'Reviewed by', 'Reviewed at']) verifierFields.add(key);
      verifierSections.add('## Review Results');
    }
    if (mutableProjection(verifier.before.toString('utf8'), verifierFields, verifierSections)
        !== mutableProjection(verifier.after.toString('utf8'), verifierFields, verifierSections)) {
      error('verifier transition changed content outside the exact evidence allowlist');
    }
    const verifierBytes = verifier.after;
    const verifierText = verifierBytes.toString('utf8');
    if (field(verifierText, 'Verification base ref') !== base) error('committed verifier snapshot must bind exact V');
    const postVerifierCommits = gitText(['rev-list', '--first-parent', '--reverse', `${verifier.commit}..HEAD`]).split('\n').filter(Boolean);
    for (const commit of postVerifierCommits) {
      const parent = gitText(['rev-parse', `${commit}^1`]).trim();
      const changed = commitPaths(parent, commit);
      if (changed.some((path) => path !== workPath)) error(`source or unrelated path changed after verifier evidence: ${commit}`);
    }
    for (const name of ['PINPOP_STAGED_DATASET', 'PINPOP_UNSTAGED_DATASET', 'PINPOP_UNTRACKED_DATASET']) {
      for (const path of datasetNonempty(name)) {
        if (path !== workPath) error(`uncommitted source exists after verifier evidence: ${path}`);
      }
    }

    if (reviewRequired === 'verifier+reviewer') {
      if (field(work, 'Review result') === 'Pending') {
        if (transitions.length !== 1 || !equalBytes(current(workPath), verifierBytes)) error('pending-review candidate must equal the committed verifier snapshot');
      } else {
        if (transitions.length !== 2) error('reviewer-required work needs exactly one reviewer completion transition');
        const reviewer = transitions[1];
        const reviewerFields = new Set(['Review result', 'Reviewed by', 'Reviewed at']);
        const reviewerSections = new Set(['## Review Results']);
        if (mutableProjection(reviewer.before.toString('utf8'), reviewerFields, reviewerSections)
            !== mutableProjection(reviewer.after.toString('utf8'), reviewerFields, reviewerSections)) {
          error('reviewer transition changed content outside the exact review allowlist');
        }
        if (!equalBytes(reviewer.before, verifierBytes) || !equalBytes(current(workPath), reviewer.after)) {
          error('reviewer completion must preserve the exact verifier snapshot and final work bytes');
        }
        if (field(work, 'Review result') !== 'Pass' || !isActor(field(work, 'Reviewed by')) || !isTimestamp(field(work, 'Reviewed at'))) {
          error('reviewer completion requires complete Pass metadata');
        }
        if (normalizeActor(field(work, 'Reviewed by')) === normalizeActor(field(spec, 'Approved by'))) {
          error('independent reviewer must differ from spec approver');
        }
        if (normalizeActor(field(work, 'Reviewed by')) === normalizeActor(field(work, 'Verified by'))) {
          error('reviewer must differ from verifier');
        }
        if (Date.parse(field(work, 'Reviewed at')) < Date.parse(field(work, 'Verified at'))) {
          error('review timestamp must not predate verifier timestamp');
        }
        validateResultSection(work, '## Review Results', 'Pass');
      }
    } else {
      if (transitions.length !== 1) error('verifier-only work cannot add a reviewer transition');
      if (!equalBytes(current(workPath), verifierBytes)) error('verifier-only candidate must equal the committed verifier snapshot');
      if (field(work, 'Review result') !== 'N/A' || field(work, 'Reviewed by') !== 'N/A' || field(work, 'Reviewed at') !== 'N/A') {
        error('verifier-only work must use canonical N/A review metadata');
      }
      validateResultSection(work, '## Review Results', 'N/A');
    }
  }
  console.log('phase=work');
}

function validateClosure(specPath) {
  const slug = featureSlug(specPath);
  const spec = textCurrent(specPath);
  const evidence = field(spec, 'Implementation ref');
  const impact = closureImpact(root, evidence, base, trustedEndpoint, specPath);
  validateSpecDeclaration(root, specPath, evidence);
  const beforeSpec = textAt(evidence, specPath);
  ensureArtifactOnly(slug);
  console.log(`closure completion records: E=${evidence} V=${base} D=${trustedEndpoint}`);
  if (field(beforeSpec, 'Status') !== 'Approved' || field(spec, 'Status') !== 'Reviewed') error('closure must transition Approved -> Reviewed');
  if (field(spec, 'Review result') !== 'Pass') error('closure cannot introduce Owner override or a non-Pass review result');
  if (specContract(beforeSpec) !== specContract(spec)) error('closure changed the Approved contract, plan, or acceptance criteria');
  if (field(section(spec, '## Verification Results'), 'Base ref') !== evidence) error('closure Verification Results Base ref must equal exact E');
  const reviewRequired = field(spec, 'Review required');
  if (reviewRequired === 'verifier+reviewer') {
    const reviewPath = `docs/specs/features/${slug}/review.md`;
    const review = textCurrent(reviewPath);
    if (review === null || field(review, 'Result') !== 'Pass' || field(review, 'Base ref') !== evidence || field(review, 'Implementation ref') !== evidence) error('closure requires a Pass review.md bound to exact E');
  }

  const workDir = join(root, `docs/specs/features/${slug}/work-items`);
  const workNames = readdirSync(workDir).filter((name) => name.endsWith('.md')).sort();
  const live = [];
  const mergeRefs = new Map();
  for (const name of workNames) {
    const workPath = `docs/specs/features/${slug}/work-items/${name}`;
    const before = textAt(base, workPath);
    const after = textCurrent(workPath);
    const oldStatus = field(before, 'Status');
    if (oldStatus === 'Superseded') {
      if (!equalBytes(at(base, workPath), current(workPath))) error(`closure must preserve Superseded work: ${workPath}`);
      continue;
    }
    if (oldStatus !== 'Implemented' || field(after, 'Status') !== 'Merged') {
      error(`closure requires every live work to transition Implemented -> Merged: ${workPath}`);
      continue;
    }
    const allowedFields = new Set(['Status', 'Merged ref']);
    if (mutableProjection(before, allowedFields, new Set()) !== mutableProjection(after, allowedFields, new Set())) {
      error(`closure changed immutable work evidence or contract: ${workPath}`);
    }
    compareLegacy(workPath);
    const mergeRef = field(after, 'Merged ref');
    if (!isSha(mergeRef) || !baseFirstParents.has(mergeRef)) error(`Merged ref must be a trusted first-parent commit: ${workPath}`);
    if (mergeRefs.has(mergeRef)) error(`live work items cannot share Merged ref: ${mergeRef}`);
    mergeRefs.set(mergeRef, workPath);
    if (!equalBytes(at(mergeRef, workPath), at(base, workPath))) error(`Merged ref must contain exact Implemented work blob: ${workPath}`);
    const parent = gitText(['rev-parse', `${mergeRef}^1`], false)?.trim();
    if (!parent || field(textAt(parent, workPath), 'Status') !== 'Planned') error(`work merge first parent must contain Planned status: ${workPath}`);
    live.push({ path: workPath, source: after, mergeRef });
  }
  if (!live.length) error('closure requires at least one live work item');
  if (changedWorks.length !== live.length) error('closure must change every live work item and no frozen work item');
  for (const item of live) {
    const dependencies = field(item.source, 'Depends on') === 'N/A' ? [] : csv(field(item.source, 'Depends on'));
    for (const dependency of dependencies) {
      const dependencyPath = `${dirname(item.path)}/${dependency}.md`;
      const dependencyRef = field(textCurrent(dependencyPath), 'Merged ref');
      if (!baseFirstParents.has(dependencyRef)) error(`dependency Merged ref is not trusted: ${dependency}`);
      const order = [...baseFirstParents];
      if (order.indexOf(dependencyRef) <= order.indexOf(item.mergeRef)) error(`dependency must merge before dependent work: ${dependency}`);
    }
  }
  compareLegacy(specPath);
  selectionContext = { phase: 'closure', spec: specPath, impact,
    merges: live.map((item) => ({ path: item.path, merge: item.mergeRef })) };
  // Canonical dispatch freezes this once in writeSelectionInput. Standalone
  // lifecycle validation must enforce the same actual merge/scope boundary.
  if (!failed && !process.env.PINPOP_SPEC_SELECTION_OUTPUT) {
    const output = mkdtempSync(join(tmpdir(), 'pinpop-closure-lineage-'));
    try { freezeClosureInputs(root, evidence, specPath, selectionContext.merges, output); }
    finally { rmSync(output, { recursive: true, force: true }); }
  }
  console.log('phase=closure');
}

try {
  if (changedExecutions.length) {
    selectionContext = { phase: 'execution' };
    if (changedExecutions.length !== paths.length) error('execution records cannot be mixed with other paths');
    if (!process.env.PINPOP_SPEC_SELECTION_OUTPUT) {
      const validation = spawnSync('bash', [join(root, 'scripts/harness/validate-executions.sh')], {
        cwd: root,
        encoding: 'utf8',
        env: { ...process.env, PINPOP_BASE_REF: base, PINPOP_SKIP_BASE_TERMINAL: '1' },
      });
      process.stdout.write(validation.stdout || '');
      process.stderr.write(validation.stderr || '');
      if (validation.status !== 0) failed = true;
    }
    console.log('phase=execution');
  } else if (changedSpecs.length) {
    if (changedSpecs.length !== 1) error('one PR may transition only one feature spec');
    const status = field(textCurrent(changedSpecs[0]), 'Status');
    if (status === 'Approved') validateSpecPhase(changedSpecs[0]);
    else if (status === 'Reviewed') validateClosure(changedSpecs[0]);
    else error('changed spec must finish Approved or Reviewed');
  } else if (changedWorks.length > 1) {
    error('work PR may change exactly one work item');
  } else if (changedReviews.length && !changedWorks.length) {
    error('review.md can change only in a closure PR');
  } else if (!changedWorks.length && smallFrontendDiff()) {
    console.log('phase=small');
  } else if (sourcePaths.length || changedWorks.length === 1) {
    let workPath = changedWorks[0];
    if (!workPath) {
      const matches = candidateWorkPaths();
      if (matches.length !== 1) error(`current source diff must match exactly one Planned work item; found ${matches.length}`);
      else [workPath] = matches;
    }
    if (workPath) validateWorkPhase(workPath);
  } else {
    console.log('phase=small');
  }
} catch (cause) {
  error(cause.message);
}

if (failed) process.exit(1);
emitSelectionInput();
console.log('PR lifecycle validation passed');
