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

SCRIPT = Path(os.environ.get("TMP_PANE_SCRIPT") or Path(__file__).resolve().parents[2] / "app/src/main/assets/tmp_pane.py")

FAKE_HERDR = r'''#!/usr/bin/env python3
import fcntl, json, os, sys
S = os.path.join(os.environ["FAKE_DIR"], "state.json")
LOG = os.path.join(os.environ["FAKE_DIR"], "herdr.log")
a = sys.argv[1:]
open(LOG, "a").write(json.dumps(a) + "\n")
# Each fake command reads and may rewrite the same file, even process-info.
lock = open(S + ".lock", "a")
fcntl.flock(lock, fcntl.LOCK_EX)
st = json.load(open(S))
def save(): json.dump(st, open(S, "w"))
def out(r): print(json.dumps({"id": "x", "result": r}))
def pane_of(tab): return next(p for p in st["panes"] if p["tab_id"] == tab)
if a[:2] == ["tab", "list"]:
    if os.environ.get("FAKE_LIST_FAIL_AFTER_CREATE") and st["n"] > 0: sys.stderr.write("list boom"); sys.exit(1)
    if os.environ.get("FAKE_BAD_TABS"): out({"tabs": [{"label": "x"}]}); sys.exit(0)
    out({"tabs": st["tabs"]})
elif a[:2] == ["tab", "create"]:
    if os.environ.get("FAKE_CREATE_FAIL"): sys.stderr.write("create boom"); sys.exit(1)
    st["n"] += 1
    t = {"tab_id": "w2:t%d" % (100 + st["n"]), "label": a[a.index("--label") + 1], "workspace_id": a[a.index("--workspace") + 1]}
    p = {"pane_id": "w2:p%d" % (100 + st["n"]), "tab_id": t["tab_id"], "fg": ["bash"], "agent": None, "agent_status": "unknown"}
    p.update(workspace_id=t["workspace_id"], cwd=a[a.index("--cwd") + 1])
    if os.environ.get("FAKE_BUSY"): p["fg"] = ["node"]
    st["tabs"].append(t); st["panes"].append(p)
    if os.environ.get("FAKE_MAKE_TSV_READONLY"): os.chmod(os.environ["FAKE_TSV"], 0o444)
    if os.environ.get("FAKE_CLASH"): st["tabs"].append({"tab_id": "w2:t900", "label": t["label"], "workspace_id": "w2"})
    save()
    out({"tab": t, "root_pane": {"pane_id": p["pane_id"], "tab_id": t["tab_id"]}})
elif a[:2] == ["tab", "close"]:
    if os.environ.get("FAKE_CLOSE_FAIL"): sys.stderr.write("close boom"); sys.exit(1)
    st["tabs"] = [t for t in st["tabs"] if t["tab_id"] != a[2]]
    st["panes"] = [p for p in st["panes"] if p["tab_id"] != a[2]]; save(); out({})
elif a[:2] == ["tab", "rename"]:
    if os.environ.get("FAKE_RENAME_FAIL"): sys.stderr.write("rename boom"); sys.exit(1)
    for t in st["tabs"]:
        if t["tab_id"] == a[2]: t["label"] = a[3]
    save(); out({})
elif a[:2] == ["pane", "get"]:
    out({"pane": next(p for p in st["panes"] if p["pane_id"] == a[2])})
elif a[:2] == ["pane", "list"]:
    out({"panes": [{k: v for k, v in p.items() if k != "fg"} for p in st["panes"]]})
elif a[:2] == ["pane", "process-info"]:
    p = next(p for p in st["panes"] if p["pane_id"] == a[3])
    st["looks"] = st.get("looks", 0) + 1; save()
    fg = p["fg"]
    # A new shell reads its startup files first: nothing at all, then its helpers beside it.
    if st["looks"] <= int(os.environ.get("FAKE_STARTUP", "0")): fg = [[], ["basename", "bash", "lesspipe"]][st["looks"] > 1]
    out({"process_info": {"foreground_processes": [{"name": n} for n in fg]}})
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
    import os, time
    if os.environ.get("FAKE_SLOW") == a[1]: time.sleep(5)
    model = a[a.index("--model") + 1] if "--model" in a else "default-model"
    if a[1] == "nomodel" and "--model" in a: sys.exit(1)
    print("%s: fresh in /x: note" % a[1]); print("/usr/bin/env pi --model " + model if a[1] != "nomodel" else "/bin/nomodel")
'''

BASE_TABS = [{"tab_id": "w2:t%d" % i, "label": l, "workspace_id": "w2"}
             for i, l in enumerate(["claude", "codex", "pi", "omp", "hermes-telegram", "copilot"], 2)]
