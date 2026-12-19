#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
if [ ! -d "$SDK_DIR" ]; then
  echo "Error: Android SDK not found. Please set ANDROID_HOME." >&2
  exit 1
fi

BUILD_TOOLS="$(ls -d "$SDK_DIR"/build-tools/* 2>/dev/null | sort -V | tail -n 1)"
PLATFORM_JAR="$(ls "$SDK_DIR"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -n 1)"
if [ -z "$BUILD_TOOLS" ] || [ -z "$PLATFORM_JAR" ]; then
  echo "Error: build-tools or android.jar not found in $SDK_DIR" >&2
  exit 1
fi

if [ -z "${JAVA_HOME:-}" ] && [ -d "/Applications/Android Studio.app/Contents/jbr/Contents/Home" ]; then
  JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
fi
if [ -n "${JAVA_HOME:-}" ]; then
  export PATH="$JAVA_HOME/bin:$BUILD_TOOLS:$PATH"
else
  export PATH="$BUILD_TOOLS:$PATH"
fi

BUILD_DIR="$PROJECT_DIR/build"
GEN_DIR="$BUILD_DIR/gen"
OBJ_DIR="$BUILD_DIR/obj"
APK_DIR="$BUILD_DIR/apk"
FLAT_DIR="$BUILD_DIR/flat"
RES_DIR="$PROJECT_DIR/app/src/main/res"
KEYSTORE="$PROJECT_DIR/debug.keystore"

rm -rf "$BUILD_DIR"
mkdir -p "$GEN_DIR" "$OBJ_DIR" "$APK_DIR" "$FLAT_DIR"

if [ ! -f "$RES_DIR/mipmap-xxhdpi/ic_launcher.png" ]; then
  java "$PROJECT_DIR/MakeIcon.java" "$RES_DIR/mipmap-xxhdpi"
fi

if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass android \
    -keypass android \
    -alias androiddebugkey \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=WatchMemo,O=OpenSource,C=CN" >/dev/null 2>&1
fi

echo "==> 1. Compiling resources"
aapt2 compile --dir "$RES_DIR" -o "$FLAT_DIR/res.zip"

echo "==> 2. Linking manifest with aapt2"
aapt2 link \
  -I "$PLATFORM_JAR" \
  --manifest "$PROJECT_DIR/app/src/main/AndroidManifest.xml" \
  --java "$GEN_DIR" \
  --min-sdk-version 29 \
  --target-sdk-version 30 \
  "$FLAT_DIR/res.zip" \
  -o "$APK_DIR/base.apk"

echo "==> 3. Compiling Java sources"
find "$PROJECT_DIR/app/src/main/java" "$GEN_DIR" -name "*.java" > "$BUILD_DIR/sources.txt"
javac \
  --release 11 \
  -classpath "$PLATFORM_JAR" \
  -d "$OBJ_DIR" \
  @"$BUILD_DIR/sources.txt"

echo "==> 4. Converting bytecode to DEX with d8"
d8 \
  --min-api 29 \
  --lib "$PLATFORM_JAR" \
  --output "$APK_DIR" \
  $(find "$OBJ_DIR" -name "*.class")

echo "==> 5. Packaging classes.dex into APK"
cp "$APK_DIR/base.apk" "$APK_DIR/unaligned.apk"
(cd "$APK_DIR" && zip -qj unaligned.apk classes.dex)

echo "==> 6. Aligning and signing APK"
zipalign -f -p 4 "$APK_DIR/unaligned.apk" "$APK_DIR/aligned.apk"
apksigner sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --ks-key-alias androiddebugkey \
  --out "$APK_DIR/watch-memo-v0.2.1.apk" \
  "$APK_DIR/aligned.apk"

apksigner verify "$APK_DIR/watch-memo-v0.2.1.apk"
ls -lh "$APK_DIR/watch-memo-v0.2.1.apk"
echo "==> Build succeeded: $APK_DIR/watch-memo-v0.2.1.apk"
