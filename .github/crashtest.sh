#!/bin/bash
set -x
P=com.dhevv.island
dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml; }
tapdesc() { # tap elemen berdasarkan content-desc atau text
  B=$(dump | grep -o "\(content-desc\|text\)=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" | head -1 | grep -o '\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]')
  echo "tap '$1' -> $B"
  [ -z "$B" ] && return 1
  N=$(echo $B | grep -o '[0-9]*' | tr '\n' ' '); set -- $N
  adb shell input tap $((($1+$3)/2)) $((($2+$4)/2)); return 0
}
texts() { dump | grep -o 'text="[^"]\+"' | head -${1:-40}; }

adb install -r DhevIsland.apk
adb shell appops set $P SYSTEM_ALERT_WINDOW allow
adb shell cmd notification allow_listener $P/$P.IslandListener
adb logcat -c
adb shell am start -n $P/.MainActivity
sleep 8
adb shell settings put secure enabled_accessibility_services $P/$P.IslandA11y
adb shell settings put secure accessibility_enabled 1
sleep 8
SIZE=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); W=${SIZE%x*}
adb shell input keyevent KEYCODE_HOME
sleep 3
for y in 20 35 50; do adb shell input tap $((W/2)) $y; sleep 2.5; done
adb shell input keyevent KEYCODE_HOME
sleep 2

echo "===== TEMA ====="
adb shell am start -n $P/.MainActivity
sleep 4
tapdesc "Ganti mode gelap / terang" && sleep 3 && tapdesc "Ganti mode gelap / terang" && sleep 3

echo "===== AI ====="
adb shell am force-stop $P >/dev/null 2>&1 || true
sleep 1
adb shell am start -n $P/.MainActivity --ei tab 1
sleep 5
texts 30
tapdesc "Mode hyperaktif"; sleep 5
echo "--- setelah hyperaktif ON:"; dump | grep -o 'text="[^"]*\(Dhevi\|dap\)[^"]*"' | head
tapdesc "💬  Ngobrol sekarang"; sleep 4
echo "--- layar obrolan:"; texts 30
adb shell input text "halo"
tapdesc "↑"; sleep 3
tapdesc "✕"; sleep 3
tapdesc "Mode hyperaktif"; sleep 6

adb logcat -d > logcat.txt
echo "===== CRASH ====="
grep -A45 "FATAL EXCEPTION" logcat.txt | head -120 || true
grep -E "AndroidRuntime|dhevv" logcat.txt | grep -iE "exception|error" | head -20 || true
echo "===== DONE ====="
