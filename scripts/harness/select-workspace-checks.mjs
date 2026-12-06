import { readFileSync, writeFileSync, realpathSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';
import { isDeepStrictEqual as same } from 'node:util';
import { snapshotReader, isInfra, isWorkspace, exportOnly, exportEntries } from './select-shared-checks.mjs';
import { infraContribution, closureInfraContribution, MY_HOME_ASSET_TOOL_PATHS, GOCD_CI_COMPATIBILITY_INPUTS } from './select-infra-checks.mjs';
import { selectPolicy, readPolicyPaths, POLICY_GROUPS, CONTAINER_SMOKE_HELPER, EXTRACTION_VERIFICATION_SCRIPTS,
  isContainerSmokeBenchmarkPath } from './select-policy-checks.mjs';

// Fixed approved command signatures. Never learn a new shell body from a candidate.
const manifests = {
  "package.json": {
    "name": "pinpop",
    "scripts": {
      "dev": "turbo run dev",
      "dev:compose": "env -u PINPOP_POSTGRES_PASSWORD -u PINPOP_AUTH_DB_PASSWORD -u PINPOP_RABBITMQ_PASSWORD -u PINPOP_RABBITMQ_ERLANG_COOKIE -u PINPOP_API_HOST_PORT -u PINPOP_POSTGRES_HOST_PORT docker compose --env-file .env.local --project-name pinpop-local-dev -f docker-compose.dev.yml up --build -d --wait --wait-timeout 180",
      "dev:compose:down": "env -u PINPOP_POSTGRES_PASSWORD -u PINPOP_AUTH_DB_PASSWORD -u PINPOP_RABBITMQ_PASSWORD -u PINPOP_RABBITMQ_ERLANG_COOKIE -u PINPOP_API_HOST_PORT -u PINPOP_POSTGRES_HOST_PORT docker compose --env-file .env.local --project-name pinpop-local-dev -f docker-compose.dev.yml down",
      "dev:compose:reset": "env -u PINPOP_POSTGRES_PASSWORD -u PINPOP_AUTH_DB_PASSWORD -u PINPOP_RABBITMQ_PASSWORD -u PINPOP_RABBITMQ_ERLANG_COOKIE -u PINPOP_API_HOST_PORT -u PINPOP_POSTGRES_HOST_PORT docker compose --env-file .env.local --project-name pinpop-local-dev -f docker-compose.dev.yml down -v",
      "web:lint": "turbo run lint --filter=@pinpop/web",
      "web:typecheck": "turbo run typecheck --filter=@pinpop/web",
      "web:build": "turbo run build --filter=@pinpop/web",
      "native:typecheck": "turbo run typecheck --filter=@pinpop/native",
      "map:shared:test": "vitest run --project shared",
      "map:web:test": "vitest run --project web",
      "map:native:test": "vitest run --project native",
      "be:test": "cd backend && ./gradlew test",
      "be:build": "cd backend && ./gradlew build",
      "be:check": "cd backend && ./gradlew check",
      "docker:smoke": "bash scripts/docker/compose-smoke-test.sh",
      "docker:clean": "bash scripts/docker/compose-clean.sh",
      "lint": "pnpm run web:lint",
      "build": "pnpm run web:build && pnpm run be:build",
      "verify": "pnpm run web:lint && pnpm run web:typecheck && pnpm run web:build && pnpm run be:check",
      "frontend:verify": "pnpm --filter @pinpop/design-system run typecheck && pnpm --filter @pinpop/design-system run test && pnpm --filter @pinpop/shared run typecheck && pnpm run map:shared:test && pnpm run web:lint && pnpm run web:typecheck && pnpm run web:build && pnpm run map:web:test && pnpm run native:typecheck && pnpm run map:native:test",
      "auth:verify": "bash scripts/auth/verify.sh",
      "harness:quick": "bash scripts/harness/harness-quick.sh",
      "harness:scoped": "bash scripts/harness/harness-scoped.sh",
      "harness:full": "bash scripts/harness/harness-full.sh",
      "harness:check": "bash scripts/harness/pre-pr-check.sh",
      "harness:validate": "bash scripts/harness/validate-specs.sh && bash scripts/harness/validate-work-items.sh && bash scripts/harness/validate-executions.sh",
      "harness:agents": "bash scripts/harness/check-agent-parity.sh",
      "harness:secrets": "bash scripts/harness/check-secrets.sh",
      "harness:test": "bash scripts/harness/test-policy.sh"
    },
    "localDependencies": {
      "dependencies": {},
      "devDependencies": {}
    }
  },
  "frontend/apps/web/package.json": {
    "name": "@pinpop/web",
    "scripts": {
      "dev": "next dev",
      "build": "next build && node scripts/verify-static-export.mjs",
      "lint": "eslint",
      "test:browser": "pnpm run build && playwright test && playwright test --config playwright.place-candidate-v3.config.ts",
      "typecheck": "tsc --noEmit",
      "format": "prettier --write .",
      "format:check": "prettier --check ."
    },
    "localDependencies": {
      "dependencies": {
        "@pinpop/design-system": "workspace:*",
        "@pinpop/shared": "workspace:*"
      },
      "devDependencies": {}
    }
  },
  "frontend/apps/native/package.json": {
    "name": "@pinpop/native",
    "main": "index.ts",
    "scripts": {
      "start": "expo start",
      "dev": "expo start",
      "ios:dev-build": "expo run:ios",
      "android:dev-build": "expo run:android",
      "start:dev-client": "expo start --dev-client",
      "android": "expo run:android",
      "ios": "expo run:ios",
      "web": "expo start --web",
      "typecheck": "tsc --noEmit",
      "format": "prettier --write .",
      "format:check": "prettier --check ."
    },
    "localDependencies": {
      "dependencies": {
        "@pinpop/design-system": "workspace:*",
        "@pinpop/shared": "workspace:*",
        "pinpop-share-ingestion": "file:modules/pinpop-share-ingestion"
      },
      "devDependencies": {}
    }
  },
  "frontend/packages/shared/package.json": {
    "name": "@pinpop/shared",
    "main": "./src/index.ts",
    "types": "./src/index.ts",
    "type": "module",
    "scripts": {
      "typecheck": "pnpm --dir ../../apps/web exec tsc --noEmit -p ../../packages/shared/tsconfig.json"
    },
    "localDependencies": {
      "dependencies": {},
      "devDependencies": {}
    }
  },
  "frontend/packages/design-system/package.json": {
    "name": "@pinpop/design-system",
    "type": "module",
    "exports": {
      "./tokens": {
        "types": "./src/tokens.ts",
        "default": "./src/tokens.ts"
      },
      "./native": {
        "types": "./src/native.ts",
        "default": "./src/native.ts"
      },
      "./web.css": "./src/web.css"
    },
    "sideEffects": [
      "./src/web.css"
    ],
    "scripts": {
      "test": "pnpm --dir ../../.. exec vitest run --config frontend/packages/design-system/vitest.config.ts",
      "typecheck": "pnpm --dir ../../apps/web exec tsc --noEmit -p ../../packages/design-system/tsconfig.json"
    },
    "localDependencies": {
      "dependencies": {},
      "devDependencies": {}
    }
  }
};
export const PATCH = 'patches/maplibre-react-native-11.3.6.patch';
const NAVER_MODULE = 'frontend/apps/native/modules/pinpop-naver-map/package.json';
const NAVER_MANIFEST = { name: 'pinpop-naver-map', version: '1.0.0', private: true, main: 'index.tsx', peerDependencies: { expo: '*', react: '*', 'react-native': '*' } };
const KAKAO_MODULE = 'frontend/apps/native/modules/pinpop-kakao-map/package.json';
const WALKING_ROUTE_PERMISSION_MODULE = 'frontend/apps/native/modules/pinpop-walking-route-permission/package.json';
// These existing examples only admit the approved default-off append. All other
// bytes and every frozen representation remain authoritative, including Closure.
const DIRECT_ENV_EXAMPLE = '.env.local.example';
const DIRECT_ENV_BLOCK = `
# Worker NAVER_V1 anonymous direct acquisition; enable only after the approved server/device trial.
PINPOP_INSTAGRAM_DIRECT_ACQUISITION_ENABLED=false
`;
const DIRECT_DIAGNOSTICS_ENV_BLOCK = `# Optional redacted Gemini/mapping JSONL; private container /tmp, separate API/Worker directories.
PINPOP_PLACE_EXTRACTION_DIAGNOSTICS_ENABLED=false
`;
const SHARED_ENV_BLOCK = `
# Shared public enrichment is opt-in; team use policy is independent of private rights.
PINPOP_SHARED_PLACE_ENRICHMENT_ENABLED=false
PINPOP_SHARED_PLACE_ENRICHMENT_POLICY=''
PINPOP_SHARED_PLACE_IMAGES_BUCKET=
PINPOP_SHARED_IMAGE_CREDENTIAL_MODE=
PINPOP_SHARED_IMAGE_WORKLOAD_CREDENTIALS_FILE=
PINPOP_SHARED_IMAGE_WORKLOAD_ISOLATED=false
`;
const SHARED_LOCAL_ENV_BLOCK = `
# pnpm dev:compose includes shared enrichment and private LOCAL_VOLUME image storage.
# On first use, this explicit opt-in creates the team-shared-v1 local preset.
# Existing secrets/shared-enrichment/local-config.json is never overwritten.
PINPOP_SHARED_PLACE_ENRICHMENT_ENABLED=true
PINPOP_SHARED_PLACE_ENRICHMENT_POLICY=''
# Required real-provider inputs remain in .env.auth-local.example and the shared enrichment runbook.
PINPOP_PLACE_IMAGES_ENABLED=true
PINPOP_PLACE_IMAGES_QUERY_ENABLED=true
PINPOP_ANNOUNCEMENTS_ENABLED=true
PINPOP_SUPPORT_ENABLED=false
PINPOP_SUPPORT_WRITES_ENABLED=false
# S3 inputs are unnecessary for dev:compose; cloud configurations remain separate.
PINPOP_SHARED_PLACE_IMAGES_BUCKET=
PINPOP_SHARED_IMAGE_CREDENTIAL_MODE=
PINPOP_SHARED_IMAGE_WORKLOAD_CREDENTIALS_FILE=
PINPOP_SHARED_IMAGE_WORKLOAD_ISOLATED=false
`;
function sharedEnvRemainder(text, fail, local = false) {
  let remainder=text.endsWith(SHARED_ENV_BLOCK)?text.slice(0,-SHARED_ENV_BLOCK.length):text;
  if (local && text.endsWith(SHARED_LOCAL_ENV_BLOCK)) {
    remainder=text.slice(0,-SHARED_LOCAL_ENV_BLOCK.length);
  }
  if(remainder.includes('PINPOP_SHARED_')) fail('/', 'expected exactly one registered default-off shared enrichment block');
  return remainder;
}
function directEnvRemainder(text, required, fail) {
  text=sharedEnvRemainder(text,fail,true);
  const hasBlock = text.endsWith(DIRECT_ENV_BLOCK);
  let remainder = hasBlock ? text.slice(0, -DIRECT_ENV_BLOCK.length) : text;
  if ((required && !hasBlock) || remainder.includes('PINPOP_INSTAGRAM_DIRECT_ACQUISITION_')) {
    fail('/', 'expected exactly one registered default-off Instagram direct block');
  }
  const diagnosticsAt = remainder.indexOf(DIRECT_DIAGNOSTICS_ENV_BLOCK);
  if (diagnosticsAt > 0 && remainder[diagnosticsAt - 1] !== '\n') {
    fail('/', 'private diagnostics block must start on its own line');
  }
  if (diagnosticsAt >= 0) remainder = remainder.replace(DIRECT_DIAGNOSTICS_ENV_BLOCK, '');
  if (remainder.includes('PINPOP_PLACE_EXTRACTION_DIAGNOSTICS_')) {
    fail('/', 'expected at most one registered default-off private diagnostics block');
  }
  return remainder;
}
const NAVER_ENV_EXAMPLES = new Set(['.env.example', '.env.auth-local.example']);
const NAVER_ENV_BLOCK = `
# Naver direct enrichment: opt in only after compatible schema, rights, Worker and reader readiness.
PINPOP_PLACE_ENRICHMENT_NAVER_DIRECT_ADMISSION_ENABLED=false
PINPOP_PLACE_ENRICHMENT_NAVER_DIRECT_WORKER_ENABLED=false
PINPOP_PLACE_ENRICHMENT_NAVER_DIRECT_QUERY_ENABLED=false
PINPOP_PLACE_ENRICHMENT_NAVER_DIRECT_SOURCE_PROFILES=''
PINPOP_PLACE_ENRICHMENT_NAVER_DIRECT_BUDGET=''
`;
function naverEnvRemainder(text, required, fail) {
  text=sharedEnvRemainder(text,fail);
  const hasBlock = text.endsWith(NAVER_ENV_BLOCK);
  const remainder = hasBlock ? text.slice(0, -NAVER_ENV_BLOCK.length) : text;
  if ((required && !hasBlock) || remainder.includes('PINPOP_PLACE_ENRICHMENT_NAVER_DIRECT_')) {
    fail('/', 'expected exactly one registered default-off Naver block');
  }
  return remainder;
}
const RECOVERY_AUXILIARY = new Map([
  ['docs/runbooks/instagram-direct-acquisition.md', ['backend-v2']],
  ['docs/runbooks/candidate-map-rendering.md', ['native-v1', 'web-v1']],
  ['docs/runbooks/place-extraction-diagnostics.md', ['backend-v2']],
  ['scripts/extraction-jobs/ios-loopback-server.cjs', ['native-v1']],
  ['scripts/extraction-jobs/ios-loopback-server.test.cjs', ['native-v1']],
]);
const KAKAO_MANIFEST = { name: 'pinpop-kakao-map', version: '1.0.0', private: true, main: 'index.tsx', peerDependencies: { expo: '*', react: '*', 'react-native': '*' } };
const WALKING_ROUTE_PERMISSION_MANIFEST = { name: 'pinpop-walking-route-permission', version: '1.0.0', private: true, main: 'index.ts', peerDependencies: { expo: '*' } };
const OPTIONAL_NATIVE_FILE_DEPENDENCIES = new Map([
  ['pinpop-naver-map', 'file:modules/pinpop-naver-map'],
  ['pinpop-kakao-map', 'file:modules/pinpop-kakao-map'],
  ['pinpop-walking-route-permission', 'file:modules/pinpop-walking-route-permission'],
]);
const PATCH_KEY = '@maplibre/maplibre-react-native@11.3.6';
const ROOT_GROUPS = ['shared-selection', 'spec-selection', 'public-interface', 'dispatcher'];
const NAVER_CUTOVER_RUNBOOK = 'docs/runbooks/naver-place-transition.md';
const FRONTEND = ['shared-v1'];
const canonical = values => [...new Set(values)].sort();
const object = value => value && typeof value === 'object' && !Array.isArray(value);
const dependencyReference = value => /^(?:(?:workspace|file|link|git(?:\+[^:]+)?|https?|ssh|github|gitlab|bitbucket|gist):|[^@\s/:]+\/|[^/\s]+@[^:\s]+:|\.{1,2}(?:\/|$)|\/|~\/)/.test(value);
const decode = bytes => new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes);
export const workspaceInput = path => isWorkspace(path) || path === PATCH
  || EXTRACTION_VERIFICATION_SCRIPTS.includes(path)
  || path === DIRECT_ENV_EXAMPLE || path === NAVER_CUTOVER_RUNBOOK || NAVER_ENV_EXAMPLES.has(path) || RECOVERY_AUXILIARY.has(path) || path === CONTAINER_SMOKE_HELPER || isContainerSmokeBenchmarkPath(path) || GOCD_CI_COMPATIBILITY_INPUTS.includes(path);
