#!/usr/bin/env bash
# Create four distinct route token files for one dev lab pair. Values are never printed.
set -euo pipefail
if [ "$#" -ne 1 ]; then
  echo "usage: $0 OUTPUT_DIR" >&2
  exit 2
fi
out="$1"
umask 077
if [ -e "$out" ] && [ -n "$(ls -A "$out" 2>/dev/null || true)" ]; then
  echo "refusing to overwrite non-empty directory: $out" >&2
  exit 1
fi
mkdir -p "$out"
chmod 700 "$out"
tmp="$out/.bootstrap-$$"
trap 'rm -rf "$tmp"' EXIT
mkdir -m 700 "$tmp"
for name in tor-a tor-b direct-a direct-b; do
  openssl rand -hex 32 > "$tmp/$name"
  chmod 600 "$tmp/$name"
done
unique="$(cat "$tmp/tor-a" "$tmp/tor-b" "$tmp/direct-a" "$tmp/direct-b" | sort -u | wc -l)"
if [ "$unique" -ne 4 ]; then
  echo "token collision; retry" >&2
  exit 1
fi
for name in tor-a tor-b direct-a direct-b; do
  mv "$tmp/$name" "$out/$name"
done
rmdir "$tmp"
trap - EXIT
for name in tor-a tor-b direct-a direct-b; do
  if [ "$(wc -c < "$out/$name")" -ne 65 ]; then
    echo "bad token length for $name" >&2
    exit 1
  fi
done
echo "Created four distinct route token files in $out (values not displayed)."
