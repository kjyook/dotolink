import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, readFileSync, writeFileSync, chmodSync, symlinkSync } from 'node:fs';
import { createArtifactFixture } from './artifact-fixture.mjs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
const [source, output] = process.argv.slice(2);
const { createInventory, selectDocuments, closureImpact } = await import(pathToFileURL(join(source, 'scripts/harness/document-impact.mjs')));
const { prepareClosure } = await import(pathToFileURL(join(source, 'scripts/harness/select-spec-checks.mjs')));
const originalSlug = 'impact-current';
const root = join(output, 'repo'); mkdirSync(output, { recursive: true });
const fixture = createArtifactFixture(source, root, originalSlug);
const { git, put, commit, spec: originalSpec, work: originalWork, approved: evidence } = fixture;
const workId = 'demo-work';
const validSpec = readFileSync(join(root, originalSpec), 'utf8').replaceAll(originalSlug, 'impact-other');
const validWork = readFileSync(join(root, originalWork), 'utf8').replaceAll(originalSlug, 'impact-other');
const otherSpec = 'docs/specs/features/impact-other/spec.md';
const otherWork = `docs/specs/features/impact-other/work-items/${workId}.md`;
put(otherSpec, validSpec); put(otherWork, validWork);
const validD = commit('valid other feature planning');
put(otherSpec, validSpec.replace('Status: Approved', 'Status: Invalid'));
const invalidD = commit('malformed latest document');
git('checkout', '-q', '--detach', evidence);
const inventory = createInventory(root, evidence);
const selection = selectDocuments(inventory, [originalSpec], { phase: 'work', spec: originalSpec });
assert.deepEqual(selection.features, [originalSlug]);
const input = join(output, 'input'), selected = join(output, 'selected');
mkdirSync(input); mkdirSync(selected);
writeFileSync(join(input, 'inventory.json'), JSON.stringify(inventory));
writeFileSync(join(selected, 'document-selection.json'), JSON.stringify(selection));
writeFileSync(join(selected, 'documents.nul'), originalSpec + '\0');
let checks = 0;
function check(name, endpoint, expected, evidence, diagnostic = null) {
  writeFileSync(join(input, 'inventory.json'), JSON.stringify(createInventory(root, evidence)));
  const impact = closureImpact(root, evidence, evidence, endpoint, originalSpec, {});
  writeFileSync(join(input, 'input.json'), JSON.stringify({ phase: 'closure', base: evidence, spec: originalSpec, impact }));
  const started = performance.now();
  const run = spawnSync(process.execPath, [join(root, 'scripts/harness/validate-documents.mjs'), root, evidence, input, selected], {
    cwd: root, encoding: 'utf8', maxBuffer: 16 * 1024 * 1024, env: { ...process.env, GIT_NO_REPLACE_OBJECTS: '1' },
  });
  writeFileSync(join(output, `${name.replaceAll(' ', '-')}.log`), run.stdout + run.stderr);
  assert.equal(run.status, expected, `${name}: ${run.stdout}\n${run.stderr}`);
  assert.match(run.stdout, new RegExp(`closure document references: exact E=${evidence}`));
  assert.doesNotMatch(run.stdout, /upstream document view|upstream Closure lineage/);
  if (diagnostic) assert.match(run.stderr, diagnostic);
  assert.equal(git('rev-parse', 'HEAD'), evidence);
  console.log(`document integration ${name}: expected exit=${expected}; ${(performance.now() - started).toFixed(1)}ms; current targets=1, inventory Git queries=${inventory.stats.gitQueries}`);
  checks++;
}
check('valid D', validD, 0, evidence);
check('unrelated malformed exact D does not revalidate E', invalidD, 0, evidence);
// The other feature's Approved -> Implemented -> Reviewed/Merged lineage is local.
const other = fixture.addFeature('impact-lineage');
// An opaque terminal record lets the execution-control fallback select a nonempty corpus.
put('docs/executions/impact-history/run.md', '# Historical execution\nStatus: Executed\n');
const otherApproved = commit('approve another synthetic feature');
const lineageE = fixture.implement('impact-lineage', otherApproved);
const validClosureD = fixture.close('impact-lineage', lineageE);
put(other.work, readFileSync(join(root, other.work), 'utf8').replace(/^Merged ref: .*$/m, `Merged ref: ${otherApproved}`));
const invalidClosureD = commit('other feature wrong actual merge ref');
git('checkout', '-q', '--detach', lineageE);
check('valid upstream Closure lineage', validClosureD, 0, lineageE);
check('unrelated Closure lineage is not revalidated', invalidClosureD, 0, lineageE);
for (const path of ['docs/executions/README.md', 'docs/executions/execution.template.md']) {
  const selected = selectDocuments(createInventory(root, lineageE), [path]);
  assert.ok(selected.fullReason); assert.ok(selected.executions.length > 0); checks++;
}
// Full-depth preparation and direct full retain the execution corpus. Only
// source-free completion excludes execution consumers introduced after E.
const fullClosure = selectDocuments(createInventory(root, lineageE), [originalSpec],
  { phase: 'closure', spec: originalSpec }, 'explicit, repository or legacy full corpus');
