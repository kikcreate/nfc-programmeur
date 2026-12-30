#!/bin/sh
# Essai sur émulateur : l'appli s'ouvre, défile, et un patch ouvre la bonne fenêtre.
set -e
APK=telecommande-tv/app/build/outputs/apk/debug/app-debug.apk
P=com.kikcreate.telecommandetv
adb install -r "$APK"
adb logcat -c
adb shell am start -W -n $P/.MainActivity
sleep 4
adb exec-out screencap -p > apercu-1.png
adb shell input swipe 500 1500 500 300
sleep 2
adb exec-out screencap -p > apercu-2.png
# Une TV déjà choisie, mais éteinte : le patch doit afficher la fenêtre d'attente.
adb shell "run-as $P sh -c 'mkdir -p shared_prefs; echo \"<map><string name=\\\"ip\\\">10.0.2.99</string><string name=\\\"mac\\\">aa:bb:cc:dd:ee:ff</string></map>\" > shared_prefs/tv.xml'"
adb shell am force-stop $P
adb shell am start -W -a android.nfc.action.NDEF_DISCOVERED -d "tvsamsung://go?a=netflix" -c android.intent.category.DEFAULT
sleep 4
adb exec-out screencap -p > apercu-3.png
adb shell pidof $P
if adb logcat -d | grep -A15 "FATAL EXCEPTION"; then exit 1; fi
