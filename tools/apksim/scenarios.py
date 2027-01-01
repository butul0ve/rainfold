#!/usr/bin/env python3
"""Automated APKSim UI smoke scenarios for Rainfold."""

from __future__ import annotations

import json
import re
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable

from apksim_client import ApkSimError, ApkSimSession


@dataclass
class ScenarioContext:
    apk_path: str
    artifacts_dir: Path
    android_cli: str | None = None
    instance_prefix: str = "rf-smoke"
    audio: str = "null"
    headless: bool = True
    notes: list[str] = field(default_factory=list)
    metrics: dict[str, Any] = field(default_factory=dict)

    def screenshot_path(self, scenario: str, step: str) -> Path:
        return self.artifacts_dir / "screenshots" / f"{scenario}_{step}.png"

    def logs_dir(self, scenario: str) -> Path:
        return self.artifacts_dir / "logs" / scenario


def _complete_language_dialog(sim: ApkSimSession, language_label: str = "English", confirm: str = "Continue") -> None:
    sim.wait_for(text="Choose your language")
    if language_label != "English":
        sim.tap(text=language_label)
    sim.tap(text=confirm)
    sim.wait_absent(text="Choose your language")


def _extract_percent(text: str) -> int:
    m = re.search(r"(\d+)\s*%", text)
    if not m:
        raise ApkSimError(f"Could not parse percentage from {text!r}")
    return int(m.group(1))


def _parse_clock_seconds(text: str) -> int:
    parts = text.strip().split(":")
    if len(parts) == 2:
        return int(parts[0]) * 60 + int(parts[1])
    if len(parts) == 3:
        return int(parts[0]) * 3600 + int(parts[1]) * 60 + int(parts[2])
    raise ApkSimError(f"Unexpected countdown format: {text!r}")


def _is_enabled_control(sim: ApkSimSession, *, desc: str | None = None, text: str | None = None) -> bool:
    parent = sim.find_parent_of(desc=desc, text=text)
    if parent is None:
        raise ApkSimError(f"Control parent not found for desc={desc!r} text={text!r}")
    return bool(parent.get("enabled", True))


# ---------------------------------------------------------------------------
# 1. First launch & persistence
# ---------------------------------------------------------------------------


def scenario_first_launch(ctx: ScenarioContext) -> None:
    """Fresh launch -> required LanguageDialog (Back blocked) -> confirm -> relaunch without dialog."""
    inst = f"{ctx.instance_prefix}-first-launch"
    sim = ApkSimSession(
        instance=inst,
        android_cli=ctx.android_cli,
        audio=ctx.audio,
        headless=ctx.headless,
        log_dir=ctx.logs_dir("first_launch"),
    )
    try:
        cold_s = sim.start(ctx.apk_path, fresh=True)
        ctx.metrics["cold_launch_sec"] = round(cold_s, 3)

        # Required language dialog must appear and resist Back.
        sim.wait_for(text="Choose your language")
        sim.wait_for(text="English")
        sim.wait_for(text="Русский")
        sim.wait_for(text="Deutsch")
        sim.wait_for(text="简体中文")
        sim.screenshot(ctx.screenshot_path("first_launch", "01_language_dialog"))

        sim.back()
        sim.wait_settled()
        sim.wait_for(text="Choose your language")

        # Choose English and confirm.
        sim.tap(text="Continue")
        sim.wait_absent(text="Choose your language")
        sim.wait_for(text="Your mix")
        sim.wait_for(text="Pink noise")
        sim.wait_for(text="Ready")
        sim.wait_for(desc="Play")
        if _is_enabled_control(sim, desc="Stop session"):
            raise ApkSimError("Stop session must be disabled while idle on first launch")
        sim.screenshot(ctx.screenshot_path("first_launch", "02_main_idle"))
        sim.stop()

        # Relaunch without --fresh: language selection must be skipped.
        warm_s = sim.start(apk_path=None, fresh=False)
        ctx.metrics["warm_relaunch_sec"] = round(warm_s, 3)
        sim.wait_for(text="Your mix")
        sim.wait_for(text="Ready")
        if sim.find(text="Choose your language") is not None:
            raise ApkSimError("Language dialog appeared again after relaunch")
        sim.screenshot(ctx.screenshot_path("first_launch", "03_relaunch_no_dialog"))
    finally:
        sim.stop()


