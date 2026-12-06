#!/usr/bin/env bash
set -euo pipefail

DOCUMENT_HELPER="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/document-projections.mjs"
ROOT_DIR="${PINPOP_ROOT_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
SPEC_ROOT="$ROOT_DIR/docs/specs"
FEATURE_ROOT="${PINPOP_FEATURE_ROOT:-$SPEC_ROOT/features}"
DOMAIN_ROOT="${PINPOP_DOMAIN_ROOT:-$ROOT_DIR/docs/rules/domains}"
BASE_REF="${PINPOP_BASE_REF:-origin/develop}"
SKIP_BASE_REVIEWED="${PINPOP_SKIP_BASE_REVIEWED:-1}"
CHANGED_PATHS_DATASET="${PINPOP_CHANGED_PATHS_DATASET:-}"
cd "$ROOT_DIR"
DOCUMENT_INVENTORY="${PINPOP_SPEC_SELECTION_OUTPUT:+$PINPOP_SPEC_SELECTION_OUTPUT/inventory.json}"
[ -z "$DOCUMENT_INVENTORY" ] || [ -f "$DOCUMENT_INVENTORY" ] || { echo "error: document inventory missing" >&2; exit 1; }
opaque_features=""
if [ -n "$DOCUMENT_INVENTORY" ]; then
  opaque_features="$(node -e 'const i=JSON.parse(require("fs").readFileSync(process.argv[1])); process.stdout.write(Object.keys(i.baseStatuses).filter(p=>i.baseStatuses[p]==="Reviewed").join("\n"))' "$DOCUMENT_INVENTORY")"
fi

selected_features=""
if [ -n "$CHANGED_PATHS_DATASET" ]; then
  [ -f "$CHANGED_PATHS_DATASET" ] || {
    echo "error: changed artifact dataset not found: $CHANGED_PATHS_DATASET" >&2
    exit 1
  }
  selected_features="$(node - "$CHANGED_PATHS_DATASET" <<'JS'
const fs = require('fs');
const raw = fs.readFileSync(process.argv[2]);
if (raw.length > 0 && raw[raw.length - 1] !== 0) process.exit(1);
const paths = raw.length === 0 ? [] : raw.subarray(0, raw.length - 1).toString('utf8').split('\0');
const slugs = new Set();
for (const path of paths) {
  const match = path.match(/^docs\/specs\/features\/([a-z0-9]+(?:-[a-z0-9]+)*)\/(?:spec|review)\.md$/)
    || path.match(/^docs\/specs\/features\/([a-z0-9]+(?:-[a-z0-9]+)*)\/work-items\/[a-z0-9]+(?:-[a-z0-9]+)*\.md$/);
  if (match) slugs.add(match[1]);
}
process.stdout.write([...slugs].sort().join('\n'));
JS
)" || {
    echo "error: failed to derive changed feature set" >&2
    exit 1
  }
fi

required_files=(
  "$ROOT_DIR/docs/harness/sdd.md"
  "$DOMAIN_ROOT/README.md"
  "$SPEC_ROOT/README.md"
  "$SPEC_ROOT/templates/spec.template.md"
  "$SPEC_ROOT/templates/work-item.template.md"
  "$SPEC_ROOT/templates/review.template.md"
)

legacy_spec_headings=(
  "## Intent"
  "## Scope"
  "## Non-goals"
  "## Requirements"
  "## API / Data / UI Contract"
  "## Implementation Plan"
  "## Work Items"
  "## Acceptance Criteria"
  "## Verification Plan"
  "## Verification Results"
  "## Verification Review"
  "## Open Decisions"
)

domain_spec_headings=(
  "## Intent"
  "## Scope"
  "## Non-goals"
  "## Requirements"
  "## API / Data / UI Contract"
  "## Domain Impact"
  "## Implementation Plan"
  "## Work Items"
  "## Acceptance Criteria"
  "## Verification Plan"
  "## Verification Results"
  "## Verification Review"
  "## Open Decisions"
)

review_headings=(
  "## Reviewed Scope"
  "## Findings"
  "## Spec Conformance"
  "## Verification Gaps"
  "## Residual Risk"
)

failed=0

# Private, per-invocation projections. A pathname is not a snapshot: history
# validation overwrites temporary files. Compare bytes before every reuse.
DOCUMENT_CACHE="$(mktemp -d "${TMPDIR:-/tmp}/pinpop-document-projections.XXXXXX")"
: >"$DOCUMENT_CACHE/index"
: >"$DOCUMENT_CACHE/times"
document_projection_cleanup() {
  local status=$?
  if [ -e "$DOCUMENT_CACHE/failed" ]; then status=1; fi
  rm -rf "$DOCUMENT_CACHE"
  :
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

field_value() {
  document_projection_read "$1" field "$2"
}

field_value_at_ref() {
  local ref="$1"
  local path="$2"
  local field="$3"
  git show "$ref:$path" | awk -v prefix="$field: " '
    BEGIN { metadata = 1; found = 0 }
    metadata && /^## / { metadata = 0 }
    metadata && !found && index($0, prefix) == 1 {
      print substr($0, length(prefix) + 1)
      found = 1
    }
  '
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

base_tree_is_exact_in_all_sources() {
  local path="$1"
  [ -z "$DOCUMENT_INVENTORY" ] || return 0
  ! path_has_hidden_index_flag "$path" \
    && git diff --quiet "$BASE_REF" HEAD -- "$path" \
    && git diff --cached --quiet "$BASE_REF" -- "$path" \
    && git diff --quiet "$BASE_REF" -- "$path" \
    && [ -z "$(git ls-files --others --exclude-standard -- "$path")" ]
}

changed_index_matches_worktree() {
  local path="$1"
  if [ -n "$DOCUMENT_INVENTORY" ] && [[ "$path" == docs/specs/features/* ]]; then return 0; fi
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

validate_semantic_control_source() {
  local file="$1"
  local relative_path
  case "$file" in
    "$ROOT_DIR"/*) relative_path="${file#$ROOT_DIR/}" ;;
    *)
      error "semantic control must remain inside the repository root: $file"
      return
      ;;
  esac
  if ! changed_index_matches_worktree "$relative_path"; then
    error "$relative_path: committed or staged semantic control must match its current source representation"
  fi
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
        if (seen[key] == 2) {
          print key
        }
      }
    }
  ' "$file"
}

validate_artifact_metadata_shape() {
  local file="$1"
  local kind="$2"
  local profile="${3:-canonical}"
  local expected_keys actual_keys title_pattern
  case "$kind" in
    spec)
      if [ "$profile" = "legacy" ]; then
        expected_keys="$(printf '%s\n' \
          "Status" "Change class" "Approval" "Approved by" "Approved at" "Approval reference" \
          "Owner" "Related issue" "Created at" "Feature slug" "Surfaces" "Domains" \
          "Implementation ref" "Execution approval" "Execution approved by" "Execution approved at" \
          "Execution scope" "Execution command" "Review required" "Review result" "Reviewed by" "Reviewed at")"
      else
        expected_keys="$(printf '%s\n' \
          "Status" "Change class" "Approval" "Approved by" "Approved at" "Approval reference" \
          "Owner" "Related issue" "Created at" "Feature slug" "Surfaces" "Affected domains" \
          "Implementation ref" "Execution approval" "Execution approved by" "Execution approved at" \
          "Execution scope" "Execution command" "Review required" "Review result" "Reviewed by" "Reviewed at")"
      fi
      title_pattern='^# Spec: [^[:space:]].*'
      ;;
    review)
      expected_keys="$(printf '%s\n' \
        "Status" "Result" "Feature slug" "Change class" "Reviewed by" "Reviewed at" \
        "Base ref" "Implementation ref" "Execution approval checked" "Execution command checked")"
      title_pattern='^# Review: [^[:space:]].*'
      ;;
    *)
      error "${file#$ROOT_DIR/}: unknown artifact kind: $kind"
      return
      ;;
  esac
  actual_keys="$(awk -v kind="$kind" '
    /^## / { exit }
    /^# Spec: / || /^# Review: / || /^[[:space:]]*$/ { next }
    {
      separator = index($0, ": ")
      if (separator > 0) print substr($0, 1, separator - 1)
      else print "__INVALID_METADATA_LINE__"
    }
  ' "$file")"
  if [ "$actual_keys" != "$expected_keys" ]; then
    error "${file#$ROOT_DIR/}: metadata keys must match the canonical $kind set and order; continuation lines are not allowed"
  fi
  if ! sed -n '1p' "$file" | grep -Eq "$title_pattern"; then
    error "${file#$ROOT_DIR/}: first line must be a non-empty $kind title"
  fi
}

section_content() {
  document_projection_read "$1" section "$2"
}

normalized_heading_count() {
  local file="$1"
  local heading="$2"
  local expected="${heading#\#\# }"
  markdown_heading_lines "$file" | awk -v expected="$expected" '
    /^##[[:space:]]+/ {
      value = $0
      sub(/^##[[:space:]]+/, "", value)
      sub(/[[:space:]]+$/, "", value)
      if (value == expected) count++
    }
    END { print count + 0 }
  '
}

markdown_heading_lines() {
  document_projection_read "$1" headings
}

validate_canonical_h2_set() {
  local file="$1"
  shift
  local expected actual
  expected="$(printf '%s\n' "$(sed -n '1p' "$file")" "$@")"
  actual="$(markdown_heading_lines "$file")"
  if [ "$actual" != "$expected" ]; then
    error "${file#$ROOT_DIR/}: rendered headings must match the canonical title and H2 set in exact order once"
  fi
}

is_todo_or_empty() {
  local normalized
  normalized="$(printf '%s' "$1" | sed 's/^[[:space:]]*//;s/[[:space:]]*$//' | tr '[:upper:]' '[:lower:]')"
  case "$normalized" in
    ""|todo|todo:*|todo\ *|tbd|tbd:*|tbd\ *) return 0 ;;
    *) return 1 ;;
  esac
}

is_actor_placeholder() {
  local normalized
  normalized="$(
    printf '%s' "$1" \
      | sed 's/^[[:space:]]*//;s/[[:space:]]*$//' \
      | tr '[:upper:]' '[:lower:]' \
      | sed -E 's/^[^[:alnum:]]+//;s/[^[:alnum:]]+$//'
  )"
  case "$normalized" in
    ""|todo|todo:*|todo\ *|tbd|tbd:*|tbd\ *|n/a|n/a:*|n/a\ *|pending|pending:*|pending\ *) return 0 ;;
    *) return 1 ;;
  esac
}

