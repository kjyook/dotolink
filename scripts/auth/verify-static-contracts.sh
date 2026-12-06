#!/usr/bin/env bash
set -Eeuo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)"
cd "$repo_root"

command -v rg >/dev/null

node <<'NODE'
const fs = require('node:fs');
const packageJson = JSON.parse(fs.readFileSync('package.json', 'utf8'));
const exact = {
  'dev:compose': 'bash scripts/infra/place-images/shared-local.sh dev-up',
  'dev:compose:down': 'bash scripts/infra/place-images/shared-local.sh down',
  'dev:compose:reset': 'bash scripts/infra/place-images/shared-local.sh reset && pnpm run dev:compose',
  'auth:verify': 'bash scripts/auth/verify.sh',
};
for (const [name, expected] of Object.entries(exact)) {
  if (packageJson.scripts?.[name] !== expected) {
    throw new Error(`root script drifted: ${name}`);
  }
}
NODE

test -f .github/workflows/auth-session.yml
test -f docs/runbooks/kakao-auth-session-operations.md
test -f scripts/auth/PinPopNonLoopbackHttpGuard.java
test -f scripts/auth/non-loopback-network-deny.init.gradle
test -x scripts/auth/run-with-non-loopback-network-deny.sh
grep -Fq 'playwright install --with-deps chromium' .github/workflows/auth-session.yml
grep -Fq 'PINPOP_AUTH_LIVE_PROVIDER_ALLOWED: "false"' .github/workflows/auth-session.yml
test "$(grep -Fc '      - "contracts/auth/v1/**"' .github/workflows/auth-session.yml)" = '2'
grep -Fq 'run-with-non-loopback-network-deny.sh' scripts/auth/verify.sh
grep -Fq -- '--init-script "$PINPOP_AUTH_NETWORK_DENY_INIT_SCRIPT"' scripts/auth/verify.sh
grep -Fq 'tasks.withType(org.gradle.api.tasks.testing.Test)' \
  scripts/auth/non-loopback-network-deny.init.gradle
grep -Fq 'PINPOP_AUTH_NETWORK_DENY_REQUIRED' \
  scripts/auth/non-loopback-network-deny.init.gradle
if grep -Fq 'JAVA_TOOL_OPTIONS=' scripts/auth/run-with-non-loopback-network-deny.sh; then
	echo 'network deny must not intercept Gradle wrapper or dependency bootstrap' >&2
	exit 1
fi
grep -Fq 'https://192.0.2.1/sentinel' scripts/auth/PinPopNonLoopbackHttpGuard.java
grep -Fq 'rabbitmq_detailed_queue_messages' docs/runbooks/kakao-auth-session-operations.md
grep -Fq 'rabbitmq_detailed_queue_head_message_timestamp' docs/runbooks/kakao-auth-session-operations.md
for rabbit_gauge in \
  pinpop.auth.unlink.rabbit.primary.depth \
  pinpop.auth.unlink.rabbit.primary.oldest-age-seconds \
  pinpop.auth.unlink.rabbit.retry-total.depth \
  pinpop.auth.unlink.rabbit.retry-total.oldest-age-seconds \
  pinpop.auth.unlink.rabbit.dlq.depth \
  pinpop.auth.unlink.rabbit.dlq.oldest-age-seconds; do
	grep -Fq "$rabbit_gauge" docs/runbooks/kakao-auth-session-operations.md
done

inventory='backend/src/test/resources/auth/operations/continuation-observations.tsv'
test "$(awk -F '\t' 'NR > 1 && $1 ~ /^non-active-/ && $2 != "-" { count++ } END { print count + 0 }' "$inventory")" = '4'
test "$(awk -F '\t' 'NR > 1 && $1 == "current-get" && $2 == "-" { count++ } END { print count + 0 }' "$inventory")" = '1'
if grep -Fq 'web|native' "$inventory"; then
  echo 'continuation observation inventory contains a channel shorthand' >&2
  exit 1
fi

for provider_test in \
  backend/src/test/java/com/pinpop/auth/infrastructure/kakao/login/JdkKakaoLoginAdapterTest.java \
  backend/src/test/java/com/pinpop/auth/infrastructure/kakao/account/JdkKakaoUnlinkAdapterTest.java; do
  grep -Fq '127.0.0.1' "$provider_test"
  if grep -Eq 'https://(kauth|kapi)\.kakao\.com' "$provider_test"; then
    echo "provider test is not loopback-only: $provider_test" >&2
    exit 1
  fi
done

if rg -n '\.proxy\s*\(' \
  backend/src/main/java/com/pinpop/auth/infrastructure/kakao/login \
  backend/src/main/java/com/pinpop/auth/infrastructure/kakao/account \
  backend/src/main/java/com/pinpop/auth/infrastructure/apple; then
	echo 'provider adapter bypasses the test-only default ProxySelector guard' >&2
	exit 1
fi

for apple_test in \
  backend/src/test/java/com/pinpop/auth/infrastructure/apple/login/JdkAppleLoginAdapterTest.java \
  backend/src/test/java/com/pinpop/auth/infrastructure/apple/login/AppleNativeLoginHttpIntegrationTest.java; do
  grep -Fq 'new InetSocketAddress("127.0.0.1", 0)' "$apple_test"
done
if rg -n 'Logger|System\.(out|err)|printStackTrace' \
  backend/src/main/java/com/pinpop/auth/infrastructure/apple \
  backend/src/main/java/com/pinpop/auth/application/service/login/AppleNativeLoginService.java \
  backend/src/main/java/com/pinpop/auth/application/service/session/AppleSessionGrantService.java \
  backend/src/main/java/com/pinpop/auth/bootstrap/login/AppleLoginSettings.java; then
  echo 'Apple authentication source introduced a raw log sink' >&2
  exit 1
fi

if rg -n 'Logger|System\.(out|err)|printStackTrace' \
  backend/src/main/java/com/pinpop/auth/infrastructure/observability \
  backend/src/main/java/com/pinpop/auth/bootstrap/operations; then
  echo 'auth operations source introduced a raw log sink' >&2
  exit 1
fi

bash scripts/harness/check-secrets.sh