# ---------------------------------------------------------------------------
# 2. Player controls & UI vs audio diagnostics
# ---------------------------------------------------------------------------


def scenario_player(ctx: ScenarioContext) -> None:
    """Switch noise type, adjust volume, start Play, verify UI + MediaSession/AudioTrack dumpsys.

    Note: Pause/Resume/Stop after Play triggers a known APKSim AudioTrack.pause() + WRITE_BLOCKING
    deadlock in droidsim 0.1.0-bazel; that limitation is verified separately in
    `known_audio_pause_anr`.
    """
    inst = f"{ctx.instance_prefix}-player"
    sim = ApkSimSession(
        instance=inst,
        android_cli=ctx.android_cli,
        audio=ctx.audio,
        headless=ctx.headless,
        log_dir=ctx.logs_dir("player"),
    )
    try:
        sim.start(ctx.apk_path, fresh=True)
        _complete_language_dialog(sim)
        sim.wait_for(text="Ready")

        # Switch base noise type via Mix -> SOUND dropdown.
        sim.tap(text="Mix")
        sim.wait_for(text="SOUND: Pink noise")
        sim.tap(text="SOUND: Pink noise")
        sim.tap(text="Brown noise")
        sim.wait_for(text="SOUND: Brown noise")

        # Adjust noise layer volume via SeekBar.
        vol_before = _extract_percent(sim.wait_for(text_contains="VOLUME:").node["text"])
        slider = sim.wait_for(text="Brown noise volume", class_contains="SeekBar")
        sim.set_slider_fraction(slider, 0.80)
        sim.wait_for(
            text_contains="VOLUME:",
            predicate=lambda n: abs(_extract_percent(n.get("text", "")) - 80) <= 8,
        )
        vol_after = _extract_percent(sim.wait_for(text_contains="VOLUME:").node["text"])
        if vol_after == vol_before:
            raise ApkSimError(f"Noise volume did not change from {vol_before}%")
        sim.screenshot(ctx.screenshot_path("player", "01_brown_volume_80"))

        sim.back()
        sim.wait_for(text="Brown noise")
        sim.wait_for(text="Ready")

        # Start playback and verify UI state + service/audio/media_session fakes.
        sim.tap(desc="Play")
        sim.wait_for(text="Playing")
        sim.wait_for(desc="Pause")
        if not _is_enabled_control(sim, desc="Stop session"):
            raise ApkSimError("Stop session must become enabled while Playing")
        sim.screenshot(ctx.screenshot_path("player", "02_playing"))

        # Distinguish UI state from audio subsystem state via dumpsys.
        audio_dump = sim.dumpsys("audio")
        media_dump = sim.dumpsys("media_session")
        svc_dump = sim.dumpsys("activity services")
        power_dump = sim.dumpsys("power")

        if "state=playing" not in audio_dump or "AudioTrack" not in audio_dump:
            raise ApkSimError(f"AudioTrack not active in dumpsys audio:\n{audio_dump}")
        if "state=PLAYING(3)" not in media_dump:
            raise ApkSimError(f"MediaSession not PLAYING in dumpsys media_session:\n{media_dump}")
        if "isForeground=true" not in svc_dump or "mediaPlayback" not in svc_dump:
            raise ApkSimError(f"PlaybackService not foreground in dumpsys activity services:\n{svc_dump}")
        if "Rainfold:Playback" not in power_dump:
            raise ApkSimError(f"Playback wake lock missing in dumpsys power:\n{power_dump}")

        ctx.notes.append(
            "UI playback state + AudioTrack/MediaSession/Foreground/WakeLock verified via dumpsys "
            "(virtual --audio null mixer; physical speaker output requires device/emulator). "
            "Pause/Resume/Stop excluded here due to droidsim AudioTrack.pause() deadlock."
        )
    finally:
        sim.stop()


# ---------------------------------------------------------------------------
# 3. Mixer: add rain, per-layer volume, mute/unmute, remove rain, save scene
# ---------------------------------------------------------------------------


