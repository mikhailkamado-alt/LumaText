#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Set ANDROID_HOME}" "${R8_JAR:?Set R8_JAR to the absolute path of r8.jar}"
export PATH="$ANDROID_HOME/build-tools/35.0.0:$PATH"
mkdir -p build
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
base=app/src/main
sdkjar="$ANDROID_HOME/platforms/android-35/android.jar"
mkdir -p "$work/classes" "$work/dex"
sed 's/<manifest /<manifest package="ru.lumatext.app" /;s/${applicationId}/ru.lumatext.app/g' "$base/AndroidManifest.xml" > $work/AndroidManifest.xml
aapt2 compile --dir "$base/res" -o $work/res.zip
aapt2 link -I "$sdkjar" --manifest $work/AndroidManifest.xml --min-sdk-version 26 --target-sdk-version 35 --version-code 4 --version-name 1.2.1 --java $work/gen -o $work/base.apk $work/res.zip
java -m jdk.compiler/com.sun.tools.javac.Main -encoding UTF-8 -source 8 -target 8 -Xlint:-options -bootclasspath "$sdkjar:$ANDROID_HOME/build-tools/35.0.0/core-lambda-stubs.jar" -g:lines,source -d $work/classes $(find "$base/java" "$work/gen" -name '*.java')
(cd $work/classes; zip -q -r ../app.jar .)
java -cp "$R8_JAR" com.android.tools.r8.R8 --release --min-api 26 --lib "$sdkjar" --pg-conf app/rules.pro --pg-map-output $work/mapping.txt --output $work/dex $work/app.jar
(cd $work/dex; zip -q -0 ../base.apk classes*.dex)
zipalign -P 16 -f 4 $work/base.apk $work/aligned.apk
cp "$work/aligned.apk" build/LumaText-unsigned.apk
cp "$work/mapping.txt" build/mapping.txt
zipalign -c -P 16 4 build/LumaText-unsigned.apk
echo "Unsigned APK: build/LumaText-unsigned.apk"
