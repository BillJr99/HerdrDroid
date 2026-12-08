#!/usr/bin/env python3
"""Tests for app/src/main/assets/tmp_pane.py against a fake herdr and a fake launcher in a temp HOME.
Run: python3 -I tools/tmp-pane/test_tmp_pane.py"""
import json
import threading
from multiprocessing.pool import ThreadPool
import os
import subprocess
import sys
import atexit
import shutil
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[2] / "app/src/main/assets/tmp_pane.py"

FAKE_HERDR = r'''#!/usr/bin/env python3
import json, os, sys
S = os.path.join(os.environ["FAKE_DIR"], "state.json")
LOG = os.path.join(os.environ["FAKE_DIR"], "herdr.log")
a = sys.argv[1:]
open(LOG, "a").write(json.dumps(a) + "\n")
st = json.load(open(S))
def save(): json.dump(st, open(S, "w"))
def out(r): print(json.dumps({"id": "x", "result": r}))
def pane_of(tab): return next(p for p in st["panes"] if p["tab_id"] == tab)
if a[:2] == ["tab", "list"]:
    out({"tabs": st["tabs"]})
elif a[:2] == ["tab", "create"]:
    if os.environ.get("FAKE_CREATE_FAIL"): sys.stderr.write("create boom"); sys.exit(1)
    st["n"] += 1
    t = {"tab_id": "w2:t%d" % (100 + st["n"]), "label": a[a.index("--label") + 1], "workspace_id": a[a.index("--workspace") + 1]}
    p = {"pane_id": "w2:p%d" % (100 + st["n"]), "tab_id": t["tab_id"], "fg": ["bash"], "agent": None, "agent_status": "unknown"}
    st["tabs"].append(t); st["panes"].append(p); save()
    out({"tab": t, "root_pane": {"pane_id": p["pane_id"], "tab_id": t["tab_id"]}})
elif a[:2] == ["tab", "close"]:
    if os.environ.get("FAKE_CLOSE_FAIL"): sys.stderr.write("close boom"); sys.exit(1)
    st["tabs"] = [t for t in st["tabs"] if t["tab_id"] != a[2]]
    st["panes"] = [p for p in st["panes"] if p["tab_id"] != a[2]]; save(); out({})
elif a[:2] == ["tab", "rename"]:
    for t in st["tabs"]:
        if t["tab_id"] == a[2]: t["label"] = a[3]
    save(); out({})
elif a[:2] == ["pane", "list"]:
    out({"panes": [{k: v for k, v in p.items() if k != "fg"} for p in st["panes"]]})
elif a[:2] == ["pane", "process-info"]:
    p = next(p for p in st["panes"] if p["pane_id"] == a[3])
    out({"process_info": {"foreground_processes": [{"name": n} for n in p["fg"]]}})
elif a[:2] == ["pane", "run"]:
    if os.environ.get("FAKE_RUN_FAIL"): sys.stderr.write("run boom"); sys.exit(1)
    p = next(p for p in st["panes"] if p["pane_id"] == a[2])
    if os.environ.get("FAKE_LAUNCH_DIES"): p["fg"] = ["bash"]
    else: p["fg"] = ["node"]; p["agent"] = "pi"; p["agent_status"] = "idle"
    save(); print("")
else:
    sys.stderr.write("fake herdr: unknown " + repr(a)); sys.exit(2)
'''

FAKE_LAUNCHER = r'''#!/usr/bin/env python3
import sys
a = sys.argv[1:]
if a[0] == "show":
    model = a[a.index("--model") + 1] if "--model" in a else "default-model"
    if a[1] == "nomodel" and "--model" in a: sys.exit(1)
    print("%s: fresh in /x: note" % a[1]); print("/usr/bin/env pi --model " + model if a[1] != "nomodel" else "/bin/nomodel")
'''

BASE_TABS = [{"tab_id": "w2:t%d" % i, "label": l, "workspace_id": "w2"}
             for i, l in enumerate(["claude", "codex", "pi", "omp", "hermes-telegram", "copilot"], 2)]
