"""Freeze a built app APK and its input sources for native Perfetto A/B recording."""
import argparse
import hashlib
import json
import shutil
import zipfile
from pathlib import Path

project = Path(__file__).resolve().parents[1]
p = argparse.ArgumentParser(description=__doc__)
p.add_argument("variant", choices=["baseline", "optimized"])
p.add_argument("destination", type=Path)
p.add_argument("--experiment", choices=["images", "compose-layout"], default="images",
               help="The baseline for compose-layout already contains the measured image optimization")
p.add_argument("--baseline-app", "--app-from", dest="app_from", type=Path,
               help="Reuse a frozen APK with its actual measured sources, including the original baseline")
args = p.parse_args()
sha = lambda f: hashlib.sha256(f.read_bytes()).hexdigest()
source_zip = None
if args.app_from:
    old = json.loads((args.app_from / "artifacts.json").read_text(encoding="utf-8"))
    apk = args.app_from / "app-benchmark.apk"
    if old["variant"] != args.variant or sha(apk) != old["apk_sha256"][apk.name]:
        raise ValueError("Wrong or changed source APK")
    # Keep the complete historical source snapshot, including any build-only modules
    # referenced by its settings.gradle.kts, so an archived build remains restorable.
    sources = old["source_sha256"]
    source_zip = zipfile.ZipFile(args.app_from / "measured-sources.zip")
else:
    text = (project / "app/src/main/java/com/zhilu/space/ui/home/HomeScreen.kt").read_text(encoding="utf-8")
    if args.experiment == "images" and ("Image(painterResource(R.drawable.illustration_reading)" in text) != (args.variant == "baseline"):
        raise ValueError("Source does not match claimed variant; use the frozen baseline instead")
    if args.experiment == "compose-layout" and "traceHomeCardLayout()" not in text:
        raise ValueError("Both Compose variants must contain the same card measurement tracing")
    sources = {}
    for folder in ["app/src/main", "app/src/benchmark"]:
        for f in (project / folder).rglob("*"):
            if f.is_file(): sources[f.relative_to(project).as_posix()] = sha(f)
    for name in ["app/build.gradle.kts", "build.gradle.kts", "settings.gradle.kts", "gradle/libs.versions.toml"]:
        sources[name] = sha(project / name)
    apk = project / "app/build/outputs/apk/benchmark/app-benchmark.apk"
args.destination.mkdir(parents=True, exist_ok=False)
shutil.copy2(apk, args.destination / "app-benchmark.apk")
manifest = {"variant": args.variant, "experiment": args.experiment, "source_sha256": sources, "apk_sha256": {"app-benchmark.apk": sha(apk)}}
with zipfile.ZipFile(args.destination / "measured-sources.zip", "w", zipfile.ZIP_DEFLATED) as z:
    for name in sources:
        if source_zip: z.writestr(name, source_zip.read(name))
        else: z.write(project / name, name)
if source_zip: source_zip.close()
(args.destination / "artifacts.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
print(args.destination)
