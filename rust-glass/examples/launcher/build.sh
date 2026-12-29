#!/usr/bin/env bash
# Needs ANDROID_HOME, an NDK, JDK 17+ and cargo-ndk.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
"$here/wake-files.sh"
cd "$here/../.."
cargo ndk -t armeabi-v7a -t arm64-v8a -P 23 -o "$here/android/src/main/jniLibs" build --release -p launcher
cd "$here/android"
./gradlew assembleRelease
ls build/outputs/apk/release/*.apk
