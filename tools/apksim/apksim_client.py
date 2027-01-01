#!/usr/bin/env python3
"""Zero-dependency Python 3 client for controlling Android apps in Google APKSim (droidsim)."""

from __future__ import annotations

import json
import os
import shutil
import signal
import socket
import subprocess
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable, Optional


class ApkSimError(RuntimeError):
    """Raised when an APKSim control command or assertion fails."""


@dataclass
class NodeMatch:
    node: dict[str, Any]
    window: dict[str, Any]

    @property
    def bounds(self) -> list[int]:
        return self.node["bounds"]

    @property
    def center(self) -> tuple[int, int]:
        x1, y1, x2, y2 = self.bounds
        return (x1 + x2) // 2, (y1 + y2) // 2


def resolve_android_cli(explicit: Optional[str] = None) -> str:
    candidates = [
        explicit,
        os.environ.get("ANDROID_CLI"),
        shutil.which("android"),
        os.path.expanduser("~/.local/bin/android"),
    ]
    for candidate in candidates:
        if candidate and os.path.isfile(candidate) and os.access(candidate, os.X_OK):
            return os.path.abspath(candidate)
    raise ApkSimError(
        "Android CLI ('android') not found. Install it or set ANDROID_CLI=/path/to/android."
    )


class ApkSimSession:
    """Manages one named APKSim instance and communicates over its Unix control socket."""

    def __init__(
        self,
        instance: str,
        package: str = "com.rainfold.app",
        android_cli: Optional[str] = None,
        audio: str = "null",
        headless: bool = True,
        system_bars: bool = True,
        profile: Optional[str] = None,
        timeout_sec: int = 120,
        extra_flags: Optional[list[str]] = None,
        log_dir: Optional[Path] = None,
    ) -> None:
        self.instance = instance
        self.package = package
        self._explicit_android_cli = android_cli
        self._resolved_android_cli: Optional[str] = None
        self.audio = audio
        self.headless = headless
        self.system_bars = system_bars
        self.profile = profile
        self.timeout_sec = timeout_sec
        self.extra_flags = list(extra_flags or [])
        self.log_dir = log_dir
        self.env = {**os.environ, "ANDROID_CLI_APKSIM": "1"}
        self.run_dir = Path(os.path.expanduser(f"~/.apksim/run/{instance}"))
        self.sock_path = str(self.run_dir / "control.sock")
        self.proc: Optional[subprocess.Popen[bytes]] = None
        self._stdout_f: Any = None
        self._stderr_f: Any = None
        self.launch_started_at: float = 0.0
        self.ready_at: float = 0.0

    @property
    def android_cli(self) -> str:
        if self._resolved_android_cli is None:
            self._resolved_android_cli = resolve_android_cli(self._explicit_android_cli)
        return self._resolved_android_cli

    def _cli(self, *args: str, timeout: float = 30.0) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [self.android_cli, "--no-metrics", "apksim", "--", *args],
            env=self.env,
            capture_output=True,
            text=True,
            timeout=timeout,
        )

    def reset_data(self) -> None:
        self._cli("reset", self.instance, timeout=15.0)

    def start(self, apk_path: Optional[str] = None, fresh: bool = False) -> float:
        """Start an APK (or relaunch an already-installed package when apk_path is None)."""
        if self.proc is not None and self.proc.poll() is None:
            self.stop()

        cmd = [self.android_cli, "--no-metrics", "apksim", "--"]
        if apk_path is not None:
            cmd.append(os.path.abspath(apk_path))
        else:
            cmd.extend(["run", self.package])

        cmd.extend(["--instance", self.instance, "--audio", self.audio, "--timeout", str(self.timeout_sec)])
        if fresh:
            cmd.append("--fresh")
        if self.headless:
            cmd.append("--headless")
        if self.system_bars:
            cmd.append("--system-bars")
        if self.profile:
            cmd.extend(["--profile", self.profile])
        cmd.extend(self.extra_flags)

        try:
            if self.log_dir is not None:
                self.log_dir.mkdir(parents=True, exist_ok=True)
                tag = f"{self.instance}_{int(time.time() * 1000)}"
                self._stdout_f = open(self.log_dir / f"{tag}_stdout.log", "wb")
                self._stderr_f = open(self.log_dir / f"{tag}_stderr.log", "wb")
            else:
                self._stdout_f = subprocess.DEVNULL
                self._stderr_f = subprocess.DEVNULL

            self.launch_started_at = time.monotonic()
            self.proc = subprocess.Popen(
                cmd,
                env=self.env,
                stdout=self._stdout_f,
                stderr=self._stderr_f,
                start_new_session=True,
            )
        except Exception:
            self._close_logs()
            raise
        self.wait_ready(timeout=20.0)
        self.ready_at = time.monotonic()
        return self.ready_at - self.launch_started_at

    def wait_ready(self, timeout: float = 20.0) -> None:
        deadline = time.monotonic() + timeout
        last_err: Optional[Exception] = None
        while time.monotonic() < deadline:
            if self.proc is not None and self.proc.poll() is not None:
                raise ApkSimError(
                    f"APKSim exited early with code {self.proc.returncode} while booting instance '{self.instance}'"
                )
            if os.path.exists(self.sock_path):
                try:
                    views = self.dump_views(timeout=2.0)
                    wins = views.get("windows", [])
                    if wins and any(w.get("drawsFinished", 0) >= 1 for w in wins):
                        return
                except Exception as exc:
                    last_err = exc
            time.sleep(0.04)
        raise ApkSimError(f"Timed out waiting for APKSim instance '{self.instance}' UI ready: {last_err}")

    def ctl(self, command: str, timeout: float = 10.0) -> bytes:
        """Send one framed command directly over control.sock."""
        try:
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as sock:
                sock.settimeout(timeout)
                sock.connect(self.sock_path)
                sock.sendall((command + "\n").encode("utf-8"))
                buf = bytearray()
                while b"\n" not in buf:
                    chunk = sock.recv(65536)
                    if not chunk:
                        raise ApkSimError(f"Control socket closed before header for '{command}'")
                    buf.extend(chunk)
                nl = buf.index(b"\n")
                header = buf[:nl].decode("utf-8", errors="replace")
                rest = buf[nl + 1 :]
                if header.startswith("ERR "):
                    raise ApkSimError(f"{command}: {header[4:]}")
                if not header.startswith("OK "):
                    raise ApkSimError(f"Unexpected control socket header for '{command}': {header}")
                try:
                    length = int(header[3:])
                except ValueError as exc:
                    raise ApkSimError(f"Invalid control socket length header for '{command}': {header}") from exc
                while len(rest) < length:
                    chunk = sock.recv(65536)
                    if not chunk:
                        break
                    rest.extend(chunk)
                if len(rest) < length:
                    raise ApkSimError(
                        f"Truncated control socket payload for '{command}': got {len(rest)} of {length} bytes"
                    )
                return bytes(rest[:length])
        except ApkSimError:
            raise
        except (OSError, TimeoutError) as exc:
            raise ApkSimError(f"Control socket error for '{command}': {exc}") from exc

    def ctl_text(self, command: str, timeout: float = 10.0) -> str:
        return self.ctl(command, timeout=timeout).decode("utf-8", errors="replace")

    def _ctl_json(self, command: str, timeout: float = 10.0) -> dict[str, Any]:
        raw = self.ctl_text(command, timeout=timeout)
        try:
            return json.loads(raw)
        except json.JSONDecodeError as exc:
            raise ApkSimError(f"Invalid JSON from '{command}': {exc}") from exc

    def dump_views(self, timeout: float = 10.0) -> dict[str, Any]:
        return self._ctl_json("dump-views", timeout=timeout)

    def windows(self) -> dict[str, Any]:
        return self._ctl_json("windows")

    def display(self) -> dict[str, Any]:
        return self._ctl_json("display")

    def screenshot(self, path: Path) -> Path:
        path.parent.mkdir(parents=True, exist_ok=True)
        data = self.ctl("screenshot", timeout=15.0)
        path.write_bytes(data)
        return path

    def dumpsys(self, service: str) -> str:
        return self.ctl_text(f"dumpsys {service}", timeout=10.0)

    def logcat(self, tail: int = 200) -> str:
        return self.ctl_text(f"logcat -t {tail}", timeout=10.0)

    def back(self) -> None:
        self.ctl("back")

    def tap_xy(self, x: int, y: int) -> None:
        self.ctl(f"input tap {int(x)} {int(y)}")

    def swipe(self, x1: int, y1: int, x2: int, y2: int, duration_ms: int = 450) -> None:
        self.ctl(f"input swipe {int(x1)} {int(y1)} {int(x2)} {int(y2)} {int(duration_ms)}")

    def key(self, spec: str) -> None:
        self.ctl(f"input key {spec}")

    def input_text(self, text: str) -> None:
        # Use JSON string literal so spaces and Unicode pass through cleanly.
        self.ctl(f"input text {json.dumps(text, ensure_ascii=False)}")

    def delete_text(self, before: int, after: int = 0) -> None:
        self.ctl(f"input delete {int(before)} {int(after)}")

    def rotate(self, degrees: str = "90") -> str:
        return self.ctl_text(f"rotate {degrees}")

    def resize(self, width: int, height: int) -> str:
        return self.ctl_text(f"resize {int(width)} {int(height)}")

    def _terminate_proc_group(self, proc: subprocess.Popen[bytes]) -> int:
        def _signal_group(sig: int) -> None:
            try:
                os.killpg(os.getpgid(proc.pid), sig)
            except ProcessLookupError:
                pass
            except Exception:
                if sig == signal.SIGKILL:
                    proc.kill()
                else:
                    proc.terminate()

        _signal_group(signal.SIGTERM)
        try:
            return proc.wait(timeout=4.0)
        except subprocess.TimeoutExpired:
            _signal_group(signal.SIGKILL)
            try:
                return proc.wait(timeout=4.0)
            except subprocess.TimeoutExpired:
                return -9

    def force_stop(self) -> None:
        try:
            self.ctl(f"am force-stop {self.package}", timeout=5.0)
        except Exception:
            pass
        if self.proc is not None:
            try:
                self.proc.wait(timeout=5.0)
            except subprocess.TimeoutExpired:
                self._terminate_proc_group(self.proc)
            finally:
                self.proc = None
        self._close_logs()

    def stop(self) -> int:
        rc = 0
        if self.proc is not None and self.proc.poll() is None:
            try:
                self.ctl("quit", timeout=3.0)
            except Exception:
                pass
            try:
                rc = self.proc.wait(timeout=6.0)
            except subprocess.TimeoutExpired:
                rc = self._terminate_proc_group(self.proc)
        elif self.proc is not None:
            rc = self.proc.returncode or 0
        self.proc = None
        self._close_logs()
        return rc

    def _close_logs(self) -> None:
        for stream in (self._stdout_f, self._stderr_f):
            if stream not in (None, subprocess.DEVNULL):
                try:
                    stream.close()
                except Exception:
                    pass
        self._stdout_f = None
        self._stderr_f = None

    def last_crash_report(self) -> Optional[str]:
        crash = self.run_dir / "last_crash.txt"
        if crash.is_file():
            return crash.read_text(encoding="utf-8", errors="replace")
        return None

    # --- Semantic view-tree helpers ---

    @staticmethod
    def focused_window(views: dict[str, Any]) -> Optional[dict[str, Any]]:
        wins = views.get("windows", [])
        if not wins:
            return None
        for win in reversed(wins):
            if win.get("focused") or win.get("hasWindowFocus"):
                return win
        return wins[-1]

    @classmethod
    def iter_nodes(
        cls,
        views: dict[str, Any],
        focused_only: bool = True,
    ) -> list[NodeMatch]:
        wins = views.get("windows", [])
        if not wins:
            return []
        targets = [cls.focused_window(views)] if focused_only else list(reversed(wins))
        results: list[NodeMatch] = []

        def walk(node: dict[str, Any], win: dict[str, Any]) -> None:
            results.append(NodeMatch(node=node, window=win))
            for child in node.get("children", []):
                walk(child, win)

        for win in targets:
            if win and "root" in win:
                walk(win["root"], win)
        return results

    def find(
        self,
        *,
        text: Optional[str] = None,
        text_contains: Optional[str] = None,
        desc: Optional[str] = None,
        desc_contains: Optional[str] = None,
        class_contains: Optional[str] = None,
        predicate: Optional[Callable[[dict[str, Any]], bool]] = None,
        focused_only: bool = True,
        min_y: int = 0,
        max_y: Optional[int] = None,
        views: Optional[dict[str, Any]] = None,
    ) -> Optional[NodeMatch]:
        tree = views if views is not None else self.dump_views()
        disp_h = tree.get("display", {}).get("height", 2400)
        y_limit = max_y if max_y is not None else disp_h

        for match in self.iter_nodes(tree, focused_only=focused_only):
            n = match.node
            if not n.get("shown", True):
                continue
            b = n.get("bounds")
            if not b or len(b) != 4 or b[2] <= b[0] or b[3] <= b[1]:
                continue
            if b[1] < min_y or b[3] > y_limit:
                continue
            if text is not None and n.get("text") != text:
                continue
            if text_contains is not None and text_contains not in (n.get("text") or ""):
                continue
            if desc is not None and n.get("desc") != desc:
                continue
            if desc_contains is not None and desc_contains not in (n.get("desc") or ""):
                continue
            if class_contains is not None and class_contains not in (n.get("class") or ""):
                continue
            if predicate is not None and not predicate(n):
                continue
            return match
        return None

    def wait_for(
        self,
        *,
        text: Optional[str] = None,
        text_contains: Optional[str] = None,
        desc: Optional[str] = None,
        desc_contains: Optional[str] = None,
        class_contains: Optional[str] = None,
        predicate: Optional[Callable[[dict[str, Any]], bool]] = None,
        focused_only: bool = True,
        min_y: int = 0,
        max_y: Optional[int] = None,
        timeout: float = 8.0,
    ) -> NodeMatch:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if self.proc is not None and self.proc.poll() is not None:
                raise ApkSimError(
                    f"App exited unexpectedly (code {self.proc.returncode}) while waiting for "
                    f"text={text!r} text_contains={text_contains!r} desc={desc!r}"
                )
            try:
                match = self.find(
                    text=text,
                    text_contains=text_contains,
                    desc=desc,
                    desc_contains=desc_contains,
                    class_contains=class_contains,
                    predicate=predicate,
                    focused_only=focused_only,
                    min_y=min_y,
                    max_y=max_y,
                )
                if match is not None:
                    return match
            except ApkSimError:
                pass
            time.sleep(0.05)
        raise ApkSimError(
            f"Timeout ({timeout}s) waiting for node text={text!r} text_contains={text_contains!r} "
            f"desc={desc!r} desc_contains={desc_contains!r} class_contains={class_contains!r}"
        )

    def wait_absent(
        self,
        *,
        text: Optional[str] = None,
        text_contains: Optional[str] = None,
        desc: Optional[str] = None,
        focused_only: bool = True,
        timeout: float = 6.0,
    ) -> None:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if self.proc is not None and self.proc.poll() is not None:
                raise ApkSimError(
                    f"App exited unexpectedly (code {self.proc.returncode}) while waiting for "
                    f"node to disappear: text={text!r} desc={desc!r}"
                )
            try:
                match = self.find(
                    text=text,
                    text_contains=text_contains,
                    desc=desc,
                    focused_only=focused_only,
                )
                if match is None:
                    return
            except ApkSimError:
                pass
            time.sleep(0.05)
        raise ApkSimError(
            f"Timeout ({timeout}s) waiting for node to disappear: text={text!r} desc={desc!r}"
        )

    def wait_settled(self, timeout: float = 2.5, interval: float = 0.12) -> dict[str, Any]:
        """Wait until two consecutive focused-window snapshots are identical."""
        deadline = time.monotonic() + timeout
        prev: Optional[dict[str, Any]] = None
        while time.monotonic() < deadline:
            if self.proc is not None and self.proc.poll() is not None:
                raise ApkSimError(
                    f"App exited unexpectedly (code {self.proc.returncode}) while waiting for UI to settle"
                )
            try:
                cur = self.focused_window(self.dump_views())
            except ApkSimError:
                cur = None
            if cur is not None and cur == prev:
                return cur
            prev = cur
            time.sleep(interval)
        return prev or {}

    def tap(
        self,
        *,
        text: Optional[str] = None,
        text_contains: Optional[str] = None,
        desc: Optional[str] = None,
        desc_contains: Optional[str] = None,
        class_contains: Optional[str] = None,
        predicate: Optional[Callable[[dict[str, Any]], bool]] = None,
        focused_only: bool = True,
        timeout: float = 8.0,
    ) -> NodeMatch:
        match = self.wait_for(
            text=text,
            text_contains=text_contains,
            desc=desc,
            desc_contains=desc_contains,
            class_contains=class_contains,
            predicate=predicate,
            focused_only=focused_only,
            timeout=timeout,
        )
        # Wait until node bounds stop moving (e.g. ModalBottomSheet slide-in / fling settle).
        settle_deadline = time.monotonic() + 1.0
        prev_bounds = match.bounds
        while time.monotonic() < settle_deadline:
            time.sleep(0.05)
            cur = self.find(
                text=text,
                text_contains=text_contains,
                desc=desc,
                desc_contains=desc_contains,
                class_contains=class_contains,
                predicate=predicate,
                focused_only=focused_only,
            )
            if cur is None:
                break
            match = cur
            if cur.bounds == prev_bounds:
                break
            prev_bounds = cur.bounds
        x, y = match.center
        self.tap_xy(x, y)
        return match

    def scroll_to_and_tap(
        self,
        *,
        text: Optional[str] = None,
        text_contains: Optional[str] = None,
        desc: Optional[str] = None,
        desc_contains: Optional[str] = None,
        max_swipes: int = 8,
        min_y: int = 200,
        max_y: Optional[int] = None,
        direction: str = "down",
    ) -> NodeMatch:
        """Scroll a list/sheet smoothly until the target is inside [min_y, max_y] and settled, then tap."""
        disp = self.display()
        cx = disp.get("width", 1080) // 2
        disp_h = disp.get("height", 2400)
        y_hi = int(disp_h * 0.65)
        y_lo = int(disp_h * 0.31)
        effective_max_y = max_y if max_y is not None else int(disp_h * 0.85)

        for attempt in range(max_swipes + 1):
            self.wait_settled(timeout=1.5, interval=0.10)
            match = self.find(
                text=text,
                text_contains=text_contains,
                desc=desc,
                desc_contains=desc_contains,
                min_y=min_y,
                max_y=effective_max_y,
            )
            if match is not None:
                x, y = match.center
                self.tap_xy(x, y)
                return match
            if attempt < max_swipes:
                if direction == "down":
                    self.swipe(cx, y_hi, cx, y_lo, duration_ms=420)
                else:
                    self.swipe(cx, y_lo, cx, y_hi, duration_ms=420)
        raise ApkSimError(
            f"Could not scroll ({direction}) to node text={text!r} text_contains={text_contains!r} "
            f"desc={desc!r} within {max_swipes} swipes"
        )

    def set_slider_fraction(self, match: NodeMatch, fraction: float) -> None:
        """Tap a Compose Slider / SeekBar at a horizontal fraction in [0.05, 0.95]."""
        x1, y1, x2, y2 = match.bounds
        # Compose Slider has horizontal thumb padding (~10dp = ~26px at 420dpi).
        pad = max(24, int((x2 - x1) * 0.03))
        usable = max(1, (x2 - pad) - (x1 + pad))
        target_x = int(x1 + pad + usable * max(0.0, min(1.0, fraction)))
        target_y = (y1 + y2) // 2
        self.tap_xy(target_x, target_y)

    def find_parent_of(
        self,
        *,
        text: Optional[str] = None,
        desc: Optional[str] = None,
        focused_only: bool = True,
    ) -> Optional[dict[str, Any]]:
        views = self.dump_views()
        wins = views.get("windows", [])
        targets = [self.focused_window(views)] if focused_only else list(reversed(wins))

        def walk(node: dict[str, Any], parent: Optional[dict[str, Any]]) -> Optional[dict[str, Any]]:
            if not node.get("shown", True):
                return None
            if (text is not None or desc is not None) and (
                (text is None or node.get("text") == text)
                and (desc is None or node.get("desc") == desc)
            ):
                return parent
            for child in node.get("children", []):
                found = walk(child, node)
                if found is not None:
                    return found
            return None

        for win in targets:
            if win and "root" in win:
                found = walk(win["root"], None)
                if found is not None:
                    return found
        return None