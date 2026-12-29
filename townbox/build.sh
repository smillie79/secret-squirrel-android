#!/bin/sh
# Builds the town box for common routers into dist/, ready to copy across.
set -e
cd "$(dirname "$0")"
rm -rf dist
mkdir dist
build() {
	name=$1
	shift
	env CGO_ENABLED=0 GOOS=linux "$@" go build -trimpath -ldflags "-s -w -buildid=" -o "dist/townbox-$name" .
}
build arm64 GOARCH=arm64
build armv7 GOARCH=arm GOARM=7
build mipsle GOARCH=mipsle GOMIPS=softfloat
build mips GOARCH=mips GOMIPS=softfloat
build amd64 GOARCH=amd64
cp openwrt/* README.md dist/
(cd dist && sha256sum townbox-*[!t] > SHA256SUMS)
ls -l dist
