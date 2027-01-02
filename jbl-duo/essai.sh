#!/bin/sh
# Essai sur émulateur : l'appli s'ouvre et la puce ouvre la fenêtre d'attente. Aucune enceinte ici.
set -e
P=com.kikcreate.jblduo
adb install -r jbl-duo/app/build/outputs/apk/debug/app-debug.apk
adb logcat -c
adb shell am start -W -n $P/.MainActivity
sleep 4
adb exec-out screencap -p > apercu-1.png
adb shell pm grant $P android.permission.BLUETOOTH_SCAN
adb shell pm grant $P android.permission.BLUETOOTH_CONNECT
adb shell svc bluetooth enable || true
sleep 5
adb shell "run-as $P sh -c 'mkdir -p shared_prefs; echo \"<map><boolean name=\\\"ready\\\" value=\\\"true\\\" /></map>\" > shared_prefs/jbl.xml'"
adb shell am force-stop $P
adb shell am start -W -a android.nfc.action.NDEF_DISCOVERED -d "jblduo://toggle" -c android.intent.category.DEFAULT
sleep 9
adb exec-out screencap -p > apercu-2.png
adb shell pidof $P
if adb logcat -d | grep -A15 "FATAL EXCEPTION"; then exit 1; fi
