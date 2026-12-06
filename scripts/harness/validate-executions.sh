#!/usr/bin/env bash
set -euo pipefail

DOCUMENT_HELPER="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/document-projections.mjs"
ROOT_DIR="${PINPOP_ROOT_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
EXECUTION_ROOT="${PINPOP_EXECUTION_ROOT:-$ROOT_DIR/docs/executions}"
BASE_REF="${PINPOP_BASE_REF:-origin/develop}"
REQUIRE_MERGED_PATH=""
pilot_fields=()
pilot_headings=()
authority_headings=()
AUTHORITY_FEATURE_SLUG='place-enrichment-evaluation-authority-format'
RECORD_PATTERN='^docs/executions/[a-z0-9]+(-[a-z0-9]+)*/[a-z0-9]+(-[a-z0-9]+)*\.md$'
execution_headings=(
  "## Intent"
  "## Preconditions"
  "## Rollback Plan"
  "## Verification Plan"
  "## Secret Boundary"
  "## Result Summary"
  "## Verification Evidence"
  "## External-State Impact"
  "## Next Action"
)
cd "$ROOT_DIR"
DOCUMENT_INVENTORY="${PINPOP_SPEC_SELECTION_OUTPUT:+$PINPOP_SPEC_SELECTION_OUTPUT/inventory.json}"
selected_records=""
opaque_records=""
if [ -n "$DOCUMENT_INVENTORY" ]; then
  [ -f "$DOCUMENT_INVENTORY" ] || { echo "error: document inventory missing" >&2; exit 1; }
  selected_records="$(node -e 'const fs=require("fs"); process.stdout.write(fs.readFileSync(process.argv[1],"utf8").split("\0").filter(p=>p.startsWith("docs/executions/")).join("\n"))' "$PINPOP_CHANGED_PATHS_DATASET")"
  opaque_records="$(node -e 'const i=JSON.parse(require("fs").readFileSync(process.argv[1])); process.stdout.write(Object.keys(i.baseStatuses).filter(p=>["Executed","Failed","Cancelled"].includes(i.baseStatuses[p])).join("\n"))' "$DOCUMENT_INVENTORY")"
fi

if [ "${1:-}" = "--require-merged-pilot-approved" ]; then
  echo "error: paid pilot gate must use the Approved record's absolute Node path; see docs/executions/README.md" >&2
  exit 2
fi
if [ "${1:-}" = "--require-merged-approved" ]; then
  if [ "$#" -ne 2 ]; then
    echo "usage: $0 [--require-merged-approved docs/executions/<feature-slug>/<execution-id>.md]" >&2
    exit 2
  fi
  REQUIRE_MERGED_PATH="$2"
  DOCUMENT_INVENTORY=""
  BASE_REF="origin/develop"
elif [ "$#" -ne 0 ]; then
  echo "usage: $0 [--require-merged-approved docs/executions/<feature-slug>/<execution-id>.md]" >&2
  exit 2
fi

failed=0
TMP_ROOT="${TMPDIR:-/tmp}"
TMP_DIR="$(mktemp -d "$TMP_ROOT/pinpop-executions.XXXXXX")"
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

# Private, per-invocation projections. A pathname is not a snapshot: history
# validation overwrites temporary files. Compare bytes before every reuse.
DOCUMENT_CACHE="$(mktemp -d "${TMPDIR:-/tmp}/pinpop-document-projections.XXXXXX")"
: >"$DOCUMENT_CACHE/index"
: >"$DOCUMENT_CACHE/times"
document_projection_cleanup() {
  local status=$?
  if [ -e "$DOCUMENT_CACHE/failed" ]; then status=1; fi
  rm -rf "$DOCUMENT_CACHE"
  rm -rf "$TMP_DIR"
  exit "$status"
}
trap document_projection_cleanup EXIT

document_projection_error() {
  : >"$DOCUMENT_CACHE/failed"
  echo 'error: document projection failed' >&2
  return 1
}

document_projection_find() {
  local path directory
  while IFS= read -r -d '' path && IFS= read -r -d '' directory; do
    if [ "$path" = "$1" ] && cmp -s "$1" "$directory/source"; then
      printf '%s\n' "$directory"
      return 0
    fi
  done <"$DOCUMENT_CACHE/index"
  return 1
}

document_projection() {
  local directory attempt=0
  document_projection_find "$1" && return 0
  # Pipeline readers can miss simultaneously; serialize generation, not lookups.
  until mkdir "$DOCUMENT_CACHE/lock" 2>/dev/null; do
    attempt=$((attempt + 1))
    if [ "$attempt" -ge 100 ]; then document_projection_error; return 1; fi
    sleep 0.05
  done
  if directory="$(document_projection_find "$1")"; then
    rmdir "$DOCUMENT_CACHE/lock"
    printf '%s\n' "$directory"
    return 0
  fi
  directory="$(mktemp -d "$DOCUMENT_CACHE/snapshot.XXXXXX")" || { document_projection_error; return 1; }
  if ! node "$DOCUMENT_HELPER" "$1" "$directory" >"$directory/ack" \
    || ! cmp -s "$directory/ack" <(printf 'document-projection-v1\n') \
    || ! cmp -s "$1" "$directory/source" \
    || ! cat "$directory/times" >>"$DOCUMENT_CACHE/times" \
    || ! printf '%s\0%s\0' "$1" "$directory" >>"$DOCUMENT_CACHE/index"; then
    rmdir "$DOCUMENT_CACHE/lock"
    document_projection_error
    return 1
  fi
  rmdir "$DOCUMENT_CACHE/lock"
  printf '%s\n' "$directory"
}

document_projection_read() {
  local file="$1" kind="$2" key="${3:-}" directory name number status
  directory="$(document_projection "$file")" || return 1
  if [ "$kind" = headings ]; then
    cat "$directory/headings" || document_projection_error
    return
  fi
  [ -r "$directory/$kind.index" ] || { document_projection_error; return 1; }
  while IFS= read -r -d '' name && IFS= read -r -d '' number; do
    [ "$name" = "$key" ] || continue
    case "$number" in ''|*[!0-9]*) document_projection_error; return 1;; esac
    cat "$directory/$kind-$number" || { document_projection_error; return 1; }
    if [ "$kind" = payload ]; then
      status="$(cat "$directory/status-$number")" || { document_projection_error; return 1; }
      case "$status" in 0|2) return "$status";; *) document_projection_error; return 1;; esac
    fi
    return 0
  done <"$directory/$kind.index"
  if [ "$kind" = payload ]; then return 2; fi
  return 0
}

document_timestamp() {
  local value valid epoch
  while IFS= read -r -d '' value && IFS= read -r -d '' valid && IFS= read -r -d '' epoch; do
    if [ "$value" = "$1" ]; then
      printf '%s %s\n' "$valid" "$epoch"
      return 0
    fi
  done <"$DOCUMENT_CACHE/times"
  return 1
}
# End private document projections.

error() {
  echo "error: $*" >&2
  failed=1
}

path_has_hidden_index_flag() {
  local path="$1"
  local line tag
  while IFS= read -r line; do
    [ -n "$line" ] || continue
    tag="${line:0:1}"
    case "$tag" in
      S|[a-z]) return 0 ;;
    esac
  done < <(git ls-files -v -- "$path" 2>/dev/null || true)
  return 1
}

base_record_is_exact_in_all_sources() {
  local path="$1"
  ! path_has_hidden_index_flag "$path" \
    && git diff --quiet "$BASE_REF" HEAD -- "$path" \
    && git diff --cached --quiet "$BASE_REF" -- "$path" \
    && git diff --quiet "$BASE_REF" -- "$path" \
    && [ -z "$(git ls-files --others --exclude-standard -- "$path")" ]
}

changed_record_matches_worktree() {
  local path="$1"
  if path_has_hidden_index_flag "$path"; then
    return 1
  fi
  if ! git diff --quiet "$BASE_REF" HEAD -- "$path"; then
    git diff --cached --quiet HEAD -- "$path" \
      && git diff --quiet HEAD -- "$path" || return 1
  elif ! git diff --cached --quiet HEAD -- "$path" \
    && ! git diff --quiet -- "$path"; then
    return 1
  fi
  return 0
}

staged_record_matches_worktree() {
  local path="$1"
  if path_has_hidden_index_flag "$path"; then
    return 1
  fi
  if ! git diff --cached --quiet HEAD -- "$path" \
    && ! git diff --quiet -- "$path"; then
    return 1
  fi
  return 0
}

