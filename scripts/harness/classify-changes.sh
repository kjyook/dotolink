#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -ne 5 ]; then
  echo "usage: $0 <nul-changed-paths-file> <surfaces-out> <profiles-out> <mode-out> <breadth-out>" >&2
  exit 2
fi

PATHS_FILE="$1"
SURFACES_OUT="$2"
PROFILES_OUT="$3"
MODE_OUT="$4"
BREADTH_OUT="$5"

[ -f "$PATHS_FILE" ] || {
  echo "error: changed paths file not found: $PATHS_FILE" >&2
  exit 1
}
command -v node >/dev/null 2>&1 || {
  echo "error: node is required for change classification" >&2
  exit 1
}

node --input-type=module - "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/select-shared-checks.mjs" "$PATHS_FILE" "$SURFACES_OUT" "$PROFILES_OUT" "$MODE_OUT" "$BREADTH_OUT" <<'JS'
import fs from 'node:fs';
import { pathToFileURL } from 'node:url';
const { sharedPathProfile, isInfra, isWorkspace } = await import(pathToFileURL(process.argv[2]));

const [pathsFile, surfacesOut, profilesOut, modeOut, breadthOut] = process.argv.slice(3);
const raw = fs.readFileSync(pathsFile);
if (raw.length > 0 && raw[raw.length - 1] !== 0) {
  console.error('error: changed paths input must be NUL terminated');
  process.exit(1);
}

const encodedPaths = [];
for (let start = 0, index = 0; index < raw.length; index += 1) {
  if (raw[index] !== 0) continue;
  const path = raw.subarray(start, index);
  if (path.length === 0) {
    console.error('error: changed paths input contains an invalid empty path');
    process.exit(1);
  }
  encodedPaths.push(path);
  start = index + 1;
}
const canonical = [...new Map(encodedPaths.map((path) => [path.toString('hex'), path])).values()].sort(Buffer.compare);
if (canonical.length !== encodedPaths.length
    || canonical.some((path, index) => !path.equals(encodedPaths[index]))) {
  console.error('error: changed paths input must be sorted and unique');
  process.exit(1);
}
const decoder = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });
let paths;
try {
  paths = encodedPaths.map((path) => decoder.decode(path));
} catch {
  console.error('error: changed paths input must contain valid UTF-8 paths');
  process.exit(1);
}

const surfaces = new Set();
const profiles = new Set();
let mode = 'quick';
let breadth = 'none';
let repositoryAggregate = false;

function widenBreadth(next) {
  const rank = { none: 0, focused: 1, aggregate: 2 };
  if (rank[next] > rank[breadth]) breadth = next;
}

function scoped(surface, profile) {
  surfaces.add(surface);
  if (profile && !repositoryAggregate) {
    profiles.add(profile);
    widenBreadth('focused');
  }
  if (mode === 'quick') mode = 'scoped';
}

function artifactScoped() {
  if (mode === 'quick') mode = 'scoped';
}

function full(surface = 'repository', applicationBreadth = 'none') {
  surfaces.add(surface);
  mode = 'full';
  widenBreadth(applicationBreadth);
  if (applicationBreadth === 'aggregate') {
    repositoryAggregate = true;
    profiles.clear();
  }
}

function backendAggregate() {
  surfaces.add('backend');
  if (!repositoryAggregate) profiles.add('backend-v2');
  if (mode === 'quick') mode = 'scoped';
  widenBreadth('aggregate');
}


for (const path of paths) {
  if (isInfra(path)) {
    scoped('infra');
    continue;
  }
  // Content eligibility is checked against every frozen source by the selector.
  if (path === 'frontend/packages/shared/package.json') {
    scoped('shared', 'shared-v2');
    continue;
  }
  if (isWorkspace(path)) {
    scoped('repository');
    continue;
  }
  if (path.startsWith('backend/')) {
    if (/^backend\/src\/test\/java\/com\/pinpop\/(?:[A-Za-z_$][A-Za-z0-9_$]*\/)*[A-Za-z_$][A-Za-z0-9_$]*\.java$/.test(path)) {
      scoped('backend', 'backend-v2');
    } else {
      backendAggregate();
    }
    continue;
  }
  if (path.startsWith('frontend/apps/web/')) {
    scoped('web', 'web-v1');
    continue;
  }
  if (path.startsWith('frontend/apps/native/')) {
    scoped('native', 'native-v1');
    continue;
  }
  if (path.startsWith('frontend/packages/shared/')) {
    scoped('shared', sharedPathProfile(path));
    continue;
  }
  if (path.startsWith('frontend/packages/design-system/')) {
    scoped('shared', 'shared-v1');
    continue;
  }
  if (path === 'docs/rules/surfaces/backend.md') { full('backend'); continue; }
  if (path === 'docs/rules/surfaces/web.md') { full('web'); continue; }
  if (path === 'docs/rules/surfaces/native.md') { full('native'); continue; }
  if (path === 'docs/rules/surfaces/shared.md') { full('shared'); continue; }
  if (path === 'docs/rules/surfaces/infra.md') { full('infra'); continue; }
  if (/^docs\/specs\/features\/[a-z0-9]+(?:-[a-z0-9]+)*\/(?:spec|review)\.md$/.test(path)
      || /^docs\/specs\/features\/[a-z0-9]+(?:-[a-z0-9]+)*\/work-items\/[a-z0-9]+(?:-[a-z0-9]+)*\.md$/.test(path)
      || /^docs\/executions\/[a-z0-9]+(?:-[a-z0-9]+)*\/[a-z0-9]+(?:-[a-z0-9]+)*\.md$/.test(path)) {
    artifactScoped();
    continue;
  }
  if (path === 'README.md' || path === 'LICENSE' || path.startsWith('LICENSE.')
      || path === 'CHANGELOG.md' || path.startsWith('docs/architecture/proposals/')) {
    continue;
  }
  if (path === 'AGENTS.md' || path === 'CLAUDE.md'
      || path.startsWith('.agents/') || path.startsWith('.claude/') || path.startsWith('.codex/')
      || path.startsWith('scripts/harness/') || path.startsWith('docs/harness/')
      || path.startsWith('docs/rules/') || path.startsWith('docs/decisions/')
      || path === 'docs/architecture/current-state.md'
      || path === 'docs/specs/README.md' || path.startsWith('docs/specs/templates/')
      || path === 'docs/executions/execution.template.md' || path === 'docs/executions/paid-work-pilot.template.md'
      || path === '.gitignore'
      || path === '.github/pull_request_template.md') {
    full('repository');
    continue;
  }
  scoped('repository');
}

if (profiles.has('shared-v1')) {
  profiles.delete('web-v1');
  profiles.delete('native-v1');
}

function writeLines(path, values) {
  const sorted = [...values].sort();
  fs.writeFileSync(path, sorted.length ? `${sorted.join('\n')}\n` : '');
}
writeLines(surfacesOut, surfaces);
writeLines(profilesOut, profiles);
fs.writeFileSync(modeOut, `${mode}\n`);
fs.writeFileSync(breadthOut, `${breadth}\n`);
JS
