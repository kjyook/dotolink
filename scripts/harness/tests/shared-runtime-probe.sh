#!/usr/bin/env bash
# Standalone real-app evidence. Deliberately excluded from every policy group.
set -euo pipefail
[ "$#" -eq 0 ] || { echo "usage: $0" >&2; exit 2; }
PROBE_SOURCE="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd -P)"
cd "$PROBE_SOURCE"
[ -z "$(git status --porcelain --untracked-files=all)" ] || {
  echo "error: commit the candidate before the exact-HEAD Shared runtime probe" >&2
  exit 1
}
PROBE_REF="$(git rev-parse HEAD)"
PROBE_TEMP="$(mktemp -d "${TMPDIR:-/tmp}/pinpop-shared-runtime.XXXXXX")"
trap 'rm -rf "$PROBE_TEMP"' EXIT HUP INT TERM
PROBE_STARTED=$SECONDS
git clone -q --no-hardlinks "$PROBE_SOURCE" "$PROBE_TEMP/repo"
git -C "$PROBE_TEMP/repo" checkout -q --detach "$PROBE_REF"
cd "$PROBE_TEMP/repo"
unset PINPOP_ROOT_DIR
# pnpm startup auto-install is redundant with the single explicit frozen install.
export npm_config_verify_deps_before_run=false
printf 'Shared runtime source ref: %s\n' "$PROBE_REF"

positive() {
  local label="$1" started=$SECONDS
  shift
  if ! "$@" >"$PROBE_TEMP/$label.log" 2>&1; then
    cat "$PROBE_TEMP/$label.log"
    echo "FAIL: $label" >&2
    return 1
  fi
  printf 'PASS: %s (%ss)\n' "$label" "$((SECONDS - started))"
}

positive install pnpm install --frozen-lockfile --ignore-scripts
positive shared-typecheck pnpm --dir frontend/apps/web exec tsc --noEmit -p ../../packages/shared/tsconfig.json
positive shared-suite pnpm run map:shared:test
positive bare-exports node scripts/harness/select-shared-checks.mjs validate-exports

node --input-type=module - <<'JS'
import { readFileSync, writeFileSync } from 'node:fs';
import { snapshotReader, exportOnly } from './scripts/harness/select-shared-checks.mjs';
const path = 'frontend/packages/shared/package.json';
const original = readFileSync(path);
const manifest = JSON.parse(original);
manifest.scripts.typecheck = 'true';
writeFileSync(path, JSON.stringify(manifest));
try {
  if (exportOnly(snapshotReader(process.cwd()), 'HEAD', ['current'])) {
    throw new Error('non-export script mutation incorrectly qualified for focused selection');
  }
  console.log('PASS: non-export script mutation rejected');
} finally { writeFileSync(path, original); }
JS

printf 'export type HarnessProbeValue = string;\n' >frontend/packages/shared/src/__harness_probe__.ts
for app in web native; do
  cat >"frontend/apps/$app/src/__harness_probe__.ts" <<'TS'
import type { HarnessProbeValue } from '../../../packages/shared/src/__harness_probe__';
export const harnessProbeValue: HarnessProbeValue = 'pinpop-probe';
TS
  positive "$app-warm" env TURBO_FORCE=true pnpm run "$app:typecheck"
  positive "$app-cache" pnpm run "$app:typecheck"
  grep -q 'cache hit' "$PROBE_TEMP/$app-cache.log" || {
    cat "$PROBE_TEMP/$app-cache.log"
    echo "error: $app successful cache was not demonstrated" >&2
    exit 1
  }
done

# Only Shared changes after both consumers have a successful cache entry.
printf 'export type HarnessProbeValue = number;\n' >frontend/packages/shared/src/__harness_probe__.ts
for app in web native; do
  started=$SECONDS
  if TURBO_FORCE=true pnpm run "$app:typecheck" >"$PROBE_TEMP/$app-negative.log" 2>&1; then
    echo "error: $app failed to detect the Shared-only type error" >&2
    exit 1
  fi
  grep -q 'cache bypass, force executing' "$PROBE_TEMP/$app-negative.log"
  grep -Eq '__harness_probe__\.ts.*error TS2322: Type .string. is not assignable to type .number.' "$PROBE_TEMP/$app-negative.log" || {
    cat "$PROBE_TEMP/$app-negative.log"
    echo "error: $app failed for an unexpected reason" >&2
    exit 1
  }
  printf 'PASS: %s forced consumer detected intentional TS2322 (%ss)\n' "$app" "$((SECONDS - started))"
done
printf 'Shared runtime probe passed: ref=%s elapsed=%ss (separate from policy application-none)\n' \
  "$PROBE_REF" "$((SECONDS - PROBE_STARTED))"
