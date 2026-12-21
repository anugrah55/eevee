#!/bin/bash
# Builds, installs and re-enables Eevee on the connected test phone without touching other services.
set -e
cd "$(dirname "$0")/.."
export JAVA_HOME=${JAVA_HOME_21:-/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home}
[ "$1" = "--no-build" ] || ./gradlew :app:assembleDebug -q
SVC=io.github.anugrah55.agent/io.github.anugrah55.agent.AgentService
for try in 1 2; do
  # The USB link drops now and then, and a dropped install would otherwise wait for ever.
  timeout 40 adb install -r --user 0 app/build/outputs/apk/debug/app-debug.apk | tail -1 && break
  timeout 20 adb wait-for-device
done
OTHERS=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r' | tr ':' '\n' | grep -v -e "^$SVC$" -e '^null$' -e '^$' | paste -sd: - || true)
# Off and on again, so Android binds the new build.
adb shell settings put secure enabled_accessibility_services "'${OTHERS}'"
# Turning it back on too early leaves the new service without a connection, and so blind.
for _ in $(seq 20); do adb shell dumpsys accessibility | grep "Bound services" | grep -q "Eevee" || break; sleep 0.2; done
sleep 0.5
adb shell settings put secure enabled_accessibility_services "'${OTHERS:+$OTHERS:}$SVC'"
adb shell settings put secure accessibility_enabled 1
for _ in $(seq 20); do
  adb shell dumpsys accessibility | grep -A6 "Bound services" | grep -q "Eevee" && { echo "service bound"; exit 0; }
  sleep 0.25
done
echo "service did not bind"; exit 1
