#!/usr/bin/env bash
set -Eeuo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)"
cd "${repo_root}"

for variable in APNS_SIGNING_KEY APIFY_API_TOKEN MODEL_INFERENCE_GEMINI_API_KEY KAKAO_REST_API_KEY; do
	if [[ -n "${!variable:-}" ]]; then
		printf 'extraction-jobs:verify refuses credential-bearing environment: %s\n' \
			"${variable}" >&2
		exit 1
	fi
done
if [[ "${PINPOP_EXTRACTION_JOBS_LIVE_ALLOWED:-false}" != false ]]; then
	printf 'extraction-jobs:verify refuses live provider/APNs execution\n' >&2
	exit 1
fi

run() {
	printf 'extraction-jobs:verify %s\n' "$1"
	shift
	"$@"
}

run 'PostgreSQL V1-V11 and exact runtime ACL' \
	bash infra/postgresql/tests/native-async-extraction-v11.sh

run 'Backend state, proof, replay, APNs and runtime-isolation suites' \
	bash scripts/auth/run-with-non-loopback-network-deny.sh \
	bash -c 'cd backend && ./gradlew --no-daemon --init-script "$PINPOP_AUTH_NETWORK_DENY_INIT_SCRIPT" test \
		--tests "com.pinpop.extractionjob.*" \
		--tests "com.pinpop.auth.application.service.session.NativeDeliverySessionServiceTest" \
		--tests "com.pinpop.auth.application.service.login.LoginApplicationServiceTest" \
		--tests "com.pinpop.auth.bootstrap.login.AuthLoginSettingsTest" \
		--tests "com.pinpop.auth.bootstrap.login.AuthLoginCompositionTest" \
		--tests "com.pinpop.auth.infrastructure.kakao.login.JdkKakaoLoginAdapterTest" \
		--tests "com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV2ServiceTest" \
		--tests "com.pinpop.placeresolution.application.service.asyncselection.AsyncPlaceResultProjectionServiceTest" \
		--tests "com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheAdapterIntegrationTest" \
		--tests "com.pinpop.savedplacecard.bootstrap.persistence.CommittedV3SavedPlaceReplayTest" \
		--tests "com.pinpop.savedplacecard.bootstrap.persistence.CommittedV3SavedPlaceReplayDatabaseIntegrationTest" \
		--tests "com.pinpop.savedplacecard.bootstrap.persistence.TransactionalSavedPlaceCardBatchUseCaseTest" \
		--tests "com.pinpop.runtime.architecture.RuntimeArchitectureTest" \
		--tests "com.pinpop.runtime.isolation.*"'

[[ -x frontend/apps/native/node_modules/.bin/tsc ]] || {
	printf 'extraction-jobs:verify requires the frozen Native workspace install\n' >&2
	exit 1
}
[[ -x node_modules/.bin/vitest ]] || {
	printf 'extraction-jobs:verify requires the frozen root workspace install\n' >&2
	exit 1
}

run 'Shared type contract' \
	frontend/apps/native/node_modules/.bin/tsc --noEmit \
	-p frontend/packages/shared/tsconfig.json
run 'Native type contract' \
	frontend/apps/native/node_modules/.bin/tsc --noEmit \
	-p frontend/apps/native/tsconfig.json
run 'Swift extension and XCTest syntax contract' \
	xcrun swiftc -parse \
	frontend/apps/native/ios-share-extension/ShareContract.swift \
	frontend/apps/native/ios-share-extension/ShareVault.swift \
	frontend/apps/native/ios-share-extension/ShareClient.swift \
	frontend/apps/native/ios-share-extension/ShareViewController.swift \
	frontend/apps/native/ios-share-extension/ImportHandoffContract.swift \
	frontend/apps/native/ios-share-extension/ImportHandoffVault.swift \
	frontend/apps/native/ios-uitests/SwiftPackage/Tests/PinPopShareExtensionContractTests/ShareContractTests.swift \
	frontend/apps/native/modules/pinpop-share-ingestion/ios/PinPopMutationContract.swift \
	frontend/apps/native/modules/pinpop-share-ingestion/ios/PinPopShareIngestionModule.swift \
	frontend/apps/native/modules/pinpop-share-ingestion/ios/PinPopImportHandoffStore.swift \
	frontend/apps/native/ios-uitests/ShareHost/ShareHost/AppDelegate.swift \
	frontend/apps/native/ios-uitests/ShareHost/ShareHostUITests/ShareHostUITests.swift
run 'Shared and Native async extraction suites' \
	node_modules/.bin/vitest run --project shared --project native \
	frontend/packages/shared/src/extraction-job \
	frontend/packages/shared/src/saved-place-card-client \
	frontend/apps/native/src/features/extraction-jobs \
	frontend/apps/native/src/features/naver-bookmark-import \
	frontend/apps/native/src/features/auth/naver-bookmark-import-request.test.ts \
	frontend/apps/native/src/features/auth/import-owner-binding-store.test.ts \
	frontend/apps/native/src/features/auth/enrichment-intent-client.test.ts \
	frontend/apps/native/src/features/notifications \
	frontend/apps/native/src/features/auth/ios-local-demo.test.ts \
	frontend/apps/native/src/features/share-intent/share-keychain-config.test.ts \
	frontend/apps/native/src/features/place-candidate-selection \
	frontend/apps/native/src/features/share-intent/share-config.test.ts

if rg -n 'UIApplication|openURL|extensionContext.*open|React|Expo|Metro' \
	frontend/apps/native/ios-share-extension --glob '*.swift'; then
	printf 'extraction-jobs:verify: share extension contains a host/bundler dependency\n' >&2
	exit 1
fi
if rg -n 'jobId|ownerId|deviceToken|saveProof|candidate' \
	backend/src/main/java/com/pinpop/extractionjob/worker/push/ApnsHttp2Transport.java \
	| rg 'payload|body =' >/dev/null; then
	printf 'extraction-jobs:verify: APNs payload source contains private routing data\n' >&2
	exit 1
fi

printf 'extraction-jobs:verify PASS (synthetic/loopback only)\n'
