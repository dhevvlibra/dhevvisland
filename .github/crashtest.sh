#!/bin/bash
set -x
P=com.dhevv.island
adb install -r DhevIsland.apk
adb shell appops set $P SYSTEM_ALERT_WINDOW allow
adb shell cmd notification allow_listener $P/$P.IslandListener
adb logcat -c
adb shell am start -n $P/.MainActivity
sleep 8
adb exec-out screencap -p > shot1.png
adb shell settings put secure enabled_accessibility_services $P/$P.IslandA11y
adb shell settings put secure accessibility_enabled 1
sleep 8
SIZE=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); W=${SIZE%x*}
adb shell input keyevent KEYCODE_HOME
sleep 3
for y in 20 35 50; do adb shell input tap $((W/2)) $y; sleep 2.5; done
adb exec-out screencap -p > shot2.png
sleep 2
adb shell am start -n $P/.MainActivity
sleep 4
adb shell uiautomator dump /sdcard/ui.xml >/dev/null
B=$(adb shell cat /sdcard/ui.xml | grep -o 'content-desc="Ganti mode gelap / terang"[^>]*bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | grep -o '\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]')
echo "toggle bounds: $B"
if [ -n "$B" ]; then
  read x1 y1 x2 y2 <<< $(echo $B | tr -d '[]' | tr ',' ' ' | sed 's/\]\[/ /')
  N=$(echo $B | grep -o '[0-9]*' | tr '\n' ' '); set -- $N
  adb shell input tap $((($1+$3)/2)) $((($2+$4)/2)); sleep 3
  adb exec-out screencap -p > shot3.png
  adb shell input tap $((($1+$3)/2)) $((($2+$4)/2)); sleep 3
fi
adb logcat -d > logcat.txt
echo "===== CRASH ====="
grep -A45 "FATAL EXCEPTION" logcat.txt | head -120 || true
echo "===== DONE ====="