def scenario_mixer(ctx: ScenarioContext) -> None:
    """Open Mix -> Add rain -> change layer volumes -> Mute/Unmute -> Remove rain -> re-add & Save scene."""
    inst = f"{ctx.instance_prefix}-mixer"
    sim = ApkSimSession(
        instance=inst,
        android_cli=ctx.android_cli,
        audio=ctx.audio,
        headless=ctx.headless,
        log_dir=ctx.logs_dir("mixer"),
    )
    try:
        sim.start(ctx.apk_path, fresh=True)
        _complete_language_dialog(sim)

        sim.tap(text="Mix")
        sim.wait_for(text="Add sound")

        # Open Add sound -> verify Back returns to Mix -> re-open and Add rain.
        sim.tap(text="Add sound")
        sim.wait_for(text="Environment")
        sim.wait_for(text="Add rain")
        sim.back()
        sim.wait_for(text="Add sound")
        sim.tap(text="Add sound")
        sim.wait_for(text="Environment")
        sim.wait_settled()
        sim.tap(text="Add rain")
        sim.wait_for(text="Remove rain")
        sim.screenshot(ctx.screenshot_path("mixer", "01_rain_added"))

        # Adjust Rain layer volume via its SeekBar, checking the VOLUME label inside the Rain card.
        rain_heading = sim.wait_for(text="Rain")
        rain_slider = sim.wait_for(text="Rain volume", class_contains="SeekBar")
        rain_vol_min_y = rain_heading.bounds[1]
        rain_vol_max_y = rain_slider.bounds[1]
        sim.set_slider_fraction(rain_slider, 0.65)
        sim.wait_for(
            text_contains="VOLUME:",
            min_y=rain_vol_min_y,
            max_y=rain_vol_max_y,
            predicate=lambda n: abs(_extract_percent(n.get("text", "")) - 65) <= 8,
        )

        # Mute and Unmute Rain layer.
        sim.scroll_to_and_tap(desc="Mute Rain", max_y=2250)
        sim.wait_for(desc="Unmute Rain")
        sim.tap(desc="Unmute Rain")
        sim.wait_for(desc="Mute Rain")
        sim.screenshot(ctx.screenshot_path("mixer", "02_rain_volume_and_unmuted"))

        # Remove Rain and confirm Add sound returns.
        sim.scroll_to_and_tap(text="Remove rain", max_y=2250)
        sim.wait_for(text="Add sound")
        sim.wait_absent(text="Remove rain")

        # Re-add Rain and save custom scene with validation check.
        sim.tap(text="Add sound")
        sim.wait_for(text="Environment")
        sim.wait_settled()
        sim.tap(text="Add rain")
        sim.wait_for(text="Remove rain")
        sim.scroll_to_and_tap(text="Save as new scene", max_y=2250)
        sim.wait_for(text="Scene name")

        # Empty name keeps Save disabled; valid name enables Save.
        if _is_enabled_control(sim, text="Save"):
            raise ApkSimError("Save button should be disabled when Scene name is empty")
        sim.tap(class_contains="EditText")
        sim.input_text("Evening Rain")
        sim.wait_for(text="Evening Rain")
        sim.tap(text="Focus")
        sim.tap(text="Save")
        sim.wait_absent(text="Scene name")

        # Player now displays the saved custom scene title and both layers.
        sim.wait_for(text="Evening Rain")
        sim.wait_for(text="Pink noise  ·  Rain")
        sim.screenshot(ctx.screenshot_path("mixer", "03_saved_custom_scene"))
    finally:
        sim.stop()


# ---------------------------------------------------------------------------
# 4a. Scenes library: built-in presets & favorites filter
# ---------------------------------------------------------------------------


