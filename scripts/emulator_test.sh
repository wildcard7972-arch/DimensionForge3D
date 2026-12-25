#!/bin/sh
# Runs the on-device render tests and prints what they logged. Used by CI.
adb logcat -G 16M
adb logcat -c
./gradlew -Pemulator :app:connectedDebugAndroidTest
status=$?
adb logcat -d -s DFSHOT:I Filament:W AndroidRuntime:E TestRunner:I DEBUG:F
exit $status