require_lf_only_record() {
  local file="$1"
  local label="$2"
  if LC_ALL=C grep -q $'\r' "$file"; then
    error "$label: execution records must use LF-only line endings"
    return 1
  fi
}

field_value() {
  document_projection_read "$1" field "$2"
}

section_content() {
  document_projection_read "$1" section "$2"
}

concrete_section_payload() {
  document_projection_read "$1" payload "$2"
}

duplicate_metadata_keys() {
  local file="$1"
  awk '
    /^## / { exit }
    {
      separator = index($0, ": ")
      if (separator > 0) {
        key = substr($0, 1, separator - 1)
        seen[key]++
        if (seen[key] == 2) print key
      }
    }
  ' "$file"
}

validate_metadata_shape() {
  local file="$1"
  local label="$2"
  local expected_keys actual_keys
  expected_keys="$(printf '%s\n' \
    "Status" "Feature slug" "Execution ID" "Spec ref" "Created at" "Target" \
    "Execution scope" "Execution command" "Command reviewed by" "Command reviewed at" \
    "Command review reference" "Execution approval" "Execution approved by" \
    "Execution approved at" "Execution approval reference" "Approval commit" \
    "Execution actor" "Started at" "Finished at" "Exit code" "Result" "Result reference")"
  if [ "$(field_value "$file" "Execution profile")" = "Paid work pilot" ]; then
    expected_keys="$(printf '%s\n' "$expected_keys" "Execution profile" "Work ID" "Work base ref" "Candidate ref")"
  fi
  actual_keys="$(awk '
    /^## / { exit }
    /^# Execution: / || /^[[:space:]]*$/ { next }
    {
      separator = index($0, ": ")
      if (separator > 0) print substr($0, 1, separator - 1)
      else print "__INVALID_METADATA_LINE__"
    }
  ' "$file")"
  if [ "$actual_keys" != "$expected_keys" ]; then
    error "$label: metadata keys must match the canonical set and order; continuation lines are not allowed"
  fi
  if ! sed -n '1p' "$file" | grep -Eq '^# Execution: [^[:space:]].*'; then
    error "$label: first line must be a non-empty Execution title"
  fi
}

markdown_heading_lines() {
  document_projection_read "$1" headings
}

validate_canonical_h2_set() {
  local file="$1"
  local label="$2"
  shift 2
  local expected actual
  expected="$(printf '%s\n' "$(sed -n '1p' "$file")" "$@")"
  actual="$(markdown_heading_lines "$file")"
  if [ "$actual" != "$expected" ]; then
    error "$label: headings must match the canonical set and order exactly once"
  fi
}

