import { lstatSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { join, basename, dirname } from 'node:path';
import { spawnSync } from 'node:child_process';
import { validateSpecDeclaration } from './spec-validation-contract.mjs';
import { readInventory } from './document-impact.mjs';

const root = process.env.PINPOP_ROOT_DIR || process.cwd();
const featureRoot = process.env.PINPOP_FEATURE_ROOT || join(root, 'docs/specs/features');
const template = join(root, 'docs/specs/templates/work-item.template.md');
const baseInput = process.env.PINPOP_BASE_REF || 'origin/develop';
const skipReviewed = process.env.PINPOP_SKIP_BASE_REVIEWED !== '0';
const allowPendingReview = process.env.PINPOP_ALLOW_PENDING_WORK_REVIEW === '1';
const changedPathsDataset = process.env.PINPOP_CHANGED_PATHS_DATASET || '';
let failed = false;
let count = 0;

let selectedFeatures = null;
if (changedPathsDataset) {
  try {
    const raw = readFileSync(changedPathsDataset);
    if (raw.length > 0 && raw[raw.length - 1] !== 0) throw new Error('dataset is not NUL terminated');
    selectedFeatures = new Set();
    const paths = raw.length === 0 ? [] : raw.subarray(0, raw.length - 1).toString('utf8').split('\0');
    for (const path of paths) {
      const match = path.match(/^docs\/specs\/features\/([a-z0-9]+(?:-[a-z0-9]+)*)\/(?:spec|review)\.md$/)
        || path.match(/^docs\/specs\/features\/([a-z0-9]+(?:-[a-z0-9]+)*)\/work-items\/[a-z0-9]+(?:-[a-z0-9]+)*\.md$/);
      if (match) selectedFeatures.add(match[1]);
    }
  } catch (cause) {
    console.error(`error: cannot read changed artifact dataset: ${cause.message}`);
    process.exit(1);
  }
}

function error(message) { console.error(`error: ${message}`); failed = true; }
function git(args, encoding = 'utf8') { return spawnSync('git', args, { cwd: root, encoding }); }
function resolve(ref) {
  const result = git(['rev-parse', '--verify', `${ref}^{commit}`]);
  return result.status === 0 ? result.stdout.trim() : null;
}
const base = resolve(baseInput);
const inventory = readInventory(root, base);

function hiddenIndexFlag(path) {
  const result = git(['ls-files', '-v', '--', path]);
  if (result.status !== 0) return true;
  return result.stdout.split('\n').filter(Boolean)
    .some((line) => line[0] === 'S' || /[a-z]/.test(line[0]));
}
function diffChanged(args) {
  const result = git(['diff', '--quiet', ...args]);
  if (result.status === 0) return false;
  if (result.status === 1) return true;
  return null;
}
function validateSourceRepresentation(path) {
  if (inventory && path.startsWith('docs/specs/features/')) return;
  if (hiddenIndexFlag(path)) {
    error(`${path}: hidden index flags are forbidden for lifecycle artifacts`);
    return;
  }
  const committed = base ? diffChanged([base, 'HEAD', '--', path]) : false;
  const staged = diffChanged(['--cached', 'HEAD', '--', path]);
  const unstaged = diffChanged(['--', path]);
  if ([committed, staged, unstaged].includes(null)) {
    error(`${path}: cannot compare lifecycle artifact source representations`);
  } else if (committed && (staged || unstaged)) {
    error(`${path}: committed work content must match its HEAD, index and worktree snapshots`);
  } else if (staged && unstaged) {
    error(`${path}: committed or staged work content must match its worktree snapshot`);
  }
}

function nulGitPaths(args, label) {
  const result = git(args, null);
  if (result.status !== 0) {
    error(`${label}: cannot enumerate lifecycle artifact source paths`);
    return [];
  }
  const raw = result.stdout;
  if (raw.length === 0) return [];
  if (raw[raw.length - 1] !== 0) {
    error(`${label}: lifecycle artifact path stream is not NUL terminated`);
    return [];
  }
  try {
    return new TextDecoder('utf-8', { fatal: true })
      .decode(raw.subarray(0, raw.length - 1)).split('\0');
  } catch {
    error(`${label}: lifecycle artifact path stream is not valid UTF-8`);
    return [];
  }
}

function read(path) { try { return readFileSync(path, 'utf8'); } catch { return null; } }
function relative(path) { return path.startsWith(`${root}/`) ? path.slice(root.length + 1) : path; }
function at(ref, path) {
  if (!ref) return null;
  const result = git(['show', `${ref}:${path}`]);
  return result.status === 0 ? result.stdout : null;
}
function field(source, key) {
  if (source === null) return '';
  const line = source.split('\n').find((candidate) => candidate.startsWith(`${key}: `));
  return line ? line.slice(key.length + 2) : '';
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
function csv(value) { return value.split(',').map((item) => item.trim()).filter(Boolean); }
function isSha(value) { return /^[0-9a-f]{40}$/.test(value) && resolve(value) === value; }
function isTimestamp(value) {
  return /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/.test(value)
    && !Number.isNaN(Date.parse(value))
    && new Date(value).toISOString().replace('.000Z', 'Z') === value;
}
function isActor(value) { return /^[A-Za-z0-9][A-Za-z0-9.@_+-]*$/.test(value) && !/^(?:TODO|TBD|N\/A|Pending)$/i.test(value); }
function actor(value) { return value.toLowerCase().replace(/[^a-z0-9]/g, ''); }

const metadataKeys = [
  'Status', 'Feature slug', 'Work ID', 'Approved spec ref', 'Surfaces', 'Path scope',
  'Acceptance criteria', 'Depends on', 'Owner', 'Merged ref', 'Verification base ref',
  'Verification result', 'Verified by', 'Verified at', 'Review result', 'Reviewed by', 'Reviewed at',
];
const legacyHeadings = new Set([
  '## Scope Amendments', '## Branch Impact Projections', '## Verification Digest', '## Projected Evidence',
]);

function metadata(source) {
  const lines = source.split('\n');
  const stop = lines.findIndex((line) => /^##(?:[ \t]+|$)/.test(line));
  return lines.slice(1, stop < 0 ? lines.length : stop).filter(Boolean).map((line) => {
    const separator = line.indexOf(': ');
    return separator < 1 ? '__INVALID__' : line.slice(0, separator);
  });
}
function headings(source) { return source.split('\n').filter((line) => /^##(?:[ \t]+|$)/.test(line)); }
function expectedHeadings(source) {
  const values = ['## Scope'];
  if (source.includes('\n## Scope Amendments\n')) values.push('## Scope Amendments');
  values.push('## Merge Safety', '## Verification Plan');
  for (const heading of ['## Branch Impact Projections', '## Verification Digest', '## Projected Evidence']) {
    if (source.includes(`\n${heading}\n`)) values.push(heading);
  }
  values.push('## Verification Results', '## Review Results');
  if (field(source, 'Status') === 'Superseded') values.push('## Supersession');
  return values;
}
function staticContract(source) {
  return [source.split('\n')[0], ...['Feature slug', 'Work ID', 'Surfaces', 'Path scope', 'Acceptance criteria', 'Depends on', 'Owner']
    .map((key) => `${key}: ${field(source, key)}`),
  '## Scope', section(source, '## Scope'),
  '## Merge Safety', section(source, '## Merge Safety'),
  '## Verification Plan', section(source, '## Verification Plan')].join('\n');
}
function validateResult(source, heading, expected, label) {
  const body = section(source, heading);
  const resultLines = body.split('\n').filter((line) => line.startsWith('Result: '));
  if (resultLines.length !== 1 || resultLines[0] !== `Result: ${expected}`) {
    error(`${label}: ${heading} requires exactly one Result: ${expected}`);
  }
  if (expected === 'Pending') {
    const canonical = heading === '## Verification Results'
      ? 'Result: Pending\n- Command: TODO\n  - Result: Pending'
      : 'Result: Pending\n- Finding: Pending';
    if (body.split('\n').filter(Boolean).join('\n') !== canonical) error(`${label}: ${heading} has noncanonical Pending content`);
  } else if (expected === 'N/A') {
    if (body.split('\n').filter(Boolean).join('\n') !== 'Result: N/A\n- Finding: N/A') {
      error(`${label}: ${heading} N/A must use the canonical result shape`);
    }
  } else if (/\b(?:TODO|TBD|Pending)\b/.test(body)) {
    error(`${label}: ${heading} final evidence contains a placeholder`);
  } else if (expected === 'Pass' && !body.split('\n').slice(1).some((line) => /[A-Za-z0-9가-힣]/.test(line))) {
    error(`${label}: ${heading} Pass needs concrete evidence`);
  }
}
function compareLegacy(path) {
  if (!base) {
    const source = read(join(root, path)) || '';
    if (source.split('\n').some((line) => line.startsWith('- Freshness mode:') || line.startsWith('- Branch impact mode:') || legacyHeadings.has(line))) {
      error(`${path}: a new artifact cannot declare legacy compatibility metadata`);
    }
    return;
  }
  const result = spawnSync('node', [join(root, 'scripts/harness/legacy-compatibility.mjs'), root, base, path], { cwd: root, encoding: 'utf8' });
  if (result.status !== 0) { process.stderr.write(result.stderr || ''); failed = true; }
}
function baseSpecReviewed(specPath) { return inventory ? inventory.baseStatuses[specPath] === 'Reviewed' : base && field(at(base, specPath), 'Status') === 'Reviewed'; }

function validateShape(source, label) {
  if (!source.startsWith('# Work Item: ') || source.split('\n')[0].trim() === '# Work Item:') error(`${label}: invalid work-item title`);
  if (JSON.stringify(metadata(source)) !== JSON.stringify(metadataKeys)) error(`${label}: metadata keys must match the canonical set and order`);
  const actual = headings(source);
  const expected = expectedHeadings(source);
  if (JSON.stringify(actual) !== JSON.stringify(expected)) error(`${label}: headings must match the canonical set and order`);
  for (const heading of legacyHeadings) {
    if (actual.filter((value) => value === heading).length > 1) error(`${label}: duplicate legacy heading: ${heading}`);
  }
}
function validateScope(source, label) {
  const value = field(source, 'Path scope');
  if (!value || /^\s|\s$|,[^ ]|, {2,}/.test(value)) error(`${label}: Path scope must use comma-space separators`);
  const entries = csv(value);
  if (new Set(entries).size !== entries.length) error(`${label}: duplicate Path scope entry`);
  for (const entry of entries) {
    if (!/^[A-Za-z0-9._-]+(?:\/[A-Za-z0-9._-]+)*\/?$/.test(entry) || /(^|\/)\.\.?($|\/)/.test(entry)) {
      error(`${label}: invalid canonical Path scope: ${entry}`);
    }
  }
}
function validateSupersession(source, label) {
  const lines = section(source, '## Supersession').split('\n').filter(Boolean);
  if (lines.length !== 3 || !lines[0].startsWith('Superseded reason: ')
      || !lines[1].startsWith('Replan approval: ') || !lines[2].startsWith('Superseded at: ')) {
    error(`${label}: Supersession must contain the canonical three fields`);
    return;
  }
  if (/\b(?:TODO|TBD|N\/A|Pending)\b/.test(lines.join('\n')) || !isTimestamp(lines[2].slice('Superseded at: '.length))) {
    error(`${label}: Supersession values must be concrete and timestamped`);
  }
}

function validateWork(path, source, specPath, spec) {
  const label = path;
  count += 1;
  validateShape(source, label);
  compareLegacy(path);
  const slug = basename(dirname(specPath));
  const workId = basename(path, '.md');
  if (field(source, 'Feature slug') !== `\`${slug}\``) error(`${label}: Feature slug must match its directory`);
  if (field(source, 'Work ID') !== `\`${workId}\``) error(`${label}: Work ID must match its filename`);
  if (!isActor(field(source, 'Owner'))) error(`${label}: Owner must identify an accountable actor`);
  const status = field(source, 'Status');
  if (!['Planned', 'Implemented', 'Merged', 'Superseded'].includes(status)) error(`${label}: invalid Status: ${status}`);
  const declaredSurfaces = csv(field(source, 'Surfaces'));
  const parentSurfaces = csv(field(spec, 'Surfaces'));
  for (const surface of declaredSurfaces) {
    if (!['backend', 'web', 'native', 'shared', 'infra', 'repository'].includes(surface)) error(`${label}: invalid surface: ${surface}`);
    if (status !== 'Superseded' && !parentSurfaces.includes(surface)) error(`${label}: surface is absent from parent spec: ${surface}`);
  }
  if (new Set(declaredSurfaces).size !== declaredSurfaces.length) error(`${label}: duplicate surface`);
  validateScope(source, label);
  const specAcs = new Set(section(spec, '## Acceptance Criteria').split('\n')
    .map((line) => line.match(/^- \[[ xX]\] (AC\d+):/)?.[1]).filter(Boolean));
  const closureAcs = new Set(section(spec, '## Acceptance Criteria').split('\n')
    .map((line) => line.match(/^- \[[ xX]\] (AC\d+) \(closure\):/)?.[1]).filter(Boolean));
  for (const ac of csv(field(source, 'Acceptance criteria'))) {
    if (!/^AC[1-9][0-9]*$/.test(ac) || (status !== 'Superseded' && (!specAcs.has(ac) || closureAcs.has(ac)))) error(`${label}: invalid work AC mapping: ${ac}`);
  }
  const workDir = dirname(join(root, path));
  const dependencies = field(source, 'Depends on') === 'N/A' ? [] : csv(field(source, 'Depends on'));
  for (const dependency of dependencies) {
    if (!/^[a-z0-9]+(?:-[a-z0-9]+)*$/.test(dependency) || dependency === workId || !read(join(workDir, `${dependency}.md`))) {
      error(`${label}: invalid dependency: ${dependency}`);
    } else if (status !== 'Superseded' && field(read(join(workDir, `${dependency}.md`)), 'Status') === 'Superseded') {
      error(`${label}: live work cannot depend on Superseded work: ${dependency}`);
    }
  }
  for (const heading of ['## Scope', '## Merge Safety', '## Verification Plan']) {
    if (!/[A-Za-z0-9가-힣]/.test(section(source, heading))) error(`${label}: ${heading} must be meaningful`);
  }
  const specStatus = field(spec, 'Status');
  const reviewRequired = field(spec, 'Review required');
  if (status === 'Planned' || status === 'Superseded') {
    for (const [key, expected] of [
      ['Approved spec ref', 'TODO'], ['Merged ref', 'TODO'], ['Verification base ref', 'TODO'],
      ['Verification result', 'Pending'], ['Verified by', 'TODO'], ['Verified at', 'TODO'],
      ['Review result', 'Pending'], ['Reviewed by', 'TODO'], ['Reviewed at', 'TODO'],
    ]) if (field(source, key) !== expected) error(`${label}: ${status} requires ${key}: ${expected}`);
    validateResult(source, '## Verification Results', 'Pending', label);
    validateResult(source, '## Review Results', 'Pending', label);
    if (status === 'Planned' && !['Draft', 'Ready', 'Approved'].includes(specStatus)) error(`${label}: Planned is invalid under ${specStatus}`);
    if (status === 'Superseded') validateSupersession(source, label);
    return;
  }
  if (!isSha(field(source, 'Approved spec ref')) || !isSha(field(source, 'Verification base ref'))) error(`${label}: completed work requires resolvable SHA refs`);
  if (field(source, 'Verification result') !== 'Pass' || !isActor(field(source, 'Verified by')) || !isTimestamp(field(source, 'Verified at'))) {
    error(`${label}: completed work requires verifier Pass metadata`);
  }
  validateResult(source, '## Verification Results', 'Pass', label);
  if (reviewRequired === 'verifier+reviewer') {
    if (field(source, 'Review result') === 'Pending' && allowPendingReview && status === 'Implemented') {
      validateResult(source, '## Review Results', 'Pending', label);
    } else {
      if (field(source, 'Review result') !== 'Pass' || !isActor(field(source, 'Reviewed by')) || !isTimestamp(field(source, 'Reviewed at'))) {
        error(`${label}: reviewer-required work needs reviewer Pass metadata`);
      }
      if (actor(field(source, 'Reviewed by')) === actor(field(spec, 'Approved by'))) error(`${label}: reviewer must differ from spec approver`);
      if (actor(field(source, 'Reviewed by')) === actor(field(source, 'Verified by'))) error(`${label}: reviewer must differ from verifier`);
      if (Date.parse(field(source, 'Reviewed at')) < Date.parse(field(source, 'Verified at'))) {
        error(`${label}: reviewer timestamp must not predate verifier timestamp`);
      }
      validateResult(source, '## Review Results', 'Pass', label);
    }
  } else {
    for (const [key, expected] of [['Review result', 'N/A'], ['Reviewed by', 'N/A'], ['Reviewed at', 'N/A']]) {
      if (field(source, key) !== expected) error(`${label}: verifier-only work requires ${key}: N/A`);
    }
    validateResult(source, '## Review Results', 'N/A', label);
  }
  const approvedRef = field(source, 'Approved spec ref');
  const approvedSpec = at(approvedRef, specPath);
  const approvedWork = at(approvedRef, path);
  if (field(approvedSpec, 'Status') !== 'Approved' || field(approvedWork, 'Status') !== 'Planned') error(`${label}: Approved spec ref lacks Approved/Planned snapshot`);
  if (approvedWork && staticContract(approvedWork) !== staticContract(source)) error(`${label}: approved static work contract changed`);
  const ancestry = git(['merge-base', '--is-ancestor', approvedRef, field(source, 'Verification base ref')]);
  if (ancestry.status !== 0) error(`${label}: Verification base must include Approved spec ref`);
  if (status === 'Implemented') {
    if (field(source, 'Merged ref') !== 'TODO' || specStatus !== 'Approved') error(`${label}: Implemented work requires Merged ref TODO under Approved spec`);
  } else {
    if (!isSha(field(source, 'Merged ref')) || !['Implemented', 'Reviewed'].includes(specStatus)) error(`${label}: Merged work requires a valid merge ref under terminalizing spec`);
  }
}

function validateFeatureGraph(workSources, label) {
  const graph = new Map();
  for (const [id, source] of workSources) graph.set(id, field(source, 'Depends on') === 'N/A' ? [] : csv(field(source, 'Depends on')));
  const visiting = new Set(); const visited = new Set();
  function visit(id) {
    if (visiting.has(id)) { error(`${label}: dependency cycle contains ${id}`); return; }
    if (visited.has(id)) return;
    visiting.add(id); for (const dependency of graph.get(id) || []) visit(dependency); visiting.delete(id); visited.add(id);
  }
  for (const id of graph.keys()) visit(id);
}

let templateSource = null;
try {
  const templateStat = lstatSync(template);
  if (!templateStat.isFile() || templateStat.isSymbolicLink() || (templateStat.mode & 0o111) !== 0) {
    error('docs/specs/templates/work-item.template.md: template must be a non-executable regular file');
  } else {
    templateSource = read(template);
  }
} catch {
  error('docs/specs/templates/work-item.template.md: template is missing');
}
validateSourceRepresentation(relative(template));
if (templateSource !== null) validateShape(templateSource, 'docs/specs/templates/work-item.template.md');

if (!inventory) {
const sourcePathCandidates = new Set();
if (base) {
  for (const path of nulGitPaths(
    ['ls-tree', '-r', '--name-only', '-z', base, '--', 'docs/specs/features'],
    'base feature tree',
  )) sourcePathCandidates.add(path);
}
for (const path of nulGitPaths(
  ['ls-tree', '-r', '--name-only', '-z', 'HEAD', '--', 'docs/specs/features'],
  'HEAD feature tree',
)) sourcePathCandidates.add(path);
for (const path of nulGitPaths(
  ['ls-files', '-z', '--', 'docs/specs/features'],
  'index feature tree',
)) sourcePathCandidates.add(path);
for (const path of [...sourcePathCandidates].sort()) {
  if (/^docs\/specs\/features\/[a-z0-9]+(?:-[a-z0-9]+)*\/spec\.md$/.test(path)
      || /^docs\/specs\/features\/[a-z0-9]+(?:-[a-z0-9]+)*\/review\.md$/.test(path)
      || /^docs\/specs\/features\/[a-z0-9]+(?:-[a-z0-9]+)*\/work-items\/[a-z0-9]+(?:-[a-z0-9]+)*\.md$/.test(path)
      || path === 'docs/specs/features/.gitkeep') {
    validateSourceRepresentation(path);
  } else {
    error(`${path}: non-canonical feature spec tree entry exists in base, HEAD or index`);
  }
}

}

for (const slug of readdirSync(featureRoot).sort()) {
  if (selectedFeatures !== null && !selectedFeatures.has(slug)) continue;
  const dir = join(featureRoot, slug);
  let stat; try { stat = statSync(dir); } catch { continue; }
  if (!stat.isDirectory()) continue;
  const specPath = `docs/specs/features/${slug}/spec.md`;
  validateSourceRepresentation(specPath);
  const spec = read(join(root, specPath));
  if (spec === null) { error(`${specPath}: missing spec`); continue; }
  if (skipReviewed && baseSpecReviewed(specPath)) continue;
  try { validateSpecDeclaration(root, specPath, base); }
  catch (cause) { error(`${specPath}: ${cause.message}`); }
  const workDir = join(dir, 'work-items');
  let names = []; try { names = readdirSync(workDir).filter((name) => name.endsWith('.md')).sort(); } catch { names = []; }
  const workSources = new Map();
  for (const name of names) {
    const path = `docs/specs/features/${slug}/work-items/${name}`;
    validateSourceRepresentation(path);
    const source = read(join(root, path));
    workSources.set(name.slice(0, -3), source);
    validateWork(path, source, specPath, spec);
  }
  if (field(spec, 'Status') !== 'Draft') {
    const declared = section(spec, '## Work Items').split('\n').map((line) => line.match(/^- `([^`]+)`$/)?.[1]).filter(Boolean).sort();
    if (JSON.stringify(declared) !== JSON.stringify([...workSources.keys()].sort())) error(`${specPath}: Work Items must declare every work file exactly once`);
    const assigned = new Set();
    for (const source of workSources.values()) if (field(source, 'Status') !== 'Superseded') for (const ac of csv(field(source, 'Acceptance criteria'))) assigned.add(ac);
    const required = section(spec, '## Acceptance Criteria').split('\n')
      .map((line) => line.match(/^- \[[ xX]\] (AC\d+):/)?.[1]).filter(Boolean);
    for (const ac of required) if (!assigned.has(ac)) error(`${specPath}: acceptance criterion is not assigned: ${ac}`);
    validateFeatureGraph(workSources, specPath);
  }
}

if (failed) { console.error('work-item validation failed'); process.exit(1); }
console.log(`work-item validation passed (${count} work items)`);
