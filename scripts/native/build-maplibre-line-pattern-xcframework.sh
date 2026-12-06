#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
vendor_dir="$repo_root/frontend/apps/native/vendor/maplibre-native-line-pattern"
upstream_ref="29f90974f05991752f8c40354ed8adc73b116b52"

if [[ "${1:-}" == "--preflight" ]]; then
  preflight_only=1
  upstream_dir="${2:-}"
else
  preflight_only=0
  upstream_dir="${1:-}"
fi

if [[ -z "$upstream_dir" || ! -d "$upstream_dir/.git" && ! -f "$upstream_dir/.git" ]]; then
  echo "Usage: $0 [--preflight] <clean MapLibre Native ios-v6.26.0 checkout>" >&2
  exit 2
fi
upstream_dir="$(cd "$upstream_dir" && pwd)"

if [[ "$(git -C "$upstream_dir" rev-parse HEAD)" != "$upstream_ref" ]]; then
  echo "MapLibre upstream commit does not match $upstream_ref" >&2
  exit 1
fi
if [[ -n "$(git -C "$upstream_dir" status --porcelain --untracked-files=all)" ]]; then
  echo "MapLibre upstream checkout must be clean" >&2
  exit 1
fi
if [[ ! -f "$upstream_dir/vendor/maplibre-tile-spec/cpp/BUILD.bazel" ]]; then
  echo "Required upstream submodules are not initialized" >&2
  exit 1
fi

renderer_patch="$vendor_dir/renderer.patch"
compatibility_patch="$vendor_dir/xcode-compatibility.patch"
for patch in "$renderer_patch" "$compatibility_patch"; do
  [[ -s "$patch" ]] || { echo "Missing patch: $patch" >&2; exit 1; }
  git -C "$upstream_dir" apply --unidiff-zero --check "$patch"
done
[[ -s "$vendor_dir/line-pattern-fixtures.test.mjs" ]] || {
  echo "Missing renderer fixture tests" >&2
  exit 1
}
[[ -s "$vendor_dir/LICENSE.maplibre.md" ]] || {
  echo "Missing upstream license notice" >&2
  exit 1
}
if [[ "$preflight_only" == 1 ]]; then
  echo "W3 upstream and patch preflight passed"
  exit 0
fi

bazel_bin="${BAZEL:-bazel}"
node_bin="${NODE:-node}"
command -v "$bazel_bin" >/dev/null
command -v "$node_bin" >/dev/null
restore_upstream() {
  local original_status=$?
  local cleanup_failed=0
  trap - EXIT
  set +e
  for patch in "$compatibility_patch" "$renderer_patch"; do
    if git -C "$upstream_dir" apply --unidiff-zero --reverse --check "$patch" >/dev/null 2>&1; then
      git -C "$upstream_dir" apply --unidiff-zero --reverse "$patch" || cleanup_failed=1
    elif ! git -C "$upstream_dir" apply --unidiff-zero --check "$patch" >/dev/null 2>&1; then
      echo "Cannot restore upstream patch cleanly: $patch" >&2
      cleanup_failed=1
    fi
  done
  if [[ "$cleanup_failed" != 0 ]]; then
    exit 1
  fi
  exit "$original_status"
}
trap restore_upstream EXIT
git -C "$upstream_dir" apply --unidiff-zero "$renderer_patch"
git -C "$upstream_dir" apply --unidiff-zero "$compatibility_patch"

generated_header="$upstream_dir/include/mbgl/shaders/gl/line_pattern.hpp"
generated_source="$upstream_dir/src/mbgl/shaders/shader_source.cpp"
before_header="$(shasum -a 256 "$generated_header")"
before_source="$(shasum -a 256 "$generated_source")"
"$node_bin" "$upstream_dir/shaders/generate_shader_code.mjs"
[[ "$(shasum -a 256 "$generated_header")" == "$before_header" ]] || {
  echo "Generated GL line-pattern shader differs from renderer.patch" >&2
  exit 1
}
[[ "$(shasum -a 256 "$generated_source")" == "$before_source" ]] || {
  echo "Generated shader registry differs from renderer.patch" >&2
  exit 1
}
MAPLIBRE_UPSTREAM_DIR="$upstream_dir" "$node_bin" --test "$vendor_dir/line-pattern-fixtures.test.mjs"

bazel_startup=()
if [[ -n "${BAZEL_OUTPUT_USER_ROOT:-}" ]]; then
  bazel_startup=(--output_user_root="$BAZEL_OUTPUT_USER_ROOT")