normalize_actor() {
  printf '%s' "$1" \
    | sed 's/^[[:space:]]*//;s/[[:space:]]*$//' \
    | tr '[:upper:]' '[:lower:]' \
    | sed -E 's/[^[:alnum:]]+//g'
}

is_concrete_placeholder() {
  local normalized
  normalized="$(
    printf '%s' "$1" \
      | sed 's/^[[:space:]]*//;s/[[:space:]]*$//' \
      | tr '[:upper:]' '[:lower:]' \
      | sed -E 's/^[^[:alnum:]]+//;s/[^[:alnum:]]+$//'
  )"
  case "$normalized" in
    ""|todo|todo:*|todo\ *|tbd|tbd:*|tbd\ *|n/a|n/a:*|n/a\ *|pending|pending:*|pending\ *) return 0 ;;
    *) return 1 ;;
  esac
}

contains_placeholder() {
  grep -Eqi '(^|[^[:alnum:]_])(TODO|TBD)([^[:alnum:]_]|$)'
}

contains_concrete_placeholder_token() {
  grep -Eqi '(^|[^[:alnum:]_])(TODO|TBD|Pending)([^[:alnum:]_]|$)'
}

require_non_todo() {
  local file="$1"
  local field="$2"
  local value
  value="$(field_value "$file" "$field")"
  if is_todo_or_empty "$value"; then
    error "${file#$ROOT_DIR/}: $field must be populated"
  fi
}

require_concrete_field() {
  local file="$1"
  local field="$2"
  local value
  value="$(field_value "$file" "$field")"
  if [ "$value" != "$(printf '%s' "$value" | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')" ] \
    || is_concrete_placeholder "$value" \
    ||
      contains_concrete_placeholder_token <<<"$value" \
    || ! printf '%s' "$value" | grep -Eq '[[:alnum:]]'; then
    error "${file#$ROOT_DIR/}: $field must be concrete"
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

require_exact_field() {
  local file="$1"
  local field="$2"
  local expected="$3"
  local phase="${4:-approval}"
  local actual
  actual="$(field_value "$file" "$field")"
  if [ "$actual" != "$expected" ]; then
    error "${file#$ROOT_DIR/}: $field must be $expected before $phase"
  fi
}

require_preimplementation_metadata_reset() {
  local file="$1"
  local verification verification_review acceptance ac_ids ac_id
  local result_key_count base_key_count command_count command_result_count verdict_key_count expected_ac_count actual_ac_count

  require_exact_field "$file" "Implementation ref" "TODO" "implementation"
  require_exact_field "$file" "Review result" "Pending" "implementation"
  require_exact_field "$file" "Reviewed by" "TODO" "implementation"
  require_exact_field "$file" "Reviewed at" "TODO" "implementation"

  verification="$(section_content "$file" "## Verification Results")"
  result_key_count="$(printf '%s\n' "$verification" | grep -Ec '^Result: ' || true)"
  base_key_count="$(printf '%s\n' "$verification" | grep -Ec '^Base ref: ' || true)"
  if [ "$result_key_count" -ne 1 ] || [ "$base_key_count" -ne 1 ]; then
    error "${file#$ROOT_DIR/}: pre-implementation Verification Results requires exactly one Result and Base ref"
  fi
  if [ "$(awk -F': ' '/^Result: / { print $2; exit }' <<<"$verification")" != "Pending" ]; then
    error "${file#$ROOT_DIR/}: pre-implementation Verification Results must have Result: Pending"
  fi
  if [ "$(awk -F': ' '/^Base ref: / { print $2; exit }' <<<"$verification")" != "TODO" ]; then
    error "${file#$ROOT_DIR/}: pre-implementation Verification Results must have Base ref: TODO"
  fi
  if grep -E '^  - Result: ' <<<"$verification" | grep -v '^  - Result: Pending$' >/dev/null; then
    error "${file#$ROOT_DIR/}: pre-implementation verification command results must be Pending"
  fi
  command_count="$(printf '%s\n' "$verification" | grep -Ec '^- Command: ' || true)"
  command_result_count="$(printf '%s\n' "$verification" | grep -Ec '^  - Result: Pending$' || true)"
  if [ "$command_count" -ne "$command_result_count" ]; then
    error "${file#$ROOT_DIR/}: each pre-implementation verification command requires one Pending result"
  fi
  if grep -Ev '^(Result: Pending|Base ref: TODO|- Command: [^[:space:]].*|  - Result: Pending|[[:space:]]*)$' <<<"$verification" \
    | grep . >/dev/null; then
    error "${file#$ROOT_DIR/}: pre-implementation Verification Results contains stale or non-canonical evidence"
  fi

  verification_review="$(section_content "$file" "## Verification Review")"
  verdict_key_count="$(printf '%s\n' "$verification_review" | grep -Ec '^Verdict: ' || true)"
  if [ "$verdict_key_count" -ne 1 ]; then
    error "${file#$ROOT_DIR/}: pre-implementation Verification Review requires exactly one Verdict"
  fi
  if [ "$(awk -F': ' '/^Verdict: / { print $2; exit }' <<<"$verification_review")" != "Pending" ]; then
    error "${file#$ROOT_DIR/}: pre-implementation Verification Review must have Verdict: Pending"
  fi
  if grep -Ev '^(Verdict: Pending|- AC[0-9]+: Pending|[[:space:]]*)$' <<<"$verification_review" \
    | grep . >/dev/null; then
    error "${file#$ROOT_DIR/}: pre-implementation Verification Review contains stale or non-canonical evidence"
  fi

  acceptance="$(section_content "$file" "## Acceptance Criteria")"
  ac_ids="$(printf '%s\n' "$acceptance" | sed -nE 's/^- \[[ xX]\] (AC[0-9]+)( \(closure\))?:.*/\1/p')"
  expected_ac_count="$(printf '%s\n' "$ac_ids" | grep -c . || true)"
  actual_ac_count="$(printf '%s\n' "$verification_review" | grep -Ec '^- AC[0-9]+: Pending$' || true)"
  if [ "$expected_ac_count" -ne "$actual_ac_count" ]; then
    error "${file#$ROOT_DIR/}: pre-implementation Verification Review requires one Pending line per AC"
  fi
  while IFS= read -r ac_id; do
    [ -n "$ac_id" ] || continue
    if [ "$(printf '%s\n' "$verification_review" | grep -Ec "^- ${ac_id}: Pending$" || true)" -ne 1 ]; then
      error "${file#$ROOT_DIR/}: pre-implementation Verification Review requires exactly one Pending line for $ac_id"
    fi
  done <<EOF
$ac_ids
EOF
}

require_preapproval_metadata_reset() {
  local file="$1"
  local change_class="$2"

  require_exact_field "$file" "Approved by" "TODO"
  require_exact_field "$file" "Approved at" "TODO"
  require_exact_field "$file" "Approval reference" "TODO"
  require_preimplementation_metadata_reset "$file"

  if [ "$change_class" = "high-risk" ]; then
    require_exact_field "$file" "Execution approval" "Pending"
  fi
}

require_actor() {
  local file="$1"
  local field="$2"
  local value
  value="$(field_value "$file" "$field")"
  if [ "$value" != "$(printf '%s' "$value" | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')" ] \
    || is_actor_placeholder "$value" || ! printf '%s' "$value" | grep -Eq '[[:alnum:]]'; then
    error "${file#$ROOT_DIR/}: $field must identify an approving or reviewing actor"
  elif ! printf '%s' "$value" | grep -Eq '^[[:alnum:]][[:alnum:]_.@+-]*$'; then
    error "${file#$ROOT_DIR/}: $field must use a decoration-free stable actor ID"
  fi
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

require_timestamp() {
  local file="$1"
  local field="$2"
  local value
  value="$(field_value "$file" "$field")"
  if ! is_iso_timestamp "$value"; then
    error "${file#$ROOT_DIR/}: $field must be a valid timezone-aware ISO 8601 timestamp"
  fi
}

require_meaningful_section() {
  local file="$1"
  local heading="$2"
  local content
  content="$(section_content "$file" "$heading")"
  if ! grep -Eq '[^[:space:]-]' <<<"$content"; then
    error "${file#$ROOT_DIR/}: $heading must contain meaningful content"
  fi
}

require_concrete_section_content() {
  local file="$1"
  local heading="$2"
  local content compact
  content="$(section_content "$file" "$heading")"
  compact="$(printf '%s\n' "$content" | tr '\n' ' ' | sed -E 's/[[:space:]]+/ /g;s/^[[:space:]]*//;s/[[:space:]]*$//')"
  if is_concrete_placeholder "$compact" || ! grep -Eq '[[:alnum:]]' <<<"$compact"; then
    error "${file#$ROOT_DIR/}: $heading requires concrete content, not a placeholder-only value"
  fi
}

implementation_plan_field_content() {
  local file="$1"
  local field_pattern="$2"
  local section
  section="$(section_content "$file" "## Implementation Plan")"
  awk -v field_pattern="$field_pattern" '
    $0 ~ "^- (" field_pattern "):[[:space:]]*" {
      found = 1
      sub("^- (" field_pattern "):[[:space:]]*", "")
      if ($0 != "") print
      next
    }
    found && /^- [^:]+:/ { exit }
    found { print }
  ' <<<"$section"
}

validate_implementation_plan() {
  local file="$1"
  local field_pattern display_name content compact expected_labels actual_labels indented_canonical_labels
  expected_labels="$(printf '%s\n' \
    "Expected modules/files" "Sequence" "Contract impact" "Verification approach" "Risks and rollback")"
  actual_labels="$(section_content "$file" "## Implementation Plan" | sed -nE 's/^- ([^:]+):.*/\1/p')"
  if [ "$actual_labels" != "$expected_labels" ]; then
    error "${file#$ROOT_DIR/}: Implementation Plan fields must match the canonical set and order exactly once"
  fi
  indented_canonical_labels="$(section_content "$file" "## Implementation Plan" \
    | grep -E '^ {1,3}- (Expected modules/files|Sequence|Contract impact|Verification approach|Risks and rollback):' || true)"
  if [ -n "$indented_canonical_labels" ]; then
    error "${file#$ROOT_DIR/}: Implementation Plan canonical fields must start at column zero"
  fi
  while IFS=$'\t' read -r field_pattern display_name; do
    content="$(implementation_plan_field_content "$file" "$field_pattern")"
    compact="$(printf '%s\n' "$content" | tr '\n' ' ' | sed -E 's/[[:space:]]+/ /g;s/^[[:space:]]*//;s/[[:space:]]*$//')"
    if is_concrete_placeholder "$compact" || ! grep -Eq '[[:alnum:]]' <<<"$compact"; then
      error "${file#$ROOT_DIR/}: Implementation Plan requires a concrete $display_name field"
    fi
  done <<'EOF'
Expected modules/files	Expected modules/files
Sequence	Sequence
Contract impact	Contract impact
Verification approach	Verification approach
Risks and rollback	Risks and rollback
EOF
}

validate_acceptance_criteria() {
  local file="$1"
  local status="$2"
  local content checkbox_count standard_count non_closure_count duplicate_ids
  content="$(section_content "$file" "## Acceptance Criteria")"
  checkbox_count="$(printf '%s\n' "$content" | grep -Ec '\[[ xX]\]' || true)"
  standard_count="$(printf '%s\n' "$content" | grep -Ec '^- \[[ xX]\] AC[0-9]+( \(closure\))?: [^[:space:]].*' || true)"
  non_closure_count="$(printf '%s\n' "$content" | grep -Ec '^- \[[ xX]\] AC[0-9]+: [^[:space:]].*' || true)"

  if [ "$standard_count" -eq 0 ]; then
    error "${file#$ROOT_DIR/}: Acceptance Criteria requires at least one '- [ ] AC<number>: description' item"
  elif [ "$non_closure_count" -eq 0 ]; then
    error "${file#$ROOT_DIR/}: Acceptance Criteria requires at least one non-closure criterion"
  fi
  if [ "$checkbox_count" -ne "$standard_count" ]; then
    error "${file#$ROOT_DIR/}: every acceptance checkbox must use '- [ ] AC<number>: description' format"
  fi

  duplicate_ids="$(
    printf '%s\n' "$content" \
      | sed -nE 's/^- \[[ xX]\] (AC[0-9]+)( \(closure\))?:.*/\1/p' \
      | sort \
      | uniq -d
  )"
  if [ -n "$duplicate_ids" ]; then
    error "${file#$ROOT_DIR/}: duplicate acceptance criterion IDs: $duplicate_ids"
  fi

  case "$status" in
    Ready|Approved)
      if grep -Eq '^- \[[xX]\]' <<<"$content"; then
        error "${file#$ROOT_DIR/}: $status spec must not pre-complete acceptance criteria"
      fi
      ;;
    Implemented|Reviewed)
      if grep -Eq '^- \[ \]' <<<"$content"; then
        error "${file#$ROOT_DIR/}: unchecked acceptance criterion remains"
      fi
      ;;
  esac
}

