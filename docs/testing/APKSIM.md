# Rainfold UI Testing with Google APKSim (`droidsim`)

This document captures the practical setup, test harness, tool comparison, benchmarks, and platform limitations of running Rainfold UI tests in Google APKSim (`droidsim`) without an Android Emulator or physical device.

Verified environment:
- Host: macOS arm64 (Apple Silicon, M4 Pro)
- Android CLI: `1.1.17205650` (`~/.local/bin/android`)
- APKSim: `droidsim 0.1.0-bazel` (framework `android-17.0.0_r1`, Android 17 / API 37)
- Rainfold build: `com.rainfold.app` (`debug` APK, compileSdk 36, targetSdk 36, minSdk 26)

## Quick start (single command)

Build the debug APK and execute the full 8-scenario smoke suite in headless mode:

```bash
bash tools/apksim/run.sh
bash tools/apksim/run.sh --no-build --workers 4
```

Run a single scenario (without rebuilding when `app-debug.apk` is already fresh):

```bash
bash tools/apksim/run.sh --no-build --scenario first_launch
bash tools/apksim/run.sh --no-build --scenario player
bash tools/apksim/run.sh --no-build --scenario mixer
bash tools/apksim/run.sh --no-build --scenario scenes_library
bash tools/apksim/run.sh --no-build --scenario scenes_custom
bash tools/apksim/run.sh --no-build --scenario timer_modes
bash tools/apksim/run.sh --no-build --scenario settings_navigation
bash tools/apksim/run.sh --no-build --scenario layout_configs
```

Useful flags:
- `--list` — print all available scenarios
- `--workers N` — run `N` independent APKSim instances in parallel (e.g. `--workers 3`)
- `--runs N` — repeat the suite `N` times for stability testing
- `--include-extra` — also run `permissions_reminder` and `known_audio_pause_anr`
- `--instrumentation` — also run the compatible subset of `NightWindowUiTest` (5/8) and `PlaybackEmulatorTest#restoredScene` (2-phase) via `android apksim -- am instrument`
- `--window` — launch with a visible host window instead of `--headless`
- `--audio null|auto|host` — choose APKSim audio backend (default `null`)

Every run writes artifacts under `build/apksim-reports/<timestamp>/`:
- `summary.md` — concise Markdown pass/fail table
- `report.json` — structured timings, notes, metrics, and stack traces
- `junit.xml` — JUnit XML for CI parsers
- `screenshots/*.png` — per-step display captures (PNG sized to the active device profile, e.g. 1080×2400, 720×1280, 1280×720)
- `logs/<scenario>/*` — process stdout/stderr logs

Exit codes: `0` = all passed, `1` = test failure, `2` = missing CLI/APK or build error.

## Implemented scenarios (`tools/apksim/scenarios.py`)