CONFIG = {"herdr": "x", "workspace_root": "~/agents",
          "agents": {n: {"resume": ["x"], "fresh": ["x"]} for n in ["claude", "codex", "pi", "omp", "nomodel", "copilot", "hermes", "opencode-private"]}}


class Env:
    def __init__(self, tabs=None, rows=None):
        root = tempfile.mkdtemp(prefix="tmppane-test-")
        atexit.register(shutil.rmtree, root, True)
        self.home = Path(root) / "home"
        self.fake = Path(root) / "fake"
        (self.home / "agents/tasks").mkdir(parents=True)
        (self.home / ".config/herdr").mkdir(parents=True)
        self.fake.mkdir()
        h = self.fake / "herdr"
        h.write_text(FAKE_HERDR)
        h.chmod(0o755)
        (self.home / ".config/herdr/agent-startup.py").write_text(FAKE_LAUNCHER)
        (self.home / ".config/herdr/agent-startup.json").write_text(json.dumps(CONFIG))
        tabs = BASE_TABS if tabs is None else tabs
        panes = [{"pane_id": "w2:p%d" % i, "tab_id": t["tab_id"], "fg": ["node"], "agent": t["label"], "agent_status": "idle"}
                 for i, t in enumerate(tabs, 2)]
        (self.fake / "state.json").write_text(json.dumps({"n": 0, "tabs": list(tabs), "panes": panes}))
        self.tsv = self.home / "agents/tasks/tmp-panes.tsv"
        self.tsv.write_text("label\ttab\towner\tcard\tclose_when\n" + "".join(rows or []))

    def run(self, *args, **extra):
        env = {"PATH": "/usr/bin:/bin", "HOME": str(self.home), "FAKE_DIR": str(self.fake),
               "HERDR_BIN_PATH": str(self.fake / "herdr"), **extra}
        r = subprocess.run([sys.executable, "-I", "-B", "-", *args], input=SCRIPT.read_text(), capture_output=True,
                           text=True, env=env, timeout=60)
        try:
            data = json.loads(r.stdout.strip().splitlines()[-1])
        except (IndexError, ValueError):
            data = {"raw": r.stdout, "err": r.stderr}
        return r.returncode, data

    def state(self):
        return json.loads((self.fake / "state.json").read_text())

    def labels(self):
        return [t["label"] for t in self.state()["tabs"]]

    def log(self):
        p = self.fake / "herdr.log"
        return [json.loads(x) for x in p.read_text().splitlines()] if p.exists() else []

    def rows(self):
        return self.tsv.read_text().splitlines()[1:]


def _open_proc(args):
    home, fake, barrier = args
    barrier.wait()
    env = {"PATH": "/usr/bin:/bin", "HOME": home, "FAKE_DIR": fake, "HERDR_BIN_PATH": fake + "/herdr"}
    r = subprocess.run([sys.executable, "-I", "-B", "-", "open", "--agent", "pi", "--owner", "t"],
                       input=SCRIPT.read_text(), capture_output=True, text=True, env=env, timeout=90)
    return json.loads(r.stdout.strip().splitlines()[-1])