const failure = (path, snapshot, field, reason) => new Error(`${isInfra(path) ? 'infra ' : ''}verification mapping required: ${path}; representation=${snapshot}; field=${field}; ${reason}`);
function parseJSON(text, fail) { try { const value = JSON.parse(text); if (!object(value)) throw 0; return value; } catch { fail('/', 'invalid JSON object'); } }
function changed(a, b) { return canonical([...Object.keys(a), ...Object.keys(b)]).filter(key => !same(a[key], b[key])); }
function scripts(value, expected, fail) {
  if (!object(value)) fail('/scripts', 'expected registered script map');
  for (const [key, body] of Object.entries(value)) {
    if (!Object.hasOwn(expected, key) || typeof body !== 'string' || body.trim() !== expected[key]) fail(`/scripts/${key}`, 'unregistered command signature');
  }
  if (Object.keys(expected).some(key => !Object.hasOwn(value, key))) fail('/scripts', 'required script missing');
}
const LOCAL_COMPOSE_COMMANDS = Object.freeze({
  'dev:compose': 'bash scripts/infra/place-images/shared-local.sh dev-up',
  'dev:compose:down': 'bash scripts/infra/place-images/shared-local.sh down',
  'dev:compose:reset': 'bash scripts/infra/place-images/shared-local.sh reset && pnpm run dev:compose',
});
function composeCommandVersion(scripts) {
  const keys=Object.keys(LOCAL_COMPOSE_COMMANDS), legacy=manifests['package.json'].scripts;
  if (keys.every(key => scripts[key] === LOCAL_COMPOSE_COMMANDS[key])) return 2;
  if (keys.every(key => scripts[key] === legacy[key] + (key === 'dev:compose:reset' ? ' && pnpm run dev:compose' : ''))) return 1;
  if (keys.every(key => scripts[key] === legacy[key])) return 0;
  return -1;
}
function rootContribution(a, b, fail) {
  const profiles = new Set(), policy = new Set(ROOT_GROUPS), infra = new Set();
  const add = values => values.forEach(value => profiles.add(value));
  for (const value of [a, b]) {
    if (typeof value.name !== 'string' || !value.name.trim()) fail('/name', 'invalid root metadata');
    if (!object(value.scripts)) fail('/scripts', 'required scripts missing');
    if (value.packageManager !== 'pnpm@11.10.0') fail('/packageManager', 'unsupported registered package manager');
    if (!same(value.engines, { node: '>=22.13.0 <23', pnpm: '11.10.0' })) fail('/engines', 'unsupported registered toolchain contract');
  }
  for (const key of changed(a, b)) {
    if (['name', 'version', 'private'].includes(key)) continue;
    if (key === 'scripts') {
      const composeChanged=Object.keys(LOCAL_COMPOSE_COMMANDS).some(name => a.scripts[name] !== b.scripts[name]);
      let localTransition=false;
      if (composeChanged) {
        const before=composeCommandVersion(a.scripts),after=composeCommandVersion(b.scripts);
        localTransition=before >= 0 && before < 2 && after === 2;
        if (!localTransition && !(before === 0 && after === 1)) fail('/scripts/dev:compose:reset', 'unregistered canonical reset transition');
        if (localTransition) { add(['backend-v2']); infra.add('static'); infra.add('migrator'); }
      }
      for (const name of changed(a.scripts, b.scripts)) {
        if (localTransition && Object.hasOwn(LOCAL_COMPOSE_COMMANDS,name)) continue;
        if (name === 'dev:compose:reset') {
          const legacy = manifests['package.json'].scripts[name];
          const up = manifests['package.json'].scripts['dev:compose'];
          if (a.scripts[name] !== legacy || b.scripts[name] !== legacy + ' && pnpm run dev:compose'
              || a.scripts['dev:compose'] !== up || b.scripts['dev:compose'] !== up) {
            fail(`/scripts/${name}`, 'unregistered canonical reset transition');
          }
          infra.add('runtime-tools');
          continue;
        }
        if (!Object.hasOwn(manifests['package.json'].scripts, name) || /^(?:dev|docker:)/.test(name)) fail(`/scripts/${name}`, 'unregistered command');
        for (const v of [a.scripts[name], b.scripts[name]]) if (typeof v !== 'string' || v.trim() !== manifests['package.json'].scripts[name]) fail(`/scripts/${name}`, 'unregistered command signature');
        if (name.startsWith('harness:')) {
          const consumers = { 'harness:secrets': ['scripts/harness/check-secrets.sh'], 'harness:agents': ['scripts/harness/check-agent-parity.sh'], 'harness:validate': ['scripts/harness/validate-executions.sh', 'scripts/harness/validate-specs.sh', 'scripts/harness/validate-work-items.sh'] };
          (Object.hasOwn(consumers, name) ? selectPolicy(consumers[name].sort()).groups : POLICY_GROUPS).forEach(group => policy.add(group));
        }
        else if (name.startsWith('be:')) add(['backend-v2']);
        else if (['web:lint', 'web:typecheck', 'web:build', 'map:web:test', 'lint'].includes(name)) add(['web-v1']);
        else if (['native:typecheck', 'map:native:test'].includes(name)) add(['native-v1']);
        else if (name === 'map:shared:test') add(['shared-v2']);
        else if (name === 'frontend:verify') add(FRONTEND);
        else if (['build', 'verify'].includes(name)) add(['web-v1', 'backend-v2']);
        else if (name === 'auth:verify') add(['shared-v1', 'backend-v2']);
        else fail(`/scripts/${name}`, 'consumer not registered');
      }
    } else if (key === 'devDependencies') {
      for (const v of [a[key], b[key]]) if (!object(v) || Object.keys(v).some(name => !['turbo', 'vitest'].includes(name)) || Object.values(v).some(v => typeof v !== 'string' || dependencyReference(v))) fail('/devDependencies', 'unregistered tool dependency');
      add(FRONTEND);
    } else if (key === 'packageManager' || key === 'engines') {
      add(FRONTEND); POLICY_GROUPS.forEach(group => policy.add(group));
    } else fail(`/${key}`, 'unregistered root field');
  }
  return { profiles: [...profiles], policy: [...policy], infra: [...infra] };
}
function manifestContribution(path, a, b, fail, reader, pairs) {
  const contract = manifests[path];
  if (!contract) fail('/', 'unregistered manifest');
  if (path === 'package.json') return rootContribution(a, b, fail);
  for (const value of [a, b]) {
    if (value.name !== contract.name) fail('/name', 'unregistered package identity');
    scripts(value.scripts, contract.scripts, fail);
    for (const field of ['main', 'types', 'type', 'sideEffects', ...(path.includes('/shared/') ? [] : ['exports'])]) {
      if (!same(value[field], contract[field])) fail(`/${field}`, 'unregistered entry/reference');
    }
    for (const field of ['dependencies', 'devDependencies']) {
      const local = Object.fromEntries(Object.entries(value[field] || {}).filter(([, v]) => typeof v === 'string' && /^(workspace|file|link):/.test(v)));
      const approvedLocal = { ...contract.localDependencies[field] };
      if (path === 'frontend/apps/native/package.json' && field === 'dependencies') {
        for (const [name, reference] of OPTIONAL_NATIVE_FILE_DEPENDENCIES) {
          if (local[name] === reference) approvedLocal[name] = reference;
        }
      }
      if (!same(local, approvedLocal)) fail(`/${field}`, 'unregistered workspace relationship');
    }
    for (const field of ['dependencies', 'devDependencies', 'peerDependencies', 'optionalDependencies']) {
      if (value[field] !== undefined && (!object(value[field]) || Object.values(value[field]).some(v => typeof v !== 'string'))) fail(`/${field}`, 'invalid dependency map');
    }
  }
  const allowed = ['name', 'version', 'private', 'main', 'types', 'type', 'exports', 'sideEffects', 'scripts', 'dependencies', 'devDependencies'];
  for (const key of changed(a, b)) {
    if (!allowed.includes(key)) fail(`/${key}`, 'unregistered manifest field');
    if (['dependencies', 'devDependencies'].includes(key)) {
      for (const name of changed(a[key] || {}, b[key] || {})) for (const value of [a[key]?.[name], b[key]?.[name]]) {
        if (path === 'frontend/apps/native/package.json' && key === 'dependencies'
            && OPTIONAL_NATIVE_FILE_DEPENDENCIES.has(name)) {
          if (value === undefined || value === OPTIONAL_NATIVE_FILE_DEPENDENCIES.get(name)) continue;
          fail(`/${key}`, 'unregistered workspace relationship');
        }
        if (value && dependencyReference(value)) fail(`/${key}/${name}`, 'changed local or external reference');
      }
    }
  }
  if (path === 'frontend/packages/shared/package.json' && pairs.every(([before, after]) => exportOnly(reader, before, [after]))) return { profiles: ['shared-v2'], policy: [] };
  let profiles = path.includes('/web/') ? ['web-v1'] : path.includes('/native/') ? ['native-v1'] : FRONTEND;
  if (path.includes('/web/') && !same(a.devDependencies?.typescript, b.devDependencies?.typescript)) profiles = FRONTEND;
  return { profiles, policy: [] };
}

