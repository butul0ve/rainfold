---
name: rainfold-apksim
description: Build, launch, inspect, visually verify, and run automated Rainfold UI smoke tests autonomously in Google APKSim (droidsim) without an Android emulator or device.
---

# Rainfold autonomous UI verification with APKSim

Use this workflow to verify UI, Compose layout, localization, scenes, mixer, timer, and persistence changes locally without touching a connected phone or Android Emulator.

## Prerequisites

- Android CLI (`~/.local/bin/android` or on `PATH`) with `ANDROID_CLI_APKSIM=1`.
- JDK 21 (`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home` on macOS or Temurin 21 on Linux).
- Python 3.9+ (standard library only; no global packages required).

## Autonomous verification loop (build -> run -> inspect -> verify)

1. **Build and run the full smoke suite** (one command; exits `0` on pass, `1` on test failure, `2` on setup error):

   ```bash
   bash tools/apksim/run.sh
   ```

2. **Run a single targeted scenario** after a focused change (faster feedback, ~2–10s):

   ```bash
   bash tools/apksim/run.sh --scenario mixer
   # Available: first_launch, player, mixer, scenes_library, scenes_custom,
   #            timer_modes, settings_navigation, layout_configs
   # Fast parallel full suite: bash tools/apksim/run.sh --no-build --workers 4
   # Diagnostics: --include-extra (permissions_reminder, known_audio_pause_anr)
   # Compose instrumentation subset: --instrumentation
   # Skip rebuild when APK is already fresh: --no-build
   ```

3. **Inspect artifacts on pass or failure**:
   - Report summary: `build/apksim-reports/<timestamp>/summary.md` and `report.json`
   - Screenshots: `build/apksim-reports/<timestamp>/screenshots/*.png` (read images directly to catch visual overlap, truncation, contrast, or layout issues)
   - Logs: `build/apksim-reports/<timestamp>/logs/<scenario>/*_stderr.log` and `~/.apksim/run/<instance>/last_crash.txt` on crash/ANR.

4. **Interactive exploratory check (when reproducing a specific bug)**:
   - **Option A — Zero-dependency native APKSim + compact inspector (`tools/apksim/inspect_ui.py`)**:

     ```bash
     ANDROID_CLI_APKSIM=1 android --no-metrics apksim -- app/build/outputs/apk/debug/app-debug.apk \
       --instance rf-explore --fresh --headless --audio null --system-bars --timeout 120 &
     # Wait for readiness, then inspect or act with compact ~12-line semantic output:
     python3 tools/apksim/inspect_ui.py rf-explore snapshot
     python3 tools/apksim/inspect_ui.py rf-explore tap --text "Continue"
     python3 tools/apksim/inspect_ui.py rf-explore screenshot /tmp/rf.png
     python3 tools/apksim/inspect_ui.py rf-explore back
     python3 tools/apksim/inspect_ui.py rf-explore dumpsys audio
     ANDROID_CLI_APKSIM=1 android --no-metrics apksim -- ctl rf-explore quit
     ```

   - **Option B — Callstack `agent-device` (CLI or MCP, best token efficiency for multi-step exploration)**:

     ```bash
     # Local invocation (no global install required):
     ANDROID_CLI_APKSIM=1 npx -y agent-device open app/build/outputs/apk/debug/app-debug.apk \
       --platform android --serial apksim:rf-agent --session rf-agent
     npx -y agent-device click 'text="Continue"' --settle --session rf-agent
     npx -y agent-device snapshot -i --session rf-agent
     npx -y agent-device screenshot /tmp/rf-agent.png --session rf-agent
     npx -y agent-device close --session rf-agent
     ```

     MCP server config (stdio): command `agent-device`, args `["mcp"]`, env `ANDROID_CLI_APKSIM=1`.

5. **Test alternate device sizes, locales, and font scales**:
   - Use `--profile phone-small`, `--profile tablet`, `--profile foldable`, or a custom JSON profile with `"locale": "ru-RU"` and `"fontScale": 1.3`.
   - Use `android apksim -- rotate <instance> 90` and `ctl <instance> resize W H` to check responsive layouts.

## Known APKSim 0.1.0-bazel boundaries (never confuse with app bugs)

- **Pause / Stop after Play deadlocks (ANR, exit 3)**: `droidsim`'s `AudioTrack.pause()` does not unblock `native_write_float(WRITE_BLOCKING)`, blocking `NoisePlayer.stop() -> renderThread.join()`. Do not modify production audio code to work around this without explicit user approval.
- **Per-app `LocaleManager.setApplicationLocales()`**: broadcasts `ACTION_APPLICATION_LOCALE_CHANGED` but does not recreate `MainActivity` with the new locale. Verify localized UI rendering with a custom `--profile` JSON setting `"locale"`.
- **No background playback / SystemUI / lock screen / Recent Apps**: closing the last Activity exits the process without `Service.onDestroy()` or `onTaskRemoved()`.
- **Device acceptance stays open**: passing APKSim checks never closes physical-device or emulator acceptance items in `README.md` or `ROADMAP.md`.