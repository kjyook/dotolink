// Private same-run hints, not a receipt, command artifact or alternate selector.
import { readFileSync, realpathSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateFrontendAggregateSignatures } from './select-workspace-checks.mjs';
import { canonicalJson, planDigestFromPreparation } from './post-merge-validation.mjs';

export const APPLICATION_LANES = Object.freeze(['shared', 'web', 'native', 'backend', 'infra']);
export const REUSE_LANES = Object.freeze(['shared', 'web', 'native', 'backend']);
export const REUSE_FALLBACKS = Object.freeze([
  'fallback_event_shape', 'fallback_no_pr', 'fallback_ambiguous_pr',
  'fallback_non_squash', 'fallback_base', 'fallback_run_missing',
  'fallback_run_ambiguous', 'fallback_run_not_success', 'fallback_attempt',
  'fallback_artifact', 'fallback_receipt', 'fallback_tree',
  'fallback_control_changed', 'fallback_plan', 'fallback_api', 'fallback_unknown',
]);
const HINT_KEYS = [...APPLICATION_LANES, 'digest'];
const object = value => value !== null && typeof value === 'object' && !Array.isArray(value);
const sameKeys = (value, keys) => object(value)
  && JSON.stringify(Object.keys(value).sort()) === JSON.stringify([...keys].sort());
const fail = message => { throw new Error(`CI lane: ${message}`); };
function boundedJSON(raw, maximum) {
  if (typeof raw !== 'string' || Buffer.byteLength(raw) > maximum) fail('missing or oversized JSON');
  try { return JSON.parse(raw); } catch { fail('malformed JSON'); }
}

// Projection of the already finalized common plan, never classification of paths.
export function projectLanes(plan) {
  const profiles = new Set(plan.profiles);
  const aggregate = plan.repository || profiles.has('shared-v1');
  return {
    shared: String(aggregate || plan.sharedExports),
    web: String(aggregate || plan.sharedExports || profiles.has('web-v1')),
    native: String(aggregate || plan.sharedExports || profiles.has('native-v1')),
    backend: String(plan.repository || profiles.has('backend-v2')),
    infra: String(plan.infra.length > 0),
  };
}

// Only the typed inputs used by run_ci_application_lane, not the policy plan,
// paths, caller's lifecycle or commands supplied by an artifact. The control
// digest binds the runner; argv/env/install/count regressions bind this view.
export function laneExecutionPlan(plan, backendSelectors, lane) {
  if (!REUSE_LANES.includes(lane) || projectLanes(plan)[lane] !== 'true') fail('unselected reuse lane');
  const profiles = new Set(plan.profiles), aggregate = plan.repository || profiles.has('shared-v1');
  const result = { version: 'pinpop-ci-application-execution-v1', lane, install: 'frozen-ignore-scripts' };
  if (lane === 'backend') {
    if (!['focused', 'aggregate'].includes(plan.breadth)) fail('invalid Backend breadth');
    if (plan.breadth === 'aggregate') return { ...result, kind: 'aggregate', selectors: [] };
    if (!Array.isArray(backendSelectors) || backendSelectors.length < 1 || backendSelectors.length > 32
        || backendSelectors.some(value => typeof value !== 'string' || value.length > 512
          || !/^[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)+$/.test(value))
        || new Set(backendSelectors).size !== backendSelectors.length) fail('invalid Backend selectors');
    return { ...result, install: 'none', kind: 'focused', selectors: backendSelectors };
  }
  if (lane === 'shared') return { ...result, aggregate: Boolean(aggregate), exportProbe: Boolean(plan.sharedExports) };
  return { ...result, full: Boolean(aggregate || profiles.has(`${lane}-v1`)),
    forceTypecheck: Boolean(aggregate || plan.sharedExports), forceOther: Boolean(aggregate) };
}

export function lanePlanDigest(plan, backendSelectors, lane) {
  return createHash('sha256').update(canonicalJson(laneExecutionPlan(plan, backendSelectors, lane))).digest('hex');
}

export function preparedLanePlan(directory, lane) {
  const plan = JSON.parse(readFileSync(join(directory, 'spec-plan/plan.json'), 'utf8'));
  const raw = readFileSync(join(directory, 'backend-selectors'), 'utf8');
  if (raw !== '' && (!raw.endsWith('\n') || raw.endsWith('\n\n'))) fail('invalid prepared selectors');
  return lanePlanDigest(plan, raw === '' ? [] : raw.slice(0, -1).split('\n'), lane);
}

export function validateReuseDecisions(value, hints) {
  validateHints(hints);
  if (!sameKeys(value, REUSE_LANES)) fail('invalid reuse outputs');
  for (const lane of REUSE_LANES) {
    if (hints[lane] === 'false' ? value[lane] !== 'not_selected'
      : value[lane] !== 'reuse_exact' && !REUSE_FALLBACKS.includes(value[lane])) fail('invalid reuse decision');
  }
  return value;
}

