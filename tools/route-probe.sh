#!/bin/sh
set -eu

usage() {
  echo "Usage: $0 --serial SERIAL inspect" >&2
  echo "       $0 --serial SERIAL test-input DEVICE_ID [SECONDS]" >&2
  echo "       $0 --serial SERIAL test-output DEVICE_ID [SECONDS]" >&2
  echo "       $0 build" >&2
  exit 2
}

SERIAL=""
ACTION=""
DEVICE_ID=""
DURATION=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    --serial)
      [ "$#" -ge 2 ] || usage
      SERIAL="$2"
      shift 2
      ;;
    inspect)
      [ -z "$ACTION" ] || usage
      ACTION="inspect"
      shift
      ;;
    build)
      [ -z "$ACTION" ] || usage
      ACTION="build"
      shift
      ;;
    test-input|test-output)
      [ -z "$ACTION" ] || usage
      [ "$#" -ge 2 ] || usage
      ACTION="$1"
      DEVICE_ID="$2"
      shift 2
      if [ "$#" -gt 0 ]; then
        DURATION="$1"
        shift
      else
        DURATION="20"
      fi
      ;;
    -h|--help)
      usage
      ;;
    *)
      echo "Unknown argument: $1" >&2
      usage
      ;;
  esac
done

if [ "$ACTION" != "build" ] && [ -z "$SERIAL" ]; then
  echo "An explicit --serial is required; no default device is used." >&2
  usage
fi
case "$ACTION" in
  inspect|build) ;;
  test-input|test-output)
    case "$DEVICE_ID" in ''|*[!0-9]*) usage ;; esac
    case "$DURATION" in ''|*[!0-9]*) usage ;; esac
    [ "$DURATION" -ge 1 ] && [ "$DURATION" -le 30 ] || usage
    ;;
  *) usage ;;
esac

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
PROJECT_DIR=$(dirname -- "$SCRIPT_DIR")
SOURCE_FILE="$SCRIPT_DIR/route-probe/RouteProbe.java"
if [ -n "${MICR_PROBE_BUILD_DIR:-}" ]; then
  BUILD_DIR="$MICR_PROBE_BUILD_DIR"
else
  BUILD_DIR="$PROJECT_DIR/build/route-probe"
fi
OUTPUT_JAR="$BUILD_DIR/micr-route-probe.jar"
REMOTE_JAR="/data/local/tmp/micr-route-probe.jar"

SDK_ROOT=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
if [ -z "$SDK_ROOT" ] && [ -f "$PROJECT_DIR/local.properties" ]; then
  SDK_ROOT=$(sed -n 's/^sdk.dir=//p' "$PROJECT_DIR/local.properties" | tail -n 1)
fi
if [ -z "$SDK_ROOT" ] && command -v adb >/dev/null 2>&1; then
  ADB_FROM_PATH=$(command -v adb)
  SDK_FROM_ADB=$(dirname -- "$(dirname -- "$ADB_FROM_PATH")")
  if [ -f "$SDK_FROM_ADB/platforms/android-36/android.jar" ]; then SDK_ROOT="$SDK_FROM_ADB"; fi
fi
[ -n "$SDK_ROOT" ] || { echo "Set ANDROID_SDK_ROOT or ANDROID_HOME." >&2; exit 1; }

ANDROID_JAR="$SDK_ROOT/platforms/android-36/android.jar"
[ -f "$ANDROID_JAR" ] || { echo "Android 36 platform not found at: $ANDROID_JAR" >&2; exit 1; }

D8=""
for CANDIDATE in "$SDK_ROOT"/build-tools/*/d8; do
  if [ -x "$CANDIDATE" ]; then D8="$CANDIDATE"; fi
done
[ -n "$D8" ] || { echo "No executable d8 found under $SDK_ROOT/build-tools." >&2; exit 1; }

JDK_ROOT=${JAVA_HOME:-}
if [ -z "$JDK_ROOT" ] && [ -x /usr/libexec/java_home ]; then
  JDK_ROOT=$(/usr/libexec/java_home -v 17 2>/dev/null || true)
fi
if [ -n "$JDK_ROOT" ] && [ -x "$JDK_ROOT/bin/javac" ] && [ -x "$JDK_ROOT/bin/jar" ]; then
  JAVAC="$JDK_ROOT/bin/javac"
  JAR="$JDK_ROOT/bin/jar"
  JAVA_HOME="$JDK_ROOT"
  export JAVA_HOME
else
  JAVAC=$(command -v javac || true)
  JAR=$(command -v jar || true)
fi
[ -n "$JAVAC" ] || { echo "JDK 17 javac is required." >&2; exit 1; }
[ -n "$JAR" ] || { echo "JDK 17 jar is required." >&2; exit 1; }
case $("$JAVAC" -version 2>&1) in
  "javac 17"*) ;;
  *) echo "JDK 17 is required; set JAVA_HOME to a JDK 17 installation." >&2; exit 1 ;;
esac

mkdir -p "$BUILD_DIR"
WORK_DIR=$(mktemp -d "${TMPDIR:-/tmp}/micr-route-probe.XXXXXX")
CLASSES_DIR="$WORK_DIR/classes"
INPUT_JAR="$WORK_DIR/route-probe-classes.jar"
TEMP_OUTPUT_JAR="$WORK_DIR/micr-route-probe.jar"
mkdir -p "$CLASSES_DIR"
"$JAVAC" --release 8 -cp "$ANDROID_JAR" -d "$CLASSES_DIR" "$SOURCE_FILE"
"$JAR" cf "$INPUT_JAR" -C "$CLASSES_DIR" .
"$D8" --min-api 29 --output "$TEMP_OUTPUT_JAR" "$INPUT_JAR"
mv -f "$TEMP_OUTPUT_JAR" "$OUTPUT_JAR"

if [ "$ACTION" = "build" ]; then
  echo "$OUTPUT_JAR"
  exit 0
fi

command -v adb >/dev/null 2>&1 || { echo "adb is required." >&2; exit 1; }

adb -s "$SERIAL" get-state >/dev/null
adb -s "$SERIAL" shell "if [ -e '$REMOTE_JAR' ]; then chmod 600 '$REMOTE_JAR'; fi"
adb -s "$SERIAL" push "$OUTPUT_JAR" "$REMOTE_JAR" >/dev/null
adb -s "$SERIAL" shell chmod 400 "$REMOTE_JAR"
case "$ACTION" in
  inspect)
    adb -s "$SERIAL" shell "CLASSPATH='$REMOTE_JAR' app_process /system/bin com.micr.probe.RouteProbe inspect"
    ;;
  test-input)
    adb -s "$SERIAL" shell "CLASSPATH='$REMOTE_JAR' app_process /system/bin com.micr.probe.RouteProbe test-input '$DEVICE_ID' '$DURATION'"
    ;;
  test-output)
    adb -s "$SERIAL" shell "CLASSPATH='$REMOTE_JAR' app_process /system/bin com.micr.probe.RouteProbe test-output '$DEVICE_ID' '$DURATION'"
    ;;
esac
