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

REQUIRED_PATCH_KEYS = (
    "from", "to", "name", "url", "size", "sha256", "sourceSize", "sourceSha256",
    "targetSize", "targetSha256", "window",
)


def validate_metadata(metadata, expect_patches=None):
    """Reject an incomplete, empty or duplicate patch set before anything is published.

    Every field the app and the verifier read must be present and well formed, the patches must
    name distinct source versions and files, and each recorded target must be the APK being
    released. Raises ValueError with the reason; returns the patch list when the set is complete.
    """
    if not isinstance(metadata, dict):
        raise ValueError("metadata is not an object")
    version = metadata.get("version")
    if not isinstance(version, str) or not version:
        raise ValueError("metadata.version is missing")
    apk = metadata.get("apk")
    if not isinstance(apk, dict):
        raise ValueError("metadata.apk is missing")
    if apk.get("name") != f"HerdrDroid-{version}.apk":
        raise ValueError(f"metadata.apk.name does not match version {version}")
    if not isinstance(apk.get("size"), int) or apk["size"] <= 0:
        raise ValueError("metadata.apk.size is missing or not positive")
    if not is_sha256(apk.get("sha256")):
        raise ValueError("metadata.apk.sha256 is missing or not a sha256")
    patches = metadata.get("patches")
    if not isinstance(patches, list) or not patches:
        raise ValueError("metadata.patches is empty or missing")
    if expect_patches is not None and len(patches) != expect_patches:
        raise ValueError(f"metadata.patches has {len(patches)} patch(es), expected {expect_patches}")
    seen_from = set()
    seen_name = set()
    for i, p in enumerate(patches):
        if not isinstance(p, dict):
            raise ValueError(f"patch[{i}] is not an object")
        missing = [k for k in REQUIRED_PATCH_KEYS if k not in p]
        if missing:
            raise ValueError(f"patch[{i}] is missing {', '.join(missing)}")
        if p["from"] == version or p["to"] != version:
            raise ValueError(f"patch[{i}] does not target {version}")
        if not isinstance(p["from"], str) or not p["from"]:
            raise ValueError(f"patch[{i}].from is missing")
        if p["from"] in seen_from:
            raise ValueError(f"duplicate patch source {p['from']}")
        seen_from.add(p["from"])
        if not isinstance(p["name"], str) or not p["name"]:
            raise ValueError(f"patch[{i}].name is missing")
        if p["name"] in seen_name:
            raise ValueError(f"duplicate patch name {p['name']}")
        seen_name.add(p["name"])
        if p["name"] != f"HerdrDroid-{p['from']}-to-{version}.zst":
            raise ValueError(f"patch[{i}].name does not match its from/to")
        if not str(p["url"]).startswith("https://github.com/BillJr99/HerdrDroid/releases/download/"):
            raise ValueError(f"patch[{i}].url is not a release download")
        for key in ("size", "sourceSize", "targetSize"):
            if not isinstance(p[key], int) or p[key] < 0:
                raise ValueError(f"patch[{i}].{key} is missing or negative")
        for key in ("sha256", "sourceSha256", "targetSha256"):
            if not is_sha256(p[key]):
                raise ValueError(f"patch[{i}].{key} is not a sha256")
        if not isinstance(p["window"], int) or p["window"] <= 0:
            raise ValueError(f"patch[{i}].window is missing or not positive")
        if p["targetSize"] != apk["size"] or p["targetSha256"] != apk["sha256"]:
            raise ValueError(f"patch[{i}] does not record the APK being released")
    return patches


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
    ap.add_argument("--expect", type=int, default=None,
                    help="require exactly this many patches (a new release must be complete)")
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
    try:
        validate_metadata(metadata, expect_patches=a.expect)
    except ValueError as error:
        print(f"FAIL {error}", flush=True)
        return 1
    meta_path = a.out / f"HerdrDroid-{a.version}-updates.json"
    meta_path.write_text(json.dumps(metadata, indent=2) + "\n")
    print(f"metadata {meta_path.name}: {len(patches)} patch(es), apk sha256 {target_sha}", flush=True)
    print("READY", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
