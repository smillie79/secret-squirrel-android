#!/bin/sh
set -eu
cd "$(dirname "$0")"
src=../../../app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/assist
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
java com.sun.tools.javac.Main -d "$d" "$src/Assist.java" "$src/Pickup.java" "$src/Fanout.java" "$src/PublicTest.java" Lab.java
java -cp "$d" au.com.whiterabbit.secretsquirrels.mlsdev.assist.Lab "$d/vectors"
python3 -B check.py "$d/vectors"
