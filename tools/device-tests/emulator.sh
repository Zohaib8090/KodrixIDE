#!/usr/bin/env bash
# Starts a headless emulator and waits until it is ready. Used by CI; needs KVM.
# Usage: emulator.sh <api level> [avd name]
set -euo pipefail
api="$1"; name="${2:-kodrix}"
sdk="$ANDROID_HOME"
# Without this, avdmanager writes to a folder where the emulator does not look.
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
manager=$(find "$sdk" -type f -name sdkmanager | sort -V | tail -n1)
image="system-images;android-$api;google_apis;x86_64"
yes | "$manager" --licenses > /dev/null || true
"$manager" --install "$image" emulator platform-tools > /dev/null
echo no | "$(dirname "$manager")/avdmanager" create avd --force -n "$name" -k "$image" -d pixel_6 > /dev/null
config="$ANDROID_AVD_HOME/$name.avd/config.ini"
printf 'disk.datapartition.size=12G\nhw.ramSize=4096\nhw.keyboard=no\n' >> "$config"
nohup "$sdk/emulator/emulator" -avd "$name" -no-window -no-audio -no-boot-anim -no-snapshot \
  -gpu swiftshader_indirect -camera-back none -camera-front none > emulator.log 2>&1 &
timeout 90 adb wait-for-device || { tail -n 40 emulator.log; exit 1; }
for _ in $(seq 150); do
  [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break
  sleep 2
done
[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] || { tail -n 40 emulator.log; exit 1; }
# Still pictures and a screen that settles: no animations, no lock screen.
for s in window_animation_scale transition_animation_scale animator_duration_scale; do
  adb shell settings put global "$s" 0
done
# The on-screen keyboard, as on a phone.
adb shell settings put secure show_ime_with_hard_keyboard 1
# The launcher is slow to start here, and its "isn't responding" message would cover the app.
adb shell settings put global hide_error_dialogs 1
adb shell input keyevent 82
echo "READY: Android $(adb shell getprop ro.build.version.release)"