| Scenario | What it verifies | UI vs audio note |
| --- | --- | --- |
| `first_launch` | Clean `--fresh` start, required `LanguageDialog` resists `Back`, confirm language, idle main screen (`Stop session` disabled), warm relaunch without `LanguageDialog`. | UI + persistence only. |
| `player` | Switch base sound (`Pink noise` -> `Brown noise`), adjust volume slider (`~80%`), start `Play`, verify `Playing`/`Pause`/`Stop session` enabled, verify `dumpsys audio`, `media_session`, `activity services`, `power`. | Distinguishes UI state from virtual `--audio null` PCM streaming (`dumpsys audio`); physical speaker output requires device/emulator. Pause/Stop excluded due to APKSim deadlock (see below). |
| `mixer` | Open `Mix`, `Add sound` -> `Environment` -> `Back` -> `Add rain`, adjust `Rain` volume slider, `Mute`/`Unmute` Rain, `Remove rain`, re-add Rain, `Save as new scene` with empty-name validation & purpose switch. | UI + mixer state only. |
| `scenes_library` | Open `Scenes`, verify built-in presets, choose `Quiet Focus` in idle, favorite + `Favorites` filter + empty state. | UI + library filter state. |
| `scenes_custom` | Save custom scene `Cabin Study` from `Mix`, relaunch without `--fresh` to verify persistence, switch to `Deep Sleep`, re-apply and delete `Cabin Study` with confirmation dialog. | UI + SharedPreferences JSON persistence. |
| `timer_modes` | `Sleep` mode defaults (`30 min`, `5 s`, `30 s`) + `Night screen` open/close, `Focus` mode defaults (`25 min`, `50 min` shortcut, `Completed today: 0`), custom `15 min` / `10 s` / `30 s`, start timed `Play`, verify live countdown and seek via `Session progress` waveform slider (`~15:00` -> `~5:xx–7:xx`). | Live countdown and `Seek` work while playing; does not verify natural timer expiry or real fade-out audio. |
| `settings_navigation` | `AMOLED background` toggle + persistence across restart, non-required `LanguageDialog` dismiss on `Back`, selecting `Русский` emits `ACTION_APPLICATION_LOCALE_CHANGED(locales=ru)`, sheet `Back` navigation, full Russian UI verified via custom `--profile` (`locale: ru-RU`). | Works around APKSim `LocaleManager` non-recreation bug via device profile. |
| `layout_configs` | Launch with `phone-small` (`720×1280 @320dpi`) + `fontScale: 1.3`, verify core controls fit and scrollable status readout (`Ready`) is reachable, rotate to landscape (`1280×720`) to verify `compactHeight` pinned transport and `Timer` sheet open/Back dismissal, capture screenshots. | Responsive layout & accessibility scale check. |
| `permissions_reminder` (extra) | `--deny-permissions=android.permission.POST_NOTIFICATIONS`, attempt enabling Bedtime Reminder, verify permission hint and `dumpsys notification` denial counter. | Permission denial flow only; no real Doze/notification shade delivery. |
| `known_audio_pause_anr` (extra) | Reproduces the `droidsim 0.1.0-bazel` ANR (`exit 3`) when `Pause` triggers `NoisePlayer.stop()` -> `AudioTrack.pause()` + `native_write_float(WRITE_BLOCKING)`. | Diagnostic check confirming whether a future APKSim release fixes the deadlock. |

## Tool comparison (evaluated on Rainfold)

All runnable tools were benchmarked against the same Rainfold debug APK on the same Apple Silicon machine using an equivalent smoke flow (`Continue` -> `Scenes` -> `Quiet Focus` -> `Mix` -> `Mute Rain` -> `Back` -> `Play` -> `Playing` + screenshot).

| Criterion | Native APKSim (`control.sock` Python harness) | Native APKSim (CLI `ctl` subprocesses) | Callstack `agent-device` (`0.22.23`, CLI + MCP) | Appium 4 + `@appium/apksim-driver` (`0.2.0`) | `maestro-runner` (`1.1.32`, experimental `apksim`) | Existing Compose Instrumentation (`apksim -- am instrument`) |
| --- | --- | --- | --- | --- | --- | --- |
| Setup complexity | **Low** (Python 3 stdlib only, 0 packages) | **Low** (shell/Python, 0 packages) | **Low** (1 npm package, local `npx` or `npm install`, built-in stdio MCP with 66 tools) | **Medium–High** (Node 22+, Appium 4 server + 198 packages + `APPIUM_HOME` + driver install) | **Medium** (Go binary + `apksim -- adbd` + `adb connect`) | **Lowest** (already in repo: `NightWindowUiTest`, `PlaybackEmulatorTest`) |
| Smoke benchmark time | **5.19 s** (ready 0.92 s) | **12.09 s** (ready 0.79 s; ~338 ms per CLI spawn) | **10.91 s** (includes `--settle` & diffing) | **4.58 s** (session 1.27 s; excludes ~1.5 s server start) | Not executed locally (requires `adb`, which needs explicit device approval per `AGENTS.md`); upstream docs report ~17.8 s for 10 flows | **1.0–4.5 s per test** (5/8 `NightWindowUiTest` + 2-phase `restoredScene` pass; 3/8 hit Pause/Stop ANR) |
| Stability | **High** (state-based waits + bounds settle) | **High** (slower polling) | **High** (auto `--settle` + `[covered]` awareness) | **Medium** (stale refs during sheet animations require retry logic) | Experimental; relies on undocumented `adbd`/in-app agent hooks | **Very high** for non-audio-stop tests; blocked on Pause/Stop deadlock |
| Compose semantics quality | **Good** (virtual Compose nodes: `text`, `desc`, `bounds`, `clickable`, `enabled`, `checked`, `selected`, `SeekBar`/`EditText`; no `testTag` or `ProgressBarRangeInfo`) | Same as direct socket | **Very good** (normalizes Compose tree into semantic `@refs`, roles, `[covered]`, concise diffs) | **Good** (XPath + `accessibility id` over `control.sock`; no native `SetProgress`) | **Best with default `devicelab` driver** (in-app accessibility tree sees `testTag`); `uiautomator2` socket driver lacks `testTag` | **Full** (`SetProgress`, `StateDescription`, `CollectionInfo`, `performScrollToNode`) |
| Headless support | Yes (`--headless --audio null`) | Yes | Yes (headless by default) | Yes (headless by default) | Yes (`adbd --headless`) | Yes (headless by default) |
| AI-agent ergonomics | **Good** via `tools/apksim/inspect_ui.py` (~12 lines vs 1,400-line JSON) | Poor directly (raw JSON is verbose) | **Best** (built-in MCP + `@refs` + `--settle` UI diffs) | Low (WebDriver boilerplate + server lifecycle) | Low (YAML flows, not interactive exploration) | Low for exploratory debugging; great for running existing Kotlin tests |
| CI/CD integration | **Best** (zero deps, JUnit XML, JSON, screenshots, exit codes) | Good (slower) | Good (CLI/replay) | Medium (Appium daemon management) | Good if `adb` + `adbd` are managed in CI | **Very good** for non-audio-stop `NightWindowUiTest` subset |
| Production code changes | **None** | **None** | **None** | **None** | **None** | **None** |
| Failure diagnostics | Screenshots, `dump-views`, `logcat`, `dumpsys`, `last_crash.txt` | Same | Diffs, screenshots, logs | Appium logs, page source, screenshots | Flow logs & screenshots | Full JUnit stack traces & `logcat` |

