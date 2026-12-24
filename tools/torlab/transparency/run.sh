#!/bin/sh
set -eu
cd "$(dirname "$0")"
repo=../../..
src="$repo/app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev"
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
javac -d "$d" "$src/transparency/Transparency.java" TransparencyTest.java
java -cp "$d" au.com.whiterabbit.secretsquirrels.mlsdev.transparency.TransparencyTest
