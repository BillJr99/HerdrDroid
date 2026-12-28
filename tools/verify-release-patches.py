#!/usr/bin/env python3
"""2.3.10: independent post-publication check of a release's smaller-update assets.

Fetches the release's metadata asset and every patch from GitHub, checks each file's length and
sha256 against the metadata, checks the recorded source against the pinned source APK, rebuilds
each patch with the documented limits and compares the result byte for byte with the signed target
APK. This is the check that runs after the release body has been replaced: the metadata is an
asset, so a notes edit cannot change what is verified here.

Usage:
  verify-release-patches.py VERSION --target PATH [--source FROM=PATH]... [--workdir DIR] [--zstd PATH]

VERSION is the published release (for example 2.3.10). --target is the exact signed APK that was
published. Each --source pins a patch's "from" version to its signed APK. Prints one line per
check and a final VERIFIED or FAIL line; exits 0 only on VERIFIED.
"""
import argparse
import hashlib
import json
import importlib.util
from pathlib import Path
import subprocess
import sys
import urllib.request

REPO = "BillJr99/HerdrDroid"
MAX_PATCH_BYTES = 30 * 1024 * 1024
MAX_DECODER_WINDOW = 128 * 1024 * 1024
MAX_METADATA_BYTES = 1024 * 1024

_SPEC = importlib.util.spec_from_file_location(
    "release_patches", Path(__file__).resolve().with_name("release-patches.py"))
rp = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(rp)
validate_metadata = rp.validate_metadata
is_sha256 = rp.is_sha256


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def asset_name(name):
    """Returns name when it is a plain file name, or None when it could escape the work folder."""
    if not isinstance(name, str) or not name or name in (".", ".."):
        return None
    if "/" in name or "\\" in name:
        return None
    return name


def download(url, dest, max_bytes):
    req = urllib.request.Request(url, headers={"User-Agent": "HerdrDroid-update-verifier"})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            data = r.read(max_bytes + 1)
    except (OSError, ValueError) as error:
        raise SystemExit(f"FAIL {url}: {error}")
    if len(data) > max_bytes:
        raise SystemExit(f"FAIL {url} is larger than {max_bytes} bytes")
    dest.write_bytes(data)
    return len(data)


def run():
    ap = argparse.ArgumentParser()
    ap.add_argument("version")
    ap.add_argument("--target", required=True, type=Path)
    ap.add_argument("--source", action="append", default=[], metavar="FROM=PATH")
    ap.add_argument("--workdir", type=Path, default=Path("out/verify-patches"))
    ap.add_argument("--zstd", default="zstd")
    a = ap.parse_args()

    sources = {}
    for item in a.source:
        if "=" not in item:
            raise SystemExit(f"FAIL --source needs FROM=PATH: {item}")
        version, path = item.split("=", 1)
        sources[version] = Path(path)

    a.workdir.mkdir(parents=True, exist_ok=True)
    request = urllib.request.Request(
        f"https://api.github.com/repos/{REPO}/releases/tags/v{a.version}",
        headers={"User-Agent": "HerdrDroid-update-verifier"},
    )
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            release = json.load(response)
    except (OSError, ValueError) as error:
        print(f"FAIL the release could not be read: {error}")
        return 1
    if not isinstance(release, dict):
        print("FAIL the release is not an object")
        return 1
    assets = {}
    for asset in release.get("assets") or []:
        if isinstance(asset, dict) and isinstance(asset.get("name"), str):
            assets[asset["name"]] = asset
    metadata_name = f"HerdrDroid-{a.version}-updates.json"
    if asset_name(metadata_name) is None:
        print(f"FAIL the version is not a plain release name: {a.version}")
        return 1
    if metadata_name not in assets:
        print(f"FAIL the release has no {metadata_name} asset")
        return 1
    meta_path = a.workdir / metadata_name
    size = download(assets[metadata_name]["browser_download_url"], meta_path, MAX_METADATA_BYTES)
    if size != assets[metadata_name]["size"]:
        print(f"FAIL {metadata_name}: downloaded {size} bytes, the release lists {assets[metadata_name]['size']}")
        return 1
    try:
        metadata = json.loads(meta_path.read_text())
    except ValueError as error:
        print(f"FAIL {metadata_name} is not JSON: {error}")
        return 1
    try:
        patches = validate_metadata(metadata, expect_patches=None)
    except ValueError as error:
        print(f"FAIL {error}")
        return 1
    apk = metadata["apk"]
    print(f"metadata {metadata_name}: version {metadata['version']}, {len(patches)} patch(es), "
          f"apk sha256 {apk['sha256']}")

    target_sha = sha256_file(a.target)
    if target_sha != apk["sha256"] or a.target.stat().st_size != apk["size"]:
        print(f"FAIL the target APK is not the metadata's apk: {target_sha} vs {apk['sha256']}")
        return 1
    print(f"target {a.target.name}: {a.target.stat().st_size} bytes, sha256 {target_sha}")

    ok = True
    for patch in patches:
        name = asset_name(patch["name"])
        if name is None:
            print(f"FAIL {patch['name']} is not a plain file name")
            ok = False
            continue
        if name not in assets:
            print(f"FAIL the release has no {name} asset")
            ok = False
            continue
        if patch["size"] > MAX_PATCH_BYTES or patch["size"] > apk["size"]:
            print(f"FAIL {name}: size {patch['size']} is over a bound")
            ok = False
            continue
        if patch["window"] <= 0 or patch["window"] > MAX_DECODER_WINDOW:
            print(f"FAIL {name}: window {patch['window']} is over a bound")
            ok = False
            continue
        if patch["targetSize"] != apk["size"] or patch["targetSha256"] != apk["sha256"]:
            print(f"FAIL {name}: its target is not the published APK")
            ok = False
            continue
        patch_path = a.workdir / name
        size = download(assets[name]["browser_download_url"], patch_path, patch["size"])
        digest = sha256_file(patch_path)
        if size != patch["size"] or digest != patch["sha256"]:
            print(f"FAIL {name}: downloaded {size} bytes sha256 {digest}, metadata says "
                  f"{patch['size']} and {patch['sha256']}")
            ok = False
            continue
        source = sources.get(patch["from"])
        if source is None or not source.is_file():
            print(f"FAIL {name}: no pinned source APK for {patch['from']}")
            ok = False
            continue
        if source.stat().st_size != patch["sourceSize"] or sha256_file(source) != patch["sourceSha256"]:
            print(f"FAIL {name}: the pinned source {source} is not the recorded source "
                  f"({patch['sourceSize']} bytes, {patch['sourceSha256']})")
            ok = False
            continue
        rebuilt = a.workdir / f"rebuilt-{patch['from']}.apk"
        subprocess.run(
            [a.zstd, "-q", "-f", "-d", f"--patch-from={source}", str(patch_path), "-o", str(rebuilt)],
            check=True, capture_output=True,
        )
        rebuilt_sha = sha256_file(rebuilt)
        if rebuilt_sha != target_sha or rebuilt.stat().st_size != apk["size"]:
            print(f"FAIL {name}: the rebuilt APK is {rebuilt.stat().st_size} bytes sha256 {rebuilt_sha}")
            ok = False
            continue
        rebuilt.unlink()
        print(f"patch {name}: {size} bytes, source {patch['from']} reproduced {a.target.name} "
              f"byte for byte (window {patch['window']})")

    print("VERIFIED" if ok else "FAIL")
    return 0 if ok else 1


def main():
    try:
        return run()
    except SystemExit:
        raise
    except Exception as error:
        print(f"FAIL {error}")
        return 1


if __name__ == "__main__":
    sys.exit(main())