is_legacy_domain_spec() {
  case "$1" in
    common-map-style-and-poi-buildings|domain-reference-planning-governance) return 0 ;;
    *) return 1 ;;
  esac
}

validate_domain_catalog() {
  local diagnostics_file
  diagnostics_file="$(mktemp "${TMPDIR:-/tmp}/pinpop-domain-catalog.XXXXXX")"
  if node - "$ROOT_DIR" "$DOMAIN_ROOT" >"$diagnostics_file" <<'JS'
const fs = require('fs');
const path = require('path');
const root = process.argv[2];
const domainRoot = process.argv[3];
const fail = message => console.log(`docs/rules/domains: ${message}`);
let failed = false;
const reject = message => { failed = true; fail(message); };
const visibleH2Sections = (source, heading) => {
  const sections = [];
  let current = null;
  let fence = null;
  let htmlComment = false;
  for (const line of source.split(/\r?\n/)) {
    if (fence) {
      const closing = new RegExp(`^ {0,3}${fence.character}{${fence.length},}[ \\t]*$`);
      if (closing.test(line)) fence = null;
      continue;
    }
    let visible = line;
    if (htmlComment) {
      const end = visible.indexOf('-->');
      if (end < 0) continue;
      visible = visible.slice(end + 3);
      htmlComment = false;
    }
    while (visible.includes('<!--')) {
      const start = visible.indexOf('<!--');
      const end = visible.indexOf('-->', start + 4);
      if (end < 0) {
        visible = visible.slice(0, start);
        htmlComment = true;
        break;
      }
      visible = visible.slice(0, start) + visible.slice(end + 3);
    }
    const opening = visible.match(/^ {0,3}(`{3,}|~{3,})/);
    if (opening) {
      fence = { character: opening[1][0], length: opening[1].length };
      continue;
    }
    const h2 = visible.match(/^ {0,3}##[ \\t]+(.+?)[ \\t]*#*[ \\t]*$/);
    if (h2) {
      current = h2[1].trim() === heading ? [] : null;
      if (current) sections.push(current);
      continue;
    }
    if (current) current.push(visible);
  }
  return sections;
};

let entries = [];
try {
  entries = fs.readdirSync(domainRoot, {withFileTypes: true});
} catch (error) {
  reject(`cannot read catalog directory: ${error.message}`);
  process.exit(1);
}
const markdown = entries.filter(entry => entry.name.endsWith('.md'));
for (const entry of markdown) {
  const file = path.join(domainRoot, entry.name);
  const stat = fs.lstatSync(file);
  if (!stat.isFile() || stat.isSymbolicLink() || (stat.mode & 0o111) !== 0) {
    reject(`${entry.name} must be a regular non-executable file`);
  }
}
if (markdown.length !== 11) reject(`catalog must contain README.md plus exactly 10 domain documents; found ${markdown.length}`);

const read = file => {
  try { return fs.readFileSync(file, 'utf8'); }
  catch (error) { reject(`cannot read ${path.basename(file)}: ${error.message}`); return ''; }
};
const readme = read(path.join(domainRoot, 'README.md'));
if (!/^Status: Proposed$/m.test(readme)) reject('README.md must declare Status: Proposed');
const nonCodeLines = [];
let htmlCheckFence = null;
for (const line of readme.split(/\r?\n/)) {
  if (htmlCheckFence) {
    const closing = new RegExp(`^ {0,3}${htmlCheckFence.character}{${htmlCheckFence.length},}[ \\t]*$`);
    if (closing.test(line)) htmlCheckFence = null;
    continue;
  }
  const opening = line.match(/^ {0,3}(`{3,}|~{3,})/);
  if (opening) {
    htmlCheckFence = { character: opening[1][0], length: opening[1].length };
    continue;
  }
  nonCodeLines.push(line.replace(/(`+)(.*?)\1/g, ''));
}
const nonCodeSource = nonCodeLines.join('\n');
if (nonCodeSource.includes('<')) reject('README.md must not contain raw HTML or markup outside code examples');
const documentsSections = visibleH2Sections(readme, 'Documents');
if (documentsSections.length !== 1) reject('README.md must contain exactly one visible top-level Documents section');
const documents = (documentsSections[0] || []).join('\n');
const catalogEntries = [...documents.matchAll(/^\| \[([^\]]+)\]\(([^)]+\.md)\) \|/gm)].map(match => ({ name: match[1], file: match[2] }));
const links = catalogEntries.map(entry => entry.file);
if (links.length !== 10 || new Set(links).size !== 10) reject('README.md Documents table must contain exactly 10 unique relative domain links');
for (const link of links) {
  if (!/^[a-z0-9]+(?:-[a-z0-9]+)*\.md$/.test(link)) reject(`invalid catalog link: ${link}`);
}
const linked = [...new Set(links)].sort();
const actual = markdown.map(entry => entry.name).filter(name => name !== 'README.md').sort();
if (JSON.stringify(linked) !== JSON.stringify(actual)) reject('README.md catalog links must exactly cover the 10 domain documents');
for (const name of actual) {
  const source = read(path.join(domainRoot, name));
  if (!/^Status: Proposed$/m.test(source)) reject(`${name} must declare Status: Proposed`);
  if (!/^Implementation: Not present in the current codebase$/m.test(source)) {
    reject(`${name} must declare Implementation: Not present in the current codebase`);
  }
}
if (failed) process.exitCode = 1;
JS
  then
    :
  elif [ ! -s "$diagnostics_file" ]; then
    error "docs/rules/domains: domain catalog validator process failed without a diagnostic"
  else
    while IFS= read -r diagnostic; do
      [ -n "$diagnostic" ] && error "$diagnostic"
    done <"$diagnostics_file"
  fi
  rm -f "$diagnostics_file"
}

validate_domain_contract() {
  local file="$1"
  local status="$2"
  local diagnostics_file
  diagnostics_file="$(mktemp "${TMPDIR:-/tmp}/pinpop-domain-contract.XXXXXX")"
  if node - "$ROOT_DIR" "$DOMAIN_ROOT" "$file" "$status" >"$diagnostics_file" <<'JS'
const fs = require('fs');
const path = require('path');
const root = process.argv[2];
const domainRoot = process.argv[3];
const file = process.argv[4];
const status = process.argv[5];
const relative = path.relative(root, file);
const source = fs.readFileSync(file, 'utf8');
let failed = false;
const reject = message => { failed = true; console.log(`${relative}: ${message}`); };
const visibleH2Sections = (markdown, heading) => {
  const sections = [];
  let current = null;
  let fence = null;
  let htmlComment = false;
  for (const line of markdown.split(/\r?\n/)) {
    if (fence) {
      const closing = new RegExp(`^ {0,3}${fence.character}{${fence.length},}[ \\t]*$`);
      if (closing.test(line)) fence = null;
      continue;
    }
    let visible = line;
    if (htmlComment) {
      const end = visible.indexOf('-->');
      if (end < 0) continue;
      visible = visible.slice(end + 3);
      htmlComment = false;
    }
    while (visible.includes('<!--')) {
      const start = visible.indexOf('<!--');
      const end = visible.indexOf('-->', start + 4);
      if (end < 0) {
        visible = visible.slice(0, start);
        htmlComment = true;
        break;
      }
      visible = visible.slice(0, start) + visible.slice(end + 3);
    }
    const opening = visible.match(/^ {0,3}(`{3,}|~{3,})/);
    if (opening) {
      fence = { character: opening[1][0], length: opening[1].length };
      continue;
    }
    const h2 = visible.match(/^ {0,3}##[ \\t]+(.+?)[ \\t]*#*[ \\t]*$/);
    if (h2) {
      current = h2[1].trim() === heading ? [] : null;
      if (current) sections.push(current);
      continue;
    }
    if (current) current.push(visible);
  }
  return sections;
};
const contractNonCodeLines = [];
let contractFence = null;
for (const line of source.split(/\r?\n/)) {
  if (contractFence) {
    const closing = new RegExp(`^ {0,3}${contractFence.character}{${contractFence.length},}[ \\t]*$`);
    if (closing.test(line)) contractFence = null;
    continue;
  }
  const opening = line.match(/^ {0,3}(`{3,}|~{3,})/);
  if (opening) {
    contractFence = { character: opening[1][0], length: opening[1].length };
    continue;
  }
  contractNonCodeLines.push(line.replace(/(`+)(.*?)\1/g, ''));
}
if (contractNonCodeLines.join('\n').includes('<')) reject('domain contract must not contain raw HTML or markup outside code examples');
// Draft defers domain fields, not the common Markdown structure checks.
if (status === 'Draft') process.exit(failed ? 1 : 0);
const concrete = value => {
  const trimmed = value.trim();
  return trimmed === value && /[\p{L}\p{N}]/u.test(value) && !/(^|\W)(TODO|TBD|Pending|N\/A)(\W|$)/i.test(value);
};
const metadata = new Map();
for (const line of source.split(/\r?\n/).slice(1)) {
  if (line.startsWith('## ')) break;
  const separator = line.indexOf(': ');
  if (separator > 0) metadata.set(line.slice(0, separator), line.slice(separator + 2));
}
const section = heading => {
  const lines = source.split(/\r?\n/);
  const result = [];
  let inside = false;
  let fence = null;
  for (const line of lines) {
    if (fence) {
      if (inside) result.push(line);
      const closing = new RegExp(`^ {0,3}${fence.character}{${fence.length},}[ \\t]*$`);
      if (closing.test(line)) fence = null;
      continue;
    }
    const opening = line.match(/^ {0,3}(`{3,}|~{3,})/);
    if (opening) {
      if (inside) result.push(line);
      fence = { character: opening[1][0], length: opening[1].length };
      continue;
    }
    if (!inside) {
      if (line === heading) inside = true;
      continue;
    }
    if (/^ {0,3}##(?:[ \\t]+|$)/.test(line)) break;
    result.push(line);
  }
  return result;
};
const acceptedAdr = adrSource => {
  const visibleLines = [];
  let fence = null;
  for (const line of adrSource.split(/\r?\n/)) {
    if (fence) {
      const closing = new RegExp(`^ {0,3}${fence.character}{${fence.length},}[ \\t]*$`);
      if (closing.test(line)) fence = null;
      visibleLines.push('');
      continue;
    }
    const opening = line.match(/^ {0,3}(`{3,}|~{3,})/);
    if (opening) {
      fence = { character: opening[1][0], length: opening[1].length };
      visibleLines.push('');
      continue;
    }
    if (line.replace(/(`+)(.*?)\1/g, '').includes('<')) return false;
    visibleLines.push(line);
  }
  const statusHeadings = [];
  for (let index = 0; index < visibleLines.length; index++) {
    if (visibleLines[index] === '## Status') statusHeadings.push(index);
  }
  if (statusHeadings.length !== 1) return false;
  const start = statusHeadings[0] + 1;
  let end = visibleLines.length;
  for (let index = start; index < visibleLines.length; index++) {
    if (visibleLines[index].startsWith('## ')) { end = index; break; }
  }
  return visibleLines.slice(start, end).join('\n').trim() === 'Accepted';
};
const readme = fs.readFileSync(path.join(domainRoot, 'README.md'), 'utf8');
const documentsSections = visibleH2Sections(readme, 'Documents');
if (documentsSections.length !== 1) reject('domain catalog must contain exactly one visible top-level Documents section');
const documents = (documentsSections[0] || []).join('\n');
const catalogEntries = [...documents.matchAll(/^\| \[([^\]]+)\]\(([^)]+)\.md\) \|/gm)].map(match => ({ name: match[1], slug: match[2] }));
const catalogSet = new Set(catalogEntries.map(entry => entry.slug));
const rawAffected = metadata.get('Affected domains') || '';
const affected = rawAffected.split(',').map(value => value.trim()).filter(Boolean);
const uniqueAffected = new Set(affected);
const none = affected.length === 1 && affected[0] === 'none';
if (affected.length === 0) reject('Affected domains requires canonical domain slugs or none');
if (uniqueAffected.size !== affected.length) reject('Affected domains must not contain duplicate domain slugs');
if (affected.includes('none') && !none) reject('Affected domains none cannot be combined with domain slugs');
for (const domain of affected) {
  if (domain !== 'none' && !catalogSet.has(domain)) reject(`invalid affected domain: ${domain}`);
}

const impact = section('## Domain Impact');
const impactLabels = impact.filter(line => /^(Domain references:|Handoff impact:|Deviations:|No affected domain reason:|CBT impact:)/.test(line));
const expectedImpactLabels = ['Domain references:', 'Handoff impact:', 'Deviations:', 'No affected domain reason:', 'CBT impact:'];
if (JSON.stringify(impactLabels.map(line => line.split(':')[0] + ':')) !== JSON.stringify(expectedImpactLabels)) {
  reject('Domain Impact fields must match the canonical set and order exactly once');
}
const sliceBetween = (startLabel, endLabel) => {
  const start = impact.findIndex(line => line === startLabel);
  const end = impact.findIndex(line => line.startsWith(endLabel));
  return start >= 0 && end > start ? impact.slice(start + 1, end).filter(Boolean) : [];
};
const referenceLines = sliceBetween('Domain references:', 'Handoff impact:');
const references = referenceLines.map(line => {
  const match = line.match(/^- `([^`]+)`$/);
  if (!match) reject('Domain references must use exact `docs/rules/domains/<file>.md` bullets');
  return match && match[1];
}).filter(Boolean);
const expectedReferences = ['docs/rules/domains/README.md', ...affected.filter(domain => domain !== 'none').map(domain => `docs/rules/domains/${domain}.md`)];
if (references.length !== new Set(references).size || references.length !== expectedReferences.length || expectedReferences.some(value => !references.includes(value))) {
  reject('Domain references must exactly include README.md and every affected domain document once');
}

const handoffLines = sliceBetween('Handoff impact:', 'Deviations:');
if (handoffLines.length === 0) reject('Handoff impact requires at least one canonical bullet');
const noneHandoff = handoffLines.length === 1 && /^- None: /.test(handoffLines[0]);
if (noneHandoff) {
  const reason = handoffLines[0].slice('- None: '.length);
  if (!concrete(reason)) reject('Handoff impact None requires a concrete reason');
} else {
  for (const line of handoffLines) {
    const match = line.match(/^- ([a-z0-9-]+) -> ([a-z0-9-]+): (.+)$/);
    if (!match) { reject('Handoff impact must use source -> target: concrete impact'); continue; }
    const [, from, to, description] = match;
    if (!catalogSet.has(from) || !catalogSet.has(to)) reject('Handoff impact endpoints must be canonical domain slugs');
    if (!uniqueAffected.has(from) || !uniqueAffected.has(to)) reject('Handoff impact endpoints must both be listed in Affected domains');
    if (!concrete(description)) reject('Handoff impact requires a concrete description');
  }
}

const deviationLines = sliceBetween('Deviations:', 'No affected domain reason:');
if (deviationLines.length === 0) reject('Deviations requires one or more canonical bullets');
if (!(deviationLines.length === 1 && deviationLines[0] === '- None')) {
  for (const line of deviationLines) {
    const match = line.match(/^- ([a-z0-9-]+): (.+) \| Reason: (.+) \| Authority: (.+)$/);
    if (!match) { reject('Deviations must use domain: decision | Reason: reason | Authority: reference'); continue; }
    const [, domain, decision, reason, authorityRaw] = match;
    const authority = authorityRaw.replace(/^`|`$/g, '');
    if (!uniqueAffected.has(domain)) reject('Deviation domain must be listed in Affected domains');
    if (!concrete(decision) || !concrete(reason)) reject('Deviation decision and reason must be concrete');
    if (authority !== 'this spec') {
      if (!/^docs\/decisions\/[a-z0-9]+(?:-[a-z0-9]+)*\.md$/.test(authority)) {
        reject('Deviation Authority must be this spec or an accepted ADR path');
      } else {
        const authorityPath = path.join(root, authority);
        if (!fs.existsSync(authorityPath) || !acceptedAdr(fs.readFileSync(authorityPath, 'utf8'))) {
          reject(`Deviation Authority must reference an accepted ADR: ${authority}`);
        }
      }
    }
  }
}

const fieldLine = prefix => impact.find(line => line.startsWith(prefix))?.slice(prefix.length) || '';
const noDomainReason = fieldLine('No affected domain reason: ');
if (none) {
  if (!concrete(noDomainReason)) reject('Affected domains none requires a concrete No affected domain reason');
} else if (noDomainReason !== 'N/A') {
  reject('No affected domain reason must be N/A when domains are affected');
}
const cbtImpact = fieldLine('CBT impact: ');
if (/(confidence threshold|promotion gate|access entitlement)/i.test(impact.join('\n'))) {
  reject('CBT impact must not redefine CBT as a confidence threshold, promotion gate or access entitlement');
}
if (/^Not applicable: /.test(cbtImpact)) {
  if (!concrete(cbtImpact.slice('Not applicable: '.length))) reject('CBT impact Not applicable requires a concrete reason');
} else {
  for (const term of ['Caption', 'Body', 'Visible Text', 'coverage', 'provenance']) {
    if (!cbtImpact.includes(term)) reject(`CBT impact must mention ${term} when applicable`);
  }
  if (!concrete(cbtImpact)) reject('CBT impact must be concrete');
}

if (failed) process.exitCode = 1;
JS
  then
    :
  elif [ ! -s "$diagnostics_file" ]; then
    error "${file#$ROOT_DIR/}: domain contract validator process failed without a diagnostic"
  else
    while IFS= read -r diagnostic; do
      [ -n "$diagnostic" ] && error "$diagnostic"
    done <"$diagnostics_file"
  fi
  rm -f "$diagnostics_file"
}

require_ready_contract() {
  local file="$1"
  local profile="${2:-domain}"
  require_non_todo "$file" "Owner"
  require_non_todo "$file" "Related issue"
  require_non_todo "$file" "Surfaces"
  if [ "$profile" = "legacy" ]; then
    require_non_todo "$file" "Domains"
  else
    require_non_todo "$file" "Affected domains"
  fi

  local heading content
  for heading in \
    "## Intent" \
    "## Scope" \
    "## Non-goals" \
    "## Requirements" \
    "## API / Data / UI Contract" \
    "## Implementation Plan" \
    "## Work Items" \
    "## Acceptance Criteria" \
    "## Verification Plan"; do
    require_meaningful_section "$file" "$heading"
    require_concrete_section_content "$file" "$heading"
    content="$(section_content "$file" "$heading")"
    if contains_placeholder <<<"$content"; then
      error "${file#$ROOT_DIR/}: $heading still contains TODO or TBD"
    fi
  done
  validate_implementation_plan "$file"

  local open_decisions blocking blocking_count
  open_decisions="$(section_content "$file" "## Open Decisions")"
  blocking_count="$(printf '%s\n' "$open_decisions" | grep -Ec '^ {0,3}Blocking decisions: ' || true)"
  blocking="$(awk -F': ' '/^Blocking decisions: / { print $2; exit }' <<<"$open_decisions")"
  if [ "$blocking_count" -ne 1 ]; then
    error "${file#$ROOT_DIR/}: Open Decisions requires exactly one Blocking decisions field"
  fi
  if [ "$blocking" != "No" ]; then
    error "${file#$ROOT_DIR/}: Ready or later status requires Blocking decisions: No"
  fi
  if grep -Eq '\[ \]' <<<"$open_decisions" ||
    contains_placeholder <<<"$open_decisions"; then
    error "${file#$ROOT_DIR/}: unresolved open decision remains"
  fi
}

require_approved_metadata() {
  local file="$1"
  if [ "$(field_value "$file" "Approval")" != "Approved" ]; then
    error "${file#$ROOT_DIR/}: Approval must be Approved"
  fi
  require_actor "$file" "Approved by"
  require_timestamp "$file" "Approved at"
  require_concrete_field "$file" "Approval reference"
  require_field_order "$file" "Created at" "Approved at"
}

validate_execution_metadata() {
  local file="$1"
  local change_class="$2"
  local status="$3"
  local execution_approval
  execution_approval="$(field_value "$file" "Execution approval")"

  if [ "$change_class" = "high-risk" ]; then
    if [ "$execution_approval" != "Pending" ]; then
      error "${file#$ROOT_DIR/}: high-risk spec Execution approval must remain Pending until post-merge execution record"
    fi
    if [ "$status" != "Draft" ]; then
      require_concrete_field "$file" "Execution scope"
    fi
    require_exact_field "$file" "Execution approved by" "N/A" "execution approval"
    require_exact_field "$file" "Execution approved at" "N/A" "execution approval"
    require_exact_field "$file" "Execution command" "N/A" "execution approval"
  else
    if [ "$execution_approval" != "Not required" ]; then
      error "${file#$ROOT_DIR/}: $change_class Execution approval must be Not required"
    fi
    for field in "Execution approved by" "Execution approved at" "Execution scope" "Execution command"; do
      if [ "$(field_value "$file" "$field")" != "N/A" ]; then
        error "${file#$ROOT_DIR/}: $field must be N/A when execution approval is not required"
      fi
    done
  fi
}

change_class_rank() {
  case "$1" in
    feature) printf '1\n' ;;
    contract) printf '2\n' ;;
    high-risk) printf '3\n' ;;
    *) printf '0\n' ;;
  esac
}

validate_surfaces() {
  local file="$1"
  local status="$2"
  local change_class="$3"
  local raw surface surface_count=0 required_rank=0 surface_rank declared_rank required_class
  raw="$(field_value "$file" "Surfaces")"
  if [ "$raw" = "TODO" ] && [ "$status" = "Draft" ]; then
    return
  fi
  while IFS= read -r surface; do
    surface="$(printf '%s' "$surface" | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')"
    [ -n "$surface" ] || continue
    surface_count=$((surface_count + 1))
    case "$surface" in
      backend|web|native|repository) surface_rank=1 ;;
      shared) surface_rank=2 ;;
      infra) surface_rank=3 ;;
      *) error "${file#$ROOT_DIR/}: invalid surface: $surface" ;;
    esac
    if [ "${surface_rank:-0}" -gt "$required_rank" ]; then
      required_rank="$surface_rank"
    fi
    surface_rank=0
  done < <(printf '%s\n' "$raw" | tr ',' '\n')
  if [ "$surface_count" -eq 0 ]; then
    error "${file#$ROOT_DIR/}: Surfaces requires at least one value"
  fi

  declared_rank="$(change_class_rank "$change_class")"
  if [ "$declared_rank" -gt 0 ] && [ "$declared_rank" -lt "$required_rank" ]; then
    case "$required_rank" in
      2) required_class="contract" ;;
      3) required_class="high-risk" ;;
      *) required_class="feature" ;;
    esac
    error "${file#$ROOT_DIR/}: Change class $change_class is below $required_class minimum required by Surfaces: $raw"
  fi
}

