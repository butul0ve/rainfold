# Rainfold

**Endless soundscapes for sleep and focus.**

Rainfold is an offline Android soundscape player for white, pink and brown noise and synthesized cabin hum, with an optional bundled rain recording. Current app version: `0.1.0` (version code 1), with Android 8.0/API 26 as the minimum platform and API 36 as the target. The stage 1 player is implemented: background playback, system media controls, Play/Pause/Resume/Stop, a sleep timer and smooth transitions. The first stage 2 slice adds noise + rain in one PCM stream. By explicit user decision, stage 2 development proceeds while stage 1 device acceptance remains open; neither stage is accepted on devices. Stage 3 adds five presets, saved scenes and a scene-centered home screen on the existing sound catalog; stage 4 adds independent Sleep/Focus session modes. Device acceptance remains open. See [ROADMAP.md](ROADMAP.md) for remaining coverage.

## Playback

- Play starts the configured mix; Pause freezes the remaining session time; Resume continues it.
- Minimizing the app keeps background playback active. Removing its card from recent apps ends the session and releases audio, audio focus, the wake lock and foreground service state after the short stop ramp.
- **Stop** next to Play/Pause ends playback while retaining the selected noise, volume and timer settings. The next Play starts a fresh session.
- Open **Timer** for no timer or 15, 30, 60 or 90 minutes. Timer and fade settings can be changed while stopped.
- Fade-in options: 0, 1, 5, 10 or 30 seconds. Fade-out options: 0, 5, 10, 30 or 60 seconds. Defaults are an endless session, 1-second fade-in and 10-second fade-out.
- Even a zero fade setting retains a short protection ramp. Pause and manual Stop use a short 50 ms ramp; the configured fade-out applies to the timer deadline.
- Layer cards provide separate noise/rain volume and mute. Add rain through **Mix → Add sound → Add rain**, and remove it from its card. The noise remains the base layer; mute it to hear rain alone. Removing rain retains its volume/mute settings for the next addition.
- The Night Window player keeps playback controls visible when the current scene and countdown scroll. In short windows, Timer and Mix scroll with the scene. Tap or drag the waveform to adjust elapsed time in a session with a countdown timer, including while paused. Seeking to the end stops playback. A Focus session counts only if its timer has already expired. A fixed end time stays in place and shows read-only progress. Stop an active session from the Timer sheet to edit its settings. Open **Mix** to edit layers or save a scene; choose **Scenes** in the bottom bar to browse the library. Each built-in scene has its own dark palette. Custom scenes use the Sleep or Focus palette, and AMOLED mode keeps the screen background black. Mix, Scenes, Timer and Add sound open directly at their full content height, with scrolling when needed. Opening Mix does not preview audio: while stopped or paused, editing a layer only changes settings.
- The app saves mix composition, both volumes, mute states and timer/fade preferences locally. Existing noise-only preferences migrate with rain absent. Process restart restores preferences in the stopped state and never starts audio automatically.
- The interface provides English, Russian, German and Simplified Chinese resources and scrollable controls. Language and **AMOLED background** are in the player options menu. Window artwork is drawn locally and stays still.

## Launcher shortcuts

The Rainfold launcher icon shows a raindrop and two ripples in the Rainy Window palette. It adapts to the launcher’s icon shape and supports themed icons on compatible Android 13+ launchers.

Touch and hold the Rainfold launcher icon. **Last scene** starts the current mix or resumes it if paused. **Play for 30 min** starts a one-off 30-minute session when idle without changing the saved timer or interrupting an existing session. Both use the same playback service as the app and then show the player.

## Google Play updates

