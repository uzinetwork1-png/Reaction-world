#!/usr/bin/env bash
# Runs inside the Android emulator: installs the APK, opens the app, checks it did not crash.
set -x
APK=android/app/build/outputs/apk/debug/app-debug.apk
PKG=com.rexavenue.reactionworld
mkdir -p smoke
adb install -r "$APK" 2>&1 | tee smoke/install.txt
adb logcat -c
adb shell pm grant $PKG android.permission.CAMERA || true
adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1
sleep 25
adb exec-out screencap -p > smoke/home.png
adb shell pidof $PKG > smoke/pid.txt || true
adb logcat -d -s AndroidRuntime:E chromium:E > smoke/crash.txt || true
adb shell getprop ro.build.version.release > smoke/android.txt
cat smoke/pid.txt smoke/crash.txt smoke/android.txt
test -s smoke/pid.txt
