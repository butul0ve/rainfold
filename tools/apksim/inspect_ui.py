#!/usr/bin/env python3
"""Compact semantic UI snapshot and quick control CLI for AI agents over APKSim control.sock."""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from apksim_client import ApkSimSession


def format_snapshot(sim: ApkSimSession, all_windows: bool = False) -> str:
    views = sim.dump_views()
    disp = views.get("display", {})
    lines = [
        f"Display: {disp.get('width')}x{disp.get('height')} @{disp.get('densityDpi')}dpi rot={disp.get('rotation')}"
    ]
    wins = views.get("windows", [])
    targets = list(reversed(wins)) if all_windows else [sim.focused_window(views)]
    idx = 0
    for win in targets:
        if not win or "root" not in win:
            continue
        lines.append(
            f"Window: {win.get('title')} frame={win.get('frame')} focused={win.get('focused')}"
        )

        def walk(node: dict) -> None:
            nonlocal idx
            if not node.get("shown", True):
                return
            text = node.get("text")
            desc = node.get("desc")
            cls = (node.get("class") or "").split(".")[-1]
            clickable = node.get("clickable", False)
            checked = node.get("checked")
            selected = node.get("selected")
            enabled = node.get("enabled", True)
            if text or desc or cls in ("EditText", "SeekBar", "Switch"):
                idx += 1
                flags = []
                if clickable:
                    flags.append("clickable")
                if not enabled:
                    flags.append("disabled")
                if checked is True:
                    flags.append("checked")
                if selected is True:
                    flags.append("selected")
                label = f'text={text!r}' if text else ""
                if desc:
                    label = (label + " " if label else "") + f'desc={desc!r}'
                flag_s = f" [{','.join(flags)}]" if flags else ""
                lines.append(f"  #{idx:02d} ({cls}) {label}{flag_s} bounds={node.get('bounds')}")
            for child in node.get("children", []):
                walk(child)

        walk(win["root"])
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description="Compact APKSim UI inspector for AI agents.")
    parser.add_argument("instance", help="Running APKSim instance name")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_snap = sub.add_parser("snapshot", help="Print compact semantic UI tree")
    p_snap.add_argument("--all-windows", action="store_true")

    p_tap = sub.add_parser("tap", help="Tap element by exact text or contentDescription")
    p_tap.add_argument("--text", default=None)
    p_tap.add_argument("--desc", default=None)

    p_shot = sub.add_parser("screenshot", help="Save PNG screenshot")
    p_shot.add_argument("path", type=Path)

    p_text = sub.add_parser("text", help="Commit Unicode text via host IME")
    p_text.add_argument("value")

    sub.add_parser("back", help="Send BACK to focused window")

    p_ds = sub.add_parser("dumpsys", help="Query dumpsys service")
    p_ds.add_argument("service")

    p_log = sub.add_parser("logcat", help="Read recent in-process logcat lines")
    p_log.add_argument("-t", "--tail", type=int, default=60)

    args = parser.parse_args()
    sim = ApkSimSession(args.instance)

    if args.cmd == "snapshot":
        print(format_snapshot(sim, all_windows=args.all_windows))
    elif args.cmd == "tap":
        if args.text is None and args.desc is None:
            parser.error("tap requires --text and/or --desc")
        m = sim.tap(text=args.text, desc=args.desc)
        print(f"Tapped {m.center} bounds={m.bounds}")
    elif args.cmd == "screenshot":
        p = sim.screenshot(args.path)
        print(f"Saved {p} ({p.stat().st_size} bytes)")
    elif args.cmd == "text":
        sim.input_text(args.value)
        print(f"Committed text: {args.value!r}")
    elif args.cmd == "back":
        sim.back()
        print("Sent BACK")
    elif args.cmd == "dumpsys":
        print(sim.dumpsys(args.service))
    elif args.cmd == "logcat":
        print(sim.logcat(tail=args.tail))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())