When Android reports Google Play as the installer, the player options menu offers **Check for updates**. This manual check uses the Google Play In-App Updates API. Check state and its 10-second deadline live in `PlaybackViewModel`, so Activity recreation preserves an in-flight check or result without repeating the request, while restoring the task after process death does not trigger an automatic check. If an update is available, the user can open the Play listing to install it; the "update available" notice is shown at most once per rolling 24 hours from the last actual showing on an active screen, saved locally across restarts without reopening if the system clock moves backwards. Within those 24 hours, a repeated check that still sees an available update shows a 24-hour notice limit message with the Play link instead of repeating the update-available notice or reporting no updates, while up-to-date and failure/timeout outcomes keep their usual messages. Other installations have no update menu item. Playback, startup and process restoration do not initiate checks, and Rainfold has no INTERNET permission.

## Language

On first launch, including an existing installation that has never completed language selection, a dialog lists 🇬🇧 English, 🇷🇺 Русский, 🇩🇪 Deutsch and 🇨🇳 简体中文. Select a language and confirm to continue. The choice is saved locally and restored after restart; rotating the screen or leaving the app before confirmation does not complete selection.

Use **Language** on the home screen to reopen the dialog and change the language. Android 13+ also exposes these four choices in the system app-language settings. AppCompat applies the selection on Android 8–12; a saved choice transfers to the platform when the device upgrades to Android 13+. Interface text, built-in scene titles and media metadata follow the choice. User-created scene names retain their original text. App Bundle language splitting is disabled so all four languages remain available offline.

## Saved scenes

- **Scenes** opens five localized recipes: **Deep Sleep** (brown noise), **Rainy Window** (rain with noise muted), **Quiet Focus** (pink noise with quiet rain), **Cozy Storm** (brown noise with stronger rain), and **Airplane Cabin** (low engine rumble and soft ventilation). Their Sleep/Focus labels describe the recipe intent. Select the session mode separately; changing a scene retains the active mode and deadline.
- **Choose scene** applies its layers without starting stopped/paused playback. **Play** on a scene card explicitly applies and starts/resumes it. During playback, either action updates the existing mixer with its gain ramps, keeping the same audio output and timer deadline. Opening the library never previews audio.
- **Save as new scene** captures the service's current layer types, volumes and mute states, plus a name and Sleep/Focus label. Timer and fades remain session settings. Names contain 1–60 characters; up to 100 custom recipes can be kept locally.
- Each scene has a favorite toggle; the **Favorites** filter works for built-in and custom scenes. **Scene actions** offers copying, and custom scenes also support rename and deletion with confirmation. Built-in recipes cannot be overwritten or deleted. Copying keeps the current mix and selection; deleting a selected recipe retains the live mix and playback.
- Manual layer edits do not overwrite a recipe: its title gains an **edited** marker. Save those edits as a new recipe or select the original again to restore its sound. Restart restores both the last selected scene and the latest mix edits in the stopped state. The current scene title also appears in system media controls.
- Versioned JSON is stored alongside the current mix in private SharedPreferences, using stable IDs. Older installations retain their existing mix without an automatic preset selection. Invalid individual recipes are skipped while intact recipes remain available; dangling selection/favorite IDs are removed. No storage permission, network service or new dependency is needed. Scenes survive normal app updates; clearing app data or uninstalling removes them.

Cozy Storm has no thunder recording. Airplane Cabin combines synthesized low engine rumble with softer ventilation, without an aircraft recording. An existing, unmodified Airplane Cabin mix upgrades to the new sound once, and later edits survive restarts. Their descriptions appear both in the library and on the home screen in English, Russian, German and Simplified Chinese. Device acceptance remains open.

## Sleep and Focus sessions

**Session mode** is independent of the scene recipe. Change it while stopped: **Manual** preserves the familiar timer workflow, **Sleep** starts with 30 minutes / 5-second fade-in / 30-second fade-out, and **Focus** starts with 25 minutes / 1-second fade-in / 5-second fade-out. Changing mode applies these defaults; the Timer sheet retains manual duration and fade controls. Existing installations migrate to Manual with their current timer and fade settings, without changing saved scenes or the sound mix.

