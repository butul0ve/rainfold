#!/usr/bin/env python3
"""Single-command APKSim test runner for Rainfold with reports, screenshots, and logs."""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import signal
import subprocess
import sys
import time
import traceback
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path
from typing import Any

SCRIPT_DIR = Path(__file__).resolve().parent
REPO_ROOT = SCRIPT_DIR.parent.parent
sys.path.insert(0, str(SCRIPT_DIR))

from apksim_client import ApkSimError, resolve_android_cli
from scenarios import ALL_SCENARIOS, SMOKE_SCENARIOS, ScenarioContext

DEFAULT_APK = REPO_ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
DEFAULT_TEST_APK = (
    REPO_ROOT / "app" / "build" / "outputs" / "apk" / "androidTest" / "debug" / "app-debug-androidTest.apk"
)

COMPATIBLE_INSTRUMENTATION_TESTS = [
    ("com.rainfold.app.NightWindowUiTest#switchScenesAndEditTheRainLayer", []),
    ("com.rainfold.app.NightWindowUiTest#saveEditedMixAsCustomSceneAndSelectItAgain", []),
    ("com.rainfold.app.NightWindowUiTest#filterFavoritesAndRemoveTheLastFavorite", []),
    ("com.rainfold.app.NightWindowUiTest#sleepSettingsRestoreInIdle", []),
    ("com.rainfold.app.NightWindowUiTest#sleepDefaultsFixedTimeAndNightScreen", []),
    ("com.rainfold.app.PlaybackEmulatorTest#restoredScene", ["-e", "restorePhase", "prepare"]),
    ("com.rainfold.app.PlaybackEmulatorTest#restoredScene", ["-e", "restorePhase", "verify"]),
]


def detect_jdk21() -> str | None:
    env_home = os.environ.get("JAVA_HOME")
    if env_home and Path(env_home, "bin", "java").is_file():
        return env_home
    for candidate in (
        "/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home",
        "/usr/lib/jvm/temurin-21-jdk-amd64",
        "/usr/lib/jvm/java-21-openjdk-amd64",
    ):
        if Path(candidate, "bin", "java").is_file():
            return candidate
    return None


def build_apks(include_android_test: bool) -> float:
    tasks = [":app:assembleDebug"]
    if include_android_test:
        tasks.append(":app:assembleDebugAndroidTest")
    env = dict(os.environ)
    jdk = detect_jdk21()
    if jdk:
        env["JAVA_HOME"] = jdk
    t0 = time.monotonic()
    print(f"[build] Running ./gradlew {' '.join(tasks)}")
    res = subprocess.run(["./gradlew", *tasks], cwd=REPO_ROOT, env=env)
    if res.returncode != 0:
        raise RuntimeError(f"Gradle build failed with exit code {res.returncode}")
    elapsed = time.monotonic() - t0
    print(f"[build] Succeeded in {elapsed:.2f}s")
    return elapsed


