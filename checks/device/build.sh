#!/bin/bash
set -euo pipefail
: "${ANDROID_HOME:?}" "${TEST_KEYSTORE:?}" "${TEST_PASS_FILE:?}"
cd "$(dirname "$0")"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
tools="$ANDROID_HOME/build-tools/35.0.0"
lib="$ANDROID_HOME/platforms/android-35/android.jar"
"$tools/aapt2" link -I "$lib" --manifest AndroidManifest.xml --min-sdk-version 26 --target-sdk-version 35 --version-code 1 --version-name 1.0 -o "$tmp/base.apk"
java -m jdk.compiler/com.sun.tools.javac.Main -source 8 -target 8 -Xlint:-options -encoding UTF-8 -bootclasspath "$lib:$tools/core-lambda-stubs.jar" -d "$tmp" Smoke.java
java -cp "$tools/lib/d8.jar" com.android.tools.r8.D8 --min-api 26 --lib "$lib" --output "$tmp" "$tmp"/ru/lumatext/checks/*.class
(cd "$tmp"; zip -q base.apk classes.dex)
"$tools/zipalign" -f 4 "$tmp/base.apk" "$tmp/test.apk"
"$tools/apksigner" sign --ks "$TEST_KEYSTORE" --ks-pass file:"$TEST_PASS_FILE" --v4-signing-enabled false --out "$tmp/checks.apk" "$tmp/test.apk"
cp "$tmp/checks.apk" "${CHECK_APK:-checks.apk}"
