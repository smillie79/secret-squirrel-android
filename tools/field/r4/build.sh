#!/bin/bash
set -euo pipefail
umask 077
cd "$(dirname "$0")/../../.."
j=${JARS:?}; out=${OUT:?}; deps=${DEPS:?}
ndk=${ANDROID_NDK_HOME:?}/toolchains/llvm/prebuilt/linux-x86_64/bin
export PATH=$j/android-15:$ndk:$PATH
P=au/com/whiterabbit/secretsquirrels
C=app/src/carry/java/$P/carry
S=app/src/secureText/java/$P/transport/secure
lab=tools/field/r4
api=$j/android-36/android.jar
mkdir -p "$out"/{dex,lib/arm64-v8a}
so=spike/openmls/rust/target/aarch64-linux-android/release/libss_mls.so
llvm-strip -o "$out/lib/arm64-v8a/libss_mls.so" "$so"
unzip -p "$deps/jna.aar" jni/arm64-v8a/libjnidispatch.so >"$out/lib/arm64-v8a/libjnidispatch.so"
unzip -p "$deps/jna.aar" classes.jar >"$out/jna.jar"
unzip -p "$deps/core.aar" classes.jar >"$out/core.jar"
(cd spike/openmls/rust && target/debug/uniffi-bindgen generate --library target/aarch64-linux-android/release/libss_mls.so --language kotlin --no-format --out-dir "$out/gen")
# Reuse R3's storage, allocating a separate key and file. No synthetic UI or echo handling.
sed '/^internal class FieldEnvironment/,$d;s/private class LocalTestBag/internal class LocalTestBag/;s/r3-test-bag/r4-bag/;s/squirrel_r3_test_bag/squirrel_r4_bag/;s/reset test bag/reset lab data/' tools/field/FieldEnvironment.kt >"$out/Store.kt"
sed '/^\/\*\* Only random/,/^}/d' "$C/FieldProbe.kt" >"$out/Seal.kt"
sed 's/5a1c7e0d-3b52-4f7e-9c0a-53534341525e/642659a5-06a3-44b5-91db-557701405bda/g;s/if(bridge.synthetic)trace/trace/' "$C/BluetoothLink.kt" >"$out/BluetoothLink.kt"
sed '/^import /d; /Shared preferences/,$d' app/src/main/java/$P/lora/LoRaRoutePolicy.kt > "$out/Policy.kt"
stdlib=$j/kotlin-stdlib-2.2.10.jar
java -cp "$j/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath "$stdlib:$api:$out/jna.jar:$deps/annotation.jar:$out/core.jar" -d "$out/lab.jar" \
 "$out"/{Store,Seal,BluetoothLink,Policy}.kt "$out/gen/$P/mls/ss_mls.kt" "$C"/{FieldWifi,PairWire,AwareGate}.kt "$S"/Mls*.kt "$S"/SecureGroupStore.kt "$S"/hopping/BearerRouter.kt \
 $(find "$S/carry" -name '*.kt' ! -name CarryHub.kt) "$lab"/{Radio,Endpoint,Screen}.kt
aapt2 link -I "$api" --manifest "$lab/AndroidManifest.xml" --min-sdk-version 33 --target-sdk-version 36 -o "$out/base.apk"
cd "$out"
java -cp "$j/r8.jar" com.android.tools.r8.D8 --min-api 33 --lib "$api" --output dex lab.jar "$stdlib" jna.jar
(cd dex && zip -q ../base.apk classes*.dex)
zip -q -0 base.apk lib/arm64-v8a/*.so
zipalign -P 16 -f 4 base.apk aligned.apk
if [ ! -f test.jks ];then
 openssl rand -hex 24 >pass
 keytool -genkeypair -alias lab -keyalg RSA -keystore test.jks -storepass:file pass -validity 365 -dname CN=FieldLabR4
fi
apksigner sign --ks test.jks --ks-pass file:pass --out CarryR4.apk aligned.apk
apksigner verify --print-certs --verbose CarryR4.apk
