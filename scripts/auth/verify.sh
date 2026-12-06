#!/usr/bin/env bash
set -Eeuo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)"
cd "$repo_root"

if [[ "${PINPOP_AUTH_LIVE_PROVIDER_ALLOWED:-false}" != "false" ]]; then
	echo 'auth:verify refuses live provider access' >&2
	exit 1
fi

run() {
  printf 'auth:verify %s\n' "$1"
  shift
  "$@"
}

run 'static contract and private-data scan' \
  bash scripts/auth/verify-static-contracts.sh

run 'Shared auth type contract' pnpm --filter @pinpop/shared run typecheck
run 'Shared auth hostile suite' pnpm exec vitest run --project shared \
  frontend/packages/shared/src/auth

run 'Backend auth, PostgreSQL, RabbitMQ and loopback-only provider suites under network deny' \
  bash scripts/auth/run-with-non-loopback-network-deny.sh \
  bash -c 'cd backend && ./gradlew --no-daemon --init-script "$PINPOP_AUTH_NETWORK_DENY_INIT_SCRIPT" test --tests "com.pinpop.auth.*"'

run 'Web lint' pnpm run web:lint
run 'Web typecheck' pnpm run web:typecheck
run 'Web production build' pnpm run web:build
run 'Web auth hostile unit suite' pnpm exec vitest run --project web \
  frontend/apps/web/src/features/auth
run 'Web auth actual-browser suite' bash -c \
  'cd frontend/apps/web && pnpm exec playwright test --config playwright.config.ts'

run 'Native auth type contract' pnpm run native:typecheck
run 'Native auth hostile suite' pnpm exec vitest run --project native \
  frontend/apps/native/src/features/auth
