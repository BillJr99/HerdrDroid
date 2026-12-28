#!/usr/bin/env python3
"""Puts the pictures of a tour's parts in one folder with INDEX.md: index.py PARTS PICTURES (docs/tour.md).
Test: python3 -I tools/tour/test_index.py"""
import json
import shutil
import sys
from pathlib import Path


def cell(text):
    return str(text).replace("|", "/").replace("\n", " ")[:300]


def main(parts, pictures):
    pictures.mkdir(parents=True, exist_ok=True)
    lines = []
    for f in sorted(parts.rglob("*.jsonl")):
        lines += [json.loads(line) for line in f.read_text(encoding="utf-8").splitlines() if line.strip()]
    for f in parts.rglob("*.png"):
        shutil.copyfile(f, pictures / f.name)
    shot = [x for x in lines if x["kind"] == "picture"]
    done = [x for x in lines if x["kind"] == "passed"]
    bad = [x for x in lines if x["kind"] == "failed"]
    out = ["# Pictures of the tour", "", f"- {len(shot)} pictures of {len({x['scene'] for x in lines})} scenes",
           f"- {len(done)} parts passed, {len(bad)} failed, {sum(x['kind'] == 'arrived' for x in lines)} things checked at the computer", ""]
    out += ["## Failed", ""] + [f"- {x['scene']}, {x['part']} ({x['size']}, {x['font']}): {cell(x['text'])}" for x in bad] + [""]
    out += ["## Notes", ""] + [f"- {x['scene']}: {cell(x['text'])}" for x in lines if x["kind"] == "note"] + [""]
    out += ["## Pictures", "", "| picture | scene | screen | state | size | theme | letters | what a script sees |", "|---|---|---|---|---|---|---|---|"]
    out += [f"| {x['file']} | {x['scene']} | {cell(x['part'])} | {cell(x['text'])} | {x['size']} | {'dark' if x['dark'] else 'light'} | {x['font']} | {cell('; '.join(x['looks']))} |" for x in shot]
    (pictures / "INDEX.md").write_text("\n".join(out) + "\n", encoding="utf-8")
    (pictures / "all.jsonl").write_text("".join(json.dumps(x, ensure_ascii=False) + "\n" for x in lines), encoding="utf-8")


if __name__ == "__main__":
    main(Path(sys.argv[1]), Path(sys.argv[2]))
