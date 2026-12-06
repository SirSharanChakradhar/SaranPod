#!/usr/bin/env bash
# Builds Pod.apk without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner (same pipeline as free-my-tv).
set -euo pipefail
cd "$(dirname "$0")"
# Override with ANDROID_BUILD / JAVA_HOME / ANDROID_SDK if your JDK 17 and SDK live elsewhere.
AB="${ANDROID_BUILD:-$HOME/Applications/android-build}"
export JAVA_HOME="${JAVA_HOME:-$AB/jdk-17.0.21+9}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_SDK:-$AB/sdk}"; BT="$SDK/build-tools/34.0.0"; AJ="$SDK/platforms/android-34/android.jar"
rm -rf out && mkdir -p out/gen out/classes
"$BT/aapt2" compile --dir app/res -o out/res.zip
"$BT/aapt2" link -o out/base.apk -I "$AJ" --manifest app/AndroidManifest.xml --java out/gen out/res.zip \
  --min-sdk-version 29 --target-sdk-version 34 -A app/assets -0 otf
"$JAVA_HOME/bin/javac" -nowarn -Xlint:-options -source 8 -target 8 -bootclasspath "$AJ:$BT/core-lambda-stubs.jar" -classpath "$AJ" \
  -encoding UTF-8 -d out/classes $(find app/src out/gen -name '*.java')
"$BT/d8" --release --min-api 29 --lib "$AJ" --output out $(find out/classes -name '*.class')
(cd out && zip -qj base.apk classes.dex)
"$BT/zipalign" -f -p 4 out/base.apk out/aligned.apk
[ -f pod.keystore ] || "$JAVA_HOME/bin/keytool" -genkeypair -keystore pod.keystore -alias pod -keyalg RSA -keysize 2048 \
  -validity 20000 -storepass glasspod -keypass glasspod -dname "CN=Pod" >/dev/null 2>&1
"$BT/apksigner" sign --ks pod.keystore --ks-pass pass:glasspod --key-pass pass:glasspod --out Pod.apk out/aligned.apk
echo "Built Pod.apk ($(du -h Pod.apk | cut -f1))"