CONFIG = {"herdr": "x", "workspace_root": "~/agents", "never_open": ["opencode-private"],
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


class CommandTab(unittest.TestCase):
    def invoke(self, e, body, **extra):
        state = e.state()
        state["panes"][0].update(workspace_id="w2", cwd=str(e.home))
        (e.fake / "state.json").write_text(json.dumps(state))
        payload = dict(workspace="w2", cwd=str(e.home), command=body, source="w2:p2",
                       tab=state["panes"][0]["tab_id"])
        return subprocess.run([sys.executable, "-I", "-B", str(SCRIPT), "command"],
                              input=json.dumps(payload), capture_output=True, text=True, timeout=20,
                              env=dict(PATH="/usr/bin:/bin", HOME=str(e.home), FAKE_DIR=str(e.fake),
                                       HERDR_BIN_PATH=str(e.fake / "herdr"), **extra))

    def test_command_runs_only_in_the_new_tab(self):
        e = Env()
        body = "printf '%s' 'a && b'\npwd | cat"
        r = self.invoke(e, body)
        self.assertEqual(r.returncode, 0, r.stdout)
        doc = json.loads(r.stdout)
        self.assertEqual(doc["pane"], "w2:p101")
        create, = [a for a in e.log() if a[:2] == ["tab", "create"]]
        self.assertIn("--no-focus", create)
        self.assertEqual(create[create.index("--cwd") + 1], str(e.home))
        write, = [a for a in e.log() if a[:2] == ["pane", "run"]]
        self.assertEqual(write[2], doc["pane"])
        self.assertNotIn("\n", write[3])
        import base64
        import shlex
        self.assertEqual(base64.b64decode(shlex.split(write[3])[-1]).decode(), body)
        self.assertNotIn(body, r.stdout + r.stderr)

    def test_busy_new_tab_gets_nothing(self):
        e = Env()
        self.assertNotEqual(self.invoke(e, "pwd", FAKE_BUSY="1").returncode, 0)
        self.assertTrue(any(a[:2] == ["tab", "create"] for a in e.log()))
        self.assertFalse(any(a[:2] == ["pane", "run"] for a in e.log()))

    def test_a_shell_still_reading_its_startup_files_is_waited_for(self):
        e = Env()
        r = self.invoke(e, "pwd", FAKE_STARTUP="4")
        self.assertEqual(r.returncode, 0, r.stdout)
        self.assertEqual(len([a for a in e.log() if a[:2] == ["pane", "run"]]), 1)

    def test_a_refused_tab_is_left_open(self):
        # Someone may have opened it on the computer meanwhile, and herdr can't close only an unused tab.
        e = Env()
        self.invoke(e, "pwd", FAKE_BUSY="1")
        self.assertIn("Command", e.labels())
        self.assertFalse(any(a[:2] == ["tab", "close"] for a in e.log()))
        # The command may have started there: that tab stays.
        e = Env()
        r = self.invoke(e, "pwd", FAKE_RUN_FAIL="1")
        self.assertEqual(json.loads(r.stdout), {"ok": False, "phase": "command"})
        self.assertIn("Command", e.labels())

    def test_a_failure_before_the_command_did_not_run_it(self):
        e = Env()
        r = self.invoke(e, "pwd", FAKE_CREATE_FAIL="1")
        self.assertEqual(json.loads(r.stdout), {"ok": False, "phase": "refused"})

    def test_refusals_before_the_command_say_so(self):
        # The app shows "not run" only for this phase; anything else may have started.
        for body, extra in (("pwd", {"FAKE_BUSY": "1"}), ("x" * 4001, {})):
            r = self.invoke(Env(), body, **extra)
            self.assertEqual(json.loads(r.stdout), {"ok": False, "phase": "refused"})

    def test_long_command_cannot_create_a_tab(self):
        e = Env()
        self.assertNotEqual(self.invoke(e, "x" * 4001).returncode, 0)
        self.assertFalse(e.log())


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

    def test_never_open_missing_key_keeps_default_and_warns(self):
        e = Env()
        cfg = json.loads((e.home / ".config/herdr/agent-startup.json").read_text())
        del cfg["never_open"]
        (e.home / ".config/herdr/agent-startup.json").write_text(json.dumps(cfg))
        rc, d = e.run("probe")
        self.assertEqual((rc, d["ok"]), (0, True))
        self.assertIn("warning", d)
        self.assertIn("never_open", d["warning"])
        names = [a["name"] for a in d["agents"]]
        self.assertIn("opencode-private", names)  # no server-specific name is hardcoded
        self.assertNotIn("copilot", names)
        self.assertNotIn("hermes", names)
        rc, d = e.run("open", "--agent", "copilot")
        self.assertEqual((rc, d["ok"]), (2, False))

    def test_never_open_malformed_key_refuses_every_open(self):
        for bad in ["opencode-private", 42, {"a": 1}]:
            e = Env()
            cfg = json.loads((e.home / ".config/herdr/agent-startup.json").read_text())
            cfg["never_open"] = bad
            (e.home / ".config/herdr/agent-startup.json").write_text(json.dumps(cfg))
            rc, d = e.run("open", "--agent", "pi")
            self.assertEqual((rc, d["ok"]), (2, False), repr(bad))
            rc2, d2 = e.run("open", "--agent", "opencode-private")
            self.assertEqual((rc2, d2["ok"]), (2, False), repr(bad))

    def test_never_open_wrong_typed_entries_refuse_every_open(self):
        e = Env()
        cfg = json.loads((e.home / ".config/herdr/agent-startup.json").read_text())
        cfg["never_open"] = ["fine-name", 7, None]
        (e.home / ".config/herdr/agent-startup.json").write_text(json.dumps(cfg))
        rc, d = e.run("open", "--agent", "pi")
        self.assertEqual((rc, d["ok"]), (2, False))
        self.assertIn("never_open", d["why"])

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

    def test_bad_card_refused_before_any_herdr_call(self):
        e = Env()
        for card in ["a\tb", "a\nb", "a\x0cb", "a\x0bb", "a\x85b", "a\u2028b", "z" * 121, "a b", ""]:
            rc, d = e.run("open", "--agent", "pi", "--card", card)
            self.assertEqual((rc, d["ok"]), (2, False), repr(card))
        self.assertEqual(e.log(), [])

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
    def test_question_privacy_without_starting_launchers(self):
        e = Env()
        path = e.home / ".config/herdr/agent-startup.json"
        cfg = json.loads(path.read_text())
        rc, reply = e.run("privacy")
        self.assertEqual(rc, 0)
        self.assertIn("opencode-private", reply["private"])
        self.assertEqual(reply["agents"], [])
        for value in (True, "yes", None):
            cfg["private"] = value
            path.write_text(json.dumps(cfg))
            rc, reply = e.run("privacy")
            self.assertNotEqual(rc, 0)
            self.assertNotIn("private", reply)
            rc, reply = e.run("probe")
            self.assertEqual(rc, 0)
            self.assertIsNone(reply["private"])

    def test_question_privacy_tells_a_missing_setup_file_from_an_unusable_one(self):
        e = Env()
        path = e.home / ".config/herdr/agent-startup.json"
        path.write_text("{")
        rc, reply = e.run("privacy")
        self.assertEqual((rc, reply["phase"]), (2, "privacy"))
        path.unlink()
        rc, reply = e.run("privacy")
        self.assertEqual((rc, reply["private"], reply["private_panes"]), (0, [], []))
        path.write_text(json.dumps({"never_open": ["writer"], "private_panes": ["p1"]}))
        rc, reply = e.run("privacy")
        self.assertEqual((rc, reply["private"], reply["private_panes"]), (0, ["writer"], ["p1"]))
        self.assertEqual(e.run("probe")[0], 3)
        path.write_text('{"private_panes":[null]}')
        self.assertNotEqual(e.run("privacy")[0], 0)

    def test_probe(self):
        e = Env(tabs=BASE_TABS + [{"tab_id": "w2:t50", "label": "pi-tmp1", "workspace_id": "w2"}],
                rows=["pi-tmp1\tw2:t50\tclaude\tc\twhen\n", "omp-tmp1\tw2:t99\tclaude\tc\twhen\n"])
        rc, d = e.run("probe")
        self.assertEqual((rc, d["ok"], d["launcher"], d["workspace"]), (0, True, True, "w2"))
        names = [a["name"] for a in d["agents"]]
        self.assertEqual(names, ["claude", "codex", "pi", "omp", "nomodel"])  # copilot, hermes, opencode-private excluded
        self.assertEqual(d["private"], ["opencode-private"])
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


class Review1(unittest.TestCase):
    """Fix round 1: findings H1, M1, M2, M3, L1, L2, L3."""

    def no_orphans(self, e):
        self.assertEqual([l for l in e.labels() if "-tmp" in l], [])
        self.assertEqual(e.rows(), [])

    def test_h1_unwritable_tsv_closes_the_new_tab(self):
        e = Env()
        os.chmod(e.tsv, 0o444)
        rc, d = e.run("open", "--agent", "pi")
        self.assertEqual((rc, d["ok"]), (5, False))
        self.assertEqual([l for l in e.labels() if "-tmp" in l], [])

    def test_h1_herdr_failure_after_create_closes_tab_and_row(self):
        e = Env()
        rc, d = e.run("open", "--agent", "pi", FAKE_LIST_FAIL_AFTER_CREATE="1")
        self.assertEqual((rc, d["ok"]), (5, False))
        self.no_orphans(e)

    def test_h1_label_clash_rename_failure_cleans_up(self):
        e = Env()
        rc, d = e.run("open", "--agent", "pi", FAKE_CLASH="1", FAKE_RENAME_FAIL="1")
        self.assertEqual((rc, d["ok"], d["phase"]), (5, False, "create"))
        self.assertEqual(e.labels().count("pi-tmp1"), 1)  # only the other creator's tab is left
        self.assertEqual(e.rows(), [])

    def test_h1_label_clash_rename_success(self):
        e = Env()
        rc, d = e.run("open", "--agent", "pi", FAKE_CLASH="1")
        self.assertEqual((rc, d["label"]), (0, "pi-tmp2"))
        self.assertEqual([r.split("\t")[0] for r in e.rows()], ["pi-tmp2"])

    def test_m1_row_removal_is_an_atomic_replace(self):
        e = Env(tabs=BASE_TABS + [{"tab_id": "w2:t50", "label": "pi-tmp1", "workspace_id": "w2"}],
                rows=["pi-tmp1\tw2:t50\tclaude\tc\twhen\n"])
        before = e.tsv.stat().st_ino
        rc, d = e.run("close", "--tab", "w2:t50", "--label", "pi-tmp1")
        self.assertEqual(rc, 0)
        self.assertNotEqual(e.tsv.stat().st_ino, before)
        self.assertEqual([p.name for p in e.tsv.parent.iterdir() if p.name.startswith(".tmp-panes")], [])

    def test_m2_control_chars_in_other_columns_do_not_split_rows(self):
        e = Env(tabs=BASE_TABS + [{"tab_id": "w2:t50", "label": "pi-tmp1", "workspace_id": "w2"}])
        hand = b"zz-tmp5\tw2:t5\ta\x0cb\x0bc\xc2\x85d\n"
        e.tsv.write_bytes(e.tsv.read_bytes() + hand + b"pi-tmp1\tw2:t50\tclaude\tc\twhen\n")
        rc, d = e.run("close", "--tab", "w2:t50", "--label", "pi-tmp1")
        self.assertEqual(rc, 0)
        self.assertEqual(e.tsv.read_bytes(), b"label\ttab\towner\tcard\tclose_when\n" + hand)

    def test_m3_crlf_hand_rows_kept_byte_for_byte(self):
        e = Env()
        e.tsv.write_bytes(b"label\ttab\towner\tcard\tclose_when\r\nclaude-tmp9\tw2:t99\tx\t-\tc\r\nweird\tline\n")
        rc, d = e.run("open", "--agent", "pi")
        self.assertEqual(rc, 0)
        self.assertTrue(e.tsv.read_bytes().startswith(
            b"label\ttab\towner\tcard\tclose_when\r\nclaude-tmp9\tw2:t99\tx\t-\tc\r\nweird\tline\n"))
        rc, d = e.run("close", "--tab", d["tab"], "--label", d["label"])
        self.assertEqual(rc, 0)
        self.assertEqual(e.tsv.read_bytes(),
                         b"label\ttab\towner\tcard\tclose_when\r\nclaude-tmp9\tw2:t99\tx\t-\tc\r\nweird\tline\n")

    def test_m3_crlf_row_is_found_and_removed(self):
        e = Env(tabs=BASE_TABS + [{"tab_id": "w2:t50", "label": "pi-tmp1", "workspace_id": "w2"}])
        e.tsv.write_bytes(b"label\ttab\towner\tcard\tclose_when\npi-tmp1\tw2:t50\tclaude\tc\r\n")
        rc, d = e.run("close", "--tab", "w2:t50", "--label", "pi-tmp1")
        self.assertEqual((rc, d["state"]), (0, "closed"))
        self.assertEqual(e.rows(), [])

    def test_m3_non_utf8_hand_row_does_not_disable_the_tool(self):
        e = Env()
        bad = b"x\xff\ty\n"
        e.tsv.write_bytes(e.tsv.read_bytes() + bad)
        self.assertEqual(e.run("status")[0], 0)
        rc, d = e.run("open", "--agent", "pi")
        self.assertEqual(rc, 0)
        rc, d = e.run("close", "--tab", d["tab"], "--label", d["label"])
        self.assertEqual(rc, 0)
        self.assertEqual(e.tsv.read_bytes(), b"label\ttab\towner\tcard\tclose_when\n" + bad)

    def test_l1_malformed_herdr_reply_gives_one_json_line(self):
        e = Env()
        e.tsv.write_text(e.tsv.read_text() + "pi-tmp1\tw2:t50\tclaude\tc\twhen\n")
        rc, d = e.run("status", FAKE_BAD_TABS="1")
        self.assertEqual((rc, d["ok"]), (5, False))
        self.assertIn("phase", d)

    def test_l2_workspace_argument_wins(self):
        e = Env()
        e.run("open", "--agent", "pi", "--workspace", "w9")
        create = next(c for c in e.log() if c[:2] == ["tab", "create"])
        self.assertEqual(create[create.index("--workspace") + 1], "w9")

    def test_l2_default_workspace_is_the_base_tabs(self):
        e = Env()
        e.run("open", "--agent", "pi")
        create = next(c for c in e.log() if c[:2] == ["tab", "create"])
        self.assertEqual(create[create.index("--workspace") + 1], "w2")

    def test_h1_close_failure_keeps_the_row(self):
        e = Env()
        rc, d = e.run("open", "--agent", "pi", FAKE_LIST_FAIL_AFTER_CREATE="1", FAKE_CLOSE_FAIL="1")
        self.assertEqual((rc, d["ok"]), (5, False))
        self.assertIn("pi-tmp1", e.labels())  # tab still live
        self.assertEqual(len(e.rows()), 1, "live tab has no recovery row")
        self.assertEqual(e.rows()[0].split("\t")[1], "w2:t101")
        self.assertIn("w2:t101", d["why"])

    def test_h1_unwritable_registry_preflight_creates_no_pane(self):
        e = Env()
        os.chmod(e.tsv, 0o444)
        rc, d = e.run("open", "--agent", "pi")
        self.assertEqual((rc, d["ok"]), (5, False))
        self.assertFalse(any(c[:2] == ["tab", "create"] for c in e.log()))
        self.assertEqual([l for l in e.labels() if "-tmp" in l], [])

    def test_h1_append_failure_after_create_reports_missing_row(self):
        e = Env()
        rc, d = e.run("open", "--agent", "pi", FAKE_MAKE_TSV_READONLY="1", FAKE_TSV=str(e.tsv), FAKE_CLOSE_FAIL="1")
        self.assertEqual((rc, d["ok"]), (5, False))
        self.assertIn("pi-tmp1", e.labels())  # tab still live
        self.assertEqual(e.rows(), [])  # but no recovery row was ever written
        self.assertIn("w2:t101", d["why"])
        self.assertIn("no recovery row", d["why"])

    def test_owner_trailing_lf_refused_and_valid_owner_accepted(self):
        e = Env()
        rc, d = e.run("open", "--agent", "pi", "--owner", "claude\n")
        self.assertEqual((rc, d["ok"]), (2, False))
        self.assertEqual(e.log(), [])
        rc, d = e.run("open", "--agent", "pi", "--owner", "claude")
        self.assertEqual((rc, d["ok"]), (0, True))
        self.assertEqual(e.rows()[0].split("\t")[2], "claude")

    def test_m2_trailing_lf_card_refused(self):
        e = Env()
        rc, d = e.run("open", "--agent", "pi", "--card", "task\n")
        self.assertEqual((rc, d["ok"]), (2, False))
        self.assertEqual(e.log(), [])

    def test_l1_bad_timeout_gives_json(self):
        e = Env()
        rc, d = e.run("probe", TMP_PANE_SHOW_TIMEOUT="not-a-number")
        self.assertEqual((rc, d.get("ok")), (5, False))
        self.assertEqual(d.get("phase"), "config")

    def test_l3_one_slow_agent_does_not_abort_probe(self):
        e = Env()
        rc, d = e.run("probe", FAKE_SLOW="omp", TMP_PANE_SHOW_TIMEOUT="1")
        self.assertEqual((rc, d["ok"]), (0, True))
        omp = next(a for a in d["agents"] if a["name"] == "omp")
        self.assertEqual((omp["unknown"], omp["model_flag"], omp["default_model"]), (True, None, None))
        self.assertEqual([a["name"] for a in d["agents"]], ["claude", "codex", "pi", "omp", "nomodel"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
