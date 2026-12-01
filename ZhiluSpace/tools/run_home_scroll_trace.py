"""Fixed ADB gestures + system Perfetto; no background instrumentation app required."""
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import time
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
TARGET = "com.zhilu.space.benchmark"
CONFIG = '''buffers { size_kb: 65536 fill_policy: DISCARD }
duration_ms: 30000
data_sources { config { name: "linux.ftrace" ftrace_config {
  ftrace_events: "sched/sched_switch"
  ftrace_events: "sched/sched_waking"
  atrace_categories: "gfx"
  atrace_categories: "view"
  atrace_categories: "input"
  atrace_apps: "com.zhilu.space.benchmark"
  buffer_size_kb: 2048
  drain_period_ms: 100
} } }
data_sources { config { name: "linux.process_stats" process_stats_config { scan_all_processes_on_start: true } } }
data_sources { config { name: "android.surfaceflinger.frametimeline" } }
data_sources { config { name: "android.packages_list" } }
'''


def sha(path): return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--serial", required=True)
    p.add_argument("--adb", help="adb executable; defaults to Android SDK environment variables or PATH")
    p.add_argument("--output-root", type=Path, default=ROOT / "benchmark-results/home-scroll")
    p.add_argument("--variant", choices=["baseline", "optimized"], required=True)
    p.add_argument("--artifacts", type=Path, required=True)
    p.add_argument("--run-id", required=True)
    p.add_argument("--iterations", type=int, default=3)
    p.add_argument("--allow-emulator", action="store_true")
    p.add_argument("--compose-tracing", action="store_true", help="Enable benchmark-only composition SDK tracing")
    args = p.parse_args()
    adb_executable = args.adb
    if not adb_executable:
        for name in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
            sdk = os.environ.get(name)
            if sdk:
                candidate = Path(sdk) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
                if candidate.is_file():
                    adb_executable = str(candidate)
                    break
    adb_executable = adb_executable or shutil.which("adb")
    if not adb_executable:
        p.error("adb not found; set ANDROID_HOME, add adb to PATH, or pass --adb")
    config = CONFIG
    if args.compose_tracing:
        config += 'data_sources { config { name: "track_event" } }\n'
    if not re.fullmatch(r"[a-zA-Z0-9_-]+", args.run_id) or not 1 <= args.iterations <= 10: p.error("Bad arguments")
    dest = args.output_root / args.run_id
    dest.mkdir(parents=True, exist_ok=False)
    raw = dest / "raw"; raw.mkdir()
    artifact = json.loads((args.artifacts / "artifacts.json").read_text(encoding="utf-8"))
    if artifact["variant"] != args.variant: raise ValueError("Wrong APK variant")
    meta = {"protocol": 2, "variant": args.variant, "serial": args.serial, "iterations": args.iterations,
            "run_id": args.run_id, "status": "running", "controller_sha256": sha(Path(__file__)),
            "started_utc": datetime.now(timezone.utc).isoformat(), "artifacts": artifact,
            "compilation": "cmd package compile -m speed -f (Full AOT)",
            "journey": "fresh process; warmup 1 round trip outside trace; 3 measured trips; 3 swipes per direction, 600ms + 100ms settling each; top/bottom checked outside trace"}
    def save(): (dest / "metadata.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
    def adb(*argv, cwd=None, timeout=60, stdin=None):
        r = subprocess.run([adb_executable, "-s", args.serial, *argv], cwd=cwd, capture_output=True,
                           text=True, encoding="utf-8", errors="replace", timeout=timeout, input=stdin)
        if r.returncode: raise RuntimeError(f"adb {argv}: {r.stdout}\n{r.stderr}")
        return r.stdout
    def snapshot(label):
        for service in ["battery", "thermalservice", "display"]:
            (dest / f"{label}-{service}.txt").write_text(adb("shell", "dumpsys", service), encoding="utf-8")
    def check_focus():
        s = adb("shell", "dumpsys", "window")
        lines = [l for l in s.splitlines() if "mCurrentFocus=" in l]
        if not any(f"{TARGET}/com.zhilu.space.MainActivity" in l for l in lines):
            raise RuntimeError(f"Home lost focus: {lines}")
        return lines
    def hierarchy(name):
        remote = f"/data/local/tmp/{args.run_id}-ui.xml"
        adb("shell", "uiautomator", "dump", remote)
        # Windows adb pull is unreliable with absolute Chinese destinations. Use an ASCII basename + cwd.
        adb("pull", remote, name, cwd=dest)
        return ET.parse(dest / name).getroot()
    def has_text(tree, value): return any(value in n.attrib.get("text", "") for n in tree.iter())
    save()
    try:
        emu = args.serial.startswith("emulator-") or adb("shell", "getprop", "ro.kernel.qemu").strip() == "1"
        if emu and not args.allow_emulator: raise ValueError("Emulator requires explicit opt-in")
        meta["environment"] = "emulator" if emu else "physical_device"
        for k, prop in [("model", "ro.product.model"), ("fingerprint", "ro.build.fingerprint")]:
            meta[k] = adb("shell", "getprop", prop).strip()
        meta["sdk"] = int(adb("shell", "getprop", "ro.build.version.sdk").strip())
        if meta["sdk"] < 31: raise ValueError("FrameTimeline requires API31+")
        apk = args.artifacts / "app-benchmark.apk"
        if sha(apk) != artifact["apk_sha256"][apk.name]: raise ValueError("Frozen APK changed")
        probe = subprocess.run([adb_executable, "-s", args.serial, "shell", "pm", "path", TARGET], capture_output=True, text=True, encoding="utf-8", errors="replace")
        installed = probe.stdout.strip().removeprefix("package:")
        matches = bool(re.fullmatch(r"/data/app/[A-Za-z0-9_~=/+.-]+\.apk", installed)) and adb("shell", "sha256sum", installed).split()[0] == sha(apk)
        if not matches:
            r = adb("install", "-r", "-t", apk.name, cwd=args.artifacts, timeout=180)
            (dest / "install.txt").write_text(r, encoding="utf-8")
            if "Success" not in r: raise RuntimeError(r)
        installed = adb("shell", "pm", "path", TARGET).strip().removeprefix("package:")
        actual = adb("shell", "sha256sum", installed).split()[0]
        if actual != sha(apk): raise ValueError("Installed APK mismatch")
        meta["installed_sha256"] = {TARGET: actual}
        compilation = adb("shell", "cmd", "package", "compile", "-m", "speed", "-f", TARGET, timeout=180)
        (dest / "compilation.txt").write_text(compilation, encoding="utf-8")
        if "Success" not in compilation: raise RuntimeError(compilation)
        (dest / "config.pbtxt").write_text(config, encoding="utf-8")
        meta["compose_tracing"] = args.compose_tracing
        meta["config_sha256"] = sha(dest / "config.pbtxt")
        snapshot("before"); save()
        for iteration in range(1, args.iterations + 1):
            print(f"{args.variant}: preparing iteration {iteration}/{args.iterations}", flush=True)
            adb("shell", "am", "force-stop", TARGET)
            adb("shell", "am", "start", "-W", "-n", f"{TARGET}/com.zhilu.space.MainActivity")
            time.sleep(1)
            tree = hierarchy(f"iter{iteration}-start.xml")
            feed = next((n for n in tree.iter() if n.attrib.get("resource-id", "").endswith("home_feed")), None)
            if feed is None or not has_text(tree, "MIT 开放课程"): raise RuntimeError("Home list/data not ready")
            vals = [int(v) for v in re.findall(r"\d+", feed.attrib["bounds"])]
            left, top, right, bottom = vals
            x = (left + right) // 2; high = top + (bottom - top) // 6; low = bottom - (bottom - top) // 6
            up = f"input touchscreen swipe {x} {low} {x} {high} 600\nsleep 0.1\n"
            down = f"input touchscreen swipe {x} {high} {x} {low} 600\nsleep 0.1\n"
            meta.setdefault("bounds", []).append(vals)
            # Warm all visible resources; verify both ends before the actual recording.
            for direction, script in [("bottom", up * 3), ("top", down * 3)]:
                (dest / "warm.sh").write_text("set -e\n" + script, encoding="ascii", newline="\n")
                remote_warm = f"/data/local/tmp/{args.run_id}-warm.sh"
                adb("push", "warm.sh", remote_warm, cwd=dest)
                adb("shell", "sh", remote_warm)
                t = hierarchy(f"iter{iteration}-warm-{direction}.xml")
                text = "慢慢积累，每一步都算数。" if direction == "bottom" else "留一点时间，给成长"
                if not has_text(t, text): raise RuntimeError(f"Warmup did not reach {direction}")
            check_focus()
            if args.compose_tracing:
                enable = adb("shell", "am", "broadcast", "-a", "androidx.tracing.perfetto.action.ENABLE_TRACING",
                             f"{TARGET}/androidx.tracing.perfetto.TracingReceiver")
                (dest / f"iter{iteration}-compose-enable.txt").write_text(enable, encoding="utf-8")
                if 'result=1' not in enable and 'result=2' not in enable:
                    raise RuntimeError(f"Compose tracing failed: {enable}")
            script = "set -e\n" + (up * 3 + down * 3) * 3
            (dest / "measured.sh").write_text(script, encoding="ascii", newline="\n")
            remote_gestures = f"/data/local/tmp/{args.run_id}-measured.sh"
            adb("push", "measured.sh", remote_gestures, cwd=dest)
            meta["gesture_sha256"] = sha(dest / "measured.sh")
            remote_trace = f"/data/misc/perfetto-traces/{args.run_id}-{iteration}.perfetto-trace"
            start = adb("shell", "perfetto", "--txt", "-c", "-", "-o", remote_trace, "--background-wait", stdin=config)
            (dest / f"iter{iteration}-perfetto-start.txt").write_text(start, encoding="utf-8")
            pid = re.search(r"(?m)^\s*(\d+)\s*$", start)
            if not pid: raise RuntimeError(f"No Perfetto PID: {start}")
            pid = pid.group(1)
            try:
                print(f"{args.variant}: recording fixed gestures, iteration {iteration}", flush=True)
                adb("shell", "sh", remote_gestures, timeout=60)
                time.sleep(0.5)
            finally:
                adb("shell", "kill", "-TERM", pid)
            time.sleep(1)
            filename = f"iter{iteration}.perfetto-trace"
            adb("pull", remote_trace, filename, cwd=raw, timeout=90)
            if (raw / filename).stat().st_size < 10000: raise RuntimeError("Empty trace")
            check_focus()
            end = hierarchy(f"iter{iteration}-end.xml")
            if not has_text(end, "留一点时间，给成长"): raise RuntimeError("Measured journey did not return to top")
            meta["completed_iterations"] = iteration; save()
        snapshot("after")
        meta["raw_sha256"] = {p.name: sha(p) for p in raw.iterdir() if p.is_file()}
        meta["status"] = "complete"
        print(f"Saved {args.run_id}", flush=True)
    except Exception as e:
        meta["status"] = "failed"; meta["error"] = str(e)
        raise
    finally:
        meta["finished_utc"] = datetime.now(timezone.utc).isoformat(); save()


if __name__ == "__main__": main()