### Selected strategy for Rainfold

1. **Automated repo/CI smoke runner**: Zero-dependency Python harness over APKSim's direct `control.sock` (`tools/apksim/run.sh`) + optional `--instrumentation` pass for the 7 compatible instrumentation cases. No Node/Appium/ADB runtime dependencies, ~2 ms view-tree queries, JUnit/JSON/Markdown reports, clean process lifecycle.
2. **Interactive AI-agent workflow**: `tools/apksim/run.sh --scenario <name>` for deterministic regression checks + `tools/apksim/inspect_ui.py` (zero-install) or Callstack `agent-device` (CLI / `agent-device mcp`) when multi-step exploratory UI inspection is needed.

## Performance and stability measurements

Measured on Apple Silicon (M4 Pro, macOS arm64), `droidsim 0.1.0-bazel`, `--headless --audio null --system-bars`:

| Metric | Median | Min | Max |
| --- | ---: | ---: | ---: |
| Cold start (`--fresh` -> first draw ready) | **0.913 s** | 0.908 s | 0.997 s |
| Cold start -> interactive UI (`Choose your language`) | **0.942 s** | 0.929 s | 1.019 s |
| Warm relaunch (`run com.rainfold.app` -> ready) | **0.815 s** | 0.805 s | 0.845 s |
| Warm relaunch -> interactive UI (`Your mix`) | **0.831 s** | 0.818 s | 0.859 s |
| `dump-views` (direct `control.sock`) | **1.97 ms** | 1.75 ms | 2.67 ms |
| `dump-views` (via `android apksim -- ctl`) | **337.9 ms** | 330.9 ms | 376.5 ms |
| `screenshot` 1080×2400 PNG (direct `control.sock`) | **159.9 ms** | 158.9 ms | 169.9 ms |
| `screenshot` 1080×2400 PNG (via `android apksim -- screenshot`) | **490.5 ms** | 479.8 ms | 539.5 ms |
| `apksim_engine` RAM / CPU (idle) | **410.7 MB RSS / 1.0% CPU** | — | — |
| `apksim_engine` RAM / CPU (playing 48 kHz PCM) | **415.4 MB RSS / 2.8% CPU** | — | — |
| Parallel 3 scenarios (`first_launch`, `player`, `timer_modes`) | **5.55 s** vs **10.89 s** sequential (**1.96×** speedup) | — | — |
| Parallel full 8-scenario suite (`--workers 3` / `--workers 4`) | **16.91 s** (`--workers 3`) / **16.65 s** (`--workers 4`), 8/8 pass | — | — |

### 10-run stability benchmark (`--runs 10 --workers 1`, baseline 6-scenario suite)

> Measured on the initial 6-scenario suite (before splitting `scenes` into `scenes_library`/`scenes_custom` and adding `layout_configs`). Subsequent parallel verification on the expanded 8-scenario suite passed **8/8 (100%)** in `16.91 s` (`--workers 3`) and `16.65 s` (`--workers 4`).

