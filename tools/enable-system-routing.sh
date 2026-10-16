#!/bin/sh
set -eu

usage() {
  echo "Usage: $0 --serial SERIAL [--apk PATH] [--stop]" >&2
  exit 2
}

SERIAL=""
APK=""
STOP=0
while [ "$#" -gt 0 ]; do
  case "$1" in
    --serial) [ "$#" -ge 2 ] || usage; SERIAL="$2"; shift 2 ;;
    --apk) [ "$#" -ge 2 ] || usage; APK="$2"; shift 2 ;;
    --stop) STOP=1; shift ;;
    -h|--help) usage ;;
    *) echo "Unknown argument: $1" >&2; usage ;;
  esac
done
[ -n "$SERIAL" ] || { echo "An explicit --serial is required." >&2; usage; }
command -v adb >/dev/null 2>&1 || { echo "adb is required." >&2; exit 1; }
adb -s "$SERIAL" get-state >/dev/null

if [ -n "$APK" ]; then
  [ -f "$APK" ] || { echo "APK not found: $APK" >&2; exit 1; }
  adb -s "$SERIAL" install -r "$APK" >/dev/null
fi

PACKAGE="com.micr.app"
COMPONENT="$PACKAGE/.MainActivity"
REMOTE_KEY="/data/local/tmp/micr-route.key"
REMOTE_LOG="/data/local/tmp/micr-route-server.log"
APK_PATH=$(adb -s "$SERIAL" shell pm path "$PACKAGE" | sed -n 's/^package://p' | head -n 1 | tr -d '\r')
[ -n "$APK_PATH" ] || { echo "Micr is not installed. Supply --apk PATH or install it first." >&2; exit 1; }

adb -s "$SERIAL" shell am start -W -n "$COMPONENT" >/dev/null
if ! adb -s "$SERIAL" shell run-as "$PACKAGE" test -r no_backup/route-key; then
  echo "Micr must be a debuggable build and opened once to create its route key." >&2
  exit 1
fi

# The secret travels only through pipes and a shell-owned 0600 file; it is never an argument or log line.
adb -s "$SERIAL" exec-out run-as "$PACKAGE" cat no_backup/route-key \
  | adb -s "$SERIAL" shell "umask 077; cat > '$REMOTE_KEY'"
adb -s "$SERIAL" shell chmod 600 "$REMOTE_KEY"

if [ "$STOP" -eq 1 ]; then
  adb -s "$SERIAL" shell "CLASSPATH='$APK_PATH' app_process /system/bin com.micr.app.SystemRouteClient stop"
  echo "Micr system routing restored and stopped."
  exit 0
fi

if adb -s "$SERIAL" shell "CLASSPATH='$APK_PATH' app_process /system/bin com.micr.app.SystemRouteClient ping" >/dev/null 2>&1; then
  if [ -z "$APK" ]; then
    echo "Micr system routing is already authenticated and ready."
    exit 0
  fi
  echo "Restoring routes and restarting the helper with the installed APK..."
  adb -s "$SERIAL" shell "CLASSPATH='$APK_PATH' app_process /system/bin com.micr.app.SystemRouteClient stop" >/dev/null
  ATTEMPT=0
  while [ "$ATTEMPT" -lt 10 ]; do
    if ! adb -s "$SERIAL" shell "CLASSPATH='$APK_PATH' app_process /system/bin com.micr.app.SystemRouteClient ping" >/dev/null 2>&1; then
      break
    fi
    ATTEMPT=$((ATTEMPT + 1))
    sleep 1
  done
fi

adb -s "$SERIAL" shell "nohup sh -c 'CLASSPATH=\"$APK_PATH\" app_process /system/bin com.micr.app.SystemRouteServer' >'$REMOTE_LOG' 2>&1 </dev/null &"

ATTEMPT=0
while [ "$ATTEMPT" -lt 10 ]; do
  if adb -s "$SERIAL" shell "CLASSPATH='$APK_PATH' app_process /system/bin com.micr.app.SystemRouteClient ping" >/dev/null 2>&1; then
    echo "Micr system routing is authenticated and ready on $SERIAL."
    exit 0
  fi
  ATTEMPT=$((ATTEMPT + 1))
  sleep 1
done

echo "The route helper did not authenticate. If Micr was reinstalled, reboot the phone and run setup again. Device log: $REMOTE_LOG" >&2
exit 1
