#!/usr/bin/env bash
set -Eeuo pipefail

# macOS Ruby/CocoaPods cannot decode non-ASCII paths under the Linux C.UTF-8 locale.
export LANG=en_US.UTF-8 LC_ALL=en_US.UTF-8

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)"
native_root="${repo_root}/frontend/apps/native"
temporary_root="$(mktemp -d "${TMPDIR:-/tmp}/pinpop-extraction-ios.XXXXXX")"
checkout_root="${temporary_root}/검증 # checkout"
copied_native="${checkout_root}/frontend/apps/native"
derived_data="${temporary_root}/DerivedData"
simulator_id=''
loopback_pid=''
tiktok_loopback_pid=''
notification_test_pid=''

ensure_simulator_booted() {
	# CoreSimulator can evict an otherwise healthy disposable device while a long
	# native build is running. Reassert the same task-owned device before every
	# simctl operation that requires a booted runtime instead of accepting a
	# transient Shutdown as a product failure.
	xcrun simctl boot "${simulator_id}" >/dev/null 2>&1 || true
	xcrun simctl bootstatus "${simulator_id}" -b
}

cleanup() {
	local result=$?
	if [[ -n "${tiktok_loopback_pid}" ]]; then
		kill "${tiktok_loopback_pid}" >/dev/null 2>&1 || true
		wait "${tiktok_loopback_pid}" 2>/dev/null || true
	fi
	if [[ -n "${loopback_pid}" ]]; then
		kill "${loopback_pid}" >/dev/null 2>&1 || true
		wait "${loopback_pid}" 2>/dev/null || true
	fi
	if [[ -n "${notification_test_pid}" ]]; then
		kill "${notification_test_pid}" >/dev/null 2>&1 || true
		wait "${notification_test_pid}" 2>/dev/null || true
	fi
	if [[ ${result} -ne 0 && "${PINPOP_IOS_KEEP_FAILED_ARTIFACTS:-0}" == 1 ]]; then
		printf 'verify-ios-simulator: retained temporaryRoot=%s simulatorId=%s\n' \
			"${temporary_root}" "${simulator_id}"
		printf 'verify-ios-simulator: cleanup=deferred-after-failure\n'
		exit "${result}"
	fi
	if [[ -n "${simulator_id}" ]]; then
		xcrun simctl shutdown "${simulator_id}" >/dev/null 2>&1 || true
		xcrun simctl delete "${simulator_id}" >/dev/null 2>&1 || true
	fi
	case "${temporary_root}" in
		"${TMPDIR:-/tmp}"/pinpop-extraction-ios.*) rm -rf -- "${temporary_root}" ;;
		*) printf 'verify-ios-simulator: unsafe cleanup path\n' >&2; result=1 ;;
	esac
	printf 'verify-ios-simulator: cleanup=%s\n' "$([[ ${result} -eq 0 ]] && printf complete || printf after-failure)"
	exit "${result}"
}
trap cleanup EXIT

[[ "$(uname -s)" == Darwin ]] || {
	printf 'verify-ios-simulator: macOS is required\n' >&2
	exit 1
}
for executable in xcrun xcodebuild pod rsync node openssl; do
	command -v "${executable}" >/dev/null || {
		printf 'verify-ios-simulator: missing required tool %s\n' "${executable}" >&2
		exit 1
	}
done
[[ -x "${native_root}/node_modules/.bin/expo" ]] || {
	printf 'verify-ios-simulator: frozen Native dependencies are required\n' >&2
	exit 1
}

if ! xcode_version="$(xcodebuild -version 2>/dev/null)"; then
	printf 'verify-ios-simulator: full Xcode is required (active developer directory: %s)\n' \
		"$(xcode-select -p 2>/dev/null || printf unavailable)" >&2
	exit 1
fi
if ! xcrun --find simctl >/dev/null 2>&1; then
	printf 'verify-ios-simulator: simctl is unavailable in the active Xcode toolchain\n' >&2
	exit 1
fi