def scenario_scenes_library(ctx: ScenarioContext) -> None:
    """Browse built-in scenes -> choose Quiet Focus -> favorite/filter -> empty favorites state."""
    inst = f"{ctx.instance_prefix}-scenes-lib"
    sim = ApkSimSession(
        instance=inst,
        android_cli=ctx.android_cli,
        audio=ctx.audio,
        headless=ctx.headless,
        log_dir=ctx.logs_dir("scenes_library"),
    )
    try:
        sim.start(ctx.apk_path, fresh=True)
        _complete_language_dialog(sim)

        # Open Scenes library and select built-in Quiet Focus in Idle.
        sim.tap(text="Scenes")
        sim.wait_for(text="Deep Sleep")
        sim.wait_for(text="Rainy Window")
        sim.screenshot(ctx.screenshot_path("scenes_library", "01_library"))

        sim.scroll_to_and_tap(text="Choose Quiet Focus", max_y=1980)
        sim.wait_for(text="Mix")
        sim.wait_for(text="Quiet Focus")
        sim.wait_for(text="Ready")

        # Favorite Quiet Focus, verify Favorites filter, then unfavorite to see empty state.
        sim.tap(text="Scenes")
        sim.wait_for(text="Deep Sleep")
        sim.scroll_to_and_tap(desc="Add Quiet Focus to favorites", max_y=1980)
        sim.wait_for(desc="Remove Quiet Focus from favorites")

        # Reopen Scenes to return cleanly to the top header without drag-dismissing the sheet.
        sim.back()
        sim.wait_for(text="Mix")
        sim.tap(text="Scenes")
        sim.wait_for(text="Deep Sleep")
        fav_chip = sim.wait_for(
            text="Favorites",
            predicate=lambda n: n["bounds"][1] < 450,
        )
        sim.tap_xy(*fav_chip.center)
        sim.wait_for(text="Quiet Focus")
        sim.wait_absent(text="Deep Sleep")
        sim.screenshot(ctx.screenshot_path("scenes_library", "02_favorites_filtered"))

        sim.tap(desc="Remove Quiet Focus from favorites")
        sim.wait_for(text="Mark a scene as a favorite to find it here")
        sim.wait_settled()
        sim.tap(text="Favorites")
        sim.wait_for(text="Deep Sleep")
        sim.back()
    finally:
        sim.stop()


# ---------------------------------------------------------------------------
# 4b. Custom scenes: create, persist across restart, re-apply, and delete
# ---------------------------------------------------------------------------


def scenario_scenes_custom(ctx: ScenarioContext) -> None:
    """Save custom scene -> relaunch to verify persistence -> switch & re-apply -> delete."""
    inst = f"{ctx.instance_prefix}-scenes-custom"
    sim = ApkSimSession(
        instance=inst,
        android_cli=ctx.android_cli,
        audio=ctx.audio,
        headless=ctx.headless,
        log_dir=ctx.logs_dir("scenes_custom"),
    )
    try:
        sim.start(ctx.apk_path, fresh=True)
        _complete_language_dialog(sim)

        # Save custom scene from Mix.
        sim.tap(text="Mix")
        sim.scroll_to_and_tap(text="Save as new scene", max_y=2250)
        sim.tap(class_contains="EditText")
        sim.input_text("Cabin Study")
        sim.wait_for(text="Cabin Study")
        sim.tap(text="Save")
        sim.wait_for(text="Cabin Study")
        sim.stop()

        # Relaunch without --fresh and verify custom scene survived restart.
        sim.start(apk_path=None, fresh=False)
        sim.wait_for(text="Cabin Study")
        sim.wait_for(text="Ready")

        # Switch to Deep Sleep, then re-apply and delete Cabin Study from library.
        sim.tap(text="Scenes")
        sim.wait_for(text="Deep Sleep")
        sim.tap(text="Choose Deep Sleep")
        sim.wait_for(text="Deep Sleep")

        sim.tap(text="Scenes")
        sim.scroll_to_and_tap(text="Choose Cabin Study", max_y=1980)
        sim.wait_for(text="Cabin Study")

        sim.tap(text="Scenes")
        sim.scroll_to_and_tap(text="Actions for Cabin Study", max_y=1980)
        sim.tap(text="Delete")
        sim.wait_for(text="Delete scene?")
        sim.tap(text="Delete")
        sim.wait_absent(text="Delete scene?")
        sim.wait_absent(text="Cabin Study")
        sim.screenshot(ctx.screenshot_path("scenes_custom", "01_after_delete"))
        sim.back()
    finally:
        sim.stop()


# ---------------------------------------------------------------------------
# 5. Timer, session modes, Night screen, live countdown & waveform seek
# ---------------------------------------------------------------------------


