#!/bin/sh
set -eu
cd "$(dirname "$0")"
repo=../../..
src="$repo/app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev"
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
javac -encoding UTF-8 -d "$d" "$src/intl/InternationalEmergency.java" IntlEmergencyTest.java
java -cp "$d" au.com.whiterabbit.secretsquirrels.mlsdev.intl.IntlEmergencyTest
