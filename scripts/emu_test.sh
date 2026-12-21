#!/bin/bash
set -x
P=com.akhil.dailywalls
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb logcat -c
prefs() { echo "===== PREFS: $1"; adb shell run-as $P cat shared_prefs/*.xml | grep -v 'tasteWords\|used\|history\|dislikedSigs' | cut -c1-400; adb shell run-as $P ls -la files/pool 2>/dev/null; }
adb shell am start -n $P/.MainActivity
sleep 5
adb shell input keyevent KEYCODE_HOME
for i in 1 2 3 4 5 6 7 8 9 10 11 12; do sleep 15; c=$(adb shell run-as $P ls files/pool 2>/dev/null | wc -l); echo "t=$((i*15))s pool files=$c"; done
prefs "after open + 3 min"
echo "===== TAP NEXT 1"
adb shell dumpsys wallpaper | grep -i "mWallpaperComponent\|mWidth\|mHeight" | head -5
adb shell am broadcast -n $P/.WallWidget -a $P.NEXT
sleep 40
prefs "after next 1"
echo "===== TAP NEXT 2"
adb shell am broadcast -n $P/.WallWidget -a $P.NEXT
sleep 40
prefs "after next 2"
echo "===== TAP NEXT 3 (rapid x3)"
for i in 1 2 3; do adb shell am broadcast -n $P/.WallWidget -a $P.NEXT; sleep 2; done
sleep 60
prefs "after rapid next"
echo "===== WORKMANAGER"
adb shell dumpsys jobscheduler | grep -A3 "$P" | head -40
echo "===== LOGCAT"
adb logcat -d | grep -iE "dailywalls|Engine|WallWidget|Upright|Pinterest|WM-|AndroidRuntime|FATAL" | grep -v "^--" | tail -300
exit 0
