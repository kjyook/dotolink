import { createHash } from 'node:crypto';
import { execFileSync, spawnSync } from 'node:child_process';
import { cpSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync, rmSync, realpathSync, readdirSync, lstatSync, readlinkSync, chmodSync, symlinkSync } from 'node:fs';
import { join, dirname, sep } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { createInventory, readInventory, selectDocuments, readBlobBytes } from './document-impact.mjs';

const harness = dirname(fileURLToPath(import.meta.url));
function run(root, base, input, selected, candidateRoot = root, candidateBase = base, documentHarness = harness) {
  const inventory = readInventory(root, base, input);
  const selection = JSON.parse(readFileSync(join(selected, 'document-selection.json'), 'utf8'));
  console.log(`document inventory: ${inventory.stats.entries} entries, ${inventory.stats.gitQueries} Git queries, ${inventory.stats.milliseconds}ms (structural/metadata only)`);
  console.log(`document targets: ${selection.features.length} features, ${selection.executions.length} execution records; ${selection.fullReason || 'affected documents and typed references'}`);
  for (const feature of selection.features) console.log(`document feature ${feature}: ${selection.reasons[feature].join('; ')}`);
  const env = { ...process.env, PINPOP_ROOT_DIR: root, PINPOP_BASE_REF: base, GIT_NO_REPLACE_OBJECTS: '1',
    PINPOP_FEATURE_ROOT: join(root, 'docs/specs/features'), PINPOP_DOMAIN_ROOT: join(root, 'docs/rules/domains'),
    PINPOP_EXECUTION_ROOT: join(root, 'docs/executions'), PINPOP_SPEC_SELECTION_OUTPUT: input,
    PINPOP_CHANGED_PATHS_DATASET: join(selected, 'documents.nul'), PINPOP_SKIP_BASE_REVIEWED: '1', PINPOP_SKIP_BASE_TERMINAL: '1', PINPOP_ALLOW_PENDING_WORK_REVIEW: '1' };
  const guard = mkdtempSync(join(tmpdir(), 'pinpop-document-identity-'));
  const hash = (path) => createHash('sha256').update(readFileSync(path)).digest('hex');
  const snapshot = (path) => {
    const stat = lstatSync(path);
    if (stat.isDirectory()) return [path, 'directory', readdirSync(path).sort().map((name) => snapshot(join(path, name)))];
    if (stat.isSymbolicLink()) return [path, 'symlink', readlinkSync(path)];
    if (stat.isFile()) return [path, stat.mode & 0o111 ? '100755' : '100644', hash(path)];
    throw new Error(`unsupported document input type: ${path}`);
  };
  const controls = () => JSON.stringify([input, selected, ...(candidateRoot === root ? [] : [join(root, 'docs'), join(root, 'scripts/harness')])].map(snapshot));
  const head = execFileSync('git', ['rev-parse', 'HEAD'], { cwd: candidateRoot, env, encoding: 'utf8' }).trim();
  const identity = (name) => {
    const file = join(guard, name);
    execFileSync(process.execPath, [join(harness, 'candidate-identity.mjs'), file, candidateBase, candidateBase, head, '-'], { cwd: candidateRoot, env });
    return candidateRoot === root ? readFileSync(file)
      : Buffer.concat([readFileSync(file), Buffer.from(createInventory(root, base).identity)]);
  };
  try {
    const before = identity('before');
    const controlsBefore = controls();
    for (const script of ['validate-specs.sh', 'validate-work-items.sh', 'validate-executions.sh']) {
      const result = spawnSync('bash', [join(documentHarness, script)], { cwd: root, env, stdio: 'inherit' });
      if (result.status !== 0) throw new Error(`${script} failed`);
      if (controls() !== controlsBefore) throw new Error('frozen dispatcher input or output was mutated during document validation (including E document references)');
      if (!before.equals(identity('after'))) throw new Error('document validator changed the Git-visible candidate');
    }
  } finally { rmSync(guard, { recursive: true, force: true }); }
}
// Validate the completion against its historical contract/reference snapshot.
// No E..D path analysis or validation of other features introduced by B.
function closureDocuments(root, base, context, originalInput, originalSelected) {
  const output = mkdtempSync(join(tmpdir(), 'pinpop-closure-documents-'));
  const view = join(output, 'view'); mkdirSync(view);
  const evidence = context.impact.evidence;
  const env = { ...process.env, GIT_NO_REPLACE_OBJECTS: '1' };
  const git = (cwd, ...args) => execFileSync('git', args, { cwd, env, maxBuffer: 64 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'] });
  try {
    git(view, 'init', '-q');
    const objects = git(root, 'rev-parse', '--path-format=absolute', '--git-path', 'objects').toString().trim();
    mkdirSync(join(view, '.git/objects/info'), { recursive: true });
    writeFileSync(join(view, '.git/objects/info/alternates'), objects + '\n');
    git(view, 'update-ref', 'HEAD', evidence);
    git(view, 'update-ref', 'refs/remotes/origin/develop', evidence);
    git(view, 'read-tree', evidence);
    // Documents and their validators/helpers come from exact E. No application checkout.
    const roots = ['docs', 'scripts/harness'];
    const entries = git(root, 'ls-tree', '-r', '-z', evidence, '--', ...roots).toString('utf8').split('\0').filter(Boolean).map((entry) => {
      const tab = entry.indexOf('\t'), [mode, type, oid] = entry.slice(0, tab).split(' ');
      return { mode, type, oid, path: entry.slice(tab + 1) };
    }).filter((entry) => entry.type === 'blob');
    const blobs = readBlobBytes(root, entries.map((entry) => entry.oid));
    for (const { mode, oid, path } of entries) {
      if (!roots.some((root) => path.startsWith(root + '/')) || path.split('/').some((part) => part === '.' || part === '..')) throw new Error(`invalid E document input: ${path}`);
      if (mode !== '100644' && mode !== '100755') continue;
      mkdirSync(dirname(join(view, path)), { recursive: true });
      writeFileSync(join(view, path), blobs.get(oid));
      chmodSync(join(view, path), mode === '100755' ? 0o755 : 0o644);
    }
    const links = entries.filter((entry) => entry.mode === '120000').map((entry) => {
      const path = join(view, entry.path);
      mkdirSync(dirname(path), { recursive: true });
      symlinkSync(blobs.get(entry.oid).toString('utf8'), path);
      return path;
    });
    // Preserve valid E references without following a link into the host checkout.
    for (const path of links) {
      let target;
      try { target = realpathSync(path); } catch { /* Unresolved references stay absent. */ }
      if (!roots.some((root) => target?.startsWith(realpathSync(join(view, root)) + sep))) rmSync(path);
    }
    const feature = dirname(context.spec);
    rmSync(join(view, feature), { recursive: true, force: true });
    cpSync(join(root, feature), join(view, feature), { recursive: true });
    const inventory = createInventory(view, evidence);
    const input = join(output, 'spec-input'), selected = join(output, 'spec-plan');
    cpSync(originalInput, input, { recursive: true });
    cpSync(originalSelected, selected, { recursive: true });
    writeFileSync(join(input, 'inventory.json'), JSON.stringify(inventory) + '\n');
    const selection = selectDocuments(inventory, [context.spec], { phase: 'closure', spec: context.spec });
    writeFileSync(join(selected, 'document-selection.json'), JSON.stringify(selection) + '\n');
    writeFileSync(join(selected, 'documents.nul'), context.spec + '\0');
    console.log(`closure document references: exact E=${evidence}`);
    run(view, evidence, input, selected, root, base, join(view, 'scripts/harness'));
  } finally { rmSync(output, { recursive: true, force: true }); }
}

try {
  const [rootInput, base, input, selected] = process.argv.slice(2);
  if (process.argv.length !== 6) throw new Error('invalid private document validation invocation');
  const root = realpathSync(rootInput);
  const context = JSON.parse(readFileSync(join(input, 'input.json'), 'utf8'));
  const selection = JSON.parse(readFileSync(join(selected, 'document-selection.json'), 'utf8'));
  if (context.phase === 'closure' && context.impact && !selection.fullReason) closureDocuments(root, base, context, input, selected);
  else run(root, base, input, selected);
} catch (cause) { console.error(`error: ${cause.message}`); process.exit(1); }