export function validateAggregateSignatures(root, plan) {
  if (!plan.repository && !plan.profiles.includes('shared-v1')) return;
  validateFrontendAggregateSignatures(root);
}

export async function preparedHints(directory, root) {
  const plan = JSON.parse(readFileSync(join(directory, 'spec-plan/plan.json'), 'utf8'));
  validateAggregateSignatures(root, plan);
  const digest = await planDigestFromPreparation(directory, {
    mode: plan.mode, breadth: plan.breadth, profileFile: join(directory, 'spec-plan/profiles'),
    repository: `repository=${Number(plan.repository)}`,
    backendAggregate: `backend-aggregate=${Number(plan.backendAggregate)}`,
    sharedExports: `exports=${Number(plan.sharedExports)}`,
    sharedSubsumed: `subsumed=${Number(plan.sharedSubsumed)}`,
  });
  return validateHints({ ...projectLanes(plan), digest });
}

export function validateHints(value) {
  if (!sameKeys(value, HINT_KEYS)
      || APPLICATION_LANES.some(lane => !['true', 'false'].includes(value[lane]))
      || typeof value.digest !== 'string' || !/^[0-9a-f]{64}$/.test(value.digest)) fail('invalid plan hints');
  return value;
}

export function verifyHints(actual, rawExpected) {
  const expected = validateHints(boundedJSON(rawExpected, 1024));
  validateHints(actual);
  if (HINT_KEYS.some(key => actual[key] !== expected[key])) fail('fresh plan differs from producer hints');
}

function readHints(path) {
  const raw = readFileSync(path, 'utf8');
  const lines = raw.split('\n');
  if (lines.pop() !== '' || lines.length !== HINT_KEYS.length) fail('invalid prepared hints');
  const value = {};
  for (const [index, key] of HINT_KEYS.entries()) {
    if (!lines[index].startsWith(`${key}=`)) fail('invalid prepared hint key');
    value[key] = lines[index].slice(key.length + 1);
  }
  return validateHints(value);
}

export function aggregateResults(rawNeeds, context = process.env) {
  const needs = boundedJSON(rawNeeds, 16384), jobs = ['plan', 'reuse', 'harness_policy', ...APPLICATION_LANES];
  if (!sameKeys(needs, jobs)) fail('missing or unexpected job result');
  for (const job of jobs) {
    if (!object(needs[job]) || Object.keys(needs[job]).some(key => !['result', 'outputs'].includes(key))
        || !['success', 'failure', 'cancelled', 'skipped'].includes(needs[job].result)
        || !object(needs[job].outputs)) fail(`invalid ${job} result`);
  }
  if (needs.plan.result !== 'success' || needs.harness_policy.result !== 'success') fail('plan/policy must succeed');
  const hints = validateHints(needs.plan.outputs);
  const developPush = context.GITHUB_EVENT_NAME === 'push' && context.GITHUB_REF === 'refs/heads/develop';
  let decisions = null;
  if (developPush) {
    if (needs.reuse.result !== 'success') fail('reuse job must succeed or emit handled fallback');
    decisions = validateReuseDecisions(needs.reuse.outputs, hints);
    if (context.GITHUB_RUN_ATTEMPT !== '1' && REUSE_LANES.some(lane => decisions[lane] === 'reuse_exact')) {
      fail('rerun cannot reuse');
    }
  } else if (needs.reuse.result !== 'skipped' || Object.keys(needs.reuse.outputs).length !== 0) {
    fail('non-develop reuse job must be skipped');
  }
  for (const lane of APPLICATION_LANES) {
    const exact = decisions?.[lane] === 'reuse_exact';
    if (needs[lane].result !== (hints[lane] === 'true' && !exact ? 'success' : 'skipped')) fail(`unexpected ${lane} result`);
  }
}

if (process.argv[1] && process.argv[1] !== '-' && realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const [command, ...args] = process.argv.slice(2);
  try {
    if (command === 'prepare' && args.length === 2) {
      const hints = await preparedHints(...args);
      for (const key of HINT_KEYS) process.stdout.write(`${key}=${hints[key]}\n`);
    } else if (command === 'compare' && args.length === 1) {
      verifyHints(readHints(args[0]), process.env.PINPOP_CI_PLAN);
    } else if (command === 'aggregate' && args.length === 0) {
      aggregateResults(process.env.PINPOP_CI_NEEDS);
      console.log('harness: all selected CI lanes passed');
    } else {
      console.error('usage: ci-lanes.mjs prepare <private-preparation> <root> | compare <private-hints> | aggregate');
      process.exitCode = 2;
    }
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