- Sleep offers 15/30/60/90-minute sessions, no timer and **End at a time**. The next occurrence of HH:MM in the device time zone is converted to a monotonic deadline once at Play. Clock changes during playback do not move it. Unlike a duration timer, an end-time deadline continues during Pause; choosing a duration restores the usual pause/resume behavior. Restart restores preferences in Idle and never resumes sound automatically.
- Sleep timer fade-out removes rain during the first half, then the base noise during the second half. No accent source exists in the current catalog. Even zero fade retains a short protection ramp. Pause and manual Stop keep the existing short common ramp and do not modify saved layer volumes.
- **Night screen** opens an optional black view with the remaining time and Play/Pause, Stop and return controls. It does not keep the display awake or start playback.
- Focus offers 25/50/90-minute shortcuts and the same manual timer controls. Only natural completion of a finite Focus timer increments **Completed today**, using the device local date. Pause, interruption, manual Stop before expiry, Sleep/Manual sessions and an unfinished session lost with the process do not count. There is no streak or historical activity feed.
- The optional completion tone is off by default. When enabled, a quiet 600 ms sine with a smooth envelope uses the existing PCM output after natural Focus completion. Focus loss requiring silence, Stop, a new session, task removal and service destruction cancel the tone. It does not play after a paused/aborted session.
- A configurable silent break (none, 1/3/5/10/15 minutes; off by default) follows a completed Focus session. Its remaining time uses a monotonic deadline and survives service/process recreation within the same device boot. Reboot discards the break. It holds no audio resources or wake lock after the optional tone and normal drain. **Play** explicitly starts the next session, also allowing the break to end early; nothing restarts automatically.
- **Bedtime reminder**, under Sleep timer settings, is disabled by default. It delivers one silent local notification per day at the selected local time and never starts playback. Android 13+ asks for notification permission only when the user enables it. A fresh app launch restores a missing alarm and preserves any alarm still awaiting delivery. Disabling cancels scheduled alarms and a delivered reminder. Reboot, app update and system time/time-zone changes reschedule it. Android may delay this inexact reminder, including in Doze; exact-alarm access is not requested.

Session mode, timer choices, Focus count and break state stay in private local preferences. Notification settings are separate from playback. New text is available in EN/RU/DE/中文; the existing scene JSON format and stable recipe IDs are unchanged.

## Stack and architecture

Kotlin, Jetpack Compose, Material 3, Coroutines/StateFlow, AndroidX Media3 and Android AudioTrack. No INTERNET permission, analytics or cloud dependencies. Media3 contributes the existing ACCESS_NETWORK_STATE permission during manifest merge. Local bedtime reminders add POST_NOTIFICATIONS (requested only when enabling a reminder on Android 13+) and RECEIVE_BOOT_COMPLETED for rescheduling. No exact-alarm or network permission is requested.

```text
MainActivity → RainfoldScreen → PlaybackViewModel
    → MediaController → MediaSession → PlaybackService (MediaSessionService)
    → NoisePlayer → noise crossfade + rain loop → layer gain ramps/headroom
    → session/deadline envelope → final limiter → one AudioTrack
```

The service owns the authoritative Android-independent `PlaybackSession`, the Media3 `SimpleBasePlayer` adapter and the audio engine. UI and system media controls send commands to the same session. The ViewModel owns the controller connection and appearance preferences; scene commands and recipes are owned by the service; Activity recreation does not stop active playback; explicit removal from recent apps sends Stop. Media3 publishes the foreground media notification and lock-screen metadata.

Before requesting audio focus, the service enters foreground mode, including on Android 15+. Android can temporarily lower Rainfold’s volume for TalkBack and other duckable interruptions while the session timer keeps running. Transient focus loss that requires silence pauses playback and focus gain resumes it. Repeated transient losses and changes to noise or volume during that pause preserve the intent to resume. Permanent focus loss, an explicit user Pause/Stop, disconnected headphones or an audio failure cancel automatic resumption. Playback holds a partial wake lock, released with audio resources on pause, stop or failure. Paused playback keeps its media session and notification available for Resume. Stop removes foreground state; service destruction releases the media session. A controller still bound to an idle service can start another session. An idle service that the system restarts without a connected controller, active break, completion cue or held wake lock stops itself instead of lingering. The launcher shortcut and Night Window seek commands are custom session commands accepted only from the app's own UID; the scene and update commands are offered to every connected controller.

