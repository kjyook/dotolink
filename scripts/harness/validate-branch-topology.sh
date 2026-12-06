#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -ne 0 ]; then
  echo "usage: $0" >&2
  exit 2
fi

ROOT_DIR="${PINPOP_ROOT_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
TRUSTED_ENDPOINT="${PINPOP_TRUSTED_ENDPOINT:-}"
TRUSTED_MAIN="${PINPOP_TRUSTED_MAIN:--}"
BOOTSTRAP_STATE="${PINPOP_BOOTSTRAP_STATE:-}"
PR_BASE_BRANCH="${PINPOP_PR_BASE_BRANCH:-}"
PUSH_BRANCH="${PINPOP_PUSH_BRANCH:-}"
REF_CREATED="${PINPOP_REF_CREATED:-false}"
cd "$ROOT_DIR"

error() {
  echo "error: $*" >&2
  exit 1
}

[ -n "$TRUSTED_ENDPOINT" ] || error "PINPOP_TRUSTED_ENDPOINT is required"
git cat-file -e "$TRUSTED_ENDPOINT^{commit}" 2>/dev/null \
  || error "trusted endpoint does not resolve to a commit"
case "$REF_CREATED" in
  true|false) ;;
  *) error "PINPOP_REF_CREATED must be true or false" ;;
esac

case "$BOOTSTRAP_STATE" in
  initial|established) ;;
  *) error "PINPOP_BOOTSTRAP_STATE must be an exact frozen classification" ;;
esac
if [ -n "$PR_BASE_BRANCH" ]; then
  if [ "$BOOTSTRAP_STATE" = "initial" ]; then
    [ "$PR_BASE_BRANCH" = "main" ] \
      || error "initial bootstrap PR must target main"
  else
    [ "$PR_BASE_BRANCH" = "develop" ] \
      || error "established lifecycle PR must target develop"
  fi
fi

if [ "$REF_CREATED" = "true" ] && [ -z "$PUSH_BRANCH" ]; then
  error "new-branch validation requires PINPOP_PUSH_BRANCH"
fi
if [ "$PUSH_BRANCH" = "develop" ] && [ "$REF_CREATED" = "true" ]; then
  [ "$TRUSTED_MAIN" != "-" ] || error "PINPOP_TRUSTED_MAIN is required for new develop"
  trusted_main="$(git rev-parse --verify refs/remotes/origin/main^{commit} 2>/dev/null)" \
    || error "trusted main ref not found: refs/remotes/origin/main"
  [ "$trusted_main" = "$TRUSTED_MAIN" ] \
    || error "trusted origin/main changed during validation"
  head="$(git rev-parse --verify HEAD^{commit})" || error "HEAD is not a commit"
  [ "$head" = "$trusted_main" ] \
    || error "new develop branch must start at the exact trusted origin/main commit"
fi

echo "branch topology passed"