printf 'verify-ios-simulator: xcode=%s\n' "$(printf '%s' "${xcode_version}" | tr '\n' ' ')"
runtime_id="$(xcrun simctl list runtimes --json | node -e '
const fs = require("node:fs");
const values = JSON.parse(fs.readFileSync(0, "utf8")).runtimes
  .filter((value) => value.isAvailable && value.platform === "iOS")
  .sort((a, b) => b.version.localeCompare(a.version, undefined, { numeric: true }));
if (values.length === 0) process.exit(1);
process.stdout.write(values[0].identifier);
')" || {
	printf 'verify-ios-simulator: no available iOS runtime\n' >&2
	exit 1
}
device_type="$(xcrun simctl list runtimes --json | node -e '
const fs = require("node:fs");
const runtime = JSON.parse(fs.readFileSync(0, "utf8")).runtimes
  .find((value) => value.identifier === process.argv[1]);
const device = runtime?.supportedDeviceTypes
  ?.find((value) => value.productFamily === "iPhone");
if (device === undefined) process.exit(1);
process.stdout.write(device.identifier);
' "${runtime_id}")" || {
	printf 'verify-ios-simulator: no iPhone simulator device type\n' >&2
	exit 1
}
printf 'verify-ios-simulator: runtime=%s deviceType=%s\n' "${runtime_id}" "${device_type}"

mkdir -p "${copied_native}" "${checkout_root}/frontend/packages"
rsync -a --delete --exclude /node_modules --exclude /ios --exclude /android \
	--exclude /.expo --exclude /.turbo --exclude '/.env' --exclude '/.env.*' \
	"${native_root}/" "${copied_native}/"
rsync -a --delete "${repo_root}/frontend/packages/shared/" \
	"${checkout_root}/frontend/packages/shared/"
rsync -a --delete "${repo_root}/frontend/packages/design-system/" \
	"${checkout_root}/frontend/packages/design-system/"
cp "${repo_root}/package.json" "${repo_root}/pnpm-workspace.yaml" "${repo_root}/pnpm-lock.yaml" "${checkout_root}/"
cp -cR "${repo_root}/node_modules" "${checkout_root}/node_modules"
rsync -a "${native_root}/node_modules/" "${copied_native}/node_modules/"

# Expo loads the root TS config itself. Node 22.13 also needs a resolver for
# the config's extensionless workspace imports. Restrict it to the isolated source.
cat > "${temporary_root}/expo-config-typescript.cjs" <<'JS'
const fs = require('node:fs');
const path = require('node:path');
const checkout = process.env.PINPOP_EXPO_VERIFICATION_CHECKOUT;
const ts = require(require.resolve('typescript', { paths: [path.join(checkout, 'frontend/apps/native')] }));
const fallback = require.extensions['.ts'] || require.extensions['.js'];
require.extensions['.ts'] = (module, file) => {
  if (!file.normalize('NFC').startsWith((path.join(checkout, 'frontend') + path.sep).normalize('NFC'))) return fallback(module, file);
  const compiled = ts.transpileModule(fs.readFileSync(file, 'utf8'), {
    fileName: file,
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, esModuleInterop: true },
  });
  module._compile(compiled.outputText, file);
};
JS
export PINPOP_EXPO_VERIFICATION_CHECKOUT="$(cd "${checkout_root}" && pwd -P)"
export NODE_OPTIONS="${NODE_OPTIONS:+${NODE_OPTIONS} }--require="${temporary_root}/expo-config-typescript.cjs""

common_environment=(
	NODE_ENV=development
	EXPO_NO_DOTENV=1
	EXPO_PUBLIC_PINPOP_API_BASE_URL=http://127.0.0.1:19094
	EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI=pinpop-dev://auth/kakao/callback
	EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN=http://127.0.0.1:19095
	PINPOP_IOS_BUNDLE_ID=com.pinpop.verification
	PINPOP_IOS_TEAM_ID=AAAAAAAAAA
	PINPOP_ANDROID_PACKAGE=com.pinpop.verification
	PINPOP_ANDROID_SHA256_CERT_FINGERPRINT=AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA:AA
)