validate_evaluation_authority_block() {
  local file="$1" label="$2"
  if ! node - "$file" <<'JS'
const fs = require('fs');
const lines = fs.readFileSync(process.argv[2], 'utf8').split('\n');
const heading = '## Evaluation Authority';
const markers = [];
let fence = null;
for (const [index, line] of lines.entries()) {
  const marker = line.match(/^ {0,3}(`{3,}|~{3,})/);
  if (fence) {
    if (new RegExp(`^ {0,3}${fence.char}{${fence.width},}[ \\t]*$`).test(line)) fence = null;
    continue;
  }
  if (marker) { fence = {char: marker[1][0], width: marker[1].length}; continue; }
  if (line === heading) markers.push(index);
}
if (markers.length !== 1) process.exit(1);
const next = lines.findIndex((line, index) => index > markers[0] && /^##(?:[ \t]+|$)/.test(line));
if (next < 0 || lines[next] !== '## Result Summary') process.exit(1);
const section = lines.slice(markers[0] + 1, next);
while (section[0]?.trim() === '') section.shift();
while (section.at(-1)?.trim() === '') section.pop();
if (section.length < 3 || section[0] !== '```json' || section.at(-1) !== '```') process.exit(1);
try {
  const value = JSON.parse(section.slice(1, -1).join('\n'));
  if (value === null || typeof value !== 'object' || Array.isArray(value)) process.exit(1);
} catch (_) { process.exit(1); }
JS
  then
    error "$label: Evaluation Authority must be one complete JSON object fence"
  fi
}

trim_value() {
  printf '%s' "$1" | sed 's/^[[:space:]]*//;s/[[:space:]]*$//'
}

normalize_actor() {
  trim_value "$1" \
    | tr '[:upper:]' '[:lower:]' \
    | sed -E 's/[^[:alnum:]]+//g'
}

is_placeholder() {
  local normalized
  normalized="$(
    trim_value "$1" \
      | tr '[:upper:]' '[:lower:]' \
      | sed -E 's/^[^[:alnum:]]+//;s/[^[:alnum:]]+$//'
  )"
  case "$normalized" in
    ""|-|--|todo|todo:*|todo\ *|tbd|tbd:*|tbd\ *|n/a|n/a:*|n/a\ *|pending|pending:*|pending\ *) return 0 ;;
    *) return 1 ;;
  esac
}

contains_placeholder_token() {
  local tokens="${1:-TODO|TBD|Pending}"
  grep -Eqi "(^|[^[:alnum:]_])($tokens)([^[:alnum:]_]|$)"
}

contains_section_placeholder_token() {
  local token_outcome
  # Check the original bytes too: the unchanged payload extractor decodes
  # malformed UTF-8 with replacement before returning section content.
  # Accept only a successful Node run with an exact completed outcome. The
  # sentinel preserves trailing output bytes in command substitution.
  if ! token_outcome="$(
  node -e '
  const fs = require("node:fs");
  try {
    const decoder = new TextDecoder("utf-8", { fatal: true });
    decoder.decode(fs.readFileSync(process.argv[1]));
    const content = decoder.decode(fs.readFileSync(0));
    const token = /(?:^|[^\p{L}\p{N}_])(?:[Tt][Oo][Dd][Oo]|[Tt][Bb][Dd]|[Pp][Ee][Nn][Dd][Ii][Nn][Gg])(?![\p{L}\p{N}_])/u;
    process.stdout.write(token.test(content) ? "FOUND" : "CLEAN");
  } catch (_) {
    process.exitCode = 2;
  }
' "$1" && printf '.'
  )"; then
    return 2
  fi
  case "$token_outcome" in
    FOUND.) return 0 ;;
    CLEAN.) return 3 ;;
    *) return 2 ;;
  esac
}

has_leading_command_review_pending() {
  # Fixed ASCII whitespace/punctuation excludes underscore and non-ASCII bytes.
  local decoration=$'[\x09-\x0D\x20-\x2F\x3A-\x40\x5B-\x5E\x60\x7B-\x7E]'
  printf '%s' "$1" | LC_ALL=C grep -Eq \
    "^${decoration}*[Pp][Ee][Nn][Dd][Ii][Nn][Gg](${decoration}|$)"
}

is_iso_timestamp() {
  local value="$1" cached
  if cached="$(document_timestamp "$value")"; then
    [ "${cached%% *}" = 1 ]
    return
  fi
  node - "$value" <<'JS'
const value = process.argv[2];
const match = value.match(/^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.\d+)?(Z|[+-]\d{2}:\d{2})$/);
if (!match) process.exit(1);
const [, yearText, monthText, dayText, hourText, minuteText, secondText, zone] = match;
const year = Number(yearText);
const month = Number(monthText);
const day = Number(dayText);
const hour = Number(hourText);
const minute = Number(minuteText);
const second = Number(secondText);
const maxDay = month >= 1 && month <= 12 ? new Date(Date.UTC(year, month, 0)).getUTCDate() : 0;
if (year < 1000 || day < 1 || day > maxDay || hour > 23 || minute > 59 || second > 59) process.exit(1);
if (zone !== 'Z') {
  const [zoneHour, zoneMinute] = zone.slice(1).split(':').map(Number);
  if (zoneHour > 23 || zoneMinute > 59) process.exit(1);
}
if (Number.isNaN(Date.parse(value))) process.exit(1);
JS
}

timestamps_in_order() {
  local earlier="$1"
  local later="$2"
  local first second
  if first="$(document_timestamp "$earlier")" && second="$(document_timestamp "$later")"; then
    first="${first#* }"; second="${second#* }"
    [ "$first" != NaN ] && [ "$second" != NaN ] && [ "$first" -le "$second" ]
    return
  fi
  node - "$earlier" "$later" <<'JS'
const earlier = Date.parse(process.argv[2]);
const later = Date.parse(process.argv[3]);
if (Number.isNaN(earlier) || Number.isNaN(later) || earlier > later) process.exit(1);
JS
}

require_field_order() {
  local file="$1"
  local earlier_field="$2"
  local later_field="$3"
  if ! timestamps_in_order "$(field_value "$file" "$earlier_field")" "$(field_value "$file" "$later_field")"; then
    error "${file#$ROOT_DIR/}: $earlier_field must not be later than $later_field"
  fi
}

require_value_order() {
  local file="$1"
  local earlier_label="$2"
  local earlier="$3"
  local later_label="$4"
  local later="$5"
  if ! timestamps_in_order "$earlier" "$later"; then
    error "${file#$ROOT_DIR/}: $earlier_label must not be later than $later_label"
  fi
}

is_full_commit() {
  local value="$1"
  local resolved
  printf '%s' "$value" | grep -Eq '^[0-9a-f]{40}$' || return 1
  resolved="$(git rev-parse --verify "$value^{commit}" 2>/dev/null)" || return 1
  [ "$resolved" = "$value" ]
}

is_first_parent_commit() {
  local value="$1"
  local base_ref="$2"
  git rev-list --first-parent "$base_ref" | grep -Fx "$value" >/dev/null
}

require_concrete_field() {
  local file="$1"
  local field="$2"
  local value forbidden_tokens='TODO|TBD|Pending'
  value="$(field_value "$file" "$field")"
  # Review prose can describe Pending at review time; approval is checked separately.
  if [ "$field" = "Command review reference" ]; then
    forbidden_tokens='TODO|TBD'
  fi
  if [ "$value" != "$(trim_value "$value")" ] || is_placeholder "$value" \
    || { [ "$field" = "Command review reference" ] \
      && has_leading_command_review_pending "$value"; } \
    || contains_placeholder_token "$forbidden_tokens" <<<"$value" \
    || ! printf '%s' "$value" | grep -Eq '[[:alnum:]]'; then
    error "${file#$ROOT_DIR/}: $field must be concrete"
  fi
}

require_actor_id() {
  local file="$1"
  local field="$2"
  local value
  require_concrete_field "$file" "$field"
  value="$(field_value "$file" "$field")"
  if ! printf '%s' "$value" | grep -Eq '^[[:alnum:]][[:alnum:]_.@+-]*$'; then
    error "${file#$ROOT_DIR/}: $field must use a decoration-free stable actor ID"
  fi
}

require_execution_command() {
  local file="$1"
  local value
  require_concrete_field "$file" "Execution command"
  value="$(field_value "$file" "Execution command")"
  if grep -Eq '^[[:space:]]*#|[[:cntrl:]]' <<<"$value"; then
    error "${file#$ROOT_DIR/}: Execution command must be one executable, non-comment metadata line"
  fi
}

require_timestamp() {
  local file="$1"
  local field="$2"
  local value
  value="$(field_value "$file" "$field")"
  if ! is_iso_timestamp "$value"; then
    error "${file#$ROOT_DIR/}: $field must be a timezone-aware ISO 8601 timestamp"
  fi
}

require_concrete_section() {
  local file="$1"
  local heading="$2"
  local content content_line normalized_line
  local -a token_status
  # The JSON contract has its own strict schema validator. A numeric or
  # boolean JSON line is not a prose placeholder.
  if [ "$heading" = "## Pilot Contract" ]; then
    return
  fi
  if ! content="$(concrete_section_payload "$file" "$heading")"; then
    error "${file#$ROOT_DIR/}: $heading contains an invalid fenced block"
    return
  fi
  if ! grep -Eq '[[:alnum:]]' <<<"$content"; then
    error "${file#$ROOT_DIR/}: $heading must be concrete"
    return
  fi
  # Stream the payload before Bash can remove NUL word boundaries.
  if concrete_section_payload "$file" "$heading" | contains_section_placeholder_token "$file"; then
    error "${file#$ROOT_DIR/}: $heading contains TODO, TBD, or Pending placeholder text"
  else
    token_status=("${PIPESTATUS[@]}")
    if [ "${token_status[0]}" -ne 0 ] || [ "${token_status[1]}" -ne 3 ]; then
      error "${file#$ROOT_DIR/}: $heading placeholder token scan failed"
      return
    fi
  fi
  while IFS= read -r content_line; do
    normalized_line="$(
      printf '%s' "$content_line" \
        | sed -E 's/^[[:space:]-]+//;s/^\[[ xX]\][[:space:]]*//;s/[[:space:]]*$//'
    )"
    [ -n "$normalized_line" ] || continue
    if is_placeholder "$normalized_line"; then
      error "${file#$ROOT_DIR/}: $heading contains a placeholder-only entry"
    fi
  done <<EOF
$content
EOF
}

require_pending_execution_section() {
  local file="$1"
  local heading="$2"
  local content
  content="$(section_content "$file" "$heading" | awk 'NF { print }')"
  if [ "$content" != "Pending until execution." ]; then
    error "${file#$ROOT_DIR/}: Approved requires $heading to contain exactly: Pending until execution."
  fi
}

same_field() {
  local current="$1"
  local approved="$2"
  local field="$3"
  if [ "$(field_value "$current" "$field")" != "$(field_value "$approved" "$field")" ]; then
    error "${current#$ROOT_DIR/}: approved field changed after merge: $field"
  fi
}

same_section() {
  local current="$1"
  local approved="$2"
  local heading="$3"
  if ! cmp -s <(section_content "$current" "$heading") <(section_content "$approved" "$heading"); then
    error "${current#$ROOT_DIR/}: approved section changed after merge: $heading"
  fi
}

enforce_prepared_command_review_snapshot() {
  local current="$1"
  local prepared="$2"
  local status="$3"
  local relative_path="$4"
  local base_by base_at base_ref current_by current_at current_ref field heading
  base_by="$(field_value "$prepared" "Command reviewed by")"
  base_at="$(field_value "$prepared" "Command reviewed at")"
  base_ref="$(field_value "$prepared" "Command review reference")"

  if [ "$base_by" = "TODO" ] && [ "$base_at" = "TODO" ] && [ "$base_ref" = "TODO" ]; then
    return
  fi
  if [ "$base_by" = "TODO" ] || [ "$base_at" = "TODO" ] || [ "$base_ref" = "TODO" ]; then
    error "$relative_path: merged Prepared command review metadata must be all TODO or all populated"
    return
  fi

  current_by="$(field_value "$current" "Command reviewed by")"
  current_at="$(field_value "$current" "Command reviewed at")"
  current_ref="$(field_value "$current" "Command review reference")"
  if [ "$status" = "Prepared" ] \
    && [ "$current_by" = "TODO" ] && [ "$current_at" = "TODO" ] && [ "$current_ref" = "TODO" ]; then
    return
  fi

  for field in "Feature slug" "Execution ID" "Spec ref" "Created at" "Target" \
    "Execution scope" "Execution command" "Command reviewed by" "Command reviewed at" \
    "Command review reference" ${pilot_fields[@]+"${pilot_fields[@]}"}; do
    if [ "$(field_value "$current" "$field")" != "$(field_value "$prepared" "$field")" ]; then
      error "$relative_path: command-reviewed Prepared snapshot changed: $field; reset command review before changing reviewed content"
    fi
  done
  for heading in "## Intent" "## Preconditions" "## Rollback Plan" "## Verification Plan" "## Secret Boundary" ${authority_headings[@]+"${authority_headings[@]}"} ${pilot_headings[@]+"${pilot_headings[@]}"}; do
    if ! cmp -s <(section_content "$current" "$heading") <(section_content "$prepared" "$heading"); then
      error "$relative_path: command-reviewed Prepared snapshot changed: $heading; reset command review before changing reviewed content"
    fi
  done
}

enforce_command_review_history() {
  local current="$1"
  local status="$2"
  local relative_path="$3"
  local include_base="$4"
  local base_commit candidate_file snapshot_file snapshot_commit snapshot_commit_at commit candidate_status
  local reviewed_by reviewed_at review_reference current_by current_at current_reference

  if ! base_commit="$(git rev-parse --verify "$BASE_REF^{commit}" 2>/dev/null)"; then
    error "$relative_path: cannot resolve base ref for command-review history: $BASE_REF"
    return
  fi
  if ! is_first_parent_commit "$base_commit" HEAD; then
    error "$relative_path: $BASE_REF must be a first-parent ancestor of HEAD for command-review history"
    return
  fi

  candidate_file="$TMP_DIR/history-candidate-$(printf '%s' "$relative_path" | tr '/' '-')"
  snapshot_file="$TMP_DIR/history-reviewed-$(printf '%s' "$relative_path" | tr '/' '-')"
  snapshot_commit=""
  while IFS= read -r commit; do
    [ -n "$commit" ] || continue
    if ! git cat-file -e "$commit:$relative_path" 2>/dev/null; then
      continue
    fi
    git show "$commit:$relative_path" >"$candidate_file"
    if ! require_lf_only_record "$candidate_file" "$relative_path: historical Prepared snapshot"; then
      return
    fi
    candidate_status="$(field_value "$candidate_file" "Status")"
    [ "$candidate_status" = "Prepared" ] || continue

    reviewed_by="$(field_value "$candidate_file" "Command reviewed by")"
    reviewed_at="$(field_value "$candidate_file" "Command reviewed at")"
    review_reference="$(field_value "$candidate_file" "Command review reference")"
    if [ "$reviewed_by" = "TODO" ] && [ "$reviewed_at" = "TODO" ] && [ "$review_reference" = "TODO" ]; then
      snapshot_commit=""
      continue
    fi
    if [ "$reviewed_by" = "TODO" ] || [ "$reviewed_at" = "TODO" ] || [ "$review_reference" = "TODO" ]; then
      error "$relative_path: first-parent Prepared history contains partial command review metadata"
      snapshot_commit=""
      continue
    fi

    if [ -z "$snapshot_commit" ]; then
      cp "$candidate_file" "$snapshot_file"
      snapshot_commit="$commit"
    else
      enforce_prepared_command_review_snapshot "$candidate_file" "$snapshot_file" "Prepared" "$relative_path"
    fi
  done < <(
    if [ "$include_base" = "true" ]; then
      git rev-list --first-parent --reverse "$base_commit" -- "$relative_path"
    fi
    git rev-list --first-parent --reverse HEAD "^$base_commit" -- "$relative_path"
  )

  current_by="$(field_value "$current" "Command reviewed by")"
  current_at="$(field_value "$current" "Command reviewed at")"
  current_reference="$(field_value "$current" "Command review reference")"
  if [ "$status" = "Prepared" ]; then
    if [ "$current_by" = "TODO" ] && [ "$current_at" = "TODO" ] && [ "$current_reference" = "TODO" ]; then
      return
    fi
    if [ "$current_by" = "TODO" ] || [ "$current_at" = "TODO" ] || [ "$current_reference" = "TODO" ]; then
      return
    fi
    if [ -n "$snapshot_commit" ]; then
      enforce_prepared_command_review_snapshot "$current" "$snapshot_file" "Prepared" "$relative_path"
    fi
    return
  fi

  if [ -z "$snapshot_commit" ]; then
    error "$relative_path: $status requires a prior first-parent command-reviewed Prepared commit after the latest review reset"
    return
  fi

  enforce_prepared_command_review_snapshot "$current" "$snapshot_file" "$status" "$relative_path"
  reviewed_at="$(field_value "$snapshot_file" "Command reviewed at")"
  snapshot_commit_at="$(git show -s --format=%cI "$snapshot_commit")"
  require_value_order "$current" "Command reviewed at" "$reviewed_at" \
    "Prepared snapshot commit time" "$snapshot_commit_at"
  if [ "$status" = "Cancelled" ]; then
    require_value_order "$current" "Prepared snapshot commit time" "$snapshot_commit_at" \
      "Finished at" "$(field_value "$current" "Finished at")"
  else
    require_value_order "$current" "Prepared snapshot commit time" "$snapshot_commit_at" \
      "Execution approved at" "$(field_value "$current" "Execution approved at")"
  fi
}

validate_unapproved_pilot_cancellation() {
  local file="$1" base="$2" relative_path="$3" field heading
  if [ "$(field_value "$base" "Execution profile")" != "Paid work pilot" ] \
    || [ "$(field_value "$file" "Execution profile")" != "Paid work pilot" ]; then
    error "$relative_path: direct Prepared cancellation is limited to Paid work pilot"
    return
  fi
  if [ "$(field_value "$base" "Command reviewed by")" = "TODO" ] \
    || [ "$(field_value "$base" "Command reviewed at")" = "TODO" ] \
    || [ "$(field_value "$base" "Command review reference")" = "TODO" ]; then
    error "$relative_path: direct cancellation requires a merged command-reviewed Prepared snapshot"
    return
  fi
  enforce_command_review_history "$file" "Cancelled" "$relative_path" "true"
  enforce_prepared_command_review_snapshot "$file" "$base" "Cancelled" "$relative_path"
  for field in "Execution approved by" "Execution approved at" "Execution approval reference" "Approval commit" "Started at" "Exit code"; do
    [ "$(field_value "$file" "$field")" = "N/A" ] \
      || error "$relative_path: unapproved pilot cancellation requires $field: N/A"
  done
  [ "$(field_value "$file" "Execution approval")" = "Pending" ] \
    || error "$relative_path: unapproved pilot cancellation requires Execution approval: Pending"
  [ "$(field_value "$file" "Result")" = "Not run" ] \
    || error "$relative_path: unapproved pilot cancellation requires Result: Not run"
  require_actor_id "$file" "Execution actor"
  require_timestamp "$file" "Finished at"
  require_concrete_field "$file" "Result reference"
  for heading in "## Result Summary" "## Verification Evidence" "## External-State Impact" "## Next Action"; do
    require_concrete_section "$file" "$heading"
  done
}

validate_work_snapshot_set() {
  local source_ref="$1"
  local target_ref="$2"
  local slug="$3"
  local context="$4"
  local work_dir source_paths target_paths work_path source_blob target_blob status work_snapshot
  work_dir="docs/specs/features/$slug/work-items"
  source_paths="$TMP_DIR/work-source-$slug"
  target_paths="$TMP_DIR/work-target-$slug"
  work_snapshot="$TMP_DIR/work-status-snapshot"
  git ls-tree -r --name-only "$source_ref" -- "$work_dir" | sort >"$source_paths"
  git ls-tree -r --name-only "$target_ref" -- "$work_dir" | sort >"$target_paths"
  if [ ! -s "$source_paths" ] || ! cmp -s "$source_paths" "$target_paths"; then
    error "$context must contain the exact complete terminal work-item path set"
    return
  fi
  while IFS= read -r work_path; do
    [ -n "$work_path" ] || continue
    if ! printf '%s' "$work_path" | grep -Eq "^docs/specs/features/$slug/work-items/[a-z0-9]+(-[a-z0-9]+)*\\.md$"; then
      error "$context contains a non-canonical work-item path: $work_path"
      continue
    fi
    source_blob="$(git rev-parse "$source_ref:$work_path")"
    target_blob="$(git rev-parse "$target_ref:$work_path")"
    [ "$source_blob" = "$target_blob" ] \
      || error "$context changed a terminal work-item snapshot: $work_path"
    git show "$source_ref:$work_path" >"$work_snapshot"
    status="$(awk -F': ' '/^Status: / { print $2; exit }' "$work_snapshot")"
    case "$status" in
      Merged|Superseded) ;;
      *) error "$context work-item snapshot must be Merged or Superseded: $work_path" ;;
    esac
  done <"$source_paths"
}

validate_spec_reference() {
  local file="$1"
  local slug="$2"
  local spec_ref spec_path review_path ref_blob base_blob review_ref_blob review_base_blob
  local ref_status ref_class implementation_ref implementation_commit implementation_commit_at spec_snapshot review_snapshot spec_commit_at
  if [ "$(field_value "$file" "Execution profile")" = "Paid work pilot" ]; then
    node "$(dirname "${BASH_SOURCE[0]}")/paid-pilot-contract.mjs" reference "$ROOT_DIR" "${file#$ROOT_DIR/}" "$BASE_REF" \
      || error "${file#$ROOT_DIR/}: invalid paid pilot reference or approval history"
    return
  fi
  spec_ref="$(field_value "$file" "Spec ref")"
  spec_path="docs/specs/features/$slug/spec.md"

  if ! is_full_commit "$spec_ref"; then
    error "${file#$ROOT_DIR/}: Spec ref must be a full 40-character commit SHA"
    return
  fi
  if ! git merge-base --is-ancestor "$spec_ref" "$BASE_REF"; then
    error "${file#$ROOT_DIR/}: Spec ref must be merged into $BASE_REF"
    return
  fi
  if ! is_first_parent_commit "$spec_ref" "$BASE_REF"; then
    error "${file#$ROOT_DIR/}: Spec ref must be a first-parent mainline commit in $BASE_REF"
    return
  fi
  spec_commit_at="$(git show -s --format=%cI "$spec_ref")"
  require_value_order "$file" "Spec ref commit time" "$spec_commit_at" "Created at" "$(field_value "$file" "Created at")"
  if ! git cat-file -e "$spec_ref:$spec_path" 2>/dev/null; then
    error "${file#$ROOT_DIR/}: Spec ref does not contain $spec_path"
    return
  fi
  spec_snapshot="$TMP_DIR/spec-$slug-$spec_ref"
  review_snapshot="$TMP_DIR/review-$slug-$spec_ref"
  review_path="docs/specs/features/$slug/review.md"
  git show "$spec_ref:$spec_path" >"$spec_snapshot"
  ref_status="$(field_value "$spec_snapshot" "Status")"
  ref_class="$(field_value "$spec_snapshot" "Change class")"
  if [ "$ref_status" != "Reviewed" ] || [ "$ref_class" != "high-risk" ]; then
    error "${file#$ROOT_DIR/}: Spec ref must point to a Reviewed high-risk spec"
  fi
  if ! git cat-file -e "$BASE_REF:$spec_path" 2>/dev/null; then
    error "${file#$ROOT_DIR/}: referenced spec is absent from $BASE_REF"
    return
  fi
  ref_blob="$(git rev-parse "$spec_ref:$spec_path")"
  base_blob="$(git rev-parse "$BASE_REF:$spec_path")"
  if [ "$ref_blob" != "$base_blob" ]; then
    error "${file#$ROOT_DIR/}: $BASE_REF spec differs from the exact Spec ref"
  fi

  if [ "$(field_value "$spec_snapshot" "Approval")" != "Approved" ] \
    || [ "$(field_value "$spec_snapshot" "Review result")" != "Pass" ]; then
    error "${file#$ROOT_DIR/}: referenced spec must retain approved and passed review metadata"
  fi
  require_actor_id "$spec_snapshot" "Approved by"
  require_timestamp "$spec_snapshot" "Approved at"
  require_concrete_field "$spec_snapshot" "Approval reference"
  require_actor_id "$spec_snapshot" "Reviewed by"
  require_timestamp "$spec_snapshot" "Reviewed at"
  require_field_order "$spec_snapshot" "Approved at" "Reviewed at"
  require_value_order "$file" \
    "Referenced spec Reviewed at" "$(field_value "$spec_snapshot" "Reviewed at")" \
    "Spec ref commit time" "$spec_commit_at"
  if [ "$(normalize_actor "$(field_value "$spec_snapshot" "Approved by")")" \
    = "$(normalize_actor "$(field_value "$spec_snapshot" "Reviewed by")")" ]; then
    error "${file#$ROOT_DIR/}: referenced high-risk spec reviewer must differ from approver"
  fi
  implementation_ref="$(field_value "$spec_snapshot" "Implementation ref")"
  if ! printf '%s' "$implementation_ref" | grep -Eq '^[0-9a-f]{40}$' \
    || ! implementation_commit="$(git rev-parse --verify "$implementation_ref^{commit}" 2>/dev/null)" \
    || ! git merge-base --is-ancestor "$implementation_commit" "$spec_ref"; then
    error "${file#$ROOT_DIR/}: referenced spec requires an implementation commit ancestral to Spec ref"
  else
    implementation_commit_at="$(git show -s --format=%cI "$implementation_commit")"
    require_value_order "$file" "Referenced spec Approved at" "$(field_value "$spec_snapshot" "Approved at")" \
      "Implementation ref commit time" "$implementation_commit_at"
    require_value_order "$file" "Implementation ref commit time" "$implementation_commit_at" \
      "Referenced spec Reviewed at" "$(field_value "$spec_snapshot" "Reviewed at")"
  fi

  if ! git cat-file -e "$spec_ref:$review_path" 2>/dev/null \
    || ! git cat-file -e "$BASE_REF:$review_path" 2>/dev/null; then
    error "${file#$ROOT_DIR/}: referenced high-risk spec requires a merged review.md"
    return
  fi
  git show "$spec_ref:$review_path" >"$review_snapshot"
  review_ref_blob="$(git rev-parse "$spec_ref:$review_path")"
  review_base_blob="$(git rev-parse "$BASE_REF:$review_path")"
  if [ "$review_ref_blob" != "$review_base_blob" ] \
    || [ "$(field_value "$review_snapshot" "Status")" != "Complete" ] \
    || [ "$(field_value "$review_snapshot" "Result")" != "Pass" ] \
    || [ "$(field_value "$review_snapshot" "Feature slug" | tr -d '`')" != "$slug" ] \
    || [ "$(field_value "$review_snapshot" "Change class")" != "high-risk" ] \
    || [ "$(field_value "$review_snapshot" "Reviewed by")" != "$(field_value "$spec_snapshot" "Reviewed by")" ] \
    || [ "$(field_value "$review_snapshot" "Implementation ref")" != "$implementation_ref" ]; then
    error "${file#$ROOT_DIR/}: referenced review.md must be the exact merged completed review for the spec"
  fi
  validate_work_snapshot_set "$spec_ref" "$BASE_REF" "$slug" \
    "${file#$ROOT_DIR/}: referenced spec"
}

validate_approved_snapshot() {
  local file="$1"
  local status="$2"
  local relative_path="$3"
  local approval_commit approval_file base_file base_status approval_commit_at approval_mode base_mode
  local approval_spec_ref approval_slug approval_spec_path approval_review_path field heading

  approval_commit="$(field_value "$file" "Approval commit")"
  if ! is_full_commit "$approval_commit"; then
    error "$relative_path: terminal record requires a full Approval commit SHA"
    return
  fi
  if ! git merge-base --is-ancestor "$approval_commit" "$BASE_REF"; then
    error "$relative_path: Approval commit must be merged into $BASE_REF"
    return
  fi
  if ! is_first_parent_commit "$approval_commit" "$BASE_REF"; then
    error "$relative_path: Approval commit must be a first-parent mainline commit in $BASE_REF"
    return
  fi
  if ! git cat-file -e "$approval_commit:$relative_path" 2>/dev/null \
    || ! git cat-file -e "$BASE_REF:$relative_path" 2>/dev/null; then
    error "$relative_path: terminal validation requires the record in Approval commit and $BASE_REF; Approval commit must contain Approved"
    return
  fi

  approval_file="$TMP_DIR/approval-$(printf '%s' "$relative_path" | tr '/' '-')"
  base_file="$TMP_DIR/base-$(printf '%s' "$relative_path" | tr '/' '-')"
  git show "$approval_commit:$relative_path" >"$approval_file"
  git show "$BASE_REF:$relative_path" >"$base_file"
  if ! require_lf_only_record "$approval_file" "$relative_path: Approval commit snapshot" \
    || ! require_lf_only_record "$base_file" "$relative_path: base snapshot"; then
    return
  fi
  approval_mode="$(git ls-tree "$approval_commit" -- "$relative_path" | awk '{ print $1; exit }')"
  base_mode="$(git ls-tree "$BASE_REF" -- "$relative_path" | awk '{ print $1; exit }')"
  if [ "$approval_mode" != "100644" ] || [ "$base_mode" != "100644" ]; then
    error "$relative_path: Approved and base execution snapshots must be regular non-executable files"
  fi
  base_status="$(field_value "$base_file" "Status")"
  if [ "$(field_value "$approval_file" "Status")" != "Approved" ]; then
    error "$relative_path: Approval commit must contain Status: Approved"
    return
  fi
  approval_spec_ref="$(field_value "$approval_file" "Spec ref")"
  approval_slug="$(field_value "$approval_file" "Feature slug" | tr -d '`')"
  approval_spec_path="docs/specs/features/$approval_slug/spec.md"
  approval_review_path="docs/specs/features/$approval_slug/review.md"
  if [ "$(field_value "$file" "Execution profile")" = "Paid work pilot" ]; then
    validate_spec_reference "$file" "$approval_slug"
  elif ! is_first_parent_commit "$approval_spec_ref" "$approval_commit"; then
    error "$relative_path: Spec ref must be a first-parent ancestor of Approval commit"
  elif ! git cat-file -e "$approval_commit:$approval_spec_path" 2>/dev/null \
    || ! git cat-file -e "$approval_commit:$approval_review_path" 2>/dev/null \
    || [ "$(git rev-parse "$approval_commit:$approval_spec_path")" != "$(git rev-parse "$approval_spec_ref:$approval_spec_path")" ] \
    || [ "$(git rev-parse "$approval_commit:$approval_review_path")" != "$(git rev-parse "$approval_spec_ref:$approval_review_path")" ]; then
    error "$relative_path: Approval commit must contain the exact Spec ref spec and review snapshots"
  fi
  if [ "$(field_value "$file" "Execution profile")" != "Paid work pilot" ]; then
    validate_work_snapshot_set "$approval_spec_ref" "$approval_commit" "$approval_slug" \
      "$relative_path: Approval commit"
  fi
  case "$base_status" in
    Approved)
      if ! cmp -s "$approval_file" "$base_file"; then
        error "$relative_path: Approval commit snapshot must exactly match the Approved record in $BASE_REF"
      fi
      ;;
    "$status") ;;
    *)
      error "$relative_path: $BASE_REF must contain the Approved source state or the same terminal state"
      return
      ;;
  esac

  for field in \
    "Feature slug" "Execution ID" "Spec ref" "Created at" "Target" \
    "Execution scope" "Execution command" "Command reviewed by" \
    "Command reviewed at" "Command review reference" "Execution approval" \
    "Execution approved by" "Execution approved at" "Execution approval reference" ${pilot_fields[@]+"${pilot_fields[@]}"}; do
    same_field "$file" "$approval_file" "$field"
  done
  for heading in "## Intent" "## Preconditions" "## Rollback Plan" "## Verification Plan" "## Secret Boundary" ${authority_headings[@]+"${authority_headings[@]}"} ${pilot_headings[@]+"${pilot_headings[@]}"}; do
    same_section "$file" "$approval_file" "$heading"
  done

  approval_commit_at="$(git show -s --format=%cI "$approval_commit")"
  require_value_order "$file" "Execution approved at" "$(field_value "$file" "Execution approved at")" "Approval commit time" "$approval_commit_at"

  case "$status" in
    Executed)
      if [ "$(field_value "$file" "Result")" != "Pass" ] || [ "$(field_value "$file" "Exit code")" != "0" ]; then
        error "$relative_path: Executed requires Result: Pass and Exit code: 0"
      fi
      require_actor_id "$file" "Execution actor"
      require_timestamp "$file" "Started at"
      require_timestamp "$file" "Finished at"
      require_value_order "$file" "Approval commit time" "$approval_commit_at" "Started at" "$(field_value "$file" "Started at")"
      require_field_order "$file" "Started at" "Finished at"
      ;;
    Failed)
      if [ "$(field_value "$file" "Result")" != "Fail" ] \
        || ! printf '%s' "$(field_value "$file" "Exit code")" | grep -Eq '^([0-9]+|Unknown)$'; then
        error "$relative_path: Failed requires Result: Fail and a numeric Exit code or Unknown"
      fi
      require_actor_id "$file" "Execution actor"
      require_timestamp "$file" "Started at"
      require_timestamp "$file" "Finished at"
      require_value_order "$file" "Approval commit time" "$approval_commit_at" "Started at" "$(field_value "$file" "Started at")"
      require_field_order "$file" "Started at" "Finished at"
      ;;
    Cancelled)
      if [ "$(field_value "$file" "Result")" != "Not run" ] \
        || [ "$(field_value "$file" "Started at")" != "N/A" ] \
        || [ "$(field_value "$file" "Exit code")" != "N/A" ]; then
        error "$relative_path: Cancelled requires Result: Not run, Started at: N/A, and Exit code: N/A"
      fi
      require_actor_id "$file" "Execution actor"
      require_timestamp "$file" "Finished at"
      require_value_order "$file" "Approval commit time" "$approval_commit_at" "Finished at" "$(field_value "$file" "Finished at")"
      ;;
  esac
  require_concrete_field "$file" "Result reference"
  for heading in "## Result Summary" "## Verification Evidence" "## External-State Impact" "## Next Action"; do
    require_concrete_section "$file" "$heading"
  done
}