require_implemented_metadata() {
  local file="$1"
  local implementation_ref implementation_commit implementation_commit_at verification base_ref base_commit command_count result_count
  local result_key_count base_key_count
  implementation_ref="$(field_value "$file" "Implementation ref")"
  if ! printf '%s' "$implementation_ref" | grep -Eq '^[0-9a-f]{40}$'; then
    error "${file#$ROOT_DIR/}: Implementation ref must be a full 40-character trusted integration commit SHA"
  else
    implementation_commit="$implementation_ref"
    if ! implementation_commit="$(git rev-parse --verify "$implementation_commit^{commit}" 2>/dev/null)"; then
      error "${file#$ROOT_DIR/}: Implementation ref does not resolve to a commit: $implementation_ref"
    else
      if ! git merge-base --is-ancestor "$implementation_commit" HEAD; then
        error "${file#$ROOT_DIR/}: Implementation ref must be an ancestor of current HEAD"
      fi
      implementation_commit_at="$(git show -s --format=%cI "$implementation_commit")"
      require_value_order "$file" "Approved at" "$(field_value "$file" "Approved at")" \
        "Implementation ref commit time" "$implementation_commit_at"
    fi
  fi

  verification="$(section_content "$file" "## Verification Results")"
  result_key_count="$(printf '%s\n' "$verification" | grep -Ec '^Result: ' || true)"
  base_key_count="$(printf '%s\n' "$verification" | grep -Ec '^Base ref: ' || true)"
  if [ "$result_key_count" -ne 1 ] || [ "$base_key_count" -ne 1 ]; then
    error "${file#$ROOT_DIR/}: Verification Results requires exactly one Result and Base ref"
  fi
  if [ "$(awk -F': ' '/^Result: / { print $2; exit }' <<<"$verification")" != "Pass" ]; then
    error "${file#$ROOT_DIR/}: Implemented or Reviewed requires Verification Results Result: Pass"
  fi
  if contains_placeholder <<<"$verification" || grep -Eq '(^|[^[:alnum:]_])Pending([^[:alnum:]_]|$)' <<<"$verification"; then
    error "${file#$ROOT_DIR/}: Verification Results still contains a placeholder or Pending"
  fi
  base_ref="$(awk -F': ' '/^Base ref: / { print $2; exit }' <<<"$verification")"
  if is_todo_or_empty "$base_ref" || [ "$base_ref" = "N/A" ]; then
    error "${file#$ROOT_DIR/}: Verification Results requires a concrete Base ref"
  elif ! printf '%s' "$base_ref" | grep -Eq '^[0-9a-f]{40}$' \
    || ! base_commit="$(git rev-parse --verify "$base_ref^{commit}" 2>/dev/null)" \
    || [ "$base_commit" != "$base_ref" ]; then
    error "${file#$ROOT_DIR/}: Verification Results Base ref must be a full 40-character commit SHA"
  elif [ -n "${implementation_commit:-}" ] && [ "$base_commit" != "$implementation_commit" ]; then
    error "${file#$ROOT_DIR/}: Verification Results Base ref must equal Implementation ref"
  fi

  command_count="$(printf '%s\n' "$verification" | grep -Ec '^- Command: [^[:space:]].*' || true)"
  result_count="$(printf '%s\n' "$verification" | grep -Ec '^  - Result: Pass$' || true)"
  if [ "$command_count" -eq 0 ] || [ "$command_count" -ne "$result_count" ]; then
    error "${file#$ROOT_DIR/}: each Verification Results command requires an explicit Pass result"
  fi
  if grep -E '^  - Result: ' <<<"$verification" | grep -v '^  - Result: Pass$' >/dev/null; then
    error "${file#$ROOT_DIR/}: every recorded verification command must pass"
  fi
  if grep -Ev '^(Result: Pass|Base ref: [^[:space:]].*|- Command: [^[:space:]].*|  - Result: Pass|[[:space:]]*)$' <<<"$verification" \
    | grep . >/dev/null; then
    error "${file#$ROOT_DIR/}: Verification Results must use the canonical final evidence schema"
  fi
}

