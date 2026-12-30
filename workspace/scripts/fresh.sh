#!/usr/bin/env bash
# Fresh Desktop/Android round, originally kept in Claude's temporary scratchpad.
set -euo pipefail
umask 077

device=${1:?Usage: bash workspace/scripts/fresh.sh ADB_SERIAL}
android_root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)
desktop_root=$(cd -- "$android_root/../kryptopass-desktop" && pwd)
state_dir="${XDG_STATE_HOME:-$HOME/.local/state}/kryptopass-dev"
round_dir="$state_dir/fresh/$(date +%Y%m%d-%H%M%S)-$$"
desktop_log="$state_dir/desktop-run.log"
apk="$android_root/app/build/outputs/apk/debug/app-debug.apk"
package=org.kryptopass.android.preview

adb -s "$device" get-state >/dev/null
mkdir -p "$round_dir"
if [[ -f "$desktop_log" ]]; then
    cp -p -- "$desktop_log" "$round_dir/desktop-before.log"
fi
adb -s "$device" logcat -d -v time > "$round_dir/phone-before.log" 2>/dev/null || true
printf 'Logs de la ronda: %s\n' "$round_dir"

# Stop before resetting either app if a build fails.
if ! (cd -- "$android_root" && ./gradlew :app:assembleDebug) > "$round_dir/android-build.log" 2>&1; then
    tail -80 -- "$round_dir/android-build.log"
    exit 1
fi
if ! (cd -- "$desktop_root" && cargo build) > "$round_dir/desktop-build.log" 2>&1; then
    tail -80 -- "$round_dir/desktop-build.log"
    exit 1
fi

pkill -f 'target/debug/kryptopass-desktop$' || true
sleep 2
(cd -- "$desktop_root" && just dev-reset) | tee "$round_dir/reset.log"
if adb -s "$device" shell pm path "$package" >/dev/null 2>&1; then
    adb -s "$device" uninstall "$package"
fi
adb -s "$device" install "$apk"
adb -s "$device" logcat -c
adb -s "$device" shell am start -n "$package/org.kryptopass.android.MainActivity"

cd -- "$desktop_root"
QT_FORCE_STDERR_LOGGING=1 \
    RUST_LOG=info,kryptopass_lan=debug,kryptopass_peers=debug,kryptopass_devices=debug \
    setsid nohup just run > "$desktop_log" 2>&1 < /dev/null &
printf 'Android abierto; Desktop arrancando. Log: %s\n' "$desktop_log"
