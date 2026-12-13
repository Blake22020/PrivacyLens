#!/usr/bin/env bash
set -euo pipefail

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
sdk=${sdk:?"Укажите ANDROID_HOME с установленным Android SDK"}
tools="$sdk/build-tools/35.0.0"
platform="$sdk/platforms/android-35/android.jar"
src="$root/android/app/src/main"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
jdk=${JAVA_HOME:+$JAVA_HOME/bin/}
output="$root/artifacts/PrivacyLens-android.apk"
key=${PRIVACYLENS_ANDROID_KEYSTORE:-"$root/artifacts/android-debug.jks"}
alias=${PRIVACYLENS_ANDROID_KEY_ALIAS:-privacylens}

mkdir -p "$root/artifacts" "$work/classes" "$work/dex" "$work/assets"
source "$root/scripts/android-deps.sh"
cp "$root"/src/assets/photo-{507,640,809}.webp "$root/docs/media/sample-before.png" \
    "$root/docs/licenses/Photos.txt" "$work/assets/"
"$tools/aapt2" compile --dir "$src/res" -o "$work/res.zip"
"$tools/aapt2" link -I "$platform" -A "$work/assets" --manifest "$src/AndroidManifest.xml" -o "$work/base.apk" "$work/res.zip"
"${jdk}javac" --release 8 -encoding UTF-8 -classpath "$platform:$work/classes.jar:$deps/zxing.jar" -d "$work/classes" \
    "$src"/java/org/privacylens/mobile/*.java
"${jdk}jar" cf "$work/app.jar" -C "$work/classes" .
"$tools/d8" --lib "$platform" --min-api 28 --output "$work/dex" "$work/app.jar" "$work/classes.jar" "$deps/zxing.jar"
(cd "$work/dex" && zip -q "$work/base.apk" classes*.dex)
(cd "$work" && zip -qr base.apk lib)
"$tools/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"

if [[ -z ${PRIVACYLENS_ANDROID_KEYSTORE:-} ]]; then
    export PRIVACYLENS_ANDROID_KEY_PASSWORD=android
    if [[ ! -f $key ]]; then
        "${jdk}keytool" -genkeypair -keystore "$key" -storepass:env PRIVACYLENS_ANDROID_KEY_PASSWORD \
            -keypass:env PRIVACYLENS_ANDROID_KEY_PASSWORD -alias "$alias" -keyalg RSA -keysize 2048 \
            -validity 10000 -dname 'CN=PrivacyLens Debug'
    fi
fi
"$tools/apksigner" sign --ks "$key" --ks-key-alias "$alias" \
    --ks-pass env:PRIVACYLENS_ANDROID_KEY_PASSWORD --out "$work/signed.apk" "$work/aligned.apk"
"$tools/apksigner" verify "$work/signed.apk"
install -m 644 "$work/signed.apk" "$output"
printf '%s\n' "$output"
