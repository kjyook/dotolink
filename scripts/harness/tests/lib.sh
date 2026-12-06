#!/usr/bin/env bash

pass_case() {
  passed=$((passed + 1))
  echo "ok $passed - $1"
}

expect_pass() {
  local label="$1"
  shift
  local output="$TMP_DIR/case-$((passed + 1)).out"
  if "$@" >"$output" 2>&1; then
    pass_case "$label"
  else
    echo "not ok - $label" >&2
    sed -n '1,160p' "$output" >&2
    return 1
  fi
}

expect_fail() {
  local label="$1"
  local expected="$2"
  shift 2
  local output="$TMP_DIR/case-$((passed + 1)).out"
  if "$@" >"$output" 2>&1; then
    echo "not ok - $label (unexpected pass)" >&2
    return 1
  fi
  if [ -n "$expected" ] && ! grep -Fq "$expected" "$output"; then
    echo "not ok - $label (missing diagnostic: $expected)" >&2
    sed -n '1,160p' "$output" >&2
    return 1
  fi
  pass_case "$label"
}

expect_exit() {
  local label="$1"
  local expected_status="$2"
  shift 2
  local output="$TMP_DIR/case-$((passed + 1)).out"
  local actual_status=0
  "$@" >"$output" 2>&1 || actual_status=$?
  if [ "$actual_status" -ne "$expected_status" ]; then
    echo "not ok - $label (expected exit $expected_status, got $actual_status)" >&2
    sed -n '1,160p' "$output" >&2
    return 1
  fi
  pass_case "$label"
}

assert_text() {
  local expected="$1"
  local actual="$2"
  [ "$actual" = "$expected" ] || {
    echo "expected: [$expected]" >&2
    echo "actual:   [$actual]" >&2
    return 1
  }
}

assert_count() {
  local expected="$1"
  local pattern="$2"
  local file="$3"
  local actual
  actual="$(grep -Ec "$pattern" "$file" 2>/dev/null || true)"
  assert_text "$expected" "$actual"
}

assert_ordered_lines() {
  local file="$1"
  shift
  node - "$file" "$@" <<'JS'
const fs = require('fs');
const [file, ...expected] = process.argv.slice(2);
const lines = fs.readFileSync(file, 'utf8').split(/\r?\n/);
let cursor = -1;
for (const value of expected) {
  const next = lines.indexOf(value, cursor + 1);
  if (next < 0) {
    console.error(`missing ordered line after index ${cursor}: ${value}`);
    process.exit(1);
  }
  cursor = next;
}
JS
}

write_nul() {
  local output="$1"
  shift
  node - "$output" "$@" <<'JS'
const fs = require('fs');
const [output, ...paths] = process.argv.slice(2);
fs.writeFileSync(output, paths.length ? Buffer.from(`${paths.join('\0')}\0`) : Buffer.alloc(0));
JS
}

configure_fixture_git_identity() {
  local root="$1"
  git -C "$root" config --local user.name "PinPop Harness Test"
  git -C "$root" config --local user.email "harness-test@example.invalid"
  git -C "$root" config --local commit.gpgSign false
}

init_repo() {
  local root="$1"
  mkdir -p "$root"
  git -C "$root" init -q
  configure_fixture_git_identity "$root"
}

commit_all() {
  local root="$1"
  local message="$2"
  git -C "$root" add -A
  git -C "$root" commit -qm "$message"
}
