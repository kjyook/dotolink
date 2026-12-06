#!/usr/bin/env bash
set -euo pipefail
# Use only with a separately approved execution target; policy and provider budget remain enforced.
jar="${PINPOP_RECOMMENDATION_BACKEND_JAR:-}"
if [[ -z "$jar" ]]; then
  task_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
  shopt -s nullglob
  boot_jars=()
  for candidate in "$task_root"/backend/build/libs/*.jar; do
    [[ "$candidate" == *-plain.jar ]] || boot_jars+=("$candidate")
  done
  [[ ${#boot_jars[@]} == 1 ]] || { echo "Set PINPOP_RECOMMENDATION_BACKEND_JAR to the backend boot jar" >&2; exit 2; }
  jar="${boot_jars[0]}"
fi
[[ -f "$jar" ]] || { echo "Backend boot jar missing" >&2; exit 2; }
exec java -Dloader.main=com.pinpop.savedplacecard.bootstrap.recommendation.RecommendationBackfillMain -cp "$jar" org.springframework.boot.loader.launch.PropertiesLauncher "$@"