require_verification_review() {
  local file="$1"
  local review verdict acceptance ac_ids ac_id evidence_count verdict_count
  review="$(section_content "$file" "## Verification Review")"
  verdict_count="$(printf '%s\n' "$review" | grep -Ec '^Verdict: ' || true)"
  verdict="$(awk -F': ' '/^Verdict: / { print $2; exit }' <<<"$review")"
  if [ "$verdict_count" -ne 1 ]; then
    error "${file#$ROOT_DIR/}: Verification Review requires exactly one Verdict"
  fi
  if [ "$verdict" != "Pass" ]; then
    error "${file#$ROOT_DIR/}: Reviewed status requires Verification Review Verdict: Pass"
  fi
  if contains_placeholder <<<"$review" || grep -Eq '(^|[^[:alnum:]_])Pending([^[:alnum:]_]|$)' <<<"$review"; then
    error "${file#$ROOT_DIR/}: Verification Review still contains a placeholder or Pending"
  fi

  acceptance="$(section_content "$file" "## Acceptance Criteria")"
  ac_ids="$(printf '%s\n' "$acceptance" | sed -nE 's/^- \[[xX]\] (AC[0-9]+)( \(closure\))?:.*/\1/p')"
  evidence_count="$(printf '%s\n' "$review" | grep -Ec '^- AC[0-9]+: Pass - [^[:space:]].*' || true)"
  if [ "$evidence_count" -ne "$(printf '%s\n' "$ac_ids" | grep -c . || true)" ]; then
    error "${file#$ROOT_DIR/}: Verification Review must contain one Pass evidence line per AC"
  fi
  while IFS= read -r ac_id; do
    [ -n "$ac_id" ] || continue
    if ! grep -Eq "^- ${ac_id}: Pass - [^[:space:]].*" <<<"$review"; then
      error "${file#$ROOT_DIR/}: missing Pass evidence for $ac_id"
    fi
  done <<EOF
$ac_ids
EOF
  if grep -Ev '^(Verdict: Pass|- AC[0-9]+: Pass - [^[:space:]].*|[[:space:]]*)$' <<<"$review" \
    | grep . >/dev/null; then
    error "${file#$ROOT_DIR/}: Verification Review must use the canonical final evidence schema"
  fi
}