def run_instrumentation_subset(android_cli: str, apk: Path, test_apk: Path, out_dir: Path) -> list[dict[str, Any]]:
    env = {**os.environ, "ANDROID_CLI_APKSIM": "1"}
    inst = f"rf-instr-{os.getpid()}"
    log_dir = out_dir / "logs" / "instrumentation"
    log_dir.mkdir(parents=True, exist_ok=True)
    try:
        subprocess.run(
            [android_cli, "--no-metrics", "apksim", "--", "reset", inst],
            env=env,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            timeout=20.0,
        )
        for pkg_apk in (apk, test_apk):
            r = subprocess.run(
                [android_cli, "--no-metrics", "apksim", "--", "install", "--instance", inst, str(pkg_apk)],
                env=env,
                capture_output=True,
                text=True,
                timeout=60.0,
            )
            if r.returncode != 0:
                raise ApkSimError(f"Failed to install {pkg_apk}: {r.stdout}\n{r.stderr}")
    except (ApkSimError, subprocess.TimeoutExpired, OSError) as exc:
        err = f"{type(exc).__name__}: {exc}"
        print(f"  [FAIL] instrumentation:setup ({err.splitlines()[0]})")
        return [
            {
                "name": "instrumentation:setup",
                "status": "failed",
                "duration_sec": 0.0,
                "error": err,
                "notes": [],
                "metrics": {},
            }
        ]

    results: list[dict[str, Any]] = []
    for idx, (selector, extra_args) in enumerate(COMPATIBLE_INSTRUMENTATION_TESTS, start=1):
        label = selector.split("#")[-1]
        if extra_args:
            label = f"{label}_{extra_args[-1]}"
        t0 = time.monotonic()
        cmd = [
            android_cli,
            "--no-metrics",
            "apksim",
            "--",
            "am",
            "--instance",
            inst,
            "instrument",
            "-w",
            "-r",
            "--timeout",
            "30",
            *extra_args,
            "-e",
            "class",
            selector,
            "com.rainfold.app.test/androidx.test.runner.AndroidJUnitRunner",
        ]
        try:
            res = subprocess.run(cmd, env=env, capture_output=True, text=True, timeout=60.0)
            elapsed = time.monotonic() - t0
            combined = res.stdout + "\n" + res.stderr
            (log_dir / f"{idx:02d}_{label}.log").write_text(combined, encoding="utf-8")
            passed = res.returncode == 0 and any(line.strip() == "OK (1 test)" for line in combined.splitlines())
            err_text = None if passed else combined[-1000:]
        except subprocess.TimeoutExpired as exc:
            elapsed = time.monotonic() - t0
            err_text = f"TimeoutExpired after 60s running {selector}: {exc}"
            (log_dir / f"{idx:02d}_{label}.log").write_text(err_text, encoding="utf-8")
            passed = False
        results.append(
            {
                "name": f"instrumentation:{label}",
                "status": "passed" if passed else "failed",
                "duration_sec": round(elapsed, 3),
                "error": err_text,
                "notes": [],
                "metrics": {},
            }
        )
        icon = "PASS" if passed else "FAIL"
        print(f"  [{icon}] instrumentation:{label} ({elapsed:.2f}s)")
    return results


def write_junit_xml(results: list[dict[str, Any]], path: Path) -> None:
    failures = sum(1 for r in results if r["status"] != "passed")
    total_time = sum(r["duration_sec"] for r in results)
    suite = ET.Element(
        "testsuite",
        {
            "name": "rainfold-apksim-smoke",
            "tests": str(len(results)),
            "failures": str(failures),
            "errors": "0",
            "time": f"{total_time:.3f}",
        },
    )
    for r in results:
        tc = ET.SubElement(
            suite,
            "testcase",
            {
                "classname": "com.rainfold.apksim",
                "name": r["name"],
                "time": f"{r['duration_sec']:.3f}",
            },
        )
        if r["status"] != "passed":
            fail = ET.SubElement(tc, "failure", {"message": str(r.get("error") or "failed")[:200]})
            fail.text = str(r.get("error") or "")
    ET.ElementTree(suite).write(path, encoding="utf-8", xml_declaration=True)


