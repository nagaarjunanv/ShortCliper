#!/bin/sh
# Minimal Gradle wrapper launcher (requires gradle-wrapper.jar or system gradle 8.11.1)
if [ -f "$(dirname "$0")/gradle/wrapper/gradle-wrapper.jar" ]; then
  exec java -Xmx2048m -jar "$(dirname "$0")/gradle/wrapper/gradle-wrapper.jar" "$@"
else
  exec gradle "$@"
fi