def scenario_timer_modes(ctx: ScenarioContext) -> None:
    """Configure Timer/Fades, switch Sleep/Focus modes, open Night screen, play timed session & seek."""
    inst = f"{ctx.instance_prefix}-timer-modes"
    sim = ApkSimSession(
        instance=inst,
        android_cli=ctx.android_cli,
        audio=ctx.audio,
        headless=ctx.headless,
        log_dir=ctx.logs_dir("timer_modes"),
    )
    try:
        sim.start(ctx.apk_path, fresh=True)
        _complete_language_dialog(sim)

        sim.tap(text="Timer")
        sim.wait_for(text="Timer: No timer")

        # Switch to Sleep mode -> verify defaults (30 min / 5 s / 30 s) and Night screen.
        sim.scroll_to_and_tap(text="Sleep", max_y=2050)
        sim.wait_for(text="Timer: 30 min")
        sim.wait_for(text="Fade in: 5 s")
        sim.wait_for(text="Fade out: 30 s")
        sim.screenshot(ctx.screenshot_path("timer_modes", "01_sleep_defaults"))

        # Open and close Night screen.
        sim.scroll_to_and_tap(text="Night screen", max_y=2050)
        sim.wait_for(text="Return to controls")
        sim.wait_for(text="Remaining: 30:00")
        sim.screenshot(ctx.screenshot_path("timer_modes", "02_night_screen"))
        sim.tap(text="Return to controls")
        sim.wait_absent(text="Return to controls")

        # Switch to Focus mode -> verify defaults (25 min / 1 s / 5 s) and 50 min preset.
        sim.scroll_to_and_tap(text="Focus", max_y=2050)
        sim.wait_for(text="Timer: 25 min")
        sim.wait_for(text="Fade in: 1 s")
        sim.wait_for(text="Fade out: 5 s")
        sim.scroll_to_and_tap(text="50 min", max_y=2050)
        sim.wait_for(text="Timer: 50 min")
        sim.scroll_to_and_tap(text="Completed today: 0", max_y=2050)
        sim.screenshot(ctx.screenshot_path("timer_modes", "03_focus_50min"))

        # Adjust timer to 15 min, Fade in to 10 s, Fade out to 30 s.
        sim.scroll_to_and_tap(text="Timer: 50 min", direction="up", max_y=1500)
        sim.tap(text="15 min")
        sim.wait_for(text="Timer: 15 min")
        sim.tap(text="Fade in: 1 s")
        sim.tap(text="10 s")
        sim.wait_for(text="Fade in: 10 s")
        sim.tap(text="Fade out: 5 s")
        sim.tap(text="30 s")
        sim.wait_for(text="Fade out: 30 s")

        sim.back()
        sim.wait_for(text="15 min")

        # Start timed playback -> verify countdown & Session progress SeekBar -> seek mid-session.
        sim.tap(desc="Play")
        sim.wait_for(text="Time left")
        clock_before_node = sim.wait_for(
            predicate=lambda n: bool(re.fullmatch(r"\d{1,2}:\d{2}", n.get("text") or ""))
        )
        secs_before = _parse_clock_seconds(clock_before_node.node["text"])
        if not (14 * 60 <= secs_before <= 15 * 60):
            raise ApkSimError(f"Expected initial 15 min countdown near 15:00, got {clock_before_node.node['text']}")

        progress = sim.wait_for(text="Session progress", class_contains="SeekBar")
        sim.set_slider_fraction(progress, 0.60)

        clock_after_node = sim.wait_for(
            predicate=lambda n: bool(re.fullmatch(r"\d{1,2}:\d{2}", n.get("text") or ""))
            and _parse_clock_seconds(n["text"]) <= 8 * 60
        )
        secs_after = _parse_clock_seconds(clock_after_node.node["text"])
        if not (4 * 60 <= secs_after <= 8 * 60):
            raise ApkSimError(f"Expected countdown after 60% seek in 4:00..8:00, got {clock_after_node.node['text']}")
        sim.screenshot(ctx.screenshot_path("timer_modes", "04_timed_seeked"))
    finally:
        sim.stop()


# ---------------------------------------------------------------------------
# 6. Settings, language switch, AMOLED, Back navigation & persistence
# ---------------------------------------------------------------------------


