#!/bin/bash
# SPDX-License-Identifier: MIT
# Use an explicitly selected emulator. The release APK must already be installed.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Android SDK is required}" "${ANDROID_SERIAL:?Select the test emulator}"
[[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]] || exit 2
adb=("$ANDROID_HOME/platform-tools/adb" -s "$ANDROID_SERIAL")
dir=$(mktemp -d)
target=/data/local/tmp/acars-smoke-$$.jar
trap 'rm -rf "$dir"; "${adb[@]}" shell rm -f "$target" >/dev/null' EXIT
sdk="$ANDROID_HOME/platforms/android-35/android.jar"
frame=${1:-../plugins/build/acars-main.uart}
test -s "$frame"
stdlib=$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib" -name 'kotlin-stdlib-2.*.jar' | sort -V | tail -1)
test -f "$stdlib"
javac --release 11 -cp "$stdlib:$sdk:android/app/build/tmp/kotlin-classes/release" -d "$dir" tests/AcarsSmoke.java
"$ANDROID_HOME/build-tools/35.0.0/d8" --lib "$sdk" --min-api 26 --output "$dir/smoke.jar" "$dir/AcarsSmoke.class"
"${adb[@]}" push "$dir/smoke.jar" "$target" >/dev/null
base=$("${adb[@]}" shell pm path io.github.guanzi008.k10companion | head -1 | cut -d: -f2 | tr -d '\r')
[[ "$base" =~ ^/data/app/[a-zA-Z0-9/._=~-]+/base.apk$ ]]
"${adb[@]}" shell "CLASSPATH=$target:$base app_process / AcarsSmoke $(base64 -w0 "$frame")"
