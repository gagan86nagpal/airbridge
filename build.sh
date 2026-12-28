#!/usr/bin/env bash
# Android SDK command-line build; no Gradle installation required.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p build/deps
fetch() {
  local file="build/deps/$1" url="https://repo.maven.apache.org/maven2/$2" sha="$3"
  if [[ ! -f "$file" ]]; then
    curl -fsSL "$url" -o "$file.part"
    mv "$file.part" "$file"
  fi
  printf '%s  %s\n' "$sha" "$file" | shasum -a 256 -c -
}
if [[ ${1:-} == test ]]; then
  fetch json.jar org/json/json/20240303/json-20240303.jar 3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed
  mkdir -p build/test
  javac -encoding UTF-8 -d build/test -cp build/deps/json.jar src/Room.java tests/*.java
  for suite in DirectTest ActivityTest HistoryTest; do
    java -ea -cp build/test:build/deps/json.jar "app.airbridge.v8.$suite"
  done
  exit 0
fi
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
b=${BUILD_TOOLS:-$sdk/build-tools/36.0.0}
j=${ANDROID_JAR:-$sdk/platforms/android-36/android.jar}
if [[ ! -x "$b/aapt2" || ! -f "$j" ]]; then
  echo 'Set ANDROID_HOME to an SDK with platform 36 and build-tools 36.0.0.' >&2
  exit 1
fi
fetch qr.jar com/google/zxing/core/3.5.3/core-3.5.3.jar 8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82
work=$(mktemp -d "$PWD/build/work.XXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir -p "$work"/{gen,classes,dex}
"$b/aapt2" compile --dir res -o "$work/resources.zip"
"$b/aapt2" link -I "$j" --manifest AndroidManifest.xml --java "$work/gen" "$work/resources.zip" -A assets -o "$work/base.apk"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$j" -cp "$b/core-lambda-stubs.jar:build/deps/qr.jar" -d "$work/classes" src/*.java "$work/gen/app/airbridge/v8/R.java"
jar cf "$work/classes.jar" -C "$work/classes" .
"$b/d8" --lib "$j" --min-api 33 --output "$work/dex" "$work/classes.jar" build/deps/qr.jar
(cd "$work/dex" && zip -q ../base.apk classes.dex)
"$b/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
if [[ -n ${AIRBRIDGE_KEYSTORE:-} ]]; then
  key=$AIRBRIDGE_KEYSTORE
  pass=${AIRBRIDGE_PASSWORD_FILE:?Set AIRBRIDGE_PASSWORD_FILE to your keystore password file}
else
  umask 077
  key=build/local.jks
  pass=build/local.pass
  if [[ ! -f "$key" ]]; then
    openssl rand -hex 24 > "$pass"
    keytool -genkeypair -keystore "$key" -storepass:file "$pass" -keypass:file "$pass" -alias airbridge -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=AirBridge Development'
  fi
fi
"$b/apksigner" sign --ks "$key" --ks-pass "file:$pass" --out build/AirBridge.apk "$work/aligned.apk"
"$b/apksigner" verify --print-certs build/AirBridge.apk