for command_name in git node cmp; do
  if ! command -v "$command_name" >/dev/null 2>&1; then
    echo "error: $command_name is required for execution validation" >&2
    exit 1
  fi
done
if ! git rev-parse --verify --quiet "$BASE_REF^{commit}" >/dev/null; then
  echo "error: base ref not found: $BASE_REF" >&2
  exit 1
fi
for required_file in "$EXECUTION_ROOT/README.md" "$EXECUTION_ROOT/execution.template.md"; do
  if [ ! -f "$required_file" ] || [ -L "$required_file" ] || [ -x "$required_file" ]; then
    error "required execution harness file not found: ${required_file#$ROOT_DIR/}"
  fi
done
if [ -L "$EXECUTION_ROOT" ]; then
  error "execution harness directory must not be a symbolic link: ${EXECUTION_ROOT#$ROOT_DIR/}"
fi

execution_template="$EXECUTION_ROOT/execution.template.md"
if [ -f "$execution_template" ] && [ ! -L "$execution_template" ]; then
  execution_template_relative="${execution_template#$ROOT_DIR/}"
  if ! staged_record_matches_worktree "$execution_template_relative" \
    || ! changed_record_matches_worktree "$execution_template_relative"; then
    error "docs/executions/execution.template.md: committed or staged semantic control must match its current source representation"
  fi
  validate_metadata_shape "$execution_template" "docs/executions/execution.template.md"
  validate_canonical_h2_set "$execution_template" "docs/executions/execution.template.md" "${execution_headings[@]}"
  template_duplicate_keys="$(duplicate_metadata_keys "$execution_template")"
  [ -z "$template_duplicate_keys" ] || error "docs/executions/execution.template.md: duplicate metadata keys: $template_duplicate_keys"
  [ "$(field_value "$execution_template" "Status")" = "Prepared" ] \
    || error "docs/executions/execution.template.md: Status must be Prepared"
  for field in \
    "Status" "Feature slug" "Execution ID" "Spec ref" "Created at" "Target" \
    "Execution scope" "Execution command" "Command reviewed by" "Command reviewed at" \
    "Command review reference" "Execution approval" "Execution approved by" \
    "Execution approved at" "Execution approval reference" "Approval commit" \
    "Execution actor" "Started at" "Finished at" "Exit code" "Result" "Result reference"; do
    [ -n "$(field_value "$execution_template" "$field")" ] \
      || error "docs/executions/execution.template.md: missing metadata field: $field"
  done
