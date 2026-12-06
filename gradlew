#!/bin/sh
set -eu

GRADLE_VERSION="9.9.3"
GRADLE_DIST_URL="https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip"
GRADLE_DIST_SHA256="4f2135b741f272acc88c168a52202a0a63fceee0cd61ee753da79694cd2b1e4b"

SCRIPT_PATH="$0"
while [ -L "$SCRIPT_PATH" ]; do
    LINK_TARGET=$(ls -ld "$SCRIPT_PATH" | sed 's/.*-> //')
    case "$LINK_TARGET" in
        /*) SCRIPT_PATH="$LINK_TARGET" ;;
        *) SCRIPT_PATH="$(dirname -- "$SCRIPT_PATH")/$LINK_TARGET" ;;
    esac
done
APP_HOME=$(CDPATH="" cd -- "$(dirname -- "$SCRIPT_PATH")" && pwd -P)

WRAPPER_JAR="$APP_HOME/gradle/wrapper/gradle-wrapper.jar"

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    JAVACMD="$JAVA_HOME/bin/java"
else
    JAVACMD=$(command -v java || true)
fi

if [ -z "$JAVACMD" ]; then
    echo "Error: JAVA_HOME is not set and 'java' was not found in PATH." >&2
    exit 1
fi

# 1. Классический режим, если gradle-wrapper.jar всё же присутствует
if [ -f "$WRAPPER_JAR" ]; then
    # shellcheck disable=SC2086
    exec "$JAVACMD" ${JAVA_OPTS:-} ${GRADLE_OPTS:-} \
        "-Dorg.gradle.appname=gradlew" \
        -jar "$WRAPPER_JAR" "$@"
fi

# 2. Режим без JAR: используем Gradle из PATH (например, из setup-gradle@v6 в GitHub Actions)
if command -v gradle >/dev/null 2>&1; then
    exec gradle "$@"
fi

# 3. Автономный bootstrap Gradle 9.9.3 с проверкой SHA-256 (без JAR в репозитории)
USER_GRADLE_HOME="${GRADLE_USER_HOME:-$HOME/.gradle}"
CACHE_ROOT="$USER_GRADLE_HOME/bootstrap/$GRADLE_VERSION"
GRADLE_BIN="$CACHE_ROOT/gradle-$GRADLE_VERSION/bin/gradle"
OK_MARKER="$CACHE_ROOT/.verified.ok"
ZIP_TMP="$CACHE_ROOT/gradle-$GRADLE_VERSION-bin.zip.part"

if [ ! -x "$GRADLE_BIN" ] || [ ! -f "$OK_MARKER" ]; then
    mkdir -p "$CACHE_ROOT"
    echo "Bootstrapping Gradle $GRADLE_VERSION (no gradle-wrapper.jar in repository)..." >&2

    if command -v curl >/dev/null 2>&1; then
        curl -fsSL "$GRADLE_DIST_URL" -o "$ZIP_TMP"
    elif command -v wget >/dev/null 2>&1; then
        wget -qO "$ZIP_TMP" "$GRADLE_DIST_URL"
    else
        echo "Error: neither 'curl' nor 'wget' is available to download Gradle $GRADLE_VERSION." >&2
        exit 1
    fi

    if command -v sha256sum >/dev/null 2>&1; then
        ACTUAL_SHA=$(sha256sum "$ZIP_TMP" | awk '{print $1}')
    elif command -v shasum >/dev/null 2>&1; then
        ACTUAL_SHA=$(shasum -a 256 "$ZIP_TMP" | awk '{print $1}')
    else
        echo "Error: neither 'sha256sum' nor 'shasum' found to verify Gradle download." >&2
        rm -f "$ZIP_TMP"
        exit 1
    fi

    if [ "$ACTUAL_SHA" != "$GRADLE_DIST_SHA256" ]; then
        echo "Error: SHA-256 mismatch for Gradle $GRADLE_VERSION!" >&2
        echo "Expected: $GRADLE_DIST_SHA256" >&2
        echo "Actual:   $ACTUAL_SHA" >&2
        rm -f "$ZIP_TMP"
        exit 1
    fi

    rm -rf "$CACHE_ROOT/gradle-$GRADLE_VERSION"
    if command -v unzip >/dev/null 2>&1; then
        unzip -q "$ZIP_TMP" -d "$CACHE_ROOT"
    elif command -v python3 >/dev/null 2>&1; then
        python3 -m zipfile -e "$ZIP_TMP" "$CACHE_ROOT"
    else
        echo "Error: neither 'unzip' nor 'python3' found to unpack Gradle." >&2
        rm -f "$ZIP_TMP"
        exit 1
    fi

    rm -f "$ZIP_TMP"
    chmod +x "$GRADLE_BIN"
    touch "$OK_MARKER"
fi

exec "$GRADLE_BIN" "$@"