- **Pass rate**: **60 / 60 scenarios passed (100.0%)** across 10 consecutive full runs (`455.45 s` total).
- **Per-run wall time**: median **45.53 s** (min `45.29 s`, max `46.16 s`, spread `< 0.9 s`).
- **Observed sources of flakiness during harness development (all resolved without fixed delays)**:
  - Tapping a `ModalBottomSheet` control during its slide-in animation or right after a fast `LazyColumn` fling missed the target until bounds-stability settling (`wait_settled` / bounds stabilization in `tap()`) and slower non-flinging swipes (`420 ms`) were added.
  - Re-using stale coordinates after toggling the `Favorites` filter failed because `ModalBottomSheet` resized vertically when the list became empty; re-querying semantics fixed it cleanly.
  - Swiping downward near the top of a `ModalBottomSheet` can drag-dismiss the sheet; closing and reopening the sheet is deterministic.

| Scenario | Pass rate (10 runs) | Min (s) | Median (s) | Max (s) |
| --- | ---: | ---: | ---: | ---: |
| `first_launch` | 10/10 (100%) | 2.54 | 2.59 | 2.66 |
| `player` | 10/10 (100%) | 2.65 | 2.86 | 3.05 |
| `mixer` | 10/10 (100%) | 6.43 | 6.65 | 6.90 |
| `scenes` | 10/10 (100%) | 21.27 | 21.49 | 21.81 |
| `timer_modes` | 10/10 (100%) | 5.06 | 5.25 | 5.41 |
| `settings_navigation` | 10/10 (100%) | 6.58 | 6.70 | 6.82 |
| **Full 6-scenario suite** | **10/10 (100%)** | **45.29** | **45.53** | **46.16** |

### APKSim vs local Android Emulator (`Design_Review_Classic.avd`)

Measured on the **same machine** (Apple M4 Pro, macOS arm64), **same Android level** (Android 17 / API 37, `arm64-v8a`), and **identical APKs** (`app-debug.apk` + `app-debug-androidTest.apk`). Emulator flags: `-no-window -no-snapshot -no-boot-anim -no-audio` (4 vCPUs, 4096 MB configured guest RAM, 1125×2436 @480dpi).

| Metric | APKSim (`droidsim 0.1.0-bazel`) | Android Emulator (`API 37 arm64`) | Delta (APKSim vs Emulator) |
| --- | ---: | ---: | --- |
| Cold boot to first interactive app screen (boot + install + launch) | **0.94 s** | **15.11 s** (`9.90` boot + `3.28` install + `1.93` launch) | **16.0× faster** |
| App + androidTest APK install | **1.51 s** (`0.90 + 0.61`) | **4.03 s** (`3.28 + 0.75`) | **2.67× faster** |
| UI tree dump (`dump-views` socket vs `uiautomator dump`) | **1.97 ms** (`337.9 ms` CLI) | **1 957.9 ms** | **~994× faster** (`5.8×` via CLI) |
| Screenshot capture (PNG) | **159.9 ms** socket (`490.5 ms` CLI) | **149.5 ms** (`screencap -p`) | ~Parity (socket) |
| Memory footprint (idle / active) | **411 MB / 415 MB RSS** | **6 876 MB / 6 013 MB RSS** | **~15–16× less RAM** |
| CPU usage (idle / active) | **1.0% / 2.8%** | **43.8% / 561% peak** | **~40× lower idle CPU** |
| `NightWindowUiTest#switchScenesAndEditTheRainLayer` | **4.45 s** | **9.46 s** | **2.13× faster** |
| `NightWindowUiTest#saveEditedMixAsCustomSceneAndSelectItAgain` | **4.15 s** | **8.78 s** | **2.12× faster** |
| `NightWindowUiTest#filterFavoritesAndRemoveTheLastFavorite` | **2.85 s** | **5.30 s** | **1.86× faster** |
| `NightWindowUiTest#sleepSettingsRestoreInIdle` | **3.60 s** | **6.77 s** | **1.88× faster** |
| `NightWindowUiTest#sleepDefaultsFixedTimeAndNightScreen` | **3.04 s** | **6.33 s** | **2.08× faster** |
| `PlaybackEmulatorTest#restoredScene` (`prepare` + `verify`) | **2.17 s** (`1.14 + 1.03`) | **4.91 s** (`2.56 + 2.35`) | **2.26× faster** |
| **7 compatible tests (individually, warm / cold)** | **20.26 s / 21.77 s** | **41.55 s / 55.48 s** | **2.05× warm / 2.55× cold** |
| **5 compatible `NightWindowUiTest` (single batched run)** | **14.21 s** (`15.72 s` cold) | — (`54.82 s` for all 8 warm / `68.75 s` cold) | — |
| 3 playback-stop `NightWindowUiTest` (`Pause`/`Stop` after `Play`) | Blocked (Pause ANR bug) | **PASS** (`17.69 s` + `5.56 s` + `6.37 s`) | Emulator only until APKSim fix |

