#!/usr/bin/env bash
# Run with JDK 17. Gradle only resolves the host-side Robolectric dependencies.
set -euo pipefail
root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
platform="${sdk:?Set ANDROID_HOME}/platforms/android-35/android.jar"
work="$root/artifacts/android-qa"
mkdir -p "$work"
cd "$work"
if [[ ! -s ../PrivacyLens-android.apk ]]; then
    bash "$root/scripts/build-android.sh"
fi
if [[ ! -s libs/onnxruntime-1.22.0.jar || ! -s libs/robolectric-4.14.1.jar ]]; then
    gradle --no-daemon --project-cache-dir "$work/gradle-project" -p "$root/android/qa" copyTest
fi
for archive in libs/*.aar; do
    unzip -p "$archive" classes.jar > "${archive%.aar}.jar"
done
testdir=$(mktemp -d "$work/check.XXXXXXXX")
trap 'rm -rf -- "$testdir"' EXIT
mkdir -p "$testdir/com/android/tools"
cat > "$testdir/com/android/tools/test_config.properties" <<END
android_merged_manifest=$root/android/app/src/main/AndroidManifest.xml
android_resource_apk=$root/artifacts/PrivacyLens-android.apk
android_custom_package=org.privacylens.mobile
END
classpath="libs/*:../android-deps/zxing.jar"
jdk=${JAVA_HOME:+$JAVA_HOME/bin/}
"${jdk}javac" -proc:none --release 8 -encoding UTF-8 -classpath "$platform:$classpath" -d "$testdir" \
    "$root"/android/app/src/main/java/org/privacylens/mobile/*.java "$root/android/qa/Integration.java"
"${jdk}java" --add-opens java.base/java.io=ALL-UNNAMED -Xmx256m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 \
    -Djava.io.tmpdir="$testdir" \
    -Drobolectric.offline=true -Drobolectric.dependency.dir="$work/libs" -cp "$testdir:$classpath" \
    org.junit.runner.JUnitCore org.privacylens.mobile.Integration
