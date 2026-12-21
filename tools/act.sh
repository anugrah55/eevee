#!/bin/bash
# Runs actions on the phone (debug build): tools/act.sh '{"a":"tap","id":4}' ['{"a":"back"}' ...]
# With no arguments it prints the current element list.
run() { adb logcat -c; adb shell am broadcast --user 0 -n io.github.anugrah55.agent/.DebugReceiver "$@" >/dev/null; }
look() { run -a eevee.LOOK; sleep 0.4; adb logcat -d -v raw -s EeveeScreen; }
if [ $# = 0 ]; then look; exit; fi
for json in "$@"; do
  run -a eevee.ACT --es json "'$json'"
  for _ in $(seq 40); do out=$(adb logcat -d -v raw -s EeveeAct | grep -v '^---'); [ -n "$out" ] && break; sleep 0.2; done
  echo "${out:-NO RESULT for $json}"
done