class Numbering(unittest.TestCase):
    def open(self, e, agent="pi"):
        return e.run("open", "--agent", agent, "--owner", "claude", "--card", "c1")

    def test_empty_gives_1(self):
        e = Env()
        rc, d = self.open(e)
        self.assertEqual((rc, d["ok"], d["label"], d["state"]), (0, True, "pi-tmp1", "ready"))
        self.assertEqual(d["tab"], "w2:t101")
        self.assertEqual(d["pane"], "w2:p101")

    def test_gap_reused(self):
        e = Env(tabs=BASE_TABS + [{"tab_id": "w2:t50", "label": "pi-tmp1", "workspace_id": "w2"},
                                  {"tab_id": "w2:t51", "label": "pi-tmp3", "workspace_id": "w2"}])
        self.assertEqual(self.open(e)[1]["label"], "pi-tmp2")

    def test_tsv_only_label_counts(self):
        e = Env(rows=["pi-tmp1\tw2:t99\tclaude\tc\twhen\n"])
        self.assertEqual(self.open(e)[1]["label"], "pi-tmp2")

    def test_agents_independent(self):
        e = Env(tabs=BASE_TABS + [{"tab_id": "w2:t50", "label": "pi-tmp1", "workspace_id": "w2"}])
        self.assertEqual(self.open(e, "omp")[1]["label"], "omp-tmp1")

    def test_lookalike_labels_ignored(self):
        e = Env(tabs=BASE_TABS + [{"tab_id": "w2:t50", "label": "pi-tmp", "workspace_id": "w2"},
                                  {"tab_id": "w2:t51", "label": "pi-tmp0", "workspace_id": "w2"}])
        self.assertEqual(self.open(e)[1]["label"], "pi-tmp1")

    def test_opencode_private_not_matched_by_opencode(self):
        e = Env(tabs=BASE_TABS + [{"tab_id": "w2:t50", "label": "opencode-private-tmp1", "workspace_id": "w2"}])
        cfg = json.loads((e.home / ".config/herdr/agent-startup.json").read_text())
        cfg["agents"]["opencode"] = {"resume": ["x"], "fresh": ["x"]}
        (e.home / ".config/herdr/agent-startup.json").write_text(json.dumps(cfg))
        self.assertEqual(self.open(e, "opencode")[1]["label"], "opencode-tmp1")

    def test_two_processes_at_once(self):
        e = Env()
        barrier = threading.Barrier(2)
        with ThreadPool(2) as pool:
            res = pool.map(_open_proc, [(str(e.home), str(e.fake), barrier)] * 2)
        self.assertEqual(sorted(r["label"] for r in res), ["pi-tmp1", "pi-tmp2"])
        self.assertEqual(len(e.rows()), 2)
        self.assertEqual(e.tsv.read_text().splitlines()[0], "label\ttab\towner\tcard\tclose_when")