def scenario_settings_navigation(ctx: ScenarioContext) -> None:
    """Test language dialog, AMOLED persistence, Back dismissal, and Russian locale profile."""
    inst = f"{ctx.instance_prefix}-settings-nav"
    sim = ApkSimSession(
        instance=inst,
        android_cli=ctx.android_cli,
        audio=ctx.audio,
        headless=ctx.headless,
        log_dir=ctx.logs_dir("settings_navigation"),
    )
    try:
        sim.start(ctx.apk_path, fresh=True)
        _complete_language_dialog(sim)

        # Open Player options -> toggle AMOLED background -> verify checked=True.
        sim.tap(desc="Player options")
        sim.wait_for(text="AMOLED background")
        sim.tap(text="AMOLED background")
        sim.wait_settled()
        amoled_parent = sim.find_parent_of(text="AMOLED background")
        if amoled_parent is None or not amoled_parent.get("checked", False):
            raise ApkSimError(f"AMOLED switch did not become checked: {amoled_parent}")

        # Open non-required LanguageDialog -> Back MUST dismiss it.
        sim.tap(text="Language: English")
        sim.wait_for(text="Choose your language")
        sim.back()
        sim.wait_absent(text="Choose your language")

        # Select Russian via LanguageDialog -> verify in-app state & LocaleManager broadcast.
        sim.tap(desc="Player options")
        sim.tap(text="Language: English")
        sim.wait_for(text="Choose your language")
        sim.tap(text="Русский")
        sim.tap(text="Continue")
        sim.wait_absent(text="Choose your language")

        # Verify LocaleManager received the ru locale request (note: APKSim 0.1.0-bazel
        # broadcasts ACTION_APPLICATION_LOCALE_CHANGED but does not recreate Activity config).
        logs = sim.logcat(tail=80)
        if "ACTION_APPLICATION_LOCALE_CHANGED" not in logs or "locales=ru" not in logs:
            raise ApkSimError(f"Expected LocaleManager broadcast for locales=ru in logcat:\n{logs[-800:]}")
        sim.tap(desc="Player options")
        sim.wait_for(text="Language: Русский")
        sim.back()
        sim.screenshot(ctx.screenshot_path("settings_navigation", "01_amoled_and_lang_selected"))

        # Navigate across bottom sheets and dismiss each with Back.
        sim.tap(text="Scenes")
        sim.wait_for(text="Deep Sleep")
        sim.back()
        sim.wait_absent(text="Deep Sleep")

        sim.tap(text="Mix")
        sim.wait_for(text="Add sound")
        sim.back()
        sim.wait_absent(text="Add sound")

        sim.tap(text="Timer")
        sim.wait_for(text="Timer: No timer")
        sim.back()
        sim.wait_absent(text="Timer: No timer")
        sim.stop()

        # Relaunch without --fresh and verify AMOLED persisted.
        sim.start(apk_path=None, fresh=False)
        sim.wait_for(text="Ready")
        sim.tap(desc="Player options")
        sim.wait_for(text="AMOLED background")
        amoled_persisted = sim.find_parent_of(text="AMOLED background")
        if amoled_persisted is None or not amoled_persisted.get("checked", False):
            raise ApkSimError(f"AMOLED setting did not persist after restart: {amoled_persisted}")
        sim.screenshot(ctx.screenshot_path("settings_navigation", "02_amoled_persisted"))
        sim.stop()

        # Verify actual Russian localized UI rendering via device profile (locale=ru-RU).
        ru_profile = ctx.artifacts_dir / "logs" / "settings_navigation" / "ru-profile.json"
        ru_profile.parent.mkdir(parents=True, exist_ok=True)
        ru_profile.write_text(
            json.dumps(
                {
                    "name": "ru-phone",
                    "apiLevel": 37,
                    "width": 1080,
                    "height": 2400,
                    "densityDpi": 420,
                    "locale": "ru-RU",
                    "night": False,
                    "fontScale": 1.0,
                    "refreshRate": 60,
                    "systemBars": True,
                    "statusBarHeight": 24,
                    "navigationBarHeight": 48,
                }
            ),
            encoding="utf-8",
        )
        ru_sim = ApkSimSession(
            instance=f"{ctx.instance_prefix}-settings-ru",
            android_cli=ctx.android_cli,
            audio=ctx.audio,
            headless=ctx.headless,
            profile=str(ru_profile),
            log_dir=ctx.logs_dir("settings_navigation"),
        )
        try:
            ru_sim.start(ctx.apk_path, fresh=True)
            ru_sim.wait_for(text="Выберите язык")
            ru_sim.tap(text="Продолжить")
            ru_sim.wait_for(text="Готово к воспроизведению")
            ru_sim.wait_for(text="Таймер")
            ru_sim.wait_for(text="Микс")
            ru_sim.wait_for(text="Сцены")
            ru_sim.screenshot(ctx.screenshot_path("settings_navigation", "03_russian_profile_ui"))
        finally:
            ru_sim.stop()

        ctx.notes.append(
            "APKSim 0.1.0-bazel LocaleManager broadcasts ACTION_APPLICATION_LOCALE_CHANGED(locales=ru) "
            "but does not recreate Activity with per-app locale; full Russian UI verified via --profile ru-RU."
        )
    finally:
        sim.stop()


