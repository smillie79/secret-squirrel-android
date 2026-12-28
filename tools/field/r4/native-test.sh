#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../../.."
j=${JARS:?}
out=${OUT:?}
r=spike/openmls/rust
p=au/com/whiterabbit/secretsquirrels
s=app/src/secureText/java/$p/transport/secure
lab=tools/field/r4
mkdir -p "$out"
config=$PWD/$lab/hostconfig.toml
(cd "$r" && target/debug/uniffi-bindgen generate --library target/debug/deps/libss_mls.so --language kotlin --no-format --config "$config" --out-dir "$out/hostgen")
cp="$j/kotlin-stdlib-2.2.10.jar:$j/junit-4.13.2.jar:$j/hamcrest-core-1.3.jar:$DEPS/jna-host.jar:$j/android-36/android.jar"
java -cp "$j/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath "$cp" -d "$out/native-test.jar" \
 "$lab"/{BindingTest,NativeJourney}.kt "$out/hostgen/$p/mls/ss_mls.kt" "$s"/{MlsReceipts,MlsEnvelope}.kt \
 "$s"/carry/{CarryBridge,CarryLink,CarryParcel,CarrySession,Mailbag}.kt app/src/carry/java/$p/carry/FieldProbe.kt
java -Djna.library.path="$PWD/$r/target/debug/deps" -cp "$out/native-test.jar:$cp" org.junit.runner.JUnitCore au.com.whiterabbit.secretsquirrels.transport.secure.BindingTest au.com.whiterabbit.secretsquirrels.carry.NativeJourney
