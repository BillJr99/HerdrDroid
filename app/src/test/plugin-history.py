"""Rebuild plugin-history.json.gz from the repository root with full Git history.

Store each UTF-8 file once by shipped SHA-256. Each plugin revision records
the files that occurred together, including before the plugin folders moved.
"""
import gzip
import hashlib
import json
from pathlib import Path
import subprocess


def git(*args):
    return subprocess.check_output(["git", *args])


known = set(Path("plugins/shipped.sha256").read_text().splitlines())
found = set()
cache = {}
files = {}
history = {}
for key in sorted({line.split()[1].split("/")[0] for line in known}):
    legacy = "hermes-plugin" if key == "herdr-bridge" else "herdr-plugin"
    roots = [f"plugins/{key}", f"{legacy}/{key}"]
    seen = set()
    for rev in git("log", "--format=%H", "HEAD", "--", *roots).decode().splitlines():
        dirs = git("ls-tree", rev, *roots).decode().splitlines()
        if not dirs:
            continue
        root = dirs[-1].split()[-1]
        row = {}
        for line in git("ls-tree", rev + ":" + root).decode().splitlines():
            mode, kind, obj, name = line.split()
            if kind != "blob":
                continue
            if mode == "120000":  # Questions bundles Loop's shared files.
                obj = git("rev-parse", f"{rev}:plugins/loop/{name}").decode().strip()
            if obj not in cache:
                data = git("cat-file", "blob", obj)
                cache[obj] = hashlib.sha256(data).hexdigest(), data
            digest, data = cache[obj]
            entry = f"{digest} {key}/{name}"
            if entry in known:
                found.add(entry)
                files[digest] = data.decode()
                row[name] = digest
        if row and tuple(row.items()) not in seen:
            seen.add(tuple(row.items()))
            history.setdefault(key, []).append([rev[:12], row])
if known != found:
    raise ValueError(f"Missing shipped files: {known - found}")
# Most versions share nearly all their lines. Preserve blank lines and final newlines.
lines = {}
refs = {k: [lines.setdefault(line, len(lines)) for line in text.split("\n")] for k, text in files.items()}
payload = json.dumps(dict(files=refs, plugins=history, lines=list(lines)), ensure_ascii=False).encode()
Path("app/src/test/plugin-history.json.gz").write_bytes(gzip.compress(payload, compresslevel=6, mtime=0))