`PlaybackSession` calculates remaining time from `SystemClock.elapsedRealtime`, excluding paused time. Each command evaluates expiry and its transition with one clock reading. A 250 ms observer publishes snapshots and detects expiry; it does not decrement a counter. The renderer independently applies the session's absolute monotonic deadline, so command setup time and a delayed observer do not prolong audible playback. The Android-independent `SoundLayerMixer` uses 50 ms sample-counted ramps for noise changes, layer addition/removal, volume and mute. A 500 ms linear tail/head overlap repeats rain without a hard wrap. Fixed per-layer gain of 0.4 reserves headroom: two full-scale sources sum to at most 0.8 before the final limiter. This reduces the noise-only maximum compared with stage 1; adding/removing rain never renormalizes the noise. Layer edits retain the session, absolute deadline and AudioTrack. Source phase advances while muted or absent within a live renderer.

A single audio-priority thread handles partial blocking PCM writes and releases AudioTrack in `finally`. Pause/stop first render silence, then release the track after a drain delay derived from the buffer size. Rapid Resume cancels the pending release while preserving renderer error handling. A fresh Play after timer expiry or a rapid Stop → Play applies the configured fade-in even if the output has not yet been released. Rapid Pause → Resume ramps from the current gain. Failures return to stopped state with a localized message; renderer errors are reported after output cleanup and carry their renderer identity, so a delayed error cannot stop a replacement renderer. Debug builds log underruns, buffer frames and maximum block rendering time every ten seconds; release builds do not log these metrics.

## Bundled rain

