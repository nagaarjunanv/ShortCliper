#!/bin/sh
# DigiClips Pro Gradle launcher. The wrapper JAR must be present in gradle/wrapper.
APP_HOME=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
WRAPPER_JAR="$APP_HOME/gradle/wrapper/gradle-wrapper.jar"
if [ -f "$WRAPPER_JAR" ]; then
  exec java -Xmx2048m -jar "$WRAPPER_JAR" "$@"
fi
GRADLE_BIN=$(command -v gradle 2>/dev/null || true)
if [ -n "$GRADLE_BIN" ] && [ -x "$GRADLE_BIN" ] && [ ! -d "$GRADLE_BIN" ]; then
  exec "$GRADLE_BIN" "$@"
fi
echo "Gradle unavailable: add gradle/wrapper/gradle-wrapper.jar or install Gradle 8.11.1." >&2
exit 127
