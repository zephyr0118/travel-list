#!/bin/sh
set -eu
APP_HOME=$(CDPATH='' cd -P "$(dirname "$0")" && pwd -P)
JAVA=java
if [ -n "${JAVA_HOME:-}" ]; then
    JAVA="$JAVA_HOME/bin/java"
fi
exec "$JAVA" -classpath "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain "$@"