class OpenSafety(unittest.TestCase):
    def test_row_written_before_launch(self):
        e = Env()
        e.run("open", "--agent", "pi", "--owner", "claude", "--card", "c1")
        log = e.log()
        self.assertTrue(any(c[:2] == ["pane", "run"] for c in log))
        row = e.rows()[0].split("\t")
        self.assertEqual(row[:4], ["pi-tmp1", "w2:t101", "claude", "c1"])
        self.assertEqual(len(row), 5)

    def test_launch_command_exact(self):
        e = Env()
        e.run("open", "--agent", "pi", "--model", "llmproxy/flagship__free")
        run = next(c for c in e.log() if c[:2] == ["pane", "run"])
        self.assertEqual(run[2], "w2:p101")
        self.assertEqual(run[3], "python3 %s/.config/herdr/agent-startup.py agent pi --fresh --model llmproxy/flagship__free" % e.home)

    def test_rollback_when_pane_run_fails(self):
        e = Env()
        rc, d = e.run("open", "--agent", "pi", FAKE_RUN_FAIL="1")
        self.assertEqual((rc, d["ok"], d["phase"]), (5, False, "launch"))
        self.assertEqual(e.rows(), [])
        self.assertNotIn("pi-tmp1", e.labels())

    def test_launch_dies_keeps_tab_and_row(self):
        e = Env()
        rc, d = e.run("open", "--agent", "pi", FAKE_LAUNCH_DIES="1")
        self.assertEqual((rc, d["ok"], d["state"]), (5, False, "failed"))
        self.assertIn("pi-tmp1", e.labels())
        self.assertEqual(len(e.rows()), 1)

    def test_create_failure_changes_nothing(self):
        e = Env()
        rc, d = e.run("open", "--agent", "pi", **{"FAKE_CREATE_FAIL": "1"})
        self.assertEqual((rc, d["phase"]), (5, "create"))
        self.assertEqual(e.rows(), [])

    def test_cap_of_six(self):
        tabs = BASE_TABS + [{"tab_id": "w2:t%d" % (60 + i), "label": "omp-tmp%d" % i, "workspace_id": "w2"} for i in range(1, 7)]
        rows = ["omp-tmp%d\tw2:t%d\to\tc\tw\n" % (i, 60 + i) for i in range(1, 7)]
        e = Env(tabs=tabs, rows=rows)
        rc, d = e.run("open", "--agent", "pi")
        self.assertEqual((rc, d["phase"]), (5, "validate"))
        self.assertFalse(any(c[:2] == ["tab", "create"] for c in e.log()))

    def test_bad_input_refused_before_any_herdr_call(self):
        e = Env()
        bad_models = ["a b", "a;b", "$(id)", "a\nb", "x" * 101, "-x"]
        for m in bad_models:
            rc, d = e.run("open", "--agent", "pi", "--model", m)
            self.assertEqual((rc, d["ok"]), (2, False), m)
        for agent in ["copilot", "hermes", "opencode-private", "hermes-telegram", "nope", "pi;x"]:
            rc, d = e.run("open", "--agent", agent)
            self.assertEqual((rc, d["ok"]), (2, False), agent)
        rc, d = e.run("open", "--agent", "pi", "--owner", "a b")
        self.assertEqual(rc, 2)
        self.assertEqual(e.log(), [])

    def test_launcher_preflight_refusal(self):
        e = Env()
        rc, d = e.run("open", "--agent", "nomodel", "--model", "m1")
        self.assertEqual((rc, d["phase"]), (5, "preflight"))
        self.assertEqual(e.log(), [])

    def test_card_sanitized(self):
        e = Env()
        e.run("open", "--agent", "pi", "--card", "a\tb\nc " + "z" * 200)
        row = e.rows()[0].split("\t")
        self.assertEqual(len(row), 5)
        self.assertLessEqual(len(row[3]), 120)

    def test_hand_rows_and_missing_newline_kept(self):
        e = Env()
        e.tsv.write_text("label\ttab\towner\tcard\tclose_when\nomp-tmp9\tw2:t9\n# note\nx-tmp1\ta\tb\tc\td\te\tf")
        e.run("open", "--agent", "pi")
        lines = e.tsv.read_text().splitlines()
        self.assertEqual(lines[1:4], ["omp-tmp9\tw2:t9", "# note", "x-tmp1\ta\tb\tc\td\te\tf"])
        self.assertTrue(lines[4].startswith("pi-tmp1\t"))


