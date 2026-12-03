#!/usr/bin/env bash
# One-shot setup of the Android toolchain on this Mac.
#
# Nothing here is optional for building an APK: a JDK 17, the Android command line tools with
# the platform and build tools, an emulator plus an ARM64 system image (this is Apple Silicon,
# so an x86 image would run under emulation), and Gradle. Written as a script rather than
# scattered commands because a half-installed SDK produces confusing failures much later, in
# the build, where the cause is no longer visible.
set -uo pipefail

# Homebrew is not on PATH in a non-interactive shell, which once sent this script down the
# Adoptium branch on a machine that does have Homebrew.
export PATH="/opt/homebrew/bin:/usr/local/bin:$PATH"

TOOLS="$HOME/tools"
SDK="$HOME/Library/Android/sdk"
mkdir -p "$TOOLS" "$SDK/cmdline-tools"

echo "=== java ==="
if command -v brew >/dev/null 2>&1; then
    brew install openjdk@17
    export JAVA_HOME=/opt/homebrew/opt/openjdk@17
else
    # No Homebrew: take Temurin straight from Adoptium, same version, no package manager.
    # Its archive unpacks to the macOS app layout `jdk-<ver>/Contents/Home`, not a flat
    # directory, and pointing JAVA_HOME at the parent is what produced "invalid directory".
    curl -fsSL -o /tmp/jdk17.tar.gz \
        "https://api.adoptium.net/v3/binary/latest/17/ga/mac/aarch64/jdk/hotspot/normal/eclipse"
    rm -rf "$TOOLS/jdk17" && mkdir -p "$TOOLS/jdk17"
    tar -xzf /tmp/jdk17.tar.gz -C "$TOOLS/jdk17" --strip-components=1
    if [ -d "$TOOLS/jdk17/Contents/Home" ]; then
        export JAVA_HOME="$TOOLS/jdk17/Contents/Home"
    else
        export JAVA_HOME="$TOOLS/jdk17"
    fi
fi
export PATH="$JAVA_HOME/bin:$PATH"
java -version 2>&1 | head -3

echo "=== android command line tools ==="
curl -fsSL -o /tmp/clt.zip \
    "https://dl.google.com/android/repository/commandlinetools-mac-13114758_latest.zip"
rm -rf /tmp/clt && mkdir -p /tmp/clt
unzip -q /tmp/clt.zip -d /tmp/clt
rm -rf "$SDK/cmdline-tools/latest"
mv /tmp/clt/cmdline-tools "$SDK/cmdline-tools/latest"
export ANDROID_HOME="$SDK"
export PATH="$SDK/cmdline-tools/latest/bin:$PATH"

echo "=== licenses ==="
yes | sdkmanager --licenses >/tmp/licenses.log 2>&1
echo "licenses exit: $?"

echo "=== sdk packages ==="
sdkmanager --sdk_root="$SDK" \
    "platform-tools" "platforms;android-35" "build-tools;35.0.0" "emulator" \
    "system-images;android-35;google_apis;arm64-v8a"

echo "=== gradle ==="
curl -fsSL -o /tmp/gradle.zip "https://services.gradle.org/distributions/gradle-8.11.1-bin.zip"
rm -rf /tmp/gradle && mkdir -p /tmp/gradle
unzip -q /tmp/gradle.zip -d /tmp/gradle
rm -rf "$TOOLS/gradle-8.11.1"
mv /tmp/gradle/gradle-8.11.1 "$TOOLS/"
"$TOOLS/gradle-8.11.1/bin/gradle" --version | head -4

echo "=== installed ==="
sdkmanager --sdk_root="$SDK" --list_installed 2>/dev/null | tail -12
echo DONE