// CI's closed aggregate decomposition consumes these current commands even
// when their manifests are absent from the diff. This validates, never selects.
export function validateFrontendAggregateSignatures(root) {
  const reader = snapshotReader(root);
  const rootCommands = ['frontend:verify', 'map:shared:test', 'web:lint', 'web:typecheck',
    'web:build', 'map:web:test', 'native:typecheck', 'map:native:test'];
  for (const path of ['package.json', 'frontend/packages/shared/package.json',
    'frontend/packages/design-system/package.json', 'frontend/apps/web/package.json',
    'frontend/apps/native/package.json']) {
    const fail = (field, reason) => { throw failure(path, 'current', field, reason); };
    const entry = reader('current', path);
    if (entry.type !== 'regular' || entry.mode !== '100644') fail('/', 'expected regular 100644 aggregate input');
    let text;
    try { text = decode(entry.read()); } catch { fail('/', 'unreadable UTF-8 aggregate input'); }
    const value = parseJSON(text, fail);
    if (path === 'package.json') {
      rootContribution(value, value, fail);
      const actual = Object.fromEntries(Object.entries(value.scripts).filter(([name]) => rootCommands.includes(name)));
      const expected = Object.fromEntries(rootCommands.map(name => [name, manifests[path].scripts[name]]));
      scripts(actual, expected, fail);
    } else {
      manifestContribution(path, value, value, fail, reader, [['current', 'current']]);
    }
  }
}

