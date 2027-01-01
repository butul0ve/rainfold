#!/usr/bin/env bash
set -euo pipefail

# The workflow owns a fresh AVD on this port. Never select an attached device.
export PATH="$ANDROID_HOME/platform-tools:$PATH"
export ANDROID_SERIAL=emulator-5554
export ANDROID_USER_HOME="$RUNNER_TEMP/rainfold-android"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
api=${1:?missing Android API level}
suite=${2:?missing test suite}
case "$suite" in
  smoke) methods=(backgroundControls prepareRestore restoredScene) ;;
  weekly) methods=(twoHourPlayback) ;;
  *) exit 2 ;;
esac
mkdir -p emulator-results
image="system-images;android-${api};google_apis;x86_64"
sdk_tools="$ANDROID_HOME/cmdline-tools/latest/bin"
"$sdk_tools/sdkmanager" "platform-tools" "emulator" "$image"
"$sdk_tools/avdmanager" create avd --name rainfold-ci --package "$image" --device pixel_2
"$ANDROID_HOME/emulator/emulator" -list-avds | grep -Fx rainfold-ci

"$ANDROID_HOME/emulator/emulator" -avd rainfold-ci -port 5554 -accel on \
  -no-window -no-snapshot -no-boot-anim -gpu swiftshader_indirect \
  > emulator-results/emulator.log 2>&1 &
emulator_pid=$!
cleanup() {
  if [[ $? != 0 ]]; then
    timeout 10 adb logcat -d -t 8000 > emulator-results/system.log || true
    timeout 10 adb shell dumpsys audio > emulator-results/audio.txt || true
  fi
  kill "$emulator_pid" 2>/dev/null || true
}
trap cleanup EXIT
timeout 240 adb wait-for-device
timeout 300 bash -c 'until [[ $(adb shell getprop sys.boot_completed | tr -d "\r") == 1 ]]; do sleep 2; done'
adb install -g app/build/outputs/apk/debug/app-debug.apk
adb install -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -v threadtime RainfoldAudio:D AndroidRuntime:E '*:S' > emulator-results/playback.log &
for method in "${methods[@]}"; do
  report="emulator-results/$method.txt"
  args=(-e suite "$suite")
  if [[ "$method" == prepareRestore ]]; then
    adb shell pm clear com.rainfold.app
    method=restoredScene
    args+=(-e restorePhase prepare)
  elif [[ "$method" == restoredScene ]]; then
    args+=(-e restorePhase verify)
    adb shell am force-stop com.rainfold.app
  fi
  adb shell am instrument -w -r "${args[@]}" -e class "com.rainfold.app.PlaybackEmulatorTest#$method" \
    com.rainfold.app.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$report"
  # am instrument can exit successfully after an assertion failure or an empty run.
  grep -Fxq 'OK (1 test)' "$report"
done

if [[ "$suite" == smoke && "$api" -ge 35 ]]; then
  # Cover Compose UI playback-stop flows that require a real Android AudioTrack implementation.
  ui_methods=(
    timedPlaybackPausesSeeksAndResumes
    infinitePlaybackHasNoTimerOrSeekControl
    focusSettingsAndStoppingWithoutCompletion
  )
  for method in "${ui_methods[@]}"; do
    adb shell input keyevent KEYCODE_WAKEUP
    adb shell wm dismiss-keyguard
    report="emulator-results/NightWindowUiTest-$method.txt"
    adb shell am instrument -w -r -e class "com.rainfold.app.NightWindowUiTest#$method" \
      com.rainfold.app.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$report"
    grep -Fxq 'OK (1 test)' "$report"
  done
fi