Key takeaway from the side-by-side benchmark:
- **All 8/8 `NightWindowUiTest` pass on real Android 17 (API 37) Emulator**, confirming the `AudioTrack.pause()` ANR is strictly an APKSim `0.1.0-bazel` defect and not an Android 17 regression in Rainfold.
- On an already-booted local Apple Silicon emulator, running the 5 non-audio-stop Compose tests is ~2× slower than APKSim; **from cold start**, APKSim is **2.5–16× faster**, **~16× lighter in RAM**, and **~1000× faster at UI tree inspection** (critical for AI-agent interactive loops).
- On Linux x64 CI runners (where emulator cold boot + `sdkmanager` system-image download + `swiftshader_indirect` adds 2–4 minutes per API level), the wall-clock savings of APKSim are even larger.

## Critical APKSim limitations & coverage matrix

### Key root causes found on Rainfold

1. **`AudioTrack.pause()` + `WRITE_BLOCKING` deadlock (ANR, exit 3)**:
   When Rainfold pauses or stops active playback, `PlaybackService.silenceAndRelease()` calls `NoisePlayer.stop()` on the main thread, which calls `audioTrack.pause()` and then `renderThread.join()`. In `droidsim 0.1.0-bazel` (both `--audio null` and `--audio host` / CoreAudio), `AudioTrack.pause()` stops draining the host ring buffer without unblocking a concurrent `AudioTrack.native_write_float(WRITE_BLOCKING)`. The main thread waits indefinitely and hits APKSim's 5-second ANR watchdog (`last_crash.txt`, exit 3). This also blocks the 3 playback-stopping tests in `NightWindowUiTest`. Production code was **not** altered to work around this simulator bug.
2. **Per-app `LocaleManager.setApplicationLocales()` does not recreate the Activity**:
   Calling `AppCompatDelegate.setApplicationLocales(...)` on API 37 triggers `ACTION_APPLICATION_LOCALE_CHANGED` in `droidsim-locale`, but APKSim does not push a per-app locale `Configuration` update or recreate `MainActivity` (even after restart). Full localized UI rendering is instead verified via custom `--profile` JSON files (`"locale": "ru-RU"`, `"fontScale": 1.3`, etc.).
3. **Single-app process lifecycle (no backgrounding / SystemUI / Recent Apps)**:
   When the last Activity finishes, APKSim terminates the process immediately without invoking `PlaybackService.onDestroy()` or `onTaskRemoved()`.

### Coverage matrix

