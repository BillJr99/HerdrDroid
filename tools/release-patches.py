#!/usr/bin/env python3
"""2.3.10: build the smaller-update patches for one release, verify them, and write the metadata
asset the app reads.

For each of the previous N published releases, `zstd --patch-from=<source> <target>` makes a
whole-file patch. Every patch is then applied again and compared byte for byte with the target,
so a patch is only published when it reproduces the exact signed APK. The metadata carries the
patch sizes, hashes, the installed-source size and hash, the decoder window and the target hash,
which is the full APK's sha256.

Usage:
  release-patches.py VERSION --apk-dir DIR --out DIR [--previous N] [--zstd PATH]

VERSION is the release being published (for example 2.3.10). DIR holds release/HerdrDroid-*.apk.
Writes HerdrDroid-<version>-updates.json and HerdrDroid-<from>-to-<version>.zst into --out and
prints one summary line per patch plus a final READY or FAIL line.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

VALID = set("0123456789abcdef")


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def is_sha256(s):
    return isinstance(s, str) and len(s) == 64 and set(s) <= VALID


def frame_header(data):
    """Returns (window_size, content_size) from a zstd frame header, or raises ValueError."""
    if len(data) < 6 or data[:4] != b"\x28\xb5\x2f\xfd":
        raise ValueError("not a zstd frame")
    fhd = data[4]
    single = (fhd >> 5) & 1
    checksum = (fhd >> 2) & 1
    did_flag = fhd & 3
    pos = 5
    window = None
    if not single:
        if len(data) < pos + 1:
            raise ValueError("truncated window descriptor")
        wd = data[pos]
        pos += 1
        exponent = wd >> 3
        mantissa = wd & 7
        base = 1 << (10 + exponent)
        window = base + (base // 8) * mantissa
    did_sizes = {0: 0, 1: 1, 2: 2, 3: 4}
    pos += did_sizes[did_flag]
    fcs_flag = (fhd >> 6) & 3
    if single:
        sizes = {0: 1, 1: 2, 2: 4, 3: 8}
    else:
        sizes = {0: 0, 1: 2, 2: 4, 3: 8}
    n = sizes[fcs_flag]
    if len(data) < pos + n:
        raise ValueError("truncated frame content size")
    content = int.from_bytes(data[pos:pos + n], "little") if n else 0
    # A 2-byte Frame_Content_Size stores the size minus 256 (zstd format).
    if fcs_flag == 1:
        content += 256
    if single:
        window = content
    if window is None:
        raise ValueError("no window size")
    return window, content


def apply_patch(zstd, source, patch, out):
    subprocess.run(
        [zstd, "-q", "-f", "-d", f"--patch-from={source}", patch, "-o", out],
        check=True, capture_output=True,
    )


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("version")
    ap.add_argument("--apk-dir", required=True, type=Path)
    ap.add_argument("--out", required=True, type=Path)
    ap.add_argument("--previous", type=int, default=2)
    ap.add_argument("--zstd", default="zstd")
    a = ap.parse_args()

    target = a.apk_dir / f"HerdrDroid-{a.version}.apk"
    if not target.is_file():
        print(f"FAIL no {target}", flush=True)
        return 1
    apks = {}
    for p in a.apk_dir.glob("HerdrDroid-*.apk"):
        name = p.name[len("HerdrDroid-"):-len(".apk")]
        if name.count(".") == 2 and all(part.isdigit() for part in name.split(".")):
            apks[name] = p
    if a.version not in apks:
        print(f"FAIL {a.version} is not a release APK name", flush=True)
        return 1

    def key(v):
        return tuple(int(x) for x in v.split("."))

    previous = sorted((v for v in apks if key(v) < key(a.version)), key=key)[-a.previous:]
    if not previous:
        print(f"FAIL no earlier release APK in {a.apk_dir}", flush=True)
        return 1

    a.out.mkdir(parents=True, exist_ok=True)
    target_sha = sha256_file(target)
    target_size = target.stat().st_size
    patches = []
    for source_version in previous:
        source = apks[source_version]
        patch_path = a.out / f"HerdrDroid-{source_version}-to-{a.version}.zst"
        subprocess.run(
            [a.zstd, "-q", "-f", f"--patch-from={source}", target, "-o", str(patch_path)],
            check=True, capture_output=True,
        )
        window, content = frame_header(patch_path.read_bytes()[:64])
        if content not in (0, target_size):
            print(f"FAIL {patch_path.name}: frame content size {content} != {target_size}", flush=True)
            return 1
        rebuilt = a.out / f"rebuilt-{source_version}.apk"
        apply_patch(a.zstd, source, patch_path, rebuilt)
        if sha256_file(rebuilt) != target_sha or rebuilt.stat().st_size != target_size:
            print(f"FAIL {patch_path.name}: the rebuilt APK differs from {target.name}", flush=True)
            return 1
        rebuilt.unlink()
        patches.append({
            "from": source_version,
            "to": a.version,
            "name": patch_path.name,
            "url": f"https://github.com/BillJr99/HerdrDroid/releases/download/v{a.version}/{patch_path.name}",
            "size": patch_path.stat().st_size,
            "sha256": sha256_file(patch_path),
            "sourceSize": source.stat().st_size,
            "sourceSha256": sha256_file(source),
            "targetSize": target_size,
            "targetSha256": target_sha,
            "window": window,
        })
        print(f"patch {patch_path.name}: {patches[-1]['size']} bytes, source {source_version} "
              f"{patches[-1]['sourceSize']}, window {window}, sha256 {patches[-1]['sha256']}", flush=True)

    metadata = {
        "version": a.version,
        "apk": {"name": target.name, "size": target_size, "sha256": target_sha},
        "patches": patches,
    }
    meta_path = a.out / f"HerdrDroid-{a.version}-updates.json"
    meta_path.write_text(json.dumps(metadata, indent=2) + "\n")
    print(f"metadata {meta_path.name}: {len(patches)} patch(es), apk sha256 {target_sha}", flush=True)
    print("READY", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