assert.ok(fullClosure.executions.includes('docs/executions/impact-history/run.md'));
checks++;
console.log(`document impact real integration passed (${checks} cases)`);

// Real lifecycle + real document validators: historical references belong to E,
// including a current branch which already contains B's related source/control.
for (const [integration, affectedDomain, domainReview] of [
  ['pr', null, null],
  ['merge', null, 'Assignments:\n- N/A\n\nResult: N/A\nEvidence: N/A'],
  ['squash', 'auth-identity', 'Assignments:\n- auth-identity: historical-actor\n\nResult: Pending'],
  ['pr', 'auth-identity', null],
]) {
  const variant = `${integration}-${affectedDomain || 'none'}-${domainReview === null ? 'new' : 'notes'}`;
  const a = createArtifactFixture(source, join(output, `pinned-${variant}`), 'pinned-a', { affectedDomain, domainReview });
  const validators = ['validate-specs.sh', 'validate-work-items.sh', 'validate-executions.sh'];
  for (const script of validators) a.put('scripts/harness/' + script,
    readFileSync(join(a.root, 'scripts/harness', script), 'utf8').replace('#!/usr/bin/env bash',
      '#!/usr/bin/env bash\nif [ -n "${PINNED_VALIDATOR_LOG:-}" ]; then echo E:' + script + ' >> "$PINNED_VALIDATOR_LOG"; fi'));
  const helper = 'scripts/harness/spec-validation-contract.mjs';
  a.put(helper, readFileSync(join(a.root, helper), 'utf8') +
    '\nimport { appendFileSync as recordDocumentVersion } from "node:fs";\nif (process.env.PINNED_VALIDATOR_LOG && process.env.PINPOP_DOMAIN_ROOT) recordDocumentVersion(process.env.PINNED_VALIDATOR_LOG, "E:document-helper\\n");\n');
  a.commit('instrument document validator and helper versions before E');
  const e = a.implement('pinned-a', a.approved);
  a.git('checkout', '-qb', 'concurrent-b');
  a.put('README.md', '# B changes the same product input\n');
  a.put('docs/rules/domains/README.md', readFileSync(join(a.root, 'docs/rules/domains/README.md'), 'utf8') + '\nB-policy-version: 2\n');
  for (const script of validators) a.put('scripts/harness/' + script,
    readFileSync(join(a.root, 'scripts/harness', script), 'utf8').replace('E:' + script, 'B:' + script)
      .replace('set -euo pipefail', 'set -euo pipefail\nif ! grep -q "^B-policy-version: 2$" "$PINPOP_DOMAIN_ROOT/README.md"; then echo "B validator rejects E policy" >&2; exit 1; fi'));
  a.put(helper, readFileSync(join(a.root, helper), 'utf8').replace('E:document-helper', 'B:document-helper'));
  a.put('docs/executions/other/run.md', '# B execution\nStatus: Prepared\n');
  const d = a.commit('B source and reference changes');
  a.git('checkout', '-q', 'develop');
  const closure = a.close('pinned-a', e);
  const recorded = readFileSync(join(a.root, a.spec), 'utf8');
  if (integration !== 'pr') {
    a.git('checkout', '-q', 'concurrent-b');
    if (integration === 'merge') a.git('merge', '--no-ff', '-qm', 'integrate A closure', closure);
    else { a.git('merge', '--squash', closure); a.commit('squash A closure'); }
  }
  a.git('update-ref', 'refs/remotes/origin/develop', d);
  const bin = join(output, `bin-${variant}`); mkdirSync(bin);
  const commandLog = join(bin, 'commands');
  const validatorLog = join(bin, 'validators');
  writeFileSync(join(bin, 'pnpm'), '#!/usr/bin/env bash\nprintf "%s\\n" "$*" >>"$PINNED_COMMAND_LOG"\nexit 17\n');
  chmodSync(join(bin, 'pnpm'), 0o755);
  const run = spawnSync('bash', ['scripts/harness/current-diff-dispatch.sh', 'check'], {
    cwd: a.root, encoding: 'utf8', maxBuffer: 16 * 1024 * 1024,
    env: { ...process.env, PATH: bin + ':' + process.env.PATH, PINPOP_ROOT_DIR: a.root,
      PINPOP_BASE_REF: d, PINPOP_PR_BASE_BRANCH: integration === 'pr' ? 'develop' : '',
      PINPOP_PUSH_BRANCH: integration === 'pr' ? '' : 'develop', PINPOP_REF_CREATED: 'false', PINNED_COMMAND_LOG: commandLog,
      PINNED_VALIDATOR_LOG: validatorLog },
  });
  writeFileSync(join(output, `pinned-${variant}.log`), run.stdout + run.stderr);
  assert.equal(run.status, 0, run.stdout + run.stderr);
  assert.match(run.stdout, new RegExp(`closure document references: exact E=${e}`));
  assert.match(run.stdout, /PR lifecycle validation passed/);
  assert.match(run.stdout, /spec validation passed \(1 feature specs\)/);
  assert.equal(readFileSync(join(a.root, a.spec), 'utf8'), recorded);
  assert.throws(() => readFileSync(commandLog), { code: 'ENOENT' });
  const versions = readFileSync(validatorLog, 'utf8').trim().split('\n');
  for (const component of [...validators, 'document-helper']) assert.ok(versions.includes('E:' + component), versions.join('\n'));
  assert.ok(versions.every((version) => version.startsWith('E:')), versions.join('\n'));
  console.log(`pinned Closure real ${variant}: E=${e}; D=${d}; application commands=0; document validators/helpers=E`);
}