require_reviewed_metadata() {
  local file="$1"
  local implementation_ref implementation_commit_at
  if [ "$(field_value "$file" "Review result")" != "Pass" ]; then
    error "${file#$ROOT_DIR/}: Reviewed status requires Review result: Pass"
  fi
  require_actor "$file" "Reviewed by"
  require_timestamp "$file" "Reviewed at"
  implementation_ref="$(field_value "$file" "Implementation ref")"
  implementation_ref="${implementation_ref#WORKTREE@}"
  if git rev-parse --verify --quiet "$implementation_ref^{commit}" >/dev/null; then
    implementation_commit_at="$(git show -s --format=%cI "$implementation_ref")"
    require_value_order "$file" "Implementation ref commit time" "$implementation_commit_at" \
      "Reviewed at" "$(field_value "$file" "Reviewed at")"
  fi
  require_verification_review "$file"
}

validate_review_file() {
  local review_file="$1"
  local spec_file="$2"
  local slug="$3"
  local change_class="$4"
  local field heading content duplicate_keys review_base_value review_base_commit verification_base_ref verification_base_commit verification_section implementation_commit

  validate_artifact_metadata_shape "$review_file" review
  validate_canonical_h2_set "$review_file" "${review_headings[@]}"

  duplicate_keys="$(duplicate_metadata_keys "$review_file")"
  if [ -n "$duplicate_keys" ]; then
    error "${review_file#$ROOT_DIR/}: duplicate metadata keys: $duplicate_keys"
  fi

  for field in \
    "Status" \
    "Result" \
    "Feature slug" \
    "Change class" \
    "Reviewed by" \
    "Reviewed at" \
    "Base ref" \
    "Implementation ref" \
    "Execution approval checked" \
    "Execution command checked"; do
    if [ -z "$(field_value "$review_file" "$field")" ]; then
      error "${review_file#$ROOT_DIR/}: missing metadata field: $field"
    fi
  done

  if [ "$(field_value "$review_file" "Status")" != "Complete" ]; then
    error "${review_file#$ROOT_DIR/}: review Status must be Complete"
  fi
  if [ "$(field_value "$review_file" "Result")" != "Pass" ]; then
    error "${review_file#$ROOT_DIR/}: review Result must be Pass"
  fi
  if [ "$(field_value "$review_file" "Feature slug" | tr -d '`')" != "$slug" ]; then
    error "${review_file#$ROOT_DIR/}: Feature slug must match $slug"
  fi
  if [ "$(field_value "$review_file" "Change class")" != "$change_class" ]; then
    error "${review_file#$ROOT_DIR/}: Change class must match $change_class"
  fi
  if [ "$(field_value "$review_file" "Implementation ref")" != "$(field_value "$spec_file" "Implementation ref")" ]; then
    error "${review_file#$ROOT_DIR/}: Implementation ref must match spec"
  fi
  if [ "$(field_value "$review_file" "Reviewed by")" != "$(field_value "$spec_file" "Reviewed by")" ]; then
    error "${review_file#$ROOT_DIR/}: Reviewed by must match spec"
  fi
  if [ "$(field_value "$review_file" "Reviewed at")" != "$(field_value "$spec_file" "Reviewed at")" ]; then
    error "${review_file#$ROOT_DIR/}: Reviewed at must match spec"
  fi
  if [ "$(field_value "$review_file" "Execution approval checked")" != "$(field_value "$spec_file" "Execution approval")" ]; then
    error "${review_file#$ROOT_DIR/}: Execution approval checked must match spec"
  fi
  if [ "$(field_value "$review_file" "Execution command checked")" != "$(field_value "$spec_file" "Execution command")" ]; then
    error "${review_file#$ROOT_DIR/}: Execution command checked must match spec"
  fi
  require_actor "$review_file" "Reviewed by"
  require_timestamp "$review_file" "Reviewed at"
  require_non_todo "$review_file" "Base ref"
  review_base_value="$(field_value "$review_file" "Base ref")"
  if ! printf '%s' "$review_base_value" | grep -Eq '^[0-9a-f]{40}$' \
    || ! review_base_commit="$(git rev-parse --verify "$review_base_value^{commit}" 2>/dev/null)" \
    || [ "$review_base_commit" != "$review_base_value" ]; then
    error "${review_file#$ROOT_DIR/}: Base ref must be a full 40-character commit SHA"
  else
    implementation_commit="$(field_value "$spec_file" "Implementation ref")"
    if git rev-parse --verify --quiet "$implementation_commit^{commit}" >/dev/null \
      && [ "$review_base_commit" != "$implementation_commit" ]; then
      error "${review_file#$ROOT_DIR/}: Base ref must equal Implementation ref"
    fi
    verification_section="$(section_content "$spec_file" "## Verification Results")"
    verification_base_ref="$(awk -F': ' '/^Base ref: / { print $2; exit }' <<<"$verification_section")"
    if verification_base_commit="$(git rev-parse --verify "$verification_base_ref^{commit}" 2>/dev/null)" \
      && [ "$review_base_commit" != "$verification_base_commit" ]; then
      error "${review_file#$ROOT_DIR/}: Base ref must resolve to the spec Verification Results Base ref"
    fi
  fi

  for heading in "${review_headings[@]}"; do
    heading_count="$(normalized_heading_count "$review_file" "$heading")"
    if [ "$heading_count" -ne 1 ]; then
      error "${review_file#$ROOT_DIR/}: heading must occur exactly once: $heading"
      continue
    fi
    require_meaningful_section "$review_file" "$heading"
    content="$(section_content "$review_file" "$heading")"
    if contains_placeholder <<<"$content" || grep -Eq '(^|[^[:alnum:]_])Pending([^[:alnum:]_]|$)' <<<"$content"; then
      error "${review_file#$ROOT_DIR/}: $heading still contains a placeholder or Pending"
    fi
  done
}

for command_name in git node; do
  if ! command -v "$command_name" >/dev/null 2>&1; then
    echo "error: $command_name is required for spec validation" >&2
    exit 1
  fi
done

for required_file in "${required_files[@]}"; do
  if [ ! -f "$required_file" ] || [ -L "$required_file" ] || [ -x "$required_file" ]; then
    error "required harness file not found: ${required_file#$ROOT_DIR/}"
  fi
