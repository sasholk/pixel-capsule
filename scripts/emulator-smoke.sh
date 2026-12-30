#!/usr/bin/env bash
# Only for a fresh, disposable, portrait Android 35+ AVD.
set -euo pipefail
cd "$(dirname "$0")/.."
app=dev.pixel.capsule
out=app/build/reports/smoke
mkdir -p "$out"
rm -f "$out"/*.png "$out"/*.txt
[[ $(adb shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]] || { echo "Refusing non-emulator"; exit 1; }
[[ $(adb shell getprop ro.build.version.sdk | tr -d '\r') -ge 35 ]]
old=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
[[ -z "$old" || "$old" == null ]] || { echo "Use a clean AVD without accessibility services"; exit 1; }
[[ -z $(adb shell pm list packages "$app") ]] || { echo "Use a clean AVD without Pixel Capsule"; exit 1; }
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
cleanup() {
    set +e
    adb shell cmd statusbar collapse
    adb shell cmd battery reset
    adb shell settings delete secure enabled_accessibility_services
    adb shell settings put secure accessibility_enabled 0
    adb shell cmd notification disallow_listener "$app/$app.SessionAccess"
    adb uninstall "$app.test"
    adb uninstall "$app"
}
trap cleanup EXIT
adb install -t app/build/outputs/apk/debug/app-debug.apk
adb install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell input keyevent KEYCODE_HOME
adb logcat -c
status=0
timeout 420 adb shell am instrument -w -r "$app.test/$app.CapsuleSmoke" | tee "$out/result.txt" || status=$?
adb logcat -d -s AndroidRuntime:E ActivityManager:W AccessibilityManagerService:W > "$out/logcat.txt"
adb exec-out run-as "$app" tar -cf - -C files/smoke . | tar -xf - -C "$out"
[[ "$status" == 0 ]]
grep -q 'INSTRUMENTATION_RESULT: capsule=PASS' "$out/result.txt"
grep -q 'INSTRUMENTATION_CODE: -1' "$out/result.txt"
test -s "$out/12-released.png"
