#!/usr/bin/env bash
set -Eeuo pipefail

if (($# == 0)); then
	echo 'network-deny wrapper requires a command' >&2
	exit 1
fi

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)"
guard_dir="$(mktemp -d "${TMPDIR:-/tmp}/pinpop-auth-network-deny.XXXXXX")"
trap 'rm -rf "$guard_dir"' EXIT

if [[ -n "${JAVA_HOME:-}" ]]; then
	javac_bin="$JAVA_HOME/bin/javac"
	jar_bin="$JAVA_HOME/bin/jar"
	java_bin="$JAVA_HOME/bin/java"
else
	javac_bin="$(command -v javac)"
	jar_bin="$(command -v jar)"
	java_bin="$(command -v java)"
fi

mkdir -p "$guard_dir/classes"
"$javac_bin" -d "$guard_dir/classes" \
	"$repo_root/scripts/auth/PinPopNonLoopbackHttpGuard.java"
printf 'Manifest-Version: 1.0\nPremain-Class: PinPopNonLoopbackHttpGuard\n\n' \
	> "$guard_dir/MANIFEST.MF"
"$jar_bin" cfm "$guard_dir/non-loopback-http-guard.jar" \
	"$guard_dir/MANIFEST.MF" -C "$guard_dir/classes" .

"$java_bin" -javaagent:"$guard_dir/non-loopback-http-guard.jar" \
	-cp "$guard_dir/classes" PinPopNonLoopbackHttpGuard

PINPOP_AUTH_NETWORK_DENY_AGENT_JAR="$guard_dir/non-loopback-http-guard.jar" \
	PINPOP_AUTH_NETWORK_DENY_INIT_SCRIPT="$repo_root/scripts/auth/non-loopback-network-deny.init.gradle" \
	PINPOP_AUTH_NETWORK_DENY_ACTIVE=true \
		"$@"
