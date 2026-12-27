#!/bin/bash
set -eu
cd "$(dirname "$0")/../.."
P=au/com/whiterabbit/secretsquirrels
C=app/src/carry/java/$P/carry
S=app/src/secureText/java/$P/transport/secure
M=app/src/main/java/$P
j=${JARS:-$PWD/../jars}
out=${OUT:-$PWD/../field-out}
mkdir -p "$out/dex"
api=$j/android-36/android.jar
java -cp "$j/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath "$j/kotlin-stdlib-2.2.10.jar:$api" -d "$out/field.jar" tools/field/FieldEnvironment.kt "$M/lora/LoraProtocol.kt" "$C"/{AwareGate,BluetoothLink,FieldActivity,FieldWifi,FieldModels,SoundCheck,TalkActivity,TalkTls,TalkChannel,TalkAudio,TalkWire}.kt $(find "$S/carry" -name '*.kt' ! -name CarryHub.kt)
export PATH="$j/android-15:$PATH"
aapt2 link -I "$api" --manifest tools/field/AndroidManifest.xml --min-sdk-version 33 --target-sdk-version 36 -o "$out/base.apk"
cd "$out"
java -cp "$j/r8.jar" com.android.tools.r8.D8 --min-api 33 --lib "$api" --output dex field.jar "$j/kotlin-stdlib-2.2.10.jar"
(cd dex && zip -q ../base.apk classes.dex)
zipalign -f 4 base.apk aligned.apk
if [ ! -e test.jks ]; then
    umask 077
    openssl rand -hex 24 > pass
    keytool -genkeypair -alias field -keyalg RSA -keystore test.jks -storepass:file pass -validity 365 -dname CN=FieldLab
fi
apksigner sign --ks test.jks --ks-pass file:pass --out Squirrel-Talk-0.5.0-r1.apk aligned.apk
apksigner verify --verbose Squirrel-Talk-0.5.0-r1.apk