done
case "$DOMAIN_ROOT" in
  "$ROOT_DIR"/*) domain_relative_root="${DOMAIN_ROOT#$ROOT_DIR/}" ;;
  *)
    error "domain catalog must remain inside the repository root: $DOMAIN_ROOT"
    domain_relative_root=""
    ;;
esac
if [ -n "$domain_relative_root" ]; then
  while IFS= read -r -d '' domain_control_relative; do
    validate_semantic_control_source "$ROOT_DIR/$domain_control_relative"
  done < <(
    {
      git ls-tree -r --name-only -z "$BASE_REF" -- "$domain_relative_root" 2>/dev/null || true
      git ls-tree -r --name-only -z HEAD -- "$domain_relative_root" 2>/dev/null || true
      git ls-files -z -- "$domain_relative_root" 2>/dev/null || true
      (cd "$ROOT_DIR" && find "$domain_relative_root" -maxdepth 1 -type f -name '*.md' -print0 2>/dev/null)
    } | node -e '
      const fs = require("fs");
      const raw = fs.readFileSync(0);
      const paths = raw.length === 0 ? [] : raw.toString("utf8").split("\0").filter(Boolean);
      const unique = [...new Set(paths.filter((path) => path.endsWith(".md")))].sort();
      if (unique.length) process.stdout.write(`${unique.join("\0")}\0`);
    '
  )
fi
validate_semantic_control_source "$SPEC_ROOT/templates/spec.template.md"
validate_semantic_control_source "$SPEC_ROOT/templates/review.template.md"
validate_domain_catalog
if [ -f "$SPEC_ROOT/templates/spec.template.md" ] && [ ! -L "$SPEC_ROOT/templates/spec.template.md" ]; then
  validate_artifact_metadata_shape "$SPEC_ROOT/templates/spec.template.md" spec domain
  validate_canonical_h2_set "$SPEC_ROOT/templates/spec.template.md" "${domain_spec_headings[@]}"
fi
if [ -f "$SPEC_ROOT/templates/review.template.md" ] && [ ! -L "$SPEC_ROOT/templates/review.template.md" ]; then
  validate_artifact_metadata_shape "$SPEC_ROOT/templates/review.template.md" review
  validate_canonical_h2_set "$SPEC_ROOT/templates/review.template.md" "${review_headings[@]}"
fi
if [ ! -d "$FEATURE_ROOT" ]; then
  error "feature spec directory not found: ${FEATURE_ROOT#$ROOT_DIR/}"
fi
if [ -L "$FEATURE_ROOT" ]; then
  error "feature spec directory must not be a symbolic link: ${FEATURE_ROOT#$ROOT_DIR/}"
fi

case "$FEATURE_ROOT" in
  "$ROOT_DIR"/*) feature_relative_root="${FEATURE_ROOT#$ROOT_DIR/}" ;;
  *)
    error "feature spec directory must remain inside the repository root: $FEATURE_ROOT"
    feature_relative_root=""
    ;;
esac
if [ -z "$DOCUMENT_INVENTORY" ]; then
if [ -n "$feature_relative_root" ]; then
  while IFS= read -r -d '' artifact_source_path; do
    case "$artifact_source_path" in
      docs/specs/features/*/spec.md)
        if ! changed_index_matches_worktree "$artifact_source_path"; then
          error "$artifact_source_path: committed or staged spec content must match its worktree snapshot"
        fi
        ;;
      docs/specs/features/*/review.md)
        if ! changed_index_matches_worktree "$artifact_source_path"; then
          error "$artifact_source_path: committed or staged review content must match its worktree snapshot"
        fi
        ;;
      docs/specs/features/*/work-items/*.md|docs/specs/features/.gitkeep)
        if ! changed_index_matches_worktree "$artifact_source_path"; then
          error "$artifact_source_path: committed or staged feature artifact must match its worktree snapshot"
        fi
        ;;
      *)
        error "$artifact_source_path: non-canonical feature spec tree entry exists in base, HEAD, index or worktree"
        ;;
    esac
  done < <(
    {
      git ls-tree -r --name-only -z "$BASE_REF" -- "$feature_relative_root" 2>/dev/null || true
      git ls-tree -r --name-only -z HEAD -- "$feature_relative_root" 2>/dev/null || true
      git ls-files -z -- "$feature_relative_root" 2>/dev/null || true
      (cd "$ROOT_DIR" && find "$feature_relative_root" -type f -name '*.md' -print0 2>/dev/null)
    } | node -e '
      const fs = require("fs");
      const raw = fs.readFileSync(0);
      const paths = raw.length === 0 ? [] : raw.toString("utf8").split("\0").filter(Boolean);
      const unique = [...new Set(paths)].sort();
      if (unique.length) process.stdout.write(`${unique.join("\0")}\0`);
    '
  )
fi

while IFS= read -r symlink_artifact; do
  [ -n "$symlink_artifact" ] || continue
  error "feature spec tree must not contain symbolic links: ${symlink_artifact#$ROOT_DIR/}"
done < <(find "$FEATURE_ROOT" -mindepth 1 -type l 2>/dev/null | sort)

while read -r indexed_mode indexed_object indexed_stage indexed_path; do
  [ -n "${indexed_path:-}" ] || continue
  case "$indexed_path" in
    docs/specs/features/*)
      if [ "$indexed_mode" != "100644" ]; then
        error "$indexed_path: feature spec tree entries must use Git mode 100644"
      fi
      ;;
  esac
done < <(git ls-files --stage -- docs/specs/features 2>/dev/null || true)

if [ -d "$FEATURE_ROOT" ] && [ ! -L "$FEATURE_ROOT" ]; then
  while IFS= read -r feature_entry; do
    [ -n "$feature_entry" ] || continue
    feature_relative="${feature_entry#$FEATURE_ROOT/}"

    if [ "$feature_relative" = ".gitkeep" ]; then
      if [ ! -f "$feature_entry" ] || [ -L "$feature_entry" ] || [ -x "$feature_entry" ]; then
        error "${feature_entry#$ROOT_DIR/}: feature tree .gitkeep must be a regular non-executable file"
      fi
      continue
    fi

    if printf '%s' "$feature_relative" | grep -Eq '^[a-z0-9]+(-[a-z0-9]+)*$'; then
      if [ ! -d "$feature_entry" ] || [ -L "$feature_entry" ]; then
        error "${feature_entry#$ROOT_DIR/}: canonical feature slug entry must be a regular directory"
      fi
      continue
    fi

    if printf '%s' "$feature_relative" | grep -Eq '^[a-z0-9]+(-[a-z0-9]+)*/work-items$'; then
      if [ ! -d "$feature_entry" ] || [ -L "$feature_entry" ]; then
        error "${feature_entry#$ROOT_DIR/}: work-items must be a regular directory"
      fi
      sibling_spec="$(dirname "$feature_entry")/spec.md"
      if [ ! -f "$sibling_spec" ] || [ -L "$sibling_spec" ] || [ -x "$sibling_spec" ]; then
        error "${feature_entry#$ROOT_DIR/}: work-items requires a sibling regular spec.md"
      fi
      continue
    fi

    if printf '%s' "$feature_relative" | grep -Eq '^[a-z0-9]+(-[a-z0-9]+)*/(spec|review)\.md$'; then
      if [ ! -f "$feature_entry" ] || [ -L "$feature_entry" ] || [ -x "$feature_entry" ]; then
        error "${feature_entry#$ROOT_DIR/}: feature artifacts must be regular non-executable files"
        continue
      fi
      if grep -Eq '/review\.md$' <<<"$feature_relative"; then
        sibling_spec="$(dirname "$feature_entry")/spec.md"
        if [ ! -f "$sibling_spec" ] || [ -L "$sibling_spec" ] || [ -x "$sibling_spec" ]; then
          error "${feature_entry#$ROOT_DIR/}: review.md requires a sibling regular spec.md"
        fi
      fi
      continue
    fi

    if printf '%s' "$feature_relative" | grep -Eq '^[a-z0-9]+(-[a-z0-9]+)*/work-items/[a-z0-9]+(-[a-z0-9]+)*\.md$'; then
      if [ ! -f "$feature_entry" ] || [ -L "$feature_entry" ] || [ -x "$feature_entry" ]; then
        error "${feature_entry#$ROOT_DIR/}: work-item artifacts must be regular non-executable files"
      fi
      sibling_spec="$(dirname "$(dirname "$feature_entry")")/spec.md"
      if [ ! -f "$sibling_spec" ] || [ -L "$sibling_spec" ] || [ -x "$sibling_spec" ]; then
        error "${feature_entry#$ROOT_DIR/}: work item requires a sibling regular spec.md"
      fi
      continue
    fi

    error "${feature_entry#$ROOT_DIR/}: non-canonical feature spec tree entry"
  done < <(find "$FEATURE_ROOT" -mindepth 1 -print 2>/dev/null | sort)
fi

if [ "$SKIP_BASE_REVIEWED" = "1" ] && [ -z "$CHANGED_PATHS_DATASET" ]; then
  if ! git rev-parse --verify --quiet "$BASE_REF^{commit}" >/dev/null; then
    error "base ref not found for opaque Reviewed validation: $BASE_REF"
  else
    while IFS= read -r base_spec_path; do
      [ -n "$base_spec_path" ] || continue
      grep -Eq '^docs/specs/features/[a-z0-9]+(-[a-z0-9]+)*/spec\.md$' <<<"$base_spec_path" || continue
      base_status="$(field_value_at_ref "$BASE_REF" "$base_spec_path" Status)"
      [ "$base_status" = "Reviewed" ] || continue
      feature_path="${base_spec_path%/spec.md}"
      if [ ! -f "$ROOT_DIR/$base_spec_path" ] \
        || ! base_tree_is_exact_in_all_sources "$feature_path"; then
        error "$feature_path: base-Reviewed feature tree is immutable"
      fi
    done < <(git ls-tree -r --name-only "$BASE_REF" -- docs/specs/features 2>/dev/null || true)
  fi
fi

fi