`assets/rain.wav` is a 30-second mono PCM16 field recording at 48 kHz: **Gentle Rain.wav by shelbyshark**, [Freesound #501243](https://freesound.org/people/shelbyshark/sounds/501243/), **CC0 1.0 Universal**. The file comes from a pinned, checksum-verified Ronumi mirror with explicit CC0 attribution; its original Freesound page was not independently fetched here. Rainfold trims that processed recording, applies gain and converts it to the renderer format. It is an actual recording, with no synthetic rain placeholder.

The runtime overlap gives a 29.5-second repeated period. The recording is loaded and validated once per renderer start, off the main thread and before AudioTrack creation; playback needs no decoder, disk reads or network. The WAV adds 2.88 MB of uncompressed assets and about 5.5 MiB of retained float PCM, plus temporary loading buffers. Source links, hashes, processing and reproducible preparation are in [docs/audio/RAIN.md](docs/audio/RAIN.md). The APK includes `RAIN_NOTICE.txt` and the full CC0 text.

## Build and verification

Open in Android Studio with JDK 21 (used by CI), Android SDK Platform 36 and Build Tools 36.0.0. Run:

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

### Continuous integration

[Android CI](.github/workflows/android-ci.yml) runs on every pull request, pushes to `develop`/`main`, and manual dispatch from the Actions tab once the workflow is on the default branch. It uses Ubuntu 24.04, Temurin JDK 21 and the repository's Gradle Wrapper to run unit tests (including Robolectric), build the debug APK and run Android Lint. It does not start an emulator or use a connected device.

Gradle dependencies are cached; only branch push runs can update the cache. New runs cancel older runs for the same PR or branch, and each job has a 30-minute timeout. Actions are pinned to commit SHAs and the workflow token only has read access to repository contents. No repository secrets or release signing keys are required.

The run's **Artifacts** section provides `rainfold-debug` (APK, only when verification succeeds) and `verification-reports` (JUnit XML, HTML test reports and lint reports, also uploaded after a failed check when available). Both expire after 3 days to limit storage use. A failed test, lint error or build failure fails the job; existing lint warnings remain visible in the report. This CI does not replace the listening and device acceptance below.

[Playback on Android Emulator](.github/workflows/playback-emulator.yml) runs short instrumentation tests on API 26 and 35 for every PR. They play the Quiet Focus scene, exercise system Pause/Resume/Stop controls with the screen off, and check that a fresh process restores the scene in the idle state. On API 35 smoke runs, the workflow also runs the three `NightWindowUiTest` playback-stop cases (`timedPlaybackPausesSeeksAndResumes`, `infinitePlaybackHasNoTimerOrSeekControl` and `focusSettingsAndStoppingWithoutCompletion`) that require a real Android `AudioTrack` implementation. Run the full Compose UI suite `NightWindowUiTest` manually on a device or emulator with a disposable Rainfold installation. The suite clears playback preferences, including saved scenes, resets bedtime reminders, and selects English as the app language.

Every Sunday at 01:17 UTC the workflow tests `develop` on API 35. It plays Quiet Focus for two hours, samples the AudioTrack playback head and rendered PCM, fails on sustained underruns or slow playback, and checks that timer expiry releases the track and playback wake lock. GitHub activates the schedule once the workflow is on the default branch. For manual runs select `smoke` or `weekly`. Each `playback-api-<API>` artifact contains the instrumentation results, emulator log and audio diagnostics for three days.

### Fast local UI smoke tests (APKSim, experimental)

For rapid headless UI checks without an Android Emulator or connected phone, run the APKSim smoke suite with Android CLI (`ANDROID_CLI_APKSIM=1`):

```bash
bash tools/apksim/run.sh
bash tools/apksim/run.sh --no-build --scenario mixer
```

Reports, screenshots and logs are written under `build/apksim-reports/`. See [docs/testing/APKSIM.md](docs/testing/APKSIM.md) for setup, tool comparison, benchmarks, limitations and the manual-only CI draft ([`.github/workflows/apksim-smoke.yml`](.github/workflows/apksim-smoke.yml)). APKSim checks complement unit tests and never close physical-device or emulator acceptance items below.

### Verification status

Local verification of `develop` at `6af0182` (15 December 2026) completed with **163 passing unit tests, including Robolectric on API 26, 33 and 35, with no failures, errors or skips**. The debug APK build and Android Lint tasks succeeded; lint reported 0 errors and 24 warnings, 12 of them about newer available versions of dependencies, build tools or SDK levels. The suite covers the Sleep/Focus service and bedtime reminder tests, Night Window session progress and seeking, the cabin hum generator, scene palettes, idle sticky-restart cleanup, launcher quick playback and the background reminder language. All 123 string keys are present in English, Russian, German and Simplified Chinese, and the built APK has no INTERNET permission. The run used the command above with the CI memory settings on JDK 21; no device or emulator was used, so the instrumentation suites did not run. Device and listening acceptance for stages 1–4 remains open.

Verification on `develop` at `b325a50` (18 November 2026) completed with **128 passing tests, including Robolectric, with no failures, errors or skips**. The debug APK build and Android Lint tasks succeeded. Lint reported 0 errors and 13 warnings. The full suite included the Sleep/Focus service and bedtime reminder tests. Device and listening acceptance for stages 1–4 remains open.

Scene completion and localization verification (6 November 2026): **101 tests pass with no failures, errors or skips; debug APK builds; lint reports 0 errors / 13 warnings**. Fourteen Robolectric cases on API 26/35 cover first-run/upgrade prompting, saved choices, Activity recreation, platform-locale migration, resource formatting and paused service metadata without changing the session. All 86 string keys and format placeholders match across English, Russian, German and Simplified Chinese. The additional lint warning notes that `localeConfig` is ignored below API 33, where AppCompat handles language selection. No device or emulator was used; visual, large-font and TalkBack acceptance remains open.

Saved-scenes verification (6 November 2026): **87 tests pass with no failures, errors or skips; debug APK builds; lint reports 0 errors / 12 warnings**. This includes all 74 develop regressions and 13 new tests for recipe validation, immutable edits, favorites/limits, JSON recovery, service recreation, authoritative mix capture, media titles, and selection/copy/deletion without a new output or deadline. Idle selection stays silent; paused selection requires an explicit Play to resume. No device or emulator was used; large-font/TalkBack/landscape checks and real process/update acceptance remain open.

The managed cloud run used the retained JDK/SDK environment, the process-local heap/Metaspace limits below, and a temporary Gradle init script setting test JVM `user.home` to a writable directory and `robolectric.dependency.repo.url` to `https://repo.maven.apache.org/maven2`. This avoids Robolectric's download lock in the read-only `/home/agent`. The first run downloaded the existing develop test dependency and API 35 sandbox; the final run passed offline. These environment settings do not change the project or CI. See [HANDOFF.md](HANDOFF.md) for the exact command.

Local regression verification (6 November 2026): all 74 tests pass (0 failures, errors or skips), the debug APK builds, and lint reports 0 errors / 18 warnings. New coverage uses Robolectric on API 35 for actual Bundle transport and service Stop/destruction, plus deterministic fake-output tests for stale renderer callbacks, posted service errors and rapid Stop/Play versus Pause/Resume. The Bundle, stale callback and skipped fade-in regressions were reproduced before their fixes. No emulator or device was used. Robolectric is a test-only dependency; the APK dependencies are unchanged.

Earlier cloud verification: debug APK built; lint has 0 errors and 10 warnings (dependencies unchanged). 63 deterministic unit tests pass with no failures, errors or skips: the original 41 regressions plus mixing/headroom, independent mute/gain, rapid layer edits, loop period/overlap, shipped-asset checksum/PCM decoding, persistence migration and rain changes during focus interruption. Tests also verify one output and the unchanged deadline while rain is added, muted, adjusted and removed. Regression tests cover focus interruption sequences, commands at timer expiry, partial PCM writes, rapid renderer resume and output cleanup on failure. Renderer tests use a fake audio output; Android focus callbacks, actual AudioTrack behavior, wake locks and foreground transitions still require device acceptance. The cloud run used `source /workspace/.rainfold-env/env.sh`, `--offline`, `-Pkotlin.compiler.execution.strategy=in-process` and `-Dorg.gradle.jvmargs="-Xmx1536m -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8"`. The first combined run exhausted the default daemon Metaspace during lint; rerunning with these process-local memory limits succeeded. The repository has no configured formatter task; follow `.editorconfig`, including no final newline in text files.

Device verification must be explicitly authorized before installing or controlling a build. The initial emulator smoke check confirmed Play, background system Pause/Resume and an active foreground media notification with the screen off. This was a short functional check, not listening or endurance acceptance.

Still required for stage 1 device acceptance (deferred, still open):

- Two hours on a physical device with the screen off, checking underruns, battery use and audio continuity.
- Listening checks for start/pause/resume/stop, noise changes, volume changes and timer fade-out.
- Timer expiry on device, rotation and Activity destruction, process restart and saved preferences.
- Audio focus interruptions, wired/Bluetooth disconnection, notification and lock-screen controls.
- Android 8 and Android 15+ device coverage; Russian, TalkBack, large font and landscape checks.

Stage 2 device acceptance is also open: listen to rain alone and with each noise, verify layer transitions and at least 30 minutes of loop continuity, test focus/timer/lifecycle with layers, then measure CPU, buffer headroom, underruns and battery during a two-hour physical-device run. **Seamlessness by ear, long-term stability and resource consumption have not been confirmed.** No adb, devices or emulators were used in this iteration.

The audio catalog still contains only noise and one rain loop. Other ambience, accent layers, widgets and procedural scene variation remain later work. Device acceptance for stages 3–4 remains open: EN/RU/DE/中文, TalkBack, large font, narrow/landscape layouts, scene dialogs, rapid scene changes, the night screen, real Sleep timer fades, Focus completion/breaks and opt-in reminder delivery across Doze/reboot/time-zone changes need device checks.