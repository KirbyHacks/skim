#!/bin/sh
set -e
APP_HOME=$(cd "$(dirname "$0")" && pwd)
WRAPPER_JAR="$APP_HOME/gradle/wrapper/gradle-wrapper.jar"
case "$(uname)" in
  CYGWIN* | MSYS* | MINGW*)
    if command -v cygpath >/dev/null 2>&1; then
      WRAPPER_JAR=$(cygpath --path --windows "$WRAPPER_JAR")
    fi
    ;;
esac
if [ -n "$JAVA_HOME" ]; then
  JAVA_CMD="$JAVA_HOME/bin/java"
else
  JAVA_CMD=java
fi
if [ ! -f "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" ]; then
  echo "Missing gradle/wrapper/gradle-wrapper.jar. Run 'gradle wrapper --gradle-version 8.9' once with a local Gradle install to generate it." >&2
  exit 1
fi
exec "$JAVA_CMD" -Dorg.gradle.appname=gradlew -classpath "$WRAPPER_JAR" org.gradle.wrapper.GradleWrapperMain "$@"
