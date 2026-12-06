import { readFileSync, realpathSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { isInfra, isWorkspace } from './select-shared-checks.mjs';
import { NAVER_BOOKMARK_V52_PATHS, ENRICHMENT_EXECUTION_V51_PATHS, DEFERRED_ENRICHMENT_V50_PATHS, AUTO_SAVE_V49_PATHS, SHARED_PHOTO_V48_PATHS, OPERATOR_PHOTO_V47_PATHS, SHARED_PHOTO_V46_PATHS, SHARED_RECOMMENDATION_V45_PATHS, FAILURE_PUSH_V44_PATHS, RECOMMENDATION_V39_PATHS, MY_HOME_V43_PATHS, MY_HOME_V42_PATHS, MY_HOME_V38_PATHS, NAVER_REVIEW_V40_PATHS, NAVER_MINIMAL_V37_PATHS, NAVER_JOINT_V36_PATHS, registeredInfra, TERRAFORM_WORKFLOW, GOCD_POLICY_PATHS, GOCD_CONTROL_PATHS, GOCD_CI_AGENT_PATHS, GOCD_CI_PIPELINE_PATHS, GOCD_CI_COMPATIBILITY_INPUTS, GOCD_INTAKE_PATHS, GOCD_PACKAGE_PATHS, GOCD_DEV_PATHS, GOCD_OPS_PATHS, GOCD_WORKFLOW_PATHS, GOCD_POLICY_CONSUMERS } from './select-infra-checks.mjs';

// Private, closed fixture dependency map. New controls/dependencies must update
// this map and its regression matrix in the same approved change.
export const POLICY_GROUPS = Object.freeze([
  'classifier', 'backend-selection', 'shared-selection', 'spec-selection',
  'current-content', 'legacy-compatibility', 'secret-scanning', 'lifecycle-v2',
  'artifact-validation', 'execution-v2', 'public-interface', 'dispatcher',
]);
const fullPaths = new Set([
  'scripts/harness/select-policy-checks.mjs', 'scripts/harness/tests/run.sh',
  'scripts/harness/tests/lib.sh', 'scripts/harness/test-policy.sh',
  'scripts/harness/current-diff-dispatch.sh', 'scripts/harness/policy-reuse.mjs',
  'scripts/harness/prepare-current-plan.sh',
  'scripts/harness/execute-current-plan.sh', 'scripts/harness/ci-plan.sh',
  'scripts/harness/ci-run-lane.sh', 'scripts/harness/ci-lanes.mjs',
  'scripts/harness/ci-reuse.sh', 'scripts/harness/ci-application-reuse.mjs',
  'scripts/harness/ci-application-inputs.mjs',
  'scripts/harness/ci-bootstrap.sh', 'scripts/harness/candidate-identity.mjs',
  'scripts/harness/select-quick-checks.mjs', 'scripts/harness/validate-classifier-output.mjs',
  'scripts/harness/classify-bootstrap-base.sh', 'scripts/harness/validate-branch-topology.sh',
  'scripts/harness/pre-pr-check.sh', 'scripts/harness/harness-quick.sh',
  'scripts/harness/harness-scoped.sh', 'scripts/harness/harness-full.sh',
  'docs/harness/sdd.md', '.gitignore',
  'scripts/harness/document-impact.mjs', 'scripts/harness/validate-documents.mjs',
]);
const dependencies = new Map();
function map(paths, groups) { for (const path of paths) dependencies.set(path, groups.split(' ')); }
map(NAVER_REVIEW_V40_PATHS, 'spec-selection dispatcher');
map(RECOMMENDATION_V39_PATHS, 'spec-selection dispatcher');
map(NAVER_MINIMAL_V37_PATHS, 'spec-selection dispatcher');
map(MY_HOME_V38_PATHS, 'spec-selection dispatcher');
map(SHARED_PHOTO_V48_PATHS, 'spec-selection dispatcher');
map(AUTO_SAVE_V49_PATHS, 'spec-selection dispatcher');
map(DEFERRED_ENRICHMENT_V50_PATHS, 'spec-selection dispatcher');
map(NAVER_BOOKMARK_V52_PATHS, 'spec-selection dispatcher');
map(ENRICHMENT_EXECUTION_V51_PATHS, 'spec-selection dispatcher');
map(OPERATOR_PHOTO_V47_PATHS, 'spec-selection dispatcher');
map(SHARED_PHOTO_V46_PATHS, 'spec-selection dispatcher');
map(SHARED_RECOMMENDATION_V45_PATHS, 'spec-selection dispatcher');
map(FAILURE_PUSH_V44_PATHS, 'spec-selection dispatcher');
map(['docs/runbooks/native-share-ready-auto-save.md','docs/runbooks/extraction-failure-push.md'], 'spec-selection dispatcher');
map(MY_HOME_V43_PATHS, 'spec-selection dispatcher');
map(MY_HOME_V42_PATHS, 'spec-selection dispatcher');
map(NAVER_JOINT_V36_PATHS, 'spec-selection dispatcher');
map(GOCD_POLICY_PATHS, GOCD_POLICY_CONSUMERS.join(' '));
map(GOCD_CONTROL_PATHS, GOCD_POLICY_CONSUMERS.join(' '));
map(GOCD_CI_AGENT_PATHS, GOCD_POLICY_CONSUMERS.join(' '));
map(GOCD_CI_PIPELINE_PATHS, GOCD_POLICY_CONSUMERS.join(' '));
map(GOCD_CI_COMPATIBILITY_INPUTS, GOCD_POLICY_CONSUMERS.join(' '));
map([...GOCD_INTAKE_PATHS, ...GOCD_PACKAGE_PATHS, ...GOCD_DEV_PATHS, ...GOCD_OPS_PATHS, ...GOCD_WORKFLOW_PATHS], GOCD_POLICY_CONSUMERS.join(' '));
map(['scripts/harness/tests/ci-lanes.sh', 'scripts/harness/tests/quest-v42-mapping.mjs', 'scripts/harness/tests/theme-v43-mapping.mjs', 'scripts/harness/tests/failure-push-v44-mapping.mjs', 'scripts/harness/tests/shared-recommendation-v45-mapping.mjs', 'scripts/harness/tests/shared-photo-v46-mapping.mjs', 'scripts/harness/tests/operator-photo-v47-mapping.mjs', 'scripts/harness/tests/extraction-auto-save-v49-mapping.mjs', 'scripts/harness/tests/deferred-shared-enrichment-v50-mapping.mjs', 'scripts/harness/tests/enrichment-execution-v51-mapping.mjs', 'scripts/harness/tests/naver-bookmark-v52-mapping.mjs', 'scripts/harness/tests/bookmark-local-v53-mapping.mjs', 'scripts/harness/tests/day-itinerary-v54-mapping.mjs', 'scripts/harness/tests/tiktok-caption-v55-mapping.mjs', 'scripts/harness/tests/acorn-playground-v56-mapping.mjs', 'scripts/harness/tests/community-board-v57-mapping.mjs', 'scripts/harness/tests/my-home-v58-mapping.mjs', 'scripts/harness/tests/pet-acorn-v59-mapping.mjs', 'scripts/harness/tests/retention-notification-v60-mapping.mjs', 'scripts/harness/tests/instagram-age-restriction-v61-mapping.mjs', 'scripts/harness/tests/progressive-place-enrichment-v62-mapping.mjs', 'scripts/harness/tests/youtube-input-source-v63-mapping.mjs'], 'dispatcher');
map(['scripts/harness/tests/document-impact-integration.mjs', 'scripts/harness/tests/artifact-fixture.mjs'], 'artifact-validation');
map(['scripts/harness/tests/policy-reuse-fixture.mjs'], 'spec-selection public-interface dispatcher');
map(['scripts/harness/tests/shared-runtime-probe.sh'], 'shared-selection');
map(['scripts/harness/post-merge-validation.mjs', 'scripts/harness/tests/post-merge-validation.sh'],
  'spec-selection public-interface dispatcher');
map(['scripts/harness/validate-spec-change-set.sh'], 'spec-selection lifecycle-v2 dispatcher');
map(['scripts/harness/tests/policy-reuse.mjs'], 'spec-selection');
export const CONTAINER_SMOKE_HELPER = 'scripts/docker/compose-smoke-test.sh';
map([CONTAINER_SMOKE_HELPER], 'spec-selection dispatcher');
map(['scripts/harness/workflow-scheduling-impact.mjs', 'scripts/harness/select-infra-checks.mjs'], 'classifier spec-selection public-interface dispatcher');
map(['scripts/harness/run-infra-check.mjs'], 'spec-selection public-interface dispatcher');
map(['scripts/harness/select-workspace-checks.mjs'], 'classifier shared-selection spec-selection public-interface dispatcher');
map(['package.json'], 'shared-selection spec-selection public-interface dispatcher');
map(['.env.local.example'], 'spec-selection public-interface');
map(['.nvmrc'], POLICY_GROUPS.join(' '));
map(['.github/workflows/harness-check.yml'], POLICY_GROUPS.join(' '));
for (const group of POLICY_GROUPS) map([`scripts/harness/tests/${group}.sh`], group);
map(['classify-changes.sh', 'select-shared-checks.mjs'].map((p) => `scripts/harness/${p}`),
  'classifier shared-selection spec-selection lifecycle-v2 dispatcher');
map(['scripts/harness/select-backend-checks.mjs'], 'backend-selection spec-selection dispatcher');
map(['scripts/harness/spec-validation-contract.mjs', 'scripts/harness/document-projections.mjs'], 'spec-selection lifecycle-v2 artifact-validation execution-v2 dispatcher');
map(['scripts/harness/select-spec-checks.mjs'], 'spec-selection lifecycle-v2 dispatcher');
map(['scripts/harness/legacy-compatibility.mjs'], 'spec-selection legacy-compatibility lifecycle-v2 artifact-validation dispatcher');
map(['validate-pr-lifecycle.sh', 'validate-pr-lifecycle.mjs'].map((p) => `scripts/harness/${p}`),
  'spec-selection lifecycle-v2 dispatcher');
map(['validate-specs.sh', 'validate-work-items.sh', 'validate-work-items.mjs'].map((p) => `scripts/harness/${p}`),
  'spec-selection lifecycle-v2 artifact-validation dispatcher');
map(['scripts/harness/validate-executions.sh'], 'spec-selection lifecycle-v2 execution-v2 dispatcher');
map(['scripts/harness/paid-pilot-contract.mjs', 'scripts/harness/paid-pilot-ledger.mjs', 'scripts/harness/paid-pilot-supervisor.mjs', 'scripts/harness/paid-pilot-adapter-worker.mjs', 'scripts/harness/paid-pilot-module-loader.mjs', 'scripts/harness/paid-work-pilot.mjs', 'scripts/harness/paid-pilot-control.sql', 'scripts/harness/tests/paid-pilot.mjs', 'scripts/harness/tests/paid-pilot-postgres.mjs'], 'execution-v2');
map(['scripts/harness/validate-current-content.mjs'], 'shared-selection spec-selection current-content dispatcher');
map(['check-secrets.sh', 'secret-scan.mjs'].map((p) => `scripts/harness/${p}`),
  'spec-selection secret-scanning dispatcher');
map(['scripts/harness/check-agent-parity.sh'], 'spec-selection public-interface dispatcher');
map(['spec', 'work-item', 'review'].map((p) => `docs/specs/templates/${p}.template.md`), 'artifact-validation');
map(['README', 'input-sources', 'source-acquisition', 'ai-extraction', 'place-event-data',
  'information-card', 'execution-visit', 'sharing-social', 'map-location', 'auth-identity',
  'ops-observability'].map((p) => `docs/rules/domains/${p}.md`), 'artifact-validation');
map(['docs/executions/README.md', 'docs/executions/execution.template.md', 'docs/executions/paid-work-pilot.template.md'], 'execution-v2');
map(['AGENTS.md', 'CLAUDE.md', '.codex/config.toml', '.claude/settings.json'], 'public-interface');
for (const role of ['planner', 'reviewer', 'verifier']) {
  map([`docs/harness/roles/${role}.md`, `.codex/agents/pinpop-${role}.toml`,
    `.claude/agents/pinpop-${role}.md`], 'public-interface');
}
for (const skill of ['plan-feature', 'implement-from-spec', 'verify-from-spec', 'review-from-spec', 'pre-pr-check']) {
  map([`.agents/skills/${skill}/SKILL.md`, `.agents/skills/${skill}/agents/openai.yaml`,
    `.claude/skills/${skill}/SKILL.md`], 'public-interface');
}
map(['backend', 'infra', 'native', 'sdd', 'shared', 'specs', 'web'].map((p) => `.claude/rules/${p}.md`), 'public-interface');
export const CONTAINER_SMOKE_BENCHMARK_PATHS = Object.freeze([
  'docs/benchmarks/backend-container-smoke/baseline-v1.md',
  'docs/benchmarks/backend-container-smoke/comparison-v1.md',
]);
const containerSmokeBenchmarkPaths = new Set(CONTAINER_SMOKE_BENCHMARK_PATHS);
export const isContainerSmokeBenchmarkPath = path => containerSmokeBenchmarkPaths.has(path);
const nonePaths = new Set([
  'docs/runbooks/recommendation.md', 'docs/runbooks/my-home-quests.md', 'docs/runbooks/acorn-playground.md', 'docs/runbooks/community-board.md',
  'docs/runbooks/pet-companion.md',
  'docs/runbooks/youtube-input-source.md',
  // Exact W1 auth inputs: consumed by Shared auth fixtures and auth-session.yml/auth:verify.
  // No Harness policy fixture dependency; approved literal auth checks remain required.
  'contracts/auth/v1/README.md',
  'contracts/auth/v1/account-deletion-provider-action-required.json',
  'contracts/auth/v1/apple-bootstrap-disabled.json',
  'contracts/auth/v1/apple-login-attempt-created.json',
  'contracts/auth/v1/apple-login-attempt-request.json',
  'contracts/auth/v1/apple-login-complete-request.json',
  'contracts/auth/v1/apple-login-completed-membership.json',
  'contracts/auth/v1/apple-login-completed-signup.json',
  'contracts/auth/v1/authenticated-account-apple.json',
  'contracts/auth/v1/problem-apple-credential-invalid.json',
  'contracts/auth/v1/kakao-native-attempt-created.json',
  'contracts/auth/v1/kakao-native-attempt-request.json',
  'contracts/auth/v1/kakao-native-capabilities.json',
  'contracts/auth/v1/kakao-native-complete-request.json',
  'contracts/auth/v1/kakao-native-completed-member.json',
  'contracts/auth/v1/kakao-native-completed-signup.json',
  'contracts/auth/v1/problem-kakao-credential-invalid.json',
  'scripts/auth/verify.sh', 'scripts/recommendation/refresh-embeddings.sh', 'scripts/auth/verify-static-contracts.sh',
  'docs/runbooks/local-loki-observability.md', 'docs/runbooks/postgresql-local.md',
  'docs/runbooks/dev-observability-and-cost-monitoring.md',
  'docs/runbooks/production-monitoring-readiness.md',
  'docs/runbooks/kakao-auth-session-operations.md',
  'docs/runbooks/place-enrichment-new20-isolated-trial.md',
  'docs/runbooks/naver-direct-enrichment.md','docs/runbooks/shared-place-enrichment.md',
  'docs/runbooks/gocd-ci.md',
  'docs/runbooks/my-home-asset-delivery.md',
  'docs/benchmarks/async-extraction-capacity/baseline.md',
  'docs/benchmarks/async-extraction-capacity/live-baseline.md',
  'docs/benchmarks/async-extraction-capacity/protocol.md',
  'docs/benchmarks/async-extraction-capacity/comparison.md',
  'docs/benchmarks/async-extraction-capacity/live-comparison.md',
  'docs/benchmarks/async-extraction-capacity/decision.md',
  'docs/runbooks/async-extraction-capacity.md',
  'docs/runbooks/candidate-map-rendering.md', 'docs/runbooks/place-extraction-diagnostics.md',
  'scripts/extraction-jobs/ios-loopback-server.cjs', 'scripts/extraction-jobs/ios-loopback-server.test.cjs',
  'README.md', 'LICENSE', 'CHANGELOG.md', 'docs/specs/README.md', 'docs/decisions/README.md',
  'docs/architecture/current-state.md', 'docs/rules/product-principles.md', '.github/pull_request_template.md',
  'scripts/run-place-enrichment-search-llm-evaluation.sh',
  ...CONTAINER_SMOKE_BENCHMARK_PATHS,
  ...['backend', 'web', 'native', 'shared', 'infra'].map((p) => `docs/rules/surfaces/${p}.md`),
]);
const slug = '[a-z0-9]+(?:-[a-z0-9]+)*';
const artifact = new RegExp(`^(?:docs/specs/features/${slug}/(?:(?:spec|review)\\.md|work-items/${slug}\\.md)|docs/executions/${slug}/${slug}\\.md)$`);
const adr = new RegExp(`^docs/decisions/[0-9]{4}-${slug}\\.md$`);
export const EXTRACTION_VERIFICATION_SCRIPTS = Object.freeze([
  'scripts/extraction-jobs/verify-ios-simulator.sh',
  'scripts/extraction-jobs/verify.sh',
]);
function knownNone(path) {
  // Terraform workflow authority comes only from a frozen content/mode-checked
  // contribution. A bare path (including forceFull) cannot admit unverified bytes.
  if (path === TERRAFORM_WORKFLOW || EXTRACTION_VERIFICATION_SCRIPTS.includes(path)) return false;
  return registeredInfra(path) || ['pnpm-lock.yaml', 'pnpm-workspace.yaml', 'turbo.json', 'patches/maplibre-react-native-11.3.6.patch',
    'frontend/apps/native/modules/pinpop-naver-map/package.json', 'frontend/apps/native/modules/pinpop-kakao-map/package.json', 'frontend/apps/native/modules/pinpop-walking-route-permission/package.json', 'frontend/apps/web/package.json', 'frontend/apps/native/package.json', 'frontend/packages/shared/package.json', 'frontend/packages/design-system/package.json'].includes(path) || nonePaths.has(path) || /^LICENSE\.[^/]+$/.test(path) || adr.test(path) || artifact.test(path)
    || path.startsWith('docs/architecture/proposals/')
    || (!isInfra(path) && !isWorkspace(path) && ['backend/', 'frontend/apps/web/', 'frontend/apps/native/',
      'frontend/packages/shared/', 'frontend/packages/design-system/'].some((prefix) => path.startsWith(prefix)));
}

function assertPaths(paths) {
  if (!Array.isArray(paths) || paths.some((path, i) => typeof path !== 'string' || !path || path.includes('\0')
      || path.startsWith('/') || path.split('/').some((part) => !part || part === '.' || part === '..')
      || (i > 0 && Buffer.compare(Buffer.from(paths[i - 1]), Buffer.from(path)) >= 0))) {
    throw new Error('policy paths must be canonical sorted unique paths');
  }
}
export function readPolicyPaths(path) {
  const raw = readFileSync(path);
  if (raw.length && raw.at(-1) !== 0) throw new Error('policy paths must be NUL terminated');
  const paths = raw.length ? new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(raw.subarray(0, -1)).split('\0') : [];
  assertPaths(paths);
  return paths;
}
export function quickPolicyTriggered(paths) {
  return paths.some((path) => path === 'package.json' || ['scripts/harness/', 'docs/harness/',
    'docs/specs/templates/'].some((prefix) => path.startsWith(prefix)));
}
export function selectPolicy(paths, { forceFull = false, quick = false, contributions = {} } = {}) {
  assertPaths(paths);
  if (typeof forceFull !== 'boolean' || typeof quick !== 'boolean') throw new Error('invalid policy selection context');
  if (quick && !quickPolicyTriggered(paths)) return { kind: 'none', groups: [] };
  const selected = new Set();
  // Direct quick has no declaration, legacy or application-plan authority.
  let full = !quick && forceFull;
  const unknown = [];
  for (const path of paths) {
    if (Object.hasOwn(contributions, path)) {
      const groups = contributions[path];
      if (!Array.isArray(groups) || groups.some(group => !POLICY_GROUPS.includes(group))) throw new Error('invalid frozen policy contribution');
      groups.forEach(group => selected.add(group));
    } else if (fullPaths.has(path)) full = true;
    else if (dependencies.has(path)) for (const group of dependencies.get(path)) selected.add(group);
    else if (!knownNone(path)) unknown.push(`${isInfra(path) ? 'infra ' : ''}verification mapping required: ${path}; representation=current; unregistered consumer`);
  }
  if (unknown.length) throw new Error(unknown.join('\n'));
  const groups = full ? [...POLICY_GROUPS] : POLICY_GROUPS.filter((group) => selected.has(group));
  return { kind: groups.length === POLICY_GROUPS.length ? 'full' : groups.length ? 'groups' : 'none', groups };
}
export function policyArguments(plan) {
  if (!plan || Object.keys(plan).sort().join(',') !== 'groups,kind' || !Array.isArray(plan.groups)
      || !['none', 'groups', 'full'].includes(plan.kind)
      || JSON.stringify(plan.groups) !== JSON.stringify(POLICY_GROUPS.filter((group) => plan.groups.includes(group)))
      || (plan.kind === 'none' ? plan.groups.length !== 0
        : plan.kind === 'full' ? plan.groups.length !== POLICY_GROUPS.length
          : plan.groups.length === 0 || plan.groups.length === POLICY_GROUPS.length)) {
    throw new Error('invalid policy execution plan');
  }
  return plan.kind === 'full' ? ['full'] : [...plan.groups];
}

if (process.argv[1] && process.argv[1] !== '-' && fileURLToPath(import.meta.url) === realpathSync(process.argv[1])) {
  if (process.argv.length !== 3) { console.error('usage: select-policy-checks.mjs <paths.nul>'); process.exit(2); }
  try {
    const groups = selectPolicy(readPolicyPaths(process.argv[2])).groups;
    process.stdout.write(groups.length ? `${groups.join('\n')}\n` : '');
  } catch (cause) { console.error(`error: ${cause.message}`); process.exit(1); }
}