# ---------------------------------------------------------------------------
# Optional diagnostic scenarios
# ---------------------------------------------------------------------------


def scenario_permissions_reminder(ctx: ScenarioContext) -> None:
    """Verify --deny-permissions=POST_NOTIFICATIONS handling in Bedtime reminder."""
    inst = f"{ctx.instance_prefix}-perm-reminder"
    sim = ApkSimSession(
        instance=inst,
        android_cli=ctx.android_cli,
        audio=ctx.audio,
        headless=ctx.headless,
        extra_flags=["--deny-permissions=android.permission.POST_NOTIFICATIONS"],
        log_dir=ctx.logs_dir("permissions_reminder"),
    )
    try:
        sim.start(ctx.apk_path, fresh=True)
        _complete_language_dialog(sim)
        sim.tap(text="Timer")
        sim.wait_for(text="Timer: No timer")
        sim.scroll_to_and_tap(text="Sleep", max_y=2050)
        sim.wait_for(text="Timer: 30 min")
        sim.scroll_to_and_tap(text="Reminder off", max_y=2050)
        sim.wait_settled()
        sim.swipe(540, 1750, 540, 950, duration_ms=420)
        sim.wait_for(text="Allow Rainfold notifications in Android settings to receive reminders")
        notif_dump = sim.dumpsys("notification")
        if "POST_NOTIFICATIONS=1" not in notif_dump:
            raise ApkSimError(f"Expected denied POST_NOTIFICATIONS counter in dumpsys:\n{notif_dump}")
        sim.screenshot(ctx.screenshot_path("permissions_reminder", "01_permission_denied"))
    finally:
        sim.stop()


def scenario_known_audio_pause_anr(ctx: ScenarioContext) -> None:
    """Diagnostic reproduction of droidsim 0.1.0-bazel AudioTrack.pause() + WRITE_BLOCKING deadlock."""
    inst = f"{ctx.instance_prefix}-pause-anr"
    sim = ApkSimSession(
        instance=inst,
        android_cli=ctx.android_cli,
        audio=ctx.audio,
        headless=ctx.headless,
        timeout_sec=20,
        log_dir=ctx.logs_dir("known_audio_pause_anr"),
    )
    try:
        sim.start(ctx.apk_path, fresh=True)
        _complete_language_dialog(sim)
        sim.tap(desc="Play")
        sim.wait_for(text="Playing")
        sim.tap(desc="Pause")
        assert sim.proc is not None
        deadline = time.monotonic() + 12.0
        rc: int | None = None
        paused_cleanly = False
        while time.monotonic() < deadline:
            rc = sim.proc.poll()
            if rc is not None:
                break
            try:
                if sim.find(text="Paused") is not None and sim.find(desc="Resume") is not None:
                    # Wait briefly past PlaybackService drain delay (~250ms) to confirm no delayed ANR.
                    time.sleep(1.0)
                    rc = sim.proc.poll()
                    if rc is None and sim.find(text="Paused") is not None:
                        paused_cleanly = True
                        break
            except ApkSimError:
                pass
            time.sleep(0.2)

        if paused_cleanly:
            ctx.metrics["pause_exit_code"] = 0
            ctx.notes.append("Pause completed cleanly without ANR (APKSim AudioTrack deadlock appears fixed!).")
            return

        if rc is None:
            raise ApkSimError("Timed out (12s) waiting for either ANR exit or clean Paused state after Pause")

        crash = sim.last_crash_report() or ""
        ctx.metrics["pause_exit_code"] = rc
        if rc == 3 and "NoisePlayer.stop" in crash and "AudioTrack.native_write_float" in crash:
            ctx.notes.append(
                "Reproduced known APKSim 0.1.0-bazel bug: AudioTrack.pause() does not unblock "
                "native_write_float(WRITE_BLOCKING), causing ANR (exit 3) in NoisePlayer.stop()."
            )
            return
        raise ApkSimError(f"Unexpected Pause behavior: exit={rc}, crash={crash[:400]}")
    finally:
        sim.stop()