// Only this repository's fixed workspace shape is supported.
function workspace(text, fail) {
  const result = {}, maps = new Set(['allowBuilds', 'patchedDependencies']);
  let section;
  for (const line of text.split('\n')) {
    if (!line.trim() || /^ *#/.test(line)) continue;
    let match;
    if ((match = line.match(/^(packages|engineStrict|pmOnFail|allowBuilds|patchedDependencies):(?: (.*))?$/))) {
      section = match[1]; if (Object.hasOwn(result, section)) fail(section, 'duplicate workspace field');
      result[section] = section === 'packages' ? [] : maps.has(section) ? {} : match[2];
      if ((section === 'packages' || maps.has(section)) && match[2]) fail(section, 'unsupported workspace structure');
    } else if (section === 'packages' && (match = line.match(/^  - '([^']+)'$/))) result.packages.push(match[1]);
    else if (maps.has(section) && (match = line.match(/^  (?:'([^']+)'|([\w-]+)): ([^\s]+)$/))) {
      const key = match[1] || match[2];
      if (Object.hasOwn(result[section], key)) fail(section, 'duplicate workspace reference');
      result[section][key] = match[3];
    } else fail(section || '/', 'unsupported workspace bytes');
  }
  if (!same(Object.keys(result).sort(), ['allowBuilds', 'engineStrict', 'packages', 'patchedDependencies', 'pmOnFail'])) fail('/', 'missing workspace field');
  if (!same(result.packages, ['frontend/apps/*', 'frontend/packages/*'])) fail('packages', 'unregistered membership');
  if (!['true', 'false'].includes(result.engineStrict) || !['error', 'warn'].includes(result.pmOnFail)) fail('/', 'unsupported pnpm execution contract');
  if (!same(result.patchedDependencies, { [PATCH_KEY]: PATCH })) fail('patchedDependencies', 'unregistered patch reference');
  if (Object.keys(result.allowBuilds).some(key => !['sharp', 'unrs-resolver', '@shopify/react-native-skia'].includes(key))
      || Object.values(result.allowBuilds).some(v => !['true', 'false'].includes(v))
      || (Object.hasOwn(result.allowBuilds, '@shopify/react-native-skia') && result.allowBuilds['@shopify/react-native-skia'] !== 'true')) fail('allowBuilds', 'unregistered build setting');
  return result;
}
// Validate pnpm's single-line scalar/flow values. Multiline YAML, references,
// tags and implicit nested block mappings are outside this bounded envelope.
function lockValue(text, fail) {
  let offset = 0;
  const reject = () => fail('/', 'unsupported lock value');
  const space = () => { while (text[offset] === ' ') offset++; };
  function quoted() {
    const start = offset, quote = text[offset++];
    while (offset < text.length) {
      const c = text[offset++];
      if (quote === '"' && c === '\\') { offset++; continue; }
      if (c !== quote) continue;
      if (quote === "'" && text[offset] === "'") { offset++; continue; }
      const token = text.slice(start, offset);
      if (quote === '"') { try { return JSON.parse(token); } catch { reject(); } }
      return token.slice(1, -1).replaceAll("''", "'");
    }
    reject();
  }
  function value(flow = false) {
    space();
    if (offset >= text.length) reject();
    const first = text[offset];
    if (first === '"' || first === "'") { quoted(); return; }
    if (first === '{' || first === '[') {
      offset++; space();
      const close = first === '{' ? '}' : ']', keys = new Set();
      if (text[offset] === close) { offset++; return; }
      while (offset < text.length) {
        if (first === '{') {
          let key;
          if (['"', "'"].includes(text[offset])) key = quoted();
          else {
            const match = text.slice(offset).match(/^[A-Za-z0-9_.-]+/);
            if (!match) reject();
            key = match[0]; offset += key.length;
          }
          space();
          if (text[offset++] !== ':' || keys.has(key)) reject();
          keys.add(key);
        }
        value(true); space();
        if (text[offset] === close) { offset++; return; }
        if (text[offset++] !== ',') reject();
        space();
      }
      reject();
    }
    const start = offset;
    while (offset < text.length && !(flow && /[,}\]]/.test(text[offset]))) offset++;
    const token = text.slice(start, offset).trim();
    if (!token || /^[,!&*|>@`%]|^[-?:](?:\s|$)/.test(token) || /[\[\]{}]|:(?:\s|$)|(?:^|\s)#/.test(token)) reject();
  }
  value(); space();
  if (offset !== text.length) reject();
}
function lockDocuments(text, fail) {
  const parts = text.split(/^---\r?\n/m);
  if (parts.length !== 3 || parts[0].trim()) fail('/', 'expected two lock documents');
  return parts.slice(1).map((document, index) => {
    const sections = new Set(), importers = [], stack = [];
    let section = null, previous = null, pendingImporter = null;
    const position = (indent, kind) => {
      if (indent % 2 || (!previous && indent !== 0) || (previous && indent > previous.indent && (!previous.block || indent !== previous.indent + 2))) fail('/', 'unsupported lock indentation');
      while (stack.length && stack.at(-1).indent > indent) stack.pop();
      if (!stack.length || stack.at(-1).indent !== indent) stack.push({ indent, kind, keys: new Set() });
      if (stack.at(-1).kind !== kind) fail('/', 'mixed lock mapping and sequence');
      return stack.at(-1);
    };
    for (let line of document.split('\n')) {
      // pnpm emits unquoted colon-bearing keys for these three approved file modules.
      // Normalize only their parser representation; frozen input bytes/digests are unchanged.
      if (/^  pinpop-(kakao-map|naver-map|share-ingestion|walking-route-permission)@file:frontend\/apps\/native\/modules\/pinpop-\1(?:\([A-Za-z0-9@._/+():-]+\))?:$/.test(line))
        line = "  '" + line.trim().slice(0, -1) + "':";
      if (!line.trim() || /^ *#/.test(line)) continue;
      // Accept current pnpm flow values, but never YAML tags/references or block scalars.
      if (/\t|(?:^|\s)[&*!][\w]|(?:^|:\s*)[|>](?:[+-]|$)|^\.\.\.|^%/.test(line)) fail('/', 'unsupported lock syntax');
      const list = line.match(/^( {6,})- (?:'[^']*'|[A-Za-z0-9@_./+-]+)$/);
      if (list && ['packages', 'snapshots'].includes(section)) {
        const indent = list[1].length; position(indent, 'list');
        previous = { indent, block: false }; continue;
      }
      const match = line.match(/^( *)(?:'((?:[^']|'')*)'|"([^"\\]*)"|([^ :][^:]*?)):(?: (.*))?$/);
      if (!match || match[1].length % 2) fail('/', 'unsupported lock structure');
      if (match[5]) lockValue(match[5], fail);
      const indent = match[1].length, key = match[2] || match[3] || match[4];
      if (pendingImporter !== null) {
        if (indent !== 4) fail(`importers/${pendingImporter}`, 'expected non-empty importer mapping');
        pendingImporter = null;
      }
      if (key === '<<' || (match[4] && (/^[,!&*|>@`%\[\]{}]|^[-?:](?:\s|$)/.test(key) || /:(?:\s|$)/.test(key)))) fail('/', 'unsupported lock key');
      const frame = position(indent, 'map');
      if (frame.keys.has(key)) fail(key, 'duplicate lock key');
      frame.keys.add(key);
      previous = { indent, block: !match[5] };
      if (indent === 0) {
        section = key; sections.add(key);
        if (!['lockfileVersion', 'importers', 'packages', 'snapshots', ...(index ? ['settings', 'patchedDependencies'] : [])].includes(key)) fail(key, 'unregistered lock section');
        if (key === 'lockfileVersion' && match[5] !== "'9.0'") fail(key, 'unsupported lock version');
        if (key !== 'lockfileVersion' && match[5]) fail(key, 'expected block section');
      }
      if (section === 'importers' && indent === 2) {
        const value = (match[5] || '').trim();
        if (value && value !== '{}') fail(`importers/${key}`, 'expected importer mapping');
        if (!value) pendingImporter = key;
        importers.push(key);
      }
    }
    if (pendingImporter !== null) fail(`importers/${pendingImporter}`, 'expected non-empty importer mapping');
    if (['lockfileVersion', 'importers', 'packages', 'snapshots'].some(key => !sections.has(key))) fail('/', 'required lock section missing');
    const expected = index ? ['.', 'frontend/apps/native', 'frontend/apps/web', 'frontend/packages/design-system', 'frontend/packages/shared'] : ['.'];
    if (!same(importers.sort(), expected.sort())) fail('importers', 'unregistered importer topology');
    return document;
  });
}
function turbo(value, fail) {
  if (!same(Object.keys(value).sort(), ['$schema', 'tasks']) || value.$schema !== 'https://turbo.build/schema.json' || !object(value.tasks)) fail('/', 'unregistered Turbo field/reference');
  if (!same(Object.keys(value.tasks).sort(), ['build', 'dev', 'format', 'format:check', 'lint', 'typecheck'])) fail('/tasks', 'unregistered task');
  for (const [name, task] of Object.entries(value.tasks)) {
    if (!object(task)) fail(`/tasks/${name}`, 'expected task object');
    for (const [key, v] of Object.entries(task)) {
      if (['cache', 'persistent', 'interruptible'].includes(key) && typeof v === 'boolean') continue;
      if (key === 'dependsOn' && Array.isArray(v) && v.every(x => typeof x === 'string' && /^(?:\^)?(?:dev|build|lint|typecheck|format|format:check)$/.test(x))) continue;
      if (key === 'outputs' && Array.isArray(v) && v.every(x => ['.next/**', 'dist/**'].includes(x))) continue;
      fail(`/tasks/${name}/${key}`, 'unregistered task setting/reference');
    }
  }
}
export function frozenImpact(root, paths, sources, base, latest = null) {
  const reader = snapshotReader(root), inputs = new Map(), contributions = {}, profiles = new Set(), infra = new Set(), applicationPaths = new Set(), errors = [];
  const read = (snapshot, path) => {
    const entry = reader(snapshot, path), bytes = entry.type === 'regular' ? entry.read() : null;
    const value = { type: entry.type, mode: entry.mode || null, hash: bytes ? createHash('sha256').update(bytes).digest('hex') : null };
    inputs.set(`${snapshot}\0${path}`, { snapshot, path, ...value });
    return { ...value, text: bytes ? decode(bytes) : null };
  };
  for (const path of paths) {
    if (!isInfra(path) && !workspaceInput(path) && !MY_HOME_ASSET_TOOL_PATHS.includes(path)) {
      // These registered source roots contribute applications after the classifier's infra/workspace precedence.
      if (['backend/', 'frontend/apps/web/', 'frontend/apps/native/', 'frontend/packages/shared/', 'frontend/packages/design-system/']
        .some(prefix => path.startsWith(prefix))) applicationPaths.add(path);
      continue;
    }
    const historicalPairs = sources.filter(source => source.paths.includes(path)).map(source => [source.before, source.after]);
    const pairs = latest === null ? historicalPairs : [...historicalPairs, ...historicalPairs.map(([, after]) => [after, latest])];
    const policy = new Set();
    try {
      if (!pairs.length) throw failure(path, base, '/', 'missing frozen representation');
      if (isInfra(path) || path === NAVER_CUTOVER_RUNBOOK || MY_HOME_ASSET_TOOL_PATHS.includes(path) || GOCD_CI_COMPATIBILITY_INPUTS.includes(path)) {
        const selected = latest === null ? infraContribution(path, pairs, read)
          : closureInfraContribution(path, historicalPairs, latest, read);
        selected.profiles.forEach(p => profiles.add(p)); selected.infra.forEach(id => infra.add(id));
        if (selected.profiles.length) applicationPaths.add(path);
        (selected.policy === 'full' ? POLICY_GROUPS : selected.policy).forEach(group => policy.add(group));
      } else for (const [before, after] of pairs) {
        const fail = (field, reason) => { throw failure(path, `${before}->${after}`, field, reason); };
        const a = read(before, path), b = read(after, path);
        if (isContainerSmokeBenchmarkPath(path)) {
          const creation = a.type === 'missing' && b.type === 'regular' && b.mode === '100644';
          const edit = a.type === 'regular' && a.mode === '100644' && b.type === 'regular' && b.mode === '100644';
          if (!creation && !edit) fail('/', 'benchmark document must be a regular 100644 creation or edit');
          continue;
        }
        if (path === CONTAINER_SMOKE_HELPER) {
          if (a.type !== 'regular' || b.type !== 'regular' || a.mode !== '100755' || b.mode !== '100755') {
            fail('/', 'Container Smoke helper must remain a regular 100755 edit');
          }
          selectPolicy([path]).groups.forEach(group => policy.add(group));
          continue;
        }
        if (path === DIRECT_ENV_EXAMPLE) {
          if (a.type !== 'regular' || b.type !== 'regular' || a.mode !== '100644' || b.mode !== '100644') {
            fail('/', 'Instagram direct environment example must remain a regular 100644 file');
          }
          if (directEnvRemainder(a.text, false, fail) !== directEnvRemainder(b.text, true, fail)) {
            fail('/', 'existing environment example content must remain unchanged');
          }
          if (a.text.endsWith(SHARED_LOCAL_ENV_BLOCK) && !b.text.endsWith(SHARED_LOCAL_ENV_BLOCK)) {
            fail('/', 'local shared example cannot revert to a historical block');
          }
          if (a.text.includes(DIRECT_DIAGNOSTICS_ENV_BLOCK) && !b.text.includes(DIRECT_DIAGNOSTICS_ENV_BLOCK)) {
            fail('/', 'existing private diagnostics example block must remain unchanged');
          }
          profiles.add('backend-v2'); applicationPaths.add(path); infra.add('static'); continue;
        }
        if (NAVER_ENV_EXAMPLES.has(path)) {
          if (a.type !== 'regular' || b.type !== 'regular' || a.mode !== '100644' || b.mode !== '100644') {
            fail('/', 'Naver environment examples must remain regular 100644 files');
          }
          if (naverEnvRemainder(a.text, false, fail) !== naverEnvRemainder(b.text, true, fail)) {
            fail('/', 'existing environment example content must remain unchanged');
          }
          infra.add('static'); continue;
        }
        if (RECOVERY_AUXILIARY.has(path)) {
          if (b.type !== 'regular' || !['missing', 'regular'].includes(a.type)
              || b.mode !== '100644' || (a.type === 'regular' && a.mode !== b.mode)) fail('/', 'unregistered recovery auxiliary mode');
          RECOVERY_AUXILIARY.get(path).forEach(profile => profiles.add(profile));
          applicationPaths.add(path); continue;
        }
        if (EXTRACTION_VERIFICATION_SCRIPTS.includes(path)) {
          if (a.type !== 'regular' || b.type !== 'regular' || a.mode !== '100755' || b.mode !== '100755') {
            fail('/mode', 'Extraction verification script must remain a regular 100755 edit');
          }
          profiles.add('native-v1');
          if (path === 'scripts/extraction-jobs/verify.sh') {
            profiles.add('backend-v2');
            profiles.add('shared-v1');
          }
          applicationPaths.add(path);
          continue;
        }
        if (path === NAVER_MODULE || path === KAKAO_MODULE || path === WALKING_ROUTE_PERMISSION_MODULE) {
          const manifest = path === NAVER_MODULE ? NAVER_MANIFEST : path === KAKAO_MODULE ? KAKAO_MANIFEST : WALKING_ROUTE_PERMISSION_MANIFEST;
          if (b.type !== 'regular' || b.mode !== '100644' || !same(parseJSON(b.text,fail),manifest) || !['missing','regular'].includes(a.type) || (a.type === 'regular' && (a.mode !== '100644' || !same(parseJSON(a.text,fail),manifest)))) fail('/', 'unregistered native module manifest');
          profiles.add('native-v1'); applicationPaths.add(path); continue;
        }
        if (a.type !== 'regular' || b.type !== 'regular') fail('/', 'required regular workspace input missing');
        if (a.mode !== b.mode) fail('/mode', 'unregistered workspace mode transition');
        let selected;
        if (path === PATCH) {
          for (const snapshot of [before, after]) {
            const reference = read(snapshot, 'pnpm-workspace.yaml');
            if (reference.type !== 'regular') fail('patchedDependencies', 'required regular workspace reference missing');
            workspace(reference.text, fail);
          }
          selected = { profiles: ['native-v1'], policy: [] };
        } else if (path === 'pnpm-workspace.yaml') {
          const av = workspace(a.text, fail), bv = workspace(b.text, fail);
          for (const snapshot of [before, after]) if (read(snapshot, PATCH).type !== 'regular') fail('patchedDependencies', 'required regular patch missing');
          selected = { profiles: FRONTEND, policy: ['engineStrict', 'pmOnFail'].some(k => !same(av[k], bv[k])) ? POLICY_GROUPS : [] };
        } else if (path === 'pnpm-lock.yaml') {
          const av = lockDocuments(a.text, fail), bv = lockDocuments(b.text, fail);
          selected = { profiles: FRONTEND, policy: av[0] !== bv[0] ? POLICY_GROUPS : [] };
        } else if (path === '.nvmrc') {
          // Closed registered Node range; new toolchains require a mapping update.
          if (![a.text, b.text].every(v => {
            const version = /^v?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)\n?$/.exec(v)?.slice(1).map(Number);
            return version?.every(Number.isSafeInteger) && version[0] === 22 && version[1] >= 13;
          })) fail('/', 'unsupported Node version; registered range is >=22.13.0 <23');
          selected = { profiles: FRONTEND, policy: POLICY_GROUPS };
        } else if (path === 'turbo.json') {
          turbo(parseJSON(a.text, fail), fail); turbo(parseJSON(b.text, fail), fail);
          selected = { profiles: FRONTEND, policy: [] };
        } else {
          const av = parseJSON(a.text, fail), bv = parseJSON(b.text, fail);
          if (path === 'package.json' && av.scripts?.['dev:compose:reset'] !== bv.scripts?.['dev:compose:reset']
              && (a.mode !== '100644' || b.mode !== '100644')) {
            fail('/mode', 'canonical reset requires regular 100644 manifests');
          }
          selected = manifestContribution(path, av, bv, fail, reader, pairs);
        }
        selected.profiles.forEach(p => profiles.add(p)); selected.policy.forEach(group => policy.add(group));
        (selected.infra || []).forEach(id => infra.add(id));
        if (selected.profiles.length) applicationPaths.add(path);
      }
      contributions[path] = POLICY_GROUPS.filter(group => policy.has(group));
    } catch (error) {
      contributions[path] = []; // Already diagnosed this path; never turn the error into success.
      errors.push(error.message.includes('verification mapping required:') ? error.message : failure(path, pairs.at(-1)?.[1] || base, '/', 'input read, UTF-8 or structure error').message);
    }
  }
  // Unknown ownership is never repaired by forceFull or another known path.
  try { selectPolicy(paths, { contributions }); } catch (error) { errors.push(error.message); }
  if (errors.length) throw new Error(canonical(errors).join('\n'));
  return { profiles: canonical([...profiles]), backendAggregate: profiles.has('backend-v2'), infra: canonical([...infra]), contributions, applicationPaths: canonical([...applicationPaths]),
    inputs: [...inputs.values()].sort((a, b) => `${a.snapshot}/${a.path}`.localeCompare(`${b.snapshot}/${b.path}`)) };
}
function prepare(args) {
  const [root, base, dir, requested] = args;
  const readLines = file => readFileSync(`${dir}/${file}`, 'utf8').trim().split('\n').filter(Boolean);
  const paths = readPolicyPaths(`${dir}/paths.nul`);
  const sources = [['committed', base, 'HEAD'], ['staged', 'HEAD', 'index'], ['unstaged', 'index', 'current'], ['untracked', 'absent', 'current']]
    .map(([name, before, after]) => ({ paths: readPolicyPaths(`${dir}/${name}.nul`), before, after }));
  const impact = frozenImpact(root, paths, sources, base);
  let profiles = canonical([...readLines('profiles'), ...impact.profiles]);
  if (profiles.includes('shared-v1')) profiles = profiles.filter(p => !['web-v1', 'native-v1'].includes(p));
  if (profiles.includes('shared-v2')) {
    if (exportEntries(snapshotReader(root), 'current') === null) throw failure('frontend/packages/shared/package.json', 'current', '/exports', 'invalid Shared exports');
    const sharedPlan = readFileSync(`${dir}/shared-plan`, 'utf8');
    writeFileSync(`${dir}/shared-plan`, sharedPlan.replace('exports=0', 'exports=1'));
  }
  const classifiedMode = readLines('classified-mode')[0];
  const runbookRuntime = paths.includes(NAVER_CUTOVER_RUNBOOK) && impact.infra.includes('runtime-tools');
  const mode = selectPolicy(paths, { contributions: impact.contributions }).kind === 'full' ? 'full'
    : runbookRuntime && classifiedMode === 'quick' ? 'scoped' : classifiedMode;
  const breadth = impact.backendAggregate ? 'aggregate' : profiles.length ? readLines('classified-breadth')[0] === 'aggregate' ? 'aggregate' : 'focused' : 'none';
  // Source surfaces remain lifecycle authority; consumers are not source edits.
  const consumerSurfaces = canonical([...readLines('surfaces'), ...profiles.map(profile => profile.split('-')[0])]);
  writeFileSync(`${dir}/consumer-surfaces`, consumerSurfaces.length ? consumerSurfaces.join('\n') + '\n' : '');
  writeFileSync(`${dir}/profiles`, profiles.length ? profiles.join('\n') + '\n' : '');
  writeFileSync(`${dir}/classified-mode`, mode + '\n'); writeFileSync(`${dir}/classified-breadth`, breadth + '\n');
  writeFileSync(`${dir}/impact.json`, JSON.stringify(impact) + '\n');
}
if (process.argv[1] && process.argv[1] !== '-' && realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try { if (process.argv.length !== 6) throw new Error('invalid private workspace arguments'); prepare(process.argv.slice(2)); }
  catch (error) { console.error(`error: ${error.message}`); process.exitCode = 1; }
}
