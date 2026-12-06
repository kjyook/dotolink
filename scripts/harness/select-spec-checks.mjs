import { execFileSync } from 'node:child_process';
import { readFileSync, writeFileSync, mkdirSync, realpathSync, existsSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { isDeepStrictEqual } from 'node:util';
import { createHash } from 'node:crypto';
import { decode, metadataField as field, visibleLines, workRecords, validateSpecDeclaration, TARGETS } from './spec-validation-contract.mjs';
import { snapshotReader, sharedTransitionProfile, exportEntries, aggregateIncludesShared } from './select-shared-checks.mjs';
import { frozenImpact } from './select-workspace-checks.mjs';
import { selectPolicy, policyArguments } from './select-policy-checks.mjs';
import { createPolicyContext } from './policy-reuse.mjs';
import { createInventory, readInventory, selectDocuments } from './document-impact.mjs';

const harness = dirname(fileURLToPath(import.meta.url));
const SHA = /^[0-9a-f]{40}$/;
const PROFILE_TARGET = { 'backend-v2': 'backend', 'web-v1': 'web', 'native-v1': 'native', 'shared-v1': 'frontend', 'shared-v2': 'shared' };
const TARGET_PROFILE = Object.fromEntries(Object.entries(PROFILE_TARGET).map(([profile, target]) => [target, profile]));
const canonical = (values) => [...new Set(values)].sort((a, b) => Buffer.compare(Buffer.from(a), Buffer.from(b)));
function trustedEnvironment() {
  for (const key of ['GIT_DIR', 'GIT_WORK_TREE', 'GIT_INDEX_FILE', 'GIT_OBJECT_DIRECTORY', 'GIT_ALTERNATE_OBJECT_DIRECTORIES', 'GIT_COMMON_DIR']) {
    if (Object.hasOwn(process.env, key)) throw new Error(`alternate Git context is not allowed: ${key}`);
  }
  return { ...process.env, GIT_NO_REPLACE_OBJECTS: '1' };
}
function git(root, args) { return execFileSync('git', args, { cwd: root, env: trustedEnvironment(), maxBuffer: 64 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'] }); }
function at(root, ref, path) { return decode(git(root, ['show', `${ref}:${path}`])); }
function ref(root, value) { return decode(git(root, ['rev-parse', '--verify', `${value}^{commit}`])).trim(); }
function parsePaths(bytes) {
  if (bytes.length === 0) return [];
  if (bytes.at(-1) !== 0) throw new Error('merged Work paths must be NUL terminated');
  const paths = decode(bytes.subarray(0, -1)).split('\0');
  if (paths.some((path) => !path || path.startsWith('/') || path.split('/').some((part) => part === '.' || part === '..'))
      || !isDeepStrictEqual(paths, canonical(paths))) throw new Error('merged Work paths must be canonical sorted unique paths');
  return paths;
}
function writePaths(path, values) { writeFileSync(path, Buffer.from(values.length ? values.join('\0') + '\0' : '')); }
function rawSection(source, heading) {
  const visible = visibleLines(source), raw = source.split('\n');
  const start = visible.indexOf(heading);
  if (start < 0) throw new Error(`work is missing ${heading}`);
  const end = visible.findIndex((line, index) => index > start && /^##(?:\s|$)/.test(line));
  return raw.slice(start + 1, end < 0 ? raw.length : end).join('\n').replace(/^\n|\n$/g, '');
}
function staticWork(source) {
  return [source.split('\n')[0], ...['Feature slug', 'Work ID', 'Surfaces', 'Path scope', 'Acceptance criteria', 'Depends on', 'Owner']
    .map((key) => `${key}: ${field(source, key)}`), ...['## Scope', '## Merge Safety', '## Verification Plan']
    .map((heading) => `${heading}\n${rawSection(source, heading)}`)].join('\n');
}

// Exact artifact lookups establish lineage before any merged source enumeration.
// Discovery is used only for pinned-E preparation; a current Closure supplies claims.
export function mergedWorks(root, base, specPath, claims = null) {
  if (!SHA.test(base) || ref(root, base) !== base) throw new Error('Closure needs an exact comparison base');
  const spec = at(root, base, specPath);
  if (field(spec, 'Status') !== 'Approved') throw new Error('Closure base spec must be Approved');
  const works = workRecords(root, specPath, spec, base).filter((work) => work.status !== 'Superseded');
  if (!works.length || works.some((work) => work.status !== 'Implemented')) throw new Error('Closure requires all live Work to be Implemented at E');
  if (claims !== null && (claims.length !== works.length
      || !isDeepStrictEqual(canonical(claims.map((item) => item.path)), canonical(works.map((item) => item.path))))) {
    throw new Error('Closure merge claims must cover exactly the live Work set');
  }
  const history = decode(git(root, ['rev-list', '--first-parent', base])).trim().split('\n');
  const result = works.map((work) => {
    let merge = claims?.find((item) => item.path === work.path)?.merge;
    if (claims === null) {
      const changes = decode(git(root, ['log', '--first-parent', '--format=%H', base, '--', work.path])).trim().split('\n');
      merge = changes.find((candidate) => at(root, candidate, work.path) === work.source);
    }
    if (!SHA.test(merge || '') || !history.includes(merge)) throw new Error(`untrusted Work merge: ${work.id}`);
    const parent = ref(root, `${merge}^1`), before = at(root, parent, work.path);
    if (at(root, merge, work.path) !== work.source || field(before, 'Status') !== 'Planned') {
      throw new Error(`Work merge must introduce the exact Implemented blob from Planned: ${work.id}`);
    }
    const approved = field(work.source, 'Approved spec ref');
    if (!SHA.test(approved) || !history.includes(approved) || history.indexOf(approved) <= history.indexOf(merge)
        || field(at(root, approved, specPath), 'Status') !== 'Approved') throw new Error(`invalid Work approval lineage: ${work.id}`);
    const planned = at(root, approved, work.path);
    if (field(planned, 'Status') !== 'Planned' || staticWork(planned) !== staticWork(work.source)
        || staticWork(before) !== staticWork(work.source)) throw new Error(`Work static contract changed: ${work.id}`);
    if (field(work.source, 'Verification result') !== 'Pass'
        || (field(spec, 'Review required') === 'verifier+reviewer' && field(work.source, 'Review result') !== 'Pass')) {
      throw new Error(`Work lacks required completed evidence: ${work.id}`);
    }
    return { id: work.id, path: work.path, merge, parent, source: work.source };
  });
  if (new Set(result.map((work) => work.merge)).size !== result.length) throw new Error('live Work cannot share a merge');
  for (const work of result) {
    const dependencies = field(work.source, 'Depends on');
    for (const id of dependencies === 'N/A' ? [] : dependencies.split(', ')) {
      const dependency = result.find((item) => item.id === id);
      if (!dependency || history.indexOf(dependency.merge) <= history.indexOf(work.merge)) throw new Error(`invalid Work dependency order: ${work.id}`);
    }
  }
  return result;
}

export function freezeClosureInputs(root, base, specPath, claims, output) {
  const works = mergedWorks(root, base, specPath, claims);
  mkdirSync(output, { recursive: true });
  const union = [];
  const snapshots = works.map((work, index) => {
    // The sole new changed-path history input: once per verified live M, no renames.
    const changed = parsePaths(git(root, ['diff', '--no-ext-diff', '--no-textconv', '--no-renames', '--name-only', '-z', `${work.parent}..${work.merge}`, '--']));
    const scope = field(work.source, 'Path scope').split(', ');
    const paths = changed.filter((path) => path !== work.path);
    if (!changed.includes(work.path) || paths.some((path) => path.startsWith('docs/specs/features/')
        || !scope.some((entry) => entry.endsWith('/') ? path.startsWith(entry) : path === entry))) {
      throw new Error(`merged source is outside the immutable Work scope: ${work.id}`);
    }
    const file = `work-${index}.nul`;
    writePaths(join(output, file), paths); union.push(...paths);
    return { id: work.id, path: work.path, merge: work.merge, parent: work.parent, file };
  });
  writePaths(join(output, 'merged.nul'), canonical(union));
  return snapshots;
}

export function writeSelectionInput(root, base, context, output) {
  mkdirSync(output, { recursive: true });
  const input = { phase: context.phase, base, spec: context.spec || null, work: context.work || null, declaration: null, merges: [], impact: context.impact || null };
  if (input.spec !== null) input.declaration = validateSpecDeclaration(root, input.spec, input.impact?.evidence || base);
  if (input.phase === 'closure') {
    input.merges = freezeClosureInputs(root, input.impact?.evidence || base, input.spec, context.merges, output);
  }
  writeFileSync(join(output, 'input.json'), JSON.stringify(input) + '\n');
}

function closureTargets(root, input, inputDir, output) {
  const unionFile = join(inputDir, 'merged.nul');
  const union = parsePaths(readFileSync(unionFile));
  const records = input.merges.map((work, index) => {
    if (work.file !== `work-${index}.nul` || !SHA.test(work.merge) || !SHA.test(work.parent)) throw new Error('invalid frozen Work reference');
    return { ...work, paths: parsePaths(readFileSync(join(inputDir, work.file))) };
  });
  if (!isDeepStrictEqual(union, canonical(records.flatMap((work) => work.paths)))) throw new Error('merged Work membership differs from frozen union');
  const files = ['surfaces', 'profiles', 'mode', 'breadth'].map((name) => join(output, `merged-${name}`));
  execFileSync('bash', [join(harness, 'classify-changes.sh'), unionFile, ...files], { cwd: root });
  execFileSync(process.execPath, [join(harness, 'validate-classifier-output.mjs'), ...files], { cwd: root });
  const impact = frozenImpact(root, union, records.map(work => ({ paths: work.paths, before: work.parent, after: work.merge })), input.base, 'current');
  const profiles = canonical([...readFileSync(files[1], 'utf8').trim().split('\n').filter(Boolean), ...impact.profiles]);
  const targets = new Set(profiles.map((profile) => PROFILE_TARGET[profile]));
  if (readFileSync(files[2], 'utf8') === 'full\n') targets.add('harness');
  if (readFileSync(files[3], 'utf8') === 'aggregate\n' && profiles.length === 0) targets.add('repository');
  const reader = snapshotReader(root);
  let focusedShared = impact.profiles.includes('shared-v2');
  for (const work of records) for (const path of work.paths) {
    const profile = sharedTransitionProfile(reader, path, work.parent, work.merge, work.parent, 'current');
    if (profile === 'shared-v1') targets.add('frontend');
    if (profile === 'shared-v2') focusedShared = true;
  }
  if (targets.has('shared')) {
    if (!focusedShared) targets.delete('shared');
    else if (exportEntries(reader, 'current') === null) throw new Error('verification mapping required: frontend/packages/shared/package.json; representation=current; invalid Shared exports');
    else { targets.add('web'); targets.add('native'); }
  }
  return { targets: [...targets], impact };
}

export function selectPlan(root, base, inputDir, output, mode, breadth, profiles, sharedExports, requested, currentPathsFile, preparing = false) {
  mkdirSync(output, { recursive: true });
  const currentPaths = parsePaths(readFileSync(currentPathsFile));
  const input = JSON.parse(readFileSync(join(inputDir, 'input.json'), 'utf8'));
  if (input.base !== base || !['small', 'spec', 'work', 'closure', 'execution'].includes(input.phase)) throw new Error('invalid lifecycle selection authority');
  if (!['quick', 'scoped', 'full'].includes(mode) || !['none', 'focused', 'aggregate'].includes(breadth)
      || profiles.some((profile) => !Object.hasOwn(PROFILE_TARGET, profile))) throw new Error('invalid current-diff plan');
  const completion = input.phase === 'closure' && !preparing && requested !== 'full';
  if (completion) { mode = 'scoped'; breadth = 'none'; profiles = []; sharedExports = false; }
  let repository = requested === 'full' || (breadth === 'aggregate' && profiles.length === 0);
  let backendAggregate = breadth === 'aggregate' && profiles.includes('backend-v2');
  let declaredPolicyFull = false;
  let impact = completion ? { infra: [], contributions: {}, applicationPaths: [], inputs: [] } : existsSync(join(inputDir, '../impact.json'))
    ? JSON.parse(readFileSync(join(inputDir, '../impact.json'), 'utf8'))
    : frozenImpact(root, currentPaths, [{ paths: currentPaths, before: base, after: 'current' }], base);
  const reasons = [], approvedApplications = [];
  // Keep actual consumers separate from manual/approved/legacy widening.
  const actualApplications = new Set(profiles.map(profile => PROFILE_TARGET[profile]));
  const targets = new Set();
  if (!completion && input.declaration !== null && ['work', 'closure'].includes(input.phase)) {
    if (!input.declaration.complete || input.declaration.contract !== 'spec-impact-v1') throw new Error('incomplete validation declaration has no execution authority');
    for (const row of input.declaration.rows) {
      if (input.phase === 'closure' || (row.phase === 'work' && row.id === input.work)) {
        for (const target of row.targets) {
          if (!TARGETS.includes(target)) throw new Error('invalid approved target');
          targets.add(target);
          if (target === 'harness' || target === 'repository') reasons.push({ axis: 'policy', reason: 'approved target', spec: input.spec, work: row.id, target });
          if (target !== 'harness') approvedApplications.push({ axis: 'application', reason: 'approved target', spec: input.spec, work: row.id, target });
          if (target === 'harness' || target === 'repository') declaredPolicyFull = true;
        }
      }
    }
    if (input.phase === 'work' && !input.declaration.rows.some((row) => row.phase === 'work' && row.id === input.work)) throw new Error('missing current Work declaration');
    // Declared Shared requires its public exports even when an automatic fallback broadens the plan.
    if (targets.has('shared') && exportEntries(snapshotReader(root), 'current') === null) throw new Error('declared Shared target has invalid current exports');
    if (input.phase === 'closure') {
      const closure = closureTargets(root, input, inputDir, output);
      for (const target of closure.targets) { targets.add(target); actualApplications.add(target); }
      impact = closure.impact;
    }
  } else if (preparing && input.phase === 'closure') {
    // No-marker full is performed at E, not replayed by the completion gate.
    repository = true;
    const closure = closureTargets(root, input, inputDir, output);
    impact = closure.impact;
    for (const target of closure.targets) actualApplications.add(target);
    reasons.push({ axis: 'application', reason: 'legacy obligation', spec: input.spec });
  }
  for (const target of targets) {
    if (target === 'repository') repository = true;
    else if (target === 'harness') mode = 'full';
    else if (!profiles.includes(TARGET_PROFILE[target])) profiles.push(TARGET_PROFILE[target]);
    if (target === 'backend') backendAggregate = true;
    if (target === 'shared') sharedExports = true;
  }
  if (repository) { mode = 'full'; breadth = 'aggregate'; }
  else if (backendAggregate) breadth = 'aggregate';
  else if (profiles.length) breadth = 'focused';
  if (profiles.includes('shared-v1')) profiles = profiles.filter((profile) => !['web-v1', 'native-v1'].includes(profile));
  const impactPaths = !completion && input.phase === 'closure'
    ? [...currentPaths, ...parsePaths(readFileSync(join(inputDir, 'merged.nul')))] : currentPaths;
  const actualPolicy = selectPolicy(canonical(impactPaths), { contributions: impact.contributions });
  const legacyPolicyFull = !completion && input.declaration === null && ['work', 'closure'].includes(input.phase) && mode === 'full';
  const policy = selectPolicy(canonical(impactPaths), { contributions: impact.contributions, forceFull: requested === 'full' || declaredPolicyFull || legacyPolicyFull });
  const policyReuse = ['check', 'scoped'].includes(requested) && !declaredPolicyFull
    && !(input.declaration === null && ['work', 'closure'].includes(input.phase));
  if (requested === 'full') for (const axis of ['policy', 'application']) reasons.push({ axis, reason: 'manual full' });
  if (actualPolicy.kind === 'full') reasons.push({ axis: 'policy', reason: 'actual consumer union',
    paths: canonical(impactPaths).filter(path => selectPolicy([path], { contributions: impact.contributions }).kind !== 'none') });
  if (legacyPolicyFull) reasons.push({ axis: 'policy', reason: 'legacy obligation', paths: canonical(impactPaths) });
  if (repository || (profiles.includes('backend-v2') && profiles.includes('shared-v1'))) reasons.push(...approvedApplications);
  if (actualApplications.has('backend') && actualApplications.has('frontend')) reasons.push({ axis: 'application', reason: 'actual consumer union', paths: canonical(impact.applicationPaths) });
  const plan = { infra: impact.infra, reasons, mode, breadth, profiles: canonical(profiles), repository, backendAggregate, sharedExports, policyReuse,
    sharedSubsumed: completion ? false : aggregateIncludesShared(root), targets: canonical(targets), policy };
  const inventory = existsSync(join(inputDir, 'inventory.json')) ? readInventory(root, base, inputDir) : null;
  if (inventory) {
    const fullReason = repository || declaredPolicyFull || (!completion && input.declaration === null && ['work', 'closure'].includes(input.phase) && mode === 'full')
      ? 'explicit, repository or legacy full corpus' : null;
    const documents = selectDocuments(inventory, canonical(impactPaths), input, fullReason);
    writeFileSync(join(output, 'document-selection.json'), JSON.stringify(documents) + '\n');
    writePaths(join(output, 'documents.nul'), [...documents.features.map((slug) => `docs/specs/features/${slug}/spec.md`), ...documents.executions].sort());
  }
  writeFileSync(join(output, 'impact.json'), JSON.stringify(impact) + '\n');
  writeFileSync(join(output, 'infra-checks'), impact.infra.length ? impact.infra.join('\n') + '\n' : '');
  writeFileSync(join(output, 'plan.json'), JSON.stringify(plan) + '\n');
  writeFileSync(join(output, 'mode'), mode + '\n');
  writeFileSync(join(output, 'breadth'), breadth + '\n');
  writeFileSync(join(output, 'profiles'), plan.profiles.length ? plan.profiles.join('\n') + '\n' : '');
  writeFileSync(join(output, 'shared-plan'), `exports=${Number(sharedExports)}\nsubsumed=${Number(plan.sharedSubsumed)}\n`);
  writeFileSync(join(output, 'flags'), `repository=${Number(repository)}\nbackend-aggregate=${Number(backendAggregate)}\n`);
  const policyArgs = policyArguments(policy);
  writeFileSync(join(output, 'policy-args'), policyArgs.length ? policyArgs.join('\n') + '\n' : '');
  return plan;
}

// Private preparation API: a plan has no Pass authority and never executes commands.
// The main agent guards each literal command with assertPreparationIdentity.
const hashFile = (path) => createHash('sha256').update(readFileSync(path)).digest('hex');
export function assertPreparationIdentity(root, preparation) {
  for (const [path, hash] of preparation.controls || []) {
    if (hashFile(path) !== hash) throw new Error('Closure preparation control drifted');
  }
  const path = join(preparation.output, 'identity-current');
  execFileSync(process.execPath, [join(harness, 'candidate-identity.mjs'), path,
    preparation.base, preparation.base, preparation.base, '-'], { cwd: root, env: trustedEnvironment() });
  if (!readFileSync(path).equals(readFileSync(join(preparation.output, 'identity-before')))) throw new Error('Closure preparation identity drifted');
}
function preparationCommands(plan, base, legacy, policyContext, output) {
  const commands = [];
  const add = (argv, application = false, force = false) => commands.push({ argv, application,
    env: { PINPOP_BASE_REF: base, GIT_NO_REPLACE_OBJECTS: '1', ...(force ? { TURBO_FORCE: 'true' } : {}) } });
  // Quick's child process cannot clear selectors inherited by later siblings.
  // Bind component scope in the executable argv, not in caller cleanup advice.
  const componentEnv = ['PINPOP_ROOT_DIR', 'PINPOP_FEATURE_ROOT', 'PINPOP_DOMAIN_ROOT', 'PINPOP_EXECUTION_ROOT',
    'PINPOP_CHANGED_PATHS_DATASET', 'PINPOP_COMMITTED_DATASET', 'PINPOP_STAGED_DATASET',
    'PINPOP_UNSTAGED_DATASET', 'PINPOP_UNTRACKED_DATASET', 'PINPOP_SKIP_BASE_REVIEWED',
    'PINPOP_SKIP_BASE_TERMINAL', 'PINPOP_ALLOW_PENDING_WORK_REVIEW', 'PINPOP_TRUSTED_ENDPOINT',
    'PINPOP_COMPARISON_BASE', 'PINPOP_BOOTSTRAP_STATE', 'PINPOP_TRUSTED_MAIN',
    'PINPOP_APPLICATION_BREADTH', 'PINPOP_BACKEND_SELECTORS', 'PINPOP_BACKEND_AUX_SNAPSHOT',
    'PINPOP_SPEC_SELECTION_OUTPUT'];
  const component = (script, ...args) => add(['env', ...componentEnv.flatMap((key) => ['-u', key]),
    'bash', `scripts/harness/${script}`, ...args]);
  const addInfra = () => { for (const id of plan.infra) add(['node', 'scripts/harness/run-infra-check.mjs', id]); };
  if (legacy) { add(['pnpm', 'run', 'harness:full']); addInfra(); return commands; }
  add(['pnpm', 'run', 'harness:quick']);
  // Read the clean Approved/Implemented snapshot during preparation. No premature Pass or Reviewed artifact.
  add(['env', ...componentEnv.flatMap((key) => ['-u', key]), 'node', 'scripts/harness/validate-documents.mjs', '.', base, output, join(output, 'selected')]);
  if (plan.mode === 'full' || plan.policy.groups.includes('public-interface')) component('check-agent-parity.sh');
  const policyArgs = policyArguments(plan.policy);
  if (policyArgs.length) {
    if (plan.policyReuse) add(['env', ...componentEnv.flatMap((key) => ['-u', key]), 'node', 'scripts/harness/policy-reuse.mjs', 'run', policyContext]);
    else component('test-policy.sh', ...policyArgs);
  }
  if (plan.breadth === 'none') { addInfra(); return commands; }
  add(['pnpm', 'install', '--frozen-lockfile', '--ignore-scripts']);
  const aggregate = plan.repository || plan.profiles.includes('shared-v1');
  const shared = plan.sharedExports, web = plan.profiles.includes('web-v1'), native = plan.profiles.includes('native-v1');
  if (shared && (!aggregate || !plan.sharedSubsumed)) {
    add(['pnpm', '--dir', 'frontend/apps/web', 'exec', 'tsc', '--noEmit', '-p', '../../packages/shared/tsconfig.json'], true);
    add(['pnpm', 'run', 'map:shared:test'], true);
    if (aggregate) for (const app of ['web', 'native']) add(['pnpm', 'run', `${app}:typecheck`], true, true);
  }
  if (aggregate) add(['pnpm', 'run', 'frontend:verify'], true, true);
  if (shared) add(['node', 'scripts/harness/select-shared-checks.mjs', 'validate-exports'], true);
  if (!aggregate) {
    if (web) add(['pnpm', 'run', 'web:lint'], true);
    if (shared || web) add(['pnpm', 'run', 'web:typecheck'], true, shared);
    if (web) { add(['pnpm', 'run', 'web:build'], true); add(['pnpm', 'run', 'map:web:test'], true); }
    if (shared || native) add(['pnpm', 'run', 'native:typecheck'], true, shared);
    if (native) add(['pnpm', 'run', 'map:native:test'], true);
  }
  if (plan.repository || plan.backendAggregate) add(['pnpm', 'run', 'be:check'], true);
  addInfra();
  return commands;
}
export function prepareClosure(root, specPath, output) {
  root = realpathSync(root);
  if (realpathSync(decode(git(root, ['rev-parse', '--show-toplevel'])).trim()) !== root) {
    throw new Error('Closure preparation root must equal the physical Git worktree root');
  }
  const base = ref(root, 'HEAD'), endpoint = ref(root, 'origin/develop');
  if (git(root, ['status', '--porcelain=v1', '-z', '--untracked-files=all']).length
      || !decode(git(root, ['rev-list', '--first-parent', endpoint])).trim().split('\n').includes(base)) {
    throw new Error('Closure preparation requires clean HEAD E on trusted develop first-parent history');
  }
  mkdirSync(output, { recursive: true });
  execFileSync(process.execPath, [join(harness, 'candidate-identity.mjs'), join(output, 'identity-before'),
    base, base, base, '-'], { cwd: root, env: trustedEnvironment() });
  writeFileSync(join(output, 'inventory.json'), JSON.stringify(createInventory(root, base)) + '\n');
  const declaration = validateSpecDeclaration(root, specPath, base);
  const input = { phase: 'closure', base, spec: specPath, work: null, declaration, merges: [] };
  // Legacy preparation verifies the same merge/scope boundary; its recipe remains full.
  const live = mergedWorks(root, base, specPath);
  input.merges = freezeClosureInputs(root, base, specPath,
    live.map((work) => ({ path: work.path, merge: work.merge })), output);
  writeFileSync(join(output, 'input.json'), JSON.stringify(input) + '\n');
  // Clean E has no current changes; merged inputs were frozen above.
  writePaths(join(output, 'current.nul'), []);
  const plan = selectPlan(root, base, output, join(output, 'selected'), 'scoped', 'none', [], false, 'check', join(output, 'current.nul'), true);
  const files = ['identity-before', 'inventory.json', 'input.json', 'current.nul', 'selected/document-selection.json', 'selected/documents.nul', 'merged.nul', ...input.merges.map((work) => work.file),
    ...['plan.json', 'mode', 'breadth', 'profiles', 'shared-plan', 'flags', 'policy-args', 'impact.json', 'infra-checks',
      ...['merged-surfaces', 'merged-profiles', 'merged-mode', 'merged-breadth']].map((name) => `selected/${name}`)];
  const policyContext = join(output, 'policy-context.json');
  if (plan.policyReuse && plan.policy.groups.length) {
    createPolicyContext(policyContext, root, join(output, 'selected/plan.json'), join(output, 'identity-before'),
      [base, base, base, '-'], files.map((file) => join(output, file)));
    files.push('policy-context.json');
  }
  const preparation = { base, output, live: live.map(({ id, merge }) => ({ id, merge })), ...plan,
    commands: preparationCommands(plan, base, declaration === null, policyContext, output),
    controls: files.map((file) => { const path = join(output, file); return [path, hashFile(path)]; }) };
  assertPreparationIdentity(root, preparation);
  return preparation;
}

if (process.argv[1] && process.argv[1] !== '-' && fileURLToPath(import.meta.url) === realpathSync(process.argv[1])) {
  if (process.argv.length !== 12) {
    console.error('usage: select-spec-checks.mjs <root> <base> <input-dir> <output-dir> <mode> <breadth> <profiles-file> <shared-plan-file> <requested-mode> <current-paths-file>');
    process.exit(2);
  }
  try {
    const [root, base, input, output, mode, breadth, profilesFile, sharedFile, requested, currentPathsFile] = process.argv.slice(2);
    const shared = readFileSync(sharedFile, 'utf8');
    if (!/^exports=[01]\nsubsumed=[01]\n$/.test(shared)) throw new Error('invalid incoming Shared plan');
    selectPlan(root, base, input, output, mode, breadth, readFileSync(profilesFile, 'utf8').trim().split('\n').filter(Boolean), shared.startsWith('exports=1\n'), requested, currentPathsFile);
  } catch (cause) { console.error(`error: ${cause.message}`); process.exit(1); }
}
