#!/usr/bin/env bash
# Build MuseDesk Android: `bash build-apk.sh [release|debug] [argumen gradle...]`.
# Default release (R8 + tanda tangan dari keystore.properties).
# Toolchain lokal: ~/workspace/tools/jdk17 + ~/workspace/tools/android-sdk
set -euo pipefail
cd "$(dirname "$0")"
VARIANT=release
case "${1:-}" in release|debug) VARIANT=$1; shift ;; esac
TASK=assemble$([ "$VARIANT" = debug ] && echo Debug || echo Release)
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk17}"
export PATH="$JAVA_HOME/bin:$PATH"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/workspace/tools/android-sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
# Egress langsung bekerja; proxy env membuat sdkmanager/Gradle gagal.
unset http_proxy https_proxy HTTP_PROXY HTTPS_PROXY all_proxy ALL_PROXY || true
echo "sdk.dir=$ANDROID_HOME" > local.properties
GRADLE_USER_HOME="$HOME/workspace/tools/gradle-home" GRADLE_OPTS='-Djava.net.preferIPv4Stack=true' ./gradlew "$TASK" "$@"
APK=app/build/outputs/apk/$VARIANT/app-$VARIANT.apk
[ -f "$APK" ] || { echo "APK tidak ada: $APK (keystore.properties hilang?)" >&2; exit 1; }
if [ "$VARIANT" = release ]; then
  "$ANDROID_HOME/build-tools/35.0.0/apksigner" verify "$APK"
  VERSION=$(sed -n "s/.*versionName '\(.*\)'.*/\1/p" app/build.gradle)
  cp "$APK" "MuseDesk-$VERSION-release.apk"
  APK="MuseDesk-$VERSION-release.apk"
fi
ls -lh "$APK"
