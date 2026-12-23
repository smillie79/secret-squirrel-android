#!/bin/sh
set -eu
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../../.." && pwd)
src="$root/app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/offline"
core="${CORE_SOURCE:-$src/OfflineConnectivity.java}"
if [ -n "${CORE_SOURCE:-}" ] && [ ! -f "$core" ]; then echo "Missing selected core" >&2; exit 1; fi
if [ ! -f "$core" ]; then core="$here/fixture/OfflineConnectivity.java.ref"; fi
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
cp "$core" "$dir/OfflineConnectivity.java"
echo "Using $core" >&2
java com.sun.tools.javac.Main -source 11 -target 11 -Xlint:-options -d "$dir" "$dir/OfflineConnectivity.java" "$src/CompactTrial.java" "$here/CompactTest.java"
java -cp "$dir" au.com.whiterabbit.secretsquirrels.mlsdev.offline.CompactTest "${1:-$here/observed.csv}"