class Close(unittest.TestCase):
    def setUp(self):
        self.tabs = BASE_TABS + [{"tab_id": "w2:t50", "label": "pi-tmp1", "workspace_id": "w2"},
                                 {"tab_id": "w2:t51", "label": "pi-tmp2", "workspace_id": "w2"}]
        self.rows = ["pi-tmp1\tw2:t50\tclaude\tc\twhen\n", "keep-tmp7\tw2:t77\tbill\n"]

    def test_closes_and_removes_row_only(self):
        e = Env(tabs=self.tabs, rows=self.rows)
        rc, d = e.run("close", "--tab", "w2:t50", "--label", "pi-tmp1")
        self.assertEqual((rc, d["state"]), (0, "closed"))
        self.assertNotIn("pi-tmp1", e.labels())
        self.assertEqual(e.rows(), ["keep-tmp7\tw2:t77\tbill"])

    def test_refuses_base_labels(self):
        e = Env(tabs=self.tabs, rows=self.rows + ["pi\tw2:t4\tx\tc\tw\n"])
        for label, tab in [("pi", "w2:t4"), ("hermes-telegram", "w2:t6"), ("claude-tmp", "w2:t2")]:
            rc, d = e.run("close", "--tab", tab, "--label", label)
            self.assertEqual((rc, d["ok"]), (5, False), label)
        self.assertFalse(any(c[:2] == ["tab", "close"] for c in e.log()))

    def test_refuses_without_row(self):
        e = Env(tabs=self.tabs, rows=self.rows)
        rc, d = e.run("close", "--tab", "w2:t51", "--label", "pi-tmp2")
        self.assertEqual((rc, d["why"]), (5, "not registered; leave it to its owner"))
        self.assertIn("pi-tmp2", e.labels())

    def test_refuses_tab_id_mismatch(self):
        e = Env(tabs=self.tabs, rows=self.rows)
        rc, d = e.run("close", "--tab", "w2:t51", "--label", "pi-tmp1")
        self.assertEqual(rc, 5)
        self.assertIn("pi-tmp2", e.labels())

    def test_refuses_when_live_label_differs(self):
        tabs = BASE_TABS + [{"tab_id": "w2:t50", "label": "something-else", "workspace_id": "w2"}]
        e = Env(tabs=tabs, rows=self.rows)
        rc, d = e.run("close", "--tab", "w2:t50", "--label", "pi-tmp1")
        self.assertEqual((rc, d["why"]), (5, "the live tab label does not match"))
        self.assertIn("something-else", e.labels())
        self.assertEqual(len(e.rows()), 2)

    def test_already_gone_removes_row(self):
        e = Env(tabs=BASE_TABS, rows=self.rows)
        rc, d = e.run("close", "--tab", "w2:t50", "--label", "pi-tmp1")
        self.assertEqual((rc, d["state"]), (0, "already closed"))
        self.assertEqual(e.rows(), ["keep-tmp7\tw2:t77\tbill"])

    def test_failed_close_keeps_row(self):
        e = Env(tabs=self.tabs, rows=self.rows)
        rc, d = e.run("close", "--tab", "w2:t50", "--label", "pi-tmp1", **{"FAKE_CLOSE_FAIL": "1"})
        self.assertEqual((rc, d["phase"]), (5, "close"))
        self.assertEqual(len(e.rows()), 2)


class ProbeStatus(unittest.TestCase):
    def test_probe(self):
        e = Env(tabs=BASE_TABS + [{"tab_id": "w2:t50", "label": "pi-tmp1", "workspace_id": "w2"}],
                rows=["pi-tmp1\tw2:t50\tclaude\tc\twhen\n", "omp-tmp1\tw2:t99\tclaude\tc\twhen\n"])
        rc, d = e.run("probe")
        self.assertEqual((rc, d["ok"], d["launcher"], d["workspace"]), (0, True, True, "w2"))
        names = [a["name"] for a in d["agents"]]
        self.assertEqual(names, ["claude", "codex", "pi", "omp", "nomodel"])  # copilot, hermes, opencode-private excluded
        pi = next(a for a in d["agents"] if a["name"] == "pi")
        self.assertEqual((pi["model_flag"], pi["default_model"]), (True, "default-model"))
        self.assertFalse(next(a for a in d["agents"] if a["name"] == "nomodel")["model_flag"])
        self.assertEqual([(t["label"], t["live"]) for t in d["tmp"]], [("pi-tmp1", True), ("omp-tmp1", False)])

    def test_probe_without_launcher(self):
        e = Env()
        (e.home / ".config/herdr/agent-startup.json").unlink()
        rc, d = e.run("probe")
        self.assertEqual((rc, d), (3, {"ok": False, "phase": "probe", "why": "no launcher"}))

    def test_status_filter(self):
        e = Env(rows=["pi-tmp1\tw2:t50\tclaude\tc\twhen\n", "omp-tmp1\tw2:t99\tclaude\tc\twhen\n"])
        rc, d = e.run("status", "--label", "omp-tmp1")
        self.assertEqual([t["label"] for t in d["tmp"]], ["omp-tmp1"])

    def test_usage(self):
        e = Env()
        self.assertEqual(e.run("bogus")[0], 2)
        self.assertEqual(e.run("status", "--evil", "1")[0], 2)


if __name__ == "__main__":
    unittest.main(verbosity=2)