# ---------------------------------------------------------------------------
# 7. Responsive layout configs: phone-small + fontScale 1.3 + landscape compact
# ---------------------------------------------------------------------------


def scenario_layout_configs(ctx: ScenarioContext) -> None:
    """Verify phone-small with fontScale 1.3 and landscape compactHeight player layout."""
    profile_path = ctx.artifacts_dir / "logs" / "layout_configs" / "phone-small-font13.json"
    profile_path.parent.mkdir(parents=True, exist_ok=True)
    profile_path.write_text(
        json.dumps(
            {
                "name": "phone-small-font13",
                "apiLevel": 37,
                "width": 720,
                "height": 1280,
                "densityDpi": 320,
                "locale": "en-US",
                "night": False,
                "fontScale": 1.3,
                "refreshRate": 60,
                "systemBars": True,
                "statusBarHeight": 24,
                "navigationBarHeight": 48,
            }
        ),
        encoding="utf-8",
    )

    inst = f"{ctx.instance_prefix}-layout"
    sim = ApkSimSession(
        instance=inst,
        android_cli=ctx.android_cli,
        audio=ctx.audio,
        headless=ctx.headless,
        profile=str(profile_path),
        log_dir=ctx.logs_dir("layout_configs"),
    )
    try:
        sim.start(ctx.apk_path, fresh=True)
        _complete_language_dialog(sim)

        # Portrait phone-small @ fontScale 1.3: core controls must fit cleanly within 720x1280.
        sim.wait_for(text="Your mix")
        play_port = sim.wait_for(desc="Play")
        sim.wait_for(text="Timer")
        sim.wait_for(text="Mix")
        sim.wait_for(text="Scenes")
        if play_port.bounds[3] > 1280:
            raise ApkSimError(f"Play button clipped off-screen in phone-small portrait: {play_port.bounds}")
        sim.screenshot(ctx.screenshot_path("layout_configs", "01_phone_small_font13"))

        # Scroll the middle scene pane to confirm status readout ("Ready") is reachable on small screens.
        sim.swipe(360, 620, 360, 260, duration_ms=350)
        sim.wait_for(text="Ready")

        # Rotate to landscape (1280x720 @320dpi, fontScale 1.3 -> compactHeight mode).
        sim.rotate("90")
        sim.wait_settled()
        disp = sim.display()
        if disp.get("width", 0) <= disp.get("height", 0):
            raise ApkSimError(f"Expected landscape display after rotate 90, got {disp}")

        # In compactHeight mode, NightWindowPlayer pins Play transport at the top above the scroll area.
        play_land = sim.wait_for(desc="Play")
        if play_land.bounds[1] > 260:
            raise ApkSimError(
                f"Expected Play transport pinned near top in compactHeight landscape, got {play_land.bounds}"
            )
        sim.wait_for(text="Timer")
        sim.wait_for(text="Mix")
        sim.wait_for(text="Scenes")
        sim.screenshot(ctx.screenshot_path("layout_configs", "02_landscape_compact_font13"))

        # Verify Timer sheet opens and dismisses cleanly in compact landscape.
        sim.tap(text="Timer")
        sim.wait_for(text="Timer: No timer")
        sim.screenshot(ctx.screenshot_path("layout_configs", "03_landscape_timer_sheet"))
        sim.back()
        sim.wait_absent(text="Timer: No timer")
    finally:
        sim.stop()


SMOKE_SCENARIOS: dict[str, Callable[[ScenarioContext], None]] = {
    "first_launch": scenario_first_launch,
    "player": scenario_player,
    "mixer": scenario_mixer,
    "scenes_library": scenario_scenes_library,
    "scenes_custom": scenario_scenes_custom,
    "timer_modes": scenario_timer_modes,
    "settings_navigation": scenario_settings_navigation,
    "layout_configs": scenario_layout_configs,
}

EXTRA_SCENARIOS: dict[str, Callable[[ScenarioContext], None]] = {
    "permissions_reminder": scenario_permissions_reminder,
    "known_audio_pause_anr": scenario_known_audio_pause_anr,
}

ALL_SCENARIOS: dict[str, Callable[[ScenarioContext], None]] = {
    **SMOKE_SCENARIOS,
    **EXTRA_SCENARIOS,
}