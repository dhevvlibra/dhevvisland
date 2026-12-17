#!/bin/bash
P=com.dhevv.island
dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml; }
tapattr() { # $1 = atribut (text|content-desc), $2 = potongan nilai
  B=$(dump | grep -o "$1=\"[^\"]*$2[^\"]*\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" | head -1 | grep -o '\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]')
  echo "tap $1~'$2' -> ${B:-TIDAK KETEMU}"
  [ -z "$B" ] && return 1
  set -- $(echo $B | grep -o '[0-9]*' | tr '\n' ' ')
  adb shell input tap $((($1+$3)/2)) $((($2+$4)/2)); return 0
}
texts() { dump | grep -o 'text="[^"]\+"' | head -${1:-40}; }

adb install -r DhevIsland.apk >/dev/null
adb shell appops set $P SYSTEM_ALERT_WINDOW allow
adb shell cmd notification allow_listener $P/$P.IslandListener
adb logcat -c
adb shell am start -n $P/.MainActivity >/dev/null
sleep 8
adb shell settings put secure enabled_accessibility_services $P/$P.IslandA11y
adb shell settings put secure accessibility_enabled 1
sleep 8
SIZE=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); W=${SIZE%x*}
adb shell input keyevent KEYCODE_HOME; sleep 3
for y in 20 35 50; do adb shell input tap $((W/2)) $y; sleep 2.5; done
adb shell input keyevent KEYCODE_HOME; sleep 2

echo "===== TEMA ====="
adb shell am start -n $P/.MainActivity >/dev/null; sleep 4
tapattr content-desc "Ganti mode gelap" && sleep 3 && tapattr content-desc "Ganti mode gelap" && sleep 3

echo "===== AI ====="
tapattr text "Fitur"; sleep 3
texts 3 | tail -1
tapattr content-desc "Mode hyperaktif"; sleep 7
tapattr text "Ngobrol sekarang"; sleep 4
POS=$(adb logcat -d -s DhevAI | grep "pos input" | tail -1)
echo "posisi: $POS"
set -- $(echo "$POS" | grep -o 'input [0-9]* [0-9]* send [0-9]* [0-9]*' | tr -d 'a-z')
if [ -n "$1" ]; then
  adb shell input tap $1 $2; sleep 2
  adb shell input text "halo"; sleep 1
  adb shell input keyevent KEYCODE_BACK; sleep 1   # tutup keyboard dulu (tombol back pertama)
  adb shell input tap $3 $4; sleep 3
fi
adb shell input keyevent KEYCODE_BACK; sleep 3
tapattr content-desc "Mode hyperaktif"; sleep 8
echo "--- double tap AI & long press tidak dites (butuh gestur)"

adb logcat -d > logcat.txt
echo "===== LOG AI ====="
grep "DhevAI" logcat.txt | cut -c1-200
echo "===== CRASH ====="
grep -A40 "FATAL EXCEPTION" logcat.txt | head -100
grep "E AndroidRuntime" logcat.txt | head -5
echo "===== DONE ====="