def write_markdown_summary(report: dict[str, Any], path: Path) -> None:
    lines = [
        "# Rainfold APKSim Smoke Report",
        "",
        f"- Timestamp: `{report['timestamp']}`",
        f"- APK: `{report['apk']}`",
        f"- APKSim: `{report['apksim_version']}`",
        f"- Passed: **{report['passed']} / {report['total']}** ({report['pass_rate_pct']}%)",
        f"- Total duration: **{report['total_duration_sec']}s**",
        "",
        "| Case | Status | Duration (s) | Notes |",
        "| --- | --- | ---: | --- |",
    ]
    for r in report["results"]:
        note = "; ".join(r.get("notes") or [])
        if r["status"] != "passed" and r.get("error"):
            non_empty = [line.strip() for line in str(r["error"]).splitlines() if line.strip()]
            note = (non_empty[0] if non_empty else "failed")[:140]
        note = note.replace("|", "\\|")
        lines.append(f"| `{r['name']}` | {r['status']} | {r['duration_sec']:.2f} | {note} |")
    path.write_text("\n".join(lines), encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description="Run Rainfold automated UI tests on Google APKSim.")
    parser.add_argument("--apk", type=Path, default=DEFAULT_APK, help="Path to app-debug.apk")
    parser.add_argument("--test-apk", type=Path, default=DEFAULT_TEST_APK, help="Path to androidTest APK")
    parser.add_argument("--build", action="store_true", help="Build debug APK(s) with Gradle before running")
    parser.add_argument(
        "--scenario",
        action="append",
        choices=sorted(ALL_SCENARIOS.keys()),
        help="Run one or more specific scenarios (repeatable). Defaults to full smoke suite.",
    )
    parser.add_argument("--include-extra", action="store_true", help="Include permissions & ANR diagnostic scenarios")
    parser.add_argument("--instrumentation", action="store_true", help="Also run compatible Compose instrumentation tests")
    parser.add_argument("--runs", type=int, default=1, help="Number of repeated runs for stability testing")
    parser.add_argument("--workers", type=int, default=1, help="Parallel APKSim instances per run (default: 1)")
    parser.add_argument("--audio", choices=["null", "auto", "host"], default="null", help="APKSim audio backend")
    parser.add_argument("--window", action="store_true", help="Show host window instead of headless mode")
    parser.add_argument("--android-cli", default=None, help="Explicit path to android CLI binary")
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=None,
        help="Directory for report.json, junit.xml, screenshots, and logs",
    )
    parser.add_argument("--list", action="store_true", help="List available scenarios and exit")
    args = parser.parse_args()

    if args.list:
        print("Default smoke scenarios:")
        for name in SMOKE_SCENARIOS:
            print(f"  - {name}: {SMOKE_SCENARIOS[name].__doc__.splitlines()[0]}")
        print("Extra diagnostic scenarios:")
        for name in ALL_SCENARIOS:
            if name not in SMOKE_SCENARIOS:
                print(f"  - {name}: {ALL_SCENARIOS[name].__doc__.splitlines()[0]}")
        return 0

    if args.runs < 1:
        print("[error] --runs must be >= 1", file=sys.stderr)
        return 2
    if args.workers < 1:
        print("[error] --workers must be >= 1", file=sys.stderr)
        return 2

    try:
        android_cli = resolve_android_cli(args.android_cli)
    except ApkSimError as exc:
        print(f"[error] {exc}", file=sys.stderr)
        return 2

    try:
        ver_res = subprocess.run(
            [android_cli, "--no-metrics", "apksim", "--", "version"],
            env={**os.environ, "ANDROID_CLI_APKSIM": "1"},
            capture_output=True,
            text=True,
            timeout=15.0,
        )
    except subprocess.TimeoutExpired:
        print("[error] Timed out querying APKSim version", file=sys.stderr)
        return 2
    if ver_res.returncode != 0:
        print(f"[error] APKSim unavailable: {ver_res.stderr.strip()}", file=sys.stderr)
        return 2
    apksim_version = ver_res.stdout.strip()

    if args.build:
        try:
            build_apks(include_android_test=args.instrumentation)
        except Exception as exc:
            print(f"[error] {exc}", file=sys.stderr)
            return 2

    if not args.apk.is_file():
        print(f"[error] APK not found: {args.apk}. Pass --build or build :app:assembleDebug.", file=sys.stderr)
        return 2

    if args.instrumentation and not args.test_apk.is_file():
        print(f"[error] androidTest APK not found: {args.test_apk}. Pass --build.", file=sys.stderr)
        return 2

    selected = list(args.scenario) if args.scenario else list(SMOKE_SCENARIOS.keys())
    if args.include_extra and not args.scenario:
        selected = list(ALL_SCENARIOS.keys())

    timestamp = dt.datetime.now().strftime("%Y%m%d-%H%M%S")
    out_dir = args.output_dir or (REPO_ROOT / "build" / "apksim-reports" / timestamp)
    out_dir.mkdir(parents=True, exist_ok=True)

    # Convert SIGTERM into KeyboardInterrupt so finally blocks clean up running APKSim sessions.
    def _handle_sigterm(_signum: int, _frame: Any) -> None:
        raise KeyboardInterrupt("Received SIGTERM")

    signal.signal(signal.SIGTERM, _handle_sigterm)

    all_results: list[dict[str, Any]] = []
    suite_start = time.monotonic()
    runner_pid = os.getpid()
    print(f"[apksim] {apksim_version}")
    print(f"[apksim] APK: {args.apk}")
    print(f"[apksim] Output: {out_dir}")
    print(f"[apksim] Scenarios ({len(selected)} x {args.runs} run(s)): {', '.join(selected)}")

    def execute_one(run_idx: int, run_dir: Path, slot_idx: int, name: str) -> dict[str, Any]:
        fn = ALL_SCENARIOS[name]
        ctx = ScenarioContext(
            apk_path=str(args.apk.resolve()),
            artifacts_dir=run_dir,
            android_cli=android_cli,
            instance_prefix=f"rf-p{runner_pid}-r{run_idx}-i{slot_idx}",
            audio=args.audio,
            headless=not args.window,
        )
        t0 = time.monotonic()
        status = "passed"
        error_msg = None
        try:
            fn(ctx)
        except Exception as exc:
            status = "failed"
            error_msg = f"{type(exc).__name__}: {exc}\n{traceback.format_exc()}"
        elapsed = time.monotonic() - t0
        case_name = name if args.runs == 1 else f"run{run_idx:02d}:{name}"
        return {
            "name": case_name,
            "scenario": name,
            "slot": slot_idx,
            "run": run_idx,
            "status": status,
            "duration_sec": round(elapsed, 3),
            "error": error_msg,
            "notes": ctx.notes,
            "metrics": ctx.metrics,
        }

    for run_idx in range(1, args.runs + 1):
        if args.runs > 1:
            print(f"\n--- Run {run_idx}/{args.runs} ---")
        run_dir = out_dir if args.runs == 1 else (out_dir / f"run-{run_idx:02d}")
        if args.workers > 1 and len(selected) > 1:
            with ThreadPoolExecutor(max_workers=args.workers) as pool:
                futures = [
                    pool.submit(execute_one, run_idx, run_dir, slot_idx, name)
                    for slot_idx, name in enumerate(selected)
                ]
                run_results = [f.result() for f in as_completed(futures)]
            run_results.sort(key=lambda r: r["slot"])
        else:
            run_results = [
                execute_one(run_idx, run_dir, slot_idx, name) for slot_idx, name in enumerate(selected)
            ]

        for r in run_results:
            all_results.append(r)
            icon = "PASS" if r["status"] == "passed" else "FAIL"
            print(f"  [{icon}] {r['name']} ({r['duration_sec']:.2f}s)")
            if r["error"]:
                print(f"         {r['error'].splitlines()[0]}")

    if args.instrumentation:
        print("\n--- Instrumentation subset (am instrument) ---")
        all_results.extend(run_instrumentation_subset(android_cli, args.apk, args.test_apk, out_dir))

    total_sec = round(time.monotonic() - suite_start, 3)
    passed = sum(1 for r in all_results if r["status"] == "passed")
    total = len(all_results)
    pass_rate = round(100.0 * passed / total, 2) if total else 0.0

    report = {
        "timestamp": timestamp,
        "apk": str(args.apk.resolve()),
        "apksim_version": apksim_version,
        "total": total,
        "passed": passed,
        "failed": total - passed,
        "pass_rate_pct": pass_rate,
        "total_duration_sec": total_sec,
        "results": all_results,
    }
    (out_dir / "report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
    write_junit_xml(all_results, out_dir / "junit.xml")
    write_markdown_summary(report, out_dir / "summary.md")

    print(f"\n[summary] {passed}/{total} passed ({pass_rate}%) in {total_sec:.2f}s -> {out_dir / 'summary.md'}")
    return 0 if passed == total else 1


if __name__ == "__main__":
    raise SystemExit(main())