fi

case "$EXECUTION_ROOT" in
  "$ROOT_DIR"/*) execution_relative_root="${EXECUTION_ROOT#$ROOT_DIR/}" ;;
  *)
    error "execution harness directory must remain inside the repository root: $EXECUTION_ROOT"
    execution_relative_root=""
    ;;
esac
if [ -z "$DOCUMENT_INVENTORY" ]; then
if [ -n "$execution_relative_root" ]; then
  while IFS= read -r -d '' execution_source_path; do
    case "$execution_source_path" in
      docs/executions/README.md|docs/executions/execution.template.md|docs/executions/paid-work-pilot.template.md)
        if ! staged_record_matches_worktree "$execution_source_path" \
          || ! changed_record_matches_worktree "$execution_source_path"; then
          error "$execution_source_path: committed or staged execution control must match its current source representation"
        fi
        ;;
      *)
        if printf '%s' "$execution_source_path" | grep -Eq "$RECORD_PATTERN"; then
          if ! staged_record_matches_worktree "$execution_source_path" \
            || ! changed_record_matches_worktree "$execution_source_path"; then
            error "$execution_source_path: committed or staged execution content must match its current source representation"
          fi
        else
          error "$execution_source_path: non-canonical execution tree entry exists in base, HEAD, index or worktree"
        fi
        ;;
    esac
  done < <(
    {
      git ls-tree -r --name-only -z "$BASE_REF" -- "$execution_relative_root" 2>/dev/null || true
      git ls-tree -r --name-only -z HEAD -- "$execution_relative_root" 2>/dev/null || true
      git ls-files -z -- "$execution_relative_root" 2>/dev/null || true
      (cd "$ROOT_DIR" && find "$execution_relative_root" -type f -name '*.md' -print0 2>/dev/null)
    } | node -e '
      const fs = require("fs");
      const raw = fs.readFileSync(0);
      const paths = raw.length === 0 ? [] : raw.toString("utf8").split("\0").filter(Boolean);
      const unique = [...new Set(paths)].sort();
      if (unique.length) process.stdout.write(`${unique.join("\0")}\0`);
    '
  )
fi

while IFS= read -r symlink_record; do
  [ -n "$symlink_record" ] || continue
  error "execution harness tree must not contain symbolic links: ${symlink_record#$ROOT_DIR/}"
done < <(find "$EXECUTION_ROOT" -mindepth 1 -type l 2>/dev/null | sort)

while read -r indexed_mode indexed_object indexed_stage indexed_path; do
  [ -n "${indexed_path:-}" ] || continue
  if [ "$indexed_mode" != "100644" ]; then
    error "$indexed_path: execution harness tree entries must use Git mode 100644"
  fi
done < <(git ls-files --stage -- docs/executions 2>/dev/null || true)

fi

record_count=0
while IFS= read -r record; do
  [ -n "$record" ] || continue
  relative_path="${record#$ROOT_DIR/}"
  if [ -n "$DOCUMENT_INVENTORY" ]; then
    grep -Fxq "$relative_path" <<<"$selected_records" || continue
    if [ "${PINPOP_SKIP_BASE_TERMINAL:-1}" = "1" ] && grep -Fxq "$relative_path" <<<"$opaque_records"; then
      echo "skipping opaque terminal execution: $relative_path"
      continue
    fi
  fi
  if ! printf '%s' "$relative_path" | grep -Eq "$RECORD_PATTERN"; then
    error "invalid execution record path: $relative_path"
    continue
  fi
  record_count=$((record_count + 1))
  if ! staged_record_matches_worktree "$relative_path"; then
    error "$relative_path: staged execution content must match its worktree snapshot"
  fi
  if ! changed_record_matches_worktree "$relative_path"; then
    error "$relative_path: committed execution content must match its HEAD, index and worktree snapshots"
  fi
  if [ "${PINPOP_SKIP_BASE_TERMINAL:-1}" = "1" ] \
    && git cat-file -e "$BASE_REF:$relative_path" 2>/dev/null; then
    opaque_base="$TMP_DIR/opaque-$(printf '%s' "$relative_path" | tr '/' '-')"
    git show "$BASE_REF:$relative_path" >"$opaque_base"
    opaque_status="$(field_value "$opaque_base" "Status")"
    case "$opaque_status" in
      Executed|Failed|Cancelled)
        opaque_base_mode=""
        opaque_base_type=""
        opaque_base_object=""
        opaque_head_mode=""
        opaque_head_type=""
        opaque_head_object=""
        opaque_index_mode=""
        opaque_index_object=""
        opaque_index_stage=""
        read -r opaque_base_mode opaque_base_type opaque_base_object _ \
          < <(git ls-tree "$BASE_REF" -- "$relative_path") || true
        read -r opaque_head_mode opaque_head_type opaque_head_object _ \
          < <(git ls-tree HEAD -- "$relative_path") || true
        read -r opaque_index_mode opaque_index_object opaque_index_stage _ \
          < <(git ls-files --stage -- "$relative_path") || true
        if [ "$opaque_base_mode" = "100644" ] \
          && [ "$opaque_base_type" = "blob" ] \
          && [ "$opaque_head_mode" = "$opaque_base_mode" ] \
          && [ "$opaque_head_type" = "$opaque_base_type" ] \
          && [ "$opaque_head_object" = "$opaque_base_object" ] \
          && [ "$opaque_index_mode" = "$opaque_base_mode" ] \
          && [ "$opaque_index_object" = "$opaque_base_object" ] \
          && [ "$opaque_index_stage" = "0" ] \
          && [ -f "$record" ] && [ ! -L "$record" ] && [ ! -x "$record" ] \
          && cmp -s "$record" "$opaque_base"; then
          echo "skipping opaque terminal execution: $relative_path"
        else
          error "$relative_path: merged terminal execution record is immutable"
        fi
        continue
        ;;
    esac
  fi
  echo "checking execution record: $relative_path"
  [ ! -x "$record" ] || error "$relative_path: execution records must not be executable"
  if ! require_lf_only_record "$record" "$relative_path"; then
    continue
  fi
  pilot_fields=(); pilot_headings=(); authority_headings=()
  execution_profile="$(field_value "$record" "Execution profile")"
  if [ "$execution_profile" = "Paid work pilot" ]; then
    pilot_fields=("Execution profile" "Work ID" "Work base ref" "Candidate ref")
    pilot_headings=("## Pilot Contract")
  fi
  record_headings=("${execution_headings[@]}")
  if [[ "$relative_path" == "docs/executions/$AUTHORITY_FEATURE_SLUG/"* ]]; then
    authority_headings=("## Evaluation Authority")
    record_headings=("${execution_headings[@]:0:5}" "${authority_headings[@]}" "${execution_headings[@]:5}")
  fi
  validate_metadata_shape "$record" "$relative_path"
  validate_canonical_h2_set "$record" "$relative_path" "${record_headings[@]}" ${pilot_headings[@]+"${pilot_headings[@]}"}
  if [ "${#authority_headings[@]}" -gt 0 ]; then
    validate_evaluation_authority_block "$record" "$relative_path"
  fi

  duplicate_keys="$(duplicate_metadata_keys "$record")"
  if [ -n "$duplicate_keys" ]; then
    error "$relative_path: duplicate metadata keys: $duplicate_keys"
  fi
  for field in \
    "Status" "Feature slug" "Execution ID" "Spec ref" "Created at" "Target" \
    "Execution scope" "Execution command" "Command reviewed by" "Command reviewed at" \
    "Command review reference" "Execution approval" "Execution approved by" \
    "Execution approved at" "Execution approval reference" "Approval commit" \
    "Execution actor" "Started at" "Finished at" "Exit code" "Result" "Result reference"; do
    if [ -z "$(field_value "$record" "$field")" ]; then
      error "$relative_path: missing metadata field: $field"
    fi
  done
  status="$(field_value "$record" "Status")"
  direct_prepared_cancellation=false
  slug="$(field_value "$record" "Feature slug" | tr -d '`')"
  execution_id="$(field_value "$record" "Execution ID" | tr -d '`')"
  expected_slug="$(basename "$(dirname "$record")")"
  expected_id="$(basename "$record" .md)"
  [ "$slug" = "$expected_slug" ] || error "$relative_path: Feature slug must match its directory"
  [ "$execution_id" = "$expected_id" ] || error "$relative_path: Execution ID must match its filename"
  [ "$(sed -n '1p' "$record")" = "# Execution: $execution_id" ] \
    || error "$relative_path: title must match Execution ID"
  require_timestamp "$record" "Created at"

  case "$status" in
    Prepared|Approved|Executed|Failed|Cancelled) ;;
    *) error "$relative_path: invalid Status: $status" ;;
  esac

  if git cat-file -e "$BASE_REF:$relative_path" 2>/dev/null; then
    base_record="$TMP_DIR/transition-$(printf '%s' "$relative_path" | tr '/' '-')"
    git show "$BASE_REF:$relative_path" >"$base_record"
    if ! require_lf_only_record "$base_record" "$relative_path: base transition snapshot"; then
      continue
    fi
    base_status="$(field_value "$base_record" "Status")"
    base_profile="$(field_value "$base_record" "Execution profile")"
    if { [ "$base_profile" = "Paid work pilot" ] || [ "$execution_profile" = "Paid work pilot" ]; } \
      && [ "$base_profile" != "$execution_profile" ]; then
      error "$relative_path: Paid work pilot Execution profile must match the base snapshot"
      continue
    fi
    if [ "$base_status" = "Prepared" ] \
      && { [ "$status" = "Prepared" ] \
        || { [ "$status" = "Approved" ] && [ "$execution_profile" = "Paid work pilot" ]; }; }; then
      enforce_command_review_history "$record" "$status" "$relative_path" "true"
    fi
    case "$base_status:$status" in
      Prepared:Prepared|Prepared:Approved) ;;
      Prepared:Cancelled)
        if [ "$(field_value "$base_record" "Execution profile")" = "Paid work pilot" ] \
          && [ "$(field_value "$record" "Execution profile")" = "Paid work pilot" ]; then
          direct_prepared_cancellation=true
        else
          error "$relative_path: invalid transition from $base_status to $status"
        fi
        ;;
      Approved:Approved)
        base_record_is_exact_in_all_sources "$relative_path" \
          || error "$relative_path: merged Approved record cannot be modified; create a terminal transition or a new execution ID"
        ;;
      Approved:Executed|Approved:Failed|Approved:Cancelled) ;;
      Executed:Executed|Failed:Failed|Cancelled:Cancelled)
        base_record_is_exact_in_all_sources "$relative_path" \
          || error "$relative_path: merged terminal execution record is immutable"
        ;;
      *) error "$relative_path: invalid transition from $base_status to $status" ;;
    esac
  else
    case "$status" in
      Prepared)
        enforce_command_review_history "$record" "$status" "$relative_path" "false"
        ;;
      Approved)
        if [ "$execution_profile" = "Paid work pilot" ]; then
          enforce_command_review_history "$record" "$status" "$relative_path" "false"
        fi
        ;;
      *) error "$relative_path: terminal execution record requires an Approved record in $BASE_REF" ;;
    esac
  fi

  case "$status" in
    Prepared)
      validate_spec_reference "$record" "$slug"
      for field in "Target" "Execution scope"; do
        require_concrete_field "$record" "$field"
      done
      require_execution_command "$record"
      for heading in "## Intent" "## Preconditions" "## Rollback Plan" "## Verification Plan" "## Secret Boundary" ${pilot_headings[@]+"${pilot_headings[@]}"}; do
        require_concrete_section "$record" "$heading"
      done
      [ "$(field_value "$record" "Execution approval")" = "Pending" ] || error "$relative_path: Prepared requires Execution approval: Pending"
      command_reviewed_by="$(field_value "$record" "Command reviewed by")"
      command_reviewed_at="$(field_value "$record" "Command reviewed at")"
      command_review_reference="$(field_value "$record" "Command review reference")"
      if [ "$command_reviewed_by" = "TODO" ] \
        && [ "$command_reviewed_at" = "TODO" ] \
        && [ "$command_review_reference" = "TODO" ]; then
        :
      elif [ "$command_reviewed_by" != "TODO" ] \
        && [ "$command_reviewed_at" != "TODO" ] \
        && [ "$command_review_reference" != "TODO" ]; then
        require_actor_id "$record" "Command reviewed by"
        require_timestamp "$record" "Command reviewed at"
        require_concrete_field "$record" "Command review reference"
        require_field_order "$record" "Created at" "Command reviewed at"
      else
        error "$relative_path: Prepared command review metadata must be all TODO or all populated"
      fi
      for field in "Execution approved by" "Execution approved at" "Execution approval reference" \
        "Approval commit" "Execution actor" "Started at" "Finished at" "Exit code" "Result reference"; do
        [ "$(field_value "$record" "$field")" = "TODO" ] || error "$relative_path: Prepared requires $field: TODO"
      done
      [ "$(field_value "$record" "Result")" = "Pending" ] || error "$relative_path: Prepared requires Result: Pending"
      ;;
    Approved|Executed|Failed|Cancelled)
      if [ "$direct_prepared_cancellation" = true ]; then
        validate_spec_reference "$record" "$slug"
        require_execution_command "$record"
        validate_unapproved_pilot_cancellation "$record" "$base_record" "$relative_path"
      else
      validate_spec_reference "$record" "$slug"
      for field in "Target" "Execution scope" \
        "Command review reference" "Execution approval reference"; do
        require_concrete_field "$record" "$field"
      done
      require_actor_id "$record" "Command reviewed by"
      require_actor_id "$record" "Execution approved by"
      require_execution_command "$record"
      require_timestamp "$record" "Command reviewed at"
      require_timestamp "$record" "Execution approved at"
      require_field_order "$record" "Created at" "Command reviewed at"
      require_field_order "$record" "Command reviewed at" "Execution approved at"
      if [ "$(normalize_actor "$(field_value "$record" "Command reviewed by")")" \
        = "$(normalize_actor "$(field_value "$record" "Execution approved by")")" ]; then
        error "$relative_path: command reviewer must differ from execution approver"
      fi
      [ "$(field_value "$record" "Execution approval")" = "Approved" ] || error "$relative_path: $status requires Execution approval: Approved"
      for heading in "## Intent" "## Preconditions" "## Rollback Plan" "## Verification Plan" "## Secret Boundary" ${pilot_headings[@]+"${pilot_headings[@]}"}; do
        require_concrete_section "$record" "$heading"
      done
      if [ "$status" = "Approved" ]; then
        for field in "Approval commit" "Execution actor" "Started at" "Finished at" "Exit code" "Result reference"; do
          [ "$(field_value "$record" "$field")" = "TODO" ] || error "$relative_path: Approved requires $field: TODO"
        done
        [ "$(field_value "$record" "Result")" = "Pending" ] || error "$relative_path: Approved requires Result: Pending"
        for heading in "## Result Summary" "## Verification Evidence" "## External-State Impact" "## Next Action"; do
          require_pending_execution_section "$record" "$heading"
        done
      else
        validate_approved_snapshot "$record" "$status" "$relative_path"
      fi
      fi
      ;;
  esac
done < <(find "$EXECUTION_ROOT" -mindepth 1 -type f -name '*.md' ! -path "$EXECUTION_ROOT/README.md" ! -path "$EXECUTION_ROOT/execution.template.md" ! -path "$EXECUTION_ROOT/paid-work-pilot.template.md" | sort)

if [ -z "$DOCUMENT_INVENTORY" ]; then
while read -r base_mode base_type base_object base_path; do
  [ -n "${base_path:-}" ] || continue
  grep -Eq "$RECORD_PATTERN" <<<"$base_path" || continue
  if [ "$base_mode" != "100644" ] || [ "$base_type" != "blob" ]; then
    error "$base_path: merged execution records must be regular Git mode 100644 blobs"
    continue
  fi
  if [ ! -f "$ROOT_DIR/$base_path" ]; then
    git show "$BASE_REF:$base_path" >"$TMP_DIR/base-status-snapshot"
    if ! require_lf_only_record "$TMP_DIR/base-status-snapshot" "$base_path: base deletion snapshot"; then
      continue
    fi
    base_status="$(awk -F': ' '/^Status: / { print $2; exit }' "$TMP_DIR/base-status-snapshot")"
    error "$base_path: merged $base_status execution record cannot be deleted or renamed"
  fi
done < <(git ls-tree -r "$BASE_REF" -- docs/executions 2>/dev/null || true)

fi

if [ -n "$REQUIRE_MERGED_PATH" ]; then
  trusted_develop_commit="$(git rev-parse --verify refs/remotes/origin/develop^{commit} 2>/dev/null || true)"
  current_head="$(git rev-parse HEAD)"
  if [ -z "$trusted_develop_commit" ]; then
    error "merged approval gate requires the trusted refs/remotes/origin/develop ref"
  elif [ "$current_head" != "$trusted_develop_commit" ]; then
    error "merged approval gate requires HEAD to exactly match origin/develop"
  elif [ -n "$(git status --porcelain=v1 --untracked-files=all)" ]; then
    error "merged approval gate requires a completely clean worktree and index"
  elif ! printf '%s' "$REQUIRE_MERGED_PATH" | grep -Eq "$RECORD_PATTERN" || [ ! -f "$ROOT_DIR/$REQUIRE_MERGED_PATH" ]; then
    error "merged approval gate requires a valid execution record path: $REQUIRE_MERGED_PATH"
  elif ! git cat-file -e "$BASE_REF:$REQUIRE_MERGED_PATH" 2>/dev/null; then
    error "$REQUIRE_MERGED_PATH is not merged in $BASE_REF"
  else
    merged_file="$TMP_DIR/merged-approved"
    git show "$BASE_REF:$REQUIRE_MERGED_PATH" >"$merged_file"
    if ! require_lf_only_record "$merged_file" "$REQUIRE_MERGED_PATH: merged Approved snapshot" \
      || ! require_lf_only_record "$ROOT_DIR/$REQUIRE_MERGED_PATH" "$REQUIRE_MERGED_PATH"; then
      :
    elif [ "$(field_value "$merged_file" "Execution profile")" = "Paid work pilot" ]; then
      error "Paid work pilot requires the separate candidate gate"
    elif [ "$(field_value "$merged_file" "Status")" != "Approved" ] \
      || [ "$(field_value "$ROOT_DIR/$REQUIRE_MERGED_PATH" "Status")" != "Approved" ]; then
      error "$REQUIRE_MERGED_PATH must be Approved in both worktree and $BASE_REF"
    elif ! cmp -s "$ROOT_DIR/$REQUIRE_MERGED_PATH" "$merged_file" \
      || ! git diff --quiet -- "$REQUIRE_MERGED_PATH" \
      || ! git diff --cached --quiet -- "$REQUIRE_MERGED_PATH"; then
      error "$REQUIRE_MERGED_PATH differs from its merged Approved snapshot"
    elif ! timestamps_in_order \
      "$(field_value "$merged_file" "Execution approved at")" \
      "$(git show -s --format=%cI "$trusted_develop_commit")"; then
      error "$REQUIRE_MERGED_PATH: Execution approved at must not be later than trusted origin/develop commit time"
    elif [ "$failed" -eq 0 ]; then
      echo "merged approval gate passed"
      printf 'approved execution command: %s\n' "$(field_value "$merged_file" "Execution command")"
    fi
  fi
fi

if [ "$failed" -ne 0 ] || [ -e "$DOCUMENT_CACHE/failed" ]; then
  echo "execution validation failed" >&2
  exit 1
fi

echo "execution validation passed ($record_count records)"
