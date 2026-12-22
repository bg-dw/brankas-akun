#!/usr/bin/env bash
set -euo pipefail

# Historical note: v1.0.0 used a manual aapt2/d8 fallback in the Muse VM.
# v1.1.0 includes Firebase/AndroidX dependencies, generated Google services
# resources, and manifest merging, so Gradle is now the supported build path.
# In the Muse VM, run Gradle with --no-daemon and IPv4 preference; proxy and
# truststore settings are supplied by the VM's Gradle user home.
PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
TOOLCHAINS="${TOOLCHAINS:-$HOME/workspace/.toolchains}"
export JAVA_HOME="${JAVA_HOME:-$TOOLCHAINS/jdk17}"
export ANDROID_HOME="${ANDROID_HOME:-$TOOLCHAINS/android-sdk}"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$TOOLCHAINS/gradle-home}"
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Djava.net.preferIPv4Stack=true"

cd "$PROJECT_DIR"
if [ -x "$TOOLCHAINS/gradle/gradle-8.7/bin/gradle" ]; then
  "$TOOLCHAINS/gradle/gradle-8.7/bin/gradle" --no-daemon --console=plain testDebugUnitTest assembleDebug
else
  ./gradlew --no-daemon --console=plain testDebugUnitTest assembleDebug
fi

echo "APK: $PROJECT_DIR/app/build/outputs/apk/debug/app-debug.apk"