(
	cd "${copied_native}"
	env "${common_environment[@]}" \
		EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED=0 \
		EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED=0 \
		EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED=0 \
		./node_modules/.bin/expo prebuild --clean --no-install --platform android
)
android_manifest="${copied_native}/android/app/src/main/AndroidManifest.xml"
[[ -f "${android_manifest}" ]] || {
	printf 'verify-ios-simulator: flag-off Android manifest was not generated\n' >&2
	exit 1
}
if rg -n 'android.intent.action.SEND(_MULTIPLE)?|expo-sharing-intent-filters|PinPopShareIngestion|expo.modules.notifications' \
		"${android_manifest}" "${copied_native}/android/app/src" >/dev/null; then
	printf 'verify-ios-simulator: flag-off Android build leaked share/push extraction capability\n' >&2
	exit 1
fi

(
	cd "${copied_native}"
	env "${common_environment[@]}" \
		EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED=1 \
		EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED=1 \
		EXPO_PUBLIC_PINPOP_PLACE_PROFILE=NAVER_V1 \
		EXPO_PUBLIC_PINPOP_NAVER_BOOKMARK_IMPORT_ENABLED=1 \
		./node_modules/.bin/expo prebuild --clean --no-install --platform android
)
[[ "$(rg -c 'android.intent.action.SEND"' "${android_manifest}")" == 1 ]] || {
	printf 'verify-ios-simulator: Android sharing requires one SEND filter\n' >&2
	exit 1
}

(
	cd "${copied_native}"
	env "${common_environment[@]}" \
		EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED=0 \
		EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED=0 \
		EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED=0 \
		./node_modules/.bin/expo prebuild --clean --no-install --platform ios
)
if [[ -e "${copied_native}/ios/PinPopShareIngestion" ]] \
		|| rg -n 'PinPopShareIngestion|aps-environment' "${copied_native}/ios" >/dev/null; then
	printf 'verify-ios-simulator: flag-off build leaked extraction extension capability\n' >&2
	exit 1
fi

(
	cd "${copied_native}"
	env "${common_environment[@]}" \
		EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED=1 \
		EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED=1 \
		EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED=1 \
		EXPO_PUBLIC_PINPOP_PLACE_PROFILE=NAVER_V1 \
		EXPO_PUBLIC_PINPOP_NAVER_BOOKMARK_IMPORT_ENABLED=1 \
		./node_modules/.bin/expo prebuild --clean --no-install --platform ios
)

extension_root="${copied_native}/ios/PinPopShareIngestion"
[[ -f "${extension_root}/ShareViewController.swift" ]] || {
	printf 'verify-ios-simulator: first-party share extension was not generated\n' >&2
	exit 1
}
projects=("${copied_native}/ios/"*.xcodeproj)
[[ "${#projects[@]}" == 1 && -d "${projects[0]}" ]] || {
	printf 'verify-ios-simulator: expected one generated Xcode project\n' >&2; exit 1;
}
project_name="$(basename "${projects[0]}" .xcodeproj)"
project_file="${projects[0]}/project.pbxproj"
host_entitlements="${copied_native}/ios/${project_name}/${project_name}.entitlements"
rg -F 'PRODUCT_BUNDLE_IDENTIFIER = "com.pinpop.verification.shareIngestion";' \
	"${project_file}" >/dev/null || {
	printf 'verify-ios-simulator: generated share extension bundle identifier has the wrong case\n' >&2
	exit 1
}
if rg -F 'PRODUCT_BUNDLE_IDENTIFIER = "com.pinpop.verification.ShareIngestion";' \
		"${project_file}" >/dev/null; then
	printf 'verify-ios-simulator: generated share extension retained the legacy bundle suffix\n' >&2
	exit 1
fi
rg -F 'APPLICATION_EXTENSION_API_ONLY = YES;' \
	"${project_file}" >/dev/null
rg -F '<key>com.apple.security.application-groups</key>' \
	"${extension_root}/PinPopShareIngestion.entitlements" >/dev/null
rg -F '<key>keychain-access-groups</key>' \
	"${extension_root}/PinPopShareIngestion.entitlements" >/dev/null
rg -F 'aps-environment' "${host_entitlements}" >/dev/null
host_private_group="$(/usr/libexec/PlistBuddy -c 'Print :keychain-access-groups:0' "${host_entitlements}")"
[[ "${host_private_group}" == '$(AppIdentifierPrefix)com.pinpop.verification' ]] || {
	printf 'verify-ios-simulator: host default Keychain group is not private\n' >&2; exit 1;
}
extension_groups="$(/usr/libexec/PlistBuddy -c 'Print :keychain-access-groups' "${extension_root}/PinPopShareIngestion.entitlements")"
[[ "${extension_groups}" != *$'com.pinpop.verification\n'* ]] || {
	printf 'verify-ios-simulator: extension received the private host Keychain group\n' >&2; exit 1;
}
if rg -n 'UIApplication|openURL|extensionContext.*open|React|Expo|Metro' \
	"${extension_root}" --glob '*.swift'; then
	printf 'verify-ios-simulator: generated extension contains host/bundler access\n' >&2
	exit 1
fi
rg -F '<key>NSAllowsLocalNetworking</key><true/>' \
	"${extension_root}/Info.plist" >/dev/null
rg -F '<key>PinPopNaverBookmarkImportEnabled</key><true/>' \
	"${extension_root}/Info.plist" >/dev/null
if rg -n 'PinPopShareHost|ShareHostUITests|test-accepted|ppig1_aaa' \
	"${project_file}" \
	"${extension_root}" >/dev/null; then
	printf 'verify-ios-simulator: test-only host or credential leaked into shipped targets\n' >&2
	exit 1
fi

(
	cd "${copied_native}/ios"
	pod install --verbose
)

simulator_id="$(xcrun simctl create \
	"PinPop Extraction Verification ${$}" "${device_type}" "${runtime_id}")"
ensure_simulator_booted

swift_package="${copied_native}/ios-uitests/SwiftPackage"
swift_sources="${swift_package}/Sources/PinPopShareExtensionContract"
rm -f -- "${swift_sources}/Placeholder.swift"
cp "${copied_native}/ios-share-extension/ShareContract.swift" \
	"${swift_sources}/ShareContract.swift"
cp "${copied_native}/ios-share-extension/ShareClient.swift" \
	"${swift_sources}/ShareClient.swift"
cp "${copied_native}/ios-share-extension/ShareVault.swift" \
	"${swift_sources}/ShareVault.swift"
cp "${copied_native}/ios-share-extension/ImportHandoffContract.swift" \
	"${swift_sources}/ImportHandoffContract.swift"
cp "${copied_native}/modules/pinpop-share-ingestion/ios/PinPopImportHandoffStore.swift" \
	"${swift_sources}/PinPopImportHandoffStore.swift"
cp "${copied_native}/modules/pinpop-share-ingestion/ios/PinPopMutationContract.swift" \
	"${swift_sources}/PinPopMutationContract.swift"
cp "${copied_native}/modules/pinpop-share-ingestion/ios/PinPopMutationJournalStore.swift" \
	"${swift_sources}/PinPopMutationJournalStore.swift"
PINPOP_POLICY_FIXTURE=1 node "${repo_root}/scripts/extraction-jobs/ios-loopback-server.cjs" \
	>"${temporary_root}/loopback.log" 2>&1 &
loopback_pid=$!
for attempt in 1 2 3 4 5 6 7 8 9 10; do
	if rg '^policy:' "${temporary_root}/loopback.log" >/dev/null 2>&1; then break; fi
	kill -0 "${loopback_pid}" >/dev/null 2>&1 || {
		printf 'verify-ios-simulator: loopback server failed to start\n' >&2
		exit 1
	}
	sleep 0.1
done
rg -F 'ready:19094' "${temporary_root}/loopback.log" >/dev/null || {
	printf 'verify-ios-simulator: loopback server readiness timed out\n' >&2
	exit 1
}
xcrun simctl spawn "${simulator_id}" launchctl setenv \
	PINPOP_SHARE_TEST_ORIGIN http://127.0.0.1:19094
policy_origins="$(sed -n 's/^policy://p' "${temporary_root}/loopback.log")"
[[ -n "${policy_origins}" ]]
xcrun simctl spawn "${simulator_id}" launchctl setenv PINPOP_POLICY_TEST_ORIGINS "${policy_origins}"

# Install only a short-lived synthetic TLS CA on the disposable simulator.
tls_root="${temporary_root}/tiktok-tls"
mkdir -m 0700 "${tls_root}"
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -sha256 -subj '/CN=PinPop Simulator Fixture CA' \
	-addext 'basicConstraints=critical,CA:TRUE' -addext 'keyUsage=critical,keyCertSign' \
	-keyout "${tls_root}/ca.key" -out "${tls_root}/ca.pem" 2>"${tls_root}/openssl.log"
openssl req -newkey rsa:2048 -nodes -sha256 -subj '/CN=127.0.0.1' \
	-keyout "${tls_root}/server.key" -out "${tls_root}/server.csr" 2>>"${tls_root}/openssl.log"
printf 'subjectAltName=IP:127.0.0.1\nextendedKeyUsage=serverAuth\nbasicConstraints=CA:FALSE\n' > "${tls_root}/server.ext"
openssl x509 -req -days 1 -sha256 -CA "${tls_root}/ca.pem" -CAkey "${tls_root}/ca.key" -CAcreateserial \
	-in "${tls_root}/server.csr" -out "${tls_root}/server.pem" -extfile "${tls_root}/server.ext" 2>>"${tls_root}/openssl.log"
xcrun simctl keychain "${simulator_id}" add-root-cert "${tls_root}/ca.pem"
PINPOP_SHARE_TEST_PORT=19103 PINPOP_TIKTOK_FIXTURE_CERT="${tls_root}/server.pem" PINPOP_TIKTOK_FIXTURE_KEY="${tls_root}/server.key" \
	node "${repo_root}/scripts/extraction-jobs/ios-loopback-server.cjs" >"${tls_root}/loopback.log" 2>&1 &
tiktok_loopback_pid=$!
for attempt in 1 2 3 4 5 6 7 8 9 10; do
	if rg -F 'ready:19103' "${tls_root}/loopback.log" >/dev/null 2>&1; then break; fi
	kill -0 "${tiktok_loopback_pid}" >/dev/null 2>&1 || exit 1
	sleep 0.1
done
rg -F 'ready:19103' "${tls_root}/loopback.log" >/dev/null
xcrun simctl spawn "${simulator_id}" launchctl setenv PINPOP_TIKTOK_TEST_ORIGIN https://127.0.0.1:19103
xcrun simctl spawn "${simulator_id}" launchctl setenv PINPOP_YOUTUBE_TEST_ORIGIN https://127.0.0.1:19103

(
	cd "${swift_package}"
	PINPOP_SHARE_TEST_ORIGIN=http://127.0.0.1:19094 xcodebuild \
		-quiet \
		-scheme PinPopShareExtensionContract \
		-destination "platform=iOS Simulator,id=${simulator_id}" \
		-derivedDataPath "${temporary_root}/SwiftTestDerivedData" \
		test
)

env "${common_environment[@]}" xcodebuild \
	-quiet \
	-workspace "${copied_native}/ios/${project_name}.xcworkspace" \
	-scheme "${project_name}" \
	-configuration Debug \
	-sdk iphonesimulator \
	-destination "platform=iOS Simulator,id=${simulator_id}" \
	-derivedDataPath "${derived_data}" \
	CODE_SIGN_IDENTITY=- \
	DEVELOPMENT_TEAM=AAAAAAAAAA \
	AppIdentifierPrefix=AAAAAAAAAA. \
	build

app_path="$(find "${derived_data}/Build/Products" -type d -name "${project_name}.app" -print -quit)"
[[ -n "${app_path}" ]] || {
	printf 'verify-ios-simulator: containing app product was not built\n' >&2
	exit 1
}
ensure_simulator_booted
xcrun simctl install "${simulator_id}" "${app_path}"
xcrun simctl terminate "${simulator_id}" com.pinpop.verification >/dev/null 2>&1 || true

xcodebuild \
	-quiet \
	-project "${copied_native}/ios-uitests/ShareHost/PinPopShareHost.xcodeproj" \
	-scheme PinPopShareHost \
	-configuration Debug \
	-destination "platform=iOS Simulator,id=${simulator_id}" \
	-derivedDataPath "${temporary_root}/ShareHostDerivedData" \
	CODE_SIGN_IDENTITY=- \
	DEVELOPMENT_TEAM=AAAAAAAAAA \
	AppIdentifierPrefix=AAAAAAAAAA. \
	-only-testing:ShareHostUITests/ShareHostUITests/testShareExtensionAcceptsAndReturnsWithoutLaunchingContainingApp \
	-only-testing:ShareHostUITests/ShareHostUITests/testNaverShareReturnsWithManualOpenInstructionsWithoutLaunchingApp \
	-only-testing:ShareHostUITests/ShareHostUITests/testNaverSharePromptsReshareWhenTheBindingIsUnknown \
	-parallel-testing-enabled NO \
	test
rg -n '^accepted:[0-9a-f-]{36}$' "${temporary_root}/loopback.log" >/dev/null || {
	printf 'verify-ios-simulator: share host did not produce a loopback acceptance receipt\n' >&2
	exit 1
}

run_notification_test() {
	local test_name="$1"
	local test_id="$2"
	local marker_phase="$3"
	local fixture="$4"
	local log_file="${temporary_root}/${test_id}.log"
	local data_container=''
	local marker=''

	xcodebuild \
		-quiet \
		-project "${copied_native}/ios-uitests/ShareHost/PinPopShareHost.xcodeproj" \
		-scheme PinPopShareHost \
		-configuration Debug \
		-destination "platform=iOS Simulator,id=${simulator_id}" \
		-derivedDataPath "${temporary_root}/ShareHostDerivedData" \
		CODE_SIGN_IDENTITY=- \
		DEVELOPMENT_TEAM=AAAAAAAAAA \
		AppIdentifierPrefix=AAAAAAAAAA. \
		-only-testing:"ShareHostUITests/ShareHostUITests/${test_name}" \
		test >"${log_file}" 2>&1 &
	notification_test_pid=$!

	for attempt in $(seq 1 240); do
		if ! kill -0 "${notification_test_pid}" >/dev/null 2>&1; then
			printf 'verify-ios-simulator: notification test exited before readiness: %s\n' \
				"${test_name}" >&2
			sed -n '1,240p' "${log_file}" >&2
			wait "${notification_test_pid}" || true
			notification_test_pid=''
			return 1
		fi
		data_container="$(xcrun simctl get_app_container "${simulator_id}" \
			com.pinpop.verification.ShareHost data 2>/dev/null || true)"
		marker="${data_container}/Documents/notification-${test_id}-${marker_phase}"
		if [[ -n "${data_container}" && -f "${marker}" ]]; then break; fi
		sleep 0.25
	done
	if [[ -z "${data_container}" || ! -f "${marker}" ]]; then
		printf 'verify-ios-simulator: notification readiness timed out: %s\n' \
			"${test_name}" >&2
		return 1
	fi
	if [[ "${test_id}" == cold-* ]]; then sleep 2; fi
	xcrun simctl push "${simulator_id}" com.pinpop.verification.ShareHost \
		"${copied_native}/ios-uitests/ShareHost/Fixtures/${fixture}"
	if ! wait "${notification_test_pid}"; then
		printf 'verify-ios-simulator: notification UI test failed: %s\n' "${test_name}" >&2
		sed -n '1,320p' "${log_file}" >&2
		notification_test_pid=''
		return 1
	fi
	notification_test_pid=''
}

run_notification_test testForegroundProcessingNotificationDelivery \
	foreground-processing armed processing.apns
run_notification_test testBackgroundReadyNotificationTap \
	background-ready background ready.apns
run_notification_test testColdProcessingNotificationTap \
	cold-processing background processing.apns

# The signed simulator share-host above owns OS integration. This separate
# unsigned product build proves the actual non-debug embedded local-demo bundle
# from a checkout containing Korean, spaces and '#', without using a live key.
demo_environment=(
	NODE_ENV=production EXPO_NO_DOTENV=1
	PINPOP_NATIVE_BUILD_TARGET=ios-local-demo EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO=1
	EXPO_PUBLIC_PINPOP_API_BASE_URL=https://api.pinpop.test
	EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI=pinpop-dev://auth/kakao/callback
	EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN=https://web.pinpop.test
	PINPOP_IOS_BUNDLE_ID=com.pinpop.verification PINPOP_IOS_TEAM_ID=AAAAAAAAAA
	EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED=1 EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED=1
	EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED=1
)
(
	cd "${copied_native}"
	env "${demo_environment[@]}" ./node_modules/.bin/expo prebuild --clean --no-install --platform ios
	node - "${project_file}" <<'NODE'
const fs = require('node:fs');
const assert = require('node:assert/strict');
const { localDemoBuildGuard } = require('./plugins/withIosLocalDemoBuild.cjs');
const project = fs.readFileSync(process.argv[2], 'utf8');
const scripts = [...project.matchAll(/shellScript = ("(?:\\.|[^"\\])*");/g)]
  .map((match) => JSON.parse(match[1])).filter((script) => script.includes('/scripts/react-native-xcode.sh'));
assert.equal(scripts.length, 1);
assert.ok(scripts[0].includes(localDemoBuildGuard), 'Final Expo phase lost its local-demo guard');
assert.ok(scripts[0].lastIndexOf('source ') < scripts[0].indexOf(localDemoBuildGuard));
NODE
	cd ios
	pod install --verbose
)
env "${demo_environment[@]}" xcodebuild -quiet \
	-workspace "${copied_native}/ios/${project_name}.xcworkspace" -scheme "${project_name}" \
	-configuration Release -sdk iphonesimulator \
	-destination "platform=iOS Simulator,id=${simulator_id}" \
	-derivedDataPath "${temporary_root}/LocalReleaseDerivedData" \
	CODE_SIGNING_ALLOWED=NO build
release_app="${temporary_root}/LocalReleaseDerivedData/Build/Products/Release-iphonesimulator/${project_name}.app"
release_bundle="${release_app}/main.jsbundle"
[[ -s "${release_bundle}" ]] || {
	printf 'verify-ios-simulator: local-demo Release did not embed its JS bundle\n' >&2; exit 1;
}
if rg -a -n -F -e '.expo/.virtual-metro-entry' -e 'http://localhost:8081' \
	-e 'http://127.0.0.1:8081' -e 'PINPOP_EMBEDDED_DEV_BUNDLE' "${release_bundle}"; then
	printf 'verify-ios-simulator: local-demo Release retained a development-server marker\n' >&2
	exit 1
fi
if rg -a -n -F -e 'PinPopShareHost' -e 'ShareHostUITests' -e 'ppig1_aaa' \
	-e 'notification-fixture' -e 'fixture-request' "${release_app}"; then
	printf 'verify-ios-simulator: local-demo Release contains a test-only host, credential or fixture marker\n' >&2
	exit 1
fi
printf 'verify-ios-simulator: local-demo Release embedded production bundle, excluded dev sockets/test fixtures and handled special checkout path PASS\n'

printf 'verify-ios-simulator: PASS (Android+iOS flag-off audit, clean iOS flag-on build, Swift XCTest, OS share-host XCUITest, simctl foreground/background/cold notification routing, loopback 202, containing app not launched)\n'
