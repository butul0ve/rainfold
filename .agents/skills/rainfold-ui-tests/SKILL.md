---
name: rainfold-ui-tests
description: Design, run, and review Rainfold Compose instrumentation tests for Night Window player flows, scenes, favorites, and settings restoration.
---

# Rainfold Compose UI tests

- Start with `NightWindowUiTest` for Compose flows and `PlaybackEmulatorTest` for background controls and the existing two-phase scene restoration check. Compare the nearest tests with the visible controls and documented behavior. Cover the closest supported gap when the proposed action already has coverage or the UI cannot perform it.
- For each case, identify the starting state, user action, and visible result. Launch the real player from deterministic state, reset playback preferences and the separate bedtime reminder through its normal configuration API, and set a known locale. Preserve prepared data only during an explicit restart verification. Tests must run independently of suite order.
- Use resource-backed semantics and scroll lazy content into view. Wait for the specific state published by `PlaybackService`. Verify the stored recipe by selecting it again, assert the contents and empty state of the favorites filter, and check restored values and idle transport. Use the root containing the system time picker's confirm button when interacting with that dialog.
- A recreated Activity checks UI recreation. For a process restart, run only `sleepSettingsRestoreInIdle` to prepare settings through the UI. After instrumentation finishes, force-stop Rainfold, then run that method again with `-e restoreSleepSettings verify` and keep its preferences. Reproduce an observed mismatch before calling it a defect. Record plausible untested failure modes as risks.
- Build with Gradle Wrapper tasks `:app:assembleDebug` and `:app:assembleDebugAndroidTest`. Verify the approved emulator's AVD name, API and serial, then install both fresh APKs and run instrumentation on that serial.

```text
adb -s SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
adb -s SERIAL install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s SERIAL shell am instrument -w -r -e class com.rainfold.app.NightWindowUiTest com.rainfold.app.test/androidx.test.runner.AndroidJUnitRunner
```

- For either restart phase use the selector `com.rainfold.app.NightWindowUiTest#sleepSettingsRestoreInIdle`.
- Report build, first instrumentation run and repeat separately. Save each run's XML or raw runner output, count passes, failures and skips, and distinguish Activity recreation, process restart, and any untested behavior.