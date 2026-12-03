#!/usr/bin/env bash
# Stamp the build id, the same way ios/LisuApp/stamp_build.sh does for the iPhone.
#
# The id is `year.monthday.time` and it is written into build_number.txt, which app/build.gradle.kts
# reads into versionName. The reason is the same as on iOS: reports read off a device have to name
# the build that produced them. Two rounds of work were once wasted treating a stale report as a
# fresh one, so a report whose build id does not match the app just installed is refused.
set -uo pipefail
cd "$(dirname "$0")"

BUILD="$(date +%Y.%m%d.%H%M)"
printf '%s\n' "$BUILD" > build_number.txt
echo "versionName = $BUILD"
