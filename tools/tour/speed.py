"""speed.py FILE...: the times of SpeedTest side by side. A file is speed-VERSION-RUN.txt, with one JSON object on a line."""
import json
import pathlib
import sys


def table(files):
    ways = {}
    names = []
    for path in sorted(map(pathlib.Path, files), key=lambda p: p.stem.split("-")[::-1]):
        name = " ".join(path.stem.split("-")[1:])
        names.append(name)
        for line in path.read_text(encoding="utf-8").splitlines():
            d = json.loads(line)
            ways.setdefault(d["way"], {})[name] = "%d (%d)" % (d["middle"], d["longest"])
    rows = [["ms: middle (longest)"] + names] + [[way] + [got.get(n, "none") for n in names] for way, got in ways.items()]
    rows.insert(1, ["---"] * len(rows[0]))
    return "\n".join("| " + " | ".join(r) + " |" for r in rows)


if __name__ == "__main__":
    print(table(sys.argv[1:]))