| Capability | Status | Observed behavior in Rainfold / APKSim `0.1.0-bazel` |
| --- | --- | --- |
| Compose UI rendering, headless PNG screenshots, view tree (`dump-views`) | **Fully supported & verified** | Pixel-accurate SkiaGL/ANGLE rendering; virtual Compose semantics (`text`, `desc`, `bounds`, `enabled`, `checked`, `selected`, `SeekBar`, `EditText`). |
| Tap, swipe, scroll, Unicode text input (`input text`), `Back`, dialogs & `ModalBottomSheet` | **Fully supported & verified** | ASCII + Cyrillic host IME commit works; `Back` respects `dismissOnBackPress`. |
| Clean start (`--fresh`/`reset`), state persistence (`run`), parallel instances (`--instance`) | **Fully supported & verified** | SharedPreferences & custom scene JSON survive relaunch; multiple instances run concurrently (~415 MB RSS each). |
| Device profiles, rotation (`rotate`), resize (`resize`), dark mode (`night`), `fontScale`, device `locale` | **Fully supported & verified** | Built-in profiles (`phone`, `phone-small`, `tablet`, etc.) and custom JSON (`locale: ru-RU`, `fontScale: 1.3`) work cleanly. |
| Logs (`logcat`), crash/ANR reports (`last_crash.txt`), `--trace-services` | **Fully supported & verified** | Rainfold made 344 service calls with 0 unimplemented methods; ANR produces full Java thread dumps. |
| `AudioTrack` & real audio output | **Partially supported** | 48 kHz PCM streaming ticks accurately (`RainfoldAudio` `head=480000` at 10s, `underruns=0`; `--audio host` opens CoreAudio), **but** `AudioTrack.pause()` deadlocks `WRITE_BLOCKING` -> ANR; no Android audio HAL/Bluetooth/wired headset routing or listening acceptance. |
| `Audio Focus` | **Partially supported** | `requestAudioFocus` succeeds and appears in `dumpsys audio`, **but** no other app/call/TalkBack generates real `AUDIOFOCUS_LOSS`, transient loss, or ducking. `AUDIO_BECOMING_NOISY` broadcast reaches the receiver (then hits the Pause ANR). |
| `MediaSession` | **Partially supported** | Media3 session registers in `dumpsys media_session` (`PLAYING(3)`, metadata, actions), **but** no SystemUI media widget or lock-screen controller (`controllers=0`). |
| `Foreground Service` | **Partially supported** | `startForeground(..., mediaPlayback)` is tracked in `dumpsys activity services` (`isForeground=true`), **but** service cannot outlive Activity exit and gets no `onDestroy()`. |
| Android permissions (`--deny-permissions`) | **Partially supported** | Default policy auto-grants silently without system permission dialogs; `--deny-permissions=POST_NOTIFICATIONS` reliably tests denial UI paths. |
| Compose `am instrument` (`NightWindowUiTest` / `PlaybackEmulatorTest`) | **Partially supported** | 5/8 `NightWindowUiTest` + 2-phase `PlaybackEmulatorTest#restoredScene` pass in 1–4 s; 3/8 hit Pause/Stop ANR; `backgroundControls` fails on `KEYCODE_SLEEP` (`Timed out waiting for screen off`). |
| System notifications (SystemUI shade / media notification) | **Not supported** | Channels register in `dumpsys notification`, but foreground/media notifications log `notification not shown (no SystemUI)`. |
| Background playback & minimizing app (`HOME`) | **Not supported** | No Home screen or launcher; process exits with its last Activity. |
| Screen lock / Doze / WakeLock effect | **Not supported** | `PARTIAL_WAKE_LOCK` is recorded in `dumpsys power` with explicit `no effect, the host never sleeps the app`; `mInteractive` remains `true`. |
| Removing app from Recent Apps (`onTaskRemoved`) | **Not supported** | No Recents UI or task removal lifecycle callback. |
| Process death & system sticky restart recovery | **Partially supported** | `am force-stop` + relaunch tests cold preference/scene restoration cleanly, **but** Android low-memory kill + sticky service restart (`intent == null`) requires an emulator or real device. |
| Per-app `LocaleManager` live switching (API 33+) | **Partially supported** | Broadcasts `ACTION_APPLICATION_LOCALE_CHANGED` without recreating Activity configuration; requires emulator/device to test live in-app switching. |
| Listening quality, 2-hour endurance, TalkBack, battery, Doze reminders | **Requires emulator or physical device** | Existing device acceptance items in `README.md` and `ROADMAP.md` remain open regardless of APKSim results. |

## CI/CD integration notes

- An experimental Linux x64 workflow is provided in [`.github/workflows/apksim-smoke.yml`](../../.github/workflows/apksim-smoke.yml) triggered **only** by manual `workflow_dispatch` (not attached to required PR checks).
- Because APKSim is behind `ANDROID_CLI_APKSIM=1` and `droidsim 0.1.0-bazel` is pre-1.0, keep it non-blocking until Google stabilizes the Android CLI APKSim interface and fixes the `AudioTrack.pause()` blocking-write deadlock.
- On GitHub Actions `ubuntu-24.04` (x86_64), APKSim runs natively without KVM or emulator boot overhead, making it a strong complement to unit tests (`android-ci.yml`) while `playback-emulator.yml` continues covering real AudioTrack, background controls, screen-off wake locks, 2-hour endurance, and (on API 35 smoke runs) the three playback-stop `NightWindowUiTest` cases (`timedPlaybackPausesSeeksAndResumes`, `infinitePlaybackHasNoTimerOrSeekControl`, `focusSettingsAndStoppingWithoutCompletion`).

## Autonomous AI-agent instructions

See [`.agents/skills/rainfold-apksim/SKILL.md`](../../.agents/skills/rainfold-apksim/SKILL.md) for the reusable Codex/agy/Orca verification workflow and commands.