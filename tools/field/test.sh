#!/bin/bash
set -eu
cd "$(dirname "$0")/../.."
p=au/com/whiterabbit/secretsquirrels
j=${JARS:-$PWD/../jars}
out=${OUT:-$PWD/../field-out}
mkdir -p "$out"
sed '/^import /d; /Shared preferences/,$d' app/src/main/java/$p/lora/LoRaRoutePolicy.kt > "$out/Policy.kt"
cp="$j/kotlin-stdlib-2.2.10.jar:$j/junit-4.13.2.jar:$j/hamcrest-core-1.3.jar"
java -cp "$j/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath "$cp" -d "$out/tests.jar" \
 "$out/Policy.kt" app/src/secureText/java/$p/transport/secure/hopping/*.kt app/src/secureTextTest/java/$p/transport/secure/hopping/*.kt \
 app/src/main/java/$p/lora/{LoraProtocol,MeshCoreProto,MeshtasticProto}.kt app/src/test/java/$p/lora/*.kt app/src/carry/java/$p/carry/{FieldModels,PairWire}.kt \
 app/src/main/java/$p/transport/InternetRoute.kt app/src/test/java/$p/transport/InternetRouteTest.kt \
 $(find app/src/secureText/java/$p/transport/secure/carry -name '*.kt' ! -name CarryHub.kt) \
 app/src/secureTextTest/java/$p/transport/secure/carry/*.kt tools/field/FieldTest.kt
java -cp "$out/tests.jar:$cp" org.junit.runner.JUnitCore au.com.whiterabbit.secretsquirrels.lora.{LoraProtocolTest,MeshCoreProtoTest,MeshtasticProtoTest} au.com.whiterabbit.secretsquirrels.transport.secure.hopping.HopEngineTest au.com.whiterabbit.secretsquirrels.transport.secure.carry.{MailbagTest,CarrySessionTest} au.com.whiterabbit.secretsquirrels.transport.InternetRouteTest au.com.whiterabbit.secretsquirrels.carry.FieldTest
java -cp "$out/tests.jar:$cp" au.com.whiterabbit.secretsquirrels.carry.FieldTestKt > "$out/scenarios.csv"
