#!/usr/bin/env bash
# All Android operations are pinned to this project's own AVD.
set -euo pipefail
cd "$(dirname "$0")/.."
if test -f .local/env.sh; then source .local/env.sh; fi
# Choose an explicitly dedicated disposable AVD and non-default ADB port.
: "${RW_TEST_AVD:?Set the dedicated test AVD name}"
: "${RW_TEST_ADB_PORT:?Set a free non-default ADB server port}"
: "${RW_TEST_EMULATOR_PORT:?Set a free even emulator console port}"
avd_name="$RW_TEST_AVD"
adb_port="$RW_TEST_ADB_PORT"
emulator_port="$RW_TEST_EMULATOR_PORT"
if ! [[ "$avd_name" =~ ^[A-Za-z0-9_.-]+$ && "$adb_port" =~ ^[1-9][0-9]{0,4}$ && "$emulator_port" =~ ^[1-9][0-9]{3}$ ]] ||
   (( adb_port < 1024 || adb_port > 65535 || adb_port == 5037 || emulator_port < 5554 || emulator_port > 5682 ||
      emulator_port % 2 != 0 || adb_port == emulator_port || adb_port == emulator_port + 1 )); then
    echo 'Invalid dedicated ADB/AVD settings' >&2
    exit 2
fi
export ANDROID_ADB_SERVER_PORT="$adb_port"
serial="emulator-$emulator_port"
rw_adb() { adb -P "$adb_port" -s "$serial" "$@"; }
rw_verify() {
    test "$(rw_adb emu avd name | head -n 1 | tr -d '\r')" = "$avd_name"
    test "$(rw_adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
}
if [[ "${1:-}" = start || "${1:-}" = biometric ]]; then
    options=()
    memory=1280
    if [[ "$1" = biometric ]]; then options+=(-read-only); memory=1536; fi
    adb -P "$adb_port" start-server
    exec emulator -avd "$avd_name" "${options[@]}" -port "$emulator_port" -no-window -no-snapshot -no-boot-anim -no-audio -no-metrics \
        -gpu swiftshader -feature -Vulkan -cores 2 -memory "$memory" -camera-back none -camera-front none
fi
rw_verify
rw_test_metadata() {
    printf 'Test run UTC %s; AVD %s; package dev.rw.console.debug; class %s\n' "$(date -u +%FT%TZ)" "$avd_name" "$1"
    rw_adb shell dumpsys package dev.rw.console.debug | awk '/versionCode=/ && !found {print $1; found=1} END{if(!found) exit 1}'
    rw_adb shell getprop ro.build.version.sdk
    rw_adb shell wm size
    rw_adb shell wm density
    rw_adb shell settings get system font_scale
}
case "${1:-}" in
    install)
        rw_adb install -r app/build/outputs/apk/debug/app-debug.apk
        rw_adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
        ;;
    phone|tablet|large)
        case "$1" in
            phone) size=720x1536; density=300; scale=1.0 ;;
            tablet) size=1280x864; density=180; scale=1.0 ;;
            large) size=720x1536; density=300; scale=1.4 ;;
        esac
        rw_adb shell wm size "$size"
        rw_adb shell wm density "$density"
        rw_adb shell settings put system font_scale "$scale"
        rw_adb shell input keyevent KEYCODE_WAKEUP
        rw_adb shell wm dismiss-keyguard
        # A slow host makes System UI ANR at boot; the focused ANR dialog makes API 31+ deny clipboard reads.
        rw_adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null
        mkdir -p .local/tmp
        { rw_test_metadata dev.rw.console.DemoScreensTest; rw_adb shell am instrument -w -e class dev.rw.console.DemoScreensTest dev.rw.console.debug.test/androidx.test.runner.AndroidJUnitRunner; } | tee ".local/tmp/instrument-$1.txt"
        grep -q 'OK (1 test)' ".local/tmp/instrument-$1.txt"
        mkdir -p "docs/screens/$1"
        for name in home users user user-copy subscription keys user-edit nodes node node-edit more home-en-light squads squad external config hosts host-edit user-connections node-connections template-json template-yaml page page-brand usage; do
            rw_adb exec-out run-as dev.rw.console.debug cat "cache/demo-$name.png" > "docs/screens/$1/$name.png"
            file "docs/screens/$1/$name.png" | grep 'PNG image data'
        done
        ;;
    check)
        mkdir -p .local/tmp
        { rw_test_metadata dev.rw.console.ConsoleTest; rw_adb shell am instrument -w -e class dev.rw.console.ConsoleTest dev.rw.console.debug.test/androidx.test.runner.AndroidJUnitRunner; } | tee .local/tmp/ui-check.txt
        grep -Eq 'OK \([0-9]+ tests?\)' .local/tmp/ui-check.txt
        ;;
    stop)
        rw_adb emu kill
        ;;
    *) echo 'Use start, install, phone, tablet, large, check or stop' >&2; exit 2 ;;
esac