spec_count=0
while IFS= read -r spec_file; do
  [ -n "$spec_file" ] || continue
  relative_path="${spec_file#$ROOT_DIR/}"
  slug="$(basename "$(dirname "$spec_file")")"
  if [ -n "$CHANGED_PATHS_DATASET" ] \
    && ! grep -Fxq "$slug" <<<"$selected_features"; then
    continue
  fi
  if ! changed_index_matches_worktree "$relative_path"; then
    error "$relative_path: committed or staged spec content must match its worktree snapshot"
  fi
  if [ "$SKIP_BASE_REVIEWED" = "1" ] && {
    { [ -n "$DOCUMENT_INVENTORY" ] && grep -Fxq "$relative_path" <<<"$opaque_features"; } \
    || { [ -z "$DOCUMENT_INVENTORY" ] && git cat-file -e "$BASE_REF:$relative_path" 2>/dev/null \
      && [ "$(field_value_at_ref "$BASE_REF" "$relative_path" Status)" = "Reviewed" ]; }; }; then
    feature_path="${relative_path%/spec.md}"
    if ! base_tree_is_exact_in_all_sources "$feature_path"; then
      error "$feature_path: base-Reviewed feature tree is immutable"
    else
      echo "skipping opaque Reviewed feature: $feature_path"
    fi
    continue
  fi
  spec_profile="domain"
  if is_legacy_domain_spec "$slug"; then
    spec_profile="legacy"
  fi
  spec_count=$((spec_count + 1))
  echo "checking spec: $relative_path"
  [ ! -x "$spec_file" ] || error "$relative_path: spec artifacts must not be executable"
  validate_artifact_metadata_shape "$spec_file" spec "$spec_profile"
  if [ "$spec_profile" = "legacy" ]; then
    validate_canonical_h2_set "$spec_file" "${legacy_spec_headings[@]}"
    current_spec_headings=("${legacy_spec_headings[@]}")
  else
    current_spec_headings=()
    for heading in "${domain_spec_headings[@]}"; do
      current_spec_headings+=("$heading")
      # Optional notes keep their original position and remain part of the
      # Approved static snapshot. Their body is not an approval gate.
      if [ "$heading" = "## Domain Impact" ] &&
        [ "$(normalized_heading_count "$spec_file" "## Domain Review")" -gt 0 ]; then
        current_spec_headings+=("## Domain Review")
      fi
    done
    validate_canonical_h2_set "$spec_file" "${current_spec_headings[@]}"
  fi

  duplicate_keys="$(duplicate_metadata_keys "$spec_file")"
  if [ -n "$duplicate_keys" ]; then
    error "$relative_path: duplicate metadata keys: $duplicate_keys"
  fi

  spec_domain_field="Affected domains"
  if [ "$spec_profile" = "legacy" ]; then
    spec_domain_field="Domains"
  fi
  for field in \
    "Status" \
    "Change class" \
    "Approval" \
    "Approved by" \
    "Approved at" \
    "Approval reference" \
    "Owner" \
    "Related issue" \
    "Created at" \
    "Feature slug" \
    "Surfaces" \
    "$spec_domain_field" \
    "Implementation ref" \
    "Execution approval" \
    "Execution approved by" \
    "Execution approved at" \
    "Execution scope" \
    "Execution command" \
    "Review required" \
    "Review result" \
    "Reviewed by" \
    "Reviewed at"; do
    if [ -z "$(field_value "$spec_file" "$field")" ]; then
      error "$relative_path: missing metadata field: $field"
    fi
  done

  for heading in "${current_spec_headings[@]}"; do
    heading_count="$(normalized_heading_count "$spec_file" "$heading")"
    if [ "$heading_count" -ne 1 ]; then
      error "$relative_path: heading must occur exactly once: $heading"
    fi
  done

  status="$(field_value "$spec_file" "Status")"
  if ! node "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/spec-validation-contract.mjs" \
    "$ROOT_DIR" "$BASE_REF" "$relative_path"; then
    error "$relative_path: invalid spec validation contract"
  fi
  change_class="$(field_value "$spec_file" "Change class")"
  approval="$(field_value "$spec_file" "Approval")"
  feature_slug="$(field_value "$spec_file" "Feature slug" | tr -d '`')"
  review_required="$(field_value "$spec_file" "Review required")"
  review_result="$(field_value "$spec_file" "Review result")"

  require_non_todo "$spec_file" "Created at"
  require_timestamp "$spec_file" "Created at"

  case "$status" in
    Draft|Ready|Approved|Implemented|Reviewed) ;;
    *) error "$relative_path: invalid Status: $status" ;;
  esac
  case "$change_class" in
    feature|contract|high-risk) ;;
    *) error "$relative_path: invalid Change class: $change_class" ;;
  esac
  case "$approval" in
    Pending|Approved) ;;
    *) error "$relative_path: invalid Approval: $approval" ;;
  esac
  case "$review_result" in
    Pending|Pass|Fail|Partial) ;;
    *) error "$relative_path: invalid Review result: $review_result" ;;
  esac

  if [ "$feature_slug" != "$slug" ]; then
    error "$relative_path: Feature slug '$feature_slug' does not match directory '$slug'"
  fi
  if ! printf '%s' "$slug" | grep -Eq '^[a-z0-9]+(-[a-z0-9]+)*$'; then
    error "$relative_path: feature directory and slug must use lowercase kebab-case"
  fi
  validate_acceptance_criteria "$spec_file" "$status"
  validate_surfaces "$spec_file" "$status" "$change_class"
  validate_execution_metadata "$spec_file" "$change_class" "$status"
  if [ "$spec_profile" = "domain" ]; then
    validate_domain_contract "$spec_file" "$status"
  fi

  if [ "$change_class" = "contract" ] || [ "$change_class" = "high-risk" ]; then
    if [ "$review_required" != "verifier+reviewer" ]; then
      error "$relative_path: Review required must be verifier+reviewer for $change_class"
    fi
  elif [ "$review_required" != "verifier" ] && [ "$review_required" != "verifier+reviewer" ]; then
    error "$relative_path: feature Review required must be verifier or verifier+reviewer"
  fi

  case "$status" in
    Draft)
      if [ -e "$(dirname "$spec_file")/review.md" ]; then
        error "$relative_path: review.md is allowed only for Reviewed specs"
      fi
      require_preapproval_metadata_reset "$spec_file" "$change_class"
      if [ "$approval" != "Pending" ]; then
        error "$relative_path: Draft status requires Approval: Pending"
      fi
      if [ "$review_result" != "Pending" ]; then
        error "$relative_path: Draft status requires Review result: Pending"
      fi
      ;;
    Ready)
      if [ -e "$(dirname "$spec_file")/review.md" ]; then
        error "$relative_path: review.md is allowed only for Reviewed specs"
      fi
      require_ready_contract "$spec_file" "$spec_profile"
      require_preapproval_metadata_reset "$spec_file" "$change_class"
      if [ "$approval" != "Pending" ]; then
        error "$relative_path: Ready status requires Approval: Pending"
      fi
      if [ "$review_result" != "Pending" ]; then
        error "$relative_path: Ready status requires Review result: Pending"
      fi
      ;;
    Approved)
      if [ -e "$(dirname "$spec_file")/review.md" ]; then
        error "$relative_path: review.md is allowed only for Reviewed specs"
      fi
      require_ready_contract "$spec_file" "$spec_profile"
      require_approved_metadata "$spec_file"
      require_preimplementation_metadata_reset "$spec_file"
      if [ "$review_result" != "Pending" ]; then
        error "$relative_path: Approved status requires Review result: Pending"
      fi
      ;;
    Implemented)
      if [ -e "$(dirname "$spec_file")/review.md" ]; then
        error "$relative_path: review.md is allowed only for Reviewed specs"
      fi
      require_ready_contract "$spec_file" "$spec_profile"
      require_approved_metadata "$spec_file"
      require_implemented_metadata "$spec_file"
      ;;
    Reviewed)
      require_ready_contract "$spec_file" "$spec_profile"
      require_approved_metadata "$spec_file"
      require_implemented_metadata "$spec_file"
      if grep -q '^WORKTREE@' <<<"$(field_value "$spec_file" "Implementation ref")"; then
        error "$relative_path: Reviewed status requires a committed Implementation ref"
      fi
      require_reviewed_metadata "$spec_file"
      require_field_order "$spec_file" "Approved at" "Reviewed at"
      if [ "$change_class" = "high-risk" ] \
        && [ "$(field_value "$spec_file" "Execution approval")" = "Approved" ]; then
        require_field_order "$spec_file" "Execution approved at" "Reviewed at"
      fi
      if [ "$review_required" = "verifier+reviewer" ]; then
        if [ "$(normalize_actor "$(field_value "$spec_file" "Approved by")")" \
          = "$(normalize_actor "$(field_value "$spec_file" "Reviewed by")")" ]; then
          error "$relative_path: independent reviewer must differ from approver"
        fi
        review_file="$(dirname "$spec_file")/review.md"
        if [ ! -f "$review_file" ] || [ -L "$review_file" ] || [ -x "$review_file" ]; then
          error "$relative_path: verifier+reviewer Reviewed status requires review.md"
        else
          review_relative="${review_file#$ROOT_DIR/}"
          if ! changed_index_matches_worktree "$review_relative"; then
            error "$review_relative: committed or staged review content must match its worktree snapshot"
          fi
          validate_review_file "$review_file" "$spec_file" "$slug" "$change_class"
        fi
      elif [ -e "$(dirname "$spec_file")/review.md" ]; then
        error "$relative_path: review.md requires Review required: verifier+reviewer"
      fi
      ;;
  esac
done < <(find "$FEATURE_ROOT" -mindepth 2 -maxdepth 2 -type f -name spec.md | sort)

if [ "$failed" -ne 0 ] || [ -e "$DOCUMENT_CACHE/failed" ]; then
  echo "spec validation failed" >&2
  exit 1
fi

echo "spec validation passed ($spec_count feature specs)"