fi
if [[ "${PINPOP_RUN_IOS_RENDER_TESTS:-0}" == 1 ]]; then
  simulator_device="${PINPOP_IOS_SIMULATOR_DEVICE:?Set PINPOP_IOS_SIMULATOR_DEVICE for focused iOS render tests}"
  simulator_version="${PINPOP_IOS_SIMULATOR_VERSION:?Set PINPOP_IOS_SIMULATOR_VERSION for focused iOS render tests}"
  render_log="$upstream_dir/bazel-testlogs/render-test/ios/RenderTest/test.log"
  run_ios_render_test() {
    local backend="$1"
    local test_define="$2"
    local expected_count="$3"
    local simulator_name="BAZEL_TEST_${simulator_device}_${simulator_version}"
    local simulator_udid
    simulator_udid="$(xcrun simctl list devices -j | "$node_bin" -e '
      const fs = require("node:fs");
      const devices = JSON.parse(fs.readFileSync(0, "utf8")).devices;
      for (const group of Object.values(devices)) {
        for (const device of group) {
          if (device.name === process.argv[1]) {
            process.stdout.write(device.udid);
            process.exit(0);
          }
        }
      }
    ' "$simulator_name")"
    if [[ -n "$simulator_udid" ]] &&
       xcrun simctl get_app_container "$simulator_udid" \
         com.firstnamelastname.maplibre.RenderTestApp app >/dev/null 2>&1; then
      xcrun simctl uninstall "$simulator_udid" \
        com.firstnamelastname.maplibre.RenderTestApp
    fi
    (
      cd "$upstream_dir"
      "$bazel_bin" "${bazel_startup[@]}" test -c opt --config=macos \
        "--//:renderer=$backend" "--copt=-D$test_define" \
        "--ios_simulator_device=$simulator_device" \
        "--ios_simulator_version=$simulator_version" \
        --nocache_test_results --test_output=errors //render-test/ios:RenderTest
    )
    "$node_bin" -e '
      const fs = require("node:fs");
      const output = fs.readFileSync(process.argv[1], "utf8");
      if (!output.includes(`${process.argv[2]} passed (100.0%)`)) {
        throw new Error(`Unexpected focused iOS render count in ${process.argv[1]}`);
      }
    ' "$render_log" "$expected_count"
  }
  for backend in drawable metal; do
    run_ios_render_test "$backend" PINPOP_FOCUSED_RENDER_TESTS 8
    run_ios_render_test "$backend" PINPOP_TEST_CROSSFADE_MIDPOINT 3
  done
fi
(
  cd "$upstream_dir"
  "$bazel_bin" "${bazel_startup[@]}" build -c opt --config=macos //platform/ios:MapLibre.dynamic
)
archive_source="$upstream_dir/bazel-bin/platform/ios/MapLibre.dynamic.xcframework.zip"
[[ -s "$archive_source" ]] || { echo "Bazel did not produce the XCFramework" >&2; exit 1; }
cp "$archive_source" "$vendor_dir/MapLibre.xcframework.zip"
chmod 0644 "$vendor_dir/MapLibre.xcframework.zip"
# rules_apple 4.x labels the device framework's nested plist as a simulator
# even though the outer XCFramework and the Mach-O slice both say iOS device.
# Correct only that metadata, keeping the Bazel-built binary untouched.
(
  archive="$vendor_dir/MapLibre.xcframework.zip"
  plist_entry="MapLibre.xcframework/ios-arm64/MapLibre.framework/Info.plist"
  temporary="$(mktemp -d "${TMPDIR:-/tmp}/pinpop-maplibre-plist.XXXXXX")"
  trap 'rm -rf "$temporary"' EXIT
  /usr/bin/unzip -qq "$archive" "$plist_entry" -d "$temporary"
  plist="$temporary/$plist_entry"
  platform="$(/usr/bin/plutil -extract DTPlatformName raw -o - "$plist")"
  if [[ "$platform" == iphonesimulator ]]; then
    sdk_version="$(/usr/bin/plutil -extract DTPlatformVersion raw -o - "$plist")"
    [[ "$sdk_version" =~ ^[0-9]+\.[0-9]+$ ]] || {
      echo "Unexpected device framework SDK version: $sdk_version" >&2
      exit 1
    }
    /usr/bin/plutil -replace CFBundleSupportedPlatforms -json '["iPhoneOS"]' "$plist"
    /usr/bin/plutil -replace DTPlatformName -string iphoneos "$plist"
    /usr/bin/plutil -replace DTSDKName -string "iphoneos$sdk_version" "$plist"
    touch -t 200001010000 "$plist"
    /usr/bin/zip -q -d "$archive" "$plist_entry"
    (cd "$temporary" && /usr/bin/zip -q -X "$archive" "$plist_entry")
  elif [[ "$platform" != iphoneos ]]; then
    echo "Unexpected device framework platform: $platform" >&2
    exit 1
  fi
)
"$node_bin" "$repo_root/scripts/native/verify-maplibre-line-pattern-xcframework.mjs" \
  --write-manifest --bazel "$bazel_bin"
"$node_bin" --test "$vendor_dir/artifact-negatives.test.mjs"
echo "W3 XCFramework and manifest rebuilt from $upstream_ref"
