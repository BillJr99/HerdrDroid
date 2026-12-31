"""hd-recommend-1231: one worker step with the four item types and the phone-only report.

The worker is real. The herdr, the queue list and the sender are fakes in a temporary home, and the
state folder is temporary. No real pane and no real state folder is read.

Four items wait at once: an ordinary question in a blocked pane, a permission menu, a question in a
pane whose status is WORKING, and an open queue request. A fifth pane is the coordinator, once idle
and once busy. Mode is always. The test records, per item, whether the worker tracks it (keys), asks
it (sent), how many seconds after it first appeared (times), and that ten rounds ask it exactly once.
The two items the worker leaves to the phone by design are not tracked and not asked; info says so
with a count and a reason (the counts field), never with the item's text.
"""
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "advice.py"
FAKE = """#!/bin/sh
set -eu
cd "$HOME"
case "$(basename "$0") $1" in
"herdr api") test "$2" = snapshot; cat snapshot ;;
"herdr agent")
    case "$2" in
    wait) sleep 1 ;;
    prompt) printf '%s\\n' "$3" >> targets; printf '%s\\n' "$4" >> notices ;;
    *) exit 4 ;;
    esac ;;
"herdr pane") test "$2" = read; echo "$3" >> reads; if [ -f "fail-$3" ]; then exit 1; fi; cat "screen-$3" ;;
"queue list") test "$#" = 2; test "$2" = --json; echo list >> calls; cat rows ;;
"sender "*) echo "$1" >> targets; printf '%s\\n' "$6" >> notices ;;
*) exit 4 ;;
esac
"""

NAMES = ["lead", "q", "perm", "work", "appr"]
STEP_ERRORS = (OSError, ValueError, TypeError, AttributeError, KeyError, RecursionError,
               subprocess.SubprocessError)


def put(path, obj):
    path.parent.mkdir(exist_ok=True, parents=True)
    path.write_text(json.dumps(obj))


