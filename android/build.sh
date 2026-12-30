#!/usr/bin/env bash
# Build android/build/platen.apk. Needs only the Android SDK command line
# tools and a JDK, no Gradle.
#
#   ANDROID_HOME=~/Android/Sdk ./android/build.sh
#
# Signed with the standard Android debug key of this computer. An APK built
# on another computer has another key: uninstall the old app first.
set -euo pipefail
cd "$(dirname "$0")"

die() { echo "error: $*" >&2; exit 1; }
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
[[ -d $SDK/build-tools ]] || die "set ANDROID_HOME to the Android SDK folder"
TOOLS=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
JAR=$(ls "$SDK"/platforms/android-*/android.jar | sort -V | tail -1)
KEY=$HOME/.android/debug.keystore

rm -rf build
mkdir -p build/classes build/gen
"$TOOLS/aapt2" compile --dir res -o build/res.zip
"$TOOLS/aapt2" link -I "$JAR" --manifest AndroidManifest.xml --java build/gen \
    -o build/unsigned.apk build/res.zip
javac -nowarn -Xlint:-options -source 11 -target 11 -classpath "$JAR" -d build/classes \
    $(find src build/gen -name '*.java')
"$TOOLS/d8" --release --min-api 26 --lib "$JAR" --output build $(find build/classes -name '*.class')
(cd build && zip -q unsigned.apk classes.dex)
"$TOOLS/zipalign" -f 4 build/unsigned.apk build/platen.apk

[[ -f $KEY ]] || keytool -genkeypair -keystore "$KEY" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
"$TOOLS/apksigner" sign --ks "$KEY" --ks-pass pass:android --key-pass pass:android build/platen.apk
echo "built: android/build/platen.apk"
