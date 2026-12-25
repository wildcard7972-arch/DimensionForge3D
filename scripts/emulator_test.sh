#!/bin/sh
# Runs the on-device render tests and prints what they logged. Used by CI.
adb logcat -G 16M
adb logcat -c
# Stream to a file while testing, so the log survives if the emulator dies.
adb logcat -v brief > /tmp/device.log 2>&1 &
logger=$!
timeout 600 ./gradlew -Pemulator :app:connectedDebugAndroidTest
status=$?
kill $logger 2>/dev/null
grep -E 'DFSHOT|Filament|AndroidRuntime|TestRunner|DEBUG +\(|libc +\(|dimensionforge' /tmp/device.log | tail -300
exit $status