class WorkerRig(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.file = self.root / "advice.py"
        src = SOURCE.read_text().replace("Path(pwd.getpwuid(os.getuid()).pw_dir)", "Path(__file__).parent")
        self.file.parent.joinpath("private_panes.py").write_text((SOURCE.parent / "private_panes.py").read_text())
        src = src.replace("for d in BINS + SYSTEM", "for d in BINS")
        self.assertNotIn("pwd.getpwuid", src)
        self.file.write_text(src)
        spec = importlib.util.spec_from_file_location("fixture", self.file)
        self.a = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.a)
        self.a.STATE.mkdir(mode=0o700, parents=True)
        for name in ("herdr", "queue", "sender"):
            f = self.root / "bin" / name
            f.parent.mkdir(exist_ok=True)
            f.write_text(FAKE)
            f.chmod(0o700)
        self.panes = {
            "lead": self.pane("lead", "claude", "idle"),
            "q": self.pane("q", "writer", "blocked"),
            "perm": self.pane("perm", "opencode", "blocked"),
            "work": self.pane("work", "writer", "working"),
            "appr": self.pane("appr", "writer", "idle"),
        }
        self.screens = {
            "lead": "Ready.\n❯",
            "q": "Which next?\n1. Read\n2. Wait",
            "perm": "△ Permission required\n# Sample task\n$ git status\n Allow once   Always allow   Reject\n",
            "work": "Still working?\n1. Continue\n2. Stop",
            "appr": "Ready.\n❯",
        }
        self.write_state()
        self.w = self.new_worker()

    def pane(self, name, agent, status):
        return dict(agent=agent, tab_id=name, pane_id=name, label=name, agent_status=status,
                    revision=1, terminal_id="term-" + name, state_change_seq=1, completion_seq=1)

    def write_state(self):
        put(self.a.STARTUP, dict(agents={n: {} for n in NAMES}))
        put(self.a.COORD, dict(version=1, coordinator="lead", pane_id="lead", settings=dict(order=NAMES)))
        self.publish()
        put(self.root / "rows", dict(items=[dict(pane="appr", id="R-1", digest="a" * 64, command="look",
                                                status="open", cut=False, masked=False)]))
        for name, text in self.screens.items():
            self.screen(name, text)

    def publish(self):
        tabs = [dict(tab_id=self.panes[n]["tab_id"], label=n) for n in NAMES]
        put(self.root / "snapshot", dict(result=dict(snapshot=dict(agents=list(self.panes.values()), tabs=tabs))))

    def new_worker(self):
        w = self.a.Worker()
        w.queue = self.root / "bin" / "queue"
        w.sender = self.root / "bin" / "sender"
        w.herdr = self.root / "bin" / "herdr"
        return w

    def screen(self, name, text):
        (self.root / ("screen-" + name)).write_text(text)

    def log(self, name):
        f = self.root / name
        return f.read_text() if f.exists() else ""

    def fresh(self):
        shutil.rmtree(self.a.STATE, ignore_errors=True)
        self.a.STATE.mkdir(mode=0o700)
        for name in ("targets", "notices", "reads", "calls"):
            f = self.root / name
            if f.exists():
                f.unlink()
        self.a.execute("config", dict(mode="always", agents=NAMES))
        self.w = self.new_worker()

    def round(self, t):
        try:
            self.w.step(1000 + t)
        except STEP_ERRORS as error:
            self.w.heartbeat(str(error))
            return str(error)
        self.w.heartbeat()
        return ""

    def ten(self):
        return [self.round(t) for t in range(10)]

    def track(self, item):
        key = self.w.keys.get(self.a.advice_key(item))
        sent = self.w.sent.get(key) if key else None
        times = self.w.times.get(key) if key else None
        return key, sent, times

    def scenario(self, coordinator):
        self.fresh()
        self.panes["lead"]["agent_status"] = coordinator
        self.publish()
        self.ten()
        return self.a.info()

    def test_four_items_with_a_tab_id_in_the_queue(self):
        self.panes["appr"]["tab_id"] = "w2:t7"
        rows = json.loads((self.root / "rows").read_text())
        rows["items"][0]["tab"] = "w2:t7"
        put(self.root / "rows", rows)
        self.check_four("idle")

    def test_four_items_with_an_idle_coordinator(self):
        self.check_four("idle")

    def test_four_items_with_a_busy_coordinator(self):
        self.check_four("working")

    def check_four(self, coordinator):
        info = self.scenario(coordinator)
        counts = info["counts"]
        # The ordinary question and the queue request are tracked and asked once, at once.
        for item in (self.w.questions.get("q"), self.w.requests.get("R-1")):
            with self.subTest(coordinator=coordinator, item=item["id"]):
                self.assertIsNotNone(item)
                key, sent, times = self.track(item)
                self.assertTrue(key, "the worker did not track the item")
                self.assertIsNotNone(sent, "the worker did not ask the item")
                self.assertEqual(1, sent[0], "ten rounds asked the item more than once")
                self.assertEqual(0, times[1] - times[0], "the item was not asked in the round it appeared")
        # The permission menu is now tracked and asked by the worker (hd-advice-coverage-1231)
        # with the same id and digest as the phone, while dialogs still records its occurrence.
        notice = self.log("notices")
        with self.subTest(coordinator=coordinator, item="perm"):
            perm_item = self.w.questions.get("perm")
            self.assertIsNotNone(perm_item)
            key, sent, times = self.track(perm_item)
            self.assertTrue(key, "the worker did not track the permission item")
            self.assertIsNotNone(sent, "the worker did not ask the permission item")
            self.assertEqual(1, sent[0], "ten rounds asked the permission item more than once")
            self.assertEqual(1, counts.get("phone_permissions"), "info does not count the live permission occurrence")
            self.assertNotIn("git status", json.dumps(info))
        with self.subTest(coordinator=coordinator, item="work"):
            self.assertNotIn("work", self.w.questions)
            wanted = 2 if coordinator == "working" else 1
            self.assertEqual(wanted, counts.get("working"), "info does not count the working pane")
            self.assertNotIn("Still working?", notice)
            self.assertNotIn("Still working?", json.dumps(info))

    def test_a_restart_between_rounds_asks_once(self):
        self.fresh()
        for t in range(3):
            self.round(t)
        self.w = self.new_worker()
        for t in range(3, 10):
            self.round(t)
        for item in (self.w.questions["q"], self.w.requests["R-1"]):
            with self.subTest(item=item["id"]):
                key, sent, times = self.track(item)
                self.assertTrue(key)
                self.assertEqual(1, sent[0], "a restart asked the item twice")

    def test_a_replaced_coordinator_is_asked(self):
        self.fresh()
        self.panes["lead"]["pane_id"] = "lead2"
        self.panes["lead"]["terminal_id"] = "term-lead2"
        put(self.a.COORD, dict(version=1, coordinator="lead", pane_id="lead2", settings=dict(order=NAMES)))
        self.publish()
        self.screen("lead2", "Ready.\n❯")
        self.ten()
        self.assertEqual(["lead"], self.log("targets").split(), "the new coordinator was not asked")

    def test_one_failed_pane_read_is_reported_and_the_worker_recovers(self):
        self.fresh()
        (self.root / "fail-q").write_text("")
        error = self.round(0)
        self.assertTrue(error, "a failed pane read was not reported")
        self.assertTrue(self.a.info()["last_error"], "the read failure is not on the status card")
        (self.root / "fail-q").unlink()
        for t in range(1, 10):
            self.round(t)
        key, sent, _ = self.track(self.w.requests["R-1"])
        self.assertTrue(key)
        self.assertEqual(1, sent[0], "the readable item was not asked once")

    def test_a_private_item_is_not_tracked(self):
        self.fresh()
        put(self.a.STARTUP, dict(agents={n: {} for n in NAMES}, never_open=["q"]))
        self.ten()
        self.assertNotIn("q", self.w.questions)
        self.assertTrue(self.w.requests.get("R-1"))
        key, sent, _ = self.track(self.w.requests["R-1"])
        self.assertTrue(key)
        self.assertEqual(1, sent[0])


if __name__ == "__main__":
    unittest.main()
