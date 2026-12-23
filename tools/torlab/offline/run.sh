#!/bin/sh
set -eu
HERE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT=$(CDPATH= cd -- "$HERE/../../.." && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/classes" "$tmp/data"
javac -source 11 -target 11 -Xlint:-options -d "$tmp/classes" \
  "$ROOT/app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/offline/OfflineConnectivity.java" \
  "$HERE/Lab.java"
(cd "$tmp" && java -cp "$tmp/classes" Lab) > "$tmp/results.txt"
cat "$tmp/results.txt"
grep -q '^334 policy and snapshot assertions passed$' "$tmp/results.txt"
grep -q '^1% carry_skip_known delivered=462 confirmed=334 transfers=1287 duplicate arrivals=0$' "$tmp/results.txt"
grep -q '^5% carry_skip_known delivered=982 confirmed=945 transfers=3303 duplicate arrivals=0$' "$tmp/results.txt"
grep -q '^15% carry_skip_known delivered=1000 confirmed=1000 transfers=3614 duplicate arrivals=0$' "$tmp/results.txt"
verify_out=$(cd "$tmp" && python3 -B "$HERE/verify.py")
printf '%s\n' "$verify_out"
printf '%s\n' "$verify_out" | grep -q '^9000 delivery and receipt outcomes match independent temporal reachability checks$'
