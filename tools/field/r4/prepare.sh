#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../../.."
: "${ANDROID_NDK_HOME:?}" "${DEPS:?}"
mkdir -p "$DEPS"
fetch(){
    if ! test -e "$DEPS/$1"; then curl --fail --location "$2" -o "$DEPS/$1"; fi
    echo "$3  $DEPS/$1" | sha256sum -c -
}
jna=https://repo.maven.apache.org/maven2/net/java/dev/jna/jna/5.19.1/jna-5.19.1
google=https://dl.google.com/dl/android/maven2/androidx
fetch jna.aar "$jna.aar" b57125cb7d16253f0d65a80f7d3a4c3664effa711b8bdbb7f87fb572ce1624ed
fetch jna-host.jar "$jna.jar" 4fb141dd8ef6b0585ffceea4bc49602fbc6312fa977e2c488794ea3e6aafecae
fetch annotation.jar "$google/annotation/annotation-jvm/1.9.1/annotation-jvm-1.9.1.jar" 1e343917ebf27ba96fe4dc52b1cad7fd32b738fbc6355bb6cd5b3b305d7212d0
fetch core.aar "$google/core/core-ktx/1.13.1/core-ktx-1.13.1.aar" 19ba50d094c7368ede1b4ccf1195ceb83e35970736593f823e5af716f8d05d70
cd spike/openmls/rust
rustup target add aarch64-linux-android
tc=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin
export PATH=$tc:$PATH CC_aarch64_linux_android=$tc/aarch64-linux-android29-clang AR_aarch64_linux_android=$tc/llvm-ar CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=$tc/aarch64-linux-android29-clang
export CARGO_PROFILE_RELEASE_OPT_LEVEL=1
cargo test --locked --tests
CARGO_PROFILE_DEV_DEBUG=0 cargo build --locked --bin uniffi-bindgen --features bindgen
cargo build --locked --target aarch64-linux-android --lib --release
