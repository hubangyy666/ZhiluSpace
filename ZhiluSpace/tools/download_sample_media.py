"""Download MIT OCW sample MP4 files using the bundled attribution manifest.

Run from any directory. Defaults to lecture 1; --all downloads all eight.
The media remains subject to CC BY-NC-SA 4.0; see THIRD_PARTY_NOTICES.md.
"""
import argparse
import hashlib
import json
from pathlib import Path
from urllib.request import Request, urlopen

PROJECT = Path(__file__).resolve().parents[1]
MANIFEST = PROJECT / "app/src/main/assets/courses/mit_6_006_s20/attribution.json"


def sha1(path):
    digest = hashlib.sha1()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def download(item, directory):
    target = directory / item["filename"]
    expected = item["source_sha1"]
    if target.exists():
        if sha1(target) == expected:
            print(f"Already verified: {target.name}", flush=True)
            return
        raise ValueError(f"Existing file has a different SHA-1; move it aside first: {target}")
    temporary = target.with_suffix(".mp4.part")
    print(f"Downloading: {target.name}", flush=True)
    request = Request(item["download_url"], headers={"User-Agent": "ZhiluSpace-sample-downloader/1.0"})
    with urlopen(request, timeout=30) as response, temporary.open("wb") as output:
        count = 0
        for chunk in iter(lambda: response.read(1024 * 1024), b""):
            output.write(chunk)
            count += 1
            if count % 16 == 0:
                print(f"  {count} MiB", flush=True)
    if sha1(temporary) != expected:
        raise ValueError(f"Download SHA-1 mismatch; retry the command: {temporary}")
    temporary.replace(target)
    print(f"Verified: {target}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    selection = parser.add_mutually_exclusive_group()
    selection.add_argument("--lecture", type=int, choices=range(1, 9))
    selection.add_argument("--all", action="store_true")
    parser.add_argument("--directory", type=Path, default=PROJECT.parent / "media")
    parser.add_argument("--list", action="store_true", help="Print filenames and source URLs without downloading")
    args = parser.parse_args()
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8-sig"))
    videos = [item for item in manifest["files"] if item["filename"].endswith(".mp4")]
    selected = videos if args.all or args.list else [videos[(args.lecture or 1) - 1]]
    print(f"{manifest['course']} — {manifest['license']}\n{manifest['license_url']}")
    if args.list:
        for item in selected:
            print(f"{item['filename']}\n  {item['download_url']}")
        return
    args.directory.mkdir(parents=True, exist_ok=True)
    for item in selected:
        download(item, args.directory)


if __name__ == "__main__":
    main()
