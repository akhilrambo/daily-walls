#!/bin/bash
# Does the Next task always end, and does the app survive Android 15+'s time limit?
P=com.akhil.dailywalls
T="[$1]"
adb install -r app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb shell device_config set_sync_disabled_for_tests persistent
adb shell device_config put activity_manager data_sync_fgs_timeout_duration ${2:-150000}
state() { n=$(adb shell dumpsys activity services $P | grep -c "isForeground=true"); echo "$T $1: running=$n crashes=$(adb shell dumpsys activity exit-info $P | grep -cE 'reason=(4|5|6) ') pool=$(adb shell run-as $P ls files/pool | wc -l)"; }
nxt() { adb shell am start-foreground-service -n $P/.NextService -a $P.svc.NEXT >/dev/null; }
adb shell am start -n $P/.MainActivity >/dev/null; sleep 5; adb shell input keyevent KEYCODE_HOME; sleep 70
state "after first fill"
for i in 1 2 3 4 5 6; do nxt; done
for i in 1 2 3 4 5 6 7 8 9; do sleep 30; state "rapid taps +$((i*30))s"; done
for i in 1 2 3 4 5 6; do nxt; sleep 25; state "later tap $i"; adb shell "run-as $P sh -c 'cat shared_prefs/daily_walls.xml'" | grep -oE 'name="(nextResult|curTheme)">[^<]*' | tr "\n" " " | sed "s/^/$T /"; echo; done
adb shell "run-as $P sh -c 'cat shared_prefs/daily_walls.xml'" | grep -oE 'name="(nextResult|fetchLog|lastCrash)">[^<]*' | sed "s/^/$T /"
adb shell dumpsys activity exit-info $P | grep -E "reason=|description=" | sed "s/^/$T /" | head -20
adb logcat -d | grep -A6 "FATAL EXCEPTION" | sed "s/^/$T /" | head -40
exit 0
