#!/usr/bin/env bash
# Runs the setup screen's tests on the phone adb is connected to, and pulls back the pictures they
# take. CI's emulator only: the tests clear the Apple Home pairing.
set -euo pipefail
cd "$(dirname "$0")"
PKG=org.humanshaped.garageagent

./gradlew --no-daemon assembleDebug assembleDebugAndroidTest
# A fresh emulator's launcher can stop responding, and its dialog takes the focus and the pictures.
adb shell settings put global hide_error_dialogs 1
adb shell am force-stop com.google.android.apps.nexuslauncher
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class "$PKG.ScreenTest" "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tee screen-tests.txt
mkdir -p screens
adb pull "/sdcard/Android/data/$PKG/files/screens/." screens/
grep -q '^OK (' screen-tests.txt
