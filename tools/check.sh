#!/usr/bin/env bash
# What CI runs on every pull request (.github/workflows/check.yml). Run it before you push:
#
#   tools/check.sh           # everything
#   tools/check.sh android   # only the Google TV build (needs what build.sh needs)
#   tools/check.sh tests     # pure-Java JVM unit tests (needs JDK 17+)
#   tools/check.sh i18n      # translations only (needs Python 3)
#
# One difference: here ./build.sh uses the newest SDK and JDK you have, while CI uses build-tools 34, android-34 and
# JDK 17, as the README says. A call newer than Android 34 can pass here and fail on the pull request.
set -euo pipefail
cd "$(dirname "$0")/.."
what="${1:-all}"
case "$what" in
  all|android|tests|i18n) ;;
  *) echo "Usage: tools/check.sh [all|android|tests|i18n]" >&2; exit 2 ;;
esac

if [ "$what" = all ] || [ "$what" = android ]; then
  ./build.sh
  ./build.sh --lite --generic
fi

if [ "$what" = all ] || [ "$what" = tests ]; then
  JAVAC="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
  JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
  command -v "$JAVAC" >/dev/null 2>&1 || { echo "JDK not found. Install JDK 17 and set JAVA_HOME." >&2; exit 1; }
  TEST_OUT="$(mktemp -d)"
  trap 'rm -rf "$TEST_OUT"' EXIT
  "$JAVAC" -Xlint:-options -source 8 -target 8 -encoding UTF-8 -d "$TEST_OUT" \
    app/src/io/kafetv/HomeModeRules.java \
    app/src/io/kafetv/RemoteKeyRules.java \
    app/src/io/kafetv/HomeAppsRules.java \
    app/src/io/kafetv/HomeFocusRules.java \
    app/src/io/kafetv/UpdateRules.java \
    app/src/io/kafetv/QuickSettingsPalette.java \
    app/src/io/kafetv/BluetoothAudioRules.java \
    app/src/io/kafetv/BackupRules.java \
    app/src/io/kafetv/Cec.java \
    app/src/io/kafetv/RecsRules.java \
    app/src/io/kafetv/TraktRules.java \
    $(find tests -name '*.java')
  "$JAVA" -cp "$TEST_OUT" io.kafetv.TestRunner
fi

if [ "$what" = all ] || [ "$what" = i18n ]; then
  python3 tools/translate.py --check
fi

echo "All checks passed."