// Unrelated document representations do not become a new completion gate.
// Every reference in the E view is frozen across actual document commands.
const guarded = createArtifactFixture(source, join(output, 'guarded-documents'), 'guarded-documents', {
  affectedDomain: 'auth-identity', domainReview: 'Assignments:\n- auth-identity: historical-actor\n\nResult: Pass\nEvidence: Synthetic domain review evidence.',
});
guarded.put('docs/architecture/proposals/example.sh', '#!/usr/bin/env bash\nexit 0\n');
chmodSync(join(guarded.root, 'docs/architecture/proposals/example.sh'), 0o755);
guarded.put('docs/decisions/actual.md', '# Synthetic ADR\n\n## Status\n\nAccepted\n');
symlinkSync('actual.md', join(guarded.root, 'docs/decisions/alias.md'));
symlinkSync(join(guarded.root, 'docs/decisions/actual.md'), join(guarded.root, 'docs/architecture/proposals/outside-view.md'));
guarded.put(guarded.spec, readFileSync(join(guarded.root, guarded.spec), 'utf8')
  .replace('Deviations:\n- None', 'Deviations:\n- auth-identity: Synthetic fixture deviation | Reason: Validate existing ADR reference behavior | Authority: docs/decisions/alias.md'));
mkdirSync(join(guarded.root, 'docs/architecture/proposals/vendor'));
guarded.git('update-index', '--add', '--cacheinfo', `160000,${guarded.approved},docs/architecture/proposals/vendor`);
const validator = 'scripts/harness/validate-specs.sh';
guarded.put(validator, readFileSync(join(guarded.root, validator), 'utf8') + `
case "\${PINNED_DOCUMENT_MUTATION:-}" in
  content) printf '# changed reference\\n' > "$PINPOP_DOMAIN_ROOT/README.md" ;;
  adr) printf '# changed authority\\n' > "$PINPOP_ROOT_DIR/docs/decisions/actual.md" ;;
  mode) chmod +x "$PINPOP_DOMAIN_ROOT/README.md" ;;
  delete) rm "$PINPOP_DOMAIN_ROOT/README.md" ;;
  add) printf '# new reference\\n' > "$PINPOP_DOMAIN_ROOT/added.md" ;;
  symlink) rm "$PINPOP_DOMAIN_ROOT/README.md"; ln -s auth-identity.md "$PINPOP_DOMAIN_ROOT/README.md" ;;
  index) git -C "$PINPOP_ROOT_DIR" update-index --chmod=+x docs/specs/features/guarded-documents/work-items/demo-work.md ;;
esac
echo "document mutation probe: \${PINNED_DOCUMENT_MUTATION:-none}"
`);
const guardedApproved = guarded.commit('document representations and controlled validator probe');
const guardedE = guarded.implement('guarded-documents', guardedApproved);
assert.match(guarded.git('ls-tree', '-r', guardedE, '--', 'docs/architecture/proposals/vendor'), /^160000 commit /);
guarded.git('update-ref', 'refs/remotes/origin/develop', guardedE);
const preparation = prepareClosure(guarded.root, guarded.spec, join(output, 'guarded-preparation'));
const documents = preparation.commands.find((command) => command.argv.includes('scripts/harness/validate-documents.mjs'));
const prepared = spawnSync(documents.argv[0], documents.argv.slice(1), {
  cwd: guarded.root, env: { ...process.env, ...documents.env }, encoding: 'utf8', maxBuffer: 16 * 1024 * 1024,
});
writeFileSync(join(output, 'guarded-preparation.log'), prepared.stdout + prepared.stderr);
assert.equal(prepared.status, 0, prepared.stdout + prepared.stderr);
guarded.close('guarded-documents', guardedE);
for (const mutation of ['', 'content', 'adr', 'mode', 'delete', 'add', 'symlink', 'index']) {
  const run = spawnSync('bash', ['scripts/harness/current-diff-dispatch.sh', 'check'], {
    cwd: guarded.root, encoding: 'utf8', maxBuffer: 16 * 1024 * 1024,
    env: { ...process.env, PINPOP_ROOT_DIR: guarded.root, PINPOP_BASE_REF: guardedE,
      PINPOP_PR_BASE_BRANCH: 'develop', PINNED_DOCUMENT_MUTATION: mutation },
  });
  writeFileSync(join(output, `guarded-${mutation || 'unchanged'}.log`), run.stdout + run.stderr);
  assert.equal(run.status, mutation ? 1 : 0, run.stdout + run.stderr);
  assert.match(run.stdout, new RegExp(`document mutation probe: ${mutation || 'none'}`));
  if (mutation) assert.match(run.stderr, /frozen dispatcher input or output was mutated|document entries must use Git mode 100644/);
  console.log(`pinned Closure E reference ${mutation || 'unchanged representations'}: expected exit=${mutation ? 1 : 0}`